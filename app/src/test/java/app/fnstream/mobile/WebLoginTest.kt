package app.fnstream.mobile

import app.fnstream.mobile.core.WebOAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLoginTest {

    @Test
    fun webOriginUpgradesLan5666ToHttps5667() {
        assertEquals(
            "https://192.168.1.10:5667",
            WebOAuth.webOrigin("http://192.168.1.10:5666"),
        )
        assertEquals(
            "https://nas.local:5667/fn",
            WebOAuth.webOrigin("http://nas.local:5666/fn"),
        )
        // 非 5666 入口原样保留，避免改坏反代/自有域名
        assertEquals(
            "https://example.com/fn",
            WebOAuth.webOrigin("https://example.com/fn"),
        )
        assertEquals(
            "http://nas.local:8080",
            WebOAuth.webOrigin("http://nas.local:8080"),
        )
    }

    @Test
    fun displayUrlStripsQuerySecrets() {
        val shown = WebOAuth.displayUrl(
            "https://192.168.1.10:5667/v/oauth/result?code=secret-code&token=secret"
        )
        assertEquals("https://192.168.1.10:5667/v/oauth/result", shown)
        assertFalse(shown.contains("secret"))
        assertEquals("（无）", WebOAuth.displayUrl(null))
        assertEquals("about:blank", WebOAuth.displayUrl("about:blank?x=1"))
    }

    @Test
    fun sanitizeDiagnosticMasksSecrets() {
        val out = WebOAuth.sanitizeDiagnostic(
            "ERROR fetch failed code=abc123 token=xyz \"password\":\"p@ss\" line2\nnext"
        )
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("xyz"))
        assertFalse(out.contains("p@ss"))
        assertTrue(out.contains("code=***"))
    }

    @Test
    fun sslProceedDecision() {
        val pin = "AA:BB"
        // 指纹一致放行
        assertTrue(WebOAuth.shouldProceedSsl("192.168.1.10", "192.168.1.10", pin, pin, false))
        // 指纹不一致不放行（走弹窗）
        assertFalse(WebOAuth.shouldProceedSsl("192.168.1.10", "192.168.1.10", "CC:DD", pin, true))
        // 指纹读不到 + 原生预检已验证 + 有 pin 才放行（0.1.3 黑屏修复核心）
        assertTrue(WebOAuth.shouldProceedSsl("192.168.1.10", "192.168.1.10", "", pin, true))
        // 指纹读不到且未预检/无 pin 不放行
        assertFalse(WebOAuth.shouldProceedSsl("192.168.1.10", "192.168.1.10", "", pin, false))
        assertFalse(WebOAuth.shouldProceedSsl("192.168.1.10", "192.168.1.10", "", null, true))
        // 外站永不放行
        assertFalse(WebOAuth.shouldProceedSsl("evil.example", "192.168.1.10", pin, pin, true))
    }
}
