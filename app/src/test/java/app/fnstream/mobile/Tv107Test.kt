package app.fnstream.mobile

import app.fnstream.mobile.core.SeekScrub
import app.fnstream.mobile.core.TvTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class Tv107Test {

    @Test
    fun themesTwoNewLightPlusCinema() {
        // 1.0.9 只留三套内置，1.0.13 加自定义；旧浅色迁移深蓝灰
        assertEquals(4, TvTheme.entries.size)
        assertEquals(TvTheme.DEEP_BLUE_GRAY, TvTheme.fromKey("ice_blue"))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey(null))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey("bogus"))
    }

    @Test
    fun scrubStepAcceleratesAndClamps() {
        assertEquals(10.0, SeekScrub.stepSec(0), 0.0)
        assertEquals(30.0, SeekScrub.stepSec(3), 0.0)
        assertEquals(60.0, SeekScrub.stepSec(8), 0.0)
        assertEquals(70.0, SeekScrub.step(60.0, 1, 0, 3600.0), 0.0)
        assertEquals(0.0, SeekScrub.step(5.0, -1, 0, 3600.0), 0.0)
        // 不越片尾前 1 秒，防触发完播
        assertEquals(3599.0, SeekScrub.step(3595.0, 1, 8, 3600.0), 0.0)
    }

    @Test
    fun scrubFractionRoundTrip() {
        assertEquals(1800.0, SeekScrub.fractionToSec(0.5f, 3600.0), 0.0)
        assertEquals(0.5f, SeekScrub.secToFraction(1800.0, 3600.0), 0.001f)
        assertEquals(0f, SeekScrub.secToFraction(10.0, 0.0), 0f)
        assertEquals(3599.0, SeekScrub.fractionToSec(1f, 3600.0), 0.0)
    }
}
