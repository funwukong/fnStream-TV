package app.fnstream.mobile

import app.fnstream.mobile.core.ApiErrorKind
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.CertInfo
import app.fnstream.mobile.core.CertPin
import app.fnstream.mobile.core.CertReason
import app.fnstream.mobile.core.FnApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread

/**
 * 证书信任回归：真机形态为飞牛 5667 证书链正规、签给 fnos.net 域名，
 * 用局域网 IP 访问主机名对不上。旧版只接握手异常，主机名不匹配抛
 * SSLPeerUnverifiedException 英文原文且不弹信任框。
 * 本地用测试 CA 签两张错主机名证书（src/test/resources，测试专用），
 * CA 注入 JVM 默认信任库模拟「链正规」，真 TLS 复现全链。
 */
class CertTrustTest {

    companion object {
        // 测试证书指纹（生成时记录，与 resources 内 leaf1/leaf2 对应）
        private const val FP1 =
            "BD:12:61:21:6E:08:DC:0D:C9:00:4D:9E:44:88:B0:06:BA:FC:D3:CA:E2:54:63:73:9F:A2:45:D3:8F:6D:BA:29"
        private const val FP2 =
            "10:C7:A1:E9:00:EC:DD:05:88:64:4F:9C:E2:EB:22:CA:B9:7A:6E:83:2C:AE:01:21:F6:15:3A:60:EA:58:3D:94"

        @JvmStatic
        @BeforeClass
        fun trustTestCa() {
            val url = javaClass.getResource("/ca-trust.p12")
                ?: error("missing test resource ca-trust.p12")
            System.setProperty("javax.net.ssl.trustStore", File(url.toURI()).absolutePath)
            System.setProperty("javax.net.ssl.trustStorePassword", "changeit")
            System.setProperty("javax.net.ssl.trustStoreType", "PKCS12")
        }
    }

    /** 极简 TLS mock：任何请求回登录成功 JSON。 */
    private class TlsMock(resource: String) {
        private val serverSocket: SSLServerSocket
        val base: String
        @Volatile private var running = true

        init {
            val ks = KeyStore.getInstance("PKCS12")
            javaClass.getResourceAsStream(resource).use {
                ks.load(it, "changeit".toCharArray())
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, "changeit".toCharArray())
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(kmf.keyManagers, null, null)
            serverSocket = ctx.serverSocketFactory
                .createServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
                    as SSLServerSocket
            base = "https://127.0.0.1:${serverSocket.localPort}"
            thread(isDaemon = true) {
                while (running) {
                    val client = try { serverSocket.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) {
                        try {
                            client.use { c ->
                                val input = c.getInputStream().buffered()
                                var matched = 0
                                var len = 0
                                val head = StringBuilder()
                                while (matched < 4) {
                                    val b = input.read()
                                    if (b == -1) return@use
                                    head.append(b.toChar())
                                    matched = when {
                                        matched == 0 && b == '\r'.code -> 1
                                        matched == 1 && b == '\n'.code -> 2
                                        matched == 2 && b == '\r'.code -> 3
                                        matched == 3 && b == '\n'.code -> 4
                                        else -> 0
                                    }
                                }
                                head.toString().split("\r\n").forEach { line ->
                                    if (line.lowercase().startsWith("content-length:")) {
                                        len = line.substringAfter(':').trim().toIntOrNull() ?: 0
                                    }
                                }
                                if (len > 0) input.readNBytes(len)
                                val body = """{"code":0,"data":{"token":"test-token"}}"""
                                val bytes = body.toByteArray()
                                c.getOutputStream().apply {
                                    write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray()
                                    )
                                    write(bytes)
                                    flush()
                                }
                            }
                        } catch (_: Exception) {
                            // 客户端拒绝证书时握手失败，属预期
                        }
                    }
                }
            }
        }

        fun close() {
            running = false
            try { serverSocket.close() } catch (_: Exception) { }
        }
    }

    @Test
    fun pinDecide() {
        assertTrue(CertPin.allow(true, FP1, null))          // 主机名对得上直接放行
        assertTrue(CertPin.allow(false, FP1, FP1))          // 对不上但 pin 一致放行
        assertFalse(CertPin.allow(false, FP1, null))        // 无 pin（未确认/已取消）拒绝
        assertFalse(CertPin.allow(false, FP2, FP1))         // 证书变化拒绝，重新弹窗
        assertFalse(CertPin.allow(false, "", FP1))          // 无叶子信息拒绝
    }

    @Test
    fun extractCn() {
        assertEquals("other1.example", CertInfo.extractCn("CN=other1.example"))
        assertEquals("a.example", CertInfo.extractCn("O=Org, CN=a.example, C=CN"))
        assertEquals("", CertInfo.extractCn("O=Org, C=CN"))
    }

    @Test
    fun hostnameMismatchPromptsWithCertInfo() = runBlocking {
        val server = TlsMock("/leaf1.p12")
        try {
            val api = FnApi { null }
            try {
                api.login(server.base, "user", "pass")
                fail("主机名对不上且无 pin 应拒绝并走信任弹窗")
            } catch (e: ApiException) {
                assertEquals(ApiErrorKind.CERT, e.kind)
                assertEquals(CertReason.HOSTNAME_MISMATCH, e.certReason)
                assertEquals("127.0.0.1", e.certHost)
                assertEquals(FP1, e.certFingerprint)
                assertEquals("other1.example", e.certCn)
                assertTrue(e.certSans.contains("*.other1.example"))
                assertFalse(e.userMessage().contains("not verified"))
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun trustedPinAllowsLogin() = runBlocking {
        val server = TlsMock("/leaf1.p12")
        try {
            val api = FnApi { FP1 }
            val session = api.login(server.base, "user", "pass")
            assertEquals("test-token", session.token)
        } finally {
            server.close()
        }
    }

    @Test
    fun changedCertPromptsAgain() = runBlocking {
        // 已 pin 旧证书，服务端换新证书：必须拒绝并带新指纹重新弹窗
        val server = TlsMock("/leaf2.p12")
        try {
            val api = FnApi { FP1 }
            try {
                api.login(server.base, "user", "pass")
                fail("证书变化应拒绝")
            } catch (e: ApiException) {
                assertEquals(ApiErrorKind.CERT, e.kind)
                assertEquals(FP2, e.certFingerprint)
                assertEquals("other2.example", e.certCn)
            }
        } finally {
            server.close()
        }
    }
}
