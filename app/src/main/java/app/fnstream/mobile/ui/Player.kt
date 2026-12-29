package app.fnstream.mobile.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import android.view.KeyEvent
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.Slider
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
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.LineChoice
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.core.PlaySession
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.TimedCache
import kotlinx.coroutines.delay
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
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentGuid by remember { mutableStateOf(itemGuid) }
    var currentTitle by remember { mutableStateOf(title) }
    var currentEpisode by remember { mutableIntStateOf(episodeIndex) }
    var playSession by remember { mutableStateOf<PlaySession?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var positionSec by remember { mutableDoubleStateOf(0.0) }
    var durationSec by remember { mutableDoubleStateOf(0.0) }
    var speed by remember { mutableStateOf(1.0f) }
    var showEpisodes by remember { mutableStateOf(false) }
    var showLines by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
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
    var playEngine by remember { mutableStateOf(EnginePrefs.load(context)) }
    val nativeController = remember { NativeController() }
    var nativeNonce by remember { mutableIntStateOf(0) }
    var nativeStartSec by remember { mutableStateOf(0.0) }
    var decodeDegraded by remember { mutableStateOf(false) }
    var decoderName by remember { mutableStateOf("") }
    var audioDecoderName by remember { mutableStateOf("") }
    var engineReloadPending by remember { mutableStateOf(false) }
    var loadStartedAt by remember { mutableStateOf(0L) }
    var hasFirstFrame by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var aspectMode by remember {
        mutableIntStateOf(PlaybackPrefs.scaleMode(context))
    }
    var boostSpeed by remember { mutableStateOf(false) }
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

    val player = remember(decodeMode, safeMode) {
        val dataSourceFactory = OkHttpDataSource.Factory(
            api.playerClient(session)
        ).setUserAgent(PlaybackPrefs.userAgent(context))
        ExoPlayer.Builder(
            context,
            decodeRenderersFactory(context, decodeMode),
        )
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                if (safeMode) {
                    trackSelectionParameters =
                        trackSelectionParameters.buildUpon()
                            .setMaxVideoSize(1280, 720)
                            .build()
                }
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
            scope.launch {
                api.reportProgress(
                    session, ps.itemGuid, ps.mediaGuid, ps.videoGuid, pos, dur
                )
            }
        }
    }

    suspend fun load(guid: String, bitrate: Long = 0, keepPosition: Double = -1.0) {
        loadStartedAt = System.currentTimeMillis()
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
            playSession = ps
            currentGuid = guid
            if (ps.title.isNotEmpty()) currentTitle = ps.title
            val startSec = when {
                keepPosition >= 0 -> keepPosition
                ps.resumeSec > 5 && (ps.durationSec <= 0 ||
                    ps.resumeSec < ps.durationSec - 15) -> ps.resumeSec
                else -> 0.0
            }
            val builder = ExoMediaItem.Builder().setUri(ps.streamUrl)
            if (ps.wrapper.equals("HLS", true) ||
                ps.streamUrl.contains(".m3u8") ||
                ps.streamUrl.contains("preset")
            ) {
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            val effectiveStart = if (startSec < skipIntroSec) {
                skipIntroSec.toDouble()
            } else startSec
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
        } catch (e: ApiException) {
            error = e.userMessage()
            Diag.log("player", "取流失败 ${e.userMessage()}")
        } catch (e: Exception) {
            error = "播放失败：${e.message}"
        } finally {
            loading = false
        }
    }

    /**
     * 失败升级链：先换线（逐条），再换引擎（安全模式→软件解码），
     * 都不行才报错。返回是否已安排重试。
     */
    fun escalate(reason: String): Boolean {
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
        if (decodeMode == DecodeMode.HARDWARE_FIRST && !decodeDegraded) {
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

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) hasFirstFrame = true
                if (state == Player.STATE_ENDED) {
                    report()
                    val next = currentEpisode + 1
                    if (next in episodes.indices) {
                        currentEpisode = next
                        val ep = episodes[next]
                        currentTitle = ep.title.ifEmpty { "第${next + 1}集" }
                        scope.launch { load(ep.guid) }
                    }
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                buffering = false
                Diag.log("player", "ExoPlayer 错误 ${e.errorCodeName}")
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
            player.release()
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
    LaunchedEffect(Unit) { load(itemGuid) }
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
            // 跳片尾：剩余<=设置秒数自动下一集
            if (skipOutroSec > 0 && durationSec > 0 && playingNow &&
                durationSec - positionSec <= skipOutroSec &&
                currentEpisode in 0 until episodes.lastIndex) {
                val idx = currentEpisode + 1
                currentEpisode = idx
                val ep = episodes[idx]
                currentTitle = ep.title.ifEmpty { "第${idx + 1}集" }
                scope.launch { load(ep.guid) }
                delay(2000)
            }
        }
    }

    val playFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    val anySheet = showEpisodes || showLines || showSpeed || showTracks || showSkip
    // 返回分层关闭：弹层/信息/底部菜单先关并恢复焦点，再返回退出
    BackHandler {
        when {
            showEpisodes -> showEpisodes = false
            showLines -> showLines = false
            showSpeed -> showSpeed = false
            showTracks -> showTracks = false
            showSkip -> showSkip = false
            showInfo -> showInfo = false
            controlsVisible -> {
                controlsVisible = false
                runCatching { rootFocus.requestFocus() }
            }
            else -> onBack()
        }
    }
    // 弹层关闭焦点恢复到播放按钮；控制显隐与自动隐藏
    LaunchedEffect(controlsVisible, anySheet, isPlaying) {
        if (anySheet) return@LaunchedEffect
        if (controlsVisible) {
            runCatching { playFocus.requestFocus() }
            if (isPlaying && error.isEmpty()) {
                delay(6000)
                controlsVisible = false
            }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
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
                        if (playEngine == PlayEngine.EXO) {
                            if (player.isPlaying) player.pause() else player.play()
                        } else if (isPlaying) {
                            nativeController.pause()
                        } else {
                            nativeController.play()
                        }
                        controlsVisible = true; true
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (playEngine == PlayEngine.EXO) {
                            player.seekTo(player.currentPosition + 30_000)
                        } else {
                            nativeController.seekToSec(positionSec + 30)
                        }
                        controlsVisible = true; true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (playEngine == PlayEngine.EXO) {
                            player.seekTo(
                                (player.currentPosition - 30_000)
                                    .coerceAtLeast(0)
                            )
                        } else {
                            nativeController.seekToSec(
                                (positionSec - 30).coerceAtLeast(0.0)
                            )
                        }
                        controlsVisible = true; true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!controlsVisible) {
                            if (playEngine == PlayEngine.EXO) {
                                player.seekTo(
                                    (player.currentPosition - 10_000)
                                        .coerceAtLeast(0)
                                )
                            } else {
                                nativeController.seekToSec(
                                    (positionSec - 10).coerceAtLeast(0.0)
                                )
                            }
                            controlsVisible = true; true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!controlsVisible) {
                            if (playEngine == PlayEngine.EXO) {
                                player.seekTo(player.currentPosition + 10_000)
                            } else {
                                nativeController.seekToSec(positionSec + 10)
                            }
                            controlsVisible = true; true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (!controlsVisible) {
                            controlsVisible = true; true
                        } else {
                            false
                        }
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
                    view.resizeMode = when (aspectMode) {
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
                        onBuffering = {
                            buffering = it
                            if (!it) hasFirstFrame = true
                        },
                        onPlaying = {
                            isPlaying = it
                            if (!it) report()
                        },
                        onError = { msg ->
                            buffering = false
                            if (!escalate(msg)) {
                                error = "$msg，换线与换引擎都试过了。可重试。"
                            }
                        },
                        onEnded = {
                            report()
                            val next = currentEpisode + 1
                            if (next in episodes.indices) {
                                currentEpisode = next
                                val ep = episodes[next]
                                currentTitle =
                                    ep.title.ifEmpty { "第${next + 1}集" }
                                scope.launch { load(ep.guid) }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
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
                            Color(0xCC14202E),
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
                    .background(Color(0xB314202E))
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
                        })
                        if ((playSession?.lines?.size ?: 0) > 1) {
                            TvButton("换线路", onClick = { showLines = true })
                        }
                        TvButton("返回", onClick = onBack)
                    }
                }
            }
        }

        if (controlsVisible && error.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0x8014202E))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvButton("返回", onClick = { report(); onBack() })
                    Spacer(Modifier.width(12.dp))
                    Text(
                        currentTitle,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.weight(1f))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0x8014202E))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TvButton(
                            if (isPlaying) "暂停" else "播放",
                            onClick = {
                                if (playEngine == PlayEngine.EXO) {
                                    if (player.isPlaying) {
                                        player.pause()
                                    } else {
                                        player.play()
                                    }
                                } else if (isPlaying) {
                                    nativeController.pause()
                                } else {
                                    nativeController.play()
                                }
                            },
                            focusRequester = playFocus,
                        )
                        Text(
                            "${formatTime(positionSec)} / ${formatTime(durationSec)}",
                            color = Color.White,
                        )
                        Spacer(Modifier.weight(1f))
                        if (currentEpisode > 0) {
                            TvButton("上一集", onClick = {
                                report()
                                val idx = currentEpisode - 1
                                currentEpisode = idx
                                val ep = episodes[idx]
                                currentTitle = ep.title.ifEmpty { "第${idx + 1}集" }
                                scope.launch { load(ep.guid) }
                            })
                        }
                        if (currentEpisode in 0 until episodes.lastIndex) {
                            TvButton("下一集", onClick = {
                                report()
                                val idx = currentEpisode + 1
                                currentEpisode = idx
                                val ep = episodes[idx]
                                currentTitle = ep.title.ifEmpty { "第${idx + 1}集" }
                                scope.launch { load(ep.guid) }
                            })
                        }
                    }
                    // 进度条区菜单（遥控左右可达）：选集/线路/倍速/字幕/音轨/跳过片尾/全屏
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (episodes.isNotEmpty()) {
                            item {
                                TvButton("选集", onClick = { showEpisodes = true })
                            }
                        }
                        if ((playSession?.lines?.size ?: 0) > 1) {
                            item {
                                TvButton("线路", onClick = { showLines = true })
                            }
                        }
                        item {
                            TvButton(
                                "倍速 ${speed}x",
                                onClick = { showSpeed = true },
                            )
                        }
                        item {
                            TvButton("字幕", onClick = {
                                trackFilter = 1; showTracks = true
                            })
                        }
                        item {
                            TvButton("音轨", onClick = {
                                trackFilter = 2; showTracks = true
                            })
                        }
                        item {
                            TvButton("跳过片尾", onClick = { showSkip = true })
                        }
                        item {
                            TvButton(
                                "引擎 ${playEngine.label}",
                                onClick = {
                                    playEngine = playEngine.next()
                                    EnginePrefs.save(context, playEngine)
                                    stallHint =
                                        "已切换引擎：${playEngine.label}"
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
                            TvButton(
                                "解码 ${decodeMode.label}",
                                selected = decodeMode != DecodeMode.HARDWARE_FIRST,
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
                            TvButton(
                                "安全模式",
                                selected = safeMode,
                                onClick = {
                                    safeMode = !safeMode
                                    playerPrefs.edit()
                                        .putBoolean("safe_mode", safeMode)
                                        .apply()
                                    engineReloadPending = true
                                    stallHint = if (safeMode) {
                                        "已开启安全模式（限 720p）"
                                    } else {
                                        "已关闭安全模式"
                                    }
                                },
                            )
                        }
                        item {
                            TvButton(
                                "缩放 ${PlaybackPrefs.scaleLabel(aspectMode)}",
                                onClick = {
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
                            TvButton(
                                "信息",
                                selected = showInfo,
                                onClick = { showInfo = !showInfo },
                            )
                        }
                        item {
                            TvButton(
                                if (isFullscreen) "退出全屏" else "全屏",
                                onClick = { setFullscreen(!isFullscreen) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Slider(
                        value = if (durationSec > 0)
                            (positionSec / durationSec).toFloat().coerceIn(0f, 1f)
                        else 0f,
                        onValueChange = { fraction ->
                            if (durationSec > 0) {
                                val target = fraction * durationSec
                                positionSec = target
                                if (playEngine == PlayEngine.EXO) {
                                    player.seekTo((target * 1000).toLong())
                                } else {
                                    nativeController.seekToSec(target)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                            report()
                            currentEpisode = index
                            currentTitle = ep.title.ifEmpty { "第${index + 1}集" }
                            scope.launch { load(ep.guid) }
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
            var any = false
            var firstRow = true
            Column {
                if (trackFilter != 2) {
                    TvRow(
                        text = "关闭字幕",
                        onClick = {
                            player.trackSelectionParameters =
                                player.trackSelectionParameters.buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                    .build()
                            showTracks = false
                        },
                        focusRequester = firstFocus,
                    )
                    firstRow = false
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
                            "${playEngine.label} 引擎暂不支持在此切换轨道，切回 EXO 可选轨"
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
