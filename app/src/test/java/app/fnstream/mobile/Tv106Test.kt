package app.fnstream.mobile

import app.fnstream.mobile.core.ChannelNameNormalizer
import app.fnstream.mobile.core.EpgParser
import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.TvScale
import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.LiveSourceMerger
import app.fnstream.mobile.core.ZhiboParser
import app.fnstream.mobile.core.cleanLogoUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Tv106Test {

    @Test
    fun posterFiveColumns() {
        assertEquals(5, TvScale.POSTER_COLUMNS)
        assertEquals(
            5,
            TvScale.gridColumns(
                884, TvScale.POSTER_MIN_WIDTH_DP,
                TvScale.POSTER_GAP_H_DP,
            ),
        )
    }

    @Test
    fun logoAliasesRelativeAndSingleQuote() {
        val m3u = """
            #EXTM3U x-tvg-url="https://example.com/epg.xml"
            #EXTINF:-1 tvg-id='cctv1' tvg-logo='/logo/cctv1.png',CCTV-1 综合
            https://example.com/1.m3u8
            #EXTINF:-1 logo="//cdn.example.com/cctv2.png",CCTV-2
            https://example.com/2.m3u8
            #EXTINF:-1 tvg-logo="N/A",CCTV-3
            https://example.com/3.m3u8
        """.trimIndent()
        val ch = IptvParser.parse(m3u, "https://example.com/live/list.m3u")
        assertEquals("https://example.com/logo/cctv1.png", ch[0].logo)
        assertEquals("https://cdn.example.com/cctv2.png", ch[1].logo)
        assertEquals("", ch[2].logo)
        assertEquals("", cleanLogoUrl("https://x/logo.svg"))
    }

    @Test
    fun logoBorrowSameChannel() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="中央",CCTV-1 综合
            https://example.com/a.m3u8
            #EXTINF:-1 tvg-logo="https://example.com/c1.png",CCTV1
            https://example.com/b.m3u8
        """.trimIndent()
        val ch = IptvParser.parse(m3u)
        assertEquals("https://example.com/c1.png", ch[0].logo)
    }

    @Test
    fun channelNameNormalizeCctv5PlusDistinct() {
        assertEquals(
            ChannelNameNormalizer.key("CCTV-1 综合"),
            ChannelNameNormalizer.key("央视一套".replace("一套", "1")),
        )
        assertTrue(
            ChannelNameNormalizer.key("CCTV5") !=
                ChannelNameNormalizer.key("CCTV5+"),
        )
        assertEquals(
            ChannelNameNormalizer.key("湖南卫视高清"),
            ChannelNameNormalizer.key("湖南衛視"),
        )
    }

    @Test
    fun epgIconLogoFor() {
        val xml = """
            <tv>
              <channel id="cctv1">
                <display-name>CCTV-1</display-name>
                <icon src="/icons/cctv1.png"/>
              </channel>
            </tv>
        """.trimIndent()
        val data = EpgParser.parse(xml, "https://example.com/epg.xml")
        assertEquals(
            "https://example.com/icons/cctv1.png",
            data.logoFor("", "", "CCTV-1 综合"),
        )
        assertEquals(
            "https://example.com/icons/cctv1.png",
            data.logoFor("CCTV1", "", "任意"),
        )
    }

    @Test
    fun zhiboParseDynamicCategoriesAndLines() {
        val json = """
        {"code":0,"data":{"version":7,
         "probe":{"enabled":true,"last_at":123,"total":10,"alive":8},
         "channels":[
          {"index":1,"id":"c1","name":"CCTV-1","category":"央视","group":"央视频道",
           "logo":"https://example.com/c1.png","epg_now":"新闻","epg_next":"天气",
           "lines":[{"index":0,"url":"https://a.example/1.m3u8","ua":"UA1","referer":"https://r.example/"},
                    {"index":1,"url":"https://a.example/2.m3u8"}]},
          {"index":2,"id":"c2","name":"湖南卫视","category":"卫视","group":"",
           "logo":"","lines":[{"index":0,"url":"https://b.example/h.m3u8"}]},
          {"index":3,"id":"c3","name":"无线路台","group":"地方","lines":[]}
         ]}}
        """.trimIndent()
        val r = ZhiboParser.parse(json)
        assertEquals(3, r.channels.size)
        assertEquals(listOf("央视" to 1, "卫视" to 1), r.categories)
        assertEquals("fpk", r.channels[0].source)
        assertEquals("UA1", r.channels[0].ua)
        assertEquals("新闻", r.channels[0].epgNow)
        assertTrue(r.probeText.contains("活 8/10"))
    }

    @Test
    fun liveMergeSameChannelDedupAndHiddenCategory() {
        val fpk = listOf(
            IptvChannel("CCTV-1", "https://a/1.m3u8", "央视", source = "fpk"),
            IptvChannel("CCTV-1", "https://a/2.m3u8", "央视", source = "fpk"),
            IptvChannel("测试台", "https://a/t.m3u8", "测试频道", source = "fpk"),
        )
        val sub = listOf(
            IptvChannel("cctv1高清", "https://a/2.m3u8", "央视"),
            IptvChannel("CCTV1", "https://s/1.m3u8", "我的分组"),
            IptvChannel("东方卫视", "https://s/2.m3u8", "卫视"),
        )
        val shown = LiveSourceMerger.filterHidden(fpk, setOf("测试频道"))
        assertEquals(2, shown.size)
        val merged = LiveSourceMerger.merge(shown, sub)
        // 同台合并：CCTV-1 三线相邻（重复地址去重），东方卫视在后
        assertEquals(
            listOf("https://a/1.m3u8", "https://a/2.m3u8",
                "https://s/1.m3u8", "https://s/2.m3u8"),
            merged.map { it.url },
        )
        assertEquals("CCTV-1", merged[2].name)
        assertEquals("央视", merged[2].group)
        val (f, s) = LiveSourceMerger.splitBySource(shown + sub)
        assertEquals(2, f.size)
        assertEquals(3, s.size)
    }
}
