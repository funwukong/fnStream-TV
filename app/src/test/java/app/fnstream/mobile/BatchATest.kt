package app.fnstream.mobile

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

}
