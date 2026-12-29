package app.fnstream.mobile

import app.fnstream.mobile.core.ApiErrorKind
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.CookieJar
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.RedirectTracker
import app.fnstream.mobile.core.ServerUrl
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 登录重定向回归：本地 mock 服务器复现真机形态。
 * 旧实现只取 Location 的 path 回原 base 重发，5666→5667/https 跳转必循环。
 */
class RedirectTest {

    /** 极简 mock HTTP 服务器（原始 Socket，Android 单测类路径无 com.sun.httpserver）。 */
    class MockServer(
        private val handler: (method: String, path: String,
                              headers: Map<String, String>, body: String) -> Resp
    ) {
        data class Resp(val code: Int, val body: String = "",
                        val headers: Map<String, String> = emptyMap())

        private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        val base: String get() = "http://127.0.0.1:$port"
        @Volatile private var running = true

        init {
            thread(isDaemon = true) {
                while (running) {
                    val client = try { socket.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { handle(client) }
                }
            }
        }

        private fun handle(client: Socket) {
            client.use { c ->
                val input = c.getInputStream().buffered()
                val head = StringBuilder()
                var matched = 0
                while (true) {
                    val b = input.read()
                    if (b == -1) return
                    head.append(b.toChar())
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        else -> 0
                    }
                    if (matched == 4) break
                }
                val lines = head.toString().split("\r\n")
                val parts = lines[0].split(" ")
                val headers = lines.drop(1).mapNotNull {
                    val i = it.indexOf(':')
                    if (i > 0) it.substring(0, i).trim().lowercase() to
                        it.substring(i + 1).trim() else null
                }.toMap()
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                val body = if (len > 0) String(input.readNBytes(len)) else ""
                val resp = handler(parts[0], parts.getOrElse(1) { "/" }, headers, body)
                val out = c.getOutputStream()
                val sb = StringBuilder("HTTP/1.1 ${resp.code} X\r\n")
                resp.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
                val bytes = resp.body.toByteArray()
                sb.append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                out.write(sb.toString().toByteArray())
                out.write(bytes)
                out.flush()
            }
        }

        fun stop() {
            running = false
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun loginBody() = JSONObject()
        .put("app_name", "trimemedia-web").put("username", "u").put("password", "p")

    @Test
    fun resolveRedirectKeepsSchemeAndPort() {
        val (base, path) = ServerUrl.resolveRedirect(
            "http://192.168.1.10:5666", "/v/api/v1/login",
            "https://192.168.1.10:5667/v/api/v1/login"
        )!!
        assertEquals("https://192.168.1.10:5667", base)
        assertEquals("/v/api/v1/login", path)
    }

    @Test
    fun resolveRedirectRelativeAndPrefix() {
        val (b1, p1) = ServerUrl.resolveRedirect(
            "http://nas:5666", "/v/api/v1/login", "/v/api/v1/login2?x=1"
        )!!
        assertEquals("http://nas:5666", b1)
        assertEquals("/v/api/v1/login2?x=1", p1)
        val (b2, p2) = ServerUrl.resolveRedirect(
            "https://example.com/fn", "/v/api/v1/login",
            "https://example.com/fn/v/api/v1/login"
        )!!
        assertEquals("https://example.com/fn", b2)
        assertEquals("/v/api/v1/login", p2)
        assertEquals(null, ServerUrl.resolveRedirect("http://nas", "/v", "ftp://x/y"))
    }

    @Test
    fun trackerDetectsLoop() {
        val t = RedirectTracker()
        assertFalse(t.record("POST", "http://nas:5666", "/v/api/v1/login"))
        assertFalse(t.record("POST", "https://nas:5667", "/v/api/v1/login"))
        assertTrue(t.record("POST", "http://nas:5666", "/v/api/v1/login?sig=secret"))
        assertFalse(t.chain.joinToString().contains("secret"))
    }

    @Test
    fun cookieJarCaptureAndHeader() {
        val jar = CookieJar()
        jar.capture("NAS", listOf("gw=abc; Path=/; HttpOnly", "mode=other; Path=/"))
        val h = jar.header("nas", "tok123")
        assertTrue(h.startsWith("mode=relay"))
        assertTrue(h.contains("Trim-MC-token=tok123"))
        assertTrue(h.contains("gw=abc"))
        assertFalse(h.contains("mode=other"))
        jar.capture("nas", listOf("gw=; Max-Age=0; Path=/"))
        assertFalse(jar.header("nas", "").contains("gw="))
    }

    /** 真机形态：5666 跳同主机另一端口（模拟 https 5667），旧实现循环，新实现跟随并回写 base。 */
    @Test
    fun loginFollowsSameHostPortRedirect() = runBlocking {
        var seenMethod = ""
        var seenBody = ""
        val srvB = MockServer { method, _, _, body ->
            seenMethod = method
            seenBody = body
            MockServer.Resp(200, """{"code":0,"data":{"token":"tok-1"}}""")
        }
        val srvA = MockServer { _, _, _, _ ->
            MockServer.Resp(302, headers = mapOf("Location" to "${srvB.base}/v/api/v1/login"))
        }
        try {
            val session = FnApi { null }.login(srvA.base, "u", "p")
            assertEquals("tok-1", session.token)
            assertEquals(srvB.base, session.base)
            assertEquals("POST", seenMethod)
            assertTrue(seenBody.contains("\"password\":\"p\""))
        } finally {
            srvA.stop(); srvB.stop()
        }
    }

    /** 网关形态：Set-Cookie 后 302 回同地址，带回 Cookie 才放行。 */
    @Test
    fun loginReplaysGatewayCookie() = runBlocking {
        val srv = MockServer { _, _, headers, _ ->
            if (headers["cookie"].orEmpty().contains("gw=pass")) {
                MockServer.Resp(200, """{"code":0,"data":{"token":"tok-2"}}""")
            } else {
                MockServer.Resp(
                    302,
                    headers = mapOf(
                        "Location" to "/v/api/v1/login",
                        "Set-Cookie" to "gw=pass; Path=/",
                    )
                )
            }
        }
        try {
            val session = FnApi { null }.login(srv.base, "u", "p")
            assertEquals("tok-2", session.token)
            assertEquals(srv.base, session.base)
        } finally {
            srv.stop()
        }
    }

    /** 永远跳回同地址：判循环并带脱敏跳链，不无限重试。 */
    @Test
    fun loginLoopDetectedWithChain() = runBlocking {
        val srv = MockServer { _, _, _, _ ->
            MockServer.Resp(302, headers = mapOf("Location" to "/v/api/v1/login?sig=secret"))
        }
        try {
            FnApi { null }.login(srv.base, "u", "p")
            fail("应抛重定向循环")
        } catch (e: ApiException) {
            assertEquals(ApiErrorKind.REDIRECT, e.kind)
            assertTrue(e.message!!.contains("重定向循环"))
            assertTrue(e.message!!.contains("/v/api/v1/login"))
            assertFalse(e.message!!.contains("secret"))
        } finally {
            srv.stop()
        }
    }

    /** 跨主机重定向拦截，密码不外发。 */
    @Test
    fun loginCrossHostRedirectBlocked() = runBlocking {
        var otherHit = false
        val srvB = MockServer { _, _, _, _ -> otherHit = true; MockServer.Resp(200, "{}") }
        val srvA = MockServer { _, _, _, _ ->
            MockServer.Resp(
                302,
                headers = mapOf(
                    "Location" to "http://localhost:${srvB.port}/v/api/v1/login"
                )
            )
        }
        try {
            FnApi { null }.login(srvA.base, "u", "p")
            fail("应拦截跨主机重定向")
        } catch (e: ApiException) {
            assertEquals(ApiErrorKind.REDIRECT, e.kind)
            assertTrue(e.message!!.contains("其它主机"))
            assertFalse(otherHit)
        } finally {
            srvA.stop(); srvB.stop()
        }
    }

    /** 307 相对 Location 保留 POST 与 body。 */
    @Test
    fun redirect307KeepsPostBody() = runBlocking {
        var secondBody = ""
        val srv = MockServer { _, path, _, body ->
            if (path == "/v/api/v1/login") {
                MockServer.Resp(307, headers = mapOf("Location" to "login-real"))
            } else {
                secondBody = body
                MockServer.Resp(200, """{"code":0,"data":{"token":"tok-3"}}""")
            }
        }
        try {
            val session = FnApi { null }.login(srv.base, "u", "p")
            assertEquals("tok-3", session.token)
            assertTrue(secondBody.contains("\"username\":\"u\""))
        } finally {
            srv.stop()
        }
    }
}
