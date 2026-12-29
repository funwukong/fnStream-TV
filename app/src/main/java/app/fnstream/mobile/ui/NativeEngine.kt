package app.fnstream.mobile.ui

import android.content.Context
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.Diag
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.delay
import tv.danmaku.ijk.media.player.IjkMediaPlayer

/**
 * 播放引擎（1.0.0 内置三引擎）：
 * - EXO：Media3 ExoPlayer（默认，硬解优先/自动/软解见 DecodeMode）
 * - IJK：ijkplayer（GSYVideoPlayer 的 IJK Java 层 + arm64/v7a 原生库，
 *   FFmpeg 内核，mediacodec 硬解开关跟随解码模式）
 * - MPV：libmpv-android（dev.jdtech.mpv:libmpv，hwdec 跟随解码模式）
 * 许可证：IJK/FFmpeg 与 MPV/FFmpeg 原生库为 LGPL/GPL 组件，
 * 以独立 .so 动态链接打包，义务说明见 README「许可证与参考说明」。
 */
enum class PlayEngine(val label: String, val desc: String) {
    EXO("EXO", "Media3 ExoPlayer，兼容与硬解最稳"),
    IJK("IJK", "ijkplayer FFmpeg 内核，老盒子/特殊编码兜底"),
    MPV("MPV", "libmpv 内核，格式与字幕支持最全（默认）");

    fun next(): PlayEngine = when (this) {
        EXO -> IJK
        IJK -> MPV
        MPV -> EXO
    }

    companion object {
        fun parse(raw: String?): PlayEngine =
            entries.firstOrNull { it.name.equals(raw, true) } ?: MPV
    }
}

object EnginePrefs {
    private const val PREFS = "player_prefs"
    private const val KEY_ENGINE = "play_engine"

    fun load(context: Context): PlayEngine =
        PlayEngine.parse(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ENGINE, null)
        )

    fun save(context: Context, engine: PlayEngine) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ENGINE, engine.name).apply()
    }
}

/** 原生引擎控制器：UI 层命令与状态回读（直播/点播共用）。 */
class NativeController {
    var play: () -> Unit = {}
    var pause: () -> Unit = {}
    var seekToSec: (Double) -> Unit = {}
    var setSpeed: (Float) -> Unit = {}
    @Volatile var positionSec: Double = 0.0
    @Volatile var durationSec: Double = 0.0
    @Volatile var isPlaying: Boolean = false
    @Volatile var videoWidth: Int = 0
    @Volatile var videoHeight: Int = 0
    @Volatile var decoder: String = ""
}

/**
 * IJK/MPV 原生播放面。url/headers/engine/decodeMode 任一变化即重建
 * 播放器并从 startSec 起播；状态经回调同步给上层（缓冲/播放/错误/结束）。
 * headers 只应包含同主机鉴权头（上层用 DevicePaths.authHeaders 判定，
 * 第三方主机不带令牌）。
 */
@Composable
fun NativeEngineView(
    engine: PlayEngine,
    url: String,
    headers: Map<String, String>,
    decodeMode: DecodeMode,
    startSec: Double,
    speed: Float,
    controller: NativeController,
    onBuffering: (Boolean) -> Unit,
    onPlaying: (Boolean) -> Unit,
    onError: (String) -> Unit,
    onEnded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var surface by remember { mutableStateOf<Surface?>(null) }
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        surface = holder.surface
                    }

                    override fun surfaceChanged(
                        holder: SurfaceHolder,
                        format: Int,
                        width: Int,
                        height: Int,
                    ) {
                        surface = holder.surface
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        surface = null
                    }
                })
            }
        },
        modifier = modifier.fillMaxSize(),
    )
    val surf = surface
    if (surf == null || url.isEmpty()) return
    when (engine) {
        PlayEngine.IJK -> IjkView(
            surf, url, headers, decodeMode, startSec, speed,
            controller, onBuffering, onPlaying, onError, onEnded,
        )
        PlayEngine.MPV -> MpvView(
            context, surf, url, headers, decodeMode, startSec, speed,
            controller, onBuffering, onPlaying, onError, onEnded,
        )
        PlayEngine.EXO -> Unit
    }
}

@Composable
private fun IjkView(
    surface: Surface,
    url: String,
    headers: Map<String, String>,
    decodeMode: DecodeMode,
    startSec: Double,
    speed: Float,
    controller: NativeController,
    onBuffering: (Boolean) -> Unit,
    onPlaying: (Boolean) -> Unit,
    onError: (String) -> Unit,
    onEnded: () -> Unit,
) {
    val player = remember(url, decodeMode) {
        runCatching { IjkMediaPlayer.loadLibrariesOnce(null) }
        IjkMediaPlayer().apply {
            val hard = decodeMode != DecodeMode.SOFTWARE
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", if (hard) 1L else 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "opensles", 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "overlay-format", IjkMediaPlayer.SDL_FCC_RV32.toLong())
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "start-on-prepared", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "timeout", 15_000_000L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "user_agent", "fnStream-TV/1.0.0")
            setOption(IjkMediaPlayer.OPT_CATEGORY_CODEC, "skip_loop_filter", 48L)
        }
    }
    DisposableEffect(player, surface) {
        var released = false
        player.setSurface(surface)
        player.setOnPreparedListener {
            onBuffering(false)
            if (startSec > 1) player.seekTo((startSec * 1000).toLong())
            player.setSpeed(speed)
            player.start()
            onPlaying(true)
            controller.decoder =
                if (player.videoDecoder == IjkMediaPlayer.FFP_PROPV_DECODER_MEDIACODEC) {
                    "IJK MediaCodec（硬解）"
                } else {
                    "IJK avcodec（软解）"
                }
        }
        player.setOnInfoListener { _, what, _ ->
            when (what) {
                tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_INFO_BUFFERING_START -> onBuffering(true)
                tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_INFO_BUFFERING_END -> onBuffering(false)
                tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                    onBuffering(false); onPlaying(true)
                }
            }
            true
        }
        player.setOnErrorListener { _, what, extra ->
            Diag.log("ijk", "IJK 错误 what=$what extra=$extra")
            onBuffering(false)
            onError("IJK 播放失败（$what/$extra）")
            true
        }
        player.setOnCompletionListener { onEnded() }
        player.setOnVideoSizeChangedListener { _, w, h, _, _ ->
            controller.videoWidth = w
            controller.videoHeight = h
        }
        controller.play = { runCatching { player.start() }; onPlaying(true) }
        controller.pause = { runCatching { player.pause() }; onPlaying(false) }
        controller.seekToSec = { sec ->
            runCatching { player.seekTo((sec * 1000).toLong()) }
        }
        controller.setSpeed = { runCatching { player.setSpeed(it) } }
        try {
            onBuffering(true)
            if (headers.isEmpty()) {
                player.setDataSource(url)
            } else {
                player.setDataSource(url, headers)
            }
            player.prepareAsync()
        } catch (e: Exception) {
            onError("IJK 打开失败：${e.message}")
        }
        onDispose {
            if (!released) {
                released = true
                runCatching { player.stop() }
                runCatching { player.release() }
            }
        }
    }
    LaunchedEffect(player) {
        while (true) {
            delay(500)
            controller.positionSec =
                runCatching { player.currentPosition / 1000.0 }.getOrDefault(0.0)
            controller.durationSec =
                runCatching { player.duration / 1000.0 }.getOrDefault(0.0)
            controller.isPlaying =
                runCatching { player.isPlaying }.getOrDefault(false)
        }
    }
}

@Composable
private fun MpvView(
    context: Context,
    surface: Surface,
    url: String,
    headers: Map<String, String>,
    decodeMode: DecodeMode,
    startSec: Double,
    speed: Float,
    controller: NativeController,
    onBuffering: (Boolean) -> Unit,
    onPlaying: (Boolean) -> Unit,
    onError: (String) -> Unit,
    onEnded: () -> Unit,
) {
    val mpv = remember(url, decodeMode) {
        MPVLib.create(context.applicationContext)?.apply {
            setOptionString("config", "no")
            setOptionString("vo", "gpu")
            setOptionString("gpu-context", "android")
            setOptionString(
                "hwdec",
                if (decodeMode == DecodeMode.SOFTWARE) "no" else "mediacodec-copy",
            )
            setOptionString("hwdec-codecs", "all")
            setOptionString("ao", "audiotrack,opensles")
            setOptionString("cache", "yes")
            setOptionString("network-timeout", "20")
            setOptionString("tls-verify", "yes")
            setOptionString("ytdl", "no")
            setOptionString("user-agent", "fnStream-TV/1.0.0")
            if (headers.isNotEmpty()) {
                setOptionString(
                    "http-header-fields",
                    headers.entries.joinToString(",") { "${it.key}: ${it.value}" },
                )
            }
            init()
        }
    }
    if (mpv == null) {
        LaunchedEffect(url) { onError("MPV 内核初始化失败") }
        return
    }
    DisposableEffect(mpv, surface) {
        val observer = object : MPVLib.EventObserver {
            override fun eventProperty(property: String, value: Long) {}
            override fun eventProperty(property: String, value: Double) {}
            override fun eventProperty(property: String, value: Boolean) {
                if (property == "paused-for-cache") onBuffering(value)
                if (property == "pause") onPlaying(!value)
            }
            override fun eventProperty(property: String, value: String) {}
            override fun eventProperty(property: String) {}
            override fun event(eventId: Int) {
                when (eventId) {
                    MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                        onBuffering(false)
                        onPlaying(true)
                        if (startSec > 1) {
                            mpv.command(
                                arrayOf("seek", startSec.toString(), "absolute")
                            )
                        }
                        mpv.setPropertyDouble("speed", speed.toDouble())
                        controller.decoder =
                            "MPV hwdec=" +
                                (mpv.getPropertyString("hwdec-current") ?: "no")
                    }
                    MPVLib.MpvEvent.MPV_EVENT_END_FILE -> onEnded()
                    MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                        controller.videoWidth =
                            mpv.getPropertyInt("width") ?: 0
                        controller.videoHeight =
                            mpv.getPropertyInt("height") ?: 0
                    }
                }
            }
        }
        mpv.addObserver(observer)
        mpv.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        mpv.observeProperty(
            "paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG,
        )
        controller.play = {
            mpv.setPropertyBoolean("pause", false); onPlaying(true)
        }
        controller.pause = {
            mpv.setPropertyBoolean("pause", true); onPlaying(false)
        }
        controller.seekToSec = { sec ->
            mpv.command(arrayOf("seek", sec.toString(), "absolute"))
        }
        controller.setSpeed = { mpv.setPropertyDouble("speed", it.toDouble()) }
        onBuffering(true)
        mpv.attachSurface(surface)
        mpv.command(arrayOf("loadfile", url))
        onDispose {
            runCatching { mpv.removeObserver(observer) }
            runCatching { mpv.detachSurface() }
            runCatching { mpv.destroy() }
        }
    }
    LaunchedEffect(mpv) {
        while (true) {
            delay(500)
            controller.positionSec = mpv.getPropertyDouble("time-pos") ?: 0.0
            controller.durationSec = mpv.getPropertyDouble("duration") ?: 0.0
            controller.isPlaying =
                mpv.getPropertyBoolean("pause")?.not() ?: false
        }
    }
}
