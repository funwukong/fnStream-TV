package app.fnstream.mobile.core

/**
 * 直播卡死看门狗（1.0.9 修「4K 加密频道卡死」）。
 * 参考 webhtv/easytv/mytv 的思路（只参考不抄受限代码）：
 * 无首帧/长时间缓冲/进度停滞分档判定，超时先切引擎、再切同台
 * 下一条线路、最后才换台，UI 不冻结等解码器自己恢复。
 * 样本实测：多为 H264（名义 4K/8K 实为 720p/1080p），个别真
 * 3840x2160 且 SPS 缺失需等关键帧，个别清单拉取超时；故卡死
 * 主因是等关键帧/分片超时/硬解不适配，不是 DRM 授权。
 */
object LiveStallPolicy {
    // 1.0.14 直播阈值缩短：真机苏州4K 黑屏约 9 秒才被发现，
    // 无首帧 8s/缓冲 10s 太慢；软解黑屏与 4K/8K 再快一档。
    const val NO_FIRST_FRAME_MS = 6_000L
    const val NO_FIRST_FRAME_UHD_MS = 4_000L
    const val NO_FIRST_FRAME_SOFT_MS = 3_000L
    const val BUFFERING_MS = 7_000L
    const val POSITION_STALL_MS = 5_000L

    /**
     * 无首帧阈值：实际软解（MPV hwdec=no/IJK avcodec/EXO 软解器）
     * 黑屏最快切走；4K/8K 频道次之；普通台 6 秒。
     * 首帧以真实视频尺寸出现为准，位置前进不算出画。
     */
    fun noFirstFrameThreshold(uhd: Boolean, softActual: Boolean): Long =
        when {
            softActual -> NO_FIRST_FRAME_SOFT_MS
            uhd -> NO_FIRST_FRAME_UHD_MS
            else -> NO_FIRST_FRAME_MS
        }

    enum class Verdict { OK, NO_FIRST_FRAME, BUFFERING, POSITION_STALL }

    fun verdict(
        nowMs: Long,
        playStartedAtMs: Long,
        hasFirstFrame: Boolean,
        buffering: Boolean,
        bufferingSinceMs: Long,
        lastProgressAtMs: Long,
        pausedByUser: Boolean,
        noFirstFrameMs: Long = NO_FIRST_FRAME_MS,
        bufferingMs: Long = BUFFERING_MS,
        positionStallMs: Long = POSITION_STALL_MS,
    ): Verdict {
        if (pausedByUser || playStartedAtMs <= 0) return Verdict.OK
        if (!hasFirstFrame && nowMs - playStartedAtMs >= noFirstFrameMs) {
            return Verdict.NO_FIRST_FRAME
        }
        if (buffering && bufferingSinceMs > 0 &&
            nowMs - bufferingSinceMs >= bufferingMs
        ) return Verdict.BUFFERING
        if (hasFirstFrame && !buffering && lastProgressAtMs > 0 &&
            nowMs - lastProgressAtMs >= positionStallMs
        ) return Verdict.POSITION_STALL
        return Verdict.OK
    }

    /** 恢复顺序：切引擎 → 同台下一条未试线路 → 换台。 */
    enum class Recovery { SWITCH_ENGINE, SWITCH_LINE, NEXT_CHANNEL, GIVE_UP }

    fun recovery(
        enginesLeft: Boolean,
        untriedSameNameLines: Int,
        autoAdvanceLeft: Boolean,
    ): Recovery = when {
        enginesLeft -> Recovery.SWITCH_ENGINE
        untriedSameNameLines > 0 -> Recovery.SWITCH_LINE
        autoAdvanceLeft -> Recovery.NEXT_CHANNEL
        else -> Recovery.GIVE_UP
    }
}

/**
 * 直播引擎选择策略（1.0.14 修「苏州4K MPV 软解黑屏约9秒」）。
 * 真机证据：苏州4K 用 MPV 打开 hwdec=no 软解 1080p 黑屏无首帧，
 * 位置在走误判已出画、看门狗不触发；切爱上4K 后硬解 3840×2160
 * 出画。口径：4K/8K 直播优先 EXO 硬解，软解黑屏快速切引擎/切线，
 * 路径学习按实际硬/软记账不误排除硬解，OSD 切台清旧分辨率。
 */
object LiveEnginePolicy {
    private val UHD = Regex(
        "(?i)(?<![0-9])(4k|8k)(?![0-9])|uhd|2160p|4320p",
    )

    /** 频道名/分组带 4K/8K/UHD/2160p/4320p 标记即按超高清直播。 */
    fun isUhd(name: String, group: String): Boolean =
        UHD.containsMatchIn(name) || UHD.containsMatchIn(group)

    /**
     * 实际硬/软判定（解码器回读字符串）：true=硬解 false=软解
     * null=尚未初始化未知。MPV hwdec=no 是软解，即使设置是硬解
     * 优先也不能把失败记到硬解路径头上。
     */
    fun actualHard(engineLabel: String, decoder: String): Boolean? {
        val d = decoder.trim().lowercase()
        if (d.isEmpty() || d.contains("初始化")) return null
        return when {
            d.contains("hwdec=no") -> false
            d.contains("hwdec=mediacodec") -> true
            d.contains("avcodec") || d.contains("软解") -> false
            d.contains("mediacodec") || d.contains("硬解") -> true
            else -> DecodeSelect.isHardwareDecoder(decoder.trim())
        }
    }

    /**
     * 路径学习排除候选引擎：EXO 硬解是 4K/8K 直播首选路径，
     * 学习记录不得把它排除（软解失败更不能连带排除硬解，
     * 记账键已按实际硬/软分开，此处再兜底）。
     */
    fun shouldSkipCandidate(
        engineLabel: String, uhd: Boolean, hard: Boolean,
        excluded: Boolean,
    ): Boolean {
        if (!excluded) return false
        if (uhd && hard && engineLabel.equals("EXO", true)) return false
        return true
    }

    /** OSD/信息面板分辨率文案：未出画明示待出画，不显旧台残留。 */
    fun resolutionLabel(width: Int, height: Int): String =
        if (width > 0 && height > 0) "${width}×$height" else "待出画"
}
