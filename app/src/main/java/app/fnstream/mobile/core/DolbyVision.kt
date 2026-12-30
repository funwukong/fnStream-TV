package app.fnstream.mobile.core

/**
 * EXO 杜比视界路径（1.0.13 借鉴 webhtv DV 路径选择思路自研，
 * 未抄 GPL 代码、不引入许可证不清组件）：
 * DV7 原生 → P8.1 RPU 转换 → HDR10 基底层，整次播放只选一条
 * 路径；失败同会话回退一次不循环。包内无 libdovi 等 RPU 转换
 * 组件时做能力探测+路径判定+界面明示，转换档自动跳过落到
 * HDR10 基底层（选 HEVC 基底层轨），不假装已转换。
 */
enum class DvPath(val label: String) {
    NOT_DV("非杜比视界"),
    NATIVE("DV 原生解码"),
    P81_CONVERT("DV7→P8.1 RPU 转换"),
    HDR10_BASE("HDR10 基底层"),
    UNSUPPORTED("本机不支持该 DV 档"),
}

data class DvCapability(
    /** 本机有 video/dolby-vision 硬件解码器。 */
    val nativeDecoder: Boolean = false,
    /** 原生解码器声明支持的 DV profile（如 5/7/8），空=未知。 */
    val nativeProfiles: Set<Int> = emptySet(),
    /** 包内有 RPU 转换组件（如 libdovi），当前包内没有。 */
    val rpuConverter: Boolean = false,
    /** 显示设备声明 HDR10。 */
    val displayHdr10: Boolean = false,
    /** 本机 HEVC 硬解可用（基底层前提）。 */
    val hevcDecoder: Boolean = false,
)

object DolbyVisionPolicy {
    /**
     * 从 codecs 串解析 DV profile：dvhe.07.06 / dvh1.08.01 /
     * dvav.05.03 等；非 DV 返回 0。
     */
    fun profileOfCodecs(codecs: String?): Int {
        val c = codecs.orEmpty().lowercase()
        val m = Regex("""dv(?:he|h1|av|h9)\.(\d{1,2})""").find(c)
            ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }

    fun isDolbyVisionMime(mime: String?): Boolean =
        mime.orEmpty().lowercase().contains("dolby-vision")

    /**
     * 整次路径判定：
     * - profile 0（非 DV）→ NOT_DV
     * - 原生解码器在且（profile 未知集或包含该档）→ NATIVE
     * - profile 7 且有 RPU 转换组件 → P81_CONVERT
     * - profile 7/8 有 HEVC 基底层（8.1/7 双层）→ HDR10_BASE
     * - profile 5 单层无基底层、无原生 → UNSUPPORTED 明示
     */
    fun decide(profile: Int, cap: DvCapability): DvPath {
        if (profile <= 0) return DvPath.NOT_DV
        if (cap.nativeDecoder &&
            (cap.nativeProfiles.isEmpty() || profile in cap.nativeProfiles)
        ) {
            return DvPath.NATIVE
        }
        if (profile == 7 && cap.rpuConverter) return DvPath.P81_CONVERT
        if ((profile == 7 || profile == 8) && cap.hevcDecoder) {
            return DvPath.HDR10_BASE
        }
        return DvPath.UNSUPPORTED
    }

    /** 路径说明（界面明示转换组件缺失等受限情况）。 */
    fun describe(profile: Int, cap: DvCapability): String {
        val path = decide(profile, cap)
        return when (path) {
            DvPath.NOT_DV -> "非杜比视界流"
            DvPath.NATIVE -> "杜比视界 Profile $profile · 原生解码"
            DvPath.P81_CONVERT ->
                "杜比视界 Profile 7 · RPU 转换 P8.1"
            DvPath.HDR10_BASE ->
                "杜比视界 Profile $profile · 无原生解码" +
                    if (cap.rpuConverter) {
                        "，走 HDR10 基底层"
                    } else {
                        "且包内无 RPU 转换组件，走 HDR10 基底层"
                    }
            DvPath.UNSUPPORTED ->
                "杜比视界 Profile $profile · 本机无原生解码" +
                    "且无可用基底层，可能黑屏/无声，建议换线或换引擎"
        }
    }

    /** EXO 选轨偏好 mime：原生档偏 DV，基底层档偏 HEVC。 */
    fun preferredVideoMime(path: DvPath): String? = when (path) {
        DvPath.NATIVE, DvPath.P81_CONVERT -> "video/dolby-vision"
        DvPath.HDR10_BASE -> "video/hevc"
        else -> null
    }
}

/**
 * 同会话 DV 失败回退：整次会话只回退一次（原生→基底层），
 * 第二次失败返回 null 交给既有换线/换引擎链，不循环重试。
 */
class DvSessionFallback {
    var current: DvPath = DvPath.NOT_DV
        private set
    private var fallbackUsed = false

    fun begin(path: DvPath) {
        current = path
        fallbackUsed = false
    }

    /** 失败时请求回退路径；已用过或无可退返回 null。 */
    fun onFailure(): DvPath? {
        if (fallbackUsed) return null
        val next = when (current) {
            DvPath.NATIVE, DvPath.P81_CONVERT -> DvPath.HDR10_BASE
            else -> return null
        }
        fallbackUsed = true
        current = next
        return next
    }

    val usedFallback: Boolean get() = fallbackUsed
}
