package app.fnstream.mobile

import app.fnstream.mobile.core.DecodePolicy
import app.fnstream.mobile.core.LiveBufferPolicy
import app.fnstream.mobile.core.LiveStallPolicy
import app.fnstream.mobile.core.PosterWallLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.19：海报白圈调细+两行完整露出；直播源卡延长缓冲、
 * 不切解码，解码真错误才切引擎（软解黑屏仍 3 秒）。
 */
class Tv119Test {
    @Test fun posterRingThinnerAndGapsWider() {
        assertEquals(6, PosterWallLayout.COLUMNS)
        assertEquals(2f, PosterWallLayout.FOCUS_BORDER_DP, 0.001f)
        assertTrue(PosterWallLayout.UNFOCUSED_BORDER_DP < 1.2f)
        assertTrue(PosterWallLayout.H_GAP_DP in 12f..18f)
        assertTrue(PosterWallLayout.V_GAP_DP >= 16f)
        assertTrue(PosterWallLayout.FOCUS_SCALE < 1.05f)
    }

    @Test fun twoPosterRowsFullyFitTypicalTv() {
        // 960x540dp 电视：点播标题+分类胶囊后海报墙可用高约 444
        val wall = PosterWallLayout.layout(904f, 444f)
        assertTrue(PosterWallLayout.twoRowsFit(444f, wall.cardHeightDp))
        // 保持竖版 2:3，五列+间隔+左右内边距不超可用宽
        assertEquals(
            wall.cardWidthDp * 3f / 2f, wall.cardHeightDp, 0.01f,
        )
        val totalW = wall.sidePadDp * 2 + wall.cardWidthDp * 6 +
            PosterWallLayout.H_GAP_DP * 5
        assertTrue(totalW <= 904.01f)
        // 焦点放大溢出被行距/内边距吸收，第二行底部不裁
        val overflowY = wall.cardHeightDp *
            (PosterWallLayout.FOCUS_SCALE - 1f) / 2f
        assertTrue(overflowY <= PosterWallLayout.CONTENT_PAD_V_DP)
        assertTrue(overflowY <= PosterWallLayout.V_GAP_DP / 2f)
    }

    @Test fun twoRowsFitAcrossDensities() {
        // 不同密度电视可用区（宽x海报墙高）都必须两行完整
        listOf(
            904f to 444f, 1224f to 624f, 1384f to 714f,
            904f to 380f, 1224f to 500f,
        ).forEach { (w, h) ->
            val wall = PosterWallLayout.layout(w, h)
            assertTrue(
                "w=$w h=$h cardH=${wall.cardHeightDp}",
                PosterWallLayout.twoRowsFit(h, wall.cardHeightDp),
            )
        }
    }

    @Test fun networkStallWaitsLongerSoftBlackScreenStillFast() {
        assertEquals(
            3_000L,
            LiveStallPolicy.noFirstFrameThreshold(true, true),
        )
        assertEquals(
            15_000L,
            LiveStallPolicy.noFirstFrameThreshold(true, false),
        )
        assertEquals(
            20_000L,
            LiveStallPolicy.noFirstFrameThreshold(false, false),
        )
        assertEquals(30_000L, LiveStallPolicy.BUFFERING_MS)
        assertEquals(15_000L, LiveStallPolicy.POSITION_STALL_MS)
        val t0 = 100_000L
        // 网络阶段 6 秒（旧阈值）不再判定，12 秒才判定
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 6_000, t0, false, true, t0, t0, false,
            ),
        )
        assertEquals(
            LiveStallPolicy.Verdict.NO_FIRST_FRAME,
            LiveStallPolicy.verdict(
                t0 + 20_000, t0, false, true, t0, t0, false,
            ),
        )
        // 久缓冲 7 秒（旧阈值）不再判定，15 秒才判定
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 7_000, t0, true, true, t0, t0, false,
            ),
        )
        assertEquals(
            LiveStallPolicy.Verdict.BUFFERING,
            LiveStallPolicy.verdict(
                t0 + 30_000, t0, true, true, t0, t0, false,
            ),
        )
    }

    @Test fun networkSourceNeverSwitchesEngineDecodeDoes() {
        val network = LiveStallPolicy.FailureKind.NETWORK_SOURCE
        val decode = LiveStallPolicy.FailureKind.DECODE
        assertEquals(
            network,
            LiveStallPolicy.failureKind("[网络阶段] 无首帧超时", false),
        )
        assertEquals(
            network,
            LiveStallPolicy.failureKind("[网络阶段] 长时间缓冲", false),
        )
        assertEquals(
            network,
            LiveStallPolicy.failureKind("播放失败（ERROR_CODE_IO_NETWORK）", false),
        )
        assertEquals(
            decode,
            LiveStallPolicy.failureKind("软解黑屏无首帧超时", true),
        )
        assertEquals(
            decode,
            LiveStallPolicy.failureKind(
                "播放失败（ERROR_CODE_DECODER_INIT_FAILED）", false,
            ),
        )
        assertEquals(
            decode,
            LiveStallPolicy.failureKind(
                "播放失败（ERROR_CODE_DECODING_FORMAT_UNSUPPORTED）", false,
            ),
        )
        // 1.0.21 解析类归源/缓冲，不切引擎
        assertEquals(
            network,
            LiveStallPolicy.failureKind(
                "播放失败（ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED）",
                false,
            ),
        )
        // 1.0.21 源卡：同台重连→切线→停本台，永不切引擎不跑台
        assertEquals(
            LiveStallPolicy.Recovery.RECONNECT_SAME,
            LiveStallPolicy.recoveryFor(network, true, 2, true),
        )
        assertEquals(
            LiveStallPolicy.Recovery.GIVE_UP,
            LiveStallPolicy.recoveryFor(network, true, 0, true, 0),
        )
        // 解码真错误：先切引擎
        assertEquals(
            LiveStallPolicy.Recovery.SWITCH_ENGINE,
            LiveStallPolicy.recoveryFor(decode, true, 2, true),
        )
        // 源卡自动换台上限收紧到 5 台、节奏拉长
        assertEquals(0, LiveStallPolicy.autoAdvanceCap(network, 100))
        assertEquals(10, LiveStallPolicy.autoAdvanceCap(decode, 100))
        assertTrue(LiveStallPolicy.NETWORK_RECONNECT_DELAY_MS > 1_500L)
        assertTrue(LiveStallPolicy.NETWORK_ADVANCE_DELAY_MS > 800L)
    }

    @Test fun liveRebufferWaitsLongerStartUnchanged() {
        // 起播 1s（1.0.25 降门槛）/重缓冲 5s，频繁卡升 8s
        assertEquals(1_000, DecodePolicy.exoBuffer(true, 0).startMs)
        assertEquals(5_000, DecodePolicy.exoBuffer(true, 0).rebufferMs)
        assertEquals(6_500, DecodePolicy.exoBuffer(true, 3).rebufferMs)
        assertEquals(8_000, DecodePolicy.exoBuffer(true, 9).rebufferMs)
        // 点播缓冲口径不动
        assertEquals(800, DecodePolicy.exoBuffer(false, 9).startMs)
        assertEquals(2_000, DecodePolicy.exoBuffer(false, 9).rebufferMs)
    }

    @Test fun liveHintSpeedFormat() {
        assertEquals("测速中", LiveBufferPolicy.formatSpeed(0))
        assertEquals("800 Kbps", LiveBufferPolicy.formatSpeed(800))
        assertEquals("2.5 Mbps", LiveBufferPolicy.formatSpeed(2500))
        val wall = PosterWallLayout.layout(904f, 444f)
        assertTrue(wall.sidePadDp <= 16f)
    }
}
