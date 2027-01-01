package app.fnstream.mobile.core

/**
 * 高真播放策略（1.0.16）：真实画质诊断、最高码率选线锁档、
 * HDR 输出核对、音频直通探测回退、DV Profile 判定。
 * 纯策略可单测；探测（Display/AudioManager/MediaCodec）在 UI 层。
 * 性能：选档单遍 O(n) 不排序、不分配中间集合；DV 解析手写
 * 扫描不走 Regex（onTracksChanged 高频路径）。
 */
object HiFi {

    // ---- 画质档位锁 ----
    enum class QualityLock(val label: String, val maxH: Int) {
        AUTO_HIGHEST("自动最高码率", Int.MAX_VALUE),
        LOCK_4K("锁定4K档", 2160),
        LOCK_1080("锁定1080p档", 1080),
        LOCK_720("锁定720p档", 720);

        fun next(): QualityLock = entries[(ordinal + 1) % entries.size]
        companion object {
            fun parse(name: String?): QualityLock =
                entries.firstOrNull { it.name == name } ?: AUTO_HIGHEST
        }
    }

    data class Variant(
        val width: Int = 0, val height: Int = 0,
        val bitrate: Int = 0, val frameRate: Float = 0f,
        val codecs: String? = null, val mime: String? = null,
        val supported: Boolean = true,
    )

    /**
     * 单遍选最高码率变体：先按锁档高度过滤（无符合档时退回
     * 全部），同码率取分辨率高者，码率未知(<=0)按像素数比。
     * 返回下标，-1=无可用。O(n) 一遍、无排序无中间集合。
     */
    fun pickVariant(variants: List<Variant>, lock: QualityLock): Int {
        var best = -1
        var bestScore = -1L
        var bestAny = -1
        var bestAnyScore = -1L
        for (i in variants.indices) {
            val v = variants[i]
            if (!v.supported) continue
            val score = score(v)
            if (score > bestAnyScore) { bestAnyScore = score; bestAny = i }
            if (v.height in 1..lock.maxH && score > bestScore) {
                bestScore = score; best = i
            }
        }
        return if (best >= 0) best else bestAny
    }

    private fun score(v: Variant): Long =
        if (v.bitrate > 0) v.bitrate.toLong() * 4096 +
            (v.width.toLong() * v.height / 1024)
        else v.width.toLong() * v.height

    /** 名义/实际判定：标签含 4K/8K 但实际更低即假标。 */
    fun qualityVerdict(label: String?, w: Int, h: Int, bitrate: Int): String {
        if (w <= 0 || h <= 0) return "实际分辨率未知（未出画）"
        val nominal8k = label?.contains("8K", true) == true
        val nominal4k = nominal8k || label?.contains("4K", true) == true
        val real = when {
            w >= 7680 -> "真8K"
            w >= 3840 -> "真4K"
            w >= 1920 -> "1080p"
            w >= 1280 -> "720p"
            else -> "${h}p"
        }
        val fake = when {
            nominal8k && w < 7680 -> "（名义8K实际$real）"
            nominal4k && w < 3840 -> "（名义4K实际$real）"
            else -> ""
        }
        val br = if (bitrate > 0) " · ${bitrate / 1000}kbps" else " · 码率未知"
        val lowBr = if (w >= 3840 && bitrate in 1 until 8_000_000) {
            "（4K低码率，细节有限）"
        } else ""
        return "$real ${w}×$h$br$fake$lowBr"
    }

    // ---- HDR 证据判定 ----
    enum class HdrKind(val label: String) {
        SDR("SDR"), HDR10("HDR10"), HLG("HLG"),
        HDR10PLUS("HDR10+"), DV("杜比视界"), UNKNOWN("HDR未知"),
    }

    // Media3 C.COLOR_TRANSFER_*: SDR=3, ST2084(PQ)=6, HLG=7
    // C.COLOR_SPACE_*: BT709=1, BT601=2, BT2020=6
    fun hdrKind(
        mime: String?, codecs: String?,
        colorTransfer: Int, colorSpace: Int,
    ): HdrKind {
        if (DolbyVisionPolicy.isDolbyVisionMime(mime) ||
            dvProfile(codecs) > 0
        ) return HdrKind.DV
        val c = codecs.orEmpty().lowercase()
        if ("hdr10+" in c || "smpte2094" in c) return HdrKind.HDR10PLUS
        return when (colorTransfer) {
            6 -> HdrKind.HDR10
            7 -> HdrKind.HLG
            3 -> HdrKind.SDR
            else -> if (colorSpace == 6) HdrKind.UNKNOWN else HdrKind.SDR
        }
    }

    /**
     * HDR 输出核对：请求档 vs 显示声明 vs 解码色彩空间，
     * 三行证据定责到源/解码/显示哪一环，不假装已激发。
     */
    fun hdrOutputCheck(
        kind: HdrKind, displayTypes: Set<String>,
        colorSpace: Int, colorTransfer: Int,
    ): String {
        if (kind == HdrKind.SDR) return "HDR核对：源SDR，无需激发"
        val want = when (kind) {
            HdrKind.DV -> "DV"
            HdrKind.HLG -> "HLG"
            else -> "HDR10"
        }
        val displayOk = want in displayTypes ||
            (want == "DV" && "HDR10" in displayTypes)
        val decodeOk = colorTransfer == 6 || colorTransfer == 7 ||
            kind == HdrKind.DV
        val gamut = if (colorSpace == 6) "BT.2020" else "非BT.2020($colorSpace)"
        return "HDR核对：请求$want · 显示声明" +
            (if (displayTypes.isEmpty()) "无HDR" else displayTypes.joinToString("/")) +
            (if (displayOk) "✓" else "✗显示不支持将降级") +
            " · 解码" + (if (decodeOk) "PQ/HLG✓" else "非PQ/HLG✗") +
            " · $gamut"
    }

    // ---- DV Profile 判定（手写扫描，替代 Regex 高频路径）----
    /** dvhe.07.06 / dvh1.08.01 / dvav.05.03 -> profile，非 DV=0。 */
    fun dvProfile(codecs: String?): Int {
        val c = codecs ?: return 0
        var i = 0
        while (i + 7 < c.length) {
            if ((c[i] == 'd' || c[i] == 'D') &&
                (c[i + 1] == 'v' || c[i + 1] == 'V') &&
                c[i + 4] == '.'
            ) {
                val a = c[i + 5]; val b = c[i + 6]
                if (a.isDigit() && b.isDigit()) {
                    return (a - '0') * 10 + (b - '0')
                }
            }
            i++
        }
        return 0
    }

    fun dvProfileVerdict(
        profile: Int, hasHevcBase: Boolean, nativeDv: Boolean,
    ): String = when (profile) {
        0 -> "非杜比视界"
        5 -> if (nativeDv) "DV Profile5 单层 · 原生解码"
            else "DV Profile5 单层无兼容层 · 本机无原生将偏色/黑屏，建议换线"
        7 -> "DV Profile7 双层 · " +
            if (nativeDv) "原生解码" else "无RPU转换走HDR10基底层（非完整DV）"
        8 -> when {
            nativeDv -> "DV Profile8 · 原生解码"
            hasHevcBase -> "DV Profile8.1 · HDR10基底层（非完整DV）"
            else -> "DV Profile8.4/无基底层 · 按HLG/兼容层判定，色彩可能降级"
        }
        else -> "DV Profile$profile · " +
            if (nativeDv) "原生解码" else "无原生，兼容层未知可能降级"
    }

    // ---- 音频直通探测回退 ----
    enum class AudioPref(val label: String) {
        AUTO("自动直通"), PCM("强制混音PCM");
        fun next(): AudioPref = entries[(ordinal + 1) % entries.size]
        companion object {
            fun parse(name: String?): AudioPref =
                entries.firstOrNull { it.name == name } ?: AUTO
        }
    }

    // AudioFormat.ENCODING_*: AC3=5, E_AC3=6, DTS=7, DTS_HD=8,
    // E_AC3_JOC(Atmos)=18, DOLBY_TRUEHD=14
    fun encodingForMime(mime: String?): Int = when {
        mime == null -> 0
        "eac3" in mime || "ec-3" in mime -> 6
        "ac3" in mime || "ac-3" in mime -> 5
        "truehd" in mime || "mlp" in mime -> 14
        "dts" in mime -> 7
        else -> 0
    }

    fun audioPath(
        mime: String?, channelCount: Int,
        deviceEncodings: Set<Int>, pref: AudioPref,
    ): String {
        val enc = encodingForMime(mime)
        val name = when (enc) {
            5 -> "AC3"; 6 -> "E-AC3/Atmos"; 7 -> "DTS"
            14 -> "TrueHD"; else -> mime ?: "未知音频"
        }
        val ch = if (channelCount > 0) " ${channelCount}声道" else ""
        return when {
            enc == 0 -> "音频：$name$ch · 解码PCM"
            pref == AudioPref.PCM -> "音频：$name$ch · 强制混音PCM（不出声优先）"
            enc in deviceEncodings ||
                (enc == 6 && 18 in deviceEncodings) ||
                (enc == 7 && 8 in deviceEncodings) ->
                "音频：$name$ch · 设备支持直通（eARC/ARC探测✓）"
            else -> "音频：$name$ch · 设备不支持直通，自动回退PCM混音"
        }
    }

    /** 真实画质诊断一行（OSD/信息面板共用）。 */
    fun diagLine(
        label: String?, w: Int, h: Int, bitrate: Int,
        frameRate: Float, kind: HdrKind, decoder: String,
        dropped: Int,
    ): String =
        qualityVerdict(label, w, h, bitrate) +
            (if (frameRate > 0) " · ${"%.2f".format(frameRate)}fps" else "") +
            " · ${kind.label} · $decoder" +
            (if (dropped > 0) " · 丢帧$dropped" else "")
}
