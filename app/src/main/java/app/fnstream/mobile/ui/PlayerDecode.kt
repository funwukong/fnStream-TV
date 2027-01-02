package app.fnstream.mobile.ui

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import app.fnstream.mobile.BuildConfig
import app.fnstream.mobile.core.DecodeCapability
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodePolicy
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.PerfPolicy
import app.fnstream.mobile.core.LiveBitratePolicy

/**
 * 解码模式存取 + Media3 渲染器工厂（点播/预览/直播共用同一条路）。
 * 思路参考 EasyTV（GPL-3.0）多引擎可选/失败降级，自研 Media3 实现，
 * 未复制其代码；IJK/MPV 原生引擎已内置（见 NativeEngine.kt）。
 */
object DecodePrefs {
    private const val PREFS = "player_prefs"
    private const val KEY_MODE = "decode_mode"

    fun load(context: Context): DecodeMode =
        DecodeMode.parse(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_MODE, null)
        )

    fun save(context: Context, mode: DecodeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode.name).apply()
    }

    /** 1.0.25 指定解码器名（参考 FongMi），空=不指定。 */
    fun specifiedDecoder(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("specified_decoder", "") ?: ""

    fun saveSpecifiedDecoder(context: Context, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("specified_decoder", name).apply()
    }

    /** 本机视频解码器名（硬件在前），指定解码器设置循环用。 */
    fun videoDecoderNames(): List<String> = runCatching {
        val list = android.media.MediaCodecList(
            android.media.MediaCodecList.REGULAR_CODECS,
        )
        list.codecInfos
            .filter { !it.isEncoder }
            .filter { info ->
                info.supportedTypes.any { it.startsWith("video/") }
            }
            .map { it.name }
            .distinct()
            .sortedWith(
                compareBy(
                    { DecodeSelect.isSoftwareDecoder(it) },
                    { it.lowercase() },
                ),
            )
    }.getOrDefault(emptyList())
}

/**
 * 按解码模式建 DefaultRenderersFactory：
 * - MediaCodecSelector 按模式过滤/排序（硬解优先=hardwareOnly，
 *   无硬件档回退全部；软解=softwareOnly，无软件档回退全部）。
 * - 解码器回退开启：同档内一个解码器初始化失败自动试下一个；
 *   整档失败抛错，由播放器降级链切软解重播并提示。
 * - 扩展渲染器 MODE_ON：核心（硬件）渲染器优先，扩展（如 FFmpeg
 *   软解扩展）只作补充；本包未打包扩展渲染器，不加原生库。
 */
/**
 * 按解码模式建渲染器工厂（1.0.22 基线形态）：选择器按模式
 * 过滤/排序，1.0.25 指定解码器现读偏好排第一（不存在时
 * 按模式走）。切解码重建播放器是基线行为。
 */
fun decodeRenderersFactory(
    context: Context,
    mode: DecodeMode,
): DefaultRenderersFactory =
    DefaultRenderersFactory(context)
        .setEnableDecoderFallback(true)
        .setExtensionRendererMode(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        )
        .setMediaCodecSelector(
            MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                val all = MediaCodecUtil.getDecoderInfos(
                    mimeType, requiresSecure, requiresTunneling,
                )
                val orderedNames = DecodeSelect.order(
                    all.map { it.name }, mode,
                    DecodePrefs.specifiedDecoder(context),
                )
                val byName = all.associateBy { it.name }
                orderedNames.mapNotNull { byName[it] }
                    .ifEmpty { all }
            }
        )

/**
 * EXO 缓冲：1.0.2 大缓冲上限抗真4K抖动；1.0.5 起播门槛分档下调
 * （点播 0.8s/直播 0.5s，旧 2.5s 人为延迟），音频走媒体流+焦点。
 */
/** 按档建 LoadControl（1.0.22 基线：时长阈值，无字节上限钳水位）。 */
fun buildLoadControl(
    live: Boolean, lastRebufferCount: Int,
    bufferMode: app.fnstream.mobile.core.LiveBufferPolicy.Mode,
): DefaultLoadControl {
    val tier = PerfPolicy.bufferTier(live, bufferMode)
    val auto = DecodePolicy.exoBuffer(live, lastRebufferCount, bufferMode)
    return DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            tier.minMs, tier.maxMs, auto.startMs, auto.rebufferMs,
        )
        .build()
}

fun ExoPlayer.Builder.applyTv4kDefaults(
    live: Boolean = false, lastRebufferCount: Int = 0,
    bufferMode: app.fnstream.mobile.core.LiveBufferPolicy.Mode =
        app.fnstream.mobile.core.LiveBufferPolicy.Mode.STABLE,
): ExoPlayer.Builder {
    return setLoadControl(
        buildLoadControl(live, lastRebufferCount, bufferMode)
    ).setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build(),
        true,
    )
}


/**
 * 本机硬解上限探测（1.0.11 真4K解码方案）：枚举 MediaCodecList
 * 硬件解码器（AVC/HEVC/VP9/AV1），取 VideoCapabilities 实际上限
 * 与 isSizeSupported(3840,2160)；鸿蒙电视 UI 可能是 1080p 渲染面，
 * 不能拿屏幕分辨率当解码上限，必须问解码器本身。结果缓存，
 * 探测失败回未知（不限制，维持旧行为）。
 */
object DecodeCapProbe {
    @Volatile private var cached: DecodeCapability.Cap? = null

    fun cap(context: Context? = null): DecodeCapability.Cap {
        cached?.let { return it }
        val result = runCatching {
            var maxW = 0
            var maxH = 0
            var supports8k = false
            var uhd60 = false
            val mimes = listOf(
                "video/avc", "video/hevc", "video/x-vnd.on2.vp9",
                "video/av01",
            )
            val list = android.media.MediaCodecList(
                android.media.MediaCodecList.REGULAR_CODECS,
            )
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                if (!DecodeSelect.isHardwareDecoder(info.name)) continue
                for (mime in mimes) {
                    if (mime !in info.supportedTypes) continue
                    val vc = runCatching {
                        info.getCapabilitiesForType(mime).videoCapabilities
                    }.getOrNull() ?: continue
                    if (vc.isSizeSupported(
                            DecodeCapability.UHD_W,
                            DecodeCapability.UHD_H,
                        )
                    ) {
                        maxW = maxOf(maxW, DecodeCapability.UHD_W)
                        maxH = maxOf(maxH, DecodeCapability.UHD_H)
                    }
                    if (vc.isSizeSupported(
                            DecodeCapability.UHD8K_W,
                            DecodeCapability.UHD8K_H,
                        )
                    ) supports8k = true
                    // 3840×2160@60 探测（EasyTV 要点）：帧率达不到
                    // 60 的 4K 档降档选，不硬扛卡死
                    if (runCatching {
                            vc.areSizeAndRateSupported(
                                DecodeCapability.UHD_W,
                                DecodeCapability.UHD_H, 60.0,
                            )
                        }.getOrDefault(false)
                    ) uhd60 = true
                    maxW = maxOf(maxW, vc.supportedWidths.upper)
                    maxH = maxOf(maxH, vc.supportedHeights.upper)
                }
            }
            // display 门：面板物理模式最大值（非 UI 渲染面）
            var dispW = 0
            var dispH = 0
            if (context != null) {
                runCatching {
                    val wm = context.getSystemService(
                        Context.WINDOW_SERVICE,
                    ) as android.view.WindowManager
                    @Suppress("DEPRECATION")
                    val modes = wm.defaultDisplay.supportedModes
                    for (m in modes) {
                        dispW = maxOf(dispW, m.physicalWidth)
                        dispH = maxOf(dispH, m.physicalHeight)
                    }
                }
            }
            val kirin = DecodeCapability.isKirin(
                android.os.Build.SOC_MANUFACTURER.orEmpty(),
                android.os.Build.SOC_MODEL.orEmpty(),
                android.os.Build.HARDWARE.orEmpty(),
                android.os.Build.MANUFACTURER.orEmpty(),
            )
            DecodeCapability.Cap(
                maxW, maxH, supports8k, uhd60, dispW, dispH, kirin,
            )
        }.getOrDefault(DecodeCapability.Cap(0, 0))
        Diag.log("decode", DecodeCapability.describe(result))
        cached = result
        return result
    }
}

/**
 * EXO 按本机硬解上限封顶选档：不支持真4K 时 HLS 自动选
 * ≤上限档（1080p 等），不再硬选 3840×2160 档解码失败黑屏；
 * 只有 4K 一档时选档无档可落会抛错，走既有切引擎/切线链，
 * MPV 侧 mediacodec-copy+降分辨率兜底。
 */
fun ExoPlayer.applyDecodeCap(
    context: Context? = null,
    mode: DecodeMode = DecodeMode.HARDWARE_FIRST,
) = applyVideoSelectionCap(context, mode, live = false)

/** Live-only ABR. A transient resolution limit never replaces the device limit. */
fun ExoPlayer.applyLiveDecodeCap(
    context: Context? = null,
    mode: DecodeMode = DecodeMode.HARDWARE_FIRST,
    temporaryHeight: Int = 0,
) = applyVideoSelectionCap(context, mode, live = true, temporaryHeight = temporaryHeight)

private fun ExoPlayer.applyVideoSelectionCap(
    context: Context?, mode: DecodeMode, live: Boolean,
    temporaryHeight: Int = 0,
) {
    // Resolution remains bounded by decoder capability; live uses ABR, VOD highest.
    val max = DecodeCapability.exoMaxVideoSize(
        DecodeCapProbe.cap(context),
        software = mode == DecodeMode.SOFTWARE,
    )
    val (width, height) = LiveBitratePolicy.resolutionCap(max, temporaryHeight)
    val b = trackSelectionParameters.buildUpon()
        .setMaxVideoBitrate(Int.MAX_VALUE)
        .setForceHighestSupportedBitrate(LiveBitratePolicy.forceHighest(live))
        .setMaxVideoSize(width, height)
    trackSelectionParameters = b.build()
}


/**
 * 隧道播放（1.0.11）：DefaultTrackSelector 绑定音频会话开启
 * tunneling，硬解帧经 SurfaceView 直达合成器不回拷 CPU，
 * 真4K 直播降合成开销；不支持的设备 Media3 自动不用隧道。
 */
fun tunnelingTrackSelector(
    context: Context, enabled: Boolean = true,
): androidx.media3.exoplayer.trackselection.DefaultTrackSelector {
    val selector =
        androidx.media3.exoplayer.trackselection
            .DefaultTrackSelector(context)
    selector.setParameters(
        selector.parameters.buildUpon()
            .setTunnelingEnabled(enabled && !BuildConfig.PLAYBACK_SAFE_QA)
            .build(),
    )
    return selector
}
