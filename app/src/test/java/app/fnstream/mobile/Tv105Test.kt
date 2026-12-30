package app.fnstream.mobile

import app.fnstream.mobile.core.PerfPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.5 第2批：起播缓冲分档 + 海报候选超时纯逻辑。 */
class Tv105Test {

    @Test
    fun vodBufferStartsFasterThanOld() {
        val tier = PerfPolicy.bufferTier(live = false)
        assertEquals(800, tier.startMs)
        assertEquals(2_000, tier.rebufferMs)
        assertEquals(120_000, tier.maxMs)
    }

    @Test
    fun liveBufferStartsFastest() {
        val live = PerfPolicy.bufferTier(live = true)
        val vod = PerfPolicy.bufferTier(live = false)
        assertTrue(live.startMs < vod.startMs)
        assertTrue(live.rebufferMs < vod.rebufferMs)
    }

    @Test
    fun posterTimeoutByCandidateCount() {
        assertEquals(8_000L, PerfPolicy.posterCandidateTimeoutMs(1))
        assertEquals(3_000L, PerfPolicy.posterCandidateTimeoutMs(2))
        assertEquals(3_000L, PerfPolicy.posterCandidateTimeoutMs(5))
    }
}
