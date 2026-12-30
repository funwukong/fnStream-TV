package app.fnstream.mobile.core

/**
 * 短剧播放格式判定（1.0.4 新增，纯逻辑可单测）。
 *
 * 只用实际可得字段，不造假字段：库名/分类/站源名（ancestor_name）、
 * 父级/剧名（parent_title/tv_title）、genres、集数、每集 duration，
 * 以及播放中实测的视频宽高。任一强信号成立即按短剧格式播：
 * 1. 文本信号：库名/分类/站源/genres 含「短剧/微短剧/short drama」；
 * 2. 竖屏信号：实测宽<高且有多集（竖屏短剧典型形态）；
 * 3. 时长信号：集数多且单集短（≥10 集、已知时长中位 ≤10 分钟，
 *    或 ≥20 集、中位 ≤15 分钟），普通电视剧/动画（单集 20 分钟+）
 *    不误判。
 */
object ShortDrama {

    private val TEXT_HINTS = listOf(
        "短剧", "微短剧", "short drama", "mini drama", "minidrama",
    )

    fun hasTextHint(texts: List<String>): Boolean =
        texts.any { text ->
            val lower = text.lowercase()
            TEXT_HINTS.any { hint -> lower.contains(hint) }
        }

    fun isPortrait(videoWidth: Int, videoHeight: Int): Boolean =
        videoWidth > 0 && videoHeight > videoWidth

    /**
     * @param contextTexts 库名/分类/站源/父级/剧名/genres 等文本
     * @param episodeCount 选集总数（未知传 0）
     * @param episodeDurationsSec 每集已知时长秒（未知/0 自动忽略）
     * @param currentDurationSec 当前集实测时长秒（未知传 0）
     */
    fun isShortDrama(
        contextTexts: List<String>,
        episodeCount: Int,
        episodeDurationsSec: List<Double> = emptyList(),
        videoWidth: Int = 0,
        videoHeight: Int = 0,
        currentDurationSec: Double = 0.0,
    ): Boolean {
        if (hasTextHint(contextTexts)) return true
        if (isPortrait(videoWidth, videoHeight) && episodeCount >= 2) {
            return true
        }
        if (episodeCount < 10) return false
        val known = episodeDurationsSec.filter { it > 0 }.sorted()
        val median = when {
            known.isNotEmpty() -> known[known.size / 2]
            currentDurationSec > 0 -> currentDurationSec
            else -> return false
        }
        return median <= 600.0 ||
            (episodeCount >= 20 && median <= 900.0)
    }

    /**
     * 短剧跳片头封顶：全局跳片头设置（如 90 秒）套到 2 分钟一集会
     * 跳掉大半集。短剧只跳集长的 5%（最多 10 秒、未知时长最多
     * 5 秒），用户没设（0）仍不跳；非短剧按设置原样。
     */
    fun effectiveSkipIntroSec(
        shortDrama: Boolean,
        settingSec: Int,
        durationSec: Double,
    ): Int {
        if (!shortDrama || settingSec <= 0) return settingSec.coerceAtLeast(0)
        val cap = if (durationSec > 0) {
            (durationSec * 0.05).toInt().coerceIn(0, 10)
        } else {
            5
        }
        return minOf(settingSec, cap)
    }

    /**
     * 短剧跳片尾封顶：剩余秒数触发自动下一集，同样只取集长 5%
     * （最多 10 秒），防全局 90 秒设置在集过半就切走；
     * 播完自动连播下一集不受此影响（ENDED 必连播）。
     */
    fun effectiveSkipOutroSec(
        shortDrama: Boolean,
        settingSec: Int,
        durationSec: Double,
    ): Int = effectiveSkipIntroSec(shortDrama, settingSec, durationSec)

    /** 上下键切集目标：越界返回 -1（调用方提示第一/最后一集）。 */
    fun episodeStepTarget(
        currentIndex: Int,
        delta: Int,
        episodeCount: Int,
    ): Int {
        if (episodeCount <= 0 || currentIndex < 0) return -1
        val target = currentIndex + delta
        return if (target in 0 until episodeCount) target else -1
    }
}
