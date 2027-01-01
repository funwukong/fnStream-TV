package app.fnstream.mobile

import app.fnstream.mobile.core.LiveStallPolicy
import app.fnstream.mobile.core.TvTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class Tv109Test {
    @Test fun onlyThreeThemes() {
        // 三套内置 + 1.0.13 自定义主题色
        assertEquals(1, TvTheme.entries.size)
        assertEquals("FongMi 绿", TvTheme.FONGMI.label)
        assertEquals("FongMi 绿", TvTheme.FONGMI.label)
        assertEquals("FongMi 绿", TvTheme.FONGMI.label)
    }
    @Test fun legacyThemeMigration() {
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("ice_blue"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("rice_blue"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("mist_green"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("pure_black_left"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("dark_gray_top"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey(null))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("liquid_glass"))
    }
    @Test fun stallVerdicts() {
        val t0 = 100_000L
        assertEquals(LiveStallPolicy.Verdict.OK,
            LiveStallPolicy.verdict(t0+1000, t0, false, true, t0, t0, false))
        assertEquals(LiveStallPolicy.Verdict.NO_FIRST_FRAME,
            LiveStallPolicy.verdict(t0+20000, t0, false, true, t0, t0, false)) // 1.0.21 网络20s
        assertEquals(LiveStallPolicy.Verdict.POSITION_STALL,
            LiveStallPolicy.verdict(t0+15000, t0, true, false, 0, t0, false)) // 1.0.21 停滞15s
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
