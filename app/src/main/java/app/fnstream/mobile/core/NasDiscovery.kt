package app.fnstream.mobile.core

import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * 局域网自动发现飞牛 NAS（1.0.26，借 NAS 影院「打开选服务器
 * 页自动搜到 NAS 点选」思路自研，不用其接口/协议）：
 *
 * - 枚举本机 IPv4 网卡所在网段，限量并发探 5666（飞牛影视
 *   默认端口）。大网段只扫本机所在 /24，避免 /16 扫 65534 台
 *   把电视与局域网拖死；最多两个网段（有线/Wi-Fi 优先）。
 * - 探针不带任何凭证：先 GET 飞牛 sys/config 认飞牛形态
 *   （app_id/nas_oauth/invalid sign/同主机跳 5667 等），再对
 *   候选 GET fnStream 设备配对路径——该路径只注册 POST，
 *   GET 回 405 即确认装了 fnStream。绝不 POST 空配对码
 *   （会记错码失败、可能触发限频），绝不探管理端点
 *   （无令牌请求会记管理登录失败）。
 * - 只发现、只填地址：点选后仍走原设备配对（8 位配对码），
 *   不自动登录、不信任证书，证书确认仍遥控 OK。
 */
object NasDiscovery {

    const val PORT = 5666
    const val MAX_SEGMENTS = 2
    const val CONCURRENCY = 48
    const val CONNECT_TIMEOUT_MS = 400
    const val READ_TIMEOUT_MS = 900

    enum class Confidence(val rank: Int, val label: String) {
        FNSTREAM(0, "飞牛 NAS · 已确认 fnStream"),
        FEINIU(1, "飞牛 NAS"),
        SUSPECT(2, "疑似 NAS（5666 端口开放）"),
    }

    data class Found(
        val ip: String,
        val confidence: Confidence,
        val latencyMs: Long,
    ) {
        val base: String get() = "http://$ip:$PORT"
        val title: String get() = "$ip:$PORT"
    }

    data class Segment(val localIp: String, val hosts: List<String>)

    /** IPv4 点分转 Long；非法返回 null。 */
    fun ipv4ToLong(ip: String): Long? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        var v = 0L
        for (p in parts) {
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) {
                return null
            }
            val n = p.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun longToIpv4(v: Long): String =
        listOf(24, 16, 8, 0).joinToString(".") { ((v shr it) and 0xFF).toString() }

    /**
     * 由本机 IP + 前缀长度生成待探主机：前缀比 /24 更宽时
     * 只取本机所在 /24；更窄时按实际子网。排除本机、网络
     * 地址与广播地址。非法输入返回空。
     */
    fun hostsFor(localIp: String, prefixLength: Int): List<String> {
        val ip = ipv4ToLong(localIp) ?: return emptyList()
        if (prefixLength !in 0..32) return emptyList()
        val prefix = maxOf(prefixLength, 24)
        if (prefix >= 31) return emptyList()
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val network = ip and mask
        val broadcast = network or (mask.inv() and 0xFFFFFFFFL)
        return ((network + 1) until broadcast)
            .filter { it != ip }
            .map { longToIpv4(it) }
    }

    /** 本机局域网网段（有线/Wi-Fi 优先，最多两个，网段去重）。 */
    fun localSegments(): List<Segment> {
        data class Cand(val name: String, val ip: String, val prefix: Int)
        val cands = mutableListOf<Cand>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                for (addr in iface.interfaceAddresses) {
                    val inet = addr.address as? Inet4Address ?: continue
                    if (!inet.isSiteLocalAddress) continue
                    val ip = inet.hostAddress ?: continue
                    cands += Cand(
                        iface.name.orEmpty().lowercase(), ip,
                        addr.networkPrefixLength.toInt(),
                    )
                }
            }
        }
        fun priority(name: String): Int = when {
            name.startsWith("eth") || name.startsWith("en") -> 0
            name.startsWith("wlan") || name.startsWith("wifi") -> 1
            name.startsWith("tun") || name.startsWith("ppp") ||
                name.startsWith("vpn") -> 3
            else -> 2
        }
        val seenNetworks = mutableSetOf<String>()
        val segments = mutableListOf<Segment>()
        for (c in cands.sortedWith(compareBy({ priority(it.name) }, { it.ip }))) {
            val hosts = hostsFor(c.ip, c.prefix)
            if (hosts.isEmpty()) continue
            // 同一 /24 只扫一次（双网卡同网段不重复探）
            val networkKey = hosts.first().substringBeforeLast('.')
            if (!seenNetworks.add(networkKey)) continue
            segments += Segment(c.ip, hosts)
            if (segments.size >= MAX_SEGMENTS) break
        }
        return segments
    }

    data class ProbeResponse(
        val status: Int,
        val location: String = "",
        val body: String = "",
    )

    /**
     * 飞牛形态判定（纯逻辑）：sys/config 响应出现飞牛特征
     * 才算 FEINIU；只有端口开放算 SUSPECT，不冒充已确认。
     */
    fun classifyFeiniu(ip: String, resp: ProbeResponse?): Confidence {
        if (resp == null) return Confidence.SUSPECT
        val loc = resp.location.lowercase()
        // 同主机 http:5666 -> https:5667 是飞牛网关标志性跳转
        if (resp.status in 300..399 && loc.contains(ip) &&
            (loc.contains(":5667") || loc.contains("/v/") ||
                loc.contains("/signin") || loc.contains("/login"))
        ) {
            return Confidence.FEINIU
        }
        val body = resp.body.lowercase()
        val markers = listOf(
            "nas_oauth", "app_id", "invalid sign", "trim-mc",
            "fnos", "飞牛", "trim nas", "\"code\"",
        )
        // JSON code 形态须同时有 msg/data 才认，防普通 JSON 服务误报
        val jsonShape = body.contains("\"code\"") &&
            (body.contains("\"msg\"") || body.contains("\"data\""))
        if (markers.any { it != "\"code\"" && body.contains(it) } || jsonShape) {
            return Confidence.FEINIU
        }
        return Confidence.SUSPECT
    }

    /**
     * fnStream 确认（纯逻辑）：配对路径只注册 POST，GET 回
     * 405 说明路由存在；404/200 SPA 壳都不确认。
     */
    fun isFnStreamPairRoute(resp: ProbeResponse?): Boolean =
        resp != null && resp.status == 405

    /** 结果排序：确认度优先，其次 IP 数值序；同 IP 去重留最可信。 */
    fun sortFound(found: List<Found>): List<Found> =
        found.groupBy { it.ip }
            .values.map { group -> group.minBy { it.confidence.rank } }
            .sortedWith(
                compareBy(
                    { it.confidence.rank },
                    { ipv4ToLong(it.ip) ?: Long.MAX_VALUE },
                ),
            )

    /**
     * 扫描全部网段，逐台回调进度与新发现（已排序快照）。
     * 取消协程即停（在途 socket 靠短超时收尾）。
     */
    suspend fun discover(
        segments: List<Segment> = localSegments(),
        onProgress: (done: Int, total: Int, found: List<Found>) -> Unit =
            { _, _, _ -> },
    ): List<Found> = withContext(Dispatchers.IO) {
        val hosts = segments.flatMap { it.hosts }.distinct()
        if (hosts.isEmpty()) {
            onProgress(0, 0, emptyList())
            return@withContext emptyList()
        }
        val semaphore = Semaphore(CONCURRENCY)
        val found = mutableListOf<Found>()
        var done = 0
        val lock = Any()
        coroutineScope {
            hosts.map { ip ->
                async {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        val hit = probe(ip)
                        synchronized(lock) {
                            done++
                            if (hit != null) found += hit
                            onProgress(done, hosts.size, sortFound(found))
                        }
                    }
                }
            }.awaitAll()
        }
        sortFound(found)
    }

    /** 探一台：5666 不通返回 null；通则认形态，候选再确认 fnStream。 */
    internal fun probe(ip: String): Found? {
        val t0 = System.currentTimeMillis()
        val config = httpGet(ip, "/v/api/v1/sys/config") ?: return null
        var confidence = classifyFeiniu(ip, config)
        if (confidence != Confidence.SUSPECT) {
            val pair = httpGet(ip, DevicePaths.PAIR_PATH)
            if (isFnStreamPairRoute(pair)) {
                confidence = Confidence.FNSTREAM
            }
        }
        return Found(ip, confidence, System.currentTimeMillis() - t0)
    }

    /**
     * 原始 HTTP GET（不跟重定向、不带凭证、限读 16KB）。
     * 连接不上返回 null；连上但响应不可解析返回 status=0，
     * 仍算端口开放的疑似候选。
     */
    internal fun httpGet(ip: String, path: String): ProbeResponse? {
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(ip, PORT), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            val req = "GET $path HTTP/1.1\r\nHost: $ip:$PORT\r\n" +
                "Accept: application/json\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
            val input = BufferedInputStream(socket.getInputStream())
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (total < buf.size) {
                val n = try {
                    input.read(buf, total, buf.size - total)
                } catch (_: Exception) {
                    break
                }
                if (n <= 0) break
                total += n
                // 头+少量 body 够判定，不等整页下完
                if (total >= 4096) break
            }
            parseResponse(String(buf, 0, total, Charsets.UTF_8))
        } catch (_: CancellationException) {
            throw CancellationException()
        } catch (_: Exception) {
            // 连接被拒/超时与连上后读失败要分开：socket 已连上
            // 说明端口开放，返回疑似；没连上返回 null。
            if (socket?.isConnected == true) ProbeResponse(0) else null
        } finally {
            runCatching { socket?.close() }
        }
    }

    /** 解析状态行 + Location + body（纯逻辑，可单测）。 */
    fun parseResponse(raw: String): ProbeResponse {
        val head = raw.substringBefore("\r\n\r\n", raw)
        val body = raw.substringAfter("\r\n\r\n", "")
        val status = head.lineSequence().firstOrNull()
            ?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
        var location = ""
        for (line in head.lineSequence().drop(1)) {
            if (line.startsWith("location:", ignoreCase = true)) {
                location = line.substringAfter(':').trim()
                break
            }
        }
        return ProbeResponse(status, location, body.take(8192))
    }
}
