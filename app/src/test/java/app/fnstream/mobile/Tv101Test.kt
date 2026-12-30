package app.fnstream.mobile

import app.fnstream.mobile.core.Startup
import app.fnstream.mobile.core.TimedCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.1：订阅变更即失效的缓存 clear + 启动分段打点纯计算。 */
class Tv101Test {
    @Test
    fun timedCacheClearDropsAll() {
        val c = TimedCache<String, Int>(maxEntries = 4, ttlMs = 60_000)
        c.put("a", 1); c.put("b", 2)
        c.clear()
        assertNull(c.get("a"))
        assertNull(c.get("b"))
        assertEquals(0, c.size())
        // 清后可重新写入（失效后重新拉取回填）
        c.put("a", 3)
        assertEquals(3, c.get("a"))
    }

    @Test
    fun startupStageLinesOffsetsAndDeltas() {
        val lines = Startup.stageLines(
            processStartMs = 1000,
            stages = listOf(
                Startup.Stage("Activity创建", 1200),
                Startup.Stage("首帧", 1500),
                Startup.Stage("会话加载完", 2100),
            ),
        )
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("距启动 200ms"))
        assertTrue(lines[0].contains("本段 200ms"))
        assertTrue(lines[1].contains("距启动 500ms"))
        assertTrue(lines[1].contains("本段 300ms"))
        assertTrue(lines[2].contains("本段 600ms"))
    }

    @Test
    fun startupStageLinesInvalidStartEmpty() {
        assertTrue(
            Startup.stageLines(-1, listOf(Startup.Stage("首帧", 10)))
                .isEmpty(),
        )
    }
}
