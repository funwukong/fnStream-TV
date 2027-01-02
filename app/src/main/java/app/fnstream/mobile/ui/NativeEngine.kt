package app.fnstream.mobile.ui

import android.content.Context
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.fnstream.mobile.BuildConfig
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodePolicy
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
    EXO("EXO", "Media3 ExoPlayer，兼容与硬解最稳（默认）"),
    IJK("IJK", "ijkplayer FFmpeg 内核，老盒子/特殊编码兜底"),
    MPV("MPV", "libmpv 内核，格式与字幕支持最全");

    fun next(): PlayEngine = if (BuildConfig.PLAYBACK_SAFE_QA) EXO else when (this) {
        EXO -> IJK
        IJK -> MPV
        MPV -> EXO
    }

    companion object {
        fun parse(raw: String?): PlayEngine =
            entries.firstOrNull { it.name.equals(raw, true) } ?: EXO // 1.0.27 默认 EXO：MPV 原生库在部分电视进播放即崩，不再作默认
    }
}

/**
 * 引擎失败回退顺序（1.0.2 修「切解码不能播放不会切到可播解码」）：
 * 手动切换失败先回上一个已证明可播的引擎；其余按 EXO→IJK→MPV（池田补充直播回退顺序）
 * （参考 WebHomeTV 默认 EXO 兼容最稳的思路自研，未抄 GPL 代码）。
 * tried 为本条媒体/本台已失败引擎，全部试过返回 null 才报错。
 */
object EngineFallback {
    fun next(
        current: PlayEngine,
        tried: Set<PlayEngine>,
        lastPlayable: PlayEngine?,
        preferredOrder: List<PlayEngine>? = null,
    ): PlayEngine? {
        if (BuildConfig.PLAYBACK_SAFE_QA) return null
        // 1.0.14：4K/8K 直播回退顺序 EXO→IJK→MPV（MPV 易落
        // hwdec=no 软解黑屏，放最后），不被上一台可播引擎插队。
        val order = preferredOrder ?: (listOfNotNull(lastPlayable) +
            listOf(PlayEngine.EXO, PlayEngine.IJK, PlayEngine.MPV))
        return order.firstOrNull { it != current && it !in tried }
    }
}

object EnginePrefs {
    private const val PREFS = "player_prefs"
    private const val KEY_ENGINE = "play_engine"

    fun load(context: Context): PlayEngine =
        if (BuildConfig.PLAYBACK_SAFE_QA) PlayEngine.EXO else PlayEngine.parse(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ENGINE, null)
        )

    fun save(context: Context, engine: PlayEngine) {
        if (BuildConfig.PLAYBACK_SAFE_QA) return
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
    @Volatile var audioInfo: String = ""
    @Volatile var liveLagSec: Double = -1.0
    /** 1.0.21 缓冲水位秒（MPV demuxer-cache/IJK 时长-位置）。 */
    @Volatile var bufferedAheadSec: Double = -1.0
    /**
     * 原生轨道（1.0.13）：MPV track-list / IJK getTrackInfo
     * 快照，refreshTracks 现读引擎，selectTrack 按 kind+id 切换
     * （字幕 id=-1 表示关闭）。列不出时 tracks 为空，界面明示。
     */
    @Volatile var tracks: List<app.fnstream.mobile.core.NativeTrack> =
        emptyList()
    var refreshTracks: () -> Unit = {}
    var selectTrack: (
        app.fnstream.mobile.core.NativeTrackKind, Int,
    ) -> Unit = { _, _ -> }
    /** MPV 运行时版本（mpv-version/ffmpeg-version 属性实读）。 */
    @Volatile var mpvVersion: String = ""
    @Volatile var ffmpegVersion: String = ""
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
    // 短剧竖屏完整显示：竖屏视频面按原始宽高比居中，不裁切不拉伸
    forceFitPortrait: Boolean = false,
    onVideoSize: (Int, Int) -> Unit = { _, _ -> },
    live: Boolean = false,
    bufferMode: app.fnstream.mobile.core.LiveBufferPolicy.Mode =
        app.fnstream.mobile.core.LiveBufferPolicy.Mode.STABLE,
    onFirstVideoFrame: () -> Unit = {},
) {
    if (BuildConfig.PLAYBACK_SAFE_QA) {
        LaunchedEffect(engine) { onError("EXO 排障版已隔离原生播放器") }
        return
    }
    val context = LocalContext.current
    var surface by remember { mutableStateOf<Surface?>(null) }
    // 1.0.15 修「Surface 重建复用已释放原生播放器」：Surface
    // 销毁时 DisposableEffect 已 release/destroy 原生实例，
    // 旧版 remember(url...) 在新 Surface 上拿回同一已释放实例
    // 继续 setSurface/loadfile，黑屏/崩溃。代际递增后 key()
    // 强制重建 IjkView/MpvView 及其 remember 的原生实例。
    var surfaceGen by remember { mutableIntStateOf(0) }
    var videoW by remember { mutableStateOf(0) }
    var videoH by remember { mutableStateOf(0) }
    val reportSize: (Int, Int) -> Unit = { w, h ->
        if (w > 0 && h > 0 && (w != videoW || h != videoH)) {
            videoW = w
            videoH = h
            onVideoSize(w, h)
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
                        surfaceGen++
                    }
                })
            }
        },
        modifier = if (forceFitPortrait && videoH > videoW && videoW > 0) {
            Modifier.fillMaxHeight()
                .aspectRatio(videoW.toFloat() / videoH.toFloat())
        } else {
            Modifier.fillMaxSize()
        },
    )
    }
    val surf = surface
    if (surf == null || url.isEmpty()) return
    key(surfaceGen) {
    when (engine) {
        PlayEngine.IJK -> IjkView(
            context, surf, url, headers, decodeMode, startSec, speed,
            controller, onBuffering, onPlaying, onError, onEnded,
            reportSize, live, bufferMode, onFirstVideoFrame,
        )
        PlayEngine.MPV -> MpvView(
            context, surf, url, headers, decodeMode, startSec, speed,
            controller, onBuffering, onPlaying, onError, onEnded,
            forceFitPortrait, reportSize, live, bufferMode,
        )
        PlayEngine.EXO -> Unit
    }
    }
}

@Composable
private fun IjkView(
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
    onVideoSize: (Int, Int) -> Unit = { _, _ -> },
    live: Boolean = false,
    bufferMode: app.fnstream.mobile.core.LiveBufferPolicy.Mode =
        app.fnstream.mobile.core.LiveBufferPolicy.Mode.STABLE,
    onFirstVideoFrame: () -> Unit = {},
) {
    val player = remember(url, decodeMode, headers, live, bufferMode) {
        // 1.0.27 原生库加载/构造失败不闪退，报错误走引擎回退
        runCatching {
        IjkMediaPlayer.loadLibrariesOnce(null)
        IjkMediaPlayer().apply {
            val hard = DecodePolicy.isHard(decodeMode)
            val ijkPreset = if (live) {
                DecodePolicy.ijkOptions(
                    PlaybackPrefs.ijkPreset(context), bufferMode,
                )
            } else {
                DecodePolicy.ijkOptions(PlaybackPrefs.ijkPreset(context))
            }
            val softOpts = DecodePolicy.softOptions(
                DecodePolicy.effectiveSoftLoad(
                    PlaybackPrefs.softLoad(context), 0,
                )
            )
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", if (hard) 1L else 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1L)
            // 1.0.2 真4K无声：OpenSL ES 输出对鸿蒙电视更稳，
            // EAC3/TrueHD/DTS 等由 FFmpeg 解码混音，不走透传。
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "opensles", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-hevc", if (hard) 1L else 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-avc", if (hard) 1L else 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-mpeg2", if (hard) 1L else 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-mpeg4", if (hard) 1L else 0L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "max-buffer-size", 64L * 1024 * 1024)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "min-frames", 100L)
            // IJK 缓冲水位：直播低水位 3s/高水位 10s 公式封顶，
            // 防 4K 高码率无限囤积 lag（自研公式见 DecodeCapability）
            setOption(
                IjkMediaPlayer.OPT_CATEGORY_PLAYER,
                "max_cached_duration",
                app.fnstream.mobile.core.DecodeCapability
                    .ijkBufferWatermarkMs(3840, 2160),
            )
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "infbuf", 0L)
            // 1.0.12 IJK 直播预设：稳定/低延迟成套水位
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "packet-buffering", ijkPreset.packetBuffering)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "first-high-water-mark-ms", ijkPreset.firstMs)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "next-high-water-mark-ms", ijkPreset.nextMs)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "last-high-water-mark-ms", ijkPreset.lastMs)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "max-buffer-size", 15L * 1024 * 1024)
            if (ijkPreset.fastProbe) {
                setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", 1_000_000L)
                setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "probesize", 512L * 1024)
            }
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "rtsp_transport", "tcp")
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "overlay-format", IjkMediaPlayer.SDL_FCC_RV32.toLong())
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", if (hard) ijkPreset.framedrop else softOpts.ijkFramedrop)
            setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "start-on-prepared", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1L)
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "timeout", 15_000_000L) // 1.0.19 源卡等久点
            setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "user_agent", headers["User-Agent"] ?: "fnStream-TV/1.0.2")
            setOption(IjkMediaPlayer.OPT_CATEGORY_CODEC, "skip_loop_filter", if (hard) 48L else softOpts.ijkSkipLoopFilter)
        }
        }.getOrNull()
    }
    if (player == null) {
        LaunchedEffect(url) { onError("IJK 内核初始化失败") }
        return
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
            controller.refreshTracks()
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
                    onBuffering(false); onPlaying(true); onFirstVideoFrame()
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
            onVideoSize(w, h)
        }
        controller.play = { runCatching { player.start() }; onPlaying(true) }
        controller.pause = { runCatching { player.pause() }; onPlaying(false) }
        controller.seekToSec = { sec ->
            runCatching { player.seekTo((sec * 1000).toLong()) }
        }
        controller.setSpeed = { runCatching { player.setSpeed(it) } }
        // IJK 轨道（1.0.13）：getTrackInfo 列音轨/字幕，
        // selectTrack/deselectTrack 切换（字幕 -1=关闭）
        controller.refreshTracks = {
            controller.tracks = runCatching {
                val infos = player.trackInfo ?: emptyArray()
                val selectedAudio = runCatching {
                    player.getSelectedTrack(
                        tv.danmaku.ijk.media.player.misc.ITrackInfo
                            .MEDIA_TRACK_TYPE_AUDIO
                    )
                }.getOrDefault(-1)
                val selectedSub = runCatching {
                    player.getSelectedTrack(
                        tv.danmaku.ijk.media.player.misc.ITrackInfo
                            .MEDIA_TRACK_TYPE_SUBTITLE
                    )
                }.getOrDefault(-1)
                infos.mapIndexedNotNull { index, info ->
                    app.fnstream.mobile.core.NativeTracks.fromIjk(
                        index = index,
                        type = info.trackType,
                        lang = info.language.orEmpty(),
                        infoInline = runCatching {
                            info.infoInline.orEmpty()
                        }.getOrDefault(""),
                        selected = index == selectedAudio ||
                            index == selectedSub,
                    )
                }
            }.getOrDefault(emptyList())
        }
        controller.selectTrack = { kind, id ->
            runCatching {
                if (id < 0) {
                    // 关闭字幕：取消当前字幕轨
                    val cur = player.getSelectedTrack(
                        tv.danmaku.ijk.media.player.misc.ITrackInfo
                            .MEDIA_TRACK_TYPE_SUBTITLE
                    )
                    if (cur >= 0) player.deselectTrack(cur)
                } else {
                    player.selectTrack(id)
                }
            }
            controller.refreshTracks()
        }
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
            controller.play = {}; controller.pause = {}
            controller.seekToSec = {}; controller.setSpeed = {}
            controller.refreshTracks = {}
            controller.selectTrack = { _, _ -> }
            controller.tracks = emptyList()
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
            controller.liveLagSec = runCatching {
                if (player.duration > 0) {
                    (player.duration - player.currentPosition) / 1000.0
                } else -1.0
            }.getOrDefault(-1.0)
            controller.bufferedAheadSec = controller.liveLagSec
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
    forceFitPortrait: Boolean = false,
    onVideoSize: (Int, Int) -> Unit = { _, _ -> },
    live: Boolean = false,
    bufferMode: app.fnstream.mobile.core.LiveBufferPolicy.Mode =
        app.fnstream.mobile.core.LiveBufferPolicy.Mode.STABLE,
) {
    val mpv = remember(url, decodeMode, headers) {
        // 1.0.27 原生库加载/构造失败不闪退，报错误走引擎回退
        runCatching {
        MPVLib.create(context.applicationContext)?.apply {
            setOptionString("config", "no")
            // 1.0.2 4K解码加强（参考 WebHomeTV 多内核/硬解思路自研）：
            // gpu-next/vulkan 设置真套用；hwdec 用 mediacodec 直出
            // Surface（旧 mediacodec-copy 每帧回拷 CPU，真4K 易卡顿
            // 抢音频）；大缓存抗高码率抖动。
            // 1.0.13 MPV 后端档位：自动沿用旧 gpu-next/vulkan
            // 开关，兼容/性能Vulkan/画质gpu-next+Vulkan 显式覆盖
            val backend = app.fnstream.mobile.core.MpvBackendPolicy
                .resolve(
                    PlaybackPrefs.mpvBackendTier(context),
                    PlaybackPrefs.gpuNext(context),
                    PlaybackPrefs.vulkan(context),
                )
            val gpuNext = backend.gpuNext
            val vulkan = backend.vulkan
            setOptionString("vo", backend.vo)
            setOptionString("gpu-api", backend.gpuApi)
            setOptionString("gpu-context", "android")
            // 1.0.11 真4K：先探测本机硬解上限，不支持 3840×2160
            // 时 mediacodec-copy 回拷+降分辨率滤镜，避开直出
            // Surface 的 4K 合成失败；支持时直出零拷贝。
            val cap = DecodeCapProbe.cap(context)
            val scaleFilter0 =
                app.fnstream.mobile.core.DecodeCapability.mpvScaleFilter(
                    cap, decodeMode == DecodeMode.SOFTWARE,
                )
            setOptionString(
                "hwdec",
                DecodePolicy.mpvHwdec(
                    cap, decodeMode == DecodeMode.SOFTWARE,
                    hasSubtitle = false,
                    hasShader = gpuNext || vulkan,
                    needScale = scaleFilter0.isNotEmpty(),
                ),
            )
            val scaleFilter =
                app.fnstream.mobile.core.DecodeCapability
                    .mpvScaleFilter(
                        cap, decodeMode == DecodeMode.SOFTWARE,
                    )
            if (scaleFilter.isNotEmpty()) {
                setOptionString("vf", scaleFilter)
            }
            setOptionString(
                "hwdec-codecs", "h264,hevc,vp9,av1,mpeg2video,mpeg4",
            )
            // 1.0.2 真4K无声：禁止音频透传，FFmpeg 解码后混音到
            // 立体声输出（电视扬声器/鸿蒙对 EAC3/TrueHD/DTS 透传
            // 常无声）；aid=auto 保证选中音轨。
            setOptionString("ao", "audiotrack,opensles")
            setOptionString("audio-spdif", "")
            setOptionString("ad-lavc-downmix", "yes")
            setOptionString("audio-channels", "stereo")
            setOptionString("aid", "auto")
            setOptionString("volume-max", "150")
            setOptionString("cache", "yes")
            // 1.0.21 直播 cache-secs 跟缓冲档（稳定 90 秒上限）
            setOptionString(
                "cache-secs",
                if (live) {
                    app.fnstream.mobile.core.LiveBufferPolicy
                        .mpvCache(bufferMode).cacheSecs.toString()
                } else "30",
            )
            setOptionString("demuxer-max-bytes", "128MiB")
            setOptionString("demuxer-max-back-bytes", "32MiB")
            setOptionString("network-timeout", "15") // 1.0.19 源卡等久点
            // 1.0.9 4K/加密流防卡死：掉帧保流畅、硬解失败自动软解、
            // 缓存不足不无限暂停等分片（参考 easytv/mytv 思路自研）
            val mpvSoft = DecodePolicy.softOptions(
                DecodePolicy.effectiveSoftLoad(
                    PlaybackPrefs.softLoad(context), 0,
                )
            )
            setOptionString(
                "framedrop",
                if (decodeMode == DecodeMode.SOFTWARE) {
                    mpvSoft.mpvFramedrop
                } else "decoder+vo",
            )
            if (decodeMode == DecodeMode.SOFTWARE) {
                setOptionString(
                    "vd-lavc-skiploopfilter", mpvSoft.mpvSkipLoopFilter,
                )
            }
            setOptionString("hwdec-fallback", "yes")
            // 1.0.21 直播开 cache-pause：水位够才续播，
            // 不再无水位硬播反复卡；点播保持关不拖起播
            if (live) {
                val mc = app.fnstream.mobile.core.LiveBufferPolicy
                    .mpvCache(bufferMode)
                setOptionString("cache-pause", "yes")
                setOptionString(
                    "cache-pause-initial",
                    mc.cachePauseInitialSec.toString(),
                )
                setOptionString(
                    "cache-pause-wait", mc.cachePauseWaitSec.toString(),
                )
            } else {
                setOptionString("cache-pause", "no")
            }
            setOptionString("tls-verify", "yes")
            setOptionString("ytdl", "no")
            setOptionString(
                "user-agent", PlaybackPrefs.userAgent(context),
            )
            // mpv.conf 自定义最后套用，可覆盖上面默认值
            PlaybackPrefs.parseMpvConf(PlaybackPrefs.mpvConf(context))
                .forEach { (k, v) -> setOptionString(k, v) }
            if (forceFitPortrait) {
                // 短剧竖屏：完整显示不裁切不拉伸，压过 mpv.conf 的
                // panscan/拉伸设置（只影响短剧播放，不改用户配置）
                setOptionString("keepaspect", "yes")
                setOptionString("panscan", "0")
                setOptionString("video-aspect-override", "no")
            }
            if (headers.isNotEmpty()) {
                // 逐线头全带上（Origin/自定义头），值内逗号转义
                setOptionString(
                    "http-header-fields",
                    app.fnstream.mobile.core.LineHeaders
                        .mpvHeaderFields(headers),
                )
                headers["User-Agent"]?.let {
                    setOptionString("user-agent", it)
                }
            }
            init()
        }
        }.getOrNull()
    }
    if (mpv == null) {
        LaunchedEffect(url) { onError("MPV 内核初始化失败") }
        return
    }
    // 竖屏实测后才判定短剧时动态套 fit 属性，不重建内核不重播
    LaunchedEffect(mpv, forceFitPortrait) {
        if (forceFitPortrait) {
            runCatching {
                mpv.setPropertyString("keepaspect", "yes")
                mpv.setPropertyString("panscan", "0")
                mpv.setPropertyString("video-aspect-override", "no")
            }
        }
    }
    DisposableEffect(mpv, surface) {
        var fileLoaded = false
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
                        fileLoaded = true
                        onBuffering(false)
                        onPlaying(true)
                        if (startSec > 1) {
                            mpv.command(
                                arrayOf("seek", startSec.toString(), "absolute")
                            )
                        }
                        mpv.setPropertyDouble("speed", speed.toDouble())
                        // 1.0.14：尺寸同步进 controller，OSD/首帧判定
                        // 以此为准（旧版只回调 onVideoSize，直播未接，
                        // 切台残留上一台分辨率误导判定）
                        controller.videoWidth =
                            mpv.getPropertyInt("width") ?: 0
                        controller.videoHeight =
                            mpv.getPropertyInt("height") ?: 0
                        onVideoSize(
                            controller.videoWidth, controller.videoHeight,
                        )
                        controller.decoder =
                            "MPV hwdec=" +
                                (mpv.getPropertyString("hwdec-current") ?: "no")
                        controller.audioInfo =
                            "MPV 音频 " +
                                (mpv.getPropertyString("audio-codec-name")
                                    ?: "未知") +
                                " aid=" +
                                (mpv.getPropertyString("aid") ?: "无")
                        controller.refreshTracks()
                        // 运行时版本实读（升级评估明示，不假装已升）
                        controller.mpvVersion =
                            mpv.getPropertyString("mpv-version")
                                .orEmpty()
                        controller.ffmpegVersion =
                            mpv.getPropertyString("ffmpeg-version")
                                .orEmpty()
                        Diag.log(
                            "mpv",
                            app.fnstream.mobile.core.MpvBackendPolicy
                                .versionSummary(
                                    controller.mpvVersion,
                                    controller.ffmpegVersion,
                                ),
                        )
                    }
                    MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                        // 1.0.15 修「MPV 错误被当播完跳集」：Java 层
                        // 不暴露 END_FILE reason，用 loaded/eof-reached/
                        // 位置贴尾三证据判定，真播完才 onEnded，
                        // 其余走 onError 失败换线/切引擎。
                        val decision = app.fnstream.mobile.core
                            .MpvEndPolicy.decide(
                                fileLoaded = fileLoaded,
                                eofReached = runCatching {
                                    mpv.getPropertyBoolean("eof-reached")
                                }.getOrNull() == true,
                                positionSec = runCatching {
                                    mpv.getPropertyDouble("time-pos")
                                }.getOrNull() ?: -1.0,
                                durationSec = runCatching {
                                    mpv.getPropertyDouble("duration")
                                }.getOrNull() ?: -1.0,
                            )
                        Diag.log("mpv", "END_FILE 判定 $decision")
                        if (decision == app.fnstream.mobile.core
                                .MpvEndDecision.ENDED
                        ) {
                            onEnded()
                        } else {
                            onBuffering(false)
                            onError("MPV 播放中断（流结束非正常播完）")
                        }
                    }
                    MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                        controller.videoWidth =
                            mpv.getPropertyInt("width") ?: 0
                        controller.videoHeight =
                            mpv.getPropertyInt("height") ?: 0
                        // hwdec 可能在加载后才定型/翻转，同步回读
                        controller.decoder =
                            "MPV hwdec=" +
                                (mpv.getPropertyString("hwdec-current")
                                    ?: "no")
                        onVideoSize(
                            controller.videoWidth, controller.videoHeight,
                        )
                    }
                }
            }
        }
        mpv.addObserver(observer)
        mpv.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        mpv.observeProperty(
            "paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG,
        )
        var destroyed = false
        controller.play = {
            if (!destroyed) runCatching {
                mpv.setPropertyBoolean("pause", false)
            }
            onPlaying(true)
        }
        controller.pause = {
            if (!destroyed) runCatching {
                mpv.setPropertyBoolean("pause", true)
            }
            onPlaying(false)
        }
        controller.seekToSec = { sec ->
            if (!destroyed) runCatching {
                mpv.command(arrayOf("seek", sec.toString(), "absolute"))
            }
        }
        controller.setSpeed = {
            if (!destroyed) runCatching {
                mpv.setPropertyDouble("speed", it.toDouble())
            }
        }
        // MPV 轨道（1.0.13）：track-list 属性列音轨/字幕/视轨，
        // aid/sid/vid 属性切换（字幕 -1=关闭 sid=no）
        controller.refreshTracks = {
            if (!destroyed) {
                controller.tracks = runCatching {
                    val count = mpv.getPropertyInt("track-list/count")
                        ?: 0
                    (0 until count).mapNotNull { i ->
                        val prefix = "track-list/$i"
                        app.fnstream.mobile.core.NativeTracks.fromMpv(
                            id = mpv.getPropertyInt("$prefix/id") ?: i,
                            type = mpv.getPropertyString(
                                "$prefix/type"
                            ).orEmpty(),
                            title = mpv.getPropertyString(
                                "$prefix/title"
                            ).orEmpty(),
                            lang = mpv.getPropertyString(
                                "$prefix/lang"
                            ).orEmpty(),
                            codec = mpv.getPropertyString(
                                "$prefix/codec"
                            ).orEmpty(),
                            selected = mpv.getPropertyBoolean(
                                "$prefix/selected"
                            ) ?: false,
                        )
                    }
                }.getOrDefault(emptyList())
            }
        }
        controller.selectTrack = { kind, id ->
            if (!destroyed) {
                runCatching {
                    val prop = app.fnstream.mobile.core.NativeTracks
                        .mpvSelectProperty(kind)
                    if (id < 0) {
                        mpv.setPropertyString(prop, "no")
                    } else {
                        mpv.setPropertyInt(prop, id)
                    }
                }
                controller.refreshTracks()
            }
        }
        onBuffering(true)
        mpv.attachSurface(surface)
        mpv.command(arrayOf("loadfile", url))
        onDispose {
            destroyed = true
            controller.play = {}; controller.pause = {}
            controller.seekToSec = {}; controller.setSpeed = {}
            controller.refreshTracks = {}
            controller.selectTrack = { _, _ -> }
            controller.tracks = emptyList()
            runCatching { mpv.removeObserver(observer) }
            runCatching { mpv.detachSurface() }
            runCatching { mpv.destroy() }
        }
    }
    LaunchedEffect(mpv) {
        while (true) {
            delay(500)
            controller.positionSec =
                runCatching { mpv.getPropertyDouble("time-pos") }
                    .getOrNull() ?: 0.0
            controller.durationSec =
                runCatching { mpv.getPropertyDouble("duration") }
                    .getOrNull() ?: 0.0
            controller.isPlaying =
                runCatching { mpv.getPropertyBoolean("pause") }
                    .getOrNull()?.not() ?: false
            controller.liveLagSec =
                runCatching {
                    mpv.getPropertyDouble("demuxer-cache-duration")
                }.getOrNull() ?: -1.0
            controller.bufferedAheadSec = controller.liveLagSec
        }
    }
}
