package app.fnstream.mobile.core

/**
 * 进度条拖动/遥控拉动纯策略（1.0.7）：预览目标与真正 seek 分离，
 * 连续左右只累积预览、停手或 OK 才落点，避免每按一次就重缓冲。
 */
object SeekScrub {
    /** 单步秒数：短按 10 秒，连按/长按加速 30/60 秒。 */
    fun stepSec(repeatCount: Int): Double = when {
        repeatCount >= 8 -> 60.0
        repeatCount >= 3 -> 30.0
        else -> 10.0
    }

    /** 预览目标夹紧：不小于 0，不越过片尾前 1 秒（防 seek 到结尾触发完播）。 */
    fun clampTarget(targetSec: Double, durationSec: Double): Double {
        if (durationSec <= 0) return targetSec.coerceAtLeast(0.0)
        return targetSec.coerceIn(0.0, (durationSec - 1.0).coerceAtLeast(0.0))
    }

    fun step(
        currentSec: Double, direction: Int, repeatCount: Int,
        durationSec: Double,
    ): Double = clampTarget(
        currentSec + direction * stepSec(repeatCount), durationSec,
    )

    /** 拖动位置比例→目标秒。 */
    fun fractionToSec(fraction: Float, durationSec: Double): Double =
        clampTarget(fraction.coerceIn(0f, 1f) * durationSec, durationSec)

    fun secToFraction(sec: Double, durationSec: Double): Float =
        if (durationSec <= 0) 0f
        else (sec / durationSec).toFloat().coerceIn(0f, 1f)
}
