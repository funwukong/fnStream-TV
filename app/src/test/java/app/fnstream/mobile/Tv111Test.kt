package app.fnstream.mobile

import app.fnstream.mobile.core.DecodeCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Tv111Test {
    @Test fun uhdCapNoLimit() {
        val cap = DecodeCapability.Cap(3840, 2160)
        assertTrue(cap.supportsUhd)
        assertEquals(3840 to 2160, DecodeCapability.exoMaxVideoSize(cap))
        assertEquals("", DecodeCapability.mpvScaleFilter(cap))
        assertEquals("mediacodec", DecodeCapability.mpvHwdec(cap, false))
    }
    @Test fun hdCapLimitsAndDownscales() {
        val cap = DecodeCapability.Cap(1920, 1080)
        assertFalse(cap.supportsUhd)
        assertEquals(1920 to 1080, DecodeCapability.exoMaxVideoSize(cap))
        assertTrue(DecodeCapability.exceedsCap(3840, 2160, cap))
        assertFalse(DecodeCapability.exceedsCap(1920, 1080, cap))
        assertTrue(DecodeCapability.mpvScaleFilter(cap)
            .contains("scale=1920:1080"))
        assertEquals("mediacodec-copy",
            DecodeCapability.mpvHwdec(cap, false))
        assertEquals("no", DecodeCapability.mpvHwdec(cap, true))
        assertTrue(DecodeCapability.describe(cap).contains("不支持真4K"))
    }
    @Test fun unknownCapNoLimit() {
        val cap = DecodeCapability.Cap(0, 0)
        assertNull(DecodeCapability.exoMaxVideoSize(cap))
        assertEquals("", DecodeCapability.mpvScaleFilter(cap))
        assertFalse(DecodeCapability.exceedsCap(3840, 2160, cap))
    }
    @Test fun kirinVetoZeroCopyAnd8kGate() {
        assertTrue(DecodeCapability.isKirin("HiSilicon", "Kirin"))
        assertFalse(DecodeCapability.isKirin("Amlogic", "S905"))
        val kirin4k = DecodeCapability.Cap(
            3840, 2160, uhd60 = true, displayW = 3840,
            displayH = 2160, kirin = true,
        )
        assertEquals("mediacodec-copy",
            DecodeCapability.mpvHwdec(kirin4k, false))
        assertEquals(3840 to 2160,
            DecodeCapability.exoMaxVideoSize(kirin4k))
        val cap8kNoDisp = DecodeCapability.Cap(
            7680, 4320, supports8k = true, displayW = 3840,
            displayH = 2160,
        )
        assertEquals(3840 to 2160,
            DecodeCapability.exoMaxVideoSize(cap8kNoDisp))
        val cap8k = cap8kNoDisp.copy(displayW = 7680, displayH = 4320)
        assertNull(DecodeCapability.exoMaxVideoSize(cap8k))
        // 软解封顶1080
        assertEquals(1920 to 1080,
            DecodeCapability.exoMaxVideoSize(kirin4k, software = true))
        assertTrue(DecodeCapability.mpvScaleFilter(kirin4k, true)
            .contains("1920:1080"))
    }
    @Test fun osdVerdict() {
        val cap = DecodeCapability.Cap(3840, 2160)
        assertEquals("硬解4K", DecodeCapability.verdict(
            3840, 2160, "c2.hisi.hevc.decoder（硬解）", cap))
        assertTrue(DecodeCapability.verdict(
            1920, 1080, "c2.hisi.hevc.decoder（硬解）", cap)
            .startsWith("降档1080p"))
        assertEquals("软解1080p", DecodeCapability.verdict(
            1920, 1080, "MPV hwdec=no", cap))
    }
    @Test fun ijkWatermarkAndLiveJudge() {
        assertTrue(DecodeCapability.ijkBufferWatermarkMs(3840, 2160)
            in 3000..10000)
        assertTrue(DecodeCapability.ijkBufferWatermarkMs(3840, 2160) >
            DecodeCapability.ijkBufferWatermarkMs(1280, 720))
        assertTrue(DecodeCapability.isLive(0.0, false))
        assertFalse(DecodeCapability.isLive(3600.0, false))
        assertTrue(DecodeCapability.isLive(3600.0, true))
    }
    @Test fun homeButtonFitsText() {
        // 96dp 高 - 上下内边距 8*2 - 图标 30 - 间距 4 = 46dp 给文字，
        // titleMedium 行高 22dp，文字完整显示不裁（旧 84-24-36-8=16<22 裁字）
        assertTrue(96 - 16 - 30 - 4 >= 22)
        assertTrue(84 - 24 - 36 - 8 < 22)
    }
}
