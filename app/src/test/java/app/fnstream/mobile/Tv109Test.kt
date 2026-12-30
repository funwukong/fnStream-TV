package app.fnstream.mobile

import app.fnstream.mobile.core.LiveStallPolicy
import app.fnstream.mobile.core.TvTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class Tv109Test {
    @Test fun onlyThreeThemes() {
        // 三套内置 + 1.0.13 自定义主题色
        assertEquals(4, TvTheme.entries.size)
        assertEquals("深蓝灰横幅推荐", TvTheme.DEEP_BLUE_GRAY.label)
        assertEquals("影院", TvTheme.CINEMA.label)
        assertEquals("Liquid Glass 液态玻璃", TvTheme.LIQUID_GLASS.label)
    }
    @Test fun legacyThemeMigration() {
        assertEquals(TvTheme.DEEP_BLUE_GRAY, TvTheme.fromKey("ice_blue"))
        assertEquals(TvTheme.DEEP_BLUE_GRAY, TvTheme.fromKey("rice_blue"))
        assertEquals(TvTheme.DEEP_BLUE_GRAY, TvTheme.fromKey("mist_green"))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey("pure_black_left"))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey("dark_gray_top"))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey(null))
        assertEquals(TvTheme.LIQUID_GLASS, TvTheme.fromKey("liquid_glass"))
    }
    @Test fun stallVerdicts() {
        val t0 = 100_000L
        assertEquals(LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(t0+1000, t0, false, true, t0, t0, false))
        assertEquals(LiveStallPolicy.Verdict.NO_FIRST_FRAME,
            LiveStallPolicy.verdict(t0+8000, t0, false, true, t0, t0, false))
        assertEquals(LiveStallPolicy.Verdict.POSITION_STALL,
            LiveStallPolicy.verdict(t0+6000, t0, true, false, 0, t0, false))
        assertEquals(LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(t0+60000, t0, true, false, 0, t0, true))
    }
    @Test fun recoveryOrder() {
        assertEquals(LiveStallPolicy.Recovery.SWITCH_ENGINE,
            LiveStallPolicy.recovery(true, 2, true))
        assertEquals(LiveStallPolicy.Recovery.SWITCH_LINE,
            LiveStallPolicy.recovery(false, 2, true))
        assertEquals(LiveStallPolicy.Recovery.NEXT_CHANNEL,
            LiveStallPolicy.recovery(false, 0, true))
        assertEquals(LiveStallPolicy.Recovery.GIVE_UP,
            LiveStallPolicy.recovery(false, 0, false))
    }
}
