package app.fnstream.mobile

import app.fnstream.mobile.ui.EngineFallback
import app.fnstream.mobile.ui.PlayEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.0.2：切引擎失败自动回退可播引擎的顺序。 */
class Tv102Test {
    @Test
    fun manualSwitchFailureReturnsToLastPlayable() {
        assertEquals(
            if (BuildConfig.PLAYBACK_SAFE_QA) null else PlayEngine.MPV,
            EngineFallback.next(
                PlayEngine.IJK,
                tried = setOf(PlayEngine.IJK),
                lastPlayable = PlayEngine.MPV,
            ),
        )
    }

    @Test
    fun fallbackOrderExoMpvIjkSkippingTried() {
        assertEquals(
            if (BuildConfig.PLAYBACK_SAFE_QA) null else PlayEngine.EXO,
            EngineFallback.next(
                PlayEngine.IJK, setOf(PlayEngine.IJK), null,
            ),
        )
        assertEquals(
            if (BuildConfig.PLAYBACK_SAFE_QA) null else PlayEngine.MPV,
            EngineFallback.next(
                PlayEngine.EXO,
                setOf(PlayEngine.EXO, PlayEngine.IJK),
                null,
            ),
        )
    }

    @Test
    fun allTriedReturnsNull() {
        assertNull(
            EngineFallback.next(
                PlayEngine.EXO,
                setOf(PlayEngine.EXO, PlayEngine.MPV, PlayEngine.IJK),
                PlayEngine.MPV,
            ),
        )
    }
}
