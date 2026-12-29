package app.fnstream.mobile.core

/**
 * 解码模式（0.2.1 硬件解码）：参考 EasyTV（hjdhnx/easytv，GPL-3.0）
 * 「多播放引擎可选、失败降级」的思路自研 Media3 实现，未复制其代码；
 * IJK/MPV 原生引擎已内置，硬解开关跟随本模式。
 */
enum class DecodeMode(val label: String, val desc: String) {
    HARDWARE_FIRST(
        "硬解优先",
        "只选硬件解码器（MediaCodec 硬件档），失败自动降级软解并提示",
    ),
    AUTO(
        "自动",
        "Media3 默认顺序选解码器，解码器之间自动回退",
    ),
    SOFTWARE(
        "软解",
        "只选软件解码器（兼容性兜底，CPU 占用高）",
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
}
