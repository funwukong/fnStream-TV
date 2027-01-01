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
    // 1.0.19 源卡与解码真错误分开（参考 FongMi 只借思路）：
    // 网络阶段无首帧/久缓冲是源卡，给源恢复机会，阈值放宽；
    // 实际软解黑屏是解码问题，仍 3 秒快速切引擎/切线不放宽。
    // 1.0.21 缓冲三批：无首帧等 20 秒、已出画缓冲等 30 秒，
    // 水位在涨自动续命（见 LiveBufferPolicy.waterAlive）；
    // 软解黑屏是真解码问题，仍 3 秒切不放宽。
    const val NO_FIRST_FRAME_MS = 20_000L
    const val NO_FIRST_FRAME_UHD_MS = 15_000L
    const val NO_FIRST_FRAME_SOFT_MS = 3_000L
    const val BUFFERING_MS = 30_000L
    const val POSITION_STALL_MS = 15_000L
    // 8K/4K 软解停滞快速切回硬解（真机 CCTV 8K 切 FFmpeg
    // 软解画面停住）：已出画后画面停滞 3 秒、或缓冲且水位
    // 不涨 5 秒即判，不等 30 秒久缓冲；硬解台不适用。
    const val SOFT_UHD_STALL_MS = 3_000L
    const val SOFT_UHD_BUFFERING_MS = 5_000L
    /** 1.0.21 源卡同台恢复不跑台：自动换台上限 0。 */
    const val NETWORK_AUTO_ADVANCE_CAP = 0
    const val NETWORK_RECONNECT_DELAY_MS = 2_000L
    const val NETWORK_ADVANCE_DELAY_MS = 2_500L
    const val DECODE_AUTO_ADVANCE_CAP = 10

    /**
     * 无首帧阈值：实际软解（MPV hwdec=no/IJK avcodec/EXO 软解器）
     * 黑屏 3 秒切走；4K/8K 硬解台 8 秒；普通台网络阶段 12 秒。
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
        bufferedAheadSec: Double = -1.0,
        waterGrowing: Boolean = false,
        softActual: Boolean = false,
        uhd: Boolean = false,
    ): Verdict {
        if (pausedByUser || playStartedAtMs <= 0) return Verdict.OK
        val softUhd = softActual && uhd
        // 1 水位判定：水位在涨就不判死（软解黑屏阈值 3 秒
        // 不适用，水位涨也照切硬解）；硬上限防无限等。
        val softFast = noFirstFrameMs <= NO_FIRST_FRAME_SOFT_MS
        if (!hasFirstFrame && nowMs - playStartedAtMs >= noFirstFrameMs) {
            val alive = !softFast && LiveBufferPolicy.waterAlive(
                bufferedAheadSec, waterGrowing,
                nowMs - playStartedAtMs,
            )
            if (!alive) return Verdict.NO_FIRST_FRAME
        }
        val bufferingThreshold = if (softUhd) {
            minOf(bufferingMs, SOFT_UHD_BUFFERING_MS)
        } else bufferingMs
        if (buffering && bufferingSinceMs > 0 &&
            nowMs - bufferingSinceMs >= bufferingThreshold
        ) {
            // 软解 UHD 缓冲且水位不涨：解码跟不上，快速判；
            // 水位在涨说明数据在来，仍按水位续命不误判
            val alive = LiveBufferPolicy.waterAlive(
                bufferedAheadSec, waterGrowing,
                nowMs - bufferingSinceMs,
            )
            if (!alive) return Verdict.BUFFERING
        }
        val stallThreshold = if (softUhd) {
            minOf(positionStallMs, SOFT_UHD_STALL_MS)
        } else positionStallMs
        if (hasFirstFrame && !buffering && lastProgressAtMs > 0 &&
            nowMs - lastProgressAtMs >= stallThreshold
        ) {
            // 软解 UHD 画面停滞：水位够/在涨也渲染不动，
            // 不用水位续命，3 秒切回硬解
            val alive = !softUhd && LiveBufferPolicy.waterAlive(
                bufferedAheadSec, waterGrowing,
                nowMs - lastProgressAtMs,
            )
            if (!alive) return Verdict.POSITION_STALL
        }
        return Verdict.OK
    }

    /** 恢复顺序：切引擎 → 同台下一条未试线路 → 换台。 */
    enum class Recovery { SWITCH_ENGINE, SWITCH_LINE, NEXT_CHANNEL, GIVE_UP, RECONNECT_SAME }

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

    /** 失败分工：源/网络卡不切解码，解码真错误才切引擎/翻转。 */
    enum class FailureKind { NETWORK_SOURCE, DECODE }

    fun failureKind(
        reason: String, softActual: Boolean,
        hasEnoughData: Boolean = true,
    ): FailureKind {
        val s = reason.lowercase()
        // 4 错误分类收紧：解析/容器/malformed 多半是源分片
        // 截断/清单问题，默认归源/缓冲，不触发翻转切引擎；
        // 只有解码器明确报错且已下到足够数据才归解码。
        val explicitDecode = listOf(
            "decoder_init", "decoding_format", "mediacodec",
            "decoder", "解码器", "hwdec", "avcodec", "内核初始化",
        ).any { it in s }
        val decode = softActual && ("黑屏" in s || "无首帧" in s) ||
            "软解黑屏" in s || "软解停滞" in s || "黑屏" in s ||
            (explicitDecode && hasEnoughData)
        return if (decode) FailureKind.DECODE
        else FailureKind.NETWORK_SOURCE
    }

    /**
     * 分阶段恢复：网络/源卡跳过切引擎，先同台未试线路，
     * 再重连/换台（由调用方按 NETWORK_* 节奏）；解码真错误
     * 保持切引擎 → 切线 → 换台。
     */
    fun recoveryFor(
        kind: FailureKind,
        enginesLeft: Boolean,
        untriedSameNameLines: Int,
        autoAdvanceLeft: Boolean,
        sameLineReconnectsLeft: Int =
            LiveBufferPolicy.SAME_LINE_RECONNECTS,
    ): Recovery = when (kind) {
        // 3 同台不跑台：原地重连同线→切同台线→停本台
        FailureKind.NETWORK_SOURCE -> when {
            sameLineReconnectsLeft > 0 -> Recovery.RECONNECT_SAME
            untriedSameNameLines > 0 -> Recovery.SWITCH_LINE
            else -> Recovery.GIVE_UP
        }
        FailureKind.DECODE ->
            recovery(enginesLeft, untriedSameNameLines, autoAdvanceLeft)
    }

    /**
     * 1.0.25 容器不支持快速恢复（真机 631 反复
     * ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED 黑屏）：
     * 容器错误同线重连必再错，不走源卡的同台重连 2 次；
     * 先换引擎（MPV/IJK FFmpeg 嗅探面更宽，同一线常能
     * 播），引擎试完再切同台未试线路，都没有停本台。
     */
    fun isContainerError(reason: String): Boolean {
        val s = reason.lowercase()
        return "parsing_container" in s ||
            "container_unsupported" in s ||
            "容器不支持" in s
    }

    fun containerRecovery(
        enginesLeft: Boolean, untriedSameNameLines: Int,
    ): Recovery = when {
        enginesLeft -> Recovery.SWITCH_ENGINE
        untriedSameNameLines > 0 -> Recovery.SWITCH_LINE
        else -> Recovery.GIVE_UP
    }

    fun autoAdvanceCap(kind: FailureKind, channelCount: Int): Int =
        minOf(
            if (kind == FailureKind.NETWORK_SOURCE) {
                NETWORK_AUTO_ADVANCE_CAP
            } else {
                DECODE_AUTO_ADVANCE_CAP
            },
            (channelCount - 1).coerceAtLeast(0),
        )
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
