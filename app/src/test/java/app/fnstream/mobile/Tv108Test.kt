package app.fnstream.mobile

import app.fnstream.mobile.core.ChannelNameNormalizer
import app.fnstream.mobile.core.TvTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class Tv108Test {

    @Test
    fun threeNewDarkThemes() {
        // 1.0.9 只留三套内置，1.0.13 加自定义；旧纯黑/深灰迁移影院
        assertEquals(4, TvTheme.entries.size)
        assertEquals("深蓝灰横幅推荐", TvTheme.DEEP_BLUE_GRAY.label)
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey("pure_black_left"))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey("dark_gray_top"))
        assertEquals("Liquid Glass 液态玻璃", TvTheme.LIQUID_GLASS.label)
    }

    @Test
    fun wordmarkFallbackOnly() {
        // 台标死链/无图时字标兜底取台名前四字
        assertEquals("CCTV", ChannelNameNormalizer.wordmark("CCTV-1 综合"))
        assertEquals("电视", ChannelNameNormalizer.wordmark(""))
    }
}
