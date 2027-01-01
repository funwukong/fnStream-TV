package app.fnstream.mobile

import app.fnstream.mobile.core.HomeHero
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.ui.Accent
import app.fnstream.mobile.ui.Bg
import app.fnstream.mobile.ui.TextMain
import app.fnstream.mobile.ui.TextSub
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ThemeHeroTest {
    private fun luminance(c: Color): Double {
        fun f(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92
            else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * f(c.red) + 0.7152 * f(c.green) + 0.0722 * f(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun cinemaThemeContrast() {
        // 1.0.17 FongMi 绿：绿底白字大字可读，绿通道占优
        assertTrue("主文字对比度", contrast(TextMain, Bg) >= 3.0)
        assertTrue("绿底", Bg.green > Bg.red && Bg.green > Bg.blue)
        assertTrue("强调色偏黄", Accent.red > 0.8f && Accent.green > 0.7f)
    }

    private fun item(guid: String, poster: String = "") = MediaItem(
        guid = guid, title = guid, type = "Movie", poster = poster,
    )

    @Test
    fun heroPickPrefersPoster() {
        val a = item("a")
        val b = item("b", "http://x/b.jpg")
        assertEquals(b, HomeHero.pick(listOf(a, b)))
        assertEquals(a, HomeHero.pick(listOf(a)))
        assertEquals(b, HomeHero.pick(emptyList(), listOf(a, b)))
        assertNull(HomeHero.pick(emptyList(), emptyList()))
    }

    @Test
    fun heroMetaLine() {
        val m = MediaItem(
            guid = "g", title = "沙丘", type = "Movie", poster = "",
            year = "2024", score = "8.6",
            genres = listOf("科幻", "冒险", "史诗", "剧情"),
            numberOfEpisodes = 0,
        )
        assertEquals("2024 · ★8.6 · 科幻 / 冒险 / 史诗", HomeHero.metaLine(m))
        assertEquals("", HomeHero.metaLine(item("x")))
    }
}
