package app.fnstream.mobile.core

/**
 * MPV native 升级评估与后端档位（1.0.13）：
 * 包内 libmpv-android 1.0.0（dev.jdtech.mpv:libmpv），
 * 原生库 strings 实测 FFmpeg n8.1（libavcodec 62）。
 * 本地离线仓只有 1.0.0 一版、无更新版可升，本包未升级
 * native（清单明说）；升级路径=更新该依赖版本后回归
 * 三引擎/真4K/字幕。配置层改进：后端档位选择
 * （自动/兼容/性能 Vulkan/画质 gpu-next+Vulkan），
 * 自动档沿用旧 gpu-next/vulkan 开关，旧偏好不丢。
 * 运行时版本由 MPV mpv-version/ffmpeg-version 属性读出显示。
 */
enum class MpvBackendTier(val key: String, val label: String) {
    AUTO("auto", "自动（旧开关）"),
    COMPAT("compat", "兼容（gpu+OpenGL）"),
    VULKAN("vulkan", "性能（gpu+Vulkan）"),
    QUALITY("quality", "画质（gpu-next+Vulkan）");

    fun next(): MpvBackendTier =
        entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(key: String?): MpvBackendTier =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}

object MpvBackendPolicy {
    /** 包内组件版本（离线实测，清单与设置页明示）。 */
    const val LIBMPV_ANDROID_VERSION = "1.0.0"
    const val FFMPEG_VERSION = "n8.1（libavcodec 62）"

    data class Backend(
        val vo: String,
        val gpuApi: String,
        val gpuNext: Boolean,
        val vulkan: Boolean,
    )

    /**
     * 档位→MPV vo/gpu-api。AUTO 时用旧 gpu-next/vulkan 开关
     * （旧偏好不丢）；显式档位覆盖旧开关。
     */
    fun resolve(
        tier: MpvBackendTier,
        legacyGpuNext: Boolean,
        legacyVulkan: Boolean,
    ): Backend = when (tier) {
        MpvBackendTier.AUTO -> Backend(
            vo = if (legacyGpuNext) "gpu-next" else "gpu",
            gpuApi = if (legacyVulkan) "vulkan" else "opengl",
            gpuNext = legacyGpuNext,
            vulkan = legacyVulkan,
        )
        MpvBackendTier.COMPAT ->
            Backend("gpu", "opengl", gpuNext = false, vulkan = false)
        MpvBackendTier.VULKAN ->
            Backend("gpu", "vulkan", gpuNext = false, vulkan = true)
        MpvBackendTier.QUALITY ->
            Backend("gpu-next", "vulkan", gpuNext = true, vulkan = true)
    }

    fun versionSummary(runtimeMpv: String, runtimeFfmpeg: String): String {
        val mpv = runtimeMpv.ifEmpty { "运行时未读到" }
        val ff = runtimeFfmpeg.ifEmpty { FFMPEG_VERSION }
        return "libmpv-android $LIBMPV_ANDROID_VERSION · mpv $mpv · FFmpeg $ff"
    }
}
