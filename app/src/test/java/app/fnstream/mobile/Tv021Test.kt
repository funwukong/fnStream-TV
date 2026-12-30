package app.fnstream.mobile

import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.EpgParser
import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.QrFill
import app.fnstream.mobile.core.QrFillServer
import app.fnstream.mobile.core.QrFillSession
import app.fnstream.mobile.core.TvScale
import app.fnstream.mobile.ui.PlayEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Tv021Test {

    // ---- 缩放（0.2.1：一屏两行海报、选集多列） ----

    @Test
    fun posterGridTwoRowsAt1080p() {
        // 1.0.6 每行 5 个：宽 960 - 页边距 56 - 网格内边距 20 = 884
        assertEquals(5, TvScale.POSTER_COLUMNS)
        val cols = TvScale.gridColumns(
            884, TvScale.POSTER_MIN_WIDTH_DP, TvScale.POSTER_GAP_H_DP,
        )
        assertEquals(5, cols)
        val colWidth = TvScale.gridColumnWidthDp(
            884, TvScale.POSTER_MIN_WIDTH_DP, TvScale.POSTER_GAP_H_DP,
        )
        assertTrue("列宽应在 155-170，实际 $colWidth", colWidth in 155..170)
        // 5 列大海报一屏一整行+第二行露头（几何必然）
        assertEquals(1, TvScale.visiblePosterRows(430, colWidth))
        // 旧规格 190dp 一屏只有一行
        assertEquals(1, TvScale.visiblePosterRows(430, 190))
    }

    @Test
    fun episodeGridManyColumns() {
        // 详情宽 960 - 边距 64 - 网格内边距 12 = 884
        assertEquals(8, TvScale.episodeColumns(884))
        assertTrue(TvScale.EPISODE_MIN_WIDTH_DP < 150)
    }

    @Test
    fun focusScaleOverflowWithinGap() {
        val cardH = TvScale.posterCardHeightDp(162)
        val overflow = cardH * (TvScale.FOCUS_SCALE - 1f) / 2f
        assertTrue(overflow <= TvScale.POSTER_GAP_V_DP)
    }

    // ---- 扫码填写 token / 表单 / 局域网 ----

    @Test
    fun qrTokenOneTimeAndExpiry() {
        val session = QrFillSession("abc123", expiresAtMs = 10_000)
        assertFalse(session.tryConsume("wrong1", 5_000))
        assertTrue(session.tryConsume("abc123", 5_000))
        // 一次一用：第二次提交失败
        assertFalse(session.tryConsume("abc123", 6_000))

        val expired = QrFillSession("abc123", expiresAtMs = 10_000)
        assertTrue(expired.isExpired(10_001))
        assertFalse(expired.tryConsume("abc123", 10_001))
        assertEquals(5_000, expired.remainingMs(5_000))
    }

    @Test
    fun qrFormParseAndUrl() {
        val form = QrFill.parseForm(
            "t=tok123&value=https%3A%2F%2Fexample.com%2Fa.m3u%3Fx%3D1%26y%3D2"
        )
        assertEquals("tok123", form["t"])
        assertEquals("https://example.com/a.m3u?x=1&y=2", form["value"])
        assertEquals("tok123", QrFill.parseQueryToken("t=tok123"))
        assertEquals(
            "http://192.168.1.20:54321/?t=tok123",
            QrFill.buildUrl("192.168.1.20", 54321, "tok123"),
        )
        assertTrue(QrFill.newToken().length >= 32)
        assertTrue(QrFill.newToken() != QrFill.newToken())
    }

    @Test
    fun qrLanIpPickAndPrivateCheck() {
        assertTrue(QrFill.isPrivateLanIp("192.168.1.20"))
        assertTrue(QrFill.isPrivateLanIp("10.0.0.5"))
        assertTrue(QrFill.isPrivateLanIp("172.20.1.1"))
        assertFalse(QrFill.isPrivateLanIp("172.32.1.1"))
        assertFalse(QrFill.isPrivateLanIp("8.8.8.8"))
        assertFalse(QrFill.isPrivateLanIp("not-an-ip"))
        assertEquals(
            "192.168.1.20",
            QrFill.pickLanIp(listOf("8.8.8.8", "10.0.0.5", "192.168.1.20")),
        )
        assertEquals(null, QrFill.pickLanIp(listOf("8.8.8.8")))
    }

    @Test
    fun qrFormPageEscapesLabel() {
        val page = QrFill.formPage("<script>x</script>", "tok")
        assertFalse(page.contains("<script>x</script>"))
        assertTrue(page.contains("&lt;script&gt;"))
        assertTrue(page.contains("name=\"value\""))
    }

    // ---- 解码选择（硬解优先/软解/自动） ----

    @Test
    fun decodeOrderHardwareFirst() {
        val all = listOf("OMX.google.h264.decoder", "c2.mtk.avc.decoder")
        assertEquals(
            listOf("c2.mtk.avc.decoder"),
            DecodeSelect.order(all, DecodeMode.HARDWARE_FIRST),
        )
        assertEquals(
            listOf("OMX.google.h264.decoder"),
            DecodeSelect.order(all, DecodeMode.SOFTWARE),
        )
        assertEquals(all, DecodeSelect.order(all, DecodeMode.AUTO))
    }

    @Test
    fun decodeOrderFallbackWhenNoMatch() {
        // 只有软解时硬解优先回退全部，避免直接播不了
        val swOnly = listOf("c2.android.avc.decoder")
        assertEquals(
            swOnly,
            DecodeSelect.order(swOnly, DecodeMode.HARDWARE_FIRST),
        )
        val hwOnly = listOf("OMX.qcom.video.decoder.avc")
        assertEquals(
            hwOnly,
            DecodeSelect.order(hwOnly, DecodeMode.SOFTWARE),
        )
    }

    @Test
    fun decodeDescribeAndModeParse() {
        assertTrue(DecodeSelect.isSoftwareDecoder("c2.android.hevc.decoder"))
        assertTrue(DecodeSelect.isHardwareDecoder("c2.exynos.hevc.decoder"))
        assertEquals(
            "c2.mtk.avc.decoder（硬解）",
            DecodeSelect.describe("c2.mtk.avc.decoder"),
        )
        assertEquals(
            "OMX.google.h264.decoder（软解）",
            DecodeSelect.describe("OMX.google.h264.decoder"),
        )
        assertEquals(DecodeMode.HARDWARE_FIRST, DecodeMode.parse(null))
        assertEquals(DecodeMode.SOFTWARE, DecodeMode.parse("software"))
        assertEquals(
            DecodeMode.HARDWARE_FIRST,
            DecodeMode.SOFTWARE.next(),
        )
    }

    // ---- EPG 节目单 ----

    @Test
    fun epgParseAndMatchByTvgIdAndName() {
        val xml = """
            <tv>
              <channel id="cctv1"><display-name>CCTV-1</display-name></channel>
              <programme start="20261229080000 +0800"
                  stop="20261229090000 +0800" channel="cctv1">
                <title>新闻 &amp; 天气</title><desc>简介</desc>
              </programme>
              <programme start="20261229090000 +0800"
                  stop="20261229100000 +0800" channel="cctv1">
                <title>下一档</title>
              </programme>
            </tv>
        """.trimIndent()
        val data = EpgParser.parse(xml)
        assertEquals(2, data.programsFor("cctv1", "任意名").size)
        assertEquals(2, data.programsFor("", "CCTV-1").size)
        assertTrue(data.programsFor("", "不存在").isEmpty())
        assertEquals("新闻 & 天气", data.byChannelId["cctv1"]!![0].title)
        // 08:00 +0800 = 00:00 UTC，08:30 正在播第一档
        val start = data.byChannelId["cctv1"]!![0].startMs
        val (current, upcoming) = EpgParser.currentAndUpcoming(
            data.byChannelId["cctv1"]!!, start + 30 * 60 * 1000,
        )
        assertEquals("新闻 & 天气", current?.title)
        assertEquals(0.5f, current!!.progress(start + 30 * 60 * 1000), 0.01f)
        assertEquals(listOf("下一档"), upcoming.map { it.title })
    }

    @Test
    fun iptvParsesTvgIdAndEpgUrl() {
        val m3u = """
            #EXTM3U x-tvg-url="https://example.com/epg.xml.gz"
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="中央",CCTV-1
            https://example.com/live/cctv1.m3u8
            #EXTINF:-1 group-title="中央",CCTV-2
            https://example.com/live/cctv2.m3u8
        """.trimIndent()
        val channels = IptvParser.parse(m3u)
        assertEquals(2, channels.size)
        assertEquals("cctv1", channels[0].tvgId)
        assertEquals(
            "https://example.com/epg.xml.gz", channels[0].epgUrl,
        )
        assertEquals("", channels[1].tvgId)
        assertEquals(
            "https://example.com/epg.xml.gz", channels[1].epgUrl,
        )
    }

    @Test
    fun qrServerEndToEndOneTime() {
        // 无局域网 IP 的环境跳过（界面会明示），有则真跑 HTTP 链路
        if (QrFill.localLanIp() == null) return
        var received = ""
        val latch = java.util.concurrent.CountDownLatch(1)
        val server = QrFillServer(
            label = "直播订阅地址",
            onValue = { value ->
                received = value
                latch.countDown()
            },
        )
        val url = server.start()
        assertTrue(url != null && url.contains("?t="))
        try {
            // 手机打开填写页
            val page = java.net.URL(url).readText()
            assertTrue(page.contains("直播订阅地址"))
            // 提交表单
            val token = url!!.substringAfter("?t=")
            val conn = java.net.URL(
                url.substringBefore("/?") + "/fill"
            ).openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            val body = "t=" + token + "&value=" +
                java.net.URLEncoder.encode(
                    "https://example.com/live.m3u", "UTF-8",
                )
            conn.outputStream.use { it.write(body.toByteArray()) }
            assertEquals(200, conn.responseCode)
            assertTrue(latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("https://example.com/live.m3u", received)
        } finally {
            server.stop()
        }
    }

    @Test
    fun playEngineCycleAndParse() {
        assertEquals(PlayEngine.IJK, PlayEngine.EXO.next())
        assertEquals(PlayEngine.MPV, PlayEngine.IJK.next())
        assertEquals(PlayEngine.EXO, PlayEngine.MPV.next())
        assertEquals(PlayEngine.MPV, PlayEngine.parse("mpv"))
        assertEquals(PlayEngine.MPV, PlayEngine.parse(null))
        assertEquals(PlayEngine.MPV, PlayEngine.parse("unknown"))
    }

    @Test
    fun subscriptionFormHasNameAndUrl() {
        val page = QrFill.subscriptionFormPage("tok123")
        assertTrue(page.contains("订阅名称"))
        assertTrue(page.contains("订阅地址"))
        assertTrue(page.contains("name=\"name\""))
        assertTrue(page.contains("name=\"url\""))
        val form = QrFill.parseForm(
            "t=tok123&name=%E6%88%91%E7%9A%84%E8%AE%A2%E9%98%85" +
                "&url=https%3A%2F%2Fexample.com%2Flive.m3u",
        )
        assertEquals("我的订阅", form["name"])
        assertEquals("https://example.com/live.m3u", form["url"])
    }

    @Test
    fun mpvConfParse() {
        val parsed = app.fnstream.mobile.ui.PlaybackPrefs.parseMpvConf(
            "# comment\nhwdec=mediacodec-copy\ncache=yes\nbadline\n" +
                " vo = gpu-next ",
        )
        assertEquals("mediacodec-copy", parsed["hwdec"])
        assertEquals("yes", parsed["cache"])
        assertEquals("gpu-next", parsed["vo"])
        assertEquals(3, parsed.size)
    }
}
