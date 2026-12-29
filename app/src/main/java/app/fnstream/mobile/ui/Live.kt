package app.fnstream.mobile.ui

import android.app.Activity
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.EpgData
import app.fnstream.mobile.core.EpgParser
import app.fnstream.mobile.core.DirectSub
import app.fnstream.mobile.core.DirectSubCodec
import app.fnstream.mobile.core.DirectSubKind
import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.SessionStore
import app.fnstream.mobile.core.VodSubProbe
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 拉取订阅文本（直播/点播共用）：只回文本，地址不记日志；
 * 限 8MB 防大文件撑爆，失败抛异常由界面明示。
 */
/** 流式读并在超限时提前 abort，不整包进内存再判大小（批次A第5项）。 */
private fun readLimited(
    stream: java.io.InputStream,
    maxBytes: Int,
    label: String,
): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) {
            throw IllegalStateException(
                "$label 文件过大（超过 ${maxBytes / 1024 / 1024}MB）"
            )
        }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

internal suspend fun fetchSubscriptionText(url: String): String =
    withContext(Dispatchers.IO) {
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "fnStream-TV/1.0.0")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IllegalStateException("空响应")
            val bytes = body.byteStream().use {
                readLimited(it, 8 * 1024 * 1024, "订阅")
            }
            String(bytes, Charsets.UTF_8)
        }
    }

/**
 * 拉取 XMLTV EPG（支持 .gz），限 24MB；地址不记日志。
 * 缓存 6 小时，同一订阅多频道共用一份解析结果。
 */
internal suspend fun fetchEpgText(url: String): String =
    withContext(Dispatchers.IO) {
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "fnStream-TV/1.0.0")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IllegalStateException("空响应")
            val raw = body.byteStream()
            val stream = if (url.contains(".gz", true) ||
                resp.header("Content-Encoding")?.contains("gzip", true) == true
            ) {
                java.util.zip.GZIPInputStream(raw)
            } else {
                raw
            }
            val bytes = stream.use {
                readLimited(it, 24 * 1024 * 1024, "EPG")
            }
            String(bytes, Charsets.UTF_8)
        }
    }

internal object EpgCache {
    // 批次A第5/6项：最多 4 份 EPG、TTL 6 小时，解析移出主线程
    private val cache = app.fnstream.mobile.core.TimedCache<String, EpgData>(
        maxEntries = 4, ttlMs = 6 * 60 * 60 * 1000L,
    )

    suspend fun load(url: String): EpgData {
        cache.get(url)?.let { return it }
        val text = fetchEpgText(url)
        val data = withContext(Dispatchers.Default) {
            EpgParser.parse(text)
        }
        cache.put(url, data)
        Diag.log(
            "epg",
            "EPG 解析完成，频道 ${data.byChannelId.size} 个",
        )
        return data
    }
}

/** 一条直播订阅的拉取结果（频道+状态文案，顺序与订阅清单一致）。 */
internal data class LiveSubResult(
    val sub: DirectSub,
    val channels: List<IptvChannel>,
    val status: String,
)

/**
 * 并行拉取启用的直播订阅（批次A第5项）：并发上限 4、单条失败不拖全部，
 * 解析在 Default 线程；合并结果缓存 8 分钟，force 时绕过（手动刷新）。
 * 首页直达与直播页共用同一份缓存。
 */
internal object LiveChannelCache {
    private val cache = app.fnstream.mobile.core.TimedCache<
        String, List<LiveSubResult>>(maxEntries = 2, ttlMs = 8 * 60_000L)

    suspend fun load(
        store: SessionStore,
        force: Boolean = false,
    ): List<LiveSubResult> {
        val liveSubs = store.loadDirectSubs().filter {
            it.enabled && it.kind == DirectSubKind.LIVE
        }
        if (liveSubs.isEmpty()) return emptyList()
        val key = liveSubs.joinToString("|") { it.id + "@" + it.url }
        if (!force) cache.get(key)?.let { return it }
        val gate = Semaphore(4)
        val results = coroutineScope {
            liveSubs.map { sub ->
                async {
                    gate.withPermit {
                        try {
                            val text = fetchSubscriptionText(sub.url)
                            val parsed = withContext(Dispatchers.Default) {
                                IptvParser.parse(text)
                            }
                            LiveSubResult(
                                sub, parsed,
                                if (parsed.isEmpty()) {
                                    "拉取成功但解析出 0 个频道"
                                } else {
                                    "${parsed.size} 个频道"
                                },
                            )
                        } catch (e: Exception) {
                            LiveSubResult(
                                sub, emptyList(),
                                "拉取失败：${e.message}",
                            )
                        }
                    }
                }
            }.awaitAll()
        }
        cache.put(key, results)
        return results
    }
}

/**
 * 合并启用的直播直接订阅频道（首页进直播直达播放用）。
 * 无订阅/全失败返回空表，由调用方去直播页添加，不造假频道。
 */
internal suspend fun loadMergedLiveChannels(
    store: SessionStore,
): List<IptvChannel> {
    val results = LiveChannelCache.load(store)
    return DirectSubCodec.mergeLiveChannels(
        results.map { it.sub to it.channels }
    )
}

/** 一条直播订阅的拉取状态（只记名称/条数/状态，不记地址）。 */
private data class SubStatus(val name: String, val text: String)

/**
 * 直播页：合并所有启用的直播直接订阅频道列表，点频道真播 HLS。
 * 无订阅/全停用时明示去设置填直接订阅（如 fnIPTV 输出地址），
 * 不造假频道。页内也可快速添加一条直播订阅。
 */
@Composable
fun LiveScreen(
    store: SessionStore,
    onBack: () -> Unit,
    onPlayChannel: (List<IptvChannel>, Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var subs by remember { mutableStateOf(store.loadDirectSubs()) }
    var channels by remember { mutableStateOf<List<IptvChannel>>(emptyList()) }
    var statuses by remember { mutableStateOf<List<SubStatus>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("全部") }
    var quickUrl by remember { mutableStateOf("") }
    var quickStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { backFocus.requestFocus() } }

    suspend fun load(force: Boolean = false) {
        val liveSubs = subs.filter {
            it.enabled && it.kind == DirectSubKind.LIVE
        }
        if (liveSubs.isEmpty()) {
            channels = emptyList()
            statuses = emptyList()
            return
        }
        loading = true
        error = ""
        val results = LiveChannelCache.load(store, force)
        channels = DirectSubCodec.mergeLiveChannels(
            results.map { it.sub to it.channels }
        )
        statuses = results.map { SubStatus(it.sub.name, it.status) }
        if (channels.isEmpty()) {
            error = "启用的直播订阅没有可用频道，检查地址或到设置里测试拉取"
        }
        Diag.log(
            "live",
            "直播订阅 ${liveSubs.size} 条启用，合并频道 ${channels.size} 个",
        )
        loading = false
    }

    LaunchedEffect(subs) { load() }

    val groups = remember(channels) {
        listOf("全部") + channels.map { it.group }.distinct()
    }
    val shown = if (group == "全部") channels else channels.filter { it.group == group }

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvButton("返回", onClick = onBack, focusRequester = backFocus)
            Spacer(Modifier.width(14.dp))
            Text(
                "直播", color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                when {
                    loading -> "正在拉取订阅…"
                    channels.isNotEmpty() -> "共 ${channels.size} 个频道"
                    else -> ""
                },
                color = TextSub,
            )
            Spacer(Modifier.weight(1f))
            TvButton("刷新订阅", onClick = {
                scope.launch { load(force = true) }
            })
            Spacer(Modifier.width(10.dp))
            TvButton("直接订阅设置", onClick = onOpenSettings)
        }
        if (statuses.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                statuses.joinToString("；") { "${it.name}：${it.text}" },
                color = TextSub,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        when {
            loading && channels.isEmpty() -> LoadingBox("正在拉取直播订阅…")
            channels.isEmpty() -> Column(
                Modifier.fillMaxWidth().glass(20.dp).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (subs.none { it.kind == DirectSubKind.LIVE }) {
                        "还没有直播订阅。服务端直播模块已切除，直播走直接订阅：" +
                            "在设置「直接订阅」里填 m3u/txt 订阅地址" +
                            "（如 fnIPTV 的输出订阅地址），或在下面快速添加。"
                    } else {
                        "直播订阅已全部停用或拉取失败。" +
                            "到设置「直接订阅」里启用/测试，或在下面快速添加新订阅。"
                    },
                    color = TextMain,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (error.isNotEmpty()) Text(error, color = Accent)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QrOutlinedTextField(
                        value = quickUrl,
                        onValueChange = { quickUrl = it },
                        scanLabel = "直播订阅地址",
                        label = { Text("直播订阅地址（m3u/txt，如 fnIPTV 输出地址）") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                            capitalization = KeyboardCapitalization.None,
                        ),
                    )
                    Spacer(Modifier.width(12.dp))
                    TvButton("添加并拉取", onClick = {
                        val url = quickUrl.trim()
                        if (!url.startsWith("http://", true) &&
                            !url.startsWith("https://", true)
                        ) {
                            quickStatus = "地址应以 http:// 或 https:// 开头"
                        } else {
                            val next = subs + DirectSub(
                                id = "live-${System.currentTimeMillis()}",
                                name = "直播订阅${subs.count { it.kind == DirectSubKind.LIVE } + 1}",
                                url = url,
                                kind = DirectSubKind.LIVE,
                            )
                            store.saveDirectSubs(next)
                            subs = next
                            quickUrl = ""
                            quickStatus = "已保存，正在拉取…"
                        }
                    })
                }
                if (quickStatus.isNotEmpty()) {
                    Text(quickStatus, color = Accent)
                }
            }
            else -> {
                // 左分类右频道（借鉴 fnOSTV MIT 思路自研）
                Row(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.width(160.dp).fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp, vertical = 10.dp,
                        ),
                    ) {
                        items(groups, key = { it }) { g ->
                            LiveCategoryItem(
                                g,
                                selected = g == group,
                                onClick = { group = g },
                            )
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(168.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(
                            start = 6.dp, top = 10.dp, end = 6.dp, bottom = 24.dp,
                        ),
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    ) {
                        items(shown, key = { it.name + "\n" + it.url }) { channel ->
                            ChannelCard(channel) {
                                onPlayChannel(shown, shown.indexOf(channel))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 直播分类项（参考形态）：焦点黄字+白框，选中分类绿字，
 * 半透明浮层上远距离可辨。
 */
@Composable
fun LiveCategoryItem(text: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (focused) Color(0x33FFFFFF) else Color.Transparent
            )
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Color.White else Color.Transparent,
                RoundedCornerShape(8.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text,
            color = when {
                focused -> Color(0xFFFFD54F)
                selected -> Accent
                else -> Color.White
            },
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 直播频道行：频道号 + 频道名，焦点白框高亮，当前频道绿字。 */
@Composable
fun LiveChannelRow(
    number: Int,
    name: String,
    current: Boolean,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (focused) Color(0x33FFFFFF) else Color.Transparent
            )
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Color.White else Color.Transparent,
                RoundedCornerShape(8.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            number.toString(),
            color = if (focused) Color(0xFFFFD54F) else TextSub,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.width(56.dp),
        )
        Text(
            (if (current) "▶ " else "") + name,
            color = when {
                focused -> Color.White
                current -> Accent
                else -> Color(0xFFE8F0EC)
            },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 直播底部菜单项：焦点白框，强调项黄字（跨类/换源）。 */
@Composable
fun LiveMenuButton(
    text: String,
    accent: Boolean = false,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Color.White else Color.Transparent,
                RoundedCornerShape(8.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (accent) Color(0xFFFFD54F) else Color.White,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
        )
    }
}

/** 直播播放记忆：去配置页返回后回到刚才频道。 */
private object LivePlayerMemory {
    var lastIndex: Int = -1
    var lastChannelKey: String = ""
}

@Composable
private fun ChannelCard(channel: IptvChannel, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .scale(if (focused) 1.05f else 1f)
            .glass(16.dp)
            .border(
                if (focused) 4.dp else 0.dp,
                if (focused) Accent else Color.Transparent,
                RoundedCornerShape(16.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0x66102E22)),
            contentAlignment = Alignment.Center,
        ) {
            if (channel.logo.isNotEmpty()) {
                // 台标 AsyncImage 始终挂载（同海报链根因修复，不条件挂载）
                AsyncImage(
                    model = channel.logo,
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                )
            } else {
                Text(
                    channel.name.take(6),
                    color = TextSub,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                )
            }
        }
        Text(
            channel.name,
            color = if (focused) Accent else TextMain,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            channel.group,
            color = TextSub,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
        )
    }
}

/**
 * 直播播放器：现有 ExoPlayer 真播 HLS，遥控切台（上一台/下一台/
 * 频道键/上下键无控制时），无手势。错误明示可重试/换台。
 */
@Composable
fun LivePlayerScreen(
    channels: List<IptvChannel>,
    startIndex: Int,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
    store: SessionStore? = null,
) {
    val context = LocalContext.current
    var index by remember {
        mutableIntStateOf(
            if (LivePlayerMemory.lastIndex in channels.indices &&
                LivePlayerMemory.lastChannelKey ==
                channels.getOrNull(LivePlayerMemory.lastIndex)
                    ?.let { it.name + "\n" + it.url }
            ) {
                LivePlayerMemory.lastIndex
            } else {
                startIndex.coerceIn(0, channels.lastIndex)
            }
        )
    }
    var error by remember { mutableStateOf("") }
    var buffering by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var showChannelMenu by remember { mutableStateOf(false) }
    // 数字键直达/频道浮层（优化6）
    var digitBuffer by remember { mutableStateOf("") }
    var reconnectAttempt by remember { mutableIntStateOf(0) }
    var reconnectHint by remember { mutableStateOf("") }
    var channelBanner by remember { mutableStateOf(false) }
    var menuGroup by remember { mutableStateOf("全部") }
    // 硬解优先（0.2.1）：与点播/预览同路，失败自动降级软解
    var decodeMode by remember { mutableStateOf(DecodePrefs.load(context)) }
    // 内置三引擎 EXO/IJK/MPV（设置与直播菜单共用同一偏好）
    var playEngine by remember { mutableStateOf(EnginePrefs.load(context)) }
    val nativeController = remember { NativeController() }
    var nativeNonce by remember { mutableIntStateOf(0) }
    var decodeDegraded by remember { mutableStateOf(false) }
    var decoderName by remember { mutableStateOf("") }
    var showInfo by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    // 底部菜单状态：比例/反转/跨类/源语种/提示/音轨视轨/进度
    var aspectMode by remember {
        mutableIntStateOf(PlaybackPrefs.scaleMode(context))
    } // 0原始 1填充 2拉伸（播放设置缩放比例）
    var mirror by remember { mutableStateOf(false) }
    var crossCategory by remember { mutableStateOf(true) }
    var sourceLang by remember { mutableIntStateOf(0) } // 0英语 1中文 2关
    var menuHint by remember { mutableStateOf("") }
    var trackFilter by remember { mutableIntStateOf(0) } // 1音轨 2视轨
    var positionSec by remember { mutableStateOf(0.0) }
    var durationSec by remember { mutableStateOf(0.0) }
    // EPG 节目单（GUIDE 键调出）与失败自动换台计数
    var showEpg by remember { mutableStateOf(false) }
    var epgStatus by remember { mutableStateOf("") }
    var epgPrograms by remember {
        mutableStateOf<List<app.fnstream.mobile.core.EpgProgram>>(emptyList())
    }
    var consecutiveFailures by remember { mutableIntStateOf(0) }
    var autoAdvanceAttempt by remember { mutableIntStateOf(0) }
    val channel = channels.getOrNull(index)
    val player = remember(decodeMode) {
        ExoPlayer.Builder(context, decodeRenderersFactory(context, decodeMode))
            .build()
    }
    val playFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }

    fun playAt(i: Int, isReconnect: Boolean = false) {
        if (channels.isEmpty()) return
        if (!isReconnect) {
            reconnectAttempt = 0
            reconnectHint = ""
            consecutiveFailures = 0
            autoAdvanceAttempt = 0
        }
        index = ((i % channels.size) + channels.size) % channels.size
        val ch = channels[index]
        LivePlayerMemory.lastIndex = index
        LivePlayerMemory.lastChannelKey = ch.name + "\n" + ch.url
        // 记住上回频道/线路（只存名+同名线路序号，不存地址）
        val sameName = channels.indices.filter { channels[it].name == ch.name }
        store?.saveLastLive(ch.name, sameName.indexOf(index).coerceAtLeast(0))
        error = ""
        buffering = true
        if (playEngine == PlayEngine.EXO) {
            val builder = ExoMediaItem.Builder().setUri(ch.url)
            if (ch.url.contains(".m3u8", true)) {
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            player.setMediaItem(builder.build())
            player.prepare()
            player.play()
        } else {
            player.pause()
            nativeNonce++
        }
        channelBanner = true
    }
    /** 上下换台：跨类开=全部频道轮换，关=只在本分组内轮换。 */
    fun stepChannel(delta: Int) {
        if (crossCategory) {
            playAt(index + delta)
            return
        }
        val groupName = channels.getOrNull(index)?.group
        val inGroup = channels.indices.filter {
            channels[it].group == groupName
        }
        if (inGroup.size <= 1) {
            menuHint = "本分组只有这一台，打开「跨类」可跨分组换台"
            return
        }
        val pos = inGroup.indexOf(index)
        val nextPos = ((pos + delta) % inGroup.size + inGroup.size) %
            inGroup.size
        playAt(inGroup[nextPos])
    }

    /** 左右切线路/换源：同名频道多线路轮换，显示序号/总数。 */
    fun switchSource(delta: Int = 1) {
        val name = channels.getOrNull(index)?.name ?: return
        val same = channels.indices.filter { channels[it].name == name }
        if (same.size <= 1) {
            menuHint = "「$name」只有 1 条线路，无多线路可切"
            return
        }
        val pos = same.indexOf(index)
        val nextPos = ((pos + delta) % same.size + same.size) % same.size
        menuHint = "线路 ${nextPos + 1}/${same.size} · $name"
        playAt(same[nextPos])
    }

    LaunchedEffect(channelBanner, index) {
        if (channelBanner) {
            delay(3000)
            channelBanner = false
        }
    }
    // 数字键输入停顿 1.5 秒后直达该频道号
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isNotEmpty()) {
            delay(1500)
            val num = digitBuffer.toIntOrNull()
            digitBuffer = ""
            if (num != null && num in 1..channels.size) {
                playAt(num - 1)
            } else if (num != null) {
                channelBanner = true
            }
        }
    }

    /**
     * 播放失败处理：先同台重连 1 次，仍失败依次自动换后续频道，
     * 上限 min(10, 频道数-1) 防无限循环，浮层明示次数；成功清零。
     */
    val reconnectScope = rememberCoroutineScope()
    fun handleFailure(reason: String) {
        if (error.isNotEmpty()) return
        consecutiveFailures++
        val cap = minOf(10, (channels.size - 1).coerceAtLeast(0))
        when {
            consecutiveFailures <= 1 -> {
                reconnectHint = "$reason，正在重连本台…"
                Diag.log("live", "直播失败重连本台")
                reconnectScope.launch {
                    delay(1500)
                    if (error.isEmpty()) playAt(index, isReconnect = true)
                }
            }
            autoAdvanceAttempt < cap -> {
                autoAdvanceAttempt++
                consecutiveFailures = 0
                reconnectHint = "$reason，自动换到下一台" +
                    "（$autoAdvanceAttempt/$cap）…"
                Diag.log(
                    "live",
                    "直播失败自动换台 attempt=$autoAdvanceAttempt/$cap",
                )
                val next = index + 1
                reconnectScope.launch {
                    delay(800)
                    if (error.isEmpty()) {
                        playAt(next, isReconnect = true)
                    }
                }
            }
            else -> {
                error = "$reason，已自动尝试后续 $cap 台仍失败。" +
                    "可重试、换台或到配置检查订阅。"
                reconnectHint = ""
            }
        }
    }
    // 长时间缓冲（15 秒）视为失败，走重连/自动换台
    LaunchedEffect(buffering, index) {
        if (buffering && error.isEmpty()) {
            delay(15_000)
            if (buffering && error.isEmpty()) {
                handleFailure("长时间缓冲")
            }
        }
    }

    DisposableEffect(Unit) {
        val activity = context as? Activity
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    reconnectAttempt = 0
                    reconnectHint = ""
                    consecutiveFailures = 0
                    autoAdvanceAttempt = 0
                }
                if (state == Player.STATE_ENDED) {
                    handleFailure("直播流结束")
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                buffering = false
                Diag.log("live", "直播播放失败 ${e.errorCodeName}")
                if (decodeMode == DecodeMode.HARDWARE_FIRST &&
                    !decodeDegraded
                ) {
                    // 硬解失败自动降级软解（不改设置里的模式）
                    decodeDegraded = true
                    reconnectHint = "硬解失败，自动降级软解…"
                    Diag.log("live", "硬解失败，降级软解重播")
                    decodeMode = DecodeMode.SOFTWARE
                } else {
                    handleFailure("播放失败（${e.errorCodeName}）")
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
            }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        onDispose {
            player.removeListener(listener)
            player.removeAnalyticsListener(analytics)
            player.release()
        }
    }
    LaunchedEffect(player, playEngine) {
        while (true) {
            delay(500)
            if (playEngine == PlayEngine.EXO) {
                positionSec = player.currentPosition / 1000.0
                durationSec = if (player.duration > 0) {
                    player.duration / 1000.0
                } else {
                    0.0
                }
            } else {
                positionSec = nativeController.positionSec
                durationSec = nativeController.durationSec
            }
        }
    }
    // 播放器重建（解码降级/硬解开关）后自动重播当前频道
    LaunchedEffect(player) {
        playAt(index, isReconnect = started)
        started = true
    }
    // 引擎切换后用新引擎重播当前频道（首进不重复触发）
    var engineStarted by remember { mutableStateOf(false) }
    LaunchedEffect(playEngine) {
        if (engineStarted) {
            decodeDegraded = false
            playAt(index, isReconnect = true)
        }
        engineStarted = true
    }
    LaunchedEffect(controlsVisible, isPlaying, showChannelMenu, showEpg) {
        if (showChannelMenu || showEpg) return@LaunchedEffect
        if (controlsVisible) {
            runCatching { playFocus.requestFocus() }
            if (isPlaying) {
                delay(8000)
                controlsVisible = false
            }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
    }
    // EPG 加载：订阅头 XMLTV 地址 + tvg-id/频道名匹配，缓存解析
    LaunchedEffect(showEpg, index) {
        if (!showEpg) return@LaunchedEffect
        val ch = channels.getOrNull(index)
        if (ch == null || ch.epgUrl.isEmpty()) {
            epgPrograms = emptyList()
            epgStatus = "无节目单：订阅未提供 EPG 地址" +
                "（m3u 头 x-tvg-url/url-tvg）"
            return@LaunchedEffect
        }
        epgStatus = "正在加载节目单…"
        try {
            val data = EpgCache.load(ch.epgUrl)
            epgPrograms = data.programsFor(ch.tvgId, ch.name)
            epgStatus = if (epgPrograms.isEmpty()) {
                "无节目单：EPG 中没有匹配「${ch.name}」的节目" +
                    if (ch.tvgId.isEmpty()) "（频道无 tvg-id）" else ""
            } else {
                ""
            }
        } catch (e: Exception) {
            epgPrograms = emptyList()
            epgStatus = "节目单加载失败：${e.message}"
        }
    }
    // 返回分层关闭：浮层/节目单/信息/底部菜单先关，焦点恢复；再返回退出
    BackHandler {
        when {
            showChannelMenu -> {
                showChannelMenu = false
                runCatching { playFocus.requestFocus() }
            }
            showEpg -> {
                showEpg = false
                runCatching { rootFocus.requestFocus() }
            }
            trackFilter != 0 -> trackFilter = 0
            showInfo -> showInfo = false
            controlsVisible -> {
                controlsVisible = false
                runCatching { rootFocus.requestFocus() }
            }
            else -> onBack()
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val digit = when (event.key.nativeKeyCode) {
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                        event.key.nativeKeyCode - KeyEvent.KEYCODE_0
                    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                        event.key.nativeKeyCode - KeyEvent.KEYCODE_NUMPAD_0
                    else -> -1
                }
                if (digit >= 0 && !showChannelMenu) {
                    if (digitBuffer.length < 4) digitBuffer += digit.toString()
                    channelBanner = true
                    return@onPreviewKeyEvent true
                }
                // 遥控分工：菜单键=底部菜单，OK=直播地址列表，GUIDE=节目单，
                // 上下=换台，左右=切线路；浮层/菜单开时方向键归浮层。
                val overlayOpen = showChannelMenu || showEpg ||
                    trackFilter != 0
                when (event.key.nativeKeyCode) {
                    // 菜单键（含部分盒子映射 BUTTON_MODE）
                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_BUTTON_MODE -> {
                        if (overlayOpen) {
                            showChannelMenu = false
                            showEpg = false
                            trackFilter = 0
                        }
                        controlsVisible = !controlsVisible
                        if (!controlsVisible) {
                            runCatching { rootFocus.requestFocus() }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_INFO -> {
                        showInfo = !showInfo; true
                    }
                    // 节目单键（GUIDE）与 OK 同路
                    KeyEvent.KEYCODE_GUIDE -> {
                        showEpg = !showEpg
                        if (!showEpg) {
                            runCatching { rootFocus.requestFocus() }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                        if (overlayOpen) false else {
                            stepChannel(1); true
                        }
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN,
                    KeyEvent.KEYCODE_PAGE_DOWN -> {
                        if (overlayOpen) false else {
                            stepChannel(-1); true
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (playEngine == PlayEngine.EXO) {
                            if (player.isPlaying) player.pause() else player.play()
                        } else if (isPlaying) {
                            nativeController.pause()
                        } else {
                            nativeController.play()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        when {
                            showEpg -> {
                                showEpg = false
                                runCatching { rootFocus.requestFocus() }
                                true
                            }
                            overlayOpen -> false
                            controlsVisible -> false // 菜单按钮激活
                            else -> {
                                // 单击 OK 调出直播地址列表（左分类右频道）
                                menuGroup = channel?.group ?: "全部"
                                showChannelMenu = true
                                true
                            }
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (!controlsVisible && !overlayOpen) {
                            stepChannel(-1); true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (!controlsVisible && !overlayOpen) {
                            stepChannel(1); true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!controlsVisible && !overlayOpen) {
                            switchSource(-1); true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!controlsVisible && !overlayOpen) {
                            switchSource(1); true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
            .focusable(),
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
                    view.player = player
                    view.resizeMode = when (aspectMode) {
                        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer { scaleX = if (mirror) -1f else 1f },
            )
        } else {
            // IJK/MPV 原生引擎面；key 含频道/重连计数，切台即重建
            androidx.compose.runtime.key(index, nativeNonce, playEngine) {
                NativeEngineView(
                    engine = playEngine,
                    url = channel?.url.orEmpty(),
                    headers = emptyMap(),
                    decodeMode = decodeMode,
                    startSec = 0.0,
                    speed = 1.0f,
                    controller = nativeController,
                    onBuffering = { buffering = it },
                    onPlaying = {
                        isPlaying = it
                        if (it) {
                            reconnectAttempt = 0
                            reconnectHint = ""
                            consecutiveFailures = 0
                            autoAdvanceAttempt = 0
                        }
                    },
                    onError = { msg ->
                        buffering = false
                        if (decodeMode == DecodeMode.HARDWARE_FIRST &&
                            !decodeDegraded
                        ) {
                            decodeDegraded = true
                            reconnectHint = "硬解失败，自动降级软解…"
                            decodeMode = DecodeMode.SOFTWARE
                            nativeNonce++
                        } else {
                            handleFailure(msg)
                        }
                    },
                    onEnded = { handleFailure("直播流结束") },
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer { scaleX = if (mirror) -1f else 1f },
                )
            }
        }
        if (buffering && error.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(10.dp))
                    Text("正在打开 ${channel?.name.orEmpty()}…", color = TextMain)
                }
            }
        }
        if (error.isNotEmpty()) {
            Box(
                Modifier.fillMaxSize().background(Color(0xB314202E)).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, color = TextMain)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("重试", onClick = { playAt(index) })
                        TvButton("下一台", onClick = { playAt(index + 1) })
                        TvButton("返回列表", onClick = onBack)
                    }
                }
            }
        }
        if (reconnectHint.isNotEmpty() && error.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(top = 72.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    reconnectHint,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .background(Color(0x99000000), RoundedCornerShape(10.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        // 频道浮层：切台/数字键时显示频道号+台名+分组
        if ((channelBanner || digitBuffer.isNotEmpty()) && error.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Column(
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xCC14202E))
                        .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                ) {
                    Text(
                        if (digitBuffer.isNotEmpty()) {
                            "频道号 $digitBuffer" +
                                (digitBuffer.toIntOrNull()
                                    ?.takeIf { it in 1..channels.size }
                                    ?.let { " · ${channels[it - 1].name}" }
                                    ?: " · 无此频道")
                        } else {
                            "${index + 1} · ${channel?.name.orEmpty()}"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        "${channel?.group.orEmpty()} · 共 ${channels.size} 台 · " +
                            "上下换台 左右切线 OK频道列表 菜单键菜单",
                        color = TextSub,
                    )
                }
            }
        }
        if (showEpg && error.isEmpty()) {
            // 节目单 EPG 浮层（GUIDE 调出，OK/返回关闭，背后继续播放）
            val nowMs = System.currentTimeMillis()
            val (current, upcoming) =
                app.fnstream.mobile.core.EpgParser.currentAndUpcoming(
                    epgPrograms, nowMs,
                )
            val timeFmt = java.text.SimpleDateFormat(
                "HH:mm", java.util.Locale.US,
            )
            Box(
                Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth(0.62f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xE614202E))
                        .border(1.dp, GlassBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 22.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "${index + 1} · ${channel?.name.orEmpty()} · 节目单",
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    when {
                        epgStatus.isNotEmpty() -> Text(
                            epgStatus, color = Accent,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        current == null && upcoming.isEmpty() -> Text(
                            "无节目单：当前时段没有节目数据",
                            color = Accent,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        else -> {
                            if (current != null) {
                                Text(
                                    "正在播出  " +
                                        "${timeFmt.format(java.util.Date(current.startMs))}" +
                                        "–${timeFmt.format(java.util.Date(current.stopMs))}" +
                                        "  ${current.title}",
                                    color = Color(0xFFFFD54F),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    Modifier.fillMaxWidth().height(4.dp)
                                        .background(
                                            Color(0x66FFFFFF),
                                            RoundedCornerShape(2.dp),
                                        )
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(
                                                current.progress(nowMs)
                                            )
                                            .height(4.dp)
                                            .background(
                                                Accent,
                                                RoundedCornerShape(2.dp),
                                            )
                                    )
                                }
                                if (current.desc.isNotEmpty()) {
                                    Text(
                                        current.desc,
                                        color = TextSub,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            upcoming.forEach { prog ->
                                Row(
                                    horizontalArrangement =
                                        Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(
                                        timeFmt.format(
                                            java.util.Date(prog.startMs)
                                        ),
                                        color = TextSub,
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.width(64.dp),
                                    )
                                    Text(
                                        prog.title,
                                        color = TextMain,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        "OK / 返回关闭节目单",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (showInfo && error.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.TopEnd,
            ) {
                Column(
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xCC14202E))
                        .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "播放信息", color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text("频道：${channel?.name.orEmpty()}", color = TextMain)
                    Text("引擎：" + if (playEngine == PlayEngine.EXO) "Media3/ExoPlayer" else playEngine.label, color = TextMain)
                    Text(
                        "解码模式：${decodeMode.label}" +
                            if (decodeDegraded) "（硬解失败已降级）" else "",
                        color = TextMain,
                    )
                    Text(
                        "视频解码器：" + if (playEngine == PlayEngine.EXO) {
                            DecodeSelect.describe(decoderName)
                        } else {
                            nativeController.decoder.ifEmpty { "初始化中" }
                        },
                        color = TextMain,
                    )
                    Text(
                        "分辨率：" + if (playEngine == PlayEngine.EXO) {
                            "${player.videoSize.width}×${player.videoSize.height}"
                        } else {
                            "${nativeController.videoWidth}×" +
                                "${nativeController.videoHeight}"
                        },
                        color = TextMain,
                    )
                }
            }
        }
        if (menuHint.isNotEmpty() && error.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(bottom = 150.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Text(
                    menuHint,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .background(Color(0xCC000000), RoundedCornerShape(10.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            LaunchedEffect(menuHint) {
                delay(3500)
                menuHint = ""
            }
        }
        if (controlsVisible && error.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(Color(0x8014202E))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvButton("返回", onClick = onBack)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        "${index + 1} · ${channel?.name.orEmpty()}",
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "${channel?.group.orEmpty()} · 共 ${channels.size} 台",
                        color = TextSub,
                    )
                }
                Spacer(Modifier.weight(1f))
                // 底部黑条：进度时间 + 菜单行（参考形态）
                // 配置/刷新/暂停/引擎/硬解/原始/音轨/视轨/
                // 源语种/反转/跨类/换源，逐项真做。
                Column(
                    Modifier.fillMaxWidth()
                        .background(Color(0xE6000000))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            formatTime(positionSec),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Box(
                            Modifier.weight(1f).height(3.dp)
                                .background(
                                    Color(0x66FFFFFF),
                                    RoundedCornerShape(2.dp),
                                )
                        ) {
                            val fraction = if (durationSec > 0) {
                                (positionSec / durationSec)
                                    .coerceIn(0.0, 1.0).toFloat()
                            } else {
                                1f
                            }
                            Box(
                                Modifier.fillMaxWidth(fraction).height(3.dp)
                                    .background(
                                        Color.White,
                                        RoundedCornerShape(2.dp),
                                    )
                            )
                        }
                        Text(
                            if (durationSec > 0) {
                                formatTime(durationSec)
                            } else {
                                "直播"
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item {
                            LiveMenuButton("配置", onClick = onOpenSettings)
                        }
                        item {
                            LiveMenuButton("刷新", onClick = {
                                // 播放刷新（重新拉流），非页面刷新
                                menuHint = "正在重新拉流…"
                                playAt(index, isReconnect = true)
                            })
                        }
                        item {
                            LiveMenuButton(
                                if (isPlaying) "暂停" else "播放",
                                focusRequester = playFocus,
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
                            )
                        }
                        item {
                            LiveMenuButton(
                                "引擎 ${playEngine.label}",
                                onClick = {
                                    playEngine = playEngine.next()
                                    EnginePrefs.save(context, playEngine)
                                    menuHint = "已切换引擎：${playEngine.label}" +
                                        "（${playEngine.desc}）"
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                if (decodeMode ==
                                    DecodeMode.HARDWARE_FIRST
                                ) {
                                    "硬解：开"
                                } else {
                                    "硬解：关"
                                },
                                onClick = {
                                    decodeMode = if (decodeMode ==
                                        DecodeMode.HARDWARE_FIRST
                                    ) {
                                        DecodeMode.SOFTWARE
                                    } else {
                                        DecodeMode.HARDWARE_FIRST
                                    }
                                    decodeDegraded = false
                                    DecodePrefs.save(context, decodeMode)
                                    if (playEngine != PlayEngine.EXO) {
                                        nativeNonce++
                                    }
                                    menuHint =
                                        "解码模式：${decodeMode.label}"
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                when (aspectMode) {
                                    1 -> "填充"
                                    2 -> "拉伸"
                                    else -> "原始"
                                },
                                onClick = {
                                    aspectMode = (aspectMode + 1) % 3
                                    menuHint = "画面比例：" + when (aspectMode) {
                                        1 -> "填充（裁切）"
                                        2 -> "拉伸"
                                        else -> "原始"
                                    }
                                },
                            )
                        }
                        item {
                            LiveMenuButton("音轨", onClick = {
                                trackFilter = 1
                            })
                        }
                        item {
                            LiveMenuButton("视轨", onClick = {
                                trackFilter = 2
                            })
                        }
                        item {
                            LiveMenuButton(
                                "源语种：" + when (sourceLang) {
                                    1 -> "中文"
                                    2 -> "关"
                                    else -> "英语"
                                },
                                onClick = {
                                    sourceLang = (sourceLang + 1) % 3
                                    val lang = when (sourceLang) {
                                        1 -> "zh"
                                        2 -> null
                                        else -> "en"
                                    }
                                    if (playEngine == PlayEngine.EXO) {
                                        player.trackSelectionParameters =
                                            player.trackSelectionParameters
                                                .buildUpon()
                                                .setPreferredTextLanguage(lang)
                                                .build()
                                    }
                                    menuHint = "字幕轨语言偏好：" +
                                        when (sourceLang) {
                                            1 -> "中文"
                                            2 -> "关"
                                            else -> "英语"
                                        }
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                if (mirror) "反转：开" else "反转",
                                accent = mirror,
                                onClick = {
                                    mirror = !mirror
                                    menuHint = if (mirror) {
                                        "画面已水平反转"
                                    } else {
                                        "画面已恢复"
                                    }
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                if (crossCategory) "跨类" else "跨类：关",
                                accent = crossCategory,
                                onClick = {
                                    crossCategory = !crossCategory
                                    menuHint = if (crossCategory) {
                                        "上下换台跨分类"
                                    } else {
                                        "上下换台只在本分组内"
                                    }
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                "换源",
                                accent = true,
                                onClick = { switchSource() },
                            )
                        }
                        item {
                            LiveMenuButton("频道", onClick = {
                                menuGroup = channel?.group ?: "全部"
                                showChannelMenu = true
                            })
                        }
                        item {
                            LiveMenuButton("上一台", onClick = {
                                stepChannel(-1)
                            })
                        }
                        item {
                            LiveMenuButton("下一台", onClick = {
                                stepChannel(1)
                            })
                        }
                        item {
                            LiveMenuButton("信息", onClick = {
                                showInfo = !showInfo
                            })
                        }
                    }
                }
            }
        }
    }

    if (trackFilter != 0) {
        val trackType = if (trackFilter == 1) {
            C.TRACK_TYPE_AUDIO
        } else {
            C.TRACK_TYPE_VIDEO
        }
        val groups = if (playEngine == PlayEngine.EXO) {
            player.currentTracks.groups.filter { it.type == trackType }
        } else {
            emptyList()
        }
        TvSheet(
            title = if (trackFilter == 1) "音轨" else "视轨",
            onDismiss = { trackFilter = 0 },
        ) {
            if (groups.isEmpty() || groups.all { it.length == 0 }) {
                Text(
                    if (trackFilter == 1) {
                        "当前频道没有可选音轨"
                    } else {
                        "当前频道没有可选视轨"
                    },
                    color = TextSub,
                    modifier = Modifier.padding(8.dp),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    groups.forEach { group ->
                        for (i in 0 until group.length) {
                            val format = group.getTrackFormat(i)
                            val label = listOf(
                                format.language.orEmpty(),
                                format.label.orEmpty(),
                                if (format.width > 0) {
                                    "${format.width}×${format.height}"
                                } else {
                                    ""
                                },
                                if (format.bitrate > 0) {
                                    "${format.bitrate / 1000}kbps"
                                } else {
                                    ""
                                },
                                format.codecs.orEmpty(),
                            ).filter { it.isNotEmpty() }
                                .joinToString(" · ")
                                .ifEmpty { "轨道 ${i + 1}" }
                            TvRow(
                                text = label,
                                selected = group.isTrackSelected(i),
                                onClick = {
                                    player.trackSelectionParameters =
                                        player.trackSelectionParameters
                                            .buildUpon()
                                            .setOverrideForType(
                                                TrackSelectionOverride(
                                                    group.mediaTrackGroup, i,
                                                )
                                            )
                                            .build()
                                    trackFilter = 0
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showChannelMenu) {
        // 左侧半透明浮层（参考形态）：背后继续播放，
        // 左分类列（焦点黄字白框）+ 右频道号/频道名（焦点高亮）。
        val groups = listOf("全部") + channels.map { it.group }.distinct()
        val menuChannels = if (menuGroup == "全部") {
            channels
        } else {
            channels.filter { it.group == menuGroup }
        }
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(0.58f)
                    .background(
                        androidx.compose.ui.graphics.Brush.horizontalGradient(
                            listOf(
                                Color(0xD9000000),
                                Color(0x99000000),
                                Color.Transparent,
                            )
                        )
                    )
                    .padding(
                        start = 24.dp, top = 24.dp,
                        end = 40.dp, bottom = 24.dp,
                    ),
            ) {
                LazyColumn(
                    Modifier.width(150.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    items(groups, key = { it }) { g ->
                        LiveCategoryItem(
                            g,
                            selected = g == menuGroup,
                            onClick = { menuGroup = g },
                        )
                    }
                }
                Spacer(Modifier.width(18.dp))
                val currentFocus = remember { FocusRequester() }
                val menuListState =
                    androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(menuGroup) {
                    val pos = menuChannels.indexOfFirst {
                        channels.indexOf(it) == index
                    }
                    if (pos >= 0) {
                        runCatching {
                            menuListState.scrollToItem(pos)
                            currentFocus.requestFocus()
                        }
                    }
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxHeight(),
                    state = menuListState,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    itemsIndexed(menuChannels) { _, ch ->
                        val realIndex = channels.indexOf(ch)
                        LiveChannelRow(
                            number = realIndex + 1,
                            name = ch.name,
                            current = realIndex == index,
                            focusRequester = if (realIndex == index) {
                                currentFocus
                            } else {
                                null
                            },
                            onClick = {
                                showChannelMenu = false
                                playAt(realIndex)
                            },
                        )
                    }
                }
            }
        }
    }
}


/**
 * 设置「直接订阅」卡：多条增删启停、填地址保存、测试拉取回显条数。
 * 直播订阅启停影响直播页合并列表；点播订阅只保存+测试条目数，
 * 客户端无服务端导入接口，明示待服务端导入、不假装已入库。
 * 地址只存本机，状态回显与诊断只显示名称/条数/状态。
 */
@Composable
fun DirectSubsCard(store: SessionStore) {
    var subs by remember { mutableStateOf(store.loadDirectSubs()) }
    var kind by remember { mutableStateOf(DirectSubKind.LIVE) }
    var showScan by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var testingId by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun persist(next: List<DirectSub>) {
        subs = next
        store.saveDirectSubs(next)
    }

    fun testSub(sub: DirectSub) {
        testingId = sub.id
        status = "正在测试拉取「${sub.name}」…"
        scope.launch {
            status = try {
                val text = fetchSubscriptionText(sub.url)
                if (sub.kind == DirectSubKind.LIVE) {
                    val count = withContext(Dispatchers.Default) {
                        IptvParser.parse(text).size
                    }
                    Diag.log("sub", "直播订阅测试 ${sub.name} 频道 $count")
                    "「${sub.name}」拉取成功，解析出 $count 个频道" +
                        if (sub.enabled) "，已计入直播合并列表" else "（当前停用，不计入直播列表）"
                } else {
                    val result = VodSubProbe.countEntries(text)
                    Diag.log("sub", "点播订阅测试 ${sub.name} 条目 ${result.count}")
                    "「${sub.name}」拉取成功，识别为${result.format}，共 ${result.count} 条。" +
                        "点播订阅暂未入库：客户端没有服务端导入接口，" +
                        "待服务端导入打通后再同步到媒体库。"
                }
            } catch (e: Exception) {
                Diag.log("sub", "订阅测试失败 ${sub.name} ${e.javaClass.simpleName}")
                "「${sub.name}」拉取失败：${e.message}"
            }
            testingId = ""
        }
    }

    Column(
        Modifier.fillMaxWidth().glass(16.dp).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "直接订阅", color = TextMain,
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            "直播填 m3u/txt 订阅地址（如 fnIPTV 输出地址），启用的多条在直播页合并播放；" +
                "点播填订阅链接，先保存并可测试条目数，入库待服务端导入。" +
                "地址只保存在本机，不外泄。",
            color = TextSub,
            style = MaterialTheme.typography.bodySmall,
        )
        if (subs.isEmpty()) {
            Text("暂无直接订阅，在下面添加。", color = TextSub)
        }
        subs.forEach { sub ->
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x33102E22))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        sub.name, color = TextMain,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        (if (sub.kind == DirectSubKind.LIVE) "直播" else "点播") +
                            if (sub.enabled) " · 已启用" else " · 已停用",
                        color = if (sub.enabled) Accent else TextSub,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvButton(
                        if (sub.enabled) "停用" else "启用",
                        onClick = {
                            persist(subs.map {
                                if (it.id == sub.id) it.copy(enabled = !it.enabled) else it
                            })
                        },
                    )
                    TvButton(
                        if (testingId == sub.id) "测试中…" else "测试拉取",
                        onClick = { testSub(sub) },
                        enabled = testingId.isEmpty(),
                    )
                    TvButton("删除", onClick = {
                        persist(subs.filter { it.id != sub.id })
                        status = "已删除「${sub.name}」"
                    })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvChip(
                "直播订阅",
                selected = kind == DirectSubKind.LIVE,
                onClick = { kind = DirectSubKind.LIVE },
            )
            TvChip(
                "点播订阅",
                selected = kind == DirectSubKind.VOD,
                onClick = { kind = DirectSubKind.VOD },
            )
        }
        // 单入口：电视不再放名称/地址两个输入框，微信扫码后
        // 手机页出现两个输入框，填完回传自动保存并测试。
        TvButton(
            "扫码添加" + if (kind == DirectSubKind.LIVE) {
                "直播订阅"
            } else {
                "点播订阅"
            },
            onClick = { showScan = true },
        )
        Text(
            "微信扫码后填订阅名称和订阅地址，发送即回传电视自动保存。",
            color = TextSub,
            style = MaterialTheme.typography.bodySmall,
        )
        if (status.isNotEmpty()) {
            Text(status, color = Accent, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (showScan) {
        SubscriptionScanDialog(
            kindLabel = if (kind == DirectSubKind.LIVE) {
                "直播订阅"
            } else {
                "点播订阅"
            },
            onPair = { scannedName, scannedUrl ->
                showScan = false
                val trimmed = scannedUrl.trim()
                if (!trimmed.startsWith("http://", true) &&
                    !trimmed.startsWith("https://", true)
                ) {
                    status = "回传地址应以 http:// 或 https:// 开头，未保存"
                } else {
                    val sub = DirectSub(
                        id = "sub-${System.currentTimeMillis()}",
                        name = scannedName.trim().ifEmpty {
                            (if (kind == DirectSubKind.LIVE) {
                                "直播订阅"
                            } else {
                                "点播订阅"
                            }) + (subs.count { it.kind == kind } + 1)
                        },
                        url = trimmed,
                        kind = kind,
                    )
                    persist(subs + sub)
                    status = "已保存「${sub.name}」，正在测试拉取…"
                    testSub(sub)
                }
            },
            onDismiss = { showScan = false },
        )
    }
}
