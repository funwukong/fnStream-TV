package app.fnstream.mobile.core

/**
 * 解码模式（0.2.1 硬件解码）：参考 EasyTV（hjdhnx/easytv，GPL-3.0）
 * 「多播放引擎可选、失败降级」的思路自研 Media3 实现，未复制其代码；
 * IJK/MPV 原生引擎已内置，硬解开关跟随本模式。
 */
enum class DecodeMode(val label: String, val desc: String) {
    // 1.0.25 精简解码设置（参考 FongMi 只借形态）：默认硬件
    // MediaCodec 直出；枚举名不变，旧偏好原样迁移不丢。
    HARDWARE_FIRST(
        "硬件 MediaCodec",
        "硬件解码器直出 Surface（默认），失败自动降级软解并提示",
    ),
    AUTO(
        "自动",
        "Media3 默认顺序选解码器，解码器之间自动回退",
    ),
    SOFTWARE(
        "FFmpeg 软解",
        "软件解码兜底（IJK/MPV 为 FFmpeg，EXO 为软件解码器）",
    );

    fun next(): DecodeMode = when (this) {
        HARDWARE_FIRST -> AUTO
        AUTO -> SOFTWARE
        SOFTWARE -> HARDWARE_FIRST
    }

    companion object {
        fun parse(raw: String?): DecodeMode =
            entries.firstOrNull { it.name.equals(raw, true) } ?: HARDWARE_FIRST
    }
}

/** 解码器名分类与按模式排序（纯逻辑可单测，UI 层喂 MediaCodecUtil 结果）。 */
object DecodeSelect {

    /** 已知软件解码器命名：Google/C2 软件档、.sw.、FFmpeg 扩展等。 */
    fun isSoftwareDecoder(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google") ||
            n.startsWith("c2.android") ||
            n.contains(".sw.") ||
            n.endsWith(".sw") ||
            n.contains("ffmpeg") ||
            n.contains("libvpx") ||
            n.contains("dav1d") ||
            n.contains("gav1")
    }

    fun isHardwareDecoder(name: String): Boolean =
        name.isNotBlank() && !isSoftwareDecoder(name)

    /** 当前解码器显示文案：名称 + 硬/软。 */
    fun describe(name: String): String = when {
        name.isBlank() -> "未知（尚未初始化）"
        isSoftwareDecoder(name) -> "$name（软解）"
        else -> "$name（硬解）"
    }

    /**
     * 按模式过滤/排序解码器名：
     * - 硬解优先：只留硬件档（hardwareOnly）；无硬件档时回退全部，
     *   避免某编码只有软解时直接播不了（仍是先试硬解的口径）。
     * - 软解：只留软件档；无软件档时回退全部。
     * - 自动：保持 Media3 原顺序。
     * 硬解档初始化失败时 ExoPlayer 先在硬件档内回退，仍失败抛错，
     * 由播放器降级链切到软解重播。
     */
    fun order(names: List<String>, mode: DecodeMode): List<String> =
        when (mode) {
            DecodeMode.HARDWARE_FIRST ->
                names.filter { isHardwareDecoder(it) }.ifEmpty { names }
            DecodeMode.SOFTWARE ->
                names.filter { isSoftwareDecoder(it) }.ifEmpty { names }
            DecodeMode.AUTO -> names
        }

    /**
     * 1.0.25 指定解码器（参考 FongMi）：指定名在本机该编码
     * 解码器列表里就排第一（压过硬/软模式），其余按模式排序
     * 作回退；指定名不存在/不适用该编码时完全按模式走，
     * 不因指定了不存在的解码器播不了。空=不指定。
     */
    fun order(
        names: List<String>, mode: DecodeMode, specified: String,
    ): List<String> {
        val base = order(names, mode)
        if (specified.isBlank() || specified !in names) return base
        return listOf(specified) + base.filter { it != specified }
    }
}
