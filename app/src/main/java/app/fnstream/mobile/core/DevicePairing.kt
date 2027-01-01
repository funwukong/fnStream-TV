package app.fnstream.mobile.core

import okhttp3.Interceptor
import org.json.JSONObject
import java.net.URI

/** 会话模式：原生飞牛账号令牌 / fnStream 服务端设备配对令牌。 */
enum class SessionMode { NATIVE, DEVICE }

/**
 * 设备配对契约（服务端按此实现，客户端不改）：
 * - POST {base}/v/api/ext/device/pair {code, device_name}
 *   -> {code:0,data:{device_token,account_name,is_admin}}
 * - 配对后原 /v/api/v1/<路径> 改 {base}/v/api/ext/device/api/v1/<路径>，
 *   原 /v/media/<路径> 改 {base}/v/api/ext/device/media/<路径>，
 *   即 /v/<rest> 统一改 /v/api/ext/device/<rest>，带设备令牌头。
 * - 响应里同主机 /v/... URL（海报、play_link、preset.m3u8 等）同样改写；
 *   第三方主机 URL 不改、不带设备令牌。
 */
object DevicePaths {
    const val PAIR_PATH = "/v/api/ext/device/pair"
    const val DEVICE_PREFIX = "/v/api/ext/device"
    const val HEADER = "X-FnStream-Device-Token"

    /**
     * 接口路径改写：设备模式 /v/<rest> -> /v/api/ext/device/<rest>，
     * 已带前缀不重复。在线海报原路径 /online/<tok>.jpg 不在 /v 下
     * （fnOS 网关只保证 /v 路由到影视后端，真机登录/播放正常而
     * 海报一直转即此形态），设备模式改走
     * /v/api/ext/device/online/<tok>.jpg 带设备令牌取图。
     */
    fun mapPath(path: String, mode: SessionMode): String {
        if (mode != SessionMode.DEVICE) return path
        val queryAt = path.indexOf('?')
        val pure = if (queryAt >= 0) path.substring(0, queryAt) else path
        val query = if (queryAt >= 0) path.substring(queryAt) else ""
        if (pure == DEVICE_PREFIX || pure.startsWith("$DEVICE_PREFIX/")) return path
        return when {
            pure.startsWith("/v/") ->
                DEVICE_PREFIX + pure.removePrefix("/v") + query
            pure.startsWith("/online/") -> DEVICE_PREFIX + pure + query
            else -> path
        }
    }

    /**
     * 把服务端返回的相对/绝对地址解析成可请求地址（设备模式改写同主机 /v/...）。
     * 第三方主机原样返回；data:/blob: 等非 http 形态原样返回。
     */
    fun resolve(base: String, raw: String?, mode: SessionMode): String {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty() || v == "null") return ""
        if (mode != SessionMode.DEVICE) return ServerUrl.resolve(base, v)
        val lower = v.lowercase()
        if (lower.startsWith("data:") || lower.startsWith("blob:")) return v
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return if (ServerUrl.sameHost(base, v)) rewriteAbsolute(base, v) else v
        }
        if (v.startsWith("//")) {
            val scheme = base.substringBefore("://", "http")
            val absolute = "$scheme:$v"
            return if (ServerUrl.sameHost(base, absolute)) {
                rewriteAbsolute(base, absolute)
            } else {
                absolute
            }
        }
        // 相对路径：/v/... 或 v/... 改写，其余按原 resolve 拼 base（含反代前缀）。
        val rel = "/" + v.trimStart('/')
        return base.trimEnd('/') + mapPath(rel, mode)
    }

    /**
     * 同主机绝对 URL：路径改写且 origin 归一到 base 的
     * scheme/host/port（1.0.15）。服务端返回 http://IP:5666 的
     * 海报/播放地址而 base 是 https://IP:5667 时，旧版保留
     * http origin 并带设备令牌明文发出；归一后令牌只走 base
     * origin，不降级。query/fragment 保留。
     */
    private fun rewriteAbsolute(base: String, url: String): String {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return url
        }
        val host = uri.host ?: return url
        var path = uri.rawPath.orEmpty()
        // 反代前缀：base 带 /fn 且 URL 路径以 /fn/v/ 开头时，前缀保留、只改 /v 段。
        val prefix = try {
            URI(base).rawPath.orEmpty().trimEnd('/')
        } catch (_: Exception) {
            ""
        }
        val stripped = if (prefix.isNotEmpty() && path.startsWith("$prefix/v/")) {
            path.removePrefix(prefix)
        } else {
            path
        }
        if (stripped == DEVICE_PREFIX ||
            stripped.startsWith("$DEVICE_PREFIX/")
        ) {
            return url
        }
        path = when {
            stripped.startsWith("/v/") ->
                (if (stripped === path) "" else prefix) +
                    DEVICE_PREFIX + stripped.removePrefix("/v")
            stripped.startsWith("/online/") ->
                (if (stripped === path) "" else prefix) +
                    DEVICE_PREFIX + stripped
            else -> return url
        }
        val baseUri = try { URI(base) } catch (_: Exception) { null }
        val outScheme = baseUri?.scheme?.lowercase()
            ?: uri.scheme?.lowercase() ?: "http"
        val outHost = baseUri?.host ?: host
        val hostPart = if (outHost.contains(':')) "[$outHost]" else outHost
        val outPort = baseUri?.port ?: uri.port
        return buildString {
            append(outScheme).append("://").append(hostPart)
            if (outPort != -1) append(':').append(outPort)
            append(path)
            if (!uri.rawQuery.isNullOrEmpty()) append('?').append(uri.rawQuery)
            if (!uri.rawFragment.isNullOrEmpty()) append('#').append(uri.rawFragment)
        }
    }

    /**
     * 鉴权头（纯逻辑，可单测）：只发给 NAS 同主机，第三方主机一律不带。
     * 设备模式只带设备令牌头（不冒充飞牛 Trim-MC-token/Authorization）；
     * mode=relay 是网关形态 cookie，非凭证。
     */
    fun authHeaders(session: Session, url: String): Map<String, String> {
        if (!ServerUrl.canSendToken(session.base, url)) return emptyMap()
        return when (session.mode) {
            SessionMode.DEVICE -> mapOf(
                HEADER to session.token,
                "Cookie" to "mode=relay",
            )
            SessionMode.NATIVE -> mapOf(
                "Authorization" to session.token,
                "Cookie" to "mode=relay; Trim-MC-token=${session.token}",
            )
        }
    }
}

/** 配对码归一化：去空白，须为 8 位（服务端生成，客户端不限制字符集）。 */
object PairCode {
    fun normalize(input: String): String = input.filterNot { it.isWhitespace() }
    fun isValid(input: String): Boolean = normalize(input).length == 8
}

/** 配对响应解析（纯逻辑，可单测）：缺 device_token 明确报错，不假装配对成功。 */
object PairResponse {
    fun parse(root: JSONObject, finalBase: String, deviceName: String): Session {
        val data = root.optJSONObject("data")
        val token = data?.optString("device_token").orEmpty()
        if (token.isEmpty()) {
            throw ApiException(ApiErrorKind.PARSE, "配对响应缺少 device_token")
        }
        val isAdmin = data?.optBoolean("is_admin", false) == true ||
            data?.optInt("is_admin", 0) == 1
        return Session(
            base = finalBase,
            username = data?.optString("account_name").orEmpty(),
            token = token,
            mode = SessionMode.DEVICE,
            isAdmin = isAdmin,
            deviceName = deviceName,
        )
    }
}

/**
 * 海报/播放数据源鉴权拦截器。必须以 network interceptor 挂载：
 * 每一跳（含重定向）都重新判定主机，跳到第三方主机时先剥掉已有
 * 鉴权头再放行，设备令牌/飞牛令牌绝不外泄到第三方。
 */
fun authInterceptor(session: Session): Interceptor = Interceptor { chain ->
    val request = chain.request()
    val builder = request.newBuilder()
        .header("User-Agent", FnApi.USER_AGENT)
        .removeHeader(DevicePaths.HEADER)
        .removeHeader("Authorization")
        .removeHeader("Cookie")
    DevicePaths.authHeaders(session, request.url.toString())
        .forEach { (name, value) -> builder.header(name, value) }
    if (!ServerUrl.canSendToken(session.base, request.url.toString())) {
        // 直连图床防盗链兜底：Referer 只给图床自身源站，不带 NAS 地址。
        builder.header(
            "Referer",
            "${request.url.scheme}://${request.url.host}/",
        )
    }
    chain.proceed(builder.build())
}

/**
 * 海报请求脱敏诊断计数：成功/失败/状态码/耗时分桶，只记计数
 * 不记 URL/query/令牌。区分「请求没发/被拒/回源慢/队列堵」：
 * 失败多为 401 是鉴权，耗时集中慢桶是回源/网关，计数不动是没发。
 */
object PosterDiag {
    private var ok = 0
    private var fail = 0
    private var directOk = 0
    private var directFail = 0
    private var proxyOk = 0
    private var proxyFail = 0
    private var placeholder = 0
    private var timeouts = 0
    private val byStatus = mutableMapOf<Int, Int>()
    private val buckets = IntArray(4) // <300ms / <1s / <3s / >=3s
    private var lastLogAt = 0L

    @Synchronized
    fun record(
        status: Int, elapsedMs: Long, failed: Boolean,
        direct: Boolean = false, isPlaceholder: Boolean = false,
        isTimeout: Boolean = false,
    ) {
        if (failed) fail++ else ok++
        if (direct) { if (failed) directFail++ else directOk++ }
        else { if (failed) proxyFail++ else proxyOk++ }
        if (isPlaceholder) placeholder++
        if (isTimeout) timeouts++
        byStatus[status] = (byStatus[status] ?: 0) + 1
        val idx = when {
            elapsedMs < 300 -> 0
            elapsedMs < 1000 -> 1
            elapsedMs < 3000 -> 2
            else -> 3
        }
        buckets[idx]++
        val now = System.currentTimeMillis()
        if (now - lastLogAt >= 10_000 && (ok + fail) > 0) {
            lastLogAt = now
            Diag.log("poster", summary())
        }
    }

    @Synchronized
    fun summary(): String =
        "海报 成功=$ok 失败=$fail 直连成=$directOk 直连败=$directFail" +
            " 代理成=$proxyOk 代理败=$proxyFail 占位=$placeholder 超时=$timeouts 状态=" +
            byStatus.entries.sortedBy { it.key }
                .joinToString(",") { "${it.key}:${it.value}" } +
            " 耗时<0.3s/${buckets[0]} <1s/${buckets[1]}" +
            " <3s/${buckets[2]} >=3s/${buckets[3]}"

    private val samples = mutableListOf<String>()
    private val results = mutableListOf<String>()
    @Synchronized fun sample(item: MediaItem, candidates: List<String>) {
        val line = "片=${item.displayTitle} 年=${item.year} 成人=${item.isAdult} 原始=${item.rawPoster.ifEmpty{"（无海报字段）"}} 候选=${candidates.size}:" +
            candidates.joinToString(" ; ") { maskUrl(it) }
        if (samples.none { it.startsWith("片=${item.displayTitle} ") } && samples.size < 3) samples += line
    }
    @Synchronized fun result(url: String, state: String) {
        val line = "${maskUrl(url)} -> $state"
        if (line !in results) { results += line; if (results.size > 12) results.removeAt(0) }
    }
    @Synchronized fun samplesText(): String =
        "海报诊断（前3条样本）\n" + samples.ifEmpty { listOf("（尚未浏览海报墙）") }.joinToString("\n") +
        "\n候选结果:\n" + results.ifEmpty { listOf("（无请求结果=请求未发出）") }.joinToString("\n") +
        "\n" + summary()
    fun maskUrl(u: String): String = try {
        val uri = java.net.URI(u); "${uri.scheme}://${uri.host}${uri.path?.take(28)}…(len=${u.length})"
    } catch (_: Exception) { u.take(40) + "…(len=${u.length})" }

    @Synchronized
    fun resetForTest() {
        ok = 0; fail = 0; directOk = 0; directFail = 0
        proxyOk = 0; proxyFail = 0; placeholder = 0; timeouts = 0
        byStatus.clear(); buckets.fill(0); lastLogAt = 0
    }
}

/** 海报诊断拦截器：计最终状态与耗时（不读 body、不记地址）。 */
fun posterDiagInterceptor(nasHost: String = ""): Interceptor = Interceptor { chain ->
    val started = System.currentTimeMillis()
    val direct = !chain.request().url.host.equals(nasHost, true)
    try {
        val response = chain.proceed(chain.request())
        val isPlaceholder =
            response.header("X-FnStream-Poster") == "placeholder"
        PosterDiag.record(
            response.code, System.currentTimeMillis() - started,
            failed = !response.isSuccessful || isPlaceholder,
            direct = direct, isPlaceholder = isPlaceholder,
        )
        response
    } catch (e: Exception) {
        PosterDiag.record(
            0, System.currentTimeMillis() - started, failed = true,
            direct = direct,
            isTimeout = e is java.net.SocketTimeoutException ||
                e is java.io.InterruptedIOException,
        )
        throw e
    }
}
