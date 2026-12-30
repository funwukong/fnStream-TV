package app.fnstream.mobile.core

/**
 * 真 4K（3840×2160）解码能力策略（1.0.11）。
 *
 * 背景：池田真机直播 3840×2160 仍无法解码。其它 TV 软件
 * （webhtv/easytv/mytv/Jellyfin TV 思路）的做法不是硬扛：
 * 先探测本机硬件解码器实际上限，再按上限选档/降档，
 * 超限时走软解+降分辨率，仍不行明确提示需转码，
 * 而不是黑屏卡死。本文件只放纯策略，探测在 UI 层
 * （MediaCodecList），可单测。
 */
object DecodeCapability {
    const val UHD_W = 3840
    const val UHD_H = 2160
    const val UHD8K_W = 7680
    const val UHD8K_H = 4320

    /** 本机硬解上限；maxW/maxH<=0 表示探测不到（不限制）。 */
    data class Cap(
        val maxW: Int, val maxH: Int,
        val supports8k: Boolean = false,
        val uhd60: Boolean = false,
        val displayW: Int = 0, val displayH: Int = 0,
        val kirin: Boolean = false,
    ) {
        val supportsUhd: Boolean get() = maxW >= UHD_W && maxH >= UHD_H
        val known: Boolean get() = maxW > 0 && maxH > 0
        /** display 门：面板物理模式不支持 4K 时不硬解 4K 直出。 */
        val displayUhd: Boolean
            get() = displayW <= 0 || (displayW >= UHD_W && displayH >= UHD_H)
    }

    /** Kirin/HiSilicon/Huawei 芯片判定（鸿蒙电视大概率麒麟）。 */
    fun isKirin(vararg hints: String): Boolean =
        hints.any {
            val h = it.lowercase()
            "kirin" in h || "hisilicon" in h || "huawei" in h ||
                h.startsWith("hi3") || h.startsWith("hi6")
        }

    /**
     * EXO 选档上限：硬解不支持真 4K 时把选档封顶到本机上限
     * （HLS 多档时自动选 ≤上限的档，如 1080p，不再硬选 4K 档
     * 解码失败）；支持 4K 或探测不到则不封顶（null）。
     * 上限再封一层到 1920×1080 以上不封：上限本身即真值。
     */
    fun exoMaxVideoSize(
        cap: Cap, software: Boolean = false,
    ): Pair<Int, Int>? = when {
        // 软解封顶 1080：CPU 软解真4K必卡，选档先降到 1080
        software -> 1920 to 1080
        !cap.known -> null
        // 8K：解码+display 都支持才放行 7680×4320，否则封顶 4K
        cap.supports8k && cap.displayW >= UHD8K_W -> null
        cap.supportsUhd && cap.displayUhd -> UHD_W to UHD_H
        cap.supportsUhd -> 1920 to 1080
        else -> cap.maxW to cap.maxH
    }

    /** 该分辨率是否超出本机硬解上限。 */
    fun exceedsCap(width: Int, height: Int, cap: Cap): Boolean =
        cap.known && (width > cap.maxW || height > cap.maxH)

    /**
     * MPV 降分辨率滤镜：硬解不支持 4K 时软解后缩到上限内
     * （保持宽高比、只缩小不放大）；支持 4K 返回空串不加滤镜。
     */
    fun mpvScaleFilter(cap: Cap, software: Boolean = false): String =
        when {
            software ->
                "scale=1920:1080:force_original_aspect_ratio=decrease"
            cap.known && !cap.supportsUhd ->
                "scale=${cap.maxW}:${cap.maxH}:" +
                    "force_original_aspect_ratio=decrease"
            // Kirin 否决零拷贝走复制路径时缩到 display/4K 内
            cap.kirin && cap.displayW in 1 until UHD_W ->
                "scale=${cap.displayW}:${cap.displayH}:" +
                    "force_original_aspect_ratio=decrease"
            else -> ""
        }

    /**
     * MPV 硬解方式：不支持 4K 时用 mediacodec-copy（硬解后回拷
     * 再缩放，避开直出 Surface 的 4K 纹理/合成失败），
     * 支持时直出 mediacodec（零拷贝，真 4K 不卡）。
     */
    fun mpvHwdec(cap: Cap, software: Boolean): String = when {
        software -> "no"
        // Kirin/HiSilicon 否决零拷贝直出（EasyTV 要点自研落地）：
        // 麒麟电视 mediacodec 直出 Surface 易黑屏/卡死，走复制兼容路
        cap.kirin -> "mediacodec-copy"
        cap.known && !cap.supportsUhd -> "mediacodec-copy"
        else -> "mediacodec"
    }

    /** IJK 缓冲水位公式：像素越多水位越高，3~10 秒封顶。 */
    fun ijkBufferWatermarkMs(width: Int, height: Int): Long {
        val mp = width.toLong() * height / 1_000_000.0
        return (3000 + mp * 800).toLong().coerceIn(3000, 10000)
    }

    /** live 判定：时长未知/极长或明确 live 标记即直播。 */
    fun isLive(durationSec: Double, markedLive: Boolean): Boolean =
        markedLive || durationSec <= 0 || durationSec > 6 * 3600

    /** OSD 判定：实际分辨率+解码器 -> 硬解4K/降档/软解。 */
    fun verdict(
        width: Int, height: Int, decoder: String, cap: Cap,
    ): String {
        val soft = decoder.contains("软解") ||
            decoder.contains("hwdec=no") || decoder.contains("avcodec")
        return when {
            width <= 0 -> "判定中（无画面尺寸）"
            soft && width >= UHD_W -> "软解4K（CPU重）"
            soft -> "软解${height}p"
            width >= UHD8K_W -> "硬解8K"
            width >= UHD_W -> "硬解4K"
            cap.supportsUhd -> "降档${height}p（源或选档低于4K）"
            else -> "降档${height}p（硬解上限${cap.maxH}p）"
        }
    }

    /** 信息层/提示文案：一眼定责本机上限与当前策略。 */
    fun describe(cap: Cap): String = when {
        !cap.known -> "硬解上限未知（未探测到硬件解码器）"
        cap.supports8k -> "硬解支持8K（上限 ${cap.maxW}×${cap.maxH}）" +
            if (cap.kirin) "，麒麟芯片走复制兼容路" else ""
        cap.supportsUhd -> "硬解支持真4K" +
            (if (cap.uhd60) "@60" else "") +
            "（上限 ${cap.maxW}×${cap.maxH}）" +
            if (cap.kirin) "，麒麟芯片走复制兼容路" else "" 
        else -> "硬解上限 ${cap.maxW}×${cap.maxH}，不支持真4K，" +
            "已按上限选档/降分辨率；只有4K档的源需 NAS 转码"
    }
}
