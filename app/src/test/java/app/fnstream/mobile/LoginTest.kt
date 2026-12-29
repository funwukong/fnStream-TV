package app.fnstream.mobile

import app.fnstream.mobile.core.ApiErrorKind
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.WebOAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginTest {

    @Test
    fun loginBodyShape() {
        val body = FnApi.loginBody("  user  ", " p@ss ")
        assertEquals("trimemedia-web", body.getString("app_name"))
        assertEquals("user", body.getString("username"))
        // 密码原样不 trim，避免改动真实密码
        assertEquals(" p@ss ", body.getString("password"))
    }

    @Test
    fun passwordErrorShowsServerCodeMsg() {
        val e = ApiException(
            ApiErrorKind.PASSWORD, "Password Incorrect",
            httpCode = 200, serverCode = -1,
        )
        val msg = e.userMessage()
        assertTrue(msg.contains("code=-1"))
        assertTrue(msg.contains("Password Incorrect"))
        assertTrue(msg.contains("网页授权"))
    }

    @Test
    fun appIdFromConfigShapes() {
        assertEquals(
            "abc",
            WebOAuth.appIdFromConfig(
                """{"code":0,"data":{"nas_oauth":{"app_id":"abc"}}}"""
            ),
        )
        assertEquals(
            "xyz",
            WebOAuth.appIdFromConfig("""{"nas_oauth":{"app_id":"xyz"}}"""),
        )
        assertEquals("", WebOAuth.appIdFromConfig("""{"code":-1,"msg":"no"}"""))
        assertEquals("", WebOAuth.appIdFromConfig("not json"))
    }

    @Test
    fun tokenFromAuthShapes() {
        assertEquals(
            "t1",
            WebOAuth.tokenFromAuth("""{"code":0,"data":{"token":"t1"}}"""),
        )
        assertEquals(
            "t2",
            WebOAuth.tokenFromAuth("""{"data":{"access_token":"t2"}}"""),
        )
        assertEquals("", WebOAuth.tokenFromAuth("""{"code":-1,"msg":"denied"}"""))
    }

    @Test
    fun signinUrlAndOauthCode() {
        val url = WebOAuth.signinUrl("https://nas.local:5667", "app id")
        assertTrue(url.startsWith("https://nas.local:5667/signin?client_id=app+id"))
        assertTrue(url.contains("redirect_uri=https%3A%2F%2Fnas.local%3A5667%2Fv%2Foauth%2Fresult"))
        assertEquals(
            "code123",
            WebOAuth.oauthCodeFromUrl("https://nas.local:5667/v/oauth/result?code=code123"),
        )
        assertEquals("", WebOAuth.oauthCodeFromUrl("https://nas.local:5667/signin"))
        assertEquals(
            "https://nas.local:5667",
            WebOAuth.originOf("https://nas.local:5667/v/oauth/result?code=x"),
        )
    }

    @Test
    fun codeMsgSummaryNoToken() {
        val s = WebOAuth.codeMsgSummary(
            """{"code":-1,"msg":"denied","data":{"token":"secret-token"}}"""
        )
        assertTrue(s.contains("code=-1"))
        assertTrue(!s.contains("secret-token"))
    }
}
