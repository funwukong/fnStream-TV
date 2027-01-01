package app.fnstream.mobile

import app.fnstream.mobile.core.DecodePolicy
import app.fnstream.mobile.core.LiveBufferPolicy
import app.fnstream.mobile.core.LiveStallPolicy
import app.fnstream.mobile.core.PerfPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.21 直播缓冲三批 1-10。 */
class Tv121Test {
    @Test fun waterGrowingNeverJudgedDead() {
        val t0 = 100_000L
        // 水位在涨：缓冲 40 秒（超 30 阈值）不判死
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 40_000, t0, true, true, t0, t0, false,
                bufferedAheadSec = 2.0, waterGrowing = true,
            ),
        )
        // 水位不涨且低于 1 秒：30 秒判缓冲
        assertEquals(
            LiveStallPolicy.Verdict.BUFFERING,
            LiveStallPolicy.verdict(
                t0 + 30_000, t0, true, true, t0, t0, false,
                bufferedAheadSec = 0.5, waterGrowing = false,
            ),
        )
        // 水位已够还缓冲：解码侧停滞按墙钟判
        assertEquals(
            LiveStallPolicy.Verdict.BUFFERING,
            LiveStallPolicy.verdict(
                t0 + 30_000, t0, true, true, t0, t0, false,
                bufferedAheadSec = 8.0, waterGrowing = true,
            ),
        )
        // 硬上限 90 秒：水位涨也判
        assertFalse(LiveBufferPolicy.waterAlive(2.0, true, 90_000))
        assertTrue(LiveBufferPolicy.waterAlive(2.0, true, 40_000))
    }

    @Test fun patienceThresholds() {
        assertEquals(20_000L, LiveStallPolicy.NO_FIRST_FRAME_MS)
        assertEquals(30_000L, LiveStallPolicy.BUFFERING_MS)
        assertEquals(
            3_000L,
            LiveStallPolicy.noFirstFrameThreshold(true, true),
        )
        val p = LiveBufferPolicy.profile(LiveBufferPolicy.Mode.STABLE)
        assertEquals(20_000L, p.noFirstFrameMs)
        assertEquals(30_000L, p.bufferingMs)
    }

    @Test fun sameChannelRecoveryNeverRunsAway() {
        val network = LiveStallPolicy.FailureKind.NETWORK_SOURCE
        assertEquals(
            LiveStallPolicy.Recovery.RECONNECT_SAME,
            LiveStallPolicy.recoveryFor(network, true, 2, true, 2),
        )
        assertEquals(
            LiveStallPolicy.Recovery.SWITCH_LINE,
            LiveStallPolicy.recoveryFor(network, true, 2, true, 0),
        )
        assertEquals(
            LiveStallPolicy.Recovery.GIVE_UP,
            LiveStallPolicy.recoveryFor(network, true, 0, true, 0),
        )
        assertEquals(0, LiveStallPolicy.autoAdvanceCap(network, 100))
        assertEquals(2_000L, LiveBufferPolicy.reconnectDelayMs(1))
        assertEquals(5_000L, LiveBufferPolicy.reconnectDelayMs(2))
    }

    @Test fun parseErrorsAreSourceNotDecode() {
        val network = LiveStallPolicy.FailureKind.NETWORK_SOURCE
        val decode = LiveStallPolicy.FailureKind.DECODE
        assertEquals(
            network,
            LiveStallPolicy.failureKind(
                "ERROR_CODE_PARSING_CONTAINER_MALFORMED", false,
            ),
        )
        assertEquals(
            network,
            LiveStallPolicy.failureKind(
                "ERROR_CODE_PARSING_MANIFEST_MALFORMED", false,
            ),
        )
        assertEquals(
            decode,
            LiveStallPolicy.failureKind(
                "ERROR_CODE_DECODER_INIT_FAILED", false,
                hasEnoughData = true,
            ),
        )
        // 没下到数据时解码词也不归解码（先当源卡）
        assertEquals(
            network,
            LiveStallPolicy.failureKind(
                "ERROR_CODE_DECODER_INIT_FAILED", false,
                hasEnoughData = false,
            ),
        )
        assertEquals(
            DecodePolicy.ErrorStage.PARSE,
            DecodePolicy.classify("ERROR_CODE_PARSING_CONTAINER_MALFORMED"),
        )
        assertFalse(
            DecodePolicy.shouldFlip(DecodePolicy.ErrorStage.PARSE, false),
        )
    }

    @Test fun bufferThresholdsRaised() {
        assertEquals(1_000, DecodePolicy.exoBuffer(true, 0).startMs) // 1.0.25 起播门槛降
        assertEquals(5_000, DecodePolicy.exoBuffer(true, 0).rebufferMs)
        assertEquals(8_000, DecodePolicy.exoBuffer(true, 9).rebufferMs)
        assertEquals(800, DecodePolicy.exoBuffer(false, 9).startMs)
        val tier = PerfPolicy.bufferTier(live = true)
        assertEquals(30_000, tier.minMs)
        // 1.0.25 回 1.0.22 基线时长上限 90s（无字节上限钳水位）
        assertEquals(90_000, tier.maxMs)
    }

    @Test fun abrDowngradeLadder() {
        assertFalse(LiveBufferPolicy.shouldDowngrade(1))
        assertTrue(LiveBufferPolicy.shouldDowngrade(2))
        assertEquals(1080, LiveBufferPolicy.downgradeCapHeight(2160))
        assertEquals(720, LiveBufferPolicy.downgradeCapHeight(1080))
        assertEquals(480, LiveBufferPolicy.downgradeCapHeight(720))
        assertEquals(0, LiveBufferPolicy.downgradeCapHeight(480))
        assertEquals(720, LiveBufferPolicy.upgradeCapHeight(480))
        assertTrue(LiveBufferPolicy.liveQualityAdaptive())
    }

    @Test fun hlsEdgeCatchupAndReload() {
        assertEquals(
            1.0f,
            LiveBufferPolicy.catchupSpeed(
                10.0, LiveBufferPolicy.Mode.STABLE,
            ), 0.001f,
        )
        assertTrue(
            LiveBufferPolicy.catchupSpeed(
                40.0, LiveBufferPolicy.Mode.STABLE,
            ) > 1.0f,
        )
        assertTrue(
            LiveBufferPolicy.shouldReloadPlaylist(
                "ERROR_CODE_PARSING_MANIFEST_MALFORMED", 0, true,
            ),
        )
        assertFalse(
            LiveBufferPolicy.shouldReloadPlaylist(
                "ERROR_CODE_PARSING_MANIFEST_MALFORMED", 2, true,
            ),
        )
        assertFalse(
            LiveBufferPolicy.shouldReloadPlaylist(
                "ERROR_CODE_DECODER_INIT_FAILED", 0, true,
            ),
        )
    }

    @Test fun threeEnginesAligned() {
        val mpv = LiveBufferPolicy.mpvCache(LiveBufferPolicy.Mode.STABLE)
        assertTrue(mpv.cachePause)
        assertEquals(1, mpv.cachePauseInitialSec)
        assertEquals(5, mpv.cachePauseWaitSec)
        val ijk = DecodePolicy.ijkOptions(DecodePolicy.IjkPreset.STABLE)
        assertEquals(1_000L, ijk.firstMs)
        assertEquals(5_000L, ijk.nextMs)
    }

    @Test fun osdAndModes() {
        val line = LiveBufferPolicy.osdLine(3.5, 8000, 6000, 2, "缓冲")
        assertTrue("水位" in line && "重缓冲 2" in line)
        assertEquals(
            LiveBufferPolicy.Mode.STABLE,
            LiveBufferPolicy.Mode.parse(null),
        )
        assertEquals(
            LiveBufferPolicy.Mode.BALANCED,
            LiveBufferPolicy.Mode.STABLE.next(),
        )
        assertEquals(
            500,
            DecodePolicy.exoBuffer(
                true, 0, LiveBufferPolicy.Mode.LOW_LATENCY,
            ).startMs,
        )
    }

    @Test fun decodeSwitchPreservesWaterManualClears() {
        // 切解码/引擎/同台重连不清，手动换台才清
        assertFalse(LiveBufferPolicy.shouldClearWater(true))
        assertTrue(LiveBufferPolicy.shouldClearWater(false))
        // 新播放器实测 0：显示保留水位衰减，不归零
        assertEquals(
            8.0, LiveBufferPolicy.displayedWater(0.0, 10.0, 2.0),
            0.001,
        )
        // 实测追上保留值即接管
        assertEquals(
            9.0, LiveBufferPolicy.displayedWater(9.0, 10.0, 2.0),
            0.001,
        )
        // 宽限期后回实测（真没数据不假装有水位）
        assertEquals(
            0.0, LiveBufferPolicy.displayedWater(0.0, 10.0, 20.0),
            0.001,
        )
        // 原生引擎水位未知 -1：宽限内显保留值
        assertEquals(
            7.0, LiveBufferPolicy.displayedWater(-1.0, 7.0, 0.0),
            0.001,
        )
        // 下载诊断不归零，新估算出来接管
        assertEquals(
            80_000,
            LiveBufferPolicy.displayedDownloadKbps(0, 80_000, 3.0),
        )
        assertEquals(
            30_000,
            LiveBufferPolicy.displayedDownloadKbps(
                30_000, 80_000, 3.0,
            ),
        )
        assertEquals(
            0,
            LiveBufferPolicy.displayedDownloadKbps(0, 80_000, 20.0),
        )
    }

    @Test fun softUhdStallFastBackToHard() {
        val t0 = 100_000L
        // 8K 软解已出画画面停滞 3 秒判（不等 15/30 秒）
        assertEquals(
            LiveStallPolicy.Verdict.POSITION_STALL,
            LiveStallPolicy.verdict(
                t0 + 3_000, t0, true, false, 0, t0, false,
                bufferedAheadSec = 6.0, waterGrowing = true,
                softActual = true, uhd = true,
            ),
        )
        // 8K 软解缓冲+水位不涨 5 秒判
        assertEquals(
            LiveStallPolicy.Verdict.BUFFERING,
            LiveStallPolicy.verdict(
                t0 + 5_000, t0, true, true, t0, t0, false,
                bufferedAheadSec = 0.5, waterGrowing = false,
                softActual = true, uhd = true,
            ),
        )
        // 水位在涨不误判（数据在来）
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 5_000, t0, true, true, t0, t0, false,
                bufferedAheadSec = 2.0, waterGrowing = true,
                softActual = true, uhd = true,
            ),
        )
        // 硬解 8K 稳定台不快速判（电视 8K 没问题不误伤）
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 5_000, t0, true, true, t0, t0, false,
                bufferedAheadSec = 0.5, waterGrowing = false,
                softActual = false, uhd = true,
            ),
        )
        // 普通台软解不套快速阈值
        assertEquals(
            LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(
                t0 + 3_000, t0, true, false, 0, t0, false,
                bufferedAheadSec = 6.0, waterGrowing = true,
                softActual = true, uhd = false,
            ),
        )
        // 软解停滞归解码（切回硬解），不归源卡跑台
        assertEquals(
            LiveStallPolicy.FailureKind.DECODE,
            LiveStallPolicy.failureKind("软解停滞水位不涨", true),
        )
    }

    @Test fun abrNeverHurtsUhdHardStable() {
        // UHD 硬解稳定：重缓冲 2 次不降档
        assertFalse(
            LiveBufferPolicy.shouldDowngrade(
                2, uhd = true, bufferedAheadSec = 6.0,
                downloadKbps = 80_000, bitrateKbps = 60_000,
            ),
        )
        // 水位不低或下载够码率：再多次也不降
        assertFalse(
            LiveBufferPolicy.shouldDowngrade(
                6, uhd = true, bufferedAheadSec = 3.0,
                downloadKbps = 10_000, bitrateKbps = 60_000,
            ),
        )
        assertFalse(
            LiveBufferPolicy.shouldDowngrade(
                6, uhd = true, bufferedAheadSec = 0.5,
                downloadKbps = 50_000, bitrateKbps = 60_000,
            ),
        )
        // 仅水位持续低+下载明显低于码率才降
        assertTrue(
            LiveBufferPolicy.shouldDowngrade(
                4, uhd = true, bufferedAheadSec = 0.5,
                downloadKbps = 20_000, bitrateKbps = 60_000,
            ),
        )
        // UHD 降档下限 1080，不再往下
        assertEquals(
            1080, LiveBufferPolicy.downgradeCapHeight(4320, true),
        )
        assertEquals(
            0, LiveBufferPolicy.downgradeCapHeight(1080, true),
        )
        // 普通台原口径不变
        assertTrue(
            LiveBufferPolicy.shouldDowngrade(
                2, uhd = false, bufferedAheadSec = 6.0,
                downloadKbps = 80_000, bitrateKbps = 60_000,
            ),
        )
        assertEquals(
            720, LiveBufferPolicy.downgradeCapHeight(1080),
        )
    }
}
