package app.fnstream.mobile

import app.fnstream.mobile.core.HiFi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Tv116Test {
    private fun v(w: Int, h: Int, br: Int) = HiFi.Variant(w, h, br)

    @Test fun pickHighestBitrateSinglePass() {
        val list = listOf(v(1280, 720, 2_000_000), v(3840, 2160, 20_000_000),
            v(1920, 1080, 8_000_000))
        assertEquals(1, HiFi.pickVariant(list, HiFi.QualityLock.AUTO_HIGHEST))
        assertEquals(2, HiFi.pickVariant(list, HiFi.QualityLock.LOCK_1080))
        assertEquals(0, HiFi.pickVariant(list, HiFi.QualityLock.LOCK_720))
        // 无符合档退回最高可用，不黑屏
        assertEquals(0, HiFi.pickVariant(
            listOf(v(3840, 2160, 20_000_000)), HiFi.QualityLock.LOCK_720))
        assertEquals(-1, HiFi.pickVariant(emptyList(), HiFi.QualityLock.LOCK_4K))
    }

    @Test fun fake4kVerdict() {
        assertTrue(HiFi.qualityVerdict("苏州4K", 1920, 1080, 5_000_000)
            .contains("名义4K实际1080p"))
        assertTrue(HiFi.qualityVerdict("CCTV-4K", 3840, 2160, 25_000_000)
            .startsWith("真4K"))
        assertTrue(HiFi.qualityVerdict("x", 3840, 2160, 4_000_000)
            .contains("低码率"))
    }

    @Test fun hdrEvidence() {
        assertEquals(HiFi.HdrKind.HDR10,
            HiFi.hdrKind("video/hevc", "hev1.2.4", 6, 6))
        assertEquals(HiFi.HdrKind.HLG,
            HiFi.hdrKind("video/hevc", null, 7, 6))
        assertEquals(HiFi.HdrKind.SDR,
            HiFi.hdrKind("video/avc", null, 3, 1))
        assertEquals(HiFi.HdrKind.DV,
            HiFi.hdrKind("video/dolby-vision", "dvhe.08.01", 6, 6))
        assertTrue(HiFi.hdrOutputCheck(HiFi.HdrKind.HDR10,
            setOf("HDR10"), 6, 6).contains("✓"))
        assertTrue(HiFi.hdrOutputCheck(HiFi.HdrKind.HDR10,
            emptySet(), 6, 6).contains("显示不支持"))
    }

    @Test fun dvProfileManualParse() {
        assertEquals(7, HiFi.dvProfile("dvhe.07.06"))
        assertEquals(8, HiFi.dvProfile("dvh1.08.01,mp4a.40.2"))
        assertEquals(5, HiFi.dvProfile("dvav.05.03"))
        assertEquals(0, HiFi.dvProfile("hev1.2.4.L153"))
        assertEquals(0, HiFi.dvProfile(null))
        assertTrue(HiFi.dvProfileVerdict(5, false, false).contains("偏色"))
        assertTrue(HiFi.dvProfileVerdict(8, true, false).contains("8.1"))
    }

    @Test fun audioPassthroughFallback() {
        assertTrue(HiFi.audioPath("audio/eac3", 6, setOf(6, 18),
            HiFi.AudioPref.AUTO).contains("直通"))
        assertTrue(HiFi.audioPath("audio/truehd", 8, setOf(6),
            HiFi.AudioPref.AUTO).contains("回退PCM"))
        assertTrue(HiFi.audioPath("audio/eac3", 6, setOf(6),
            HiFi.AudioPref.PCM).contains("强制混音"))
    }
}
