package app.fnstream.mobile

import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.LiveAdFilter
import app.fnstream.mobile.core.LiveRefreshPolicy
import app.fnstream.mobile.core.ZhiboParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Tv110Test {

    @Test
    fun zhiboCategoryWinsOverGroupAndGroupFallback() {
        val json = """
        {"code":0,"data":{"channels":[
          {"id":"c1","name":"CCTV-1","category":"中央","group":"央视频道",
           "lines":[{"url":"https://a.example/1.m3u8"}]},
          {"id":"c2","name":"湖南卫视","category":"","group":"卫视",
           "lines":[{"url":"https://a.example/2.m3u8"}]},
          {"id":"c3","name":"无类台","lines":[{"url":"https://a.example/3.m3u8"}]}
        ]}}
        """.trimIndent()
        val r = ZhiboParser.parse(json)
        assertEquals(listOf("中央", "卫视", "未分组"), r.channels.map { it.group })
        assertEquals(
            listOf("中央" to 1, "卫视" to 1, "未分组" to 1),
            r.categories,
        )
    }

    @Test
    fun zhiboAdCategoryAndNameFiltered() {
        val json = """
        {"code":0,"data":{"channels":[
          {"id":"a1","name":"某某","category":"软件作者","group":"中央",
           "lines":[{"url":"https://a.example/a1.m3u8"}]},
          {"id":"a2","name":"捐赠5元获取密码","category":"中央","group":"中央",
           "lines":[{"url":"https://a.example/a2.m3u8"}]},
          {"id":"a3","name":"某某","category":"中央","group":"资源宝藏库",
           "lines":[{"url":"https://a.example/a3.m3u8"}]},
          {"id":"c1","name":"CCTV-4K","category":"4K频道","group":"4K",
           "lines":[{"url":"https://a.example/c1.m3u8"}]}
        ]}}
        """.trimIndent()
        val r = ZhiboParser.parse(json)
        assertEquals(listOf("CCTV-4K"), r.channels.map { it.name })
        assertEquals(listOf("4K频道" to 1), r.categories)
    }

    @Test
    fun iptvAdGroupAndNameFilteredNormal4kKept() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="软件作者",作者微信
            https://a.example/ad1.m3u8
            #EXTINF:-1 group-title="中央",频道密码 1234
            https://a.example/ad2.m3u8
            #EXTINF:-1 group-title="4K高清影视软件2个",点我
            https://a.example/ad3.m3u8
            #EXTINF:-1 group-title="4K频道",CCTV-4K 超高清
            https://a.example/c1.m3u8
            #EXTINF:-1 group-title="卫视",湖南卫视4K
            https://a.example/c2.m3u8
            #EXTINF:-1 group-title="港澳台",TVB翡翠台
            https://a.example/c3.m3u8
        """.trimIndent()
        val ch = IptvParser.parse(m3u)
        assertEquals(
            listOf("CCTV-4K 超高清", "湖南卫视4K", "TVB翡翠台"),
            ch.map { it.name },
        )
    }

    @Test
    fun iptvTxtAdGenreFiltered() {
        val txt = """
            感谢支持,#genre#
            谢谢,https://a.example/ad.m3u8
            中央,#genre#
            CCTV-1,https://a.example/c1.m3u8
        """.trimIndent()
        assertEquals(listOf("CCTV-1"), IptvParser.parse(txt).map { it.name })
    }

    @Test
    fun adNormalizeSpacesSymbolsFullwidth() {
        assertTrue(LiveAdFilter.isAd("捐赠 5 元 · 获取", "中央"))
        assertTrue(LiveAdFilter.isAd("６５元 U盘版-港澳台软件", ""))
        assertTrue(LiveAdFilter.isAd("软件-作者：张三", ""))
        assertTrue(LiveAdFilter.isAd("最新本版电视家 下载", ""))
        assertTrue(LiveAdFilter.isAd("x", "含 10 个电视应用"))
        assertTrue(LiveAdFilter.isAd("包稳定流畅，长期能用！", ""))
        assertFalse(LiveAdFilter.isAd("CCTV-4K", "4K频道"))
        assertFalse(LiveAdFilter.isAd("4K高清频道", "高清"))
        assertFalse(LiveAdFilter.isAd("港澳台直播", "港澳台"))
        assertFalse(LiveAdFilter.isAd("湖南卫视", "卫视"))
    }

    @Test
    fun adFilterBothSources() {
        val fpk = listOf(
            IptvChannel("CCTV-1", "https://a/1.m3u8", "中央", source = "fpk"),
            IptvChannel("制作维护", "https://a/2.m3u8", "中央", source = "fpk"),
        )
        val sub = listOf(
            IptvChannel("东方卫视", "https://s/1.m3u8", "卫视"),
            IptvChannel("x", "https://s/2.m3u8", "捐赠后留言领取"),
        )
        assertEquals(1, LiveAdFilter.filter(fpk).size)
        assertEquals(1, LiveAdFilter.filter(sub).size)
    }

    @Test
    fun enterLiveForcesFpkAndShortTtl() {
        assertTrue(LiveRefreshPolicy.forceFpkOnEnterLive())
        assertTrue(LiveRefreshPolicy.ZHIBO_CACHE_TTL_MS <= 60_000L)
    }
}
