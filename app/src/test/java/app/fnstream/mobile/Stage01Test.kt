package app.fnstream.mobile

import app.fnstream.mobile.core.EpgParser
import app.fnstream.mobile.core.EpgProgram
import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.LiveSourceMerger
import app.fnstream.mobile.core.Perf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 阶段0+1（2026-12-31）：基线口径 + 冻结治理回归。
 * EPG 时区/流式解析、合并 O(n) 语义、索引匹配、解析耗时汇总。
 */
class Stage01Test {
    @Before fun setUp() = Perf.resetForTest()

    @Test
    fun epgTimeWithOffsetUnchanged() {
        // 2026-12-29 08:00 +0800 = 2026-12-29 00:00 UTC
        val withTz = EpgParser.parseXmltvTime("20261229080000 +0800")
        val utc = EpgParser.parseXmltvTime("20261229000000 +0000")
        assertEquals(utc, withTz)
        // 负偏移
        assertEquals(
            utc,
            EpgParser.parseXmltvTime("20261228190000 -0500"),
        )
    }

    @Test
    fun epgTimeWithoutTzUsesDefaultOffset() {
        // 无时区按默认偏移（本地）理解，不再按 UTC 差 8 小时
        val noTz = EpgParser.parseXmltvTime(
            "20261229080000", defaultOffsetMinutes = 8 * 60,
        )
        val withTz = EpgParser.parseXmltvTime("20261229080000 +0800")
        assertEquals(withTz, noTz)
    }

    @Test
    fun epgTimeInvalidReturnsZero() {
        assertEquals(0L, EpgParser.parseXmltvTime("20261301080000 +0800"))
        assertEquals(0L, EpgParser.parseXmltvTime("20261229250000 +0800"))
        assertEquals(0L, EpgParser.parseXmltvTime("not-a-time"))
        assertEquals(0L, EpgParser.parseXmltvTime("20261229"))
    }

    @Test
    fun epgStreamingParseSkipsSelfClosingAndMatchesIndex() {
        val xml = """
            <tv>
              <channel id="cctv1">
                <display-name>CCTV-1</display-name>
                <display-name>央视一套</display-name>
                <icon src="https://example.com/c1.png"/>
              </channel>
              <channel id="hn"><display-name>湖南卫视</display-name></channel>
              <programme start="20261229080000" stop="20261229090000"
                  channel="cctv1"><title>新闻</title></programme>
              <programme start="20261229090000" stop="20261229100000"
                  channel="cctv1"/>
              <programme start="20261229080000" stop="20261229090000"
                  channel="hn"><title><![CDATA[快乐 & 大本营]]></title>
                  <desc>综艺</desc></programme>
            </tv>
        """.trimIndent()
        val data = EpgParser.parse(xml)
        // 自闭合 programme 跳过，只剩 1 档
        assertEquals(1, data.programsFor("cctv1", "").size)
        // 归一索引：别名/大小写 id/台名变体都命中
        assertEquals(1, data.programsFor("", "央视一套").size)
        assertEquals(
            "https://example.com/c1.png",
            data.logoFor("CCTV1", "", "任意"),
        )
        assertEquals(
            "https://example.com/c1.png",
            data.logoFor("", "", "CCTV1高清"),
        )
        assertEquals(
            "快乐 & 大本营",
            data.programsFor("hn", "")[0].title,
        )
        assertTrue(data.programsFor("", "不存在的台").isEmpty())
        assertEquals("", data.logoFor("", "", "不存在的台"))
    }

    @Test
    fun currentAndUpcomingBinarySearch() {
        val programs = (0 until 10).map { i ->
            EpgProgram(
                channelId = "c",
                title = "节目$i",
                startMs = i * 3600_000L,
                stopMs = (i + 1) * 3600_000L,
            )
        }
        val (current, upcoming) = EpgParser.currentAndUpcoming(
            programs, 3 * 3600_000L + 1000, upcomingLimit = 3,
        )
        assertEquals("节目3", current?.title)
        assertEquals(
            listOf("节目4", "节目5", "节目6"),
            upcoming.map { it.title },
        )
        val (none, all) = EpgParser.currentAndUpcoming(programs, -1)
        assertEquals(null, none)
        assertEquals(6, all.size)
        val (last, empty) = EpgParser.currentAndUpcoming(
            programs, 9 * 3600_000L + 1000,
        )
        assertEquals("节目9", last?.title)
        assertTrue(empty.isEmpty())
    }

    @Test
    fun liveMergeOrderSemanticsPreserved() {
        // fpk 同台不相邻：订阅同台线插到 fpk 同台最后一线之后
        val fpk = listOf(
            IptvChannel("CCTV-1", "https://a/1", "央视", source = "fpk"),
            IptvChannel("湖南卫视", "https://a/h", "卫视", source = "fpk"),
            IptvChannel("CCTV-1", "https://a/2", "央视", source = "fpk"),
        )
        val sub = listOf(
            IptvChannel("cctv1", "https://s/1", "我的"),
            IptvChannel("CCTV1高清", "https://s/2", "我的"),
            IptvChannel("东方卫视", "https://s/3", "卫视"),
            IptvChannel("东方卫视", "https://s/3", "卫视"),
        )
        val merged = LiveSourceMerger.merge(fpk, sub)
        assertEquals(
            listOf(
                "https://a/1", "https://a/h", "https://a/2",
                "https://s/1", "https://s/2", "https://s/3",
            ),
            merged.map { it.url },
        )
        // 插入线台名/分组以 fpk 首条为准
        assertEquals("CCTV-1", merged[3].name)
        assertEquals("央视", merged[3].group)
    }

    @Test
    fun perfParseSummaryAndPosterMemorySource() {
        Perf.recordParse("EPG", 120)
        Perf.recordParse("EPG", 80)
        Perf.recordParse("直播合并", 15)
        Perf.recordPoster(5, true, "MEMORY")
        Perf.recordPoster(500, true, "NETWORK")
        val text = Perf.summaryText()
        assertTrue(text.contains("解析 EPG n=2"))
        assertTrue(text.contains("解析 直播合并 n=1"))
        assertTrue(text.contains("命中率=50%"))
    }
}
