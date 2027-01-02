package app.fnstream.mobile.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import android.view.KeyEvent
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodePolicy
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.LineChoice
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.core.PlaySession
import app.fnstream.mobile.core.PlaybackMenuPolicy
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.SeekScrub
import app.fnstream.mobile.core.ShortDrama
import app.fnstream.mobile.core.TimedCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    session: Session,
    api: FnApi,
    itemGuid: String,
    title: String,
    episodes: List<MediaItem>,
    episodeIndex: Int,
    // 短剧判定上下文：库/分类/站源/genres 等实际字段（详情页传入）
    contextHints: List<String> = emptyList(),
    // 1.0.6 预览无缝转全屏：复用预览播放器+同一取流+当前进度，
    // 不重新取流不重新缓冲；此入口引擎为 EXO（预览本就是 EXO）
    initialSession: PlaySession? = null,
    initialPositionSec: Double = -1.0,
    reusePlayer: ExoPlayer? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentGuid by remember { mutableStateOf(itemGuid) }
    var currentTitle by remember { mutableStateOf(title) }
    var currentEpisode by remember { mutableIntStateOf(episodeIndex) }
    var playSession by remember { mutableStateOf(initialSession) }
    var loading by remember { mutableStateOf(initialSession == null) }
    var error by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(initialSession == null) }
    var positionSec by remember { mutableDoubleStateOf(if (initialPositionSec > 0) initialPositionSec else 0.0) }
    var durationSec by remember { mutableDoubleStateOf(0.0) }
    var speed by remember { mutableStateOf(PlaybackPrefs.playSpeed(context)) }
    var showEpisodes by remember { mutableStateOf(false) }
    var showLines by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    // 1.0.18 点播菜单与直播统一：进点播默认无菜单，只有菜单键调出
    var controlsVisible by remember {
        mutableStateOf(PlaybackMenuPolicy.initialControlsVisible())
    }
    var controlsInteraction by remember { mutableIntStateOf(0) }
    var manifestRetried by remember { mutableStateOf(false) }
    var showTracks by remember { mutableStateOf(false) }
    val playerPrefs = remember {
        context.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
    }
    var skipIntroSec by remember {
        mutableIntStateOf(playerPrefs.getInt("skip_intro", 0)) }
    var skipOutroSec by remember {
        mutableIntStateOf(playerPrefs.getInt("skip_outro", 0)) }
    var showSkip by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var trackFilter by remember { mutableIntStateOf(0) } // 0全部 1字幕 2音轨
    // 卡顿超时自动换线（优化5）：缓冲超 12 秒自动切下一条线路
    var stallHint by remember { mutableStateOf("") }
    var autoLineAttempt by remember { mutableIntStateOf(0) }
    // 借鉴 fnOSTV（MIT）与 EasyTV（GPL-3.0，只借思路）自研：
    // 失败自动换线/降级、无首帧超时、安全模式、播放信息面板。
    // 解码模式（设置页可选）：硬解优先/自动/软解；硬解失败自动
    // 降级软解（不改设置）。安全模式独立：限 720p。
    var safeMode by remember {
        mutableStateOf(playerPrefs.getBoolean("safe_mode", false))
    }
    var decodeMode by remember { mutableStateOf(DecodePrefs.load(context)) }
    var playEngine by remember { mutableStateOf(if (reusePlayer != null) PlayEngine.EXO else EnginePrefs.load(context)) }
    // 1.0.2 引擎回退：记住已证明可播引擎与本集已失败引擎；
    // 手动切换先不保存偏好，出画面才保存，失败自动切回可播引擎。
    var lastPlayableEngine by remember { mutableStateOf<PlayEngine?>(null) }
    var triedEngines by remember { mutableStateOf<Set<PlayEngine>>(emptySet()) }
    var manualEngineSwitch by remember { mutableStateOf(false) }
    fun markEnginePlayable() {
        lastPlayableEngine = playEngine
        manualEngineSwitch = false
        EnginePrefs.save(context, playEngine)
    }
    val nativeController = remember { NativeController() }
    var nativeNonce by remember { mutableIntStateOf(0) }
    var nativeStartSec by remember { mutableStateOf(0.0) }
    var decodeDegraded by remember { mutableStateOf(false) }
    var decoderName by remember { mutableStateOf("") }
    var audioDecoderName by remember { mutableStateOf("") }
    var engineReloadPending by remember { mutableStateOf(false) }
    var loadStartedAt by remember { mutableStateOf(0L) }
    var ttffStartedAt by remember { mutableStateOf(0L) }
    var hasFirstFrame by remember { mutableStateOf(initialSession != null) }
    // 测量基线：首帧只记一次 TTFF（点播×引擎），不改播放行为。
    // 独立标记：hasFirstFrame 在 READY 已置位，不能拿它挡首帧记录。
    var ttffRecorded by remember { mutableStateOf(false) }
    fun recordTtffOnce() {
        if (!ttffRecorded && ttffStartedAt > 0) {
            ttffRecorded = true
            app.fnstream.mobile.core.Perf.recordTtff(
                "点播", playEngine.label,
                System.currentTimeMillis() - ttffStartedAt,
            )
        }
    }
    var showInfo by remember { mutableStateOf(false) }
    // DV 路径同会话回退一次（1.0.13）
    val dvFallback = remember {
        app.fnstream.mobile.core.DvSessionFallback()
    }
    var dvPathText by remember { mutableStateOf("") }
    var videoWidth by remember { mutableIntStateOf(0) }
    var videoHeight by remember { mutableIntStateOf(0) }
    var episodeBanner by remember { mutableStateOf("") }
    // 短剧判定：库/分类/站源/genres 文本、集数与每集时长、实测宽高
    fun computeShortDrama(currentDurationSec: Double): Boolean =
        ShortDrama.isShortDrama(
            contextTexts = contextHints + title +
                episodes.flatMap {
                    listOf(it.ancestorName, it.parentTitle, it.tvTitle) +
                        it.genres
                },
            episodeCount = episodes.size,
            episodeDurationsSec = episodes.map { it.duration },
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            currentDurationSec = currentDurationSec,
        )
    val shortDrama = computeShortDrama(durationSec)
    var aspectMode by remember {
        mutableIntStateOf(PlaybackPrefs.scaleMode(context))
    }
    var boostSpeed by remember { mutableStateOf(false) }
    // 1.0.7 进度拉动预览：左右/拖动只累积目标、显示时间，停手/OK/松手才 seek
    var scrubTargetSec by remember { mutableStateOf<Double?>(null) }
    var preloadedGuid by remember { mutableStateOf("") }
    // 批次A第4项：下一集预载结果缓存复用（8 分钟过期，播放地址可能带签名时效）
    val preloadCache = remember {
        TimedCache<String, PlaySession>(maxEntries = 4, ttlMs = 8 * 60_000L)
    }
    var infoSpeedText by remember { mutableStateOf("") }
    fun engineName(): String =
        (if (playEngine == PlayEngine.EXO) {
            "Media3/ExoPlayer"
        } else {
            playEngine.label
        }) + " · ${decodeMode.label}" +
            (if (decodeDegraded) "（硬解失败已降级软解）" else "") +
            (if (safeMode) " · 安全模式" else "")

    fun setFullscreen(on: Boolean) {
        isFullscreen = on
        val activity = context as? Activity ?: return
        val controller = WindowCompat.getInsetsController(
            activity.window, activity.window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    val createdPlayer = remember(decodeMode, safeMode) {
        val dataSourceFactory = OkHttpDataSource.Factory(
            api.playerClient(session).newBuilder()
                // HLS 广告拦截（EXO）：开关现读，加密清单不拦
                .addInterceptor(
                    HlsAdInterceptor {
                        PlaybackPrefs.hlsAdBlock(context)
                    }
                )
                .build()
        ).setUserAgent(PlaybackPrefs.userAgent(context))
        ExoPlayer.Builder(
            context,
            decodeRenderersFactory(context, decodeMode),
        ).applyTv4kDefaults()
            .setTrackSelector(tunnelingTrackSelector(context,
                DecodePolicy.tunnelEnabled(
                    PlaybackPrefs.tunnel(context),
                    PlaybackPrefs.tunnelBlacklisted(context),
                ))) // 1.0.27 点播隧道跟设置（默认关），不再写死开
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                applyDecodeCap(context, decodeMode)
                if (safeMode) {
                    trackSelectionParameters =
                        trackSelectionParameters.buildUpon()
                            .setMaxVideoSize(1280, 720)
                            .build()
                }
            }
    }

    // 预览复用播放器优先；解码/安全模式变化时切到新建播放器并重绑画面
    val player = if (reusePlayer != null && !engineReloadPending &&
        decodeMode == DecodePrefs.load(context) && !safeMode
    ) reusePlayer else createdPlayer

    fun seekToSec(target: Double) {
        val t = SeekScrub.clampTarget(target, durationSec)
        positionSec = t
        if (playEngine == PlayEngine.EXO) {
            player.seekTo((t * 1000).toLong())
        } else {
            nativeController.seekToSec(t)
        }
    }
    fun commitScrub(target: Double? = null) {
        val t = target ?: scrubTargetSec ?: return
        scrubTargetSec = null
        seekToSec(t)
    }
    fun scrubStep(direction: Int, repeatCount: Int) {
        if (durationSec <= 0) {
            stallHint = "时长未知，暂不能拉动进度"
            return
        }
        scrubTargetSec = SeekScrub.step(
            scrubTargetSec ?: positionSec, direction, repeatCount, durationSec,
        )
        // 1.0.18 与直播统一：scrub 不调出菜单，目标由中央浮层显示
        controlsVisible =
            PlaybackMenuPolicy.controlsAfterScrub(controlsVisible)
    }
    LaunchedEffect(scrubTargetSec) {
        if (scrubTargetSec != null) {
            delay(900)
            commitScrub()
        }
    }
    // 1.0.6 OK 一下暂停再点播放（菜单隐藏时），不开菜单
    fun togglePlay() {
        val playing = if (playEngine == PlayEngine.EXO) {
            player.isPlaying
        } else {
            nativeController.isPlaying
        }
        if (playing) {
            if (playEngine == PlayEngine.EXO) player.pause()
            else nativeController.pause()
            isPlaying = false
            stallHint = "" // 1.0.17 点播去掉 OK/暂停提示，功能保留
        } else {
            if (playEngine == PlayEngine.EXO) player.play()
            else nativeController.play()
            isPlaying = true
            stallHint = ""
        }
    }


    fun report() {
        val ps = playSession ?: return
        val pos = if (playEngine == PlayEngine.EXO) {
            player.currentPosition / 1000.0
        } else {
            nativeController.positionSec
        }
        val dur = if (playEngine == PlayEngine.EXO && player.duration > 0) {
            player.duration / 1000.0
        } else if (nativeController.durationSec > 0) {
            nativeController.durationSec
        } else {
            ps.durationSec
        }
        if (pos > 0) {
            // 1.0.15 修「续播收尾丢进度」：退出时 onDispose 里
            // report() 用 rememberCoroutineScope 发请求，组合
            // 销毁随即取消该 scope，最后一报常被取消。用独立
            // SupervisorJob 作用域发收尾上报，不随页面销毁取消。
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                runCatching {
                    api.reportProgress(
                        session, ps.itemGuid, ps.mediaGuid,
                        ps.videoGuid, pos, dur,
                    )
                }
            }
        }
    }

    var loadGen by remember { mutableIntStateOf(0) }
    suspend fun load(guid: String, bitrate: Long = 0, keepPosition: Double = -1.0) {
        // 1.0.6 修切换线路卡顿/乱序：代际校验，旧取流后完成不覆盖新线路
        val gen = ++loadGen
        if (guid != currentGuid) {
            triedEngines = emptySet()
            manualEngineSwitch = false
            // 换集 DV 路径重新判定（同集换源/回退不重置）
            dvFallback.begin(app.fnstream.mobile.core.DvPath.NOT_DV)
            dvPathText = ""
        }
        loadStartedAt = System.currentTimeMillis()
        ttffStartedAt = loadStartedAt
        ttffRecorded = false
        hasFirstFrame = false
        loading = true
        error = ""
        buffering = true
        try {
            val cached = if (bitrate == 0L && guid == preloadedGuid) {
                preloadCache.get(guid)
            } else null
            if (cached != null) preloadedGuid = ""
            val ps = cached
                ?: api.playSession(session, guid, currentTitle, bitrate)
            if (gen != loadGen) return
            playSession = ps
            currentGuid = guid
            if (ps.title.isNotEmpty()) currentTitle = ps.title
            // 换源保持进度/换集用续播点，起播点统一判定（1.0.13）
            val startSec = app.fnstream.mobile.core
                .PlaybackContinuity.resolveStartSec(
                    keepPosition = keepPosition,
                    resumeSec = ps.resumeSec,
                    durationSec = ps.durationSec,
                    skipIntroSec = 0,
                )
            val builder = ExoMediaItem.Builder().setUri(ps.streamUrl)
            if (ps.wrapper.equals("HLS", true) ||
                ps.streamUrl.contains(".m3u8") ||
                ps.streamUrl.contains("preset")
            ) {
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            // 短剧跳片头封顶（防全局 90 秒设置跳掉大半集）
            val effectiveSkipIntro = ShortDrama.effectiveSkipIntroSec(
                computeShortDrama(ps.durationSec),
                skipIntroSec,
                ps.durationSec,
            )
            // 跳片头只在全新起播生效，换源保持进度不再二次跳
            val effectiveStart = if (startSec == 0.0) {
                app.fnstream.mobile.core.PlaybackContinuity
                    .resolveStartSec(
                        keepPosition = -1.0, resumeSec = 0.0,
                        durationSec = ps.durationSec,
                        skipIntroSec = effectiveSkipIntro,
                    )
            } else {
                startSec
            }
            if (playEngine == PlayEngine.EXO) {
                player.setMediaItem(
                    builder.build(), (effectiveStart * 1000).toLong(),
                )
                player.setPlaybackSpeed(speed)
                player.prepare()
                player.play()
            } else {
                player.pause()
                nativeStartSec = effectiveStart
                nativeNonce++
            }
            Diag.log("player", "开始播放 start=${startSec.toInt()}s wrapper=${ps.wrapper}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (gen != loadGen) return
            error = e.userMessage()
            Diag.log("player", "取流失败 ${e.userMessage()}")
        } catch (e: Exception) {
            error = "播放失败：${e.message}"
        } finally {
            loading = false
        }
    }

    /** 切到指定集：上报当前进度后取流，短剧集数浮层由 effect 显示。 */
    fun playEpisode(idx: Int) {
        if (idx !in episodes.indices) return
        report()
        currentEpisode = idx
        val ep = episodes[idx]
        currentTitle = ep.title.ifEmpty { "第${idx + 1}集" }
        scope.launch { load(ep.guid) }
    }

    /** 播完自动连播下一集（短剧与普通剧集一致）；无下一集明示播完。 */
    fun playNextOnEnded() {
        val next = currentEpisode + 1
        if (next in episodes.indices) {
            playEpisode(next)
        } else if (computeShortDrama(durationSec) &&
            episodes.isNotEmpty()
        ) {
            episodeBanner = "短剧已播完最后一集（共 ${episodes.size} 集）"
        }
    }

    /**
     * 失败升级链：先换线（逐条），再换引擎（安全模式→软件解码），
     * 都不行才报错。返回是否已安排重试。
     */
    fun escalate(reason: String): Boolean {
        if (error.isNotEmpty()) return false
        if (!hasFirstFrame) {
            app.fnstream.mobile.core.Perf
                .recordTtffFailure("点播", playEngine.label)
        }
        // 手动切引擎失败：立即切回上一个可播引擎，不先换线干等
        if (manualEngineSwitch) {
            val fallback = EngineFallback.next(
                playEngine, triedEngines, lastPlayableEngine,
            )
            if (fallback != null) {
                triedEngines = triedEngines + playEngine
                stallHint = "$reason，自动切回可播引擎 ${fallback.label}…"
                Diag.log("player", "$reason 手动切换失败回退 ${fallback.label}")
                playEngine = fallback
                manualEngineSwitch = false
                scope.launch { load(currentGuid, keepPosition = positionSec) }
                return true
            }
            manualEngineSwitch = false
        }
        val lines = playSession?.lines.orEmpty()
        if (lines.size > 1 && autoLineAttempt < lines.size) {
            val line = lines[autoLineAttempt % lines.size]
            autoLineAttempt++
            stallHint = "$reason，自动换线到「${line.label}」…"
            Diag.log("player", "$reason 自动换线 attempt=$autoLineAttempt")
            val pos = positionSec
            scope.launch { load(currentGuid, line.bitrate, keepPosition = pos) }
            return true
        }
        // 换线仍失败：逐个试未试过的引擎（EXO→MPV→IJK）
        val fallback = EngineFallback.next(
            playEngine, triedEngines, lastPlayableEngine,
        )
        if (fallback != null) {
            triedEngines = triedEngines + playEngine
            stallHint = "$reason，自动切换引擎 ${fallback.label}…"
            Diag.log("player", "$reason 自动切换引擎 ${fallback.label}")
            playEngine = fallback
            scope.launch { load(currentGuid, keepPosition = positionSec) }
            return true
        }
        if (decodeMode == DecodeMode.HARDWARE_FIRST && !decodeDegraded) {
            triedEngines = emptySet()
            decodeDegraded = true
            decodeMode = DecodeMode.SOFTWARE
            engineReloadPending = true
            stallHint = "$reason，硬解失败，自动降级软解…"
            Diag.log("player", "$reason 硬解失败降级软解")
            return true
        }
        if (!safeMode) {
            safeMode = true
            engineReloadPending = true
            stallHint = "$reason，自动切换到安全模式（限 720p）…"
            Diag.log("player", "$reason 自动切安全模式")
            return true
        }
        return false
    }

    // 解码/安全模式切换后用新播放器重载当前位置
    LaunchedEffect(decodeMode, safeMode) {
        if (engineReloadPending) {
            engineReloadPending = false
            load(currentGuid, keepPosition = positionSec)
        }
    }

    DisposableEffect(player) {
        val activity = context as? Activity
        val previousOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) report()
            }

            override fun onRenderedFirstFrame() {
                // TTFF 口径统一为首帧出画（旧 STATE_READY 是缓冲就绪，
                // 偏乐观且与 MPV/IJK onPlaying、直播尺寸出现不可比）
                recordTtffOnce()
                hasFirstFrame = true
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    hasFirstFrame = true
                    markEnginePlayable()
                }
                if (state == Player.STATE_ENDED) {
                    playNextOnEnded()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                }
            }

            override fun onTracksChanged(
                tracks: androidx.media3.common.Tracks,
            ) {
                HiFiProbe.applyQualityLock(
                    player, tracks, PlaybackPrefs.qualityLock(context),
                )
                // DV 路径判定（1.0.13）：整次只选一条路径
                var profile = 0
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val p = app.fnstream.mobile.core
                            .DolbyVisionPolicy.profileOfCodecs(fmt.codecs)
                        if (p > 0) profile = p
                        if (app.fnstream.mobile.core.DolbyVisionPolicy
                                .isDolbyVisionMime(fmt.sampleMimeType) &&
                            profile == 0
                        ) {
                            profile = 8
                        }
                    }
                }
                if (profile > 0 && dvFallback.current ==
                    app.fnstream.mobile.core.DvPath.NOT_DV
                ) {
                    val cap = DolbyVisionProbe.capability(context)
                    val path = app.fnstream.mobile.core
                        .DolbyVisionPolicy.decide(profile, cap)
                    dvFallback.begin(path)
                    dvPathText = app.fnstream.mobile.core
                        .DolbyVisionPolicy.describe(profile, cap)
                    Diag.log("dv", dvPathText)
                    app.fnstream.mobile.core.DolbyVisionPolicy
                        .preferredVideoMime(path)?.let { mime ->
                            player.trackSelectionParameters =
                                player.trackSelectionParameters
                                    .buildUpon()
                                    .setPreferredVideoMimeType(mime)
                                    .build()
                        }
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                buffering = false
                Diag.log("player", "ExoPlayer 错误 ${e.errorCodeName}")
                // DV 原生/转换失败：同会话回退 HDR10 基底层一次，
                // 保持进度倍速重载，不循环
                if (dvFallback.onFailure() != null) {
                    dvPathText = "杜比视界原生失败，已回退 HDR10 基底层（同会话一次）"
                    stallHint = dvPathText
                    player.trackSelectionParameters =
                        player.trackSelectionParameters.buildUpon()
                            .setPreferredVideoMimeType(MimeTypes.VIDEO_H265)
                            .build()
                    scope.launch {
                        load(currentGuid, keepPosition = positionSec)
                    }
                    return
                }
                // 修 bug「坏清单偶发报错」：取流接口全 200 但清单偶发
                // 非法（竞速占位/上游抖动），自动重新取流重试一次，
                // 再失败才给可懂提示，不让用户手动点。
                if (e.errorCodeName.contains("PARSING_MANIFEST") &&
                    !manifestRetried
                ) {
                    manifestRetried = true
                    Diag.log("player", "清单异常，自动重新取流重试一次")
                    scope.launch {
                        delay(1500)
                        load(currentGuid, keepPosition = positionSec)
                    }
                } else if (!escalate("播放失败")) {
                    error = "播放失败，换线与换引擎都试过了。" +
                        "可重试或手动换一条线路。"
                }
            }
        }
        val analytics = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderNameInit: String,
                initializationDurationMs: Long,
            ) {
                decoderName = decoderNameInit
                Diag.log(
                    "player",
                    "视频解码器 ${DecodeSelect.describe(decoderNameInit)}",
                )
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderNameInit: String,
                initializationDurationMs: Long,
            ) {
                audioDecoderName = decoderNameInit
            }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        onDispose {
            report()
            player.removeListener(listener)
            player.removeAnalyticsListener(analytics)
            if (player === reusePlayer) {
                // 交回预览持有（静音+低清限幅在预览重绑时恢复），不释放
                PreviewHandoff.store(itemGuid, player, playSession)
            } else {
                player.release()
            }
        }
    }
    DisposableEffect(Unit) {
        val activity = context as? Activity
        val previousOrientation = activity?.requestedOrientation
        onDispose {
            setFullscreen(false)
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (previousOrientation != null) {
                activity.requestedOrientation = previousOrientation
            } else {
                activity?.requestedOrientation =
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose
        .LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE &&
                !PlaybackPrefs.backgroundPlay(context)
            ) {
                if (playEngine == PlayEngine.EXO) {
                    player.pause()
                } else {
                    nativeController.pause()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        setFullscreen(true)
        if (initialSession == null) {
            load(itemGuid)
        } else {
            // 无缝续播：同一播放器解除静音与低清限幅，缓冲与进度不丢
            player.volume = 1f
            player.trackSelectionParameters =
                player.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(3840, 2160).build()
            if (!player.isPlaying) player.play()
            isPlaying = true
            stallHint = "已从预览无缝续播"
        }
    }
    LaunchedEffect(currentGuid) { autoLineAttempt = 0; stallHint = "" }

    LaunchedEffect(player) {
        var tick = 0
        var stallTicks = 0
        var prevRx = android.net.TrafficStats.getUidRxBytes(
            android.os.Process.myUid()
        )
        var prevRxTime = System.currentTimeMillis()
        while (true) {
            delay(500)
            if (playEngine == PlayEngine.EXO) {
                if (player.duration > 0) {
                    durationSec = player.duration / 1000.0
                }
                positionSec = player.currentPosition / 1000.0
            } else {
                if (nativeController.durationSec > 0) {
                    durationSec = nativeController.durationSec
                }
                positionSec = nativeController.positionSec
            }
            tick++
            // 批次A第4项：上报/跳片尾用统一播放状态，默认 MPV/IJK 也周期上报
            val playingNow = if (playEngine == PlayEngine.EXO) {
                player.isPlaying
            } else {
                nativeController.isPlaying
            }
            if (playEngine != PlayEngine.EXO) isPlaying = playingNow
            if (tick % 20 == 0 && playingNow) report()
            // 无首帧超时：取流后 10 秒还没出画面，自动换线/换引擎
            if (!hasFirstFrame && error.isEmpty() && !loading &&
                loadStartedAt > 0 &&
                System.currentTimeMillis() - loadStartedAt > 10_000
            ) {
                loadStartedAt = System.currentTimeMillis()
                if (!escalate("无首帧超时")) {
                    error = "长时间无画面，换线与换引擎都试过了。可重试。"
                }
            }
            // 卡顿检测：每 0.5s 一 tick，连续缓冲 24 tick=12 秒升级
            if (buffering && hasFirstFrame && error.isEmpty() && !loading) {
                stallTicks++
                if (stallTicks >= 24) {
                    stallTicks = 0
                    if (!escalate("卡顿超时")) {
                        stallHint = "网络卡顿中，已无可换线路/引擎"
                    }
                }
            } else {
                stallTicks = 0
                if (!buffering && hasFirstFrame) stallHint = ""
            }
            // 信息面板实测网速
            if (showInfo && tick % 2 == 0) {
                val nowRx = android.net.TrafficStats.getUidRxBytes(
                    android.os.Process.myUid()
                )
                val nowTime = System.currentTimeMillis()
                infoSpeedText = app.fnstream.mobile.core.NetSpeed.format(
                    app.fnstream.mobile.core.NetSpeed.bytesPerSecond(
                        prevRx, nowRx, nowTime - prevRxTime,
                    )
                )
                prevRx = nowRx
                prevRxTime = nowTime
            }
            // 预载设置：剩余到提前秒数后台预取下一集播放地址
            if (PlaybackPrefs.preload(context) && durationSec > 0 &&
                currentEpisode in 0 until episodes.lastIndex
            ) {
                val nextEp = episodes[currentEpisode + 1]
                if (preloadedGuid != nextEp.guid &&
                    durationSec - positionSec <=
                    PlaybackPrefs.preloadSec(context).coerceAtLeast(1)
                ) {
                    preloadedGuid = nextEp.guid
                    scope.launch {
                        runCatching {
                            api.playSession(
                                session, nextEp.guid, nextEp.title, 0,
                            )
                        }.onSuccess { preloadCache.put(nextEp.guid, it) }
                    }
                }
            }
            // 跳片尾：剩余<=有效秒数自动下一集（短剧封顶防误跳，
            // 播完 ENDED 自动连播不受影响）
            val effectiveSkipOutro = ShortDrama.effectiveSkipOutroSec(
                computeShortDrama(durationSec), skipOutroSec, durationSec,
            )
            if (effectiveSkipOutro > 0 && durationSec > 0 && playingNow &&
                durationSec - positionSec <= effectiveSkipOutro &&
                currentEpisode in 0 until episodes.lastIndex) {
                playEpisode(currentEpisode + 1)
                delay(2000)
            }
        }
    }

    val playFocus = remember { FocusRequester() }
    // 菜单按钮稳定 ID 注册表（1.0.13 焦点恢复）：弹层/选集
    // 关闭回打开它的原按钮，不再一律落倍速钮
    val menuFocus = remember {
        mutableMapOf<String, FocusRequester>()
    }
    var lastMenuFocusId by remember { mutableStateOf("") }
    fun menuRequester(id: String): FocusRequester =
        menuFocus.getOrPut(id) { FocusRequester() }
    val seekFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    val errorFocus = remember { FocusRequester() }
    LaunchedEffect(error) {
        if (error.isNotEmpty()) {
            runCatching { errorFocus.requestFocus() }
        }
    }
    val anySheet = showEpisodes || showLines || showSpeed || showTracks || showSkip
    // 返回分层关闭：弹层/信息/底部菜单先关并恢复焦点，再返回退出
    BackHandler {
        when {
            scrubTargetSec != null -> scrubTargetSec = null
            showEpisodes -> showEpisodes = false
            showLines -> showLines = false
            showSpeed -> showSpeed = false
            showTracks -> showTracks = false
            showSkip -> showSkip = false
            showInfo -> showInfo = false
            error.isNotEmpty() -> {
                report()
                onBack()
            }
            controlsVisible -> {
                controlsVisible = false
                runCatching { rootFocus.requestFocus() }
            }
            else -> {
                report()
                onBack()
            }
        }
    }
    // 短剧集数浮层：进集/切集短暂显示集数与切集方式
    LaunchedEffect(shortDrama, currentEpisode) {
        if (shortDrama && currentEpisode >= 0 && episodes.isNotEmpty()) {
            episodeBanner = "短剧 · 第 ${currentEpisode + 1} 集 / " +
                "共 ${episodes.size} 集 · 上下键切集"
        }
    }
    LaunchedEffect(episodeBanner) {
        if (episodeBanner.isNotEmpty()) {
            delay(2500)
            episodeBanner = ""
        }
    }
    // 菜单焦点落点：菜单开回原菜单按钮（稳定 ID），无记录回
    // 倍速钮；菜单关落根节点（OK 暂停/菜单键/左右 scrub）
    LaunchedEffect(controlsVisible, anySheet) {
        if (anySheet) return@LaunchedEffect
        if (controlsVisible) {
            runCatching {
                val target = app.fnstream.mobile.core
                    .FocusRestorePolicy.pickRestore(
                        lastMenuFocusId,
                        menuFocus.keys.toList(),
                        fallbackId = "menu:speed",
                    )
                (target?.let { menuFocus[it] } ?: playFocus)
                    .requestFocus()
            }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
    }
    // 1.0.18 菜单自动隐藏与直播统一：6 秒到期收起，不以播放中
    // 为门（暂停/缓冲同样收起）；弹层开着/正在拉进度不隐藏，
    // 菜单内有按键重新计时，旧计时不误杀。
    LaunchedEffect(
        controlsVisible, anySheet, scrubTargetSec != null,
        controlsInteraction,
    ) {
        if (!controlsVisible || error.isNotEmpty()) {
            return@LaunchedEffect
        }
        val generation = controlsInteraction
        delay(6000)
        if (PlaybackMenuPolicy.shouldAutoHideControls(
                controlsVisible = controlsVisible,
                sheetOpen = anySheet,
                scrubbing = scrubTargetSec != null,
                scheduledGeneration = generation,
                currentGeneration = controlsInteraction,
            )
        ) {
            controlsVisible = false
            runCatching { rootFocus.requestFocus() }
        }
    }
    Box(
        Modifier.fillMaxSize()
            .background(
                if (shortDrama) Color(0xFF101014) else Color.Black
            )
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                // 长按 OK 倍速播放（播放设置长按倍速，默认 3 倍），松开恢复
                if ((event.key.nativeKeyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        event.key.nativeKeyCode == KeyEvent.KEYCODE_ENTER)
                ) {
                    if (event.type == KeyEventType.KeyUp && boostSpeed) {
                        boostSpeed = false
                        if (playEngine == PlayEngine.EXO) {
                            player.setPlaybackSpeed(speed)
                        } else {
                            nativeController.setSpeed(speed)
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (event.type == KeyEventType.KeyUp &&
                        scrubTargetSec != null && !anySheet
                    ) {
                        commitScrub()
                        return@onPreviewKeyEvent true
                    }
                    if (event.type == KeyEventType.KeyUp &&
                        !controlsVisible && !anySheet && error.isEmpty()
                    ) {
                        // 短按 OK 暂停/播放（长按倍速已在上面吞掉 KeyUp）
                        togglePlay()
                        return@onPreviewKeyEvent true
                    }
                    if (event.type == KeyEventType.KeyDown &&
                        event.nativeKeyEvent.repeatCount >= 3 &&
                        !controlsVisible && !anySheet
                    ) {
                        if (!boostSpeed) {
                            boostSpeed = true
                            val boost = PlaybackPrefs.longPressSpeed(context)
                            if (playEngine == PlayEngine.EXO) {
                                player.setPlaybackSpeed(boost)
                            } else {
                                nativeController.setSpeed(boost)
                            }
                            stallHint = "长按倍速 ${boost}x，松开恢复"
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                if (controlsVisible) controlsInteraction++
                when (event.key.nativeKeyCode) {
                    // 菜单键（含部分盒子映射 BUTTON_MODE）调出/关闭底部菜单
                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_BUTTON_MODE -> {
                        controlsVisible = !controlsVisible
                        if (!controlsVisible) {
                            runCatching { rootFocus.requestFocus() }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_INFO -> {
                        showInfo = !showInfo; true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        togglePlay(); true
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        scrubStep(1, 3); true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        scrubStep(-1, 3); true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if ((!controlsVisible || scrubTargetSec != null) &&
                            !anySheet
                        ) {
                            scrubStep(-1, event.nativeKeyEvent.repeatCount)
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if ((!controlsVisible || scrubTargetSec != null) &&
                            !anySheet
                        ) {
                            scrubStep(1, event.nativeKeyEvent.repeatCount)
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val delta =
                            if (event.key.nativeKeyCode ==
                                KeyEvent.KEYCODE_DPAD_DOWN
                            ) {
                                1
                            } else {
                                -1
                            }
                        if (!controlsVisible && !anySheet && shortDrama &&
                            episodes.size > 1 && currentEpisode >= 0
                        ) {
                            // 短剧习惯：下键下一集、上键上一集；
                            // 左右键仍是快退/快进，菜单键/OK 调菜单选集
                            val target = ShortDrama.episodeStepTarget(
                                currentEpisode, delta, episodes.size,
                            )
                            if (target >= 0) {
                                playEpisode(target)
                            } else {
                                episodeBanner = if (delta > 0) {
                                    "已经是最后一集（共 ${episodes.size} 集）"
                                } else {
                                    "已经是第一集"
                                }
                            }
                            true
                        } else if (!controlsVisible) {
                            // 1.0.18 与直播统一：上下键不调出菜单，
                            // 只有菜单键调出；吞掉防焦点乱跑
                            controlsVisible =
                                PlaybackMenuPolicy
                                    .controlsAfterDirection(controlsVisible)
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        // 菜单隐藏时 OK 暂停/播放由 KeyUp 处理；
                        // 菜单显示时 OK 激活聚焦按钮（不拦截）
                        !controlsVisible
                    }
                    else -> false
                }
            }
            .focusable()
    ) {
        if (playEngine == PlayEngine.EXO) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                        useController = false
                    }
                },
                update = { view ->
                    // 1.0.6 修切解码后画面绑旧播放器黑屏：始终重绑当前 player
                    if (view.player !== player) view.player = player
                    view.resizeMode = if (shortDrama) {
                        // 短剧竖屏在横屏居中完整显示，不裁切不拉伸
                        androidx.media3.ui.AspectRatioFrameLayout
                            .RESIZE_MODE_FIT
                    } else when (aspectMode) {
                        1 -> androidx.media3.ui.AspectRatioFrameLayout
                            .RESIZE_MODE_ZOOM
                        2 -> androidx.media3.ui.AspectRatioFrameLayout
                            .RESIZE_MODE_FILL
                        else -> androidx.media3.ui.AspectRatioFrameLayout
                            .RESIZE_MODE_FIT
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val ps = playSession
            if (ps != null && ps.streamUrl.isNotEmpty()) {
                androidx.compose.runtime.key(
                    nativeNonce, playEngine, ps.streamUrl,
                ) {
                    NativeEngineView(
                        engine = playEngine,
                        url = ps.streamUrl,
                        headers = app.fnstream.mobile.core.DevicePaths
                            .authHeaders(session, ps.streamUrl),
                        decodeMode = decodeMode,
                        startSec = nativeStartSec,
                        speed = speed,
                        controller = nativeController,
                        onBuffering = { buffering = it },
                        onPlaying = {
                            isPlaying = it
                            if (it) {
                                recordTtffOnce()
                                hasFirstFrame = true
                                markEnginePlayable()
                            } else {
                                report()
                            }
                        },
                        onError = { msg ->
                            buffering = false
                            if (!escalate(msg)) {
                                error = "$msg，换线与换引擎都试过了。可重试。"
                            }
                        },
                        onEnded = { playNextOnEnded() },
                        modifier = Modifier.fillMaxSize(),
                        forceFitPortrait = shortDrama,
                        onVideoSize = { w, h ->
                            videoWidth = w
                            videoHeight = h
                        },
                    )
                }
            }
        }
        if (loading || buffering) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (loading) "正在取播放地址…" else "缓冲中…",
                        color = TextMain,
                    )
                }
            }
        }

        if (stallHint.isNotEmpty() && error.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(top = 72.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    stallHint,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .background(
                            Color(0x99000000),
                            androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (episodeBanner.isNotEmpty() && error.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(top = 36.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    episodeBanner,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .background(
                            Color(0x99000000),
                            androidx.compose.foundation.shape
                                .RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (showInfo) {
            val videoFormat = player.currentTracks.groups
                .firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
                ?.let { group ->
                    (0 until group.length)
                        .firstOrNull { group.isTrackSelected(it) }
                        ?.let { group.getTrackFormat(it) }
                }
            val dropped = runCatching {
                player.videoDecoderCounters?.droppedBufferCount ?: 0
            }.getOrDefault(0)
            Box(
                Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.TopEnd,
            ) {
                Column(
                    Modifier
                        .background(
                            Color(0xCC141418),
                            androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        )
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "播放信息", color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text("标题：$currentTitle", color = TextMain, maxLines = 1)
                    Text("引擎：${engineName()}", color = TextMain)
                    Text(
                        "视频解码器：" + if (playEngine == PlayEngine.EXO) {
                            DecodeSelect.describe(decoderName)
                        } else {
                            nativeController.decoder.ifEmpty { "初始化中" }
                        },
                        color = TextMain,
                    )
                    if (audioDecoderName.isNotEmpty()) {
                        Text(
                            "音频解码器：${DecodeSelect.describe(audioDecoderName)}",
                            color = TextMain,
                        )
                    }
                    if (nativeController.audioInfo.isNotEmpty()) {
                        Text(nativeController.audioInfo, color = TextMain)
                    }
                    Text(
                        "分辨率：" + if (playEngine == PlayEngine.EXO) {
                            "${player.videoSize.width}×${player.videoSize.height}"
                        } else {
                            "${nativeController.videoWidth}×" +
                                "${nativeController.videoHeight}"
                        } +
                            (videoFormat?.frameRate?.takeIf { it > 0 }
                                ?.let { " · ${it.toInt()}fps" } ?: ""),
                        color = TextMain,
                    )
                    Text(
                        "编码：${videoFormat?.codecs ?: videoFormat?.sampleMimeType ?: "未知"}" +
                            (videoFormat?.bitrate?.takeIf { it > 0 }
                                ?.let { " · ${it / 1000}kbps" } ?: ""),
                        color = TextMain,
                    )
                    Text(
                        "进度：${formatTime(positionSec)} / ${formatTime(durationSec)}" +
                            " · 倍速 ${speed}x" +
                            if (playEngine == PlayEngine.EXO) {
                                " · 缓冲 ${player.bufferedPercentage}%"
                            } else {
                                ""
                            },
                        color = TextMain,
                    )
                    Text(
                        "网速（实测）：${infoSpeedText.ifEmpty { "测不到" }}" +
                            " · 丢帧 $dropped",
                        color = TextMain,
                    )
                    if (dvPathText.isNotEmpty()) {
                        Text(dvPathText, color = TextMain)
                    }
                    if (playEngine == PlayEngine.EXO && videoFormat != null) {
                        val vf = videoFormat
                        val kind = app.fnstream.mobile.core.HiFi.hdrKind(
                            vf.sampleMimeType, vf.codecs,
                            vf.colorInfo?.colorTransfer ?: 0,
                            vf.colorInfo?.colorSpace ?: 0,
                        )
                        Text(
                            "真实画质：" + app.fnstream.mobile.core.HiFi
                                .diagLine(
                                    currentTitle, vf.width, vf.height,
                                    vf.bitrate, vf.frameRate, kind,
                                    DecodeSelect.describe(decoderName),
                                    dropped,
                                ),
                            color = TextMain,
                        )
                        Text(
                            app.fnstream.mobile.core.HiFi.hdrOutputCheck(
                                kind, HiFiProbe.displayHdrTypes(context),
                                vf.colorInfo?.colorSpace ?: 0,
                                vf.colorInfo?.colorTransfer ?: 0,
                            ),
                            color = TextMain,
                        )
                        val af = player.currentTracks.groups
                            .firstOrNull {
                                it.type ==
                                    androidx.media3.common.C.TRACK_TYPE_AUDIO &&
                                    it.isSelected
                            }?.let { g ->
                                (0 until g.length).firstOrNull {
                                    g.isTrackSelected(it)
                                }?.let { g.getTrackFormat(it) }
                            }
                        if (af != null) {
                            Text(
                                app.fnstream.mobile.core.HiFi.audioPath(
                                    af.sampleMimeType, af.channelCount,
                                    HiFiProbe.audioEncodings(context),
                                    PlaybackPrefs.audioPref(context),
                                ),
                                color = TextMain,
                            )
                        }
                        val prof = app.fnstream.mobile.core.HiFi
                            .dvProfile(vf.codecs)
                        if (prof > 0) {
                            Text(
                                app.fnstream.mobile.core.HiFi
                                    .dvProfileVerdict(
                                        prof, true,
                                        DolbyVisionProbe
                                            .capability(context)
                                            .nativeDecoder,
                                    ),
                                color = TextMain,
                            )
                        }
                    }
                    Text(
                        "HLS 广告拦截：" +
                            if (PlaybackPrefs.hlsAdBlock(context)) {
                                "开 · " + app.fnstream.mobile.core
                                    .HlsAdStats.summary()
                            } else {
                                "关"
                            },
                        color = TextMain,
                    )
                    if (playEngine == PlayEngine.MPV) {
                        Text(
                            app.fnstream.mobile.core.MpvBackendPolicy
                                .versionSummary(
                                    nativeController.mpvVersion,
                                    nativeController.ffmpegVersion,
                                ),
                            color = TextMain,
                        )
                    }
                    Text(
                        "长按 OK 或菜单键关闭",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (error.isNotEmpty()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xB3141418))
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, color = TextMain)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("重试", onClick = {
                            scope.launch {
                                load(currentGuid, keepPosition = positionSec)
                            }
                        }, focusRequester = errorFocus)
                        if ((playSession?.lines?.size ?: 0) > 1) {
                            TvButton("换线路", onClick = { showLines = true })
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("按遥控返回键回上一页", color = TextSub)
                }
            }
        }

        scrubTargetSec?.let { target ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.background(Color(0xCC141418), androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .padding(horizontal = 28.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "${if (target >= positionSec) "▶▶" else "◀◀"} " +
                            "${formatTime(target)} / ${formatTime(durationSec)}",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                }
            }
        }
        if (controlsVisible && error.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0x80141418))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (shortDrama && currentEpisode >= 0 &&
                            episodes.isNotEmpty()
                        ) {
                            "$currentTitle · 短剧第 ${currentEpisode + 1}/" +
                                "${episodes.size} 集"
                        } else {
                            currentTitle
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.weight(1f))
                // 1.0.18 点播菜单与直播统一：底部黑条，进度条在
                // 菜单行上方，进度条时间保留、菜单不重复显时间
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xE6000000))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SeekBar(
                        positionSec = scrubTargetSec ?: positionSec,
                        durationSec = durationSec,
                        scrubbing = scrubTargetSec != null,
                        focusRequester = seekFocus,
                        onPreview = { scrubTargetSec = it },
                        onStep = { dir, repeat -> scrubStep(dir, repeat) },
                        onCommit = { commitScrub(it) },
                    )
                    // 菜单行（与直播同形态紧凑按钮）：选集/线路/倍速/
                    // 字幕/音轨/跳过片尾/引擎/解码/缩放/信息/上下集
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (episodes.isNotEmpty()) {
                            item {
                                LiveMenuButton(
                                    "选集",
                                    onClick = { showEpisodes = true },
                                    focusRequester = menuRequester("menu:episodes"),
                                    focusId = "menu:episodes",
                                    onFocused = { lastMenuFocusId = it },
                                )
                            }
                        }
                        if ((playSession?.lines?.size ?: 0) > 1) {
                            item {
                                LiveMenuButton(
                                    "线路",
                                    onClick = { showLines = true },
                                    focusRequester = menuRequester("menu:lines"),
                                    focusId = "menu:lines",
                                    onFocused = { lastMenuFocusId = it },
                                )
                            }
                        }
                        item {
                            LiveMenuButton(
                                "倍速 ${speed}x",
                                onClick = { showSpeed = true },
                                focusRequester = playFocus,
                                focusId = "menu:speed",
                                onFocused = {
                                    lastMenuFocusId = it
                                    menuFocus[it] = playFocus
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "字幕",
                                onClick = {
                                    trackFilter = 1; showTracks = true
                                },
                                focusRequester = menuRequester("menu:subtitle"),
                                focusId = "menu:subtitle",
                                onFocused = { lastMenuFocusId = it },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "音轨",
                                onClick = {
                                    trackFilter = 2; showTracks = true
                                },
                                focusRequester = menuRequester("menu:audio"),
                                focusId = "menu:audio",
                                onFocused = { lastMenuFocusId = it },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "跳过片尾",
                                onClick = { showSkip = true },
                                focusRequester = menuRequester("menu:skip"),
                                focusId = "menu:skip",
                                onFocused = { lastMenuFocusId = it },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "引擎 ${playEngine.label}",
                                onClick = {
                                    if (hasFirstFrame || isPlaying) {
                                        lastPlayableEngine = playEngine
                                    }
                                    playEngine = playEngine.next()
                                    triedEngines = setOf(playEngine)
                                    manualEngineSwitch = true
                                    stallHint =
                                        "已切换引擎：${playEngine.label}（失败自动切回）"
                                    scope.launch {
                                        load(
                                            currentGuid,
                                            keepPosition = positionSec,
                                        )
                                    }
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "解码 ${decodeMode.label}",
                                accent = decodeMode != DecodeMode.HARDWARE_FIRST,
                                onClick = {
                                    decodeMode = decodeMode.next()
                                    decodeDegraded = false
                                    DecodePrefs.save(context, decodeMode)
                                    engineReloadPending = true
                                    stallHint =
                                        "已切换解码模式：${decodeMode.label}"
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "缩放 ${PlaybackPrefs.scaleLabel(aspectMode)}",
                                onClick = {
                                    if (shortDrama) {
                                        stallHint =
                                            "短剧竖屏完整显示，缩放不生效"
                                        return@LiveMenuButton
                                    }
                                    aspectMode = (aspectMode + 1) % 3
                                    PlaybackPrefs.saveScaleMode(
                                        context, aspectMode,
                                    )
                                    if (playEngine != PlayEngine.EXO) {
                                        stallHint =
                                            "缩放已保存，MPV 重进播放生效"
                                    }
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "信息",
                                accent = showInfo,
                                onClick = { showInfo = !showInfo },
                            )
                        }
                        if (currentEpisode > 0) {
                            item {
                                LiveMenuButton("上一集", onClick = {
                                    playEpisode(currentEpisode - 1)
                                })
                            }
                        }
                        if (currentEpisode in 0 until episodes.lastIndex) {
                            item {
                                LiveMenuButton("下一集", onClick = {
                                    playEpisode(currentEpisode + 1)
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEpisodes) {
        TvSheet(title = "选集", onDismiss = { showEpisodes = false }) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
            LazyColumn(Modifier.height(420.dp)) {
                itemsIndexed(episodes) { index, ep ->
                    TvRow(
                        text = ep.title.ifEmpty { "第${index + 1}集" },
                        selected = index == currentEpisode,
                        onClick = {
                            showEpisodes = false
                            playEpisode(index)
                        },
                        focusRequester = if (index == currentEpisode.coerceAtLeast(0)) {
                            firstFocus
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }

    if (showLines) {
        val lines: List<LineChoice> = playSession?.lines.orEmpty()
        TvSheet(title = "切换线路", onDismiss = { showLines = false }) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
            LazyColumn(Modifier.height(360.dp)) {
                itemsIndexed(lines) { index, line ->
                    TvRow(
                        text = line.label,
                        onClick = {
                            showLines = false
                            error = ""
                            autoLineAttempt = 0
                            triedEngines = emptySet()
                            manifestRetried = false
                            val pos = positionSec
                            scope.launch {
                                load(currentGuid, line.bitrate, keepPosition = pos)
                            }
                        },
                        focusRequester = if (index == 0) firstFocus else null,
                    )
                }
            }
        }
    }

    if (showSpeed) {
        TvSheet(title = "倍速", onDismiss = { showSpeed = false }) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
            Column {
                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { value ->
                    TvRow(
                        text = "${value}x",
                        selected = value == speed,
                        onClick = {
                            speed = value
                            PlaybackPrefs.savePlaySpeed(context, value)
                            if (playEngine == PlayEngine.EXO) {
                                player.setPlaybackSpeed(value)
                            } else {
                                nativeController.setSpeed(value)
                            }
                            showSpeed = false
                        },
                        focusRequester = if (value == speed) firstFocus else null,
                    )
                }
            }
        }
    }

    if (showTracks) {
        TvSheet(
            title = if (trackFilter == 2) "音轨" else "字幕",
            onDismiss = { showTracks = false },
        ) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
            val groups = if (playEngine == PlayEngine.EXO) {
                player.currentTracks.groups
            } else {
                emptyList()
            }
            // 原生引擎轨道（1.0.13）：MPV track-list/IJK getTrackInfo
            if (playEngine != PlayEngine.EXO) {
                LaunchedEffect(Unit) { nativeController.refreshTracks() }
            }
            val nativeKind = if (trackFilter == 2) {
                app.fnstream.mobile.core.NativeTrackKind.AUDIO
            } else {
                app.fnstream.mobile.core.NativeTrackKind.SUBTITLE
            }
            val nativeTracks = if (playEngine == PlayEngine.EXO) {
                emptyList()
            } else {
                app.fnstream.mobile.core.NativeTracks.filter(
                    nativeController.tracks, nativeKind,
                )
            }
            var any = nativeTracks.isNotEmpty()
            var firstRow = true
            Column {
                if (trackFilter != 2) {
                    TvRow(
                        text = "关闭字幕",
                        onClick = {
                            if (playEngine == PlayEngine.EXO) {
                                player.trackSelectionParameters =
                                    player.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                            } else {
                                nativeController.selectTrack(nativeKind, -1)
                            }
                            showTracks = false
                        },
                        focusRequester = firstFocus,
                    )
                    firstRow = false
                }
                nativeTracks.forEach { track ->
                    val isFirst = firstRow
                    firstRow = false
                    TvRow(
                        text = track.displayLabel(),
                        selected = track.selected,
                        onClick = {
                            nativeController.selectTrack(
                                nativeKind, track.id,
                            )
                            stallHint = "已切换" + track.displayLabel()
                            showTracks = false
                        },
                        focusRequester = if (isFirst) firstFocus else null,
                    )
                }
                groups.forEach { group ->
                    val type = group.type
                    if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_TEXT) {
                        return@forEach
                    }
                    if (trackFilter == 1 && type != C.TRACK_TYPE_TEXT) return@forEach
                    if (trackFilter == 2 && type != C.TRACK_TYPE_AUDIO) return@forEach
                    for (i in 0 until group.length) {
                        if (!group.isTrackSupported(i)) continue
                        any = true
                        val fmt = group.getTrackFormat(i)
                        val label = (if (type == C.TRACK_TYPE_AUDIO) "音轨 · " else "字幕 · ") +
                            (fmt.label ?: fmt.language ?: "轨道${i + 1}")
                        val isFirst = firstRow
                        firstRow = false
                        TvRow(
                            text = label,
                            selected = group.isTrackSelected(i),
                            onClick = {
                                player.trackSelectionParameters =
                                    player.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(type, false)
                                        .setOverrideForType(
                                            TrackSelectionOverride(
                                                group.mediaTrackGroup, i,
                                            )
                                        )
                                        .build()
                                showTracks = false
                            },
                            focusRequester = if (isFirst) firstFocus else null,
                        )
                    }
                }
                if (!any) {
                    Text(
                        if (playEngine != PlayEngine.EXO) {
                            "${playEngine.label} 未列出可选" +
                                if (trackFilter == 2) {
                                    "音轨（流未就绪或该流无多音轨）"
                                } else {
                                    "字幕（流未就绪或该流无字幕轨）"
                                }
                        } else if (trackFilter == 2) {
                            "当前线路没有可选音轨"
                        } else {
                            "当前线路没有可选字幕"
                        },
                        color = TextSub,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }

    if (showSkip) {
        TvSheet(title = "跳片头 / 片尾", onDismiss = { showSkip = false }) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (shortDrama) {
                    Text(
                        "短剧：跳片头/片尾按集长封顶防误跳，" +
                            "播完自动连播下一集，上下键切集",
                        color = Accent,
                    )
                }
                Text("片头跳过 ${skipIntroSec} 秒（起播自动跳）", color = TextMain)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(0, 30, 60, 90, 120).forEach { v ->
                        TvButton(
                            "${v}s",
                            selected = v == skipIntroSec,
                            onClick = {
                                skipIntroSec = v
                                playerPrefs.edit().putInt("skip_intro", v).apply()
                            },
                            focusRequester = if (v == skipIntroSec) firstFocus else null,
                        )
                    }
                }
                Text("片尾剩余 ${skipOutroSec} 秒自动下一集", color = TextMain)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(0, 30, 60, 90, 120).forEach { v ->
                        TvButton(
                            "${v}s",
                            selected = v == skipOutroSec,
                            onClick = {
                                skipOutroSec = v
                                playerPrefs.edit().putInt("skip_outro", v).apply()
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 可拉动进度条（1.0.7，1.0.18 与直播进度行统一）：
 * 时间—进度条—总时长同一行（直播同形态），进度条在菜单行
 * 上方，时间只在此处保留、菜单不重复。遥控聚焦后左右拉动
 * 预览、OK 落点；触摸/鼠标可拖动或点按定位，松手落点。
 */
@Composable
private fun SeekBar(
    positionSec: Double,
    durationSec: Double,
    scrubbing: Boolean,
    focusRequester: FocusRequester,
    onPreview: (Double) -> Unit,
    onStep: (Int, Int) -> Unit,
    onCommit: (Double) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val latestPosition by androidx.compose.runtime.rememberUpdatedState(positionSec)
    val fraction = SeekScrub.secToFraction(positionSec, durationSec)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            formatTime(positionSec),
            color = if (scrubbing || focused) Accent else Color.White,
            style = MaterialTheme.typography.bodyMedium,
        )
        Box(
            Modifier.weight(1f)
                .height(if (focused || scrubbing) 22.dp else 14.dp)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        return@onPreviewKeyEvent false
                    }
                    when (event.key.nativeKeyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            onStep(-1, event.nativeKeyEvent.repeatCount); true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            onStep(1, event.nativeKeyEvent.repeatCount); true
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            onCommit(positionSec); true
                        }
                        else -> false
                    }
                }
                .onFocusChanged { focused = it.isFocused }
                .focusable()
                .pointerInput(durationSec) {
                    if (durationSec > 0) {
                        detectTapGestures { offset ->
                            onCommit(SeekScrub.fractionToSec(
                                offset.x / size.width, durationSec))
                        }
                    }
                }
                .pointerInput(durationSec) {
                    if (durationSec > 0) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                onPreview(SeekScrub.fractionToSec(
                                    offset.x / size.width, durationSec))
                            },
                            onDragEnd = { onCommit(latestPosition) },
                            onDragCancel = { onCommit(latestPosition) },
                        ) { change, _ ->
                            change.consume()
                            onPreview(SeekScrub.fractionToSec(
                                change.position.x / size.width, durationSec))
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .height(if (focused || scrubbing) 8.dp else 3.dp)
                    .background(Color(0x66FFFFFF),
                        androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
            )
            Box(
                Modifier.fillMaxWidth(fraction.coerceAtLeast(0.001f))
                    .height(if (focused || scrubbing) 8.dp else 3.dp)
                    .background(
                        if (focused || scrubbing) Accent else Color.White,
                        androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
            )
            // 拖动手柄：按比例定位
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.fillMaxWidth(fraction.coerceIn(0f, 0.98f)))
                Box(
                    Modifier.width(if (focused || scrubbing) 18.dp else 12.dp)
                        .height(if (focused || scrubbing) 18.dp else 12.dp)
                        .background(
                            if (focused || scrubbing) Accent else Color.White,
                            androidx.compose.foundation.shape.CircleShape,
                        )
                )
            }
        }
        Text(
            formatTime(durationSec),
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

