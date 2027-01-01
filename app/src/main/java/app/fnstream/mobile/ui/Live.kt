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
import app.fnstream.mobile.core.DecodePolicy
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.EpgData
import app.fnstream.mobile.core.EpgParser
import app.fnstream.mobile.core.DirectSub
import app.fnstream.mobile.core.DirectSubCodec
import app.fnstream.mobile.core.DirectSubKind
import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.LiveAdFilter
import app.fnstream.mobile.core.LiveOverlayPolicy
import app.fnstream.mobile.core.LiveRefreshPolicy
import app.fnstream.mobile.core.LiveSourceMerger
import app.fnstream.mobile.core.LiveSourceMode
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.ZhiboResult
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

    // 订阅变更即失效（1.0.1）：代次防在途旧拉取回填已清缓存
    @Volatile private var generation = 0

    fun invalidate() {
        generation++
        cache.clear()
    }

    suspend fun load(url: String): EpgData {
        val gen = generation
        cache.get(url)?.let { return it }
        val text = fetchEpgText(url)
        val parseStart = System.currentTimeMillis()
        val data = withContext(Dispatchers.Default) {
            EpgParser.parse(text, url)
        }
        app.fnstream.mobile.core.Perf.recordParse(
            "EPG", System.currentTimeMillis() - parseStart,
        )
        if (gen == generation) cache.put(url, data)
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

    // 订阅变更即失效（1.0.1）：增删/启停/改名/换址/扫码保存后
    // 立即清频道+EPG 缓存，不等 TTL；代次防在途旧拉取回填。
    @Volatile private var generation = 0

    fun invalidate() {
        generation++
        cache.clear()
        EpgCache.invalidate()
    }

    suspend fun load(
        store: SessionStore,
        force: Boolean = false,
    ): List<LiveSubResult> {
        val liveSubs = store.loadDirectSubs().filter {
            it.enabled && it.kind == DirectSubKind.LIVE
        }
        if (liveSubs.isEmpty()) return emptyList()
        val gen = generation
        val key = liveSubs.joinToString("|") { it.id + "@" + it.url }
        if (!force) cache.get(key)?.let { return it }
        val gate = Semaphore(4)
        val results = coroutineScope {
            liveSubs.map { sub ->
                async {
                    gate.withPermit {
                        try {
                            val text = fetchSubscriptionText(sub.url)
                            val parseStart = System.currentTimeMillis()
                            val parsed = withContext(Dispatchers.Default) {
                                IptvParser.parse(text, sub.url)
                            }
                            app.fnstream.mobile.core.Perf.recordParse(
                                "直播订阅",
                                System.currentTimeMillis() - parseStart,
                            )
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
        if (gen == generation) cache.put(key, results)
        return results
    }
}

/** fpk 飞流直播缓存：进直播强制刷新不吃缓存，TTL 60 秒仅兜底设置页读取；偏好变更即失效。 */
internal object ZhiboCache {
    private val cache = app.fnstream.mobile.core.TimedCache<
        String, ZhiboResult>(
        maxEntries = 2, ttlMs = LiveRefreshPolicy.ZHIBO_CACHE_TTL_MS,
    )
    @Volatile private var generation = 0

    fun invalidate() {
        generation++
        cache.clear()
    }

    suspend fun load(
        api: FnApi,
        session: Session,
        force: Boolean = false,
    ): ZhiboResult {
        val gen = generation
        val key = session.base + "|" + session.token.hashCode()
        if (!force) cache.get(key)?.let { return it }
        val result = api.zhiboChannels(session)
        if (gen == generation) cache.put(key, result)
        return result
    }
}

/**
 * 直播频道总装（首页直达/直播页共用）：app 直接订阅 + fpk 飞流直播。
 * fpk 单独库勾选开才拉；分类以管理台勾选为准，app 不再过滤
 * （旧隐藏偏好忽略）；合并=同台线路合并去重，
 * 互切=两来源不混排（fpk 在前、订阅在后，直播页分组切换）。
 * 任一来源失败不拖另一来源；全空返回空表，不造假频道。
 */
internal suspend fun loadMergedLiveChannels(
    store: SessionStore,
    session: Session? = null,
    api: FnApi? = null,
    force: Boolean = false,
    // 首页进直播即入口：fpk 强制刷新，管理台改勾选立即生效
    forceFpk: Boolean = LiveRefreshPolicy.forceFpkOnEnterLive(),
): List<IptvChannel> {
    val prefs = store.loadZhiboPrefs()
    val subResults = LiveChannelCache.load(store, force)
    // 合并/过滤移出主线程（旧在调用方主线程跑，万线级冻结）
    val subChannels = withContext(Dispatchers.Default) {
        LiveAdFilter.filter(
            DirectSubCodec.mergeLiveChannels(
                subResults.map { it.sub to it.channels }
            )
        )
    }
    if (!prefs.enabled || session == null || api == null) return subChannels
    val fpk = runCatching { ZhiboCache.load(api, session, forceFpk) }
        .getOrNull()?.channels.orEmpty()
    val mergeStart = System.currentTimeMillis()
    val merged = withContext(Dispatchers.Default) {
        val shownFpk = LiveAdFilter.filter(fpk)
        when (prefs.mode) {
            LiveSourceMode.MERGE ->
                LiveSourceMerger.merge(shownFpk, subChannels)
            LiveSourceMode.SWITCH -> shownFpk + subChannels
        }
    }
    app.fnstream.mobile.core.Perf.recordParse(
        "直播合并", System.currentTimeMillis() - mergeStart,
    )
    return merged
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
    session: Session? = null,
    api: FnApi? = null,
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
    // 互切模式来源切换：fpk=飞流直播 sub=我的订阅；合并模式不显示
    var sourceTab by remember { mutableStateOf("fpk") }
    var zhiboMode by remember { mutableStateOf(store.loadZhiboPrefs().mode) }
    var zhiboEnabled by remember {
        mutableStateOf(store.loadZhiboPrefs().enabled)
    }
    var quickUrl by remember { mutableStateOf("") }
    var quickStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    // 1.0.4 去返回按钮：遥控返回键回上一页，初始焦点落「刷新订阅」
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }

    // 1.0.15 修直播加载竞态：刷新/订阅变更连发时旧加载
    // 后完成不覆盖新频道表
    val liveLoadGen = remember {
        app.fnstream.mobile.core.RequestGen()
    }
    suspend fun load(forceSub: Boolean = false, forceFpk: Boolean = false) {
        val gen = liveLoadGen.next()
        val liveSubs = subs.filter {
            it.enabled && it.kind == DirectSubKind.LIVE
        }
        val prefs = store.loadZhiboPrefs()
        zhiboMode = prefs.mode
        zhiboEnabled = prefs.enabled
        if (liveSubs.isEmpty() && !prefs.enabled) {
            channels = emptyList()
            statuses = emptyList()
            return
        }
        loading = true
        error = ""
        val results = LiveChannelCache.load(store, forceSub)
        val subChannels = withContext(Dispatchers.Default) {
            LiveAdFilter.filter(
                DirectSubCodec.mergeLiveChannels(
                    results.map { it.sub to it.channels }
                )
            )
        }
        val statusList = results.map { SubStatus(it.sub.name, it.status) }
            .toMutableList()
        var fpkChannels = emptyList<IptvChannel>()
        if (prefs.enabled) {
            if (session == null || api == null) {
                statusList += SubStatus("飞流直播", "未连接 NAS")
            } else {
                try {
                    val z = ZhiboCache.load(api, session, forceFpk)
                    fpkChannels = LiveAdFilter.filter(z.channels)
                    val distinct = fpkChannels.map { it.name }.distinct().size
                    statusList += SubStatus(
                        "飞流直播",
                        "$distinct 台/${fpkChannels.size} 线" +
                            if (z.probeText.isNotEmpty()) {
                                " · ${z.probeText}"
                            } else {
                                ""
                            },
                    )
                } catch (e: Exception) {
                    statusList += SubStatus(
                        "飞流直播",
                        "拉取失败：${e.message}（NAS 需装直播恢复版 fpk 并在管理台加直播订阅）",
                    )
                }
            }
        }
        if (!liveLoadGen.isCurrent(gen)) return
        val mergeStart = System.currentTimeMillis()
        val mergedChannels = withContext(Dispatchers.Default) {
            when (prefs.mode) {
                LiveSourceMode.MERGE ->
                    LiveSourceMerger.merge(fpkChannels, subChannels)
                LiveSourceMode.SWITCH -> fpkChannels + subChannels
            }
        }
        app.fnstream.mobile.core.Perf.recordParse(
            "直播合并", System.currentTimeMillis() - mergeStart,
        )
        // 互切默认落在有频道的来源
        if (prefs.mode == LiveSourceMode.SWITCH) {
            sourceTab = when {
                fpkChannels.isNotEmpty() && sourceTab == "fpk" -> "fpk"
                subChannels.isNotEmpty() && fpkChannels.isEmpty() -> "sub"
                else -> sourceTab
            }
        }
        if (!liveLoadGen.isCurrent(gen)) return
        channels = mergedChannels
        statuses = statusList
        if (channels.isEmpty()) {
            error = "没有可用频道：检查直播订阅地址，或在 NAS 管理台" +
                "「直播频道」加订阅等测活完成"
        }
        Diag.log(
            "live",
            "直播订阅 ${liveSubs.size} 条启用，飞流线 ${fpkChannels.size} 条，" +
                "合并频道线 ${channels.size} 条 mode=${prefs.mode}",
        )
        loading = false
        // 1.0.6 台标补齐：异步汇池订阅 EPG 的 channel icon，
        // 只回填缺台标频道，不阻塞首屏，失败静默
        val missing = channels.filter { it.logo.isEmpty() }
        val epgUrls = channels.map { it.epgUrl }
            .filter { it.isNotEmpty() }.distinct().take(4)
        if (missing.isNotEmpty() && epgUrls.isNotEmpty()) {
            scope.launch {
                val datas = epgUrls.mapNotNull { url ->
                    runCatching { EpgCache.load(url) }.getOrNull()
                }
                if (datas.isNotEmpty()) {
                    var filled = 0
                    val snapshot = channels
                    channels = withContext(Dispatchers.Default) {
                        app.fnstream.mobile.core
                        .borrowChannelLogos(snapshot.map { ch ->
                            if (ch.logo.isNotEmpty()) {
                                ch
                            } else {
                                val logo = datas.firstNotNullOfOrNull {
                                    it.logoFor(
                                        ch.tvgId, ch.tvgName, ch.name,
                                    ).ifEmpty { null }
                                }.orEmpty()
                                if (logo.isNotEmpty()) filled++
                                ch.copy(logo = logo)
                            }
                        })
                    }
                    Diag.log("live", "EPG 台标回填 $filled 个频道")
                }
            }
        }
    }

    // 进直播页强制刷新 fpk 分类/频道：管理台改勾选立即生效，不吃缓存
    LaunchedEffect(subs) {
        load(forceFpk = LiveRefreshPolicy.forceFpkOnEnterLive())
    }

    val sourceChannels = if (zhiboMode == LiveSourceMode.SWITCH &&
        zhiboEnabled
    ) {
        channels.filter {
            if (sourceTab == "fpk") it.source == "fpk" else it.source != "fpk"
        }
    } else {
        channels
    }
    val groups = remember(sourceChannels) {
        listOf("全部") + sourceChannels.map { it.group }.distinct()
    }
    val shown = if (group == "全部" || group !in groups) {
        sourceChannels
    } else {
        sourceChannels.filter { it.group == group }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                scope.launch { load(forceSub = true, forceFpk = true) }
            }, focusRequester = firstFocus)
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
        if (zhiboMode == LiveSourceMode.SWITCH && zhiboEnabled &&
            channels.isNotEmpty()
        ) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvChip(
                    "飞流直播",
                    selected = sourceTab == "fpk",
                    onClick = { sourceTab = "fpk"; group = "全部" },
                )
                TvChip(
                    "我的订阅",
                    selected = sourceTab == "sub",
                    onClick = { sourceTab = "sub"; group = "全部" },
                )
                Text(
                    "互切模式：上下换台只在当前来源内",
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            loading && channels.isEmpty() -> LoadingBox("正在拉取直播频道…")
            channels.isEmpty() -> Column(
                Modifier.fillMaxWidth().glass(20.dp).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "还没有可用直播频道。两条路任选：" +
                        "① NAS 管理台「直播频道」加订阅、测活后，设置里勾选" +
                        "「飞流直播单独库」直接对接；② 在设置「直接订阅」填" +
                        " m3u/txt 地址（如 fnIPTV 输出），或在下面快速添加。" +
                        "两者可合并（同台线路合并）或互切（分组切换）。",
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
                            LiveChannelCache.invalidate()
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
                focused -> Accent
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
    logo: String = "",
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
            color = if (focused) Accent else TextSub,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.width(56.dp),
        )
        ChannelLogo(
            name, logo,
            Modifier.width(64.dp).height(36.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            (if (current) "▶ " else "") + name,
            color = when {
                focused -> Color.White
                current -> Accent
                else -> Color(0xFFFFFFFF)
            },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 直播/点播统一底部菜单项（1.0.18 点播菜单与直播统一）：
 * 紧凑按钮、焦点白框，强调项黄字；focusId/onFocused 供
 * 点播菜单焦点恢复（弹层关闭回原按钮）。
 */
@Composable
fun LiveMenuButton(
    text: String,
    accent: Boolean = false,
    focusRequester: FocusRequester? = null,
    focusId: String = "",
    onFocused: (String) -> Unit = {},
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
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && focusId.isNotEmpty()) onFocused(focusId)
            }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (accent) Accent else Color.White,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
        )
    }
}

/** 直播播放记忆：去配置页返回后回到刚才频道。 */
private object LivePlayerMemory {
    var lastIndex: Int = -1
    var lastChannelKey: String = ""
}

/**
 * 台标组件（1.0.8 修重叠）：台标图独立位居中显示，加载成功后
 * 不再显示字标（透明底台标也不与字标叠）；无图/死链才字标兜底，
 * 加载中字标占位、图到即换，不空白不重叠。
 */
@Composable
fun ChannelLogo(
    name: String,
    logo: String,
    modifier: Modifier = Modifier,
) {
    var failed by remember(logo) { mutableStateOf(false) }
    var loaded by remember(logo) { mutableStateOf(false) }
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(Color(0x661C1C22)),
        contentAlignment = Alignment.Center,
    ) {
        if (logo.isEmpty() || failed || !loaded) {
            Text(
                app.fnstream.mobile.core.ChannelNameNormalizer.wordmark(name),
                color = TextSub,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
            )
        }
        if (logo.isNotEmpty() && !failed) {
            AsyncImage(
                model = logo,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                onState = { state ->
                    when (state) {
                        is coil.compose.AsyncImagePainter.State.Success ->
                            loaded = true
                        is coil.compose.AsyncImagePainter.State.Error ->
                            failed = true
                        else -> Unit
                    }
                },
                modifier = Modifier.fillMaxSize().padding(6.dp),
            )
        }
    }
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
                if (focused) Color.White else Color.Transparent,
                RoundedCornerShape(16.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChannelLogo(
            channel.name, channel.logo,
            Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        )
        Text(
            channel.name,
            color = if (focused) Accent else TextMain,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            channel.group +
                if (channel.source == "fpk") " · 飞流" else "",
            color = TextSub,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
        )
        if (channel.epgNow.isNotEmpty()) {
            Text(
                channel.epgNow,
                color = TextSub,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
            // 1.0.15 修「选台被记忆覆盖」：显式 startIndex 优先，
            // 记忆只在无指定时兜底（首页直达已算好上回下标传入）
            app.fnstream.mobile.core.LiveStartPolicy.resolve(
                startIndex = startIndex,
                channelCount = channels.size,
                memoryIndex = LivePlayerMemory.lastIndex,
                memoryMatches = LivePlayerMemory.lastChannelKey ==
                    channels.getOrNull(LivePlayerMemory.lastIndex)
                        ?.let { it.name + "\n" + it.url },
            ).coerceAtLeast(0)
        )
    }
    var error by remember { mutableStateOf("") }
    var buffering by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    // 1.0.4/1.0.17：进直播默认无菜单，底部菜单只有菜单键调出，OK 调地址列表
    var controlsVisible by remember { mutableStateOf(false) }
    var controlsFocused by remember { mutableStateOf(false) }
    var controlsInteraction by remember { mutableIntStateOf(0) }
    // 地址列表打开期间延后的自动切换（失败原因/硬解降级），关列表再执行
    var pendingAutoFailure by remember { mutableStateOf("") }
    var pendingDecodeDegrade by remember { mutableStateOf(false) }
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
    // 1.0.2 引擎回退（同点播）：手动切换出画面才保存偏好，
    // 失败自动切回上一个可播引擎，再不行逐个试其它引擎。
    var lastPlayableEngine by remember { mutableStateOf<PlayEngine?>(null) }
    var triedEngines by remember { mutableStateOf<Set<PlayEngine>>(emptySet()) }
    var manualEngineSwitch by remember { mutableStateOf(false) }
    // 1.0.14：4K/8K 直播自动切 EXO 硬解（不改用户引擎偏好，
    // 离开超高清台恢复偏好引擎）；playAt 内切引擎抑制 effect 重播
    var autoUhdExo by remember { mutableStateOf(false) }
    var suppressEngineReplay by remember { mutableStateOf(false) }
    var playableMarked by remember { mutableStateOf(false) }
    val nativeController = remember { NativeController() }
    var decoderName by remember { mutableStateOf("") }
    // 1.0.9 卡死看门狗：已试线路/进度停滞/缓冲起始/失败冷却
    var triedLines by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var lastProgressAt by remember { mutableStateOf(0L) }
    var lastPositionSec by remember { mutableStateOf(-1.0) }
    var bufferingSince by remember { mutableStateOf(0L) }
    var lastFailureAt by remember { mutableStateOf(0L) }
    fun currentUhd(): Boolean = channels.getOrNull(index)?.let {
        app.fnstream.mobile.core.LiveEnginePolicy.isUhd(it.name, it.group)
    } == true
    /** 实际硬/软（解码器回读）：MPV hwdec=no 即软解，未知为 null。 */
    fun actualHard(): Boolean? =
        app.fnstream.mobile.core.LiveEnginePolicy.actualHard(
            playEngine.label,
            if (playEngine == PlayEngine.EXO) decoderName
            else nativeController.decoder,
        )
    fun markEnginePlayable() {
        if (playableMarked) return
        playableMarked = true
        // 真实出画才算可播：清该引擎全部路径学习记录
        PlaybackPrefs.saveDecodePathRecords(
            context,
            DecodePolicy.recordSuccessEngine(
                PlaybackPrefs.decodePathRecords(context), playEngine.label,
            ),
        )
        lastPlayableEngine = playEngine
        manualEngineSwitch = false
        // 自动切的 EXO 不覆盖用户引擎偏好（离开 4K 台要恢复）
        if (!autoUhdExo) EnginePrefs.save(context, playEngine)
    }
    // 测量基线：直播 TTFF（换台/切线/切引擎每次 playAt 起算）
    var ttffStartedAt by remember { mutableStateOf(0L) }
    var hasFirstFrame by remember { mutableStateOf(false) }
    fun recordTtffOnce() {
        if (!hasFirstFrame && ttffStartedAt > 0) {
            app.fnstream.mobile.core.Perf.recordTtff(
                "直播", playEngine.label,
                System.currentTimeMillis() - ttffStartedAt,
            )
        }
        hasFirstFrame = true
    }
    fun switchEngineFallback(reason: String): Boolean {
        val uhd = currentUhd()
        val fallback = EngineFallback.next(
            playEngine, triedEngines, lastPlayableEngine,
            preferredOrder = if (uhd) {
                listOf(PlayEngine.EXO, PlayEngine.IJK, PlayEngine.MPV)
            } else null,
        ) ?: return false
        triedEngines = triedEngines + playEngine
        val excluded = DecodePolicy.isExcluded(
            PlaybackPrefs.decodePathRecords(context),
            DecodePolicy.pathKey(
                fallback.label, "", if (uhd) 3840 else 0, 0,
                DecodePolicy.isHard(decodeMode),
            ),
            System.currentTimeMillis(),
        )
        if (app.fnstream.mobile.core.LiveEnginePolicy.shouldSkipCandidate(
                fallback.label, uhd, DecodePolicy.isHard(decodeMode),
                excluded,
            )
        ) {
            Diag.log("live", "解码路径学习排除 ${fallback.label}，跳过")
            triedEngines = triedEngines + fallback
            return switchEngineFallback(reason)
        }
        reconnectHint = "$reason，自动切换引擎 ${fallback.label}…"
        Diag.log("live", "$reason 自动切换引擎 ${fallback.label}")
        manualEngineSwitch = false
        playEngine = fallback
        return true
    }
    var nativeNonce by remember { mutableIntStateOf(0) }
    var decodeDegraded by remember { mutableStateOf(false) }
    // 1.0.12 解码借鉴：翻转一次/隧道/重缓冲/lag 纠偏状态
    var flipUsed by remember { mutableStateOf(false) }
    var tunnelOn by remember {
        mutableStateOf(
            DecodePolicy.tunnelEnabled(
                PlaybackPrefs.tunnel(context),
                PlaybackPrefs.tunnelBlacklisted(context),
            )
        )
    }
    var rebufferCount by remember { mutableIntStateOf(0) }
    // 1.0.21 直播缓冲三批状态（1.0.22 基线）
    var bufferMode by remember {
        mutableStateOf(PlaybackPrefs.liveBufferMode(context))
    }
    val bufferProfile = app.fnstream.mobile.core.LiveBufferPolicy
        .profile(bufferMode)
    var bufferedAheadSec by remember { mutableStateOf(-1.0) }
    var waterGrowing by remember { mutableStateOf(false) }
    var lastWaterSec by remember { mutableStateOf(-1.0) }
    var lastWaterAt by remember { mutableStateOf(0L) }
    var downloadKbps by remember { mutableIntStateOf(0) }
    // 切解码/切引擎保留水位诊断快照（手动换台才清）
    var preservedWaterSec by remember { mutableStateOf(-1.0) }
    var preservedDownloadKbps by remember { mutableIntStateOf(0) }
    var waterPreservedAt by remember { mutableStateOf(0L) }
    fun preserveWaterDiag() {
        if (bufferedAheadSec > 0) {
            preservedWaterSec = bufferedAheadSec
        }
        if (downloadKbps > 0) preservedDownloadKbps = downloadKbps
        waterPreservedAt = System.currentTimeMillis()
    }
    var verdictReason by remember { mutableStateOf("") }
    var sameLineReconnects by remember { mutableIntStateOf(0) }
    var manifestReloads by remember { mutableIntStateOf(0) }
    var abrCapHeight by remember { mutableIntStateOf(0) }
    var rebuffersSinceDowngrade by remember { mutableIntStateOf(0) }
    var lastRebufferAt by remember { mutableStateOf(0L) }
    var lagSeekAttempts by remember { mutableIntStateOf(0) }
    var lagRebuildAttempts by remember { mutableIntStateOf(0) }
    var lagLastActionAt by remember { mutableStateOf(0L) }
    var lagPrevSec by remember { mutableStateOf(-1.0) }
    var lagPrevAt by remember { mutableStateOf(0L) }
    fun decodePathKey(engine: PlayEngine = playEngine): String {
        // 1.0.14 记账口径与排除检查一致：codec 统一空、分辨率桶
        // 用实际尺寸（黑屏无尺寸时 4K/8K 台按 3840 桶）、硬/软用
        // 实际回读（hwdec=no 记软解，不误排除硬解路径）
        val actualW = if (engine == PlayEngine.EXO) 0
            else nativeController.videoWidth
        val w = if (actualW > 0) actualW else if (currentUhd()) 3840 else 0
        return DecodePolicy.pathKey(
            engine.label, "", w, 0,
            actualHard() ?: DecodePolicy.isHard(decodeMode),
        )
    }
    fun recordDecodeFailure(reason: String) {
        // 只记解码真错误（1.0.19 网络阶段无首帧/缓冲/停滞是源卡，
        // 不污染解码路径学习）；实际硬/软未知时不记防误排除硬解
        val decodeRelated = app.fnstream.mobile.core.LiveStallPolicy
            .failureKind(
                reason, actualHard() == false,
                hasEnoughData = hasFirstFrame || bufferedAheadSec >= 1.0,
            ) ==
            app.fnstream.mobile.core.LiveStallPolicy.FailureKind.DECODE
        if (!decodeRelated || actualHard() == null) return
        PlaybackPrefs.saveDecodePathRecords(
            context,
            DecodePolicy.recordFailure(
                PlaybackPrefs.decodePathRecords(context),
                decodePathKey(), System.currentTimeMillis(),
            ),
        )
    }
    fun tryFlipDecode(raw: String): Boolean {
        // 已实际软解（hwdec=no）再翻转还是软解，直接走切引擎
        if (actualHard() == false) return false
        val stage = DecodePolicy.classify(raw)
        if (!DecodePolicy.shouldFlip(stage, flipUsed)) return false
        if (LiveOverlayPolicy.shouldDeferAutoSwitch(showChannelMenu)) {
            if (pendingAutoFailure.isEmpty()) {
                pendingDecodeDegrade = true
                reconnectHint = "地址列表打开中，自动切换已延后"
            }
            return true
        }
        flipUsed = true
        decodeDegraded = true
        preserveWaterDiag()
        decodeMode = DecodePolicy.toggleHardSoft(decodeMode)
        reconnectHint = "[${stage.label}阶段] 解码失败，硬软翻转重试" +
            "（${decodeMode.label}）…"
        Diag.log("live", "错误翻转硬软 -> ${decodeMode.label}")
        if (playEngine != PlayEngine.EXO) nativeNonce++
        return true
    }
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
    // 当前线路逐线头（1.0.13 EXTHTTP/VLCOPT/KODIPROP/管道参数，
    // 含 Origin/自定义头）：共享引用拦截器现读，切线即生效
    val lineHeaders = remember {
        java.util.concurrent.atomic.AtomicReference<Map<String, String>>(
            emptyMap(),
        )
    }
    // 当前线路 DRM 声明（KODIPROP license_*），会话管理器现读
    val lineDrm = remember {
        java.util.concurrent.atomic.AtomicReference<
            app.fnstream.mobile.core.DrmDecl?
        >(null)
    }
    // DV 路径同会话回退一次（1.0.13）
    val dvFallback = remember {
        app.fnstream.mobile.core.DvSessionFallback()
    }
    var dvPathText by remember { mutableStateOf("") }
    // 1.0.25 以 1.0.22 为基线：播放器按解码/隧道/缓冲档
    // 重建（1.0.24 不重建/分片缓存/预载/重试策略整套撤掉，
    // 只留证实无害的修复，逐项可回退，见修改清单）。
    // 指定解码器在建播放器时现读偏好，改后重进直播生效。
    val player = remember(decodeMode, tunnelOn, bufferMode) {
        val http = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val builder = chain.request().newBuilder()
                lineHeaders.get().forEach { (k, v) ->
                    builder.header(k, v)
                }
                chain.proceed(builder.build())
            }
            .addInterceptor(
                HlsAdInterceptor { PlaybackPrefs.hlsAdBlock(context) }
            )
            .build()
        val dataSourceFactory =
            androidx.media3.datasource.okhttp.OkHttpDataSource
                .Factory(http)
                .setUserAgent(PlaybackPrefs.userAgent(context))
        ExoPlayer.Builder(
            context, decodeRenderersFactory(context, decodeMode),
        )
            .applyTv4kDefaults(
                live = true,
                lastRebufferCount =
                    PlaybackPrefs.lastRebufferCount(context),
                bufferMode = bufferMode,
            )
            .setTrackSelector(tunnelingTrackSelector(context, tunnelOn))
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source
                    .DefaultMediaSourceFactory(dataSourceFactory)
                    .setDrmSessionManagerProvider(
                        DrmExo.sessionManagerProvider(
                            { lineDrm.get() }, dataSourceFactory,
                        )
                    ),
            )
            .build().apply { applyDecodeCap(context, decodeMode) }
    }
    // 清理 1.0.24 分片缓存残留（基线无此缓存，旧目录占空间
    // 且含过期清单/旧流字节；后台删，不挡起播）
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                java.io.File(context.cacheDir, "live-segments")
                    .deleteRecursively()
                java.io.File(
                    context.cacheDir, "live-segments-v125-cleaned",
                ).delete()
            }
        }
    }
    val playFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    val errorFocus = remember { FocusRequester() }
    LaunchedEffect(error) {
        if (error.isNotEmpty() && !showChannelMenu) {
            runCatching { errorFocus.requestFocus() }
        }
    }

    var reconnectJob by remember {
        mutableStateOf<kotlinx.coroutines.Job?>(null)
    }
    var lastSwitchAt by remember { mutableStateOf(0L) }
    fun playAt(i: Int, isReconnect: Boolean = false, showBanner: Boolean = true) {
        // 1.0.17：直播播放/切台/切线/重连不自动弹出底部菜单，
        // 只有菜单键才调出（进度条在菜单上方随菜单同显隐）
        controlsVisible =
            app.fnstream.mobile.core.LiveOverlayPolicy.controlsAfterPlayAt()
        if (channels.isEmpty()) return
        if (!isReconnect) {
            // 1.0.6 修手动切线后被旧重连定时器拽回/连按叠重建
            reconnectJob?.cancel()
            reconnectJob = null
            // 用户手动选台/切线优先：作废延后的自动切换
            pendingAutoFailure = ""
            pendingDecodeDegrade = false
            triedEngines = emptySet()
            triedLines = emptySet()
            manualEngineSwitch = false
            reconnectAttempt = 0
            reconnectHint = ""
            consecutiveFailures = 0
            autoAdvanceAttempt = 0
            sameLineReconnects = 0
            manifestReloads = 0
            abrCapHeight = 0
            rebuffersSinceDowngrade = 0
            verdictReason = ""
            flipUsed = false
            decodeDegraded = false
            lagSeekAttempts = 0
            lagRebuildAttempts = 0
            lagPrevSec = -1.0
            if (rebufferCount > 0) {
                PlaybackPrefs.saveLastRebufferCount(context, rebufferCount)
            }
            rebufferCount = 0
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
        // 1.0.14：4K/8K 直播优先 EXO 硬解（用户选软解时尊重软解；
        // 手动切过引擎的本台不抢，换台后重新按此口径）。
        // 离开超高清台恢复用户偏好引擎，不把自动选择写进偏好。
        if (!isReconnect) {
            val uhd = app.fnstream.mobile.core.LiveEnginePolicy
                .isUhd(ch.name, ch.group)
            if (uhd && playEngine != PlayEngine.EXO &&
                DecodePolicy.isHard(decodeMode)
            ) {
                suppressEngineReplay = true
                autoUhdExo = true
                playEngine = PlayEngine.EXO
                reconnectHint = "4K/8K 直播优先 EXO 硬解…"
                Diag.log("live", "超高清台自动切 EXO 硬解 ${ch.name}")
            } else if (!uhd && autoUhdExo) {
                autoUhdExo = false
                val pref = EnginePrefs.load(context)
                if (pref != playEngine) {
                    suppressEngineReplay = true
                    playEngine = pref
                    Diag.log("live", "离开超高清台恢复偏好引擎 ${pref.label}")
                }
            }
        }
        // OSD/首帧状态切台清零：不残留上一台分辨率/解码器/lag
        nativeController.videoWidth = 0
        nativeController.videoHeight = 0
        nativeController.decoder = ""
        nativeController.liveLagSec = -1.0
        nativeController.positionSec = 0.0
        nativeController.durationSec = 0.0
        decoderName = ""
        playableMarked = false
        lineHeaders.set(ch.effectiveHeaders())
        lineDrm.set(ch.drm)
        if (!isReconnect) {
            dvFallback.begin(app.fnstream.mobile.core.DvPath.NOT_DV)
            dvPathText = ""
        }
        if (ch.drm?.isDeclared == true && playEngine != PlayEngine.EXO) {
            reconnectHint = "本线带 DRM 声明（${ch.drm.type}），" +
                "仅 EXO 引擎可按声明授权，当前 ${playEngine.label} 可能播不了"
        }
        ttffStartedAt = System.currentTimeMillis()
        hasFirstFrame = false
        positionSec = 0.0
        durationSec = 0.0
        lastProgressAt = ttffStartedAt
        lastPositionSec = -1.0
        bufferingSince = ttffStartedAt
        // 切解码/切引擎/同台重连保留水位与下载诊断不归零，
        // 切回按保留水位判定；手动换台/切线才清零
        if (app.fnstream.mobile.core.LiveBufferPolicy
                .shouldClearWater(isReconnect)
        ) {
            bufferedAheadSec = -1.0
            waterGrowing = false
            lastWaterSec = -1.0
            downloadKbps = 0
            preservedWaterSec = -1.0
            preservedDownloadKbps = 0
            waterPreservedAt = 0L
            nativeController.bufferedAheadSec = -1.0
        } else {
            preserveWaterDiag()
            lastWaterSec = -1.0
            lastWaterAt = ttffStartedAt
        }
        triedLines = triedLines + index
        if (playEngine == PlayEngine.EXO) {
            val builder = ExoMediaItem.Builder().setUri(ch.url)
            // 基线口径（1.0.13 起）：format 声明优先于地址嗅探
            // 定 EXO mime（hls/dash/ism）；TS/渐进直链不给 mime
            // 走嗅探，不强制 mp2t（防容器不支持反复黑屏）
            val mime = when (ch.format.lowercase()) {
                "hls", "m3u8" -> "application/x-mpegURL"
                "dash", "mpd" -> "application/dash+xml"
                "ism" -> "application/vnd.ms-sstr+xml"
                else -> {
                    val path = ch.url.substringBefore('?')
                        .substringBefore('#').lowercase()
                    when {
                        path.endsWith(".m3u8") ->
                            "application/x-mpegURL"
                        path.endsWith(".mpd") ->
                            "application/dash+xml"
                        else -> null
                    }
                }
            }
            mime?.let { builder.setMimeType(it) }
            DrmExo.drmConfiguration(ch)?.let {
                builder.setDrmConfiguration(it)
            }
            // 7 HLS 直播边缘：目标偏移约 3 分片 + 倍速追赶
            builder.setLiveConfiguration(
                ExoMediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(bufferProfile.targetOffsetMs)
                    .setMinPlaybackSpeed(1.0f)
                    .setMaxPlaybackSpeed(bufferProfile.maxCatchupSpeed)
                    .build()
            )
            player.setMediaItem(builder.build())
            player.prepare()
            player.play()
        } else {
            player.pause()
            nativeNonce++
        }
        channelBanner = showBanner
    }
    /** 上下换台：跨类开=全部频道轮换，关=只在本分组内轮换。 */
    fun stepChannel(delta: Int) {
        val now = System.currentTimeMillis()
        if (now - lastSwitchAt < 250) return
        lastSwitchAt = now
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
        val now = System.currentTimeMillis()
        if (now - lastSwitchAt < 250) return
        lastSwitchAt = now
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
    fun handleFailure(reasonRaw: String) {
        if (error.isNotEmpty()) return
        val reason = if (reasonRaw.startsWith("[")) reasonRaw
            else DecodePolicy.stagedReason(reasonRaw)
        val nowMs = System.currentTimeMillis()
        // 冷却先于记账：看门狗 500ms 重复判定不能把一次失败
        // 记成多次、把路径学习刷到排除。1.0.25 例外：容器
        // 错误是播放器明确报错且无恢复任务在跑时不吃冷却
        // （旧版重连 2 秒后再错被 3 秒冷却吞掉，黑屏等看门狗
        // 20 秒才动，反复黑屏）；已有恢复任务时一律不重复排。
        val containerError = app.fnstream.mobile.core.LiveStallPolicy
            .isContainerError(reason)
        if (reconnectJob?.isActive == true) return
        if (nowMs - lastFailureAt < 3_000 && !containerError) return
        lastFailureAt = nowMs
        recordDecodeFailure(reason)
        // OK 地址列表优先于自动切换：列表打开期间失败只登记延后，
        // 不换台/切线/换引擎抢焦点关列表，关列表后再处理。
        if (LiveOverlayPolicy.shouldDeferAutoSwitch(showChannelMenu)) {
            if (pendingAutoFailure.isEmpty() && !pendingDecodeDegrade) {
                pendingAutoFailure = reason
                reconnectHint = "地址列表打开中，自动切换已延后"
                Diag.log("live", "地址列表打开中，自动切换延后：$reason")
            }
            return
        }
        if (!hasFirstFrame) {
            app.fnstream.mobile.core.Perf
                .recordTtffFailure("直播", playEngine.label)
        }
        // 1.0.19 分阶段恢复（参考 FongMi 只借思路）：网络/源卡
        // 不切解码引擎，先同台未试线路、再重连/慢换台；只有
        // 解码真错误（解码器报错/格式不支持/软解黑屏）才切引擎。
        verdictReason = reason
        val kind = app.fnstream.mobile.core.LiveStallPolicy
            .failureKind(
                reason, actualHard() == false,
                hasEnoughData = hasFirstFrame || bufferedAheadSec >= 1.0,
            )
        val sameNameIdx = channels.indices.filter {
            channels[it].name == channels.getOrNull(index)?.name
        }
        val untried = sameNameIdx.filter { it !in triedLines }
        val enginesLeft = EngineFallback.next(
            playEngine, triedEngines, lastPlayableEngine,
            preferredOrder = if (currentUhd()) {
                listOf(PlayEngine.EXO, PlayEngine.IJK, PlayEngine.MPV)
            } else null,
        ) != null
        // 1.0.25 容器不支持快速恢复：同线重连必再错，不走
        // 源卡同台重连；先换引擎（FFmpeg 嗅探面宽），引擎
        // 试完切同台未试线路，都没有停本台明示。不反复黑屏。
        if (containerError) {
            when (app.fnstream.mobile.core.LiveStallPolicy
                .containerRecovery(enginesLeft, untried.size)) {
                app.fnstream.mobile.core.LiveStallPolicy.Recovery
                    .SWITCH_ENGINE -> {
                    if (playEngine == PlayEngine.EXO) {
                        runCatching { player.stop() }
                    }
                    if (switchEngineFallback(
                            "容器不支持，快速换引擎",
                        )
                    ) return
                }
                app.fnstream.mobile.core.LiveStallPolicy.Recovery
                    .SWITCH_LINE -> {
                    reconnectHint = "容器不支持，快速切换同台线路…"
                    Diag.log("live", "容器不支持切同台线路")
                    if (playEngine == PlayEngine.EXO) {
                        runCatching { player.stop() }
                    }
                    val target = untried.first()
                    val fromIndex = index
                    reconnectJob = reconnectScope.launch {
                        delay(300)
                        if (error.isEmpty() && index == fromIndex) {
                            triedEngines = emptySet()
                            sameLineReconnects = 0
                            playAt(target, isReconnect = true)
                        }
                    }
                    return
                }
                else -> {
                    error = "本台容器不支持，三引擎与同台线路" +
                        "已试完。可上下换台或左右切线。"
                    reconnectHint = ""
                    return
                }
            }
        }
        // 8K/4K 软解停滞/黑屏且当前是软解档：直接切回硬解
        // 同台恢复（保留水位诊断），不降档、不换台、不等
        // 30 秒久缓冲；已是硬解档但实际软解则走切引擎
        if (("软解停滞" in reason || "软解黑屏" in reason) &&
            decodeMode == DecodeMode.SOFTWARE
        ) {
            preserveWaterDiag()
            decodeMode = DecodeMode.HARDWARE_FIRST
            decodeDegraded = false
            DecodePrefs.save(context, decodeMode)
            reconnectHint = "软解停滞，已切回硬件解码同台恢复…"
            Diag.log("live", "软解停滞切回硬解 $reason")
            if (playEngine != PlayEngine.EXO) {
                ttffStartedAt = System.currentTimeMillis()
                hasFirstFrame = false
                buffering = true
                bufferingSince = ttffStartedAt
                lastProgressAt = ttffStartedAt
                lastPositionSec = -1.0
                nativeNonce++
            }
            return
        }
        when (app.fnstream.mobile.core.LiveStallPolicy.recoveryFor(
            kind, enginesLeft, untried.size, true,
            sameLineReconnectsLeft =
                app.fnstream.mobile.core.LiveBufferPolicy
                    .SAME_LINE_RECONNECTS - sameLineReconnects,
        )) {
            // 3 同台原地重连（退避 2s/5s，刷新清单跳直播边缘）
            app.fnstream.mobile.core.LiveStallPolicy.Recovery
                .RECONNECT_SAME -> {
                sameLineReconnects++
                val attempt = sameLineReconnects
                reconnectHint = "$reason，同台重连" +
                    "（$attempt/${app.fnstream.mobile.core
                        .LiveBufferPolicy.SAME_LINE_RECONNECTS}）…"
                Diag.log("live", "源卡同台重连 attempt=$attempt")
                val atIndex = index
                reconnectJob = reconnectScope.launch {
                    delay(
                        app.fnstream.mobile.core.LiveBufferPolicy
                            .reconnectDelayMs(attempt)
                    )
                    if (error.isEmpty() && index == atIndex) {
                        playAt(atIndex, isReconnect = true)
                    }
                }
                return
            }
            app.fnstream.mobile.core.LiveStallPolicy.Recovery.SWITCH_ENGINE -> {
                if (playEngine == PlayEngine.EXO) {
                    runCatching { player.stop() }
                }
                if (switchEngineFallback(reason)) return
            }
            app.fnstream.mobile.core.LiveStallPolicy.Recovery.SWITCH_LINE -> {
                reconnectHint = "$reason，自动切换同台线路…"
                Diag.log("live", "卡死自动切同台线路")
                if (playEngine == PlayEngine.EXO) {
                    runCatching { player.stop() }
                }
                val target = untried.first()
                val fromIndex = index
                reconnectJob = reconnectScope.launch {
                    delay(500)
                    if (error.isEmpty() && index == fromIndex) {
                        triedEngines = emptySet()
                        sameLineReconnects = 0
                        playAt(target, isReconnect = true)
                    }
                }
                return
            }
            app.fnstream.mobile.core.LiveStallPolicy.Recovery.GIVE_UP -> {
                if (kind == app.fnstream.mobile.core.LiveStallPolicy
                        .FailureKind.NETWORK_SOURCE
                ) {
                    // 3 同台全失败停在本台等按键，不跑台
                    error = "$reason，本台线路已试完。" +
                        "可重试、上下换台或左右切线。"
                    reconnectHint = ""
                    return
                }
            }
            else -> Unit
        }
        consecutiveFailures++
        // 网络/源卡最多连换 5 台、重连等 4 秒、换台等 2.5 秒，
        // 不急着跑台；解码真错误保持原上限与快节奏
        val networkKind = kind ==
            app.fnstream.mobile.core.LiveStallPolicy.FailureKind
                .NETWORK_SOURCE
        val cap = app.fnstream.mobile.core.LiveStallPolicy
            .autoAdvanceCap(kind, channels.size)
        when {
            consecutiveFailures <= 1 -> {
                reconnectHint = "$reason，正在重连本台…"
                Diag.log("live", "直播失败重连本台 kind=$kind")
                val atIndex = index
                reconnectJob = reconnectScope.launch {
                    delay(
                        if (networkKind) {
                            app.fnstream.mobile.core.LiveStallPolicy
                                .NETWORK_RECONNECT_DELAY_MS
                        } else {
                            1500
                        }
                    )
                    if (error.isEmpty() && index == atIndex) {
                        playAt(atIndex, isReconnect = true)
                    }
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
                val fromIndex = index
                reconnectJob = reconnectScope.launch {
                    delay(
                        if (networkKind) {
                            app.fnstream.mobile.core.LiveStallPolicy
                                .NETWORK_ADVANCE_DELAY_MS
                        } else {
                            800
                        }
                    )
                    if (error.isEmpty() && index == fromIndex) {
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
    /**
     * 关闭地址列表：焦点回根节点/菜单，并执行列表打开期间延后的
     * 自动切换（用户已手动选台时延后项已被 playAt 清掉，不执行）。
     */
    fun closeChannelMenu() {
        showChannelMenu = false
        if (controlsVisible) {
            runCatching { playFocus.requestFocus() }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
        val pending = pendingAutoFailure
        val degrade = pendingDecodeDegrade
        pendingAutoFailure = ""
        pendingDecodeDegrade = false
        when {
            degrade -> {
                flipUsed = true
                decodeDegraded = true
                preserveWaterDiag()
                decodeMode = DecodePolicy.toggleHardSoft(decodeMode)
                reconnectHint = "解码失败，硬软翻转重试（${decodeMode.label}）…"
                Diag.log("live", "关列表后执行延后的硬软翻转")
                if (playEngine != PlayEngine.EXO) nativeNonce++
            }
            pending.isNotEmpty() -> handleFailure(pending)
        }
    }

    // 长时间缓冲兜底：与缓冲档久缓冲阈值同步，水位在涨不判
    // （主判定在进度轮询的水位看门狗，此处只兜底防漏判）
    LaunchedEffect(buffering, index) {
        if (buffering && error.isEmpty()) {
            delay(bufferProfile.bufferingMs)
            if (buffering && error.isEmpty() && !waterGrowing) {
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
                if (state == Player.STATE_BUFFERING && hasFirstFrame) {
                    rebufferCount++
                    rebuffersSinceDowngrade++
                    lastRebufferAt = System.currentTimeMillis()
                    PlaybackPrefs.saveLastRebufferCount(context, rebufferCount)
                    // 6 ABR 降档优先于换线：缓冲 2 次先降一档；
                    // 11 UHD 台默认不降（电视 8K 很稳不误伤），
                    // 仅水位持续低且下载明显低于码率才降至
                    // 不低于 1080
                    if (app.fnstream.mobile.core.LiveBufferPolicy
                            .shouldDowngrade(
                                rebuffersSinceDowngrade, currentUhd(),
                                bufferedAheadSec, downloadKbps,
                                (player.videoFormat?.bitrate ?: 0) / 1000,
                            )
                    ) {
                        val curH = player.videoFormat?.height ?: 0
                        val cap = app.fnstream.mobile.core
                            .LiveBufferPolicy.downgradeCapHeight(
                                if (abrCapHeight > 0) abrCapHeight
                                else curH,
                                uhd = currentUhd(),
                            )
                        if (cap > 0) {
                            abrCapHeight = cap
                            rebuffersSinceDowngrade = 0
                            player.trackSelectionParameters =
                                player.trackSelectionParameters
                                    .buildUpon()
                                    .setMaxVideoSize(3840, cap)
                                    .build()
                            reconnectHint =
                                "缓冲频繁，已降档到 ${cap}p 保流畅…"
                            Diag.log("live", "ABR 降档 cap=${cap}p")
                        }
                    }
                }
                buffering = state == Player.STATE_BUFFERING
                // 1.0.14：READY/位置前进不等于出画（软解黑屏位置
                // 照样走）；首帧以视频尺寸出现为准，轮询里统一判定
                if (state == Player.STATE_READY) {
                    reconnectAttempt = 0
                }
                if (state == Player.STATE_ENDED) {
                    handleFailure("直播流结束")
                }
            }

            override fun onTracksChanged(
                tracks: androidx.media3.common.Tracks,
            ) {
                // 6 画质锁最高只管点播，直播自适应不锁档
                if (!app.fnstream.mobile.core.LiveBufferPolicy
                        .liveQualityAdaptive()
                ) {
                    HiFiProbe.applyQualityLock(
                        player, tracks,
                        PlaybackPrefs.qualityLock(context),
                    )
                }
                // DV 路径判定（1.0.13）：整次只选一条路径，
                // 原生→P8.1转换（无组件跳过）→HDR10基底层选轨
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
                Diag.log("live", "直播播放失败 ${e.errorCodeName}")
                // DV 原生/转换失败：同会话回退 HDR10 基底层一次
                val dvNext = dvFallback.onFailure()
                if (dvNext != null) {
                    dvPathText = "杜比视界原生失败，已回退 HDR10 基底层（同会话一次）"
                    reconnectHint = dvPathText
                    player.trackSelectionParameters =
                        player.trackSelectionParameters.buildUpon()
                            .setPreferredVideoMimeType(MimeTypes.VIDEO_H265)
                            .build()
                    playAt(index, isReconnect = true)
                    return
                }
                // 7 清单过期只重拉清单不重建播放器（最多 2 次）
                val isHls = channels.getOrNull(index)?.let {
                    it.format == "hls" || it.url.contains(".m3u8", true)
                } == true
                if (app.fnstream.mobile.core.LiveBufferPolicy
                        .shouldReloadPlaylist(
                            e.errorCodeName, manifestReloads, isHls,
                        )
                ) {
                    manifestReloads++
                    reconnectHint = "直播清单过期，正在重拉清单…"
                    Diag.log("live", "HLS 清单重拉 attempt=$manifestReloads")
                    player.prepare()
                    player.play()
                    return
                }
                if (!tryFlipDecode(e.errorCodeName + " " + (e.message ?: ""))) {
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
            // 1.0.9 卡死看门狗：进度前进即刷新，停滞/无首帧/久缓冲
            // 判定卡死走切引擎→切线→换台，不等解码器冻结 UI。
            val nowMs = System.currentTimeMillis()
            // 1.0.12 lag 纠偏：跳边缘一次→重建会话，上限+冷却
            if (playEngine == PlayEngine.EXO &&
                player.currentLiveOffset !=
                androidx.media3.common.C.TIME_UNSET
            ) {
                val lagSec = player.currentLiveOffset / 1000.0
                val growth = if (lagPrevSec >= 0 && nowMs > lagPrevAt) {
                    (lagSec - lagPrevSec) * 1000.0 / (nowMs - lagPrevAt)
                } else 0.0
                lagPrevSec = lagSec
                lagPrevAt = nowMs
                when (DecodePolicy.lagAction(
                    lagSec, growth, lagSeekAttempts, lagRebuildAttempts,
                    if (lagLastActionAt == 0L) Long.MAX_VALUE
                    else nowMs - lagLastActionAt,
                )) {
                    DecodePolicy.LagAction.SEEK_EDGE -> {
                        lagSeekAttempts++
                        lagLastActionAt = nowMs
                        Diag.log("live", "lag 纠偏跳直播边缘 lag=${lagSec}s")
                        runCatching { player.seekToDefaultPosition() }
                    }
                    DecodePolicy.LagAction.REBUILD -> {
                        lagRebuildAttempts++
                        lagLastActionAt = nowMs
                        Diag.log("live", "lag 纠偏重建会话 lag=${lagSec}s")
                        playAt(index, isReconnect = true)
                    }
                    DecodePolicy.LagAction.NONE -> Unit
                }
                // 帧率仅无缝匹配
                DecodePolicy.seamlessFrameRate(
                    player.videoFormat?.frameRate ?: 0f,
                    PlaybackPrefs.frameRateSeamless(context),
                )?.let { fps ->
                    runCatching {
                        val view = player.javaClass
                            .getMethod("getVideoSurfaceView")
                            .invoke(player) as? android.view.SurfaceView
                        view?.holder?.surface?.setFrameRate(
                            fps,
                            android.view.Surface
                                .FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                            android.view.Surface
                                .CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                        )
                    }
                }
                // 隧道黑屏：位置走但无画面尺寸，关隧道拉黑重试
                if (DecodePolicy.tunnelBlackScreen(
                        tunnelOn, isPlaying, positionSec,
                        player.videoSize.width,
                        nowMs - ttffStartedAt,
                    )
                ) {
                    Diag.log("live", "隧道黑屏判定，关隧道重试")
                    PlaybackPrefs.saveTunnelBlacklisted(context, true)
                    tunnelOn = false
                    reconnectHint = "隧道黑屏，已关隧道重试…"
                }
            }
            if (positionSec > lastPositionSec + 0.2) {
                lastPositionSec = positionSec
                lastProgressAt = nowMs
            }
            // 1 缓冲水位实测：EXO bufferedPosition-位置，
            // 原生引擎 controller 水位（MPV cache/IJK 时长差）
            val ahead = if (playEngine == PlayEngine.EXO) {
                ((player.bufferedPosition - player.currentPosition)
                    .coerceAtLeast(0)) / 1000.0
            } else nativeController.bufferedAheadSec
            // 切解码/引擎后新播放器实测从 0 起：宽限期内显示
            // 保留水位（衰减）与保留下载，不归零；实测追上接管
            val preserveElapsed = if (waterPreservedAt > 0) {
                (nowMs - waterPreservedAt) / 1000.0
            } else Double.MAX_VALUE
            if (ahead >= 0) {
                val dt = (nowMs - lastWaterAt) / 1000.0
                if (lastWaterSec >= 0 && dt > 0) {
                    val delta = ahead - lastWaterSec
                    waterGrowing = delta > 0.05
                    val br = if (playEngine == PlayEngine.EXO) {
                        (player.videoFormat?.bitrate ?: 0) / 1000
                    } else 0
                    downloadKbps = app.fnstream.mobile.core
                        .LiveBufferPolicy.displayedDownloadKbps(
                            app.fnstream.mobile.core.LiveBufferPolicy
                                .estimateDownloadKbps(
                                    br, delta, dt,
                                    isPlaying && !buffering,
                                ),
                            preservedDownloadKbps, preserveElapsed,
                        )
                }
                bufferedAheadSec = app.fnstream.mobile.core
                    .LiveBufferPolicy.displayedWater(
                        ahead, preservedWaterSec, preserveElapsed,
                    )
                lastWaterSec = ahead
                lastWaterAt = nowMs
            } else {
                waterGrowing = false
                bufferedAheadSec = app.fnstream.mobile.core
                    .LiveBufferPolicy.displayedWater(
                        ahead, preservedWaterSec, preserveElapsed,
                    )
            }
            // 7 倍速追赶直播边缘（EXO，缓冲中不追）
            if (playEngine == PlayEngine.EXO && hasFirstFrame &&
                !buffering && player.currentLiveOffset !=
                androidx.media3.common.C.TIME_UNSET
            ) {
                val lag = player.currentLiveOffset / 1000.0
                val want = app.fnstream.mobile.core.LiveBufferPolicy
                    .catchupSpeed(lag, bufferMode)
                if (kotlin.math.abs(
                        player.playbackParameters.speed - want,
                    ) > 0.01f
                ) {
                    runCatching { player.setPlaybackSpeed(want) }
                }
            }
            // 6 ABR 稳定 60 秒升回一档
            if (abrCapHeight > 0 && !buffering && isPlaying &&
                lastRebufferAt > 0 &&
                nowMs - lastRebufferAt >=
                app.fnstream.mobile.core.LiveBufferPolicy
                    .ABR_RECOVER_STABLE_MS
            ) {
                val up = app.fnstream.mobile.core.LiveBufferPolicy
                    .upgradeCapHeight(abrCapHeight)
                abrCapHeight = up
                lastRebufferAt = nowMs
                if (playEngine == PlayEngine.EXO) {
                    player.trackSelectionParameters =
                        player.trackSelectionParameters.buildUpon()
                            .setMaxVideoSize(
                                3840, if (up > 0) up else Int.MAX_VALUE,
                            ).build()
                }
                Diag.log("live", "ABR 升档 cap=${up}p")
            }
            // 真实首帧：当前台视频尺寸出现才算出画。MPV hwdec=no
            // 黑屏时位置/音频在走但无尺寸，看门狗据此快速切走。
            val frameW = if (playEngine == PlayEngine.EXO) {
                // EXO 软解黑屏时轨道格式宽已知，只认实际渲染尺寸；
                // 硬解时格式宽可作隧道模式下尺寸不报的兜底
                if (actualHard() == false) player.videoSize.width
                else maxOf(
                    player.videoSize.width,
                    player.videoFormat?.width ?: 0,
                )
            } else nativeController.videoWidth
            // 4K/8K 台实际软解不算出画成功（hwdec=no 黑屏/卡顿，
            // 轨道宽已知也会误判）：看门狗 3 秒切硬解引擎；
            // 其它引擎都试过、软解是最后兜底时才接受
            val softUhd = actualHard() == false && currentUhd() &&
                !PlayEngine.entries.filter { it != playEngine }
                    .all { it in triedEngines }
            if (!hasFirstFrame && frameW > 0 && !softUhd) {
                recordTtffOnce()
                markEnginePlayable()
                reconnectAttempt = 0
                reconnectHint = ""
                consecutiveFailures = 0
                autoAdvanceAttempt = 0
                sameLineReconnects = 0
                manifestReloads = 0
                pendingAutoFailure = ""
                pendingDecodeDegrade = false
                Diag.log(
                    "live",
                    "直播出画 ${playEngine.label} ${frameW}px " +
                        "decoder=" + if (playEngine == PlayEngine.EXO) {
                            decoderName
                        } else nativeController.decoder,
                )
            }
            if (buffering) {
                if (bufferingSince <= 0) bufferingSince = nowMs
            } else {
                bufferingSince = 0L
            }
            if (error.isEmpty() && !showChannelMenu) {
                val verdict = app.fnstream.mobile.core.LiveStallPolicy
                    .verdict(
                        nowMs, ttffStartedAt, hasFirstFrame, buffering,
                        bufferingSince, lastProgressAt,
                        pausedByUser = !isPlaying && hasFirstFrame &&
                            !buffering && controlsVisible,
                        noFirstFrameMs = if (
                            actualHard() == false ||
                            decodeMode == DecodeMode.SOFTWARE
                        ) {
                            app.fnstream.mobile.core.LiveStallPolicy
                                .NO_FIRST_FRAME_SOFT_MS
                        } else if (currentUhd()) {
                            minOf(
                                bufferProfile.noFirstFrameMs,
                                app.fnstream.mobile.core.LiveStallPolicy
                                    .NO_FIRST_FRAME_UHD_MS,
                            )
                        } else bufferProfile.noFirstFrameMs,
                        bufferingMs = bufferProfile.bufferingMs,
                        positionStallMs = bufferProfile.positionStallMs,
                        bufferedAheadSec = bufferedAheadSec,
                        waterGrowing = waterGrowing,
                        softActual = actualHard() == false ||
                            decodeMode == DecodeMode.SOFTWARE,
                        uhd = currentUhd(),
                    )
                if (verdict != app.fnstream.mobile.core.LiveStallPolicy
                        .Verdict.OK
                ) {
                    Diag.log("live", "看门狗判定卡死 $verdict")
                    val softUhd = (actualHard() == false ||
                        decodeMode == DecodeMode.SOFTWARE) &&
                        currentUhd()
                    handleFailure(
                        when (verdict) {
                            app.fnstream.mobile.core.LiveStallPolicy
                                .Verdict.NO_FIRST_FRAME ->
                                if (actualHard() == false) {
                                    "软解黑屏无首帧超时"
                                } else "无首帧超时"
                            app.fnstream.mobile.core.LiveStallPolicy
                                .Verdict.BUFFERING ->
                                if (softUhd) "软解停滞水位不涨"
                                else "长时间缓冲"
                            else ->
                                if (softUhd) "软解停滞画面停住"
                                else "画面停滞"
                        },
                    )
                }
            }
        }
    }
    // 首进直播自动播当前频道（播放器重建时同台重播，基线口径）
    LaunchedEffect(player) {
        // 首进直播只播画面：无菜单、无地址列表、无频道浮层
        playAt(index, isReconnect = started, showBanner = started)
        started = true
    }
    // 引擎切换后用新引擎重播当前频道（首进不重复触发）
    var engineStarted by remember { mutableStateOf(false) }
    LaunchedEffect(playEngine) {
        if (engineStarted && !suppressEngineReplay) {
            decodeDegraded = false
            playAt(index, isReconnect = true)
        }
        suppressEngineReplay = false
        engineStarted = true
    }
    // 焦点落点：菜单开落播放按钮，菜单/列表都关落根节点（方向键换台切线）
    LaunchedEffect(controlsVisible, showChannelMenu, showEpg) {
        if (showChannelMenu || showEpg) return@LaunchedEffect
        if (controlsVisible) {
            runCatching { playFocus.requestFocus() }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
    }
    // 菜单自动隐藏：有浮层不隐藏，菜单内有按键就重新计时，
    // 旧计时不误杀刚打开的菜单/列表（LiveOverlayPolicy）。
    LaunchedEffect(
        controlsVisible, isPlaying, showChannelMenu, showEpg,
        trackFilter, controlsInteraction,
    ) {
        if (!controlsVisible) return@LaunchedEffect
        val generation = controlsInteraction
        delay(6000)
        if (LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = controlsVisible,
                channelMenuOpen = showChannelMenu,
                epgOpen = showEpg,
                trackOpen = trackFilter != 0,
                isPlaying = isPlaying,
                scheduledGeneration = generation,
                currentGeneration = controlsInteraction,
            )
        ) {
            controlsVisible = false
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
            showChannelMenu -> closeChannelMenu()
            showEpg -> {
                showEpg = false
                runCatching { rootFocus.requestFocus() }
            }
            trackFilter != 0 -> trackFilter = 0
            showInfo -> showInfo = false
            error.isNotEmpty() -> onBack()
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
                if (controlsVisible) controlsInteraction++
                val overlayOpen = showChannelMenu || showEpg ||
                    trackFilter != 0
                when (event.key.nativeKeyCode) {
                    // 菜单键（含部分盒子映射 BUTTON_MODE）
                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_BUTTON_MODE -> {
                        when {
                            showChannelMenu -> {
                                closeChannelMenu()
                                controlsVisible = true
                            }
                            overlayOpen -> {
                                showEpg = false
                                trackFilter = 0
                                controlsVisible = !controlsVisible
                            }
                            else -> controlsVisible = !controlsVisible
                        }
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
                        if (showEpg) controlsVisible = false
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
                        when (
                            LiveOverlayPolicy.okAction(
                                channelMenuOpen = showChannelMenu,
                                epgOpen = showEpg,
                                trackOpen = trackFilter != 0,
                                controlsVisible = controlsVisible,
                                controlsFocused = controlsFocused,
                            )
                        ) {
                            LiveOverlayPolicy.OkAction.CLOSE_EPG -> {
                                showEpg = false
                                runCatching { rootFocus.requestFocus() }
                                true
                            }
                            // 列表/轨道行、菜单按钮：交给聚焦控件激活
                            LiveOverlayPolicy.OkAction.ACTIVATE_FOCUSED ->
                                false
                            LiveOverlayPolicy.OkAction.OPEN_CHANNEL_LIST -> {
                                // 单击 OK 调出直播地址列表（左分类右频道），
                                // 同时收起底部菜单，只显示被调用的列表
                                menuGroup = channel?.group ?: "全部"
                                controlsVisible = false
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
                    headers = channel?.effectiveHeaders().orEmpty(),
                    decodeMode = decodeMode,
                    startSec = 0.0,
                    speed = 1.0f,
                    controller = nativeController,
                    onBuffering = { buffering = it },
                    // FILE_LOADED/onPlaying 不等于出画（hwdec=no
                    // 黑屏也会报播放中），首帧判定在轮询统一做
                    onPlaying = { isPlaying = it },
                    onError = { msg ->
                        buffering = false
                        if (!tryFlipDecode(msg)) handleFailure(msg)
                    },
                    onEnded = { handleFailure("直播流结束") },
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer { scaleX = if (mirror) -1f else 1f },
                    live = true,
                    bufferMode = bufferMode,
                )
            }
        }
        if (buffering && error.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(10.dp))
                    // 2 等待时显缓冲秒数/水位，不黑屏装死
                    Text(
                        (if (hasFirstFrame) "缓冲中" else
                            "正在打开 ${channel?.name.orEmpty()}") +
                            if (bufferedAheadSec >= 0) {
                                " · 水位 %.1f 秒".format(bufferedAheadSec)
                            } else "",
                        color = TextMain,
                    )
                }
            }
        }
        if (error.isNotEmpty()) {
            Box(
                Modifier.fillMaxSize().background(Color(0xB3141418)).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, color = TextMain)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton(
                            "重试", onClick = { playAt(index) },
                            focusRequester = errorFocus,
                        )
                        TvButton("下一台", onClick = { playAt(index + 1) })
                    }
                    Text("按遥控返回键回上一页", color = TextSub)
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
                        .background(Color(0xCC141418))
                        .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChannelLogo(
                            channel?.name.orEmpty(),
                            channel?.logo.orEmpty(),
                            Modifier.width(72.dp).height(40.dp),
                        )
                        Spacer(Modifier.width(14.dp))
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
                    }
                    Text(
                        "${channel?.group.orEmpty()} · " +
                            (if (channel?.source == "fpk") {
                                "飞流直播"
                            } else {
                                "我的订阅"
                            }) +
                            " · 共 ${channels.size} 台 · " +
                            "上下换台 左右切线 OK频道列表 菜单键菜单" +
                            if (channel?.epgNow?.isNotEmpty() == true) {
                                "\n正在播：${channel.epgNow}" +
                                    if (channel.epgNext.isNotEmpty()) {
                                        " · 下一：${channel.epgNext}"
                                    } else {
                                        ""
                                    }
                            } else {
                                ""
                            },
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
                        .background(Color(0xE6141418))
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
                                    color = Accent,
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
        // 直播 OSD 诊断（开关在播放设置）：实际解码器/分辨率/
        // live lag/硬解4K还是降档判定，左上角小字常显
        if (PlaybackPrefs.osdDiag(context) && error.isEmpty()) {
            val osdW = if (playEngine == PlayEngine.EXO) {
                player.videoSize.width
            } else nativeController.videoWidth
            val osdH = if (playEngine == PlayEngine.EXO) {
                player.videoSize.height
            } else nativeController.videoHeight
            val osdDecoder = if (playEngine == PlayEngine.EXO) {
                DecodeSelect.describe(decoderName)
            } else nativeController.decoder.ifEmpty { "初始化中" }
            val lagSec = if (playEngine == PlayEngine.EXO) {
                val off = player.currentLiveOffset
                if (off == androidx.media3.common.C.TIME_UNSET) {
                    -1.0
                } else off / 1000.0
            } else nativeController.liveLagSec
            Box(
                Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.TopStart,
            ) {
                Column(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(Color(0xB3000000))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        "OSD ${playEngine.label} · $osdDecoder",
                        color = Color.White,
                    )
                    Text(
                        "分辨率 " + app.fnstream.mobile.core
                            .LiveEnginePolicy.resolutionLabel(
                                if (hasFirstFrame) osdW else 0,
                                if (hasFirstFrame) osdH else 0,
                            ) +
                            if (hasFirstFrame && osdW > 0) {
                                " · " + app.fnstream.mobile.core
                                    .DecodeCapability.verdict(
                                        osdW, osdH, osdDecoder,
                                        DecodeCapProbe.cap(context),
                                    )
                            } else " · 打开中",
                        color = Color.White,
                    )
                    Text(
                        (if (app.fnstream.mobile.core.DecodeCapability
                                .isLive(
                                    durationSec,
                                    playEngine == PlayEngine.EXO &&
                                        player.isCurrentMediaItemLive,
                                )
                        ) "直播" else "点播") + " · live lag " +
                            if (lagSec >= 0) {
                            "%.1fs".format(lagSec)
                        } else "未知",
                        color = Color.White,
                    )
                    // 9 缓冲诊断：水位/下载/码率/重缓冲/判定
                    Text(
                        app.fnstream.mobile.core.LiveBufferPolicy
                            .osdLine(
                                bufferedAheadSec, downloadKbps,
                                if (playEngine == PlayEngine.EXO) {
                                    (player.videoFormat?.bitrate ?: 0) / 1000
                                } else 0,
                                rebufferCount, verdictReason,
                            ) + " · 缓冲档 ${bufferMode.label}",
                        color = Color.White,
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
                        .background(Color(0xCC141418))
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
                        "分辨率：" + app.fnstream.mobile.core
                            .LiveEnginePolicy.resolutionLabel(
                                if (!hasFirstFrame) 0
                                else if (playEngine == PlayEngine.EXO) {
                                    player.videoSize.width
                                } else nativeController.videoWidth,
                                if (!hasFirstFrame) 0
                                else if (playEngine == PlayEngine.EXO) {
                                    player.videoSize.height
                                } else nativeController.videoHeight,
                            ),
                        color = TextMain,
                    )
                    Text(
                        app.fnstream.mobile.core.DecodeCapability
                            .describe(DecodeCapProbe.cap(context)),
                        color = TextMain,
                    )
                    if (dvPathText.isNotEmpty()) {
                        Text(dvPathText, color = TextMain)
                    }
                    if (playEngine == PlayEngine.EXO) {
                        val vf = player.videoFormat
                        if (vf != null) {
                            val kind = app.fnstream.mobile.core.HiFi
                                .hdrKind(
                                    vf.sampleMimeType, vf.codecs,
                                    vf.colorInfo?.colorTransfer ?: 0,
                                    vf.colorInfo?.colorSpace ?: 0,
                                )
                            Text(
                                "真实画质：" + app.fnstream.mobile.core
                                    .HiFi.diagLine(
                                        channel?.name, vf.width,
                                        vf.height, vf.bitrate,
                                        vf.frameRate, kind,
                                        DecodeSelect.describe(decoderName),
                                        0,
                                    ),
                                color = TextMain,
                            )
                            Text(
                                app.fnstream.mobile.core.HiFi
                                    .hdrOutputCheck(
                                        kind,
                                        HiFiProbe.displayHdrTypes(context),
                                        vf.colorInfo?.colorSpace ?: 0,
                                        vf.colorInfo?.colorTransfer ?: 0,
                                    ),
                                color = TextMain,
                            )
                            val af = player.audioFormat
                            if (af != null) {
                                Text(
                                    app.fnstream.mobile.core.HiFi
                                        .audioPath(
                                            af.sampleMimeType,
                                            af.channelCount,
                                            HiFiProbe
                                                .audioEncodings(context),
                                            PlaybackPrefs
                                                .audioPref(context),
                                        ),
                                    color = TextMain,
                                )
                            }
                        }
                    }
                    if (channel?.drm?.isDeclared == true) {
                        Text(
                            "DRM 声明：${channel.drm.type}" +
                                if (playEngine == PlayEngine.EXO) {
                                    "（已传递 EXO）"
                                } else {
                                    "（仅 EXO 可授权）"
                                },
                            color = TextMain,
                        )
                    }
                    if (channel?.effectiveHeaders()?.isNotEmpty() == true) {
                        Text(
                            "逐线头：" + channel.effectiveHeaders()
                                .keys.joinToString("/"),
                            color = TextMain,
                        )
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
            Column(
                Modifier.fillMaxSize()
                    .onFocusChanged { controlsFocused = it.hasFocus },
            ) {
                Row(
                    Modifier.fillMaxWidth().background(Color(0x80141418))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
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
                // 配置/刷新/引擎/硬解/原始/音轨/视轨/（直播无暂停，OK 调地址列表）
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
                            LiveMenuButton("刷新", focusRequester = playFocus, onClick = {
                                // 播放刷新（重新拉流），非页面刷新
                                pendingAutoFailure = ""
                                pendingDecodeDegrade = false
                                menuHint = "正在重新拉流…"
                                playAt(index, isReconnect = true)
                            })
                        }
                        item {
                            LiveMenuButton(
                                "引擎 ${playEngine.label}",
                                onClick = {
                                    if (isPlaying) {
                                        lastPlayableEngine = playEngine
                                    }
                                    playEngine = playEngine.next()
                                    triedEngines = setOf(playEngine)
                                    manualEngineSwitch = true
                                    autoUhdExo = false
                                    menuHint = "已切换引擎：${playEngine.label}" +
                                        "（失败自动切回可播引擎）"
                                },
                            )
                        }
                        item {
                            LiveMenuButton(
                                DecodePolicy.hardSoftLabel(decodeMode),
                                onClick = {
                                    preserveWaterDiag()
                                    decodeMode =
                                        DecodePolicy.toggleHardSoft(decodeMode)
                                    decodeDegraded = false
                                    DecodePrefs.save(context, decodeMode)
                                    if (playEngine != PlayEngine.EXO) {
                                        ttffStartedAt =
                                            System.currentTimeMillis()
                                        hasFirstFrame = false
                                        buffering = true
                                        bufferingSince = ttffStartedAt
                                        lastProgressAt = ttffStartedAt
                                        lastPositionSec = -1.0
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
                                controlsVisible = false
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
        // 原生引擎轨道现读（1.0.13 MPV track-list/IJK getTrackInfo）
        if (playEngine != PlayEngine.EXO) {
            LaunchedEffect(trackFilter) { nativeController.refreshTracks() }
        }
        TvSheet(
            title = if (trackFilter == 1) "音轨" else "视轨",
            onDismiss = {
                trackFilter = 0
                runCatching { playFocus.requestFocus() }
            },
        ) {
            val nativeKind = if (trackFilter == 1) {
                app.fnstream.mobile.core.NativeTrackKind.AUDIO
            } else {
                app.fnstream.mobile.core.NativeTrackKind.VIDEO
            }
            val nativeTracks = if (playEngine == PlayEngine.EXO) {
                emptyList()
            } else {
                app.fnstream.mobile.core.NativeTracks.filter(
                    nativeController.tracks, nativeKind,
                )
            }
            if (playEngine != PlayEngine.EXO && nativeTracks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    nativeTracks.forEach { track ->
                        TvRow(
                            text = track.displayLabel(),
                            selected = track.selected,
                            onClick = {
                                nativeController.selectTrack(
                                    nativeKind, track.id,
                                )
                                menuHint = "已切换" + track.displayLabel()
                                trackFilter = 0
                                runCatching { playFocus.requestFocus() }
                            },
                        )
                    }
                }
            } else if (groups.isEmpty() || groups.all { it.length == 0 }) {
                Text(
                    if (playEngine != PlayEngine.EXO) {
                        "${playEngine.label} 未列出可选" +
                            if (trackFilter == 1) "音轨" else "视轨" +
                            "（流未就绪或该流无此轨道）"
                    } else if (trackFilter == 1) {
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
                // 只在列表打开时把焦点落到当前台：先滚到该行再请求，
                // 行组合需要一两帧，失败短重试；之后切分类焦点留在
                // 分类列，不再被当前台行抢走（旧版每次 menuGroup 变化
                // 都抢焦点，列表像一闪又没）。
                LaunchedEffect(Unit) {
                    val pos = menuChannels.indexOfFirst {
                        channels.indexOf(it) == index
                    }
                    if (pos >= 0) {
                        runCatching { menuListState.scrollToItem(pos) }
                        repeat(4) {
                            val ok = runCatching {
                                currentFocus.requestFocus()
                            }.isSuccess
                            if (ok) return@LaunchedEffect
                            delay(60)
                        }
                    }
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxHeight(),
                    state = menuListState,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    itemsIndexed(
                        menuChannels,
                        key = { i, ch -> "$i-${ch.name}-${ch.url}" },
                    ) { _, ch ->
                        val realIndex = channels.indexOf(ch)
                        LiveChannelRow(
                            number = realIndex + 1,
                            name = ch.name,
                            current = realIndex == index,
                            logo = ch.logo,
                            focusRequester = if (realIndex == index) {
                                currentFocus
                            } else {
                                null
                            },
                            onClick = {
                                pendingAutoFailure = ""
                                pendingDecodeDegrade = false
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
fun DirectSubsCard(store: SessionStore, session: Session? = null, api: FnApi? = null, firstFocus: FocusRequester? = null) {
    var subs by remember { mutableStateOf(store.loadDirectSubs()) }
    var kind by remember { mutableStateOf(DirectSubKind.LIVE) }
    var showScan by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var testingId by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun persist(next: List<DirectSub>) {
        subs = next
        store.saveDirectSubs(next)
        // 订阅变更即失效：下次进直播/首页直达重新拉取，不吃旧缓存
        LiveChannelCache.invalidate()
    }

    // fpk 飞流直播单独库：勾选/合并互切（持久化）；分类管理台勾选
    var zhiboPrefs by remember { mutableStateOf(store.loadZhiboPrefs()) }
    var zhiboCats by remember {
        mutableStateOf<List<Pair<String, Int>>>(emptyList())
    }
    var zhiboStatus by remember { mutableStateOf("") }
    fun persistZhibo(next: app.fnstream.mobile.core.ZhiboPrefs) {
        zhiboPrefs = next
        store.saveZhiboPrefs(next)
        ZhiboCache.invalidate()
        LiveChannelCache.invalidate()
    }
    fun loadZhiboCats(force: Boolean = false) {
        if (session == null || api == null) {
            zhiboStatus = "未连接 NAS，无法读取飞流直播分类"
            return
        }
        zhiboStatus = "正在读取飞流直播分类…"
        scope.launch {
            try {
                val z = ZhiboCache.load(api, session, force)
                zhiboCats = z.categories
                zhiboStatus = "飞流直播 ${z.categories.size} 个分类、" +
                    "${z.channels.map { it.name }.distinct().size} 台/" +
                    "${z.channels.size} 线" +
                    if (z.probeText.isNotEmpty()) " · ${z.probeText}" else ""
            } catch (e: Exception) {
                zhiboStatus = "读取失败：${e.message}" +
                    "（NAS 需装直播恢复版 fpk 并在管理台加直播订阅）"
            }
        }
    }
    LaunchedEffect(zhiboPrefs.enabled) {
        if (zhiboPrefs.enabled) loadZhiboCats(force = true)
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
        // 飞流直播（fpk）单独库勾选 + 与订阅合并/互切
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x331C1C22))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "飞流直播（NAS 电视直播）", color = TextMain,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "NAS 管理台「直播频道」加订阅并测活后，这里直接对接，" +
                    "只出活线；上下换台、左右切线、OK 弹出地址列表。" +
                    "分类在 NAS 管理台勾选，这里按服务端返回呈现。",
                color = TextSub,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvChip(
                    if (zhiboPrefs.enabled) {
                        "☑ 飞流直播单独库"
                    } else {
                        "☐ 飞流直播单独库"
                    },
                    selected = zhiboPrefs.enabled,
                    onClick = {
                        persistZhibo(
                            zhiboPrefs.copy(enabled = !zhiboPrefs.enabled),
                        )
                    },
                )
                TvButton("刷新分类", focusRequester = firstFocus, onClick = { loadZhiboCats(force = true) })
            }
            if (zhiboPrefs.enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvChip(
                        "与订阅合并",
                        selected = zhiboPrefs.mode == LiveSourceMode.MERGE,
                        onClick = {
                            persistZhibo(
                                zhiboPrefs.copy(mode = LiveSourceMode.MERGE),
                            )
                        },
                    )
                    TvChip(
                        "与订阅互切",
                        selected = zhiboPrefs.mode == LiveSourceMode.SWITCH,
                        onClick = {
                            persistZhibo(
                                zhiboPrefs.copy(mode = LiveSourceMode.SWITCH),
                            )
                        },
                    )
                }
                Text(
                    if (zhiboPrefs.mode == LiveSourceMode.MERGE) {
                        "合并：同台线路合并去重成一台多线，左右切线跨来源。"
                    } else {
                        "互切：直播页顶部「飞流直播/我的订阅」分组切换，" +
                            "上下换台只在当前来源内。"
                    },
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (zhiboStatus.isNotEmpty()) {
                Text(
                    zhiboStatus, color = Accent,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (subs.isEmpty()) {
            Text("暂无直接订阅，在下面添加。", color = TextSub)
        }
        subs.forEach { sub ->
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x331C1C22))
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
