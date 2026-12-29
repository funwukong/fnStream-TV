package app.fnstream.mobile

import app.fnstream.mobile.core.ApiErrorKind
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.DevicePaths
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.PairCode
import app.fnstream.mobile.core.PosterDiag
import app.fnstream.mobile.core.PairResponse
import app.fnstream.mobile.core.Parse
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.SessionCodec
import app.fnstream.mobile.core.SessionMode
import app.fnstream.mobile.core.authInterceptor
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 设备配对回归：配对请求/响应、前缀改写、设备头同主机限定、401 引导重新配对。
 * mock 只证明客户端逻辑，不证明真机/NAS 服务端已通。
 */
class DevicePairingTest {

    private fun deviceSession(base: String) = Session(
        base = base, username = "池田", token = "dev-token-1",
        mode = SessionMode.DEVICE, isAdmin = true, deviceName = "Pixel",
    )

    @Test
    fun pairCodeNormalizeAndValid() {
        assertTrue(PairCode.isValid("ABCD1234"))
        assertTrue(PairCode.isValid(" ABCD 1234 "))
        assertFalse(PairCode.isValid("ABCD123"))
        assertFalse(PairCode.isValid(""))
        assertEquals("ABCD1234", PairCode.normalize(" ABCD 1234 "))
    }

    @Test
    fun pairSuccessRequestShapeAndSession() = runBlocking {
        var seenPath = ""
        var seenBody = ""
        var seenHeaders: Map<String, String> = emptyMap()
        val srv = RedirectTest.MockServer { _, path, headers, body ->
            seenPath = path
            seenBody = body
            seenHeaders = headers
            RedirectTest.MockServer.Resp(
                200,
                """{"code":0,"data":{"device_token":"dev-token-1",""" +
                    """"account_name":"池田","is_admin":true}}"""
            )
        }
        try {
            val session = FnApi { null }.pair(srv.base, " ABCD1234 ", " Pixel ")
            assertEquals("/v/api/ext/device/pair", seenPath)
            val sent = JSONObject(seenBody)
            assertEquals("ABCD1234", sent.getString("code"))
            assertEquals("Pixel", sent.getString("device_name"))
            assertFalse("配对 body 按契约原文，不加 nonce", sent.has("nonce"))
            assertFalse(seenHeaders.containsKey("x-fnstream-device-token"))
            assertEquals(SessionMode.DEVICE, session.mode)
            assertEquals("dev-token-1", session.token)
            assertEquals("池田", session.username)
            assertTrue(session.isAdmin)
            assertEquals("Pixel", session.deviceName)
            assertEquals(srv.base, session.base)
        } finally {
            srv.stop()
        }
    }

    /** 配对同样跟随同主机重定向（5666 跳另一端口模拟 https 5667）并回写 base。 */
    @Test
    fun pairFollowsSameHostRedirect() = runBlocking {
        val srvB = RedirectTest.MockServer { _, _, _, _ ->
            RedirectTest.MockServer.Resp(
                200,
                """{"code":0,"data":{"device_token":"t2","account_name":"a","is_admin":0}}"""
            )
        }
        val srvA = RedirectTest.MockServer { _, _, _, _ ->
            RedirectTest.MockServer.Resp(302, headers = mapOf("Location" to "${srvB.base}/v/api/ext/device/pair"))
        }
        try {
            val session = FnApi { null }.pair(srvA.base, "ABCD1234", "Pixel")
            assertEquals(srvB.base, session.base)
            assertFalse(session.isAdmin)
        } finally {
            srvA.stop(); srvB.stop()
        }
    }

    /** 配对码错误/过期：带服务端中文原话，不误报成设备令牌失效。 */
    @Test
    fun pairFailureShowsChineseMsgNotExpired() = runBlocking {
        val srv = RedirectTest.MockServer { _, _, _, _ ->
            RedirectTest.MockServer.Resp(401, """{"code":-1,"msg":"配对码已过期，请重新生成"}""")
        }
        try {
            FnApi { null }.pair(srv.base, "ABCD1234", "Pixel")
            fail("应抛配对失败")
        } catch (e: ApiException) {
            assertEquals(ApiErrorKind.SERVER, e.kind)
            assertTrue(e.userMessage().contains("配对码已过期，请重新生成"))
        } finally {
            srv.stop()
        }
    }

    @Test
    fun pairResponseMissingTokenAndAdminInt() {
        try {
            PairResponse.parse(JSONObject("""{"code":0,"data":{}}"""), "http://nas:5666", "P")
            fail("缺 device_token 应报错")
        } catch (e: ApiException) {
            assertEquals(ApiErrorKind.PARSE, e.kind)
        }
        val s = PairResponse.parse(
            JSONObject(
                """{"code":0,"data":{"device_token":"t","account_name":"a","is_admin":1}}"""
            ),
            "http://nas:5666", "P",
        )
        assertTrue(s.isAdmin)
    }

    @Test
    fun mapPathPrefixes() {
        val d = SessionMode.DEVICE
        assertEquals(
            "/v/api/ext/device/api/v1/mediadb/list",
            DevicePaths.mapPath("/v/api/v1/mediadb/list", d),
        )
        assertEquals(
            "/v/api/ext/device/media/preset.m3u8",
            DevicePaths.mapPath("/v/media/preset.m3u8", d),
        )
        assertEquals(
            "/v/api/ext/device/api/v1/search/list?q=x",
            DevicePaths.mapPath("/v/api/v1/search/list?q=x", d),
        )
        // 已带设备前缀不重复改写；原生模式与非 /v 路径原样
        assertEquals(
            "/v/api/ext/device/api/v1/item/list",
            DevicePaths.mapPath("/v/api/ext/device/api/v1/item/list", d),
        )
        assertEquals(
            "/v/api/v1/item/list",
            DevicePaths.mapPath("/v/api/v1/item/list", SessionMode.NATIVE),
        )
        assertEquals("/other/x", DevicePaths.mapPath("/other/x", d))
    }

    @Test
    fun resolveRewritesSameHostOnly() {
        val base = "https://192.168.1.10:5667"
        val d = SessionMode.DEVICE
        assertEquals(
            "$base/v/api/ext/device/api/v1/media/poster/1.jpg",
            DevicePaths.resolve(base, "/v/api/v1/media/poster/1.jpg", d),
        )
        assertEquals(
            "$base/v/api/ext/device/media/preset.m3u8?sig=abc",
            DevicePaths.resolve(base, "/v/media/preset.m3u8?sig=abc", d),
        )
        assertEquals(
            "$base/v/api/ext/device/media/preset.m3u8",
            DevicePaths.resolve(base, "https://192.168.1.10:5667/v/media/preset.m3u8", d),
        )
        // 已改写的不重复
        assertEquals(
            "$base/v/api/ext/device/media/preset.m3u8",
            DevicePaths.resolve(base, "/v/api/ext/device/media/preset.m3u8", d),
        )
        // 第三方主机不改；协议相对第三方只补 scheme；data: 原样
        assertEquals(
            "https://cdn.example.com/a.jpg",
            DevicePaths.resolve(base, "https://cdn.example.com/a.jpg", d),
        )
        assertEquals(
            "https://cdn.example.com/a.m3u8",
            DevicePaths.resolve(base, "//cdn.example.com/a.m3u8", d),
        )
        assertEquals(
            "data:image/png;base64,xx",
            DevicePaths.resolve(base, "data:image/png;base64,xx", d),
        )
        // 原生模式不改写
        assertEquals(
            "$base/v/media/preset.m3u8",
            DevicePaths.resolve(base, "/v/media/preset.m3u8", SessionMode.NATIVE),
        )
    }

    @Test
    fun resolveKeepsReverseProxyPrefix() {
        val base = "https://example.com/fn"
        val d = SessionMode.DEVICE
        assertEquals(
            "https://example.com/fn/v/api/ext/device/media/preset.m3u8",
            DevicePaths.resolve(base, "/v/media/preset.m3u8", d),
        )
        assertEquals(
            "https://example.com/fn/v/api/ext/device/media/preset.m3u8",
            DevicePaths.resolve(base, "https://example.com/fn/v/media/preset.m3u8", d),
        )
    }

    @Test
    fun parsePosterDeviceRewriteThirdPartyKept() {
        val root = JSONObject(
            """{"code":0,"data":[
              {"guid":"g1","title":"本地","poster":"/v/api/v1/media/poster/1.jpg"},
              {"guid":"g2","title":"在线","poster":"https://cdn.example.com/p.jpg"}
            ]}"""
        )
        val libs = Parse.libraries(root, "http://nas:5666", SessionMode.DEVICE)
        assertEquals(
            "http://nas:5666/v/api/ext/device/api/v1/media/poster/1.jpg", libs[0].poster
        )
        assertEquals("https://cdn.example.com/p.jpg", libs[1].poster)
    }

    @Test
    fun authHeadersSameHostOnly() {
        val dev = deviceSession("https://192.168.1.10:5667")
        val same = DevicePaths.authHeaders(dev, "https://192.168.1.10:5667/v/api/ext/device/media/x")
        assertEquals("dev-token-1", same[DevicePaths.HEADER])
        assertFalse(same.containsKey("Authorization"))
        assertFalse(same.values.any { it.contains("Trim-MC-token") })
        assertTrue(
            DevicePaths.authHeaders(dev, "https://cdn.example.com/x.m3u8").isEmpty()
        )
        val native = Session("http://nas:5666", "u", "tok")
        val nativeSame = DevicePaths.authHeaders(native, "http://nas:5666/v/media/x")
        assertEquals("tok", nativeSame["Authorization"])
        assertTrue(DevicePaths.authHeaders(native, "https://cdn.example.com/x").isEmpty())
    }

    /** 拦截器逐跳判定：第三方主机剥掉已有设备头，同主机才带。 */
    @Test
    fun interceptorStripsThirdPartyAddsSameHost() {
        val dev = deviceSession("https://192.168.1.10:5667")
        fun run(url: String): Request {
            var captured: Request? = null
            val chain = object : Interceptor.Chain {
                private val req = Request.Builder().url(url)
                    .header(DevicePaths.HEADER, "stale")
                    .header("Authorization", "stale")
                    .build()
                override fun request(): Request = req
                override fun proceed(request: Request): Response {
                    captured = request
                    return Response.Builder().request(request)
                        .protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("".toResponseBody()).build()
                }
                override fun connection(): Connection? = null
                override fun call(): Call = throw UnsupportedOperationException()
                override fun connectTimeoutMillis(): Int = 0
                override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = this
                override fun readTimeoutMillis(): Int = 0
                override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
                override fun writeTimeoutMillis(): Int = 0
                override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this
            }
            authInterceptor(dev).intercept(chain)
            return captured!!
        }
        val third = run("https://cdn.example.com/seg.ts")
        assertEquals(null, third.header(DevicePaths.HEADER))
        assertEquals(null, third.header("Authorization"))
        val same = run("https://192.168.1.10:5667/v/api/ext/device/media/seg.ts")
        assertEquals("dev-token-1", same.header(DevicePaths.HEADER))
        assertEquals(null, same.header("Authorization"))
    }

    /** 设备模式接口：前缀路径 + 设备头，海报改写；不冒充飞牛令牌。 */
    @Test
    fun deviceLibrariesPathHeadersAndPoster() = runBlocking {
        var seenPath = ""
        var seenHeaders: Map<String, String> = emptyMap()
        val srv = RedirectTest.MockServer { _, path, headers, _ ->
            seenPath = path
            seenHeaders = headers
            RedirectTest.MockServer.Resp(
                200,
                """{"code":0,"data":[{"guid":"g1","title":"电影",""" +
                    """"poster":"/v/api/v1/media/poster/1.jpg"}]}"""
            )
        }
        try {
            val libs = FnApi { null }.libraries(deviceSession(srv.base))
            assertEquals("/v/api/ext/device/api/v1/mediadb/list", seenPath)
            assertEquals("dev-token-1", seenHeaders["x-fnstream-device-token"])
            assertFalse(seenHeaders.containsKey("authorization"))
            assertFalse(seenHeaders["cookie"].orEmpty().contains("Trim-MC-token"))
            assertEquals(
                "${srv.base}/v/api/ext/device/api/v1/media/poster/1.jpg", libs[0].poster
            )
        } finally {
            srv.stop()
        }
    }

    private fun playMock(playLink: String?, playFails: Boolean = false):
        Pair<RedirectTest.MockServer, MutableList<String>> {
        val paths = mutableListOf<String>()
        val srv = RedirectTest.MockServer { _, path, _, _ ->
            synchronized(paths) { paths += path }
            when {
                path.endsWith("/play/info") -> RedirectTest.MockServer.Resp(
                    200,
                    """{"code":0,"data":{"media_guid":"m1","video_guid":"v1",""" +
                        """"ts":0,"duration":100,"item":{"title":"片"}}}"""
                )
                path.endsWith("/stream") -> RedirectTest.MockServer.Resp(
                    200,
                    """{"code":0,"data":{"qualities":[{"resolution":"1080p","bitrate":1000}]}}"""
                )
                path.endsWith("/play/play") ->
                    if (playFails) {
                        RedirectTest.MockServer.Resp(200, """{"code":-1,"msg":"no play"}""")
                    } else {
                        RedirectTest.MockServer.Resp(
                            200,
                            """{"code":0,"data":{"play_link":"$playLink","wrapper":"HLS"}}"""
                        )
                    }
                else -> RedirectTest.MockServer.Resp(404, """{"code":-1,"msg":"not found"}""")
            }
        }
        return srv to paths
    }

    @Test
    fun devicePlayLinkRewrittenAndPathsPrefixed() = runBlocking {
        val (srv, paths) = playMock("/v/media/preset.m3u8?x=1")
        try {
            val ps = FnApi { null }.playSession(deviceSession(srv.base), "i1", "片")
            assertEquals(
                "${srv.base}/v/api/ext/device/media/preset.m3u8?x=1", ps.streamUrl
            )
            assertTrue(paths.all { it.startsWith("/v/api/ext/device/api/v1/") })
            assertEquals(3, paths.size)
        } finally {
            srv.stop()
        }
    }

    @Test
    fun devicePlayThirdPartyLinkKeptAndFallbackRangePrefixed() = runBlocking {
        val (srv, _) = playMock("https://cdn.example.com/a.m3u8")
        try {
            val ps = FnApi { null }.playSession(deviceSession(srv.base), "i1", "片")
            assertEquals("https://cdn.example.com/a.m3u8", ps.streamUrl)
        } finally {
            srv.stop()
        }
        val (srv2, _) = playMock(null, playFails = true)
        try {
            val ps = FnApi { null }.playSession(deviceSession(srv2.base), "i1", "片")
            assertEquals(
                "${srv2.base}/v/api/ext/device/api/v1/media/range/m1", ps.streamUrl
            )
        } finally {
            srv2.stop()
        }
    }

    /** 401 设备令牌失效：抛 DEVICE_EXPIRED 带原话引导重新配对，不返回 false 清数据。 */
    @Test
    fun deviceValidate401GuidesRepair() = runBlocking {
        val srv = RedirectTest.MockServer { _, path, _, _ ->
            assertEquals("/v/api/ext/device/api/v1/user/info", path)
            RedirectTest.MockServer.Resp(401, """{"code":-2,"msg":"设备令牌已被撤销"}""")
        }
        try {
            FnApi { null }.validate(deviceSession(srv.base))
            fail("应抛 DEVICE_EXPIRED")
        } catch (e: ApiException) {
            assertEquals(ApiErrorKind.DEVICE_EXPIRED, e.kind)
            assertTrue(e.userMessage().contains("重新配对"))
            assertTrue(e.userMessage().contains("设备令牌已被撤销"))
        } finally {
            srv.stop()
        }
    }

    /** HTTP 200 + code!=0 的设备令牌原话也判失效；无关过期不误判。 */
    @Test
    fun deviceTokenRejectedMsgClassification() = runBlocking {
        var msg = "设备令牌无效"
        val srv = RedirectTest.MockServer { _, _, _, _ ->
            RedirectTest.MockServer.Resp(200, """{"code":40301,"msg":"$msg"}""")
        }
        try {
            try {
                FnApi { null }.libraries(deviceSession(srv.base))
                fail("应抛 DEVICE_EXPIRED")
            } catch (e: ApiException) {
                assertEquals(ApiErrorKind.DEVICE_EXPIRED, e.kind)
            }
            msg = "播放地址已过期"
            try {
                FnApi { null }.libraries(deviceSession(srv.base))
                fail("应抛 SERVER")
            } catch (e: ApiException) {
                assertEquals(ApiErrorKind.SERVER, e.kind)
                assertTrue(e.userMessage().contains("播放地址已过期"))
            }
        } finally {
            srv.stop()
        }
    }

    /** 原生令牌过期仍返回 false（旧链路不回归）。 */
    @Test
    fun nativeValidate401ReturnsFalse() = runBlocking {
        val srv = RedirectTest.MockServer { _, path, _, _ ->
            assertEquals("/v/api/v1/user/info", path)
            RedirectTest.MockServer.Resp(401, """{"code":-2,"msg":"auth expired"}""")
        }
        try {
            assertFalse(
                FnApi { null }.validate(Session(srv.base, "u", "tok"))
            )
        } finally {
            srv.stop()
        }
    }

    @Test
    fun sessionCodecRoundtripAndLegacy() {
        val dev = deviceSession("https://nas:5667")
        assertEquals(dev, SessionCodec.decode(SessionCodec.encode(dev)))
        val legacy = SessionCodec.decode(
            """{"base":"http://nas:5666","username":"u","token":"tok"}"""
        )
        assertEquals(SessionMode.NATIVE, legacy?.mode)
        assertEquals("tok", legacy?.token)
        assertEquals(null, SessionCodec.decode("""{"base":"http://nas:5666"}"""))
        assertEquals(null, SessionCodec.decode("not json"))
    }
}

class PosterPathAndDiagTest {
    @org.junit.Test
    fun onlinePosterRewrittenToDevicePrefix() {
        val base = "https://192.168.1.10:5667"
        val d = SessionMode.DEVICE
        // 在线海报 /online/<tok>.jpg 不在 /v 下，必须改设备前缀
        org.junit.Assert.assertEquals(
            "$base/v/api/ext/device/online/abc123.jpg",
            DevicePaths.resolve(base, "/online/abc123.jpg", d),
        )
        org.junit.Assert.assertEquals(
            "$base/v/api/ext/device/online/abc123.jpg?crop=16x9",
            DevicePaths.resolve(base, "/online/abc123.jpg?crop=16x9", d),
        )
        // 同主机绝对地址同样改写
        org.junit.Assert.assertEquals(
            "$base/v/api/ext/device/online/abc123.jpg",
            DevicePaths.resolve(base, "$base/online/abc123.jpg", d),
        )
        // 第三方图床不改、不带令牌（authHeaders 另测）
        org.junit.Assert.assertEquals(
            "https://cdn.example.com/online/abc.jpg",
            DevicePaths.resolve(base, "https://cdn.example.com/online/abc.jpg", d),
        )
        // 原生模式不改写
        org.junit.Assert.assertEquals(
            "$base/online/abc123.jpg",
            DevicePaths.resolve(base, "/online/abc123.jpg", SessionMode.NATIVE),
        )
        // 已带设备前缀不重复
        org.junit.Assert.assertEquals(
            "$base/v/api/ext/device/online/abc123.jpg",
            DevicePaths.resolve(base, "/v/api/ext/device/online/abc123.jpg", d),
        )
    }

    @org.junit.Test
    fun posterDiagCountsWithoutUrls() {
        PosterDiag.resetForTest()
        PosterDiag.record(200, 100, failed = false)
        PosterDiag.record(401, 50, failed = true)
        PosterDiag.record(0, 9000, failed = true)
        val summary = PosterDiag.summary()
        org.junit.Assert.assertTrue(summary.contains("成功=1"))
        org.junit.Assert.assertTrue(summary.contains("失败=2"))
        org.junit.Assert.assertTrue(summary.contains("401:1"))
        org.junit.Assert.assertFalse(summary.contains("http"))
        PosterDiag.resetForTest()
    }
}
