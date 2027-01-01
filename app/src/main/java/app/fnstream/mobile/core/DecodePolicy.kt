package app.fnstream.mobile.core

/**
 * WebHomeTV 直播解码借鉴 1–12 纯策略层（1.0.12）。
 * 只借思路自研，不抄 GPL 代码：硬软统一语义、错误翻转一次、
 * 隧道黑屏保护、帧率仅无缝、IJK 直播预设、MPV 直出条件、
 * 解码路径运行档案学习、错误分阶段、lag 纠偏、EXO 缓冲自动档、
 * 软解降负载分档。EXO decoder fallback 在 PlayerDecode 已开启。
 */
object DecodePolicy {

    // 1 硬软统一开关：一个语义三引擎映射
    fun isHard(mode: DecodeMode): Boolean = mode != DecodeMode.SOFTWARE
    fun toggleHardSoft(mode: DecodeMode): DecodeMode =
        if (isHard(mode)) DecodeMode.SOFTWARE else DecodeMode.HARDWARE_FIRST
    fun hardSoftLabel(mode: DecodeMode): String =
        if (isHard(mode)) "硬解：开" else "硬解：关（软解）"

    // 9 错误分阶段
    enum class ErrorStage(val label: String) {
        NETWORK("网络"), PARSE("解析"), DECODE("解码"),
        OUTPUT("输出"), DRM("DRM授权"), UNKNOWN("未知"),
    }

    fun classify(raw: String): ErrorStage {
        val s = raw.lowercase()
        return when {
            listOf("drm", "license", "widevine", "clearkey", "加密授权")
                .any { it in s } -> ErrorStage.DRM
            listOf(
                "parsing_container", "parsing_manifest", "malformed",
                "container_unsupported",
            ).any { it in s } -> ErrorStage.PARSE
            listOf(
                "decoder", "mediacodec", "codec", "解码", "hwdec",
                "avcodec", "format_unsupported", "decoder_init",
                "decoder_query", "decoding_format",
            ).any { it in s } -> ErrorStage.DECODE
            listOf(
                "surface", "render", "output", "tunnel", "黑屏", "输出",
                "audio_track", "audiotrack",
            ).any { it in s } -> ErrorStage.OUTPUT
            listOf(
                "timeout", "timed out", "connection", "network", "http",
                "404", "403", "500", "502", "503", "io_", "网络",
                "缓冲", "无首帧", "停滞", "流结束", "重连",
            ).any { it in s } -> ErrorStage.NETWORK
            listOf(
                "parse", "manifest", "malformed", "解析", "清单",
                "container", "extractor",
            ).any { it in s } -> ErrorStage.PARSE
            else -> ErrorStage.UNKNOWN
        }
    }

    fun stagedReason(raw: String): String =
        "[${classify(raw).label}阶段] $raw"

    // 2 错误后硬软翻转一次：仅解码/输出类，网络/解析/DRM 不翻
    fun shouldFlip(stage: ErrorStage, alreadyFlipped: Boolean): Boolean =
        !alreadyFlipped &&
            (stage == ErrorStage.DECODE || stage == ErrorStage.OUTPUT)

    // 4 隧道：设置开且未被黑屏拉黑才启用
    fun tunnelEnabled(settingOn: Boolean, blacklisted: Boolean): Boolean =
        settingOn && !blacklisted

    /** 隧道黑屏判定：位置在走/有声但长时间无视频尺寸或无首帧。 */
    fun tunnelBlackScreen(
        tunnelOn: Boolean, playing: Boolean, positionSec: Double,
        videoW: Int, elapsedMs: Long,
    ): Boolean = tunnelOn && playing && positionSec > 2.0 &&
        videoW <= 0 && elapsedMs > 6_000

    // 5 帧率仅无缝匹配：帧率合理才请求，靠系统 ONLY_IF_SEAMLESS 兜底
    fun seamlessFrameRate(fps: Float, settingOn: Boolean): Float? =
        if (settingOn && fps in 20f..65f) fps else null

    // 6 IJK 直播场景预设
    enum class IjkPreset(val label: String) {
        STABLE("直播稳定"), LOW_LATENCY("直播低延迟");

        fun next(): IjkPreset =
            if (this == STABLE) LOW_LATENCY else STABLE

        companion object {
            fun parse(raw: String?): IjkPreset =
                entries.firstOrNull { it.name == raw } ?: STABLE
        }
    }

    data class IjkOptions(
        val packetBuffering: Long, val firstMs: Long, val nextMs: Long,
        val lastMs: Long, val pictureQueue: Long, val fastProbe: Boolean,
        val framedrop: Long,
    )

    fun ijkOptions(preset: IjkPreset): IjkOptions = when (preset) {
        // 与 EXO 稳定档同口径：起播 1s（1.0.25）/重缓冲 5s
        IjkPreset.STABLE -> IjkOptions(1, 1000, 5000, 8000, 5, false, 1)
        IjkPreset.LOW_LATENCY -> IjkOptions(0, 100, 300, 1000, 3, true, 1)
    }

    /** 1.0.21 IJK 水位跟直播缓冲档走（低延迟预设优先）。 */
    fun ijkOptions(
        preset: IjkPreset, mode: LiveBufferPolicy.Mode,
    ): IjkOptions {
        if (preset == IjkPreset.LOW_LATENCY) return ijkOptions(preset)
        val w = LiveBufferPolicy.ijkWater(mode)
        return IjkOptions(1, w.firstMs, w.nextMs, w.lastMs, 5, false, 1)
    }

    // 7 MPV 直出条件细化：字幕/着色器/麒麟/缩放任一命中走复制
    fun mpvHwdec(
        cap: DecodeCapability.Cap, software: Boolean,
        hasSubtitle: Boolean, hasShader: Boolean, needScale: Boolean,
    ): String = when {
        software -> "no"
        cap.kirin || hasSubtitle || hasShader || needScale ||
            (cap.known && !cap.supportsUhd) -> "mediacodec-copy"
        else -> "mediacodec,mediacodec-copy"
    }

    // 8 解码路径运行档案学习：同路径连续失败2次临时排除，成功清零，7天过期
    data class PathRecord(
        val key: String, val consecutiveFailures: Int, val updatedMs: Long,
    )

    fun pathKey(
        engine: String, codec: String, width: Int, height: Int,
        hard: Boolean,
    ): String {
        val bucket = when {
            width >= 7680 -> "8k"
            width >= 3840 -> "4k"
            width >= 1920 -> "1080"
            width > 0 -> "sd"
            else -> "unknown"
        }
        return listOf(
            engine.lowercase(), codec.lowercase().ifBlank { "unknown" },
            bucket, if (hard) "hard" else "soft",
        ).joinToString("|")
    }

    const val LEARN_EXCLUDE_AT = 2
    const val LEARN_TTL_MS = 7L * 24 * 3600 * 1000

    fun isExcluded(
        records: List<PathRecord>, key: String, nowMs: Long,
    ): Boolean = records.any {
        it.key == key && it.consecutiveFailures >= LEARN_EXCLUDE_AT &&
            nowMs - it.updatedMs in 0..LEARN_TTL_MS
    }

    fun recordFailure(
        records: List<PathRecord>, key: String, nowMs: Long,
    ): List<PathRecord> {
        val old = records.firstOrNull { it.key == key }
        val fresh = old != null && nowMs - old.updatedMs in 0..LEARN_TTL_MS
        val next = PathRecord(
            key, if (fresh) old.consecutiveFailures + 1 else 1, nowMs,
        )
        return (records.filter { it.key != key } + next)
            .filter { nowMs - it.updatedMs in 0..LEARN_TTL_MS }
            .takeLast(64)
    }

    fun recordSuccess(
        records: List<PathRecord>, key: String,
    ): List<PathRecord> = records.filter { it.key != key }

    /**
     * 1.0.14：引擎真实出画即清该引擎全部学习记录。失败时分辨率
     * 常未知（黑屏无尺寸）、成功时才有实际尺寸，逐键清会漏掉
     * unknown 桶的旧记录继续误排除；出画证明引擎可用，整引擎清。
     */
    fun recordSuccessEngine(
        records: List<PathRecord>, engineLabel: String,
    ): List<PathRecord> = records.filterNot {
        it.key.startsWith(engineLabel.lowercase() + "|")
    }

    fun encodeRecords(records: List<PathRecord>): String =
        records.joinToString(";") {
            "${it.key},${it.consecutiveFailures},${it.updatedMs}"
        }

    fun decodeRecords(raw: String): List<PathRecord> =
        raw.split(";").mapNotNull { part ->
            val p = part.split(",")
            if (p.size != 3) return@mapNotNull null
            PathRecord(
                p[0], p[1].toIntOrNull() ?: return@mapNotNull null,
                p[2].toLongOrNull() ?: return@mapNotNull null,
            )
        }

    // 10 直播 lag 纠偏：跳边缘一次→重建会话，上限+冷却
    enum class LagAction { NONE, SEEK_EDGE, REBUILD }

    fun lagAction(
        lagSec: Double, growthSecPerSec: Double,
        seekAttempts: Int, rebuildAttempts: Int,
        msSinceLastAction: Long,
    ): LagAction {
        if (lagSec < 15.0) return LagAction.NONE
        val emergency = lagSec >= 120.0
        val risky = lagSec >= 30.0 || growthSecPerSec >= 0.5
        if (!risky) return LagAction.NONE
        if (msSinceLastAction < if (emergency) 5_000 else 30_000) {
            return LagAction.NONE
        }
        return when {
            seekAttempts < 1 -> LagAction.SEEK_EDGE
            rebuildAttempts < 2 -> LagAction.REBUILD
            else -> LagAction.NONE
        }
    }

    // 11 EXO 起播/重缓冲自动档：上一轮重缓冲多则抬恢复阈值。
    // 1.0.19 直播源卡缓冲时间拉长：起播门槛不变（不拖首帧），
    // 重缓冲恢复门槛 1.5s->2.5s 起步，多积一点再续播少反复卡。
    data class ExoBuffer(val startMs: Int, val rebufferMs: Int)

    fun exoBuffer(
        live: Boolean, lastRebufferCount: Int,
        mode: LiveBufferPolicy.Mode = LiveBufferPolicy.Mode.STABLE,
    ): ExoBuffer =
        if (!live) ExoBuffer(800, 2000)
        else ExoBuffer(
            LiveBufferPolicy.profile(mode).startMs,
            LiveBufferPolicy.rebufferMs(mode, lastRebufferCount),
        )

    // 12 软解降负载分档
    enum class SoftLoad(val label: String) {
        AUTO("自动"), GENTLE("温和"), AGGRESSIVE("积极");

        fun next(): SoftLoad = when (this) {
            AUTO -> GENTLE; GENTLE -> AGGRESSIVE; AGGRESSIVE -> AUTO
        }

        companion object {
            fun parse(raw: String?): SoftLoad =
                entries.firstOrNull { it.name == raw } ?: AUTO
        }
    }

    /** 有效档：自动时 1080 以上积极、以下温和。 */
    fun effectiveSoftLoad(setting: SoftLoad, width: Int): SoftLoad =
        when (setting) {
            SoftLoad.AUTO ->
                if (width >= 1920) SoftLoad.AGGRESSIVE else SoftLoad.GENTLE
            else -> setting
        }

    data class SoftOptions(
        val ijkSkipLoopFilter: Long, val ijkFramedrop: Long,
        val mpvSkipLoopFilter: String, val mpvFramedrop: String,
    )

    fun softOptions(load: SoftLoad): SoftOptions = when (load) {
        SoftLoad.AGGRESSIVE ->
            SoftOptions(48, 5, "all", "decoder+vo")
        else -> SoftOptions(8, 1, "nonref", "vo")
    }
}
