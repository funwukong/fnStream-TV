package app.fnstream.mobile.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * 启动耗时记录：进程启动（Process.getStartElapsedRealtime）到首屏
 * 首帧可交互的毫秒数。MainActivity 记进程起点，FnApp 首帧后标记，
 * 设置/诊断页显示；本地只能测计算逻辑，真机耗时待盒子验收。
 */
object Startup {
    @Volatile var processStartElapsedMs: Long = -1L
    @Volatile var coldStartMs: Long = -1L
        private set

    /** 纯计算（可单测）：任一时间无效或倒挂返回 -1。 */
    fun computeColdStartMs(processStartMs: Long, firstFrameMs: Long): Long {
        if (processStartMs < 0 || firstFrameMs < processStartMs) return -1L
        return firstFrameMs - processStartMs
    }

    /** 首帧可交互时调用，只记第一次（冷启动），返回耗时 ms。 */
    @Synchronized
    fun markFirstInteractive(nowElapsedMs: Long): Long {
        if (coldStartMs >= 0) return coldStartMs
        coldStartMs = computeColdStartMs(processStartElapsedMs, nowElapsedMs)
        if (coldStartMs >= 0) {
            Diag.log("startup", "冷启动首屏可交互 ${coldStartMs}ms")
        }
        return coldStartMs
    }

    // ---- 启动分段打点（1.0.1 黑屏定责）：每段记绝对时刻，
    // 设置页显示距进程启动偏移与本段耗时，截图即可定位卡在哪段。
    data class Stage(val name: String, val atMs: Long)

    private val stageList = mutableListOf<Stage>()

    @Synchronized
    fun markStage(name: String, nowElapsedMs: Long) {
        if (stageList.any { it.name == name }) return
        stageList += Stage(name, nowElapsedMs)
        Diag.log("startup", "阶段 $name @${nowElapsedMs - processStartElapsedMs}ms")
    }

    @Synchronized
    fun stages(): List<Stage> = stageList.toList()

    /** 纯计算（可单测）：阶段行「名称 距启动Xms（本段Yms）」。 */
    fun stageLines(
        processStartMs: Long,
        stages: List<Stage>,
    ): List<String> {
        if (processStartMs < 0) return emptyList()
        var prev = processStartMs
        return stages.filter { it.atMs >= processStartMs }.map { s ->
            val line = "${s.name} 距启动 ${s.atMs - processStartMs}ms" +
                "（本段 ${s.atMs - prev}ms）"
            prev = s.atMs
            line
        }
    }

    fun summary(lastSavedMs: Long): String = when {
        coldStartMs >= 0 -> "本次冷启动首屏可交互 ${coldStartMs}ms" +
            if (lastSavedMs >= 0 && lastSavedMs != coldStartMs) {
                "（上次 ${lastSavedMs}ms）"
            } else {
                ""
            }
        lastSavedMs >= 0 -> "上次冷启动首屏可交互 ${lastSavedMs}ms（本次未记录）"
        else -> "尚未记录（冷启动进首页后自动记录）"
    }
}

/**
 * 最近观看本地缓存编解码（纯逻辑，可单测）：冷启动先显缓存海报行，
 * 后台刷新覆盖；只存展示字段，不存令牌/播放地址。
 */
object RecentCacheCodec {
    private const val MAX = 30

    fun encode(items: List<MediaItem>): String {
        val arr = JSONArray()
        items.take(MAX).forEach { item ->
            arr.put(
                JSONObject()
                    .put("guid", item.guid)
                    .put("title", item.title)
                    .put("type", item.type)
                    .put("poster", item.poster)
                    .put("year", item.year)
                    .put("score", item.score)
                    .put("ts", item.ts)
                    .put("duration", item.duration)
                    .put("ancestor", item.ancestorName)
            )
        }
        return arr.toString()
    }

    fun decode(json: String): List<MediaItem> {
        val arr = try {
            JSONArray(json)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<MediaItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val guid = o.optString("guid")
            if (guid.isEmpty()) continue
            val poster = o.optString("poster")
            out += MediaItem(
                guid = guid,
                title = o.optString("title"),
                type = o.optString("type"),
                poster = poster,
                year = o.optString("year"),
                score = o.optString("score"),
                ts = o.optDouble("ts", 0.0),
                duration = o.optDouble("duration", 0.0),
                ancestorName = o.optString("ancestor"),
                posterCandidates = listOf(poster).filter { it.isNotEmpty() },
            )
            if (out.size >= MAX) break
        }
        return out
    }
}
