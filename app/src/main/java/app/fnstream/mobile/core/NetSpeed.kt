package app.fnstream.mobile.core

/** 实测网速计算与格式化（纯逻辑，可单测）；无实测数据不显示，不造假数字。 */
object NetSpeed {
    /** 两次累计接收字节与时间差 -> bytes/s；数据无效返回 -1（不显示）。 */
    fun bytesPerSecond(prevBytes: Long, nowBytes: Long, elapsedMs: Long): Long {
        if (prevBytes < 0 || nowBytes < prevBytes || elapsedMs <= 0) return -1L
        return (nowBytes - prevBytes) * 1000L / elapsedMs
    }

    fun format(bytesPerSecond: Long): String = when {
        bytesPerSecond < 0 -> ""
        bytesPerSecond < 1024 -> "$bytesPerSecond B/s"
        bytesPerSecond < 1024 * 1024 ->
            "${bytesPerSecond / 1024} KB/s"
        else -> String.format(
            java.util.Locale.US,
            "%.1f MB/s",
            bytesPerSecond / 1024.0 / 1024.0,
        )
    }
}
