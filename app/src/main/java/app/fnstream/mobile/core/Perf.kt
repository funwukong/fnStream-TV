package app.fnstream.mobile.core

/**
 * 性能测量基线（只打点不改行为）：TTFF 按场景×引擎、海报命中/耗时、
 * 直播/EPG 解析耗时、冷启动分段汇总。只记计数与毫秒，
 * 不记片名/频道名/地址/令牌。进程内统计，重启清零；
 * 设置页「性能测量基线」与复制诊断日志可见，截图即可回传。
 *
 * 口径（阶段0统一，2026-12-31）：
 * - TTFF = 起播请求发出 -> 首帧出画。EXO 用 onRenderedFirstFrame，
 *   MPV/IJK 用 onPlaying（原生首帧近似），直播用视频尺寸出现。
 *   旧口径 EXO 用 STATE_READY（缓冲就绪≠出画，偏乐观），
 *   与新口径数据不可直接对比。
 * - 海报来源 = Coil DataSource（MEMORY_CACHE/DISK_CACHE/NETWORK），
 *   旧调用方传 "poster"/"tmdb" 导致命中率恒 0，已修正。
 */
object Perf {
    private const val MAX_SAMPLES = 200

    data class Stats(
        val count: Int,
        val lastMs: Long,
        val minMs: Long,
        val p50Ms: Long,
        val p95Ms: Long,
        val maxMs: Long,
    )

    /** 纯计算（可单测）：样本统计，空样本返回 null。 */
    fun statsOf(samples: List<Long>): Stats? {
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        fun pct(p: Double): Long {
            val idx = ((sorted.size - 1) * p).toInt()
            return sorted[idx.coerceIn(0, sorted.lastIndex)]
        }
        return Stats(
            count = sorted.size,
            lastMs = samples.last(),
            minMs = sorted.first(),
            p50Ms = pct(0.50),
            p95Ms = pct(0.95),
            maxMs = sorted.last(),
        )
    }

    // ---- TTFF：场景（点播/直播）× 引擎（EXO/MPV/IJK）----
    private val ttff = mutableMapOf<String, MutableList<Long>>()
    private val ttffFail = mutableMapOf<String, Int>()

    @Synchronized
    fun recordTtff(scene: String, engine: String, elapsedMs: Long) {
        if (elapsedMs < 0) return
        val key = "$scene/$engine"
        val list = ttff.getOrPut(key) { mutableListOf() }
        list += elapsedMs
        while (list.size > MAX_SAMPLES) list.removeAt(0)
        Diag.log("perf", "TTFF $key ${elapsedMs}ms")
    }

    /** 首帧前失败（换线/换引擎/报错）计数，与成功样本分开。 */
    @Synchronized
    fun recordTtffFailure(scene: String, engine: String) {
        val key = "$scene/$engine"
        ttffFail[key] = (ttffFail[key] ?: 0) + 1
        Diag.log("perf", "TTFF失败 $key 累计=${ttffFail[key]}")
    }

    // ---- 海报 UI 层：候选尝试、成功来源（内存/磁盘缓存/网络）、耗时 ----
    private var posterAttempts = 0
    private var posterOk = 0
    private var posterFail = 0
    private var posterMemoryHit = 0
    private var posterDiskHit = 0
    private var posterNetwork = 0
    private val posterOkMs = mutableListOf<Long>()
    private val posterCacheMs = mutableListOf<Long>()
    private val posterNetworkMs = mutableListOf<Long>()

    /**
     * @param source Coil DataSource 名：MEMORY_CACHE / DISK_CACHE /
     * NETWORK（失败传空）。传其它字符串会全记成网络，命中率失真。
     */
    @Synchronized
    fun recordPoster(elapsedMs: Long, ok: Boolean, source: String) {
        posterAttempts++
        if (!ok) {
            posterFail++
            return
        }
        posterOk++
        if (elapsedMs >= 0) {
            posterOkMs += elapsedMs
            while (posterOkMs.size > MAX_SAMPLES) posterOkMs.removeAt(0)
        }
        when (source) {
            "MEMORY_CACHE", "MEMORY" -> {
                posterMemoryHit++
                if (elapsedMs >= 0) posterCacheMs += elapsedMs
            }
            "DISK_CACHE" -> {
                posterDiskHit++
                if (elapsedMs >= 0) posterCacheMs += elapsedMs
            }
            else -> {
                posterNetwork++
                if (elapsedMs >= 0) posterNetworkMs += elapsedMs
            }
        }
        while (posterCacheMs.size > MAX_SAMPLES) posterCacheMs.removeAt(0)
        while (posterNetworkMs.size > MAX_SAMPLES) posterNetworkMs.removeAt(0)
    }

    // ---- 解析耗时：直播订阅/EPG/合并（冻结治理前后同口径对比）----
    private val parseMs = mutableMapOf<String, MutableList<Long>>()

    @Synchronized
    fun recordParse(label: String, elapsedMs: Long) {
        if (elapsedMs < 0) return
        val list = parseMs.getOrPut(label) { mutableListOf() }
        list += elapsedMs
        while (list.size > MAX_SAMPLES) list.removeAt(0)
        Diag.log("perf", "解析 $label ${elapsedMs}ms")
    }

    /** 纯计算（可单测）：命中率百分比，成功为 0 返回 -1。 */
    fun hitRatePercent(cacheHit: Int, ok: Int): Int =
        if (ok <= 0) -1 else (cacheHit * 100.0 / ok).toInt()

    private fun fmtStats(label: String, samples: List<Long>): String {
        val s = statsOf(samples) ?: return "$label 暂无样本"
        return "$label n=${s.count} 最近=${s.lastMs}ms " +
            "p50=${s.p50Ms}ms p95=${s.p95Ms}ms " +
            "min=${s.minMs}ms max=${s.maxMs}ms"
    }

    /** 设置页/诊断汇总行（冷启动分段由调用方拼 Startup 行）。 */
    @Synchronized
    fun summaryLines(): List<String> {
        val lines = mutableListOf<String>()
        lines += "性能测量基线（本次进程，重启清零）"
        val keys = (ttff.keys + ttffFail.keys).sorted()
        if (keys.isEmpty()) {
            lines += "TTFF 暂无样本（播点播/直播后自动记录）"
        } else {
            keys.forEach { key ->
                val fail = ttffFail[key] ?: 0
                lines += fmtStats("TTFF $key", ttff[key].orEmpty()) +
                    " 首帧前失败=$fail"
            }
        }
        val cacheHit = posterMemoryHit + posterDiskHit
        val rate = hitRatePercent(cacheHit, posterOk)
        lines += "海报 尝试=$posterAttempts 成功=$posterOk 失败=$posterFail " +
            "缓存命中=$cacheHit（内存=$posterMemoryHit 磁盘=$posterDiskHit）" +
            " 网络=$posterNetwork 命中率=" +
            if (rate >= 0) "$rate%" else "暂无"
        lines += fmtStats("海报成功耗时", posterOkMs)
        lines += fmtStats("海报缓存耗时", posterCacheMs)
        lines += fmtStats("海报网络耗时", posterNetworkMs)
        if (parseMs.isEmpty()) {
            lines += "解析耗时 暂无样本（进直播页后自动记录）"
        } else {
            parseMs.keys.sorted().forEach { label ->
                lines += fmtStats("解析 $label", parseMs[label].orEmpty())
            }
        }
        return lines
    }

    fun summaryText(): String = summaryLines().joinToString("\n")

    @Synchronized
    fun resetForTest() {
        ttff.clear(); ttffFail.clear()
        posterAttempts = 0; posterOk = 0; posterFail = 0
        posterMemoryHit = 0; posterDiskHit = 0; posterNetwork = 0
        posterOkMs.clear(); posterCacheMs.clear(); posterNetworkMs.clear()
        parseMs.clear()
    }
}

/** 1.0.5 第2批纯策略：起播缓冲分档 + 海报候选超时（可单测）。 */
object PerfPolicy {
    data class BufferTier(val minMs: Int, val maxMs: Int, val startMs: Int, val rebufferMs: Int)
    // 点播：起播门槛 2.5s->0.8s，重缓冲 5s->2s；大缓冲上限保留抗真4K抖动
    fun bufferTier(
        live: Boolean,
        mode: LiveBufferPolicy.Mode = LiveBufferPolicy.Mode.STABLE,
    ): BufferTier =
        if (live) {
            val p = LiveBufferPolicy.profile(mode)
            BufferTier(p.minBufferMs, p.maxBufferMs, p.startMs, p.rebufferMs)
        } else BufferTier(30_000, 120_000, 800, 2_000)
    // 多候选时单候选 3s 放弃换下一张（旧 8s 串行最坏几十秒）；单候选保留 8s
    fun posterCandidateTimeoutMs(candidateCount: Int): Long =
        if (candidateCount > 1) 3_000L else 8_000L
}
