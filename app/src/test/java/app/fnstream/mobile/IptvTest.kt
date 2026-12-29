package app.fnstream.mobile

import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.core.RecentCacheCodec
import app.fnstream.mobile.core.DirectSub
import app.fnstream.mobile.core.DirectSubCodec
import app.fnstream.mobile.core.DirectSubKind
import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.Startup
import app.fnstream.mobile.core.NetSpeed
import app.fnstream.mobile.core.VodSubProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvTest {

    @Test
    fun m3uParsesGroupLogoAndName() {
        val text = """
            #EXTM3U x-tvg-url="https://example.com/epg.xml"
            #EXTINF:-1 tvg-id="cctv1" tvg-logo="https://example.com/cctv1.png" group-title="中央",CCTV-1 综合
            https://example.com/live/cctv1.m3u8
            #EXTINF:-1 group-title="卫视",湖南卫视
            http://example.com/hunan.m3u8?token=abc,def
        """.trimIndent()
        val channels = IptvParser.parse(text)
        assertEquals(2, channels.size)
        assertEquals("CCTV-1 综合", channels[0].name)
        assertEquals("中央", channels[0].group)
        assertEquals("https://example.com/cctv1.png", channels[0].logo)
        assertEquals("湖南卫视", channels[1].name)
        assertEquals("卫视", channels[1].group)
        assertEquals("http://example.com/hunan.m3u8?token=abc,def", channels[1].url)
    }

    @Test
    fun m3uExtGrpAndMissingNameFallback() {
        val text = """
            #EXTM3U
            #EXTGRP:地方
            #EXTINF:-1 tvg-name="广东卫视",
            https://example.com/gd.m3u8
            #EXTINF:-1,无分组台
            https://example.com/a.m3u8
        """.trimIndent()
        val channels = IptvParser.parse(text)
        assertEquals(2, channels.size)
        assertEquals("广东卫视", channels[0].name)
        assertEquals("地方", channels[0].group)
        assertEquals("地方", channels[1].group) // EXTGRP 对后续频道持续生效
    }

    @Test
    fun txtParsesGenreGroups() {
        val text = """
            中央,#genre#
            CCTV-1,https://example.com/cctv1.m3u8
            CCTV-2,https://example.com/cctv2.m3u8
            卫视,#genre#
            湖南卫视,http://example.com/hunan.m3u8
        """.trimIndent()
        val channels = IptvParser.parse(text)
        assertEquals(3, channels.size)
        assertEquals("中央", channels[0].group)
        assertEquals("中央", channels[1].group)
        assertEquals("卫视", channels[2].group)
        assertEquals("湖南卫视", channels[2].name)
    }

    @Test
    fun txtNameWithCommaAndInvalidLinesSkipped() {
        val text = """
            这行没有地址
            频道,一号,https://example.com/a.m3u8
            坏台,ftp://example.com/b
            ,https://example.com/c.m3u8
        """.trimIndent()
        val channels = IptvParser.parse(text)
        assertEquals(2, channels.size)
        assertEquals("频道,一号", channels[0].name)
        assertEquals("未命名频道", channels[1].name)
    }

    @Test
    fun dedupesExactNameAndUrl() {
        val text = """
            中央,#genre#
            CCTV-1,https://example.com/cctv1.m3u8
            CCTV-1,https://example.com/cctv1.m3u8
            CCTV-1 高清,https://example.com/cctv1.m3u8
        """.trimIndent()
        val channels = IptvParser.parse(text)
        assertEquals(2, channels.size)
    }

    @Test
    fun emptyOrGarbageReturnsEmpty() {
        assertTrue(IptvParser.parse("").isEmpty())
        assertTrue(IptvParser.parse("hello\nworld").isEmpty())
        assertTrue(IptvParser.parse("#EXTM3U\n").isEmpty())
    }

    @Test
    fun startupCompute() {
        assertEquals(850L, Startup.computeColdStartMs(1000L, 1850L))
        assertEquals(-1L, Startup.computeColdStartMs(-1L, 1850L))
        assertEquals(-1L, Startup.computeColdStartMs(2000L, 1000L))
    }

    @Test
    fun recentCacheRoundTrip() {
        val items = listOf(
            MediaItem(
                guid = "g1", title = "片名", type = "Movie",
                poster = "https://example.com/p.jpg", year = "2024",
                score = "8.5", ts = 120.0, duration = 3600.0,
                ancestorName = "电影库",
            ),
            MediaItem(guid = "", title = "无 guid 应跳过", type = "Movie", poster = ""),
        )
        val decoded = RecentCacheCodec.decode(RecentCacheCodec.encode(items))
        assertEquals(1, decoded.size)
        assertEquals("g1", decoded[0].guid)
        assertEquals("片名", decoded[0].title)
        assertEquals(listOf("https://example.com/p.jpg"), decoded[0].posterCandidates)
        assertEquals(120.0, decoded[0].ts, 0.001)
        assertTrue(RecentCacheCodec.decode("not json").isEmpty())
    }

    @Test
    fun directSubCodecRoundTrip() {
        val subs = listOf(
            DirectSub("a", "直播一", "https://example.com/live.m3u", DirectSubKind.LIVE, true),
            DirectSub("b", "点播一", "https://example.com/vod.json", DirectSubKind.VOD, false),
        )
        val decoded = DirectSubCodec.decode(DirectSubCodec.encode(subs))
        assertEquals(2, decoded.size)
        assertEquals(DirectSubKind.VOD, decoded[1].kind)
        assertEquals(false, decoded[1].enabled)
        assertTrue(DirectSubCodec.decode("bad").isEmpty())
    }

    @Test
    fun mergeLiveRespectsEnabledAndDedupes() {
        val ch1 = IptvChannel("CCTV-1", "https://example.com/1.m3u8", "中央")
        val ch2 = IptvChannel("湖南卫视", "https://example.com/2.m3u8", "卫视")
        val merged = DirectSubCodec.mergeLiveChannels(
            listOf(
                DirectSub("a", "一", "https://example.com/a", DirectSubKind.LIVE, true) to listOf(ch1, ch2),
                DirectSub("b", "二", "https://example.com/b", DirectSubKind.LIVE, false) to listOf(
                    IptvChannel("停用台", "https://example.com/3.m3u8"),
                ),
                DirectSub("c", "三", "https://example.com/c", DirectSubKind.LIVE, true) to listOf(ch1),
                DirectSub("d", "点播", "https://example.com/d", DirectSubKind.VOD, true) to listOf(ch2),
            )
        )
        assertEquals(listOf(ch1, ch2), merged)
    }

    @Test
    fun vodProbeCountsFormats() {
        assertEquals(2, VodSubProbe.countEntries("""[{"name":"a"},{"name":"b"}]""").count)
        assertEquals(3, VodSubProbe.countEntries("""{"sites":[{},{},{}]}""").count)
        assertEquals(1, VodSubProbe.countEntries("""{"data":{"list":[{}]}}""").count)
        assertEquals(
            2,
            VodSubProbe.countEntries(
                "中央,#genre#\nCCTV-1,https://example.com/1.m3u8" +
                    "\nCCTV-2,https://example.com/2.m3u8"
            ).count,
        )
        assertEquals(0, VodSubProbe.countEntries("").count)
        assertEquals(0, VodSubProbe.countEntries("hello").count)
    }

    @Test
    fun netSpeedMeasuredOnly() {
        assertEquals(102400L, NetSpeed.bytesPerSecond(1000L, 103400L, 1000L))
        assertEquals(-1L, NetSpeed.bytesPerSecond(-1L, 100L, 1000L))
        assertEquals(-1L, NetSpeed.bytesPerSecond(200L, 100L, 1000L))
        assertEquals("", NetSpeed.format(-1L))
        assertEquals("100 KB/s", NetSpeed.format(102400L))
        assertEquals("1.5 MB/s", NetSpeed.format(1572864L))
    }
}
