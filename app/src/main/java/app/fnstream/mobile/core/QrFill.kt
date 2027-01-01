package app.fnstream.mobile.core

import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 扫码填写（0.2.1）：电视起临时 HTTP 服务显示二维码，手机连同一
 * 局域网扫码打开填写页，提交后电视自动填入。安全口径：
 * 一次性随机 token（一次一用）、5 分钟过期、只绑局域网 IP、
 * 只接受局域网来源、填完/过期/取消即关服务。填写内容不记日志。
 */
object QrFill {
    const val TTL_MS = 5 * 60 * 1000L
    const val MAX_VALUE_LENGTH = 8192

    fun newToken(): String {
        val bytes = ByteArray(18)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun buildUrl(lanIp: String, port: Int, token: String): String =
        "http://$lanIp:$port/?t=$token"

    /** 私有局域网 IPv4：10/8、172.16/12、192.168/16。 */
    fun isPrivateLanIp(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it !in 0..255 }) return false
        return when {
            nums[0] == 10 -> true
            nums[0] == 172 && nums[1] in 16..31 -> true
            nums[0] == 192 && nums[1] == 168 -> true
            else -> false
        }
    }

    /** 从候选地址里挑局域网 IP：优先 192.168，其次 10，再 172.16/12。 */
    fun pickLanIp(candidates: List<String>): String? {
        val lan = candidates.filter { isPrivateLanIp(it) }
        return lan.firstOrNull { it.startsWith("192.168.") }
            ?: lan.firstOrNull { it.startsWith("10.") }
            ?: lan.firstOrNull()
    }

    /** 本机局域网 IP（枚举网卡），没有返回 null 由界面明示。 */
    fun localLanIp(): String? {
        val candidates = mutableListOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { candidates += it }
                    }
                }
            }
        }
        return pickLanIp(candidates)
    }

    fun htmlEscape(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    /** 解析 application/x-www-form-urlencoded 表单体。 */
    fun parseForm(body: String): Map<String, String> {
        if (body.isBlank()) return emptyMap()
        return body.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx < 0) return@mapNotNull null
            val key = runCatching {
                URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            }.getOrDefault("")
            val value = runCatching {
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            }.getOrDefault("")
            if (key.isEmpty()) null else key to value
        }.toMap()
    }

    fun parseQueryToken(query: String?): String =
        parseForm(query.orEmpty())["t"].orEmpty()

    /** 手机填写页：大输入框适合粘贴长订阅地址。 */
    fun formPage(label: String, token: String): String {
        val safeLabel = htmlEscape(label)
        return """
<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>填写到电视</title><style>
body{font-family:sans-serif;background:#06231a;color:#f2f7fb;margin:0;padding:24px}
h2{font-size:22px} p{color:#a9bccb;line-height:1.6}
textarea{width:100%;box-sizing:border-box;font-size:18px;padding:14px;border-radius:12px;
border:1px solid #3ee6a8;background:#0b3527;color:#fff}
button{width:100%;margin-top:16px;padding:16px;font-size:20px;border:0;border-radius:12px;
background:#0b6b3a;color:#fff}
</style></head><body>
<h2>填写「$safeLabel」到电视</h2>
<p>在下面粘贴或输入内容，点发送后电视会自动填入。此页面只能用一次，
5 分钟后失效；请只在自家可信局域网使用。</p>
<form method="post" action="/fill">
<input type="hidden" name="t" value="${htmlEscape(token)}">
<textarea name="value" rows="4" autofocus
placeholder="在此粘贴或输入"></textarea>
<button type="submit">发送到电视</button>
</form></body></html>
""".trimIndent()
    }

    /** 订阅双框填写页：微信扫码后出现订阅名称 + 订阅地址两个输入框。 */
    fun subscriptionFormPage(token: String): String {
        return """
<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>添加订阅到电视</title><style>
body{font-family:sans-serif;background:#06231a;color:#f2f7fb;margin:0;padding:24px}
h2{font-size:22px} p{color:#a9bccb;line-height:1.6}
label{display:block;margin:18px 0 8px;font-size:17px}
input,textarea{width:100%;box-sizing:border-box;font-size:18px;padding:14px;
border-radius:12px;border:1px solid #3ee6a8;background:#0b3527;color:#fff}
button{width:100%;margin-top:20px;padding:16px;font-size:20px;border:0;
border-radius:12px;background:#0b6b3a;color:#fff}
</style></head><body>
<h2>添加订阅到电视</h2>
<p>填好订阅名称和订阅地址，点发送后电视会自动保存。此页面只能用一次，
5 分钟后失效；请只在自家可信局域网使用。</p>
<form method="post" action="/fill">
<input type="hidden" name="t" value="${htmlEscape(token)}">
<label for="name">订阅名称</label>
<input id="name" name="name" type="text" autofocus
placeholder="如：我的直播订阅（可空）">
<label for="url">订阅地址</label>
<textarea id="url" name="url" rows="4"
placeholder="在此粘贴订阅地址"></textarea>
<button type="submit">发送到电视保存</button>
</form></body></html>
""".trimIndent()
    }

    /**
     * 连接飞牛双框填写页（1.0.25 一次扫码）：NAS 地址 +
     * 配对码（令牌）一起填，推送后电视直接配对登录，
     * 不再地址扫一次、配对码再扫一次。
     */
    fun connectFormPage(token: String): String {
        return """
<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>连接飞牛到电视</title><style>
body{font-family:sans-serif;background:#06231a;color:#f2f7fb;margin:0;padding:24px}
h2{font-size:22px} p{color:#a9bccb;line-height:1.6}
label{display:block;margin:18px 0 8px;font-size:17px}
input{width:100%;box-sizing:border-box;font-size:18px;padding:14px;
border-radius:12px;border:1px solid #3ee6a8;background:#0b3527;color:#fff}
button{width:100%;margin-top:20px;padding:16px;font-size:20px;border:0;
border-radius:12px;background:#0b6b3a;color:#fff}
</style></head><body>
<h2>连接飞牛到电视</h2>
<p>一次填好 NAS 地址和配对码（令牌），点发送后电视直接
配对登录；如弹出证书信任，在电视上按遥控 OK 信任。
此页面只能用一次，5 分钟后失效；请只在自家可信局域网使用。</p>
<form method="post" action="/fill">
<input type="hidden" name="t" value="${htmlEscape(token)}">
<label for="address">NAS 地址（IP 或域名）</label>
<input id="address" name="address" type="text" autofocus
placeholder="如 192.168.1.10">
<label for="code">配对码（令牌，管理台「设备配对」生成的 8 位）</label>
<input id="code" name="code" type="text" autocomplete="off"
placeholder="8 位配对码">
<button type="submit">发送到电视并登录</button>
</form></body></html>
""".trimIndent()
    }

    fun donePage(): String = """
<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>已发送</title><style>
body{font-family:sans-serif;background:#06231a;color:#f2f7fb;margin:0;padding:32px;text-align:center}
</style></head><body><h2>已发送到电视</h2>
<p>电视已自动填入，可以关闭此页面了。</p></body></html>
""".trimIndent()

    fun errorPage(message: String): String = """
<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>无法填写</title><style>
body{font-family:sans-serif;background:#06231a;color:#f2f7fb;margin:0;padding:32px;text-align:center}
</style></head><body><h2>无法填写</h2><p>${htmlEscape(message)}</p>
<p>请回到电视重新点「扫码」生成新的二维码。</p></body></html>
""".trimIndent()
}

/**
 * 一次性填写会话：token 校验 + 过期 + 一次一用（纯逻辑可单测）。
 */
class QrFillSession(
    val token: String,
    val expiresAtMs: Long,
) {
    @Volatile
    var used: Boolean = false
        private set

    fun isExpired(nowMs: Long): Boolean = nowMs > expiresAtMs

    fun tokenMatches(presented: String): Boolean {
        if (presented.isEmpty() || presented.length != token.length) {
            return false
        }
        return MessageDigest.isEqual(
            presented.toByteArray(Charsets.UTF_8),
            token.toByteArray(Charsets.UTF_8),
        )
    }

    /** 校验并消费：成功返回 true 且之后任何提交都失败。 */
    @Synchronized
    fun tryConsume(presented: String, nowMs: Long): Boolean {
        if (used || isExpired(nowMs) || !tokenMatches(presented)) {
            return false
        }
        used = true
        return true
    }

    fun remainingMs(nowMs: Long): Long =
        (expiresAtMs - nowMs).coerceAtLeast(0)
}

/**
 * 临时 HTTP 服务：随机端口，只绑局域网 IP，只接受局域网来源。
 * GET /?t=token 出填写页；POST /fill 提交后回调并自关。
 */
class QrFillServer(
    private val label: String,
    private val onValue: (String) -> Unit,
    private val onExpired: () -> Unit = {},
    private val ttlMs: Long = QrFill.TTL_MS,
    /** 订阅双框模式：手机页名称+地址两框，回调 onPair(name,url)。 */
    private val subscriptionMode: Boolean = false,
    /** 连接双框模式：手机页地址+配对码两框，回调 onPair(address,code)。 */
    private val connectMode: Boolean = false,
    private val onPair: (String, String) -> Unit = { _, _ -> },
) {
    val session = QrFillSession(
        QrFill.newToken(),
        System.currentTimeMillis() + ttlMs,
    )

    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private var thread: Thread? = null

    var url: String = ""
        private set

    /** 启动成功返回二维码 URL；无局域网 IP 返回 null。 */
    fun start(): String? {
        val lanIp = QrFill.localLanIp() ?: return null
        val socket = ServerSocket(0, 5, InetAddress.getByName(lanIp))
        serverSocket = socket
        socket.soTimeout = 1000
        url = QrFill.buildUrl(lanIp, socket.localPort, session.token)
        running = true
        thread = Thread({ acceptLoop(socket) }, "qr-fill").apply {
            isDaemon = true
            start()
        }
        Diag.log("qr", "扫码填写服务已启动（局域网，5 分钟过期）")
        return url
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            if (session.isExpired(System.currentTimeMillis())) {
                Diag.log("qr", "扫码填写已过期，服务关闭")
                stop()
                onExpired()
                return
            }
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                continue // soTimeout 轮询过期/停止
            }
            Thread({ handle(client) }, "qr-fill-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { conn ->
            runCatching {
                conn.soTimeout = 5000
                val remote = conn.inetAddress?.hostAddress.orEmpty()
                if (!QrFill.isPrivateLanIp(remote)) {
                    respond(conn, 403, QrFill.errorPage("只允许局域网设备填写"))
                    return
                }
                val input = BufferedInputStream(conn.getInputStream())
                val header = readHeader(input) ?: return
                val lines = header.split("\r\n")
                val requestLine = lines.firstOrNull().orEmpty()
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val target = parts[1]
                val path = target.substringBefore('?')
                val query = target.substringAfter('?', "")
                val contentLength = lines.firstOrNull {
                    it.startsWith("Content-Length:", true)
                }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                when {
                    method == "GET" && path == "/" -> {
                        val now = System.currentTimeMillis()
                        if (session.used || session.isExpired(now) ||
                            !session.tokenMatches(QrFill.parseQueryToken(query))
                        ) {
                            respond(
                                conn, 403,
                                QrFill.errorPage("二维码已失效或已使用"),
                            )
                        } else {
                            respond(
                                conn, 200,
                                if (connectMode) {
                                    QrFill.connectFormPage(session.token)
                                } else if (subscriptionMode) {
                                    QrFill.subscriptionFormPage(session.token)
                                } else {
                                    QrFill.formPage(label, session.token)
                                },
                            )
                        }
                    }
                    method == "POST" && path == "/fill" -> {
                        if (contentLength <= 0 ||
                            contentLength > QrFill.MAX_VALUE_LENGTH * 3 + 1024
                        ) {
                            respond(conn, 413, QrFill.errorPage("内容太长"))
                            return
                        }
                        val bodyBytes = ByteArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = input.read(bodyBytes, read, contentLength - read)
                            if (n < 0) break
                            read += n
                        }
                        val form = QrFill.parseForm(
                            String(bodyBytes, 0, read, Charsets.UTF_8)
                        )
                        val value = form["value"].orEmpty()
                            .take(QrFill.MAX_VALUE_LENGTH)
                        val subName = form["name"].orEmpty().trim()
                            .take(200)
                        val subUrl = form["url"].orEmpty().trim()
                            .take(QrFill.MAX_VALUE_LENGTH)
                        val connAddress = form["address"].orEmpty()
                            .trim().take(500)
                        val connCode = form["code"].orEmpty()
                            .trim().take(64)
                        if (!session.tryConsume(
                                form["t"].orEmpty(),
                                System.currentTimeMillis(),
                            )
                        ) {
                            respond(
                                conn, 403,
                                QrFill.errorPage("二维码已失效或已使用"),
                            )
                            return
                        }
                        respond(conn, 200, QrFill.donePage())
                        Diag.log(
                            "qr",
                            "扫码填写已提交（" +
                                "${(if (subscriptionMode) subUrl else value).length}" +
                                " 字符），服务关闭",
                        )
                        stop()
                        if (connectMode) {
                            // 配对码不进日志，只回调电视直接登录
                            onPair(connAddress, connCode)
                        } else if (subscriptionMode) {
                            onPair(subName, subUrl)
                        } else {
                            onValue(value)
                        }
                    }
                    else -> respond(conn, 404, QrFill.errorPage("页面不存在"))
                }
            }
        }
    }

    private fun readHeader(input: BufferedInputStream): String? {
        val buf = StringBuilder()
        var matched = 0
        while (buf.length < 16384) {
            val b = input.read()
            if (b < 0) break
            buf.append(b.toChar())
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return buf.toString()
        }
        return if (buf.isEmpty()) null else buf.toString()
    }

    private fun respond(conn: Socket, code: Int, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            403 -> "Forbidden"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Error"
        }
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val out = conn.getOutputStream()
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }
}
