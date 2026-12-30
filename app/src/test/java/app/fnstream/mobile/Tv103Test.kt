package app.fnstream.mobile

import app.fnstream.mobile.core.Perf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 1.0.3 测量基线：TTFF/海报统计纯计算与汇总。 */
class Tv103Test {
    @Before fun setUp() = Perf.resetForTest()

    @Test
    fun statsEmptyAndPercentiles() {
        assertNull(Perf.statsOf(emptyList()))
        val s = Perf.statsOf(listOf(300L, 100L, 200L, 1000L))!!
        assertEquals(4, s.count)
        assertEquals(1000L, s.lastMs)
        assertEquals(100L, s.minMs)
        assertEquals(200L, s.p50Ms)
        assertEquals(1000L, s.maxMs)
    }

    @Test
    fun ttffGroupedBySceneAndEngineWithFailures() {
        Perf.recordTtff("点播", "MPV", 800)
        Perf.recordTtff("点播", "MPV", 1200)
        Perf.recordTtff("直播", "EXO", 500)
        Perf.recordTtffFailure("点播", "IJK")
        val text = Perf.summaryText()
        assertTrue(text.contains("TTFF 点播/MPV n=2"))
        assertTrue(text.contains("TTFF 直播/EXO n=1"))
        assertTrue(text.contains("TTFF 点播/IJK 暂无样本 首帧前失败=1"))
    }

    @Test
    fun posterHitRateAndSources() {
        Perf.recordPoster(10, true, "MEMORY_CACHE")
        Perf.recordPoster(50, true, "DISK_CACHE")
        Perf.recordPoster(900, true, "NETWORK")
        Perf.recordPoster(8000, false, "")
        assertEquals(66, Perf.hitRatePercent(2, 3))
        assertEquals(-1, Perf.hitRatePercent(0, 0))
        val text = Perf.summaryText()
        assertTrue(text.contains("海报 尝试=4 成功=3 失败=1"))
        assertTrue(text.contains("命中率=66%"))
        assertTrue(text.contains("海报缓存耗时 n=2"))
        assertTrue(text.contains("海报网络耗时 n=1"))
    }
}
