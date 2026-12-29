package app.fnstream.mobile

import app.fnstream.mobile.core.PosterSize
import app.fnstream.mobile.core.TimedCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatchATest {
    @Test
    fun timedCacheEvictsEldest() {
        val c = TimedCache<String, Int>(maxEntries = 2)
        c.put("a", 1); c.put("b", 2); c.get("a"); c.put("c", 3)
        assertEquals(1, c.get("a"))
        assertNull(c.get("b"))
        assertEquals(3, c.get("c"))
        assertEquals(2, c.size())
    }

    @Test
    fun timedCacheExpires() {
        var now = 0L
        val c = TimedCache<String, Int>(maxEntries = 4, ttlMs = 1000) { now }
        c.put("a", 1)
        now = 999
        assertEquals(1, c.get("a"))
        now = 1000
        assertNull(c.get("a"))
    }

    @Test
    fun posterSizeTiers() {
        // 130dp 卡：density 1.5 显示 195px、2.0 显示 260px，均留余量选档
        assertEquals(240, PosterSize.widthPx(130, 1.5f))
        assertEquals(320, PosterSize.widthPx(130, 2.0f))
        assertEquals(480, PosterSize.widthPx(130, 3.0f))
        assertEquals(480, PosterSize.heightPx(320))
    }
}
