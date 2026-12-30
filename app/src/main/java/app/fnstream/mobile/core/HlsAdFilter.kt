package app.fnstream.mobile.core

/**
 * HLS 广告拦截（1.0.13 借鉴 webhtv 广告过滤思路自研，未抄 GPL
 * 代码）：规则过滤广告分片与 SCTE-35 广告段（CUE-OUT..CUE-IN），
 * 统计拦截计数供界面显示，开关可关。
 *
 * 安全边界：
 * - 加密清单（#EXT-X-KEY METHOD 非 NONE）整表不拦，避免密钥/
 *   分片对应关系被破坏导致整台播不了；
 * - 主清单（#EXT-X-STREAM-INF 变体表）不拦，只处理媒体清单；
 * - 误杀熔断：拟删分片超过总数一半或删光时整表放弃拦截，
 *   返回原清单（正片分片被规则误伤时宁可放行广告）。
 */
object HlsAdFilter {

    data class Result(
        val text: String,
        val removedSegments: Int = 0,
        val removedCueBlocks: Int = 0,
        /** 因加密/主清单/熔断未拦截的原因，空=已处理。 */
        val skippedReason: String = "",
    )

    // 广告分片 URI 特征（路径段/域名/文件名），保守取完整词
    private val AD_URI_PATTERNS = listOf(
        "/ad/", "/ads/", "/advert", "advertisement", "/sponsor",
        "doubleclick", "googlesyndication", "googleads",
        "/preroll", "/midroll", "/postroll", "adbreak",
        "/commercial", "promo_ad", "_ad_", "-ad-", "/ad-",
        "adsystem", "adserver", "/vast/", "imasdk",
    )

    fun isAdSegmentUri(uri: String): Boolean {
        val u = uri.lowercase()
        return AD_URI_PATTERNS.any { it in u }
    }

    fun isEncryptedPlaylist(text: String): Boolean =
        text.lineSequence().any { line ->
            val t = line.trim()
            t.startsWith("#EXT-X-KEY", true) &&
                !t.contains("METHOD=NONE", true)
        }

    fun isMasterPlaylist(text: String): Boolean =
        text.lineSequence().any {
            it.trim().startsWith("#EXT-X-STREAM-INF", true)
        }

    /**
     * 过滤媒体清单。enabled=false 原样返回。
     * 删除广告分片时连带删其 #EXTINF 与紧邻的
     * #EXT-X-PROGRAM-DATE-TIME/#EXT-X-BYTERANGE 标签；
     * #EXT-X-DISCONTINUITY 保留（时序衔接）。
     * CUE-OUT 到 CUE-IN 之间的分片整段删（含 CUE 标签本身）。
     */
    fun filter(text: String, enabled: Boolean = true): Result {
        if (!enabled) return Result(text, skippedReason = "已关闭")
        if (!text.trimStart().startsWith("#EXTM3U")) {
            return Result(text, skippedReason = "非 HLS 清单")
        }
        if (isMasterPlaylist(text)) {
            return Result(text, skippedReason = "主清单不拦")
        }
        if (isEncryptedPlaylist(text)) {
            return Result(text, skippedReason = "加密清单不拦")
        }
        val lines = text.lines()
        // 先数总分片（非标签非空行）
        val totalSegments = lines.count {
            val t = it.trim()
            t.isNotEmpty() && !t.startsWith("#")
        }
        if (totalSegments == 0) {
            return Result(text, skippedReason = "无分片")
        }

        val out = mutableListOf<String>()
        var removed = 0
        var cueBlocks = 0
        var inCue = false
        // 待定标签（EXTINF 等属于下一分片，先攒着再决定去留）
        val pending = mutableListOf<String>()

        fun flushPending() {
            out += pending
            pending.clear()
        }

        for (raw in lines) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-CUE-OUT", true) -> {
                    // 广告段开始：待定标签属于广告段首片，一并丢弃
                    pending.clear()
                    if (!inCue) cueBlocks++
                    inCue = true
                }
                line.startsWith("#EXT-X-CUE-IN", true) -> {
                    inCue = false
                    pending.clear()
                }
                line.startsWith("#EXT-X-DATERANGE", true) &&
                    (line.contains("SCTE35", true) ||
                        line.contains("CLASS=\"ad", true)) -> {
                    // 广告 daterange 标签本身丢弃，不影响分片
                    Unit
                }
                line.startsWith("#EXTINF", true) ||
                    line.startsWith("#EXT-X-PROGRAM-DATE-TIME", true) ||
                    line.startsWith("#EXT-X-BYTERANGE", true) -> {
                    pending += raw
                }
                line.isEmpty() -> {
                    flushPending()
                    out += raw
                }
                line.startsWith("#") -> {
                    flushPending()
                    out += raw
                }
                else -> {
                    // 分片 URI 行
                    if (inCue || isAdSegmentUri(line)) {
                        removed++
                        pending.clear()
                    } else {
                        flushPending()
                        out += raw
                    }
                }
            }
        }
        flushPending()

        if (removed == 0) return Result(text)
        // 误杀熔断：删过半或删光 -> 整表放弃
        if (removed * 2 > totalSegments || removed >= totalSegments) {
            return Result(
                text,
                skippedReason = "拟删 $removed/$totalSegments 过半，熔断放行",
            )
        }
        return Result(
            text = out.joinToString("\n"),
            removedSegments = removed,
            removedCueBlocks = cueBlocks,
        )
    }
}

/** 广告拦截统计（进程内累计，界面显示；不持久化不上传）。 */
object HlsAdStats {
    @Volatile var removedSegments: Int = 0
        private set
    @Volatile var filteredPlaylists: Int = 0
        private set

    fun record(result: HlsAdFilter.Result) {
        if (result.removedSegments > 0) {
            removedSegments += result.removedSegments
            filteredPlaylists++
        }
    }

    fun summary(): String =
        "已拦截广告分片 $removedSegments 个（$filteredPlaylists 份清单）"

    fun resetForTest() {
        removedSegments = 0
        filteredPlaylists = 0
    }
}
