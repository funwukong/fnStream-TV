package app.fnstream.mobile.ui

import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodeSelect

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
                )
                val byName = all.associateBy { it.name }
                orderedNames.mapNotNull { byName[it] }
                    .ifEmpty { all }
            }
        )
