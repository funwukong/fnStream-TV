package app.fnstream.mobile

import app.fnstream.mobile.core.DecodePolicy
import app.fnstream.mobile.core.LiveEnginePolicy
import app.fnstream.mobile.core.LiveStallPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.14 修「苏州4K MPV hwdec=no 软解黑屏约9秒」：
 * 4K/8K 直播优先 EXO 硬解、软解黑屏快速切引擎、看门狗阈值
 * 直播缩短、OSD 切台清旧分辨率、路径学习不误排除硬解。
 */
class Tv114Test {
    @Test fun uhdChannelDetect() {
        assertTrue(LiveEnginePolicy.isUhd("苏州4K", "地方"))
        assertTrue(LiveEnginePolicy.isUhd("爱上4K", ""))
        assertTrue(LiveEnginePolicy.isUhd("CCTV-8K", "中央"))
        assertTrue(LiveEnginePolicy.isUhd("凤凰UHD", ""))
        assertTrue(LiveEnginePolicy.isUhd("某台2160p", ""))
        assertTrue(LiveEnginePolicy.isUhd("某台", "4K频道"))
        assertFalse(LiveEnginePolicy.isUhd("CCTV-1", "中央"))
        assertFalse(LiveEnginePolicy.isUhd("湖南卫视", "卫视"))
        assertFalse(LiveEnginePolicy.isUhd("14K台", ""))
    }

    @Test fun watchdogThresholdsSoftFastNetworkRelaxed() {
        assertEquals(3_000L, LiveStallPolicy.noFirstFrameThreshold(true, true))
        assertEquals(3_000L, LiveStallPolicy.noFirstFrameThreshold(false, true))
        assertEquals(15_000L, LiveStallPolicy.noFirstFrameThreshold(true, false)) // 1.0.21
        assertEquals(20_000L, LiveStallPolicy.noFirstFrameThreshold(false, false)) // 1.0.21
        assertEquals(30_000L, LiveStallPolicy.BUFFERING_MS) // 1.0.21
        assertEquals(15_000L, LiveStallPolicy.POSITION_STALL_MS) // 1.0.21
        val t0 = 100_000L
        // 软解黑屏 3 秒判定无首帧（旧版 8 秒且位置前进误判出画）
        assertEquals(
            LiveStallPolicy.Verdict.NO_FIRST_FRAME,
            LiveStallPolicy.verdict(
                t0 + 3_000, t0, false, true, t0, t0, false,
                noFirstFrameMs = LiveStallPolicy
                    .noFirstFrameThreshold(uhd = true, softActual = true),
            ),
        )
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 2_999, t0, false, true, t0, t0, false,
                noFirstFrameMs = LiveStallPolicy
                    .noFirstFrameThreshold(uhd = true, softActual = true),
            ),
        )
    }

    @Test fun actualHardFromDecoderReadback() {
        assertEquals(false, LiveEnginePolicy.actualHard("MPV", "MPV hwdec=no"))
        assertEquals(
            true, LiveEnginePolicy.actualHard("MPV", "MPV hwdec=mediacodec"),
        )
        assertEquals(
            true,
            LiveEnginePolicy.actualHard("MPV", "MPV hwdec=mediacodec-copy"),
        )
        assertEquals(
            false, LiveEnginePolicy.actualHard("IJK", "IJK avcodec（软解）"),
        )
        assertEquals(
            true,
            LiveEnginePolicy.actualHard("IJK", "IJK MediaCodec（硬解）"),
        )
        assertEquals(
            true, LiveEnginePolicy.actualHard("EXO", "c2.qti.avc.decoder"),
        )
        assertEquals(
            false, LiveEnginePolicy.actualHard("EXO", "c2.android.avc.decoder"),
        )
        assertNull(LiveEnginePolicy.actualHard("MPV", ""))
        assertNull(LiveEnginePolicy.actualHard("MPV", "初始化中"))
    }

    @Test fun pathLearningDoesNotExcludeHard() {
        // MPV 软解 4K 黑屏失败两次：只排除 MPV 软解路径，
        // EXO 硬解 4K 路径不受连带排除
        val mpvSoft = DecodePolicy.pathKey("MPV", "", 3840, 0, false)
        var records = emptyList<DecodePolicy.PathRecord>()
        records = DecodePolicy.recordFailure(records, mpvSoft, 1_000)
        records = DecodePolicy.recordFailure(records, mpvSoft, 2_000)
        assertTrue(DecodePolicy.isExcluded(records, mpvSoft, 3_000))
        val exoHard = DecodePolicy.pathKey("EXO", "", 3840, 0, true)
        assertFalse(DecodePolicy.isExcluded(records, exoHard, 3_000))
        // 即使 EXO 硬解有排除记录，4K/8K 台也不跳过 EXO 硬解
        assertFalse(
            LiveEnginePolicy.shouldSkipCandidate("EXO", true, true, true),
        )
        assertTrue(
            LiveEnginePolicy.shouldSkipCandidate("MPV", true, true, true),
        )
        assertTrue(
            LiveEnginePolicy.shouldSkipCandidate("EXO", false, true, true),
        )
        assertFalse(
            LiveEnginePolicy.shouldSkipCandidate("MPV", true, true, false),
        )
        // 引擎真实出画清该引擎全部记录（含 unknown 桶旧记录）
        val unknown = DecodePolicy.pathKey("MPV", "", 0, 0, true)
        records = DecodePolicy.recordFailure(records, unknown, 2_500)
        records = DecodePolicy.recordSuccessEngine(records, "MPV")
        assertFalse(DecodePolicy.isExcluded(records, mpvSoft, 3_000))
        assertTrue(records.none { it.key.startsWith("mpv|") })
    }

    @Test fun monkInkWallpaper() {
        // MonkTV tv-tour 主题借鉴落地：暖墨黑壁纸可选可持久化
        assertEquals(
            app.fnstream.mobile.core.Wallpaper.MONK_INK,
            app.fnstream.mobile.core.Wallpaper.fromKey("monk_ink"),
        )
        assertEquals("暖墨黑", app.fnstream.mobile.core.Wallpaper.MONK_INK.label)
        assertTrue(
            app.fnstream.mobile.core.CustomTheme.PRESET_COLORS
                .contains("#FF3B30"),
        )
    }

    @Test fun osdResolutionLabel() {
        assertEquals("待出画", LiveEnginePolicy.resolutionLabel(0, 0))
        assertEquals("3840×2160", LiveEnginePolicy.resolutionLabel(3840, 2160))
        assertEquals("1920×1080", LiveEnginePolicy.resolutionLabel(1920, 1080))
    }
}
