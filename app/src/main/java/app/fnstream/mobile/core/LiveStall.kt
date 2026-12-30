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
    const val NO_FIRST_FRAME_MS = 8_000L
    const val BUFFERING_MS = 10_000L
    const val POSITION_STALL_MS = 6_000L

    enum class Verdict { OK, NO_FIRST_FRAME, BUFFERING, POSITION_STALL }

    fun verdict(
        nowMs: Long,
        playStartedAtMs: Long,
        hasFirstFrame: Boolean,
        buffering: Boolean,
        bufferingSinceMs: Long,
        lastProgressAtMs: Long,
        pausedByUser: Boolean,
    ): Verdict {
        if (pausedByUser || playStartedAtMs <= 0) return Verdict.OK
        if (!hasFirstFrame && nowMs - playStartedAtMs >= NO_FIRST_FRAME_MS) {
            return Verdict.NO_FIRST_FRAME
        }
        if (buffering && bufferingSinceMs > 0 &&
            nowMs - bufferingSinceMs >= BUFFERING_MS
        ) return Verdict.BUFFERING
        if (hasFirstFrame && !buffering && lastProgressAtMs > 0 &&
            nowMs - lastProgressAtMs >= POSITION_STALL_MS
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
