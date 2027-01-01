package app.fnstream.mobile

import app.fnstream.mobile.core.DecodeCapability
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Tv112Test {
    @Test fun hardSoftUnifiedToggle() {
        assertTrue(DecodePolicy.isHard(DecodeMode.HARDWARE_FIRST))
        assertTrue(DecodePolicy.isHard(DecodeMode.AUTO))
        assertFalse(DecodePolicy.isHard(DecodeMode.SOFTWARE))
        assertEquals(
            DecodeMode.SOFTWARE,
            DecodePolicy.toggleHardSoft(DecodeMode.HARDWARE_FIRST),
        )
        assertEquals(
            DecodeMode.HARDWARE_FIRST,
            DecodePolicy.toggleHardSoft(DecodeMode.SOFTWARE),
        )
    }

    @Test fun flipOnlyDecodeOrOutputOnce() {
        assertTrue(
            DecodePolicy.shouldFlip(DecodePolicy.ErrorStage.DECODE, false)
        )
        assertTrue(
            DecodePolicy.shouldFlip(DecodePolicy.ErrorStage.OUTPUT, false)
        )
        assertFalse(
            DecodePolicy.shouldFlip(DecodePolicy.ErrorStage.DECODE, true)
        )
        assertFalse(
            DecodePolicy.shouldFlip(DecodePolicy.ErrorStage.NETWORK, false)
        )
        assertFalse(
            DecodePolicy.shouldFlip(DecodePolicy.ErrorStage.DRM, false)
        )
    }

    @Test fun classifyStages() {
        assertEquals(
            DecodePolicy.ErrorStage.DECODE,
            DecodePolicy.classify("ERROR_CODE_DECODER_INIT_FAILED"),
        )
        assertEquals(
            DecodePolicy.ErrorStage.NETWORK,
            DecodePolicy.classify("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT"),
        )
        assertEquals(
            DecodePolicy.ErrorStage.PARSE,
            DecodePolicy.classify("ERROR_CODE_PARSING_MANIFEST_MALFORMED"),
        )
        assertEquals(
            DecodePolicy.ErrorStage.DRM,
            DecodePolicy.classify("widevine license failed"),
        )
        assertTrue(DecodePolicy.stagedReason("x").startsWith("["))
    }

    @Test fun tunnelBlackScreen() {
        assertTrue(DecodePolicy.tunnelEnabled(true, false))
        assertFalse(DecodePolicy.tunnelEnabled(true, true))
        assertTrue(
            DecodePolicy.tunnelBlackScreen(true, true, 5.0, 0, 7000)
        )
        assertFalse(
            DecodePolicy.tunnelBlackScreen(true, true, 5.0, 3840, 7000)
        )
        assertFalse(
            DecodePolicy.tunnelBlackScreen(false, true, 5.0, 0, 7000)
        )
    }

    @Test fun seamlessFrameRate() {
        assertEquals(50f, DecodePolicy.seamlessFrameRate(50f, true))
        assertNull(DecodePolicy.seamlessFrameRate(50f, false))
        assertNull(DecodePolicy.seamlessFrameRate(0f, true))
        assertNull(DecodePolicy.seamlessFrameRate(120f, true))
    }

    @Test fun ijkPresets() {
        val stable = DecodePolicy.ijkOptions(DecodePolicy.IjkPreset.STABLE)
        assertEquals(1L, stable.packetBuffering)
        assertEquals(8000L, stable.lastMs) // 1.0.21
        val low = DecodePolicy.ijkOptions(DecodePolicy.IjkPreset.LOW_LATENCY)
        assertEquals(0L, low.packetBuffering)
        assertEquals(1000L, low.lastMs)
        assertTrue(low.fastProbe)
    }

    @Test fun mpvDirectConditions() {
        val cap = DecodeCapability.Cap(3840, 2160)
        assertEquals(
            "mediacodec,mediacodec-copy",
            DecodePolicy.mpvHwdec(cap, false, false, false, false),
        )
        assertEquals(
            "mediacodec-copy",
            DecodePolicy.mpvHwdec(cap, false, true, false, false),
        )
        assertEquals(
            "mediacodec-copy",
            DecodePolicy.mpvHwdec(
                cap.copy(kirin = true), false, false, false, false,
            ),
        )
        assertEquals(
            "no", DecodePolicy.mpvHwdec(cap, true, false, false, false),
        )
    }

    @Test fun pathLearningExcludeAndClear() {
        val key = DecodePolicy.pathKey("EXO", "hevc", 3840, 2160, true)
        var records = emptyList<DecodePolicy.PathRecord>()
        records = DecodePolicy.recordFailure(records, key, 1000)
        assertFalse(DecodePolicy.isExcluded(records, key, 2000))
        records = DecodePolicy.recordFailure(records, key, 2000)
        assertTrue(DecodePolicy.isExcluded(records, key, 3000))
        assertFalse(
            DecodePolicy.isExcluded(
                records, key, 2000 + DecodePolicy.LEARN_TTL_MS + 1,
            )
        )
        records = DecodePolicy.recordSuccess(records, key)
        assertFalse(DecodePolicy.isExcluded(records, key, 3000))
        val round = DecodePolicy.decodeRecords(
            DecodePolicy.encodeRecords(
                listOf(DecodePolicy.PathRecord(key, 2, 123))
            )
        )
        assertEquals(2, round.single().consecutiveFailures)
    }

    @Test fun lagCorrection() {
        assertEquals(
            DecodePolicy.LagAction.NONE,
            DecodePolicy.lagAction(10.0, 1.0, 0, 0, Long.MAX_VALUE),
        )
        assertEquals(
            DecodePolicy.LagAction.SEEK_EDGE,
            DecodePolicy.lagAction(40.0, 0.0, 0, 0, Long.MAX_VALUE),
        )
        assertEquals(
            DecodePolicy.LagAction.REBUILD,
            DecodePolicy.lagAction(40.0, 0.0, 1, 0, Long.MAX_VALUE),
        )
        assertEquals(
            DecodePolicy.LagAction.NONE,
            DecodePolicy.lagAction(40.0, 0.0, 1, 2, Long.MAX_VALUE),
        )
        assertEquals(
            DecodePolicy.LagAction.NONE,
            DecodePolicy.lagAction(40.0, 0.0, 0, 0, 1000),
        )
    }

    @Test fun exoBufferAutoTier() {
        assertEquals(1000, DecodePolicy.exoBuffer(true, 0).startMs) // 1.0.25
        assertEquals(6500, DecodePolicy.exoBuffer(true, 3).rebufferMs)
        assertEquals(8000, DecodePolicy.exoBuffer(true, 9).rebufferMs)
        assertEquals(800, DecodePolicy.exoBuffer(false, 9).startMs)
    }

    @Test fun softLoadTiers() {
        assertEquals(
            DecodePolicy.SoftLoad.AGGRESSIVE,
            DecodePolicy.effectiveSoftLoad(DecodePolicy.SoftLoad.AUTO, 3840),
        )
        assertEquals(
            DecodePolicy.SoftLoad.GENTLE,
            DecodePolicy.effectiveSoftLoad(DecodePolicy.SoftLoad.AUTO, 1280),
        )
        assertEquals(
            48L,
            DecodePolicy.softOptions(DecodePolicy.SoftLoad.AGGRESSIVE)
                .ijkSkipLoopFilter,
        )
        assertEquals(
            "nonref",
            DecodePolicy.softOptions(DecodePolicy.SoftLoad.GENTLE)
                .mpvSkipLoopFilter,
        )
    }
}
