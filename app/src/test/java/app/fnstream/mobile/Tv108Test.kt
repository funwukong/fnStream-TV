package app.fnstream.mobile

import app.fnstream.mobile.core.ChannelNameNormalizer
import app.fnstream.mobile.core.TvTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class Tv108Test {

    @Test
    fun onlyFongmiTheme() {
        // 1.0.17 现有主题全部去掉，只留 FongMi 绿，旧偏好全迁移
        assertEquals(1, TvTheme.entries.size)
        assertEquals("FongMi 绿", TvTheme.FONGMI.label)
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("cinema"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("liquid_glass"))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey(null))
        assertEquals(TvTheme.FONGMI, TvTheme.fromKey("bogus"))
    }

    @Test
    fun wordmarkFallbackOnly() {
        // 台标死链/无图时字标兜底取台名前四字
        assertEquals("CCTV", ChannelNameNormalizer.wordmark("CCTV-1 综合"))
        assertEquals("电视", ChannelNameNormalizer.wordmark(""))
    }
}
