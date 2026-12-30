package app.fnstream.mobile.ui

import android.net.TrafficStats
import android.os.Process
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.core.NetSpeed
import app.fnstream.mobile.core.Session
import kotlinx.coroutines.delay

/**
 * 1.0.6 预览无缝转全屏交接：预览播放器+取流结果+进度交给全屏页
 * 复用同一 ExoPlayer，不重新取流不重新缓冲；返回详情再交回预览。
 * 只持有当前一条，guid 不符即释放旧的。
 */
object PreviewHandoff {
    var guid: String = ""
    var player: ExoPlayer? = null
    var session: app.fnstream.mobile.core.PlaySession? = null
    fun store(
        g: String, p: ExoPlayer,
        s: app.fnstream.mobile.core.PlaySession?,
    ) {
        if (player != null && player !== p) {
            runCatching { player?.release() }
        }
        guid = g; player = p; session = s
    }
    fun peek(g: String): Triple<ExoPlayer, app.fnstream.mobile.core.PlaySession?, Double>? {
        val p = player ?: return null
        if (guid != g) return null
        return Triple(p, session, p.currentPosition / 1000.0)
    }
    fun clear(p: ExoPlayer) {
        if (player === p) { player = null; session = null; guid = "" }
    }
}

/**
 * 详情左上预览窗（参考 webhtv 形态自研）：可直达播放的条目自动
 * 静音低清预览（限 854x480），右下角显示实测网速
 * （TrafficStats 本应用接收字节差，测不到就不显示，不造假）；
 * 无直达流（线路文件夹等）或预览失败时显示海报+播放按钮并明说。
 * 点预览窗进全屏播放。不上报观看进度。
 */
@Composable
fun DetailPreview(
    session: Session,
    api: FnApi,
    item: MediaItem,
    canPreview: Boolean,
    onPlayFull: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var state by remember(item.guid) {
        mutableStateOf(if (canPreview) "loading" else "poster")
    }
    var speedText by remember(item.guid) { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var decoderName by remember(item.guid) { mutableStateOf("") }
    var handedOff by remember(item.guid) { mutableStateOf(false) }
    var previewSession by remember(item.guid) {
        mutableStateOf<app.fnstream.mobile.core.PlaySession?>(null)
    }
    val decodeMode = remember { DecodePrefs.load(context) }
    val player = remember(item.guid) {
        // 返回详情时取回交接的同一播放器（缓冲/进度还在）
        PreviewHandoff.peek(item.guid)?.first?.also {
            previewSession = PreviewHandoff.session
            it.volume = 0f
            it.trackSelectionParameters =
                it.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(854, 480).build()
            if (!it.isPlaying) it.play()
        } ?: run {
        val dataSourceFactory = OkHttpDataSource.Factory(
            api.playerClient(session)
        ).setUserAgent(FnApi.USER_AGENT)
        // 预览与点播/直播同路：按设置解码模式（硬解优先等）
        ExoPlayer.Builder(context, decodeRenderersFactory(context, decodeMode))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                volume = 0f // 静音预览
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(854, 480) // 低清预览省带宽
                    .build()
            }
        }
    }

    DisposableEffect(item.guid) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) state = "playing"
            }

            override fun onPlayerError(e: PlaybackException) {
                state = "failed"
                Diag.log("preview", "详情预览失败 ${e.errorCodeName}，回退海报")
            }
        }
        val analytics = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderNameInit: String,
                initializationDurationMs: Long,
            ) {
                decoderName = decoderNameInit
            }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        onDispose {
            player.removeListener(listener)
            player.removeAnalyticsListener(analytics)
            if (!handedOff) {
                PreviewHandoff.clear(player)
                player.release()
            }
        }
    }

    LaunchedEffect(item.guid, canPreview) {
        if (!canPreview) {
            state = "poster"
            return@LaunchedEffect
        }
        if (previewSession != null &&
            player.currentMediaItem != null
        ) {
            // 交回的播放器已在播同一线路，不重新取流
            state = "playing"
            return@LaunchedEffect
        }
        state = "loading"
        try {
            val ps = api.playSession(session, item.guid, item.displayTitle)
            previewSession = ps
            val builder = ExoMediaItem.Builder().setUri(ps.streamUrl)
            if (ps.wrapper.equals("HLS", true) ||
                ps.streamUrl.contains(".m3u8") ||
                ps.streamUrl.contains("preset")
            ) {
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            val startSec = if (ps.resumeSec > 5 &&
                (ps.durationSec <= 0 || ps.resumeSec < ps.durationSec - 15)
            ) {
                ps.resumeSec
            } else {
                0.0
            }
            player.setMediaItem(builder.build(), (startSec * 1000).toLong())
            player.prepare()
            player.play()
        } catch (e: Exception) {
            state = "failed"
            Diag.log("preview", "详情预览取流失败，回退海报")
        }
    }

    // 实测网速：本应用 UID 接收字节差 / 时间差
    LaunchedEffect(item.guid, state) {
        if (state == "poster" || state == "failed") {
            speedText = ""
            return@LaunchedEffect
        }
        var prevBytes = TrafficStats.getUidRxBytes(Process.myUid())
        var prevTime = System.currentTimeMillis()
        while (true) {
            delay(1000)
            val nowBytes = TrafficStats.getUidRxBytes(Process.myUid())
            val nowTime = System.currentTimeMillis()
            val bps = NetSpeed.bytesPerSecond(
                prevBytes, nowBytes, nowTime - prevTime,
            )
            speedText = NetSpeed.format(bps)
            prevBytes = nowBytes
            prevTime = nowTime
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(16f / 9f)
            .scale(if (focused) 1.02f else 1f)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black)
            .border(
                if (focused) 4.dp else 2.dp,
                if (focused) Color.White else Color(0x99FFFFFF),
                RoundedCornerShape(8.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable {
                if (state == "playing" || state == "loading") {
                    handedOff = true
                    PreviewHandoff.store(item.guid, player, previewSession)
                }
                onPlayFull()
            },
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            "loading", "playing" -> {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                if (state == "loading") {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White)
                        Spacer(Modifier.height(10.dp))
                        Text("正在加载预览…", color = Color.White)
                    }
                }
            }
            else -> {
                // 海报回退：海报链组件始终挂载，居中竖版
                Box(Modifier.width(110.dp)) { Poster(item, widthDp = 110) }
                Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (state == "failed") {
                            "预览播放失败，点此全屏播放"
                        } else {
                            "当前条目需先选线路/选集，无直达预览，点此播放"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .background(
                                Color(0x99000000),
                                RoundedCornerShape(8.dp),
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        // 左上「预览」标记 + 右下实测网速（测不到不显示）
        Text(
            "预览 · 静音",
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .background(Color(0x99000000), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        if (decoderName.isNotEmpty() && state == "playing") {
            Text(
                DecodeSelect.describe(decoderName),
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .background(Color(0x99000000), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        if (speedText.isNotEmpty()) {
            Text(
                speedText,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .background(Color(0x99000000), RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
