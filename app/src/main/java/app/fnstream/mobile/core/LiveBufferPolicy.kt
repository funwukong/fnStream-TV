package app.fnstream.mobile.core

/**
 * 直播缓冲修复三批 1-10 纯策略层（1.0.21）。
 * 参考 FongMi 只借思路自研，不抄 GPL 代码：以缓冲水位与下载
 * 进度判生死、源内重连换线优先、缓冲问题不碰解码、码率
 * 自适应降档。直播出问题主因是缓冲，不是解码。
 */
object LiveBufferPolicy {

    /** 直播等待提示统一网速格式（1.0.28）。 */
    fun formatSpeed(kbps: Int): String = when {
        kbps <= 0 -> "测速中"
        kbps >= 1000 -> "%.1f Mbps".format(kbps / 1000.0)
        else -> "$kbps Kbps"
    }

    // 10 直播缓冲档设置：稳定（默认）/均衡/低延迟（体育台）
    enum class Mode(val label: String) {
        STABLE("稳定"), BALANCED("均衡"), LOW_LATENCY("低延迟");

        fun next(): Mode = entries[(ordinal + 1) % entries.size]

        companion object {
            fun parse(raw: String?): Mode =
                entries.firstOrNull { it.name == raw } ?: STABLE
        }
    }

    data class Profile(
        val startMs: Int, val rebufferMs: Int,
        val minBufferMs: Int, val maxBufferMs: Int,
        val noFirstFrameMs: Long, val bufferingMs: Long,
        val positionStallMs: Long,
        /** HLS 目标直播偏移（约 3 个分片）。 */
        val targetOffsetMs: Long,
        val maxCatchupSpeed: Float,
    )

    fun profile(mode: Mode): Profile = when (mode) {
        // 2+5 稳定档：无首帧等 20 秒、已出画缓冲等 30 秒、
        // 重缓冲积 5 秒、最小缓冲 30 秒、时长上限 90 秒（基线）；
        // 1.0.25 起播门槛 2 秒->1 秒（切引擎/切解码黑屏
        // 间隙里有整整 2 秒是人为等积水，视频 B 切 EXO
        // 黑约 2 秒与此吻合；重缓冲门槛不变防反复卡）。
        Mode.STABLE -> Profile(
            1_000, 5_000, 30_000, 90_000,
            20_000, 30_000, 15_000, 15_000, 1.05f,
        )
        Mode.BALANCED -> Profile(
            800, 3_500, 20_000, 45_000,
            15_000, 20_000, 12_000, 10_000, 1.08f,
        )
        Mode.LOW_LATENCY -> Profile(
            500, 1_500, 10_000, 30_000,
            10_000, 12_000, 8_000, 6_000, 1.10f,
        )
    }

    /** 5 频繁重缓冲自动抬恢复门槛：稳定档最高积 8 秒再续播。 */
    fun rebufferMs(mode: Mode, rebufferCount: Int): Int {
        val base = profile(mode).rebufferMs
        return when {
            rebufferCount >= 5 -> maxOf(base, 8_000)
            rebufferCount >= 2 -> maxOf(base, 6_500)
            else -> base
        }.let { if (mode == Mode.LOW_LATENCY) minOf(it, 3_000) else it }
    }

    // 1 缓冲水位判定：水位在涨就不判死（墙钟再久也等），
    // 水位不涨且低于 1 秒持续超时才判源卡；水位已够（>=5 秒）
    // 还缓冲是播放器/解码侧停滞，按墙钟判。硬上限防无限等。
    const val WATER_LOW_SEC = 1.0
    const val WATER_ENOUGH_SEC = 5.0
    const val WATER_HARD_CAP_MS = 90_000L

    fun waterAlive(
        bufferedAheadSec: Double, waterGrowing: Boolean,
        elapsedMs: Long,
    ): Boolean {
        if (elapsedMs >= WATER_HARD_CAP_MS) return false
        if (!waterGrowing) return false
        // 水位涨但已积够还不出画/不续播，多半卡在解码侧
        return bufferedAheadSec < WATER_ENOUGH_SEC
    }

    // 3 同台恢复不跑台：原地重连同线 2 次退避 2 秒/5 秒，
    // 再切同台其它线，全失败停在本台等按键，不自动换台。
    const val SAME_LINE_RECONNECTS = 2
    fun reconnectDelayMs(attempt: Int): Long =
        if (attempt <= 1) 2_000L else 5_000L

    // 6 ABR 降档优先于换线：一台缓冲 2 次先降一档，
    // 稳定播放 60 秒升回一档；画质锁最高只管点播，直播自适应。
    const val ABR_DOWNGRADE_AT = 2
    const val ABR_RECOVER_STABLE_MS = 60_000L

    fun shouldDowngrade(rebuffersSinceDowngrade: Int): Boolean =
        rebuffersSinceDowngrade >= ABR_DOWNGRADE_AT

    // 11 ABR 不误伤 8K/4K（真机：电视 8K 很稳，源与电视
    // 解码没问题）：UHD 台默认不降档；仅水位持续低（重缓冲
    // >=4 次且水位 <1 秒）且下载明显低于码率（<70%）才降，
    // 且不低于 1080。硬解稳定台不因偶发重缓冲被降档。
    const val ABR_UHD_DOWNGRADE_AT = 4
    const val ABR_UHD_FLOOR_HEIGHT = 1080

    fun shouldDowngrade(
        rebuffersSinceDowngrade: Int, uhd: Boolean,
        bufferedAheadSec: Double, downloadKbps: Int,
        bitrateKbps: Int,
    ): Boolean {
        if (!uhd) return shouldDowngrade(rebuffersSinceDowngrade)
        return rebuffersSinceDowngrade >= ABR_UHD_DOWNGRADE_AT &&
            bufferedAheadSec >= 0 &&
            bufferedAheadSec < WATER_LOW_SEC &&
            downloadKbps > 0 && bitrateKbps > 0 &&
            downloadKbps < bitrateKbps * 7 / 10
    }

    /** 降档上限阶梯（高度）：2160→1080→720→480→不再降。
     * UHD 台下限 1080：已到 1080 不再往下降。 */
    fun downgradeCapHeight(
        currentHeight: Int, uhd: Boolean = false,
    ): Int = when {
        currentHeight > 1080 -> 1080
        uhd -> 0
        currentHeight > 720 -> 720
        currentHeight > 480 -> 480
        else -> 0
    }

    fun upgradeCapHeight(capHeight: Int): Int = when (capHeight) {
        480 -> 720
        720 -> 1080
        1080 -> 2160
        else -> 0 // 0=不限，升满清上限
    }

    fun liveQualityAdaptive(): Boolean = true

    // 7 HLS 直播边缘：目标偏移约 3 分片、倍速追赶边缘，
    // 清单过期只重拉清单不重建播放器。
    fun catchupSpeed(lagSec: Double, mode: Mode): Float {
        val target = profile(mode).targetOffsetMs / 1000.0
        val max = profile(mode).maxCatchupSpeed
        return when {
            lagSec <= target + 2.0 -> 1.0f
            lagSec >= target + 20.0 -> max
            else -> 1.0f + (max - 1.0f) / 2f
        }
    }

    fun shouldReloadPlaylist(
        errorCodeName: String, attempts: Int, isHls: Boolean,
    ): Boolean {
        if (!isHls || attempts >= 2) return false
        val s = errorCodeName.lowercase()
        return listOf(
            "parsing_manifest", "manifest", "behind_live_window",
            "io_network", "io_bad_http_status",
        ).any { it in s }
    }

    // 8 三引擎缓冲对齐：MPV cache-pause 水位够才续播，
    // IJK 稳定预设水位与 EXO 同口径（起播/重缓冲秒数一致）。
    data class MpvCache(
        val cachePause: Boolean, val cachePauseInitialSec: Int,
        val cachePauseWaitSec: Int, val cacheSecs: Int,
    )

    fun mpvCache(mode: Mode): MpvCache {
        val p = profile(mode)
        return MpvCache(
            cachePause = true,
            cachePauseInitialSec = p.startMs / 1000,
            cachePauseWaitSec = p.rebufferMs / 1000,
            cacheSecs = p.maxBufferMs / 1000,
        )
    }

    data class IjkWater(
        val firstMs: Long, val nextMs: Long, val lastMs: Long,
    )

    fun ijkWater(mode: Mode): IjkWater {
        val p = profile(mode)
        return IjkWater(
            p.startMs.toLong(), p.rebufferMs.toLong(),
            (p.rebufferMs + 3_000).toLong(),
        )
    }

    // 9 缓冲诊断 OSD 一行：水位/下载速度/码率/重缓冲/判定原因
    fun osdLine(
        bufferedAheadSec: Double, downloadKbps: Int,
        bitrateKbps: Int, rebufferCount: Int, verdict: String,
    ): String {
        val water = if (bufferedAheadSec >= 0) {
            "水位 %.1fs".format(bufferedAheadSec)
        } else "水位未知"
        val down = if (downloadKbps > 0) {
            "下载 ${downloadKbps / 1000.0}Mbps"
        } else "下载未知"
        val rate = if (bitrateKbps > 0) {
            "码率 ${bitrateKbps / 1000.0}Mbps"
        } else "码率未知"
        return "$water · $down · $rate · 重缓冲 $rebufferCount 次" +
            if (verdict.isNotEmpty()) " · $verdict" else ""
    }

    // 12 切解码/切引擎/同台重连保留水位诊断（真机 CCTV 8K：
    // 切 FFmpeg 软解网速 10.9→3.8→5.9MB/s 画面停住，切回
    // 硬件 0KB/s 长时间缓冲）：手动换台才清零；isReconnect
    // 保留水位/下载，显示值按播放消耗衰减、新实测追上即接管，
    // 宽限期后回实测。看门狗据保留水位判定不误判源卡，
    // 恢复仍同台重连优先（见 LiveStallPolicy.recoveryFor）。
    const val WATER_PRESERVE_GRACE_SEC = 15.0

    fun shouldClearWater(isReconnect: Boolean): Boolean = !isReconnect

    fun displayedWater(
        measuredSec: Double, preservedSec: Double,
        elapsedSinceSwitchSec: Double,
    ): Double {
        if (preservedSec < 0 ||
            elapsedSinceSwitchSec >= WATER_PRESERVE_GRACE_SEC
        ) return measuredSec
        val decayed = (preservedSec - elapsedSinceSwitchSec)
            .coerceAtLeast(0.0)
        return maxOf(measuredSec, decayed)
    }

    fun displayedDownloadKbps(
        measuredKbps: Int, preservedKbps: Int,
        elapsedSinceSwitchSec: Double,
    ): Int =
        if (measuredKbps > 0 || preservedKbps <= 0 ||
            elapsedSinceSwitchSec >= WATER_PRESERVE_GRACE_SEC
        ) measuredKbps else preservedKbps

    /** 下载速度估算：水位增长+播放消耗折算（kbps），无码率回 0。 */
    fun estimateDownloadKbps(
        bitrateKbps: Int, aheadDeltaSec: Double, elapsedSec: Double,
        playing: Boolean,
    ): Int {
        if (bitrateKbps <= 0 || elapsedSec <= 0) return 0
        val consumed = if (playing) elapsedSec else 0.0
        val factor = (aheadDeltaSec + consumed) / elapsedSec
        return (bitrateKbps * factor).toInt().coerceAtLeast(0)
    }
}
