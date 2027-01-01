package app.fnstream.mobile.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.compose.LocalImageLoader
import app.fnstream.mobile.core.ApiErrorKind
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.CertReason
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.Library
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.core.PairCode
import app.fnstream.mobile.core.ServerUrl
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.SessionMode
import app.fnstream.mobile.core.SessionStore
import app.fnstream.mobile.core.IptvChannel
import app.fnstream.mobile.core.Startup
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Login : Screen
    data object Home : Screen
    data object Vod : Screen
    data object Live : Screen
    data class LivePlayer(
        val channels: List<IptvChannel>,
        val index: Int,
    ) : Screen
    data object Connect : Screen
    data object Search : Screen
    data class Detail(val item: MediaItem) : Screen
    data class Player(
        val itemGuid: String,
        val title: String,
        val episodes: List<MediaItem> = emptyList(),
        val episodeIndex: Int = -1,
        // 短剧判定上下文：详情条目的库/分类/站源/genres 等实际字段
        val contextHints: List<String> = emptyList(),
    ) : Screen
    data object Settings : Screen
    data object Favorites : Screen
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FnApp(
    store: SessionStore,
    api: FnApi,
    // 启动优化（1.0.1）：会话解密/上次页面/最近缓存/隐藏集/ImageLoader
    // 已在首帧壳显示期间由 IO 线程预加载，首帧组合不再同步读盘解密。
    initialSession: Session?,
    initialLastScreen: String,
    initialRecent: List<MediaItem>,
    initialHidden: Set<String>,
    initialImageLoader: ImageLoader,
) {
    var session by remember { mutableStateOf(initialSession) }
    // 设备令牌失效提示：保留已保存会话（不清数据），回登录页引导重新配对。
    var loginNotice by remember { mutableStateOf("") }
    val stack = remember {
        // 启动直达记住上次页面（优化9）：上次停在点播/直播/搜索/
        // 收藏/连接/设置则直达该页（栈底保留首页，返回回首页）；
        // 服务器由已保存会话记住。详情/播放不恢复（无上下文）。
        val last = if (session != null) initialLastScreen else ""
        val restored: Screen? = when (last) {
            "vod" -> Screen.Vod
            "live" -> Screen.Live
            "search" -> Screen.Search
            "favorites" -> Screen.Favorites
            "connect" -> Screen.Connect
            "settings" -> Screen.Settings
            else -> null
        }
        if (session == null) {
            mutableStateListOf<Screen>(Screen.Login)
        } else if (restored != null) {
            mutableStateListOf(Screen.Home, restored)
        } else {
            mutableStateListOf<Screen>(Screen.Home)
        }
    }
    LaunchedEffect(stack.lastOrNull()) {
        val name = when (stack.lastOrNull()) {
            is Screen.Vod -> "vod"
            is Screen.Live -> "live"
            is Screen.Search -> "search"
            is Screen.Favorites -> "favorites"
            is Screen.Connect -> "connect"
            is Screen.Settings -> "settings"
            is Screen.Home -> "home"
            else -> null // 详情/播放/登录不覆盖上次页面
        }
        if (name != null) store.saveLastScreen(name)
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 1.0.7 主题持久化：首帧组合前读回上次选择
    remember { ThemeState.init(context); true }
    // 冷启动首屏可交互计时：首帧后标记，设置/诊断显示
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        val ms = Startup.markFirstInteractive(
            android.os.SystemClock.elapsedRealtime()
        )
        if (ms >= 0) store.saveStartupMs(ms)
    }
    LaunchedEffect(session) {
        // TMDB 初始化放后台，不阻塞首屏
        scope.launch(Dispatchers.IO) {
            app.fnstream.mobile.core.TmdbFill.init(context)
        }
        app.fnstream.mobile.core.TmdbFill.keyProvider = { store.loadTmdbKey() }
        val s = session
        app.fnstream.mobile.core.TmdbFill.handler = { item ->
            val key = store.loadTmdbKey()
            if (key.isNotEmpty()) {
                app.fnstream.mobile.core.TmdbDirect.search(key, item)
            } else if (s != null) {
                api.tmdbFill(s, item)
            } else null
        }
    }

    fun push(screen: Screen) { stack.add(screen) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun resetTo(screen: Screen) {
        stack.clear()
        stack.add(screen)
    }

    // 启动不单独发 user/info 校验：首页 mediadb/list 本身会暴露
    // 令牌失效并引导重新配对，避免启动三请求并发放大网关拥塞
    // （真机 user/info 与 mediadb/list 同期 8s 连接超时）。
    BackHandler(enabled = stack.size > 1) { pop() }

    val imageLoader = remember(session) {
        if (session == initialSession) {
            return@remember initialImageLoader
        }
        val s = session
        buildPosterImageLoader(
            context,
            if (s != null) api.posterClient(s) else okhttp3.OkHttpClient(),
        )
    }

    CompositionLocalProvider(LocalImageLoader provides imageLoader) {
        GlassBackground {
            when (val screen = stack.last()) {
                is Screen.Login -> LoginScreen(
                    store = store,
                    api = api,
                    notice = loginNotice,
                    initialAddress = if (loginNotice.isNotEmpty()) {
                        session?.base.orEmpty()
                    } else {
                        ""
                    },
                    onClearSaved = {
                        store.clearSession()
                        clearAccountCaches()
                        session = null
                        loginNotice = ""
                        Diag.log("session", "用户清除已保存的失效配对")
                    },
                    onLoggedIn = { s ->
                        store.saveSession(s)
                        session = s
                        loginNotice = ""
                        resetTo(Screen.Home)
                    },
                )
                is Screen.Home -> {
                    val s = session
                    if (s == null) {
                        LaunchedEffect(Unit) { resetTo(Screen.Login) }
                    } else {
                        HomeScreen(
                            session = s,
                            api = api,
                            store = store,
                            initialRecent = initialRecent,
                            initialHidden = initialHidden,
                            onVod = { push(Screen.Vod) },
                            onLive = {
                                // 首页进直播直接播放上回频道/线路；
                                // 无记录播第一个，无订阅去直播页添加。
                                scope.launch {
                                    val channels = runCatching {
                                        loadMergedLiveChannels(store, s, api)
                                    }.getOrDefault(emptyList())
                                    if (channels.isEmpty()) {
                                        push(Screen.Live)
                                    } else {
                                        val (lastName, lastLine) =
                                            store.loadLastLive()
                                        val same = channels.indices
                                            .filter {
                                                channels[it].name == lastName
                                            }
                                        val start = if (same.isNotEmpty()) {
                                            same[lastLine.coerceIn(
                                                0, same.lastIndex,
                                            )]
                                        } else {
                                            0
                                        }
                                        push(
                                            Screen.LivePlayer(channels, start)
                                        )
                                    }
                                }
                            },
                            onItem = { push(Screen.Detail(it)) },
                            onSearch = { push(Screen.Search) },
                            onFavorites = { push(Screen.Favorites) },
                            onConnect = { push(Screen.Connect) },
                            onSettings = { push(Screen.Settings) },
                            onAuthExpired = { e ->
                                if (e.kind == ApiErrorKind.DEVICE_EXPIRED) {
                                    loginNotice = e.userMessage()
                                } else {
                                    store.clearSession()
                                    clearAccountCaches()
                                    session = null
                                }
                                resetTo(Screen.Login)
                            },
                        )
                    }
                }
                is Screen.Vod -> session?.let { s ->
                    VodScreen(
                        session = s, api = api,
                        onBack = { pop() },
                        onItem = { push(Screen.Detail(it)) },
                    )
                }
                is Screen.Live -> LiveScreen(
                    store = store,
                    session = session,
                    api = api,
                    onBack = { pop() },
                    onPlayChannel = { channels, index ->
                        push(Screen.LivePlayer(channels, index))
                    },
                    onOpenSettings = { push(Screen.Settings) },
                )
                is Screen.LivePlayer -> LivePlayerScreen(
                    channels = screen.channels,
                    startIndex = screen.index,
                    onBack = { pop() },
                    onOpenSettings = { push(Screen.Settings) },
                    store = store,
                )
                is Screen.Connect -> session?.let { s ->
                    ConnectScreen(
                        session = s, store = store, api = api,
                        onBack = { pop() },
                        onOpenSettings = { push(Screen.Settings) },
                        onSwitch = { srv ->
                            session = srv
                            resetTo(Screen.Home)
                        },
                    )
                }
                is Screen.Search -> session?.let { s ->
                    SearchScreen(
                        session = s, api = api,
                        onBack = { pop() },
                        onItem = { push(Screen.Detail(it)) },
                    )
                }
                is Screen.Favorites -> session?.let { s ->
                    FavoritesScreen(
                        session = s, api = api, store = store,
                        onBack = { pop() },
                        onItem = { push(Screen.Detail(it)) },
                    )
                }
                is Screen.Detail -> session?.let { s ->
                    DetailScreen(
                        session = s, api = api, item = screen.item,
                        onBack = { pop() },
                        onItem = { push(Screen.Detail(it)) },
                        onPlay = { guid, title, episodes, index, hints ->
                            push(
                                Screen.Player(
                                    guid, title, episodes, index, hints,
                                )
                            )
                        },
                    )
                }
                is Screen.Player -> session?.let { s ->
                    val handoff = PreviewHandoff.peek(screen.itemGuid)
                    PlayerScreen(
                        session = s, api = api,
                        itemGuid = screen.itemGuid,
                        title = screen.title,
                        episodes = screen.episodes,
                        episodeIndex = screen.episodeIndex,
                        contextHints = screen.contextHints,
                        initialSession = handoff?.second,
                        initialPositionSec = handoff?.third ?: -1.0,
                        reusePlayer = handoff?.first,
                        onBack = { pop() },
                    )
                }
                is Screen.Settings -> session?.let { s ->
                    SettingsScreen(
                        session = s, store = store, api = api,
                        onBack = { pop() },
                        onSwitch = { srv ->
                            session = srv
                            resetTo(Screen.Home)
                        },
                        onLogout = {
                            store.clearSession()
                            clearAccountCaches()
                            session = null
                            Diag.log("session", "已退出登录")
                            resetTo(Screen.Login)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginScreen(
    store: SessionStore,
    api: FnApi,
    notice: String = "",
    initialAddress: String = "",
    onClearSaved: () -> Unit = {},
    onLoggedIn: (Session) -> Unit,
) {
    var address by remember { mutableStateOf(initialAddress) }
    var pairCode by remember { mutableStateOf("") }
    var deviceName by remember {
        mutableStateOf(Build.MODEL?.trim().orEmpty().ifEmpty { "Android TV" })
    }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var certPrompt by remember { mutableStateOf<ApiException?>(null) }
    // 证书确认后重试刚才那条链路（配对 / 原生登录），不串台。
    var pendingAction by remember { mutableStateOf("pair") }
    var showPassword by remember { mutableStateOf(false) }
    var showWebLogin by remember { mutableStateOf(false) }
    var showOtherLogin by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun validBase(): String {
        val base = ServerUrl.normalize(address)
        if (base.isEmpty()) {
            error = "地址无法识别，请填 NAS 的 IP 或域名，如 192.168.1.10 或 nas.example.com"
        }
        return base
    }

    fun handleError(e: ApiException, action: String) {
        if (e.kind == ApiErrorKind.CERT && e.certFingerprint.isNotEmpty()) {
            pendingAction = action
            certPrompt = e
        } else {
            error = e.userMessage()
        }
    }

    var showConnectScan by remember { mutableStateOf(false) }

    /** 一次扫码推送后直接配对登录（地址+配对码同批到，不二次确认）。 */
    fun doPairWith(addr: String, code: String) {
        address = addr
        pairCode = code
        val base = ServerUrl.normalize(addr)
        if (base.isEmpty()) {
            error = "地址无法识别，请填 NAS 的 IP 或域名，如 192.168.1.10 或 nas.example.com"
            return
        }
        if (!PairCode.isValid(code)) {
            error = "配对码应为 8 位，请核对 fnStream 管理台「设备配对」里生成的配对码"
            return
        }
        loading = true
        error = ""
        scope.launch {
            try {
                val s = api.pair(base, code, deviceName)
                pairCode = ""
                onLoggedIn(s)
            } catch (e: ApiException) {
                handleError(e, "pair")
            } catch (e: Exception) {
                error = "配对失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun doPair() = doPairWith(address, pairCode)

    fun doLogin() {
        val base = validBase()
        if (base.isEmpty()) return
        if (username.isBlank() || password.isEmpty()) {
            error = "请填写飞牛账号和密码"
            return
        }
        loading = true
        error = ""
        scope.launch {
            try {
                val s = api.login(base, username, password)
                password = ""
                onLoggedIn(s)
            } catch (e: ApiException) {
                handleError(e, "login")
            } catch (e: Exception) {
                error = "登录失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 64.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("飞流 fnStream", color = TextMain, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(4.dp))
        Text("连接你的飞牛 NAS · 设备配对登录", color = TextSub)
        if (notice.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = Surface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(notice, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "已保存的配对没有被清除，重新配对成功后会自动替换；" +
                            "不想再用这台设备也可以清除已保存的配对。",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TvButton("清除已保存的配对", onClick = onClearSaved)
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        val addressFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { addressFocus.requestFocus() } }
        // 一次扫码完成地址+配对码（令牌）：手机双框一起填，
        // 推送后直接配对登录，不用地址、配对码各扫一次
        TvButton(
            "扫码连接飞牛 · 一次填地址+配对码",
            onClick = { showConnectScan = true },
            enabled = !loading,
            modifier = Modifier.fillMaxWidth(),
            focusRequester = addressFocus,
        )
        Spacer(Modifier.height(14.dp))
        // 1.0.26 局域网自动发现：点选填地址免手打 IP，
        // 仍填 8 位配对码走原设备配对，不自动登录。
        NasDiscoveryCard(onPick = { nas ->
            address = nas.ip
            error = ""
        })
        Spacer(Modifier.height(14.dp))
        QrOutlinedTextField(
            value = address,
            onValueChange = { address = it },
            scanLabel = "NAS 地址",
            label = { Text("NAS 地址（IP 或域名）") },
            placeholder = { Text("如 192.168.1.10，默认端口 5666") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
            ),
        )
        if (ServerUrl.isRemotePortal(address)) {
            Spacer(Modifier.height(6.dp))
            Text(
                "这是 fnos.net 远程门户地址，不支持 FN ID 远程登录，请填局域网 IP 或自己的域名直连。",
                color = Accent,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "设备配对（推荐）", color = TextMain,
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "在 NAS 上打开 fnStream 管理台 →「设备配对」，生成 8 位配对码填到下面。" +
                "配对后本机加密保存可撤销的设备令牌，不用输入飞牛密码，" +
                "看片权限跟随配对时绑定的账号；重启免配对直进首页。",
            color = TextSub,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(14.dp))
        QrOutlinedTextField(
            value = pairCode,
            onValueChange = { pairCode = it },
            scanLabel = "配对码",
            label = { Text("配对码（8 位）") },
            placeholder = { Text("管理台生成的 8 位配对码") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
            ),
        )
        Spacer(Modifier.height(14.dp))
        QrOutlinedTextField(
            value = deviceName,
            onValueChange = { deviceName = it },
            scanLabel = "设备名",
            label = { Text("设备名（显示在管理台）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onDone = { doPair() }),
        )
        if (error.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
        TvButton(
            if (loading) "配对中…" else "设备配对",
            onClick = { doPair() },
            enabled = !loading,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "局域网填 NAS 的 IP 即可；配对时跳到 https 弹出证书确认属正常，" +
                "核对是自己的 NAS 后点信任。fnStream 虚拟库会与本地库一并显示。",
            color = TextSub,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(20.dp))
        TvButton(
            if (showOtherLogin) {
                "收起其它登录方式"
            } else {
                "其它登录方式（飞牛账号 / 网页授权）"
            },
            onClick = { showOtherLogin = !showOtherLogin },
            modifier = Modifier.fillMaxWidth(),
        )
        if (showOtherLogin) {
            Spacer(Modifier.height(6.dp))
            Text(
                "飞牛 5666/5667 对无签名第三方直连做了限制（invalid sign），" +
                    "下面两种方式大概率登不上，只作次选保留；登不上请用上方设备配对。",
                color = TextSub,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(14.dp))
            QrOutlinedTextField(
                value = username,
                onValueChange = { username = it },
                scanLabel = "飞牛账号",
                label = { Text("飞牛账号") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None,
                ),
            )
            Spacer(Modifier.height(14.dp))
            QrOutlinedTextField(
                value = password,
                onValueChange = { password = it },
                scanLabel = "密码",
                label = { Text("密码（不保存）") },
                singleLine = true,
                visualTransformation = if (showPassword) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    TvButton(
                        if (showPassword) "隐藏" else "显示",
                        onClick = { showPassword = !showPassword },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None,
                ),
                keyboardActions = KeyboardActions(onDone = { doLogin() }),
            )
            Spacer(Modifier.height(16.dp))
            TvButton(
                "飞牛账号登录",
                onClick = { doLogin() },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            TvButton(
                "网页授权登录",
                onClick = {
                    val base = ServerUrl.normalize(address)
                    if (base.isEmpty()) {
                        error = "请先填 NAS 地址，再用网页授权登录"
                    } else if (ServerUrl.isRemotePortal(address)) {
                        error = "fnos.net 远程门户不支持网页授权，请填局域网 IP 或自有域名"
                    } else {
                        error = ""
                        showWebLogin = true
                    }
                },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showConnectScan) {
        ConnectScanDialog(
            onPair = { addr, code ->
                showConnectScan = false
                doPairWith(addr, code)
            },
            onDismiss = { showConnectScan = false },
        )
    }

    if (showWebLogin) {
        WebLoginDialog(
            base = ServerUrl.normalize(address),
            usernameHint = username,
            store = store,
            api = api,
            onSuccess = { s ->
                showWebLogin = false
                password = ""
                onLoggedIn(s)
            },
            onDismiss = { showWebLogin = false },
        )
    }

    certPrompt?.let { e ->
        val mismatch = e.certReason == CertReason.HOSTNAME_MISMATCH
        fun cancel() {
            certPrompt = null
            error = "已取消信任该证书，未登录。确认是自己的 NAS 后，可重新操作再确认。"
        }
        AlertDialog(
            containerColor = ThemeState.palette.sheetBg,
            titleContentColor = TextMain,
            textContentColor = TextMain,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            onDismissRequest = { cancel() },
            title = { Text(if (mismatch) "证书域名与访问地址对不上" else "证书不受信任") },
            text = {
                Text(
                    buildString {
                        if (mismatch) {
                            append("访问主机：${e.certHost}\n")
                            append("这张证书是正规签发的，但签给的是下面的域名，用 IP 访问对不上。")
                            append("飞牛的证书通常签给 fnos.net 域名，局域网用 IP 登录出现此提示属正常。\n\n")
                        } else {
                            append("主机 ${e.certHost} 使用了自签或不受系统信任的证书。\n\n")
                        }
                        if (e.certCn.isNotEmpty()) append("证书签发给（CN）：${e.certCn}\n")
                        if (e.certSans.isNotEmpty()) {
                            append("证书域名（SAN）：${e.certSans.joinToString("、")}\n")
                        }
                        append("\nSHA-256 指纹：\n${e.certFingerprint}\n\n")
                        append("只有确认这是你自己的 NAS 才信任；信任后只对该主机、该指纹生效，证书变化会重新弹窗。")
                    }
                )
            },
            confirmButton = {
                // 焦点落信任按钮，遥控 OK 直接信任继续登录
                val trustFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    runCatching { trustFocus.requestFocus() }
                }
                TvButton(
                    "信任此证书并继续",
                    focusRequester = trustFocus,
                    onClick = {
                        store.trustFingerprint(e.certHost, e.certFingerprint)
                        certPrompt = null
                        Diag.log("cert", "用户确认信任主机 ${e.certHost} 的证书指纹")
                        if (pendingAction == "pair") doPair() else doLogin()
                    },
                )
            },
            dismissButton = {
                TvButton("取消", onClick = { cancel() })
            },
        )
    }
}

/** 搜索/收藏缓存：进详情返回不丢结果，焦点记忆才有着落。 */
private object SearchCache {
    var query: String = ""
    var results: List<MediaItem>? = null
    fun clear() { query = ""; results = null }
}

private object FavoritesCache {
    var tab: Int = 0
    var favorites: List<MediaItem>? = null
    var history: List<MediaItem>? = null
    fun clear() { tab = 0; favorites = null; history = null }
}

/** 首页缓存：返回首页先显上次数据后台刷新，不闪「正在连接」。 */
private object HomeCache {
    var libraries: List<Library>? = null
    var continueItems: List<MediaItem> = emptyList()
    var selectedLibraryGuid: String = ""
    var libraryItems: List<MediaItem> = emptyList()
    var libraryTotal: Int = -1
    fun clear() {
        libraries = null; continueItems = emptyList()
        selectedLibraryGuid = ""; libraryItems = emptyList()
        libraryTotal = -1
    }
}

/**
 * 退出/失效清内存缓存（1.0.15）：搜索/收藏/首页结果、焦点
 * 记忆、直播频道/EPG 缓存全清，换账号不串上一账号数据。
 */
private fun clearAccountCaches() {
    SearchCache.clear()
    FavoritesCache.clear()
    HomeCache.clear()
    FocusMemory.clear()
    LiveChannelCache.invalidate()
    ZhiboCache.invalidate()
}

/**
 * TV 首页（影院深色风，1号效果图）：顶部导航
 * （点播/直播/搜索/收藏/连接/设置）+ Hero 大横幅 + 最近观看海报行。
 * 冷启动首屏优先：先显大按钮骨架+缓存最近观看，后台预热
 * 媒体库与继续观看，不阻塞首屏。
 */
@Composable
private fun HomeScreen(
    session: Session,
    api: FnApi,
    store: SessionStore,
    initialRecent: List<MediaItem> = emptyList(),
    initialHidden: Set<String> = emptySet(),
    onVod: () -> Unit,
    onLive: () -> Unit,
    onItem: (MediaItem) -> Unit,
    onSearch: () -> Unit,
    onFavorites: () -> Unit = {},
    onConnect: () -> Unit,
    onSettings: () -> Unit,
    onAuthExpired: (ApiException) -> Unit,
) {
    var libraries by remember { mutableStateOf(HomeCache.libraries) }
    var hiddenRecent by remember { mutableStateOf(initialHidden) }
    var continueItems by remember {
        mutableStateOf(
            HomeCache.continueItems.ifEmpty { initialRecent }
                .filter { it.guid !in initialHidden }
        )
    }
    var pendingDelete by remember { mutableStateOf<MediaItem?>(null) }
    var deleteStatus by remember { mutableStateOf("") }
    var neighborFocusGuid by remember { mutableStateOf("") }
    val neighborFocus = remember { FocusRequester() }
    var error by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(HomeCache.libraries != null) }
    val scope = rememberCoroutineScope()
    val vodFocus = remember { FocusRequester() }
    val recentFocus = remember { FocusRequester() }
    val recentState = rememberLazyListState()
    LaunchedEffect(continueItems, neighborFocusGuid) {
        if (neighborFocusGuid.isNotEmpty() &&
            continueItems.any { it.guid == neighborFocusGuid }
        ) {
            val idx = continueItems.indexOfFirst {
                it.guid == neighborFocusGuid
            }
            runCatching {
                recentState.scrollToItem(idx)
                neighborFocus.requestFocus()
            }
            neighborFocusGuid = ""
        }
    }
    var homeFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(continueItems) {
        if (homeFocusDone) return@LaunchedEffect
        val idx = continueItems.indexOfFirst { it.guid == FocusMemory.homeGuid }
        if (idx >= 0) {
            homeFocusDone = true
            runCatching {
                recentState.scrollToItem(idx)
                recentFocus.requestFocus()
            }
        } else if (FocusMemory.homeGuid.isEmpty()) {
            homeFocusDone = true
            runCatching { vodFocus.requestFocus() }
        }
    }

    suspend fun load() {
        try {
            // 后台预热：媒体库与继续观看并行，首屏不等它
            kotlinx.coroutines.coroutineScope {
                val libs = async { api.libraries(session) }
                val cont = async {
                    try {
                        api.continueWatching(session)
                    } catch (_: ApiException) {
                        emptyList()
                    }
                }
                libraries = libs.await()
                val fresh = cont.await()
                    .filter { it.guid !in hiddenRecent }
                if (fresh.isNotEmpty() || continueItems.isEmpty()) {
                    continueItems = fresh
                }
                HomeCache.libraries = libraries
                HomeCache.continueItems = continueItems
                store.saveRecentCache(continueItems)
            }
            loaded = true
            error = ""
            Startup.markStage(
                "首页数据到", android.os.SystemClock.elapsedRealtime(),
            )
        } catch (e: ApiException) {
            loaded = true
            if (e.kind == ApiErrorKind.AUTH_EXPIRED ||
                e.kind == ApiErrorKind.DEVICE_EXPIRED
            ) onAuthExpired(e)
            else error = e.userMessage()
        }
    }

    LaunchedEffect(Unit) {
        // 隐藏集首帧用预加载值，后台刷新防收藏页删除后首页残留
        val freshHidden = withContext(Dispatchers.IO) {
            store.loadHiddenRecent()
        }
        if (freshHidden != hiddenRecent) {
            hiddenRecent = freshHidden
            continueItems = continueItems.filter {
                it.guid !in freshHidden
            }
        }
        load()
    }

    PreloadPosters(continueItems) {
        (recentState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) + 1
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 左上 logo + 站名
            // 界面内小图标用 64 规格定稿图标
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(
                    app.fnstream.mobile.R.drawable.icon_64
                ),
                contentDescription = "飞流",
                modifier = Modifier.width(34.dp).height(34.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                "飞流 fnStream v1.0.26", color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.width(18.dp))
            Text(
                when {
                    error.isNotEmpty() -> "连接异常"
                    loaded -> "已连接 NAS"
                    else -> "正在连接 NAS…"
                },
                color = if (error.isNotEmpty()) Accent else TextSub,
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.weight(1f))
            if (error.isNotEmpty()) {
                TvButton("重试连接", onClick = { scope.launch { load() } })
                Spacer(Modifier.width(16.dp))
            }
            // 右上时钟（实时）
            var clock by remember { mutableStateOf("") }
            LaunchedEffect(Unit) {
                val fmt = java.text.SimpleDateFormat(
                    "HH:mm", java.util.Locale.US,
                )
                while (true) {
                    clock = fmt.format(java.util.Date())
                    kotlinx.coroutines.delay(10_000)
                }
            }
            Text(
                clock, color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (error.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(error, color = Accent, maxLines = 2)
        }
        Spacer(Modifier.height(10.dp))
        // 顶部导航（影院风瘦身）：遥控左右，初始落点「点播」
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TvButton(
                "点播",
                icon = app.fnstream.mobile.R.drawable.ic_home_movie, onClick = onVod, big = true,
                modifier = Modifier.weight(1f).height(96.dp),
                focusRequester = vodFocus,
            )
            TvButton(
                "直播",
                icon = app.fnstream.mobile.R.drawable.ic_home_live_tv, onClick = onLive, big = true,
                modifier = Modifier.weight(1f).height(96.dp),
            )
            TvButton(
                "查找",
                icon = app.fnstream.mobile.R.drawable.ic_home_search, onClick = onSearch, big = true,
                modifier = Modifier.weight(1f).height(96.dp),
            )
            TvButton(
                "收藏",
                icon = app.fnstream.mobile.R.drawable.ic_home_star, onClick = onFavorites, big = true,
                modifier = Modifier.weight(1f).height(96.dp),
            )
            TvButton(
                "连接",
                icon = app.fnstream.mobile.R.drawable.ic_home_link, onClick = onConnect, big = true,
                modifier = Modifier.weight(1f).height(96.dp),
            )
            TvButton(
                "设置",
                icon = app.fnstream.mobile.R.drawable.ic_home_settings, onClick = onSettings, big = true,
                modifier = Modifier.weight(1f).height(96.dp),
            )
        }
        // Hero + 最近观看放进纵向懒列：小屏电视焦点下移自动滚动，
        // 顶部导航固定，焦点路径 导航 -> Hero按钮 -> 海报行 完整可达。
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item {
                Spacer(Modifier.height(12.dp))
                HomeHeroBanner(
                    item = app.fnstream.mobile.core.HomeHero.pick(
                        continueItems, HomeCache.libraryItems,
                    ),
                    loaded = loaded,
                    onOpen = { hero ->
                        FocusMemory.homeGuid = hero.guid
                        onItem(hero)
                    },
                    onVod = onVod,
                )
                Spacer(Modifier.height(14.dp))
                // 分区标题：红色小竖条 + 白字（效果图形态）
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.width(4.dp).height(22.dp)
                            .background(Accent, RoundedCornerShape(2.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "最近观看", color = TextMain,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                Spacer(Modifier.height(6.dp))
                when {
                    continueItems.isNotEmpty() -> LazyRow(
                        state = recentState,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp, vertical = 8.dp,
                        ),
                    ) {
                        items(continueItems, key = { it.guid }) { item ->
                            Box(Modifier.width(162.dp)) {
                                MediaCard(
                                    item,
                                    focusRequester = when {
                                        item.guid == neighborFocusGuid ->
                                            neighborFocus
                                        item.guid == FocusMemory.homeGuid ->
                                            recentFocus
                                        else -> null
                                    },
                                    onLongClick = { pendingDelete = item },
                                ) {
                                    FocusMemory.homeGuid = item.guid
                                    onItem(item)
                                }
                            }
                        }
                    }
                    !loaded -> Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        repeat(5) {
                            Box(
                                Modifier.width(162.dp)
                                    .aspectRatio(2f / 3f).glass(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("加载中…", color = TextSub)
                            }
                        }
                    }
                    else -> Column(
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("暂无最近观看，去点播挑一部吧。", color = TextSub)
                        TvButton("去点播", onClick = onVod)
                    }
                }
                if (deleteStatus.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(deleteStatus, color = Accent)
                }
                Text(
                    "长按 OK 键可删除最近观看",
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    pendingDelete?.let { target ->
        TvSheet(
            title = "删除最近观看",
            onDismiss = { pendingDelete = null },
        ) {
            val confirmFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                runCatching { confirmFocus.requestFocus() }
            }
            Text(
                "删除「${target.displayTitle}」的最近观看记录？\n" +
                    "将尝试同步删除服务端历史；服务端无删除接口时" +
                    "本地隐藏：本机不再显示，换设备还会出现。",
                color = TextMain,
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvButton(
                    "删除",
                    onClick = {
                        val idx = continueItems.indexOfFirst {
                            it.guid == target.guid
                        }
                        val neighbor = continueItems.getOrNull(idx + 1)
                            ?: continueItems.getOrNull(idx - 1)
                        store.hideRecent(target.guid)
                        hiddenRecent = store.loadHiddenRecent()
                        continueItems = continueItems.filter {
                            it.guid != target.guid
                        }
                        HomeCache.continueItems = continueItems
                        store.saveRecentCache(continueItems)
                        if (FocusMemory.homeGuid == target.guid) {
                            FocusMemory.homeGuid = neighbor?.guid ?: ""
                        }
                        neighborFocusGuid = neighbor?.guid ?: ""
                        deleteStatus =
                            "已删除「${target.displayTitle}」，正在同步服务端历史…"
                        pendingDelete = null
                        scope.launch {
                            val attempted = api.deleteHistory(
                                session, target.guid,
                            )
                            val stillThere = runCatching {
                                api.continueWatching(session)
                                    .any { it.guid == target.guid }
                            }.getOrDefault(true)
                            deleteStatus = if (attempted && !stillThere) {
                                "已删除「${target.displayTitle}」" +
                                    "（服务端历史已同步删除）"
                            } else {
                                "已本地隐藏「${target.displayTitle}」" +
                                    "（服务端无历史删除接口，未同步）"
                            }
                        }
                        if (neighbor == null) {
                            runCatching { vodFocus.requestFocus() }
                        }
                    },
                    focusRequester = confirmFocus,
                )
                TvButton("取消", onClick = { pendingDelete = null })
            }
        }
    }
}

/**
 * 首页 Hero 大横幅（影院深色风）：最近观看第一项海报作背景，
 * 左侧标题/元信息/简介+红色主按钮；无数据时品牌占位不空白。
 * 背景图按横幅尺寸档解码（960x360），不拉原图，不拖首屏。
 */
@Composable
private fun HomeHeroBanner(
    item: MediaItem?,
    loaded: Boolean,
    onOpen: (MediaItem) -> Unit,
    onVod: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier.fillMaxWidth().height(210.dp).clip(shape)
            .background(Color(0xFF141418))
            .border(1.dp, GlassBorder, shape),
    ) {
        if (item != null && item.poster.isNotEmpty()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(item.poster)
                    .size(960, 360)
                    .memoryCacheKey(item.poster + "#hero960")
                    .diskCacheKey(item.poster + "#hero960x360")
                    .build(),
                contentDescription = item.displayTitle,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // 左->右、底->上双渐变压暗，保证白字对比度
        Box(
            Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    listOf(Color(0xE60B0B0F), Color(0x660B0B0F), Color.Transparent)
                )
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(Color.Transparent, Color(0xCC0B0B0F))
                )
            )
        )
        Column(
            Modifier.align(Alignment.CenterStart)
                .fillMaxWidth(0.62f).padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "fnStream 精选", color = Accent,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                item?.displayTitle ?: "飞流 fnStream TV",
                color = Color.White,
                style = MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            val meta = item?.let {
                app.fnstream.mobile.core.HomeHero.metaLine(it)
            }.orEmpty()
            if (meta.isNotEmpty()) {
                Text(meta, color = Color(0xFFD6DEE8), maxLines = 1)
            }
            val overview = item?.overview.orEmpty()
            Text(
                when {
                    overview.isNotEmpty() -> overview
                    item != null -> "继续上次的观看，或进详情换线选集。"
                    loaded -> "暂无最近观看，去点播挑一部，首页横幅会自动换上。"
                    else -> "正在连接 NAS，马上就好…"
                },
                color = Color(0xFFD6DEE8),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (item != null) {
                    TvButton("▶ 继续观看", onClick = { onOpen(item) }, big = true)
                    TvButton("更多信息", onClick = { onOpen(item) }, big = true)
                } else {
                    TvButton("去点播", onClick = onVod, big = true)
                }
            }
        }
    }
}

/**
 * 分类页（点播）：顶部胶囊式分类（各库卡），下方海报墙网格。
 * 1.0.19：每行五、竖版 2:3、标题条叠加，卡宽按可用高反算
 * 保一屏两行完整露出（第二行标题/年份评分不裁），间隔 22/20，
 * 焦点白圈 2dp+放大 1.03。自动加载，无刷新按钮。
 */
@Composable
private fun VodScreen(
    session: Session,
    api: FnApi,
    onBack: () -> Unit,
    onItem: (MediaItem) -> Unit,
) {
    var libraries by remember { mutableStateOf(HomeCache.libraries) }
    var error by remember { mutableStateOf("") }
    var selectedLibraryGuid by remember {
        mutableStateOf(HomeCache.selectedLibraryGuid)
    }
    val libraryItems = remember {
        mutableStateListOf<MediaItem>().apply { addAll(HomeCache.libraryItems) }
    }
    var libraryTotal by remember { mutableIntStateOf(HomeCache.libraryTotal) }
    var libraryPage by remember { mutableIntStateOf(1) }
    var libraryLoading by remember { mutableStateOf(false) }
    var libraryLoadingMore by remember { mutableStateOf(false) }
    var libraryError by remember { mutableStateOf("") }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val capsuleFocus = remember { FocusRequester() }
    val posterFocus = remember { FocusRequester() }
    var capsuleFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(libraryItems.size) {
        val idx = libraryItems.indexOfFirst { it.guid == FocusMemory.vodGuid }
        if (idx >= 0 && !capsuleFocusDone) {
            capsuleFocusDone = true
            runCatching {
                gridState.scrollToItem(idx)
                posterFocus.requestFocus()
            }
        }
    }

    suspend fun loadLibrary(lib: Library) {
        libraryLoading = true
        libraryError = ""
        try {
            val (list, total) = api.libraryItems(session, lib.guid, 1)
            libraryItems.clear(); libraryItems.addAll(list)
            libraryTotal = total; libraryPage = 1
            HomeCache.selectedLibraryGuid = lib.guid
            HomeCache.libraryItems = list; HomeCache.libraryTotal = total
        } catch (e: ApiException) {
            libraryError = e.userMessage()
        } finally { libraryLoading = false }
    }

    suspend fun load() {
        try {
            libraries = api.libraries(session)
            HomeCache.libraries = libraries
            error = ""
        } catch (e: ApiException) {
            error = e.userMessage()
        }
    }

    LaunchedEffect(Unit) { if (libraries == null) load() }
    LaunchedEffect(libraries) {
        val libs = libraries.orEmpty()
        if (libs.isNotEmpty() && libs.none { it.guid == selectedLibraryGuid }) {
            selectedLibraryGuid = libs.first().guid
        }
        if (libs.isNotEmpty() && !capsuleFocusDone &&
            FocusMemory.vodGuid.isEmpty()
        ) {
            capsuleFocusDone = true
            runCatching { capsuleFocus.requestFocus() }
        }
    }
    LaunchedEffect(selectedLibraryGuid, libraries) {
        val lib = libraries.orEmpty().firstOrNull { it.guid == selectedLibraryGuid }
        if (lib != null && (libraryItems.isEmpty() ||
                HomeCache.selectedLibraryGuid != lib.guid)
        ) {
            loadLibrary(lib)
        }
    }
    LaunchedEffect(gridState, libraryItems.size, libraryTotal) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last ->
                val lib = libraries.orEmpty()
                    .firstOrNull { it.guid == selectedLibraryGuid }
                if (lib != null && !libraryLoading && !libraryLoadingMore &&
                    libraryItems.isNotEmpty() &&
                    last >= libraryItems.size - 10 &&
                    (libraryTotal < 0 || libraryItems.size < libraryTotal)
                ) {
                    libraryLoadingMore = true
                    try {
                        val (list, total) =
                            api.libraryItems(session, lib.guid, libraryPage + 1)
                        if (list.isEmpty()) libraryTotal = libraryItems.size
                        else {
                            val known = libraryItems.map { it.guid }.toSet()
                            libraryItems.addAll(list.filter { it.guid !in known })
                            libraryPage += 1; libraryTotal = total
                            HomeCache.libraryItems =
                                libraryItems.take(600)
                            HomeCache.libraryTotal = total
                        }
                    } catch (e: ApiException) {
                        Diag.log("vod", "库卡分页失败 ${e.userMessage()}")
                        libraryTotal = libraryItems.size
                    } finally { libraryLoadingMore = false }
                }
            }
    }

    PreloadPosters(libraryItems) {
        (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) + 1
    }
    // 1.0.19 两行海报完整露出：页面上下内边距/标题间距收紧，
    // 给海报墙让高；卡尺寸由 PosterWallLayout 按可用高反算
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "点播", color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
        }
        Spacer(Modifier.height(2.dp))
        val libs = libraries.orEmpty()
        when {
            libraries == null && error.isEmpty() ->
                LoadingBox("正在加载媒体库…")
            error.isNotEmpty() && libraries == null ->
                ErrorBox(error) { scope.launch { load() } }
            libs.isEmpty() -> EmptyBox(
                "没有可见的媒体库。若飞牛影视里有库，请确认账号权限与 fnStream 是否运行。"
            )
            else -> {
                // 顶部胶囊式分类（各库卡），初始落点选中胶囊
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    items(libs, key = { it.guid }) { lib ->
                        val selected = lib.guid == selectedLibraryGuid
                        TvChip(
                            lib.title,
                            selected = selected,
                            onClick = {
                                if (!selected) {
                                    selectedLibraryGuid = lib.guid
                                    libraryItems.clear()
                                    libraryTotal = -1
                                    HomeCache.selectedLibraryGuid = ""
                                    scope.launch { loadLibrary(lib) }
                                }
                            },
                            focusRequester = if (selected) capsuleFocus else null,
                            big = true,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                when {
                    libraryLoading && libraryItems.isEmpty() ->
                        LoadingBox("正在加载该库…")
                    libraryError.isNotEmpty() && libraryItems.isEmpty() ->
                        ErrorBox(libraryError) {
                            libs.firstOrNull { it.guid == selectedLibraryGuid }
                                ?.let { lib -> scope.launch { loadLibrary(lib) } }
                        }
                    libraryItems.isEmpty() -> EmptyBox("这个库暂时没有条目")
                    else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                        // 1.0.19 每行五不变、间隔拉开（22/20），
                        // 卡宽按可用高反算保两行完整不裁第二行
                        val wall = app.fnstream.mobile.core
                            .PosterWallLayout.layout(
                                maxWidth.value, maxHeight.value,
                            )
                        LazyVerticalGrid(
                        columns = GridCells.Fixed(
                            app.fnstream.mobile.core.PosterWallLayout.COLUMNS
                        ),
                        state = gridState,
                        contentPadding = PaddingValues(
                            horizontal = wall.sidePadDp.dp,
                            vertical = app.fnstream.mobile.core
                                .PosterWallLayout.CONTENT_PAD_V_DP.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(
                            app.fnstream.mobile.core.PosterWallLayout
                                .H_GAP_DP.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(
                            app.fnstream.mobile.core.PosterWallLayout
                                .V_GAP_DP.dp
                        ),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(libraryItems, key = { it.guid }) { item ->
                            MediaCard(
                                item,
                                focusRequester = if (
                                    item.guid == FocusMemory.vodGuid
                                ) {
                                    posterFocus
                                } else {
                                    null
                                },
                            ) {
                                FocusMemory.vodGuid = item.guid
                                onItem(item)
                            }
                        }
                        if (libraryLoadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) { CircularProgressIndicator(color = Accent) }
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

/** 连接页：当前连接状态 + 已保存服务器切换，添加/配对去设置。 */
@Composable
private fun ConnectScreen(
    session: Session,
    store: SessionStore,
    api: FnApi,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitch: (Session) -> Unit,
) {
    var servers by remember {
        mutableStateOf(store.loadServers().ifEmpty { listOf(session) })
    }
    // 1.0.4 去返回按钮：遥控返回键回上一页，初始焦点落首个内容控件
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    var showConnectScan by remember { mutableStateOf(false) }
    var connectStatus by remember { mutableStateOf("") }
    var certPrompt by remember { mutableStateOf<ApiException?>(null) }
    var pendingPair by remember {
        mutableStateOf<Pair<String, String>?>(null)
    }
    var discoveredAddr by remember { mutableStateOf("") }
    var discoveredCode by remember { mutableStateOf("") }
    val connectScope = rememberCoroutineScope()
    fun doScanPair(addr: String, code: String) {
        val base = ServerUrl.normalize(addr)
        if (base.isEmpty() || !PairCode.isValid(code)) {
            connectStatus = "地址或配对码不对：地址填 NAS 的 IP/域名，" +
                "配对码为管理台生成的 8 位"
            return
        }
        connectStatus = "配对登录中…"
        connectScope.launch {
            try {
                val srv = api.pair(base, code, session.deviceName)
                store.addServer(srv)
                store.saveSession(srv)
                servers = store.loadServers()
                connectStatus = ""
                onSwitch(srv)
            } catch (e: ApiException) {
                if (e.kind == ApiErrorKind.CERT &&
                    e.certFingerprint.isNotEmpty()
                ) {
                    pendingPair = addr to code
                    certPrompt = e
                    connectStatus = ""
                } else {
                    connectStatus = e.userMessage()
                }
            } catch (e: Exception) {
                connectStatus = "配对失败：${e.message}"
            }
        }
    }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 40.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "连接", color = TextMain,
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        // 1.0.25 一次扫码连接（取代旧扫码推送确认流程）：
        // 手机双框一次填地址+配对码，推送后直接配对登录并
        // 切换，证书信任弹窗遥控 OK。
        Column(
            Modifier.fillMaxWidth().glass(16.dp).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("当前连接", color = TextSub)
            Text(session.base, color = TextMain,
                style = MaterialTheme.typography.titleLarge)
            Text(
                "账号 ${session.username.ifEmpty { "（服务端未返回账号名）" }}" +
                    if (session.mode == SessionMode.DEVICE) {
                        " · 设备配对" +
                            if (session.isAdmin) "（管理员）" else "（普通账号）"
                    } else {
                        " · 飞牛账号直连"
                    },
                color = TextSub,
            )
            TvButton(
                "扫码连接飞牛 · 一次填地址+配对码",
                onClick = { showConnectScan = true },
                focusRequester = firstFocus,
            )
            TvButton(
                "添加远端地址 / 配对新服务器（去设置）",
                onClick = onOpenSettings,
            )
            if (connectStatus.isNotEmpty()) {
                Text(connectStatus, color = Accent)
            }
        }
        // 1.0.26 连接页自动发现：点选后在本页填配对码配对，
        // 不用去设置手打地址；已保存服务器切换口径不变。
        NasDiscoveryCard(onPick = { nas ->
            discoveredAddr = nas.ip
            connectStatus = "已选 ${nas.title}，填 8 位配对码后点配对登录"
        })
        if (discoveredAddr.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().glass(16.dp).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "配对发现的 NAS：$discoveredAddr:5666",
                    color = TextMain,
                    style = MaterialTheme.typography.titleMedium,
                )
                QrOutlinedTextField(
                    value = discoveredCode,
                    onValueChange = { discoveredCode = it },
                    scanLabel = "配对码",
                    label = { Text("配对码（8 位）") },
                    placeholder = { Text("管理台生成的 8 位配对码") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TvButton(
                    "配对登录这台 NAS",
                    onClick = { doScanPair(discoveredAddr, discoveredCode) },
                )
            }
        }
        Text(
            "已保存的服务器 / 地址", color = TextMain,
            style = MaterialTheme.typography.titleLarge,
        )
        servers.forEach { srv ->
            Row(
                Modifier.fillMaxWidth().glass(14.dp).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(srv.base, color = TextMain,
                        style = MaterialTheme.typography.bodyLarge)
                    Text(
                        srv.username.ifEmpty { "设备配对" } +
                            if (srv.base == session.base) " · 当前" else "",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (srv.base != session.base) {
                    TvButton("切换", onClick = {
                        store.saveSession(srv)
                        onSwitch(srv)
                    })
                    Spacer(Modifier.width(10.dp))
                    TvButton("删除", onClick = {
                        store.removeServer(srv)
                        servers = store.loadServers()
                    })
                }
            }
        }
    }
    if (showConnectScan) {
        ConnectScanDialog(
            onPair = { addr, code ->
                showConnectScan = false
                doScanPair(addr, code)
            },
            onDismiss = { showConnectScan = false },
        )
    }
    certPrompt?.let { e ->
        AlertDialog(
            containerColor = ThemeState.palette.sheetBg,
            titleContentColor = TextMain,
            textContentColor = TextMain,
            shape = androidx.compose.foundation.shape
                .RoundedCornerShape(24.dp),
            onDismissRequest = {
                certPrompt = null
                connectStatus = "已取消信任该证书，未登录。"
            },
            title = { Text("证书不受信任") },
            text = {
                Text(
                    "主机 ${e.certHost} 的证书不受系统信任。\n" +
                        "SHA-256 指纹：\n${e.certFingerprint}\n" +
                        "只有确认这是你自己的 NAS 才信任；" +
                        "按遥控 OK 信任并继续登录。",
                )
            },
            confirmButton = {
                val trustFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    runCatching { trustFocus.requestFocus() }
                }
                TvButton(
                    "信任此证书并继续",
                    focusRequester = trustFocus,
                    onClick = {
                        store.trustFingerprint(
                            e.certHost, e.certFingerprint,
                        )
                        certPrompt = null
                        pendingPair?.let { (addr, code) ->
                            doScanPair(addr, code)
                        }
                    },
                )
            },
            dismissButton = {
                TvButton("取消", onClick = {
                    certPrompt = null
                    connectStatus = "已取消信任该证书，未登录。"
                })
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchScreen(
    session: Session,
    api: FnApi,
    onBack: () -> Unit,
    onItem: (MediaItem) -> Unit,
) {
    var query by remember { mutableStateOf(SearchCache.query) }
    var results by remember { mutableStateOf(SearchCache.results) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val searchContext = LocalContext.current
    val searchPrefs = remember {
        searchContext.getSharedPreferences("search_history", android.content.Context.MODE_PRIVATE)
    }
    var historyWords by remember {
        mutableStateOf(
            (searchPrefs.getString("words", "") ?: "")
                .split("\n").filter { it.isNotBlank() })
    }
    var hotWords by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        val key = app.fnstream.mobile.core.TmdbFill.keyProvider?.invoke().orEmpty()
        if (key.isNotEmpty()) {
            hotWords = runCatching {
                app.fnstream.mobile.core.TmdbDirect.trending(key)
            }.getOrDefault(emptyList())
        }
    }

    // 1.0.15 修搜索竞态：旧搜索后完成不覆盖新搜索结果
    val searchGen = remember {
        app.fnstream.mobile.core.RequestGen()
    }
    fun doSearch(word: String = query) {
        val q = word.trim()
        if (q.isEmpty()) return
        query = q
        historyWords = (listOf(q) + historyWords.filter { it != q }).take(12)
        searchPrefs.edit().putString("words", historyWords.joinToString("\n")).apply()
        loading = true
        error = ""
        val gen = searchGen.next()
        scope.launch {
            try {
                val found = api.search(session, q)
                if (!searchGen.isCurrent(gen)) return@launch
                results = found
                SearchCache.query = q
                SearchCache.results = results
            } catch (e: ApiException) {
                if (!searchGen.isCurrent(gen)) return@launch
                error = e.userMessage()
                results = null
            } finally {
                if (searchGen.isCurrent(gen)) loading = false
            }
        }
    }

    val queryFocus = remember { FocusRequester() }
    val resultFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (FocusMemory.searchGuid.isEmpty()) {
            runCatching { queryFocus.requestFocus() }
        }
    }
    LaunchedEffect(results) {
        val list = results.orEmpty()
        if (list.any { it.guid == FocusMemory.searchGuid }) {
            // 结果卡可能尚未挂载：等一帧再请求，失败重试一次
            kotlinx.coroutines.delay(60)
            val ok = runCatching { resultFocus.requestFocus() }
                .isSuccess
            if (!ok) {
                kotlinx.coroutines.delay(60)
                runCatching { resultFocus.requestFocus() }
            }
        }
    }
    val searchGridState = rememberLazyGridState()
    PreloadPosters(results.orEmpty()) {
        (searchGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) + 1
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "搜索", color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            QrOutlinedTextField(
                value = query,
                onValueChange = { query = it },
                scanLabel = "片名搜索",
                label = { Text("片名") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                fieldModifier = Modifier.focusRequester(queryFocus),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { doSearch() }),
            )
            Spacer(Modifier.width(12.dp))
            TvButton(
                if (loading) "搜索中…" else "搜索",
                onClick = { doSearch() },
                enabled = !loading,
            )
        }
        Spacer(Modifier.height(10.dp))
        when {
            loading -> LoadingBox("正在搜索本地与在线源，慢源可能要等几秒…")
            error.isNotEmpty() -> ErrorBox(error) { doSearch() }
            results == null -> Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (historyWords.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "最近搜索", color = TextMain,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.weight(1f))
                        TvButton("清空", onClick = {
                            historyWords = emptyList()
                            searchPrefs.edit().remove("words").apply()
                        })
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    ) {
                        items(historyWords, key = { it }) { w ->
                            TvChip(w, selected = false, onClick = { doSearch(w) })
                        }
                    }
                }
                if (hotWords.isNotEmpty()) {
                    Text(
                        "热门（TMDB 本周）", color = TextMain,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    ) {
                        items(hotWords, key = { it }) { w ->
                            TvChip(w, selected = false, onClick = { doSearch(w) })
                        }
                    }
                }
                if (historyWords.isEmpty() && hotWords.isEmpty()) {
                    EmptyBox("输入片名后搜索；在设置里填 TMDB Key 后这里显示热门")
                }
            }
            results!!.isEmpty() -> EmptyBox("没有搜到，换个关键词试试")
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val wall = app.fnstream.mobile.core.PosterWallLayout
                    .layout(maxWidth.value, maxHeight.value)
                LazyVerticalGrid(
                columns = GridCells.Fixed(
                    app.fnstream.mobile.core.PosterWallLayout.COLUMNS
                ),
                state = searchGridState,
                contentPadding = PaddingValues(
                    horizontal = wall.sidePadDp.dp,
                    vertical = app.fnstream.mobile.core.PosterWallLayout
                        .CONTENT_PAD_V_DP.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(
                    app.fnstream.mobile.core.PosterWallLayout.H_GAP_DP.dp
                ),
                verticalArrangement = Arrangement.spacedBy(
                    app.fnstream.mobile.core.PosterWallLayout.V_GAP_DP.dp
                ),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(results!!, key = { it.guid }) { item ->
                    MediaCard(
                        item,
                        focusRequester = if (
                            item.guid == FocusMemory.searchGuid
                        ) {
                            resultFocus
                        } else {
                            null
                        },
                    ) {
                        FocusMemory.searchGuid = item.guid
                        onItem(item)
                    }
                }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(
    session: Session,
    api: FnApi,
    item: MediaItem,
    onBack: () -> Unit,
    onItem: (MediaItem) -> Unit,
    onPlay: (String, String, List<MediaItem>, Int, List<String>) -> Unit,
) {
    var detail by remember { mutableStateOf<MediaItem?>(null) }
    var children by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var seasons by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var episodes by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedSeason by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var favorite by remember { mutableStateOf(item.isFavorite) }
    var cast by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()

    suspend fun loadEpisodes(season: MediaItem) {
        episodes = try {
            api.episodes(session, season.guid)
        } catch (e: ApiException) {
            Diag.log("detail", "取集失败 ${e.userMessage()}")
            emptyList()
        }
    }

    suspend fun load() {
        loading = true
        error = ""
        try {
            // 批次A第3项：detail/children/seasons 按条目已知形态并行拉取，
            // detail 一返回就上屏放行预览与焦点；TMDB 补全后台回填不挡主链。
            kotlinx.coroutines.coroutineScope {
                val detailDef = async {
                    var err: ApiException? = null
                    val d = try {
                        api.detail(session, item.guid)
                    } catch (e: ApiException) {
                        err = e
                        null
                    }
                    d to err
                }
                val childrenDef: kotlinx.coroutines.Deferred<List<MediaItem>>? =
                    if (item.isDirectory) async {
                    runCatching { api.children(session, item.guid) }
                        .getOrDefault(emptyList())
                } else null
                val seasonsDef: kotlinx.coroutines.Deferred<List<MediaItem>>? =
                    if (item.isTv || item.numberOfSeasons > 0) {
                    async {
                        try {
                            api.seasons(session, item.guid)
                        } catch (_: ApiException) {
                            emptyList()
                        }
                    }
                } else null
                val (d, detailError) = detailDef.await()
                if (detailError != null) {
                    // 线路文件夹详情可能不存在，回退到子项列表
                    children = childrenDef?.await()
                        ?: runCatching { api.children(session, item.guid) }
                            .getOrDefault(emptyList())
                    detail = item
                    if (children.isEmpty()) error = detailError.userMessage()
                    return@coroutineScope
                }
                detail = d ?: item
                favorite = (d ?: item).isFavorite
                val cur = detail!!
                if (cur.overview.isEmpty() || cur.score.isEmpty()) {
                    scope.launch {
                        app.fnstream.mobile.core.TmdbFill.fill(cur)
                            ?.let { meta ->
                                cast = meta.cast
                                if (detail?.guid == cur.guid) {
                                    detail = cur.copy(
                                        overview = cur.overview
                                            .ifEmpty { meta.overview },
                                        score = cur.score
                                            .ifEmpty { meta.score },
                                    )
                                }
                            }
                    }
                }
                val effective = d ?: item
                children = childrenDef?.await()
                    ?: if (effective.isDirectory) {
                        api.children(session, item.guid)
                    } else emptyList()
                seasons = seasonsDef?.await()
                    ?: if (effective.isTv ||
                        effective.numberOfSeasons > 0
                    ) {
                        try {
                            api.seasons(session, item.guid)
                        } catch (_: ApiException) {
                            emptyList()
                        }
                    } else emptyList()
                if (seasons.isNotEmpty()) {
                    selectedSeason = 0
                    loadEpisodes(seasons[0])
                }
            }
        } catch (e: ApiException) {
            error = e.userMessage()
        } finally {
            loading = false
        }
    }

    LaunchedEffect(item.guid) { load() }

    val shown = detail ?: item
    // 短剧判定上下文：只用详情实际字段（库/分类/站源/父级/genres）
    val playHints = listOf(
        shown.ancestorName, shown.parentTitle, shown.tvTitle,
        item.ancestorName, item.parentTitle, item.tvTitle,
    ) + shown.genres + item.genres
    val playFocus = remember { FocusRequester() }
    val firstLineFocus = remember { FocusRequester() }
    // 动态按钮稳定 ID 焦点链（1.0.13）：线路/季/选集/动作
    // 全部注册，从播放返回详情回原卡片/原按钮
    val focusRegistry = remember {
        mutableMapOf<String, FocusRequester>()
    }
    fun regFocus(id: String): FocusRequester =
        focusRegistry.getOrPut(id) { FocusRequester() }
    fun onDetailFocused(id: String) {
        FocusMemory.detailGuid = item.guid
        FocusMemory.detailFocusId = id
    }
    var focusDone by remember { mutableStateOf(false) }
    var showOverview by remember { mutableStateOf(false) }
    LaunchedEffect(detail, children.size, episodes.size) {
        if (!focusDone && (detail != null || children.isNotEmpty())) {
            // 恢复目标在选集/线路里但列表还没加载完：等下一轮，
            // 不先落到别处把 focusDone 用掉
            val wantId = if (FocusMemory.detailGuid == item.guid) {
                FocusMemory.detailFocusId
            } else {
                ""
            }
            if ((wantId.startsWith("episode:") && episodes.isEmpty() &&
                    seasons.isNotEmpty()) ||
                (wantId.startsWith("line:") && children.isEmpty() &&
                    item.isDirectory)
            ) {
                return@LaunchedEffect
            }
            // 先等一帧让动态按钮注册进焦点链再恢复
            kotlinx.coroutines.delay(60)
            val restoreId = if (FocusMemory.detailGuid == item.guid) {
                app.fnstream.mobile.core.FocusRestorePolicy
                    .pickRestore(
                        FocusMemory.detailFocusId,
                        focusRegistry.keys.toList(),
                    )
            } else {
                null
            }
            // 1.0.15 修焦点恢复静默失败：requestFocus() 返回
            // Unit 且失败不抛（未挂载时静默），旧版 runCatching
            // 后恒 true，恢复失败也不走兜底。先清记忆、请求后
            // 等一帧以 onFocused 回调写回的 ID 实证是否真落焦。
            var restored = false
            if (restoreId != null) {
                FocusMemory.detailFocusId = ""
                runCatching {
                    focusRegistry[restoreId]?.requestFocus()
                }
                kotlinx.coroutines.delay(90)
                restored = FocusMemory.detailFocusId == restoreId
                if (!restored) {
                    // 未落焦：重试一次再判定，仍失败走下方兜底
                    runCatching {
                        focusRegistry[restoreId]?.requestFocus()
                    }
                    kotlinx.coroutines.delay(90)
                    restored = FocusMemory.detailFocusId == restoreId
                }
            }
            if (!restored) {
                runCatching {
                    if (children.isEmpty() && shown.canPlay &&
                        !shown.isDirectory
                    ) {
                        playFocus.requestFocus()
                    } else if (children.isNotEmpty()) {
                        firstLineFocus.requestFocus()
                    } else {
                        playFocus.requestFocus()
                    }
                }
            }
            focusDone = true
        }
    }
    fun toggleFavorite() {
        val target = !favorite
        favorite = target
        scope.launch {
            try {
                api.setFavorite(session, item.guid, target)
            } catch (e: ApiException) {
                favorite = !target
                Diag.log("favorite", "收藏切换失败 ${e.userMessage()}")
            }
        }
    }
    // 0.2.1 缩放：预览窗/标题/简介/收藏换源/线路/选集 1080p 一屏
    // 合理布局（原预览被截、线路选集过大）。有线路/选集时预览窗
    // 收窄给下方让高；选集 96dp 小按钮多列，网格内滚动看全部。
    val compactDetail = children.isNotEmpty() || episodes.isNotEmpty()
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    shown.displayTitle, color = TextMain,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (loading) {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.width(10.dp))
                    Text("正在加载详情…", color = TextSub)
                }
            }
        }
        if (error.isNotEmpty() && detail == null && children.isEmpty()) {
            item { ErrorBox(error) { scope.launch { load() } } }
        }
        // 左上预览窗 + 右侧规格/站源/简介/收藏/换源
        item {
            Row {
                DetailPreview(
                    session = session,
                    api = api,
                    item = shown,
                    canPreview = children.isEmpty() &&
                        shown.canPlay && !shown.isDirectory,
                    onPlayFull = {
                        if (children.isEmpty() && shown.canPlay &&
                            !shown.isDirectory
                        ) {
                            onPlay(item.guid, shown.displayTitle, episodes, -1, playHints)
                        } else {
                            runCatching { firstLineFocus.requestFocus() }
                        }
                    },
                    modifier = Modifier.weight(
                        if (compactDetail) 0.78f else 1.1f
                    ),
                )
                Spacer(Modifier.width(24.dp))
                Column(
                    Modifier.weight(if (compactDetail) 1.22f else 0.9f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val spec = listOf(
                        shown.year,
                        if (shown.score.isNotEmpty()) "★${shown.score}" else "",
                        shown.genres.joinToString("/"),
                        if (shown.numberOfEpisodes > 0) {
                            "共${shown.numberOfEpisodes}集"
                        } else {
                            ""
                        },
                        if (shown.numberOfSeasons > 0) {
                            "共${shown.numberOfSeasons}季"
                        } else {
                            ""
                        },
                    ).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (spec.isNotEmpty()) {
                        Text(
                            spec, color = TextSub,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    }
                    if (shown.ancestorName.isNotEmpty()) {
                        Text(
                            "站源 / 库：${shown.ancestorName}",
                            color = TextSub,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    }
                    if (shown.overview.isNotEmpty()) {
                        Text(
                            shown.overview, color = TextMain,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (showOverview) 8 else 3,
                            overflow =
                                androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                    if (cast.isNotEmpty()) {
                        Text(
                            "演职员（TMDB）：${cast.joinToString("、")}",
                            color = TextSub,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow =
                                androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (children.isEmpty() && shown.canPlay &&
                            !shown.isDirectory
                        ) {
                            TvButton(
                                if (episodes.isNotEmpty()) {
                                    "播放 / 继续观看"
                                } else {
                                    "播放"
                                },
                                onClick = {
                                    onPlay(
                                        item.guid, shown.displayTitle,
                                        episodes, -1, playHints,
                                    )
                                },
                                focusRequester = playFocus,
                                focusId = "action:play",
                                onFocused = { id ->
                                    focusRegistry[id] = playFocus
                                    onDetailFocused(id)
                                },
                            )
                        }
                        TvButton(
                            if (showOverview) "收起简介" else "简介",
                            onClick = { showOverview = !showOverview },
                            selected = showOverview,
                            enabled = shown.overview.isNotEmpty(),
                            focusRequester = regFocus("action:overview"),
                            focusId = "action:overview",
                            onFocused = { onDetailFocused(it) },
                        )
                        TvButton(
                            if (favorite) "已收藏" else "收藏",
                            onClick = { toggleFavorite() },
                            selected = favorite,
                            focusRequester = if (
                                children.isNotEmpty() ||
                                !shown.canPlay || shown.isDirectory
                            ) {
                                playFocus
                            } else {
                                regFocus("action:favorite")
                            },
                            focusId = "action:favorite",
                            onFocused = { onDetailFocused(it) },
                        )
                        TvButton(
                            "换源",
                            onClick = {
                                runCatching { firstLineFocus.requestFocus() }
                            },
                            enabled = children.isNotEmpty(),
                            focusRequester = regFocus("action:source"),
                            focusId = "action:source",
                            onFocused = { onDetailFocused(it) },
                        )
                    }
                    if (children.isEmpty()) {
                        Text(
                            "当前只有一个站源，无其它线路可换",
                            color = TextSub,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        if (children.isNotEmpty()) {
            item {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "线路 / 子项", color = TextMain,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "点一条线路进入选集或播放；起播仍由 NAS 竞速选线。",
                            color = TextSub,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp, vertical = 6.dp,
                        ),
                    ) {
                        items(children, key = { it.guid }) { child ->
                            TvButton(
                                child.displayTitle.ifEmpty { child.title },
                                onClick = {
                                    if (child.isEpisode) {
                                        onPlay(
                                            child.guid, child.displayTitle,
                                            children, children.indexOf(child),
                                            playHints + listOf(
                                                child.ancestorName,
                                                child.parentTitle,
                                                child.tvTitle,
                                            ) + child.genres,
                                        )
                                    } else {
                                        onItem(child)
                                    }
                                },
                                focusRequester = if (child == children.first()) {
                                    firstLineFocus
                                } else {
                                    regFocus(
                                        app.fnstream.mobile.core
                                            .FocusRestorePolicy
                                            .stableId("line", child.guid)
                                    )
                                },
                                focusId = app.fnstream.mobile.core
                                    .FocusRestorePolicy
                                    .stableId("line", child.guid),
                                onFocused = { id ->
                                    if (child == children.first()) {
                                        focusRegistry[id] = firstLineFocus
                                    }
                                    onDetailFocused(id)
                                },
                            )
                        }
                    }
                }
            }
        }
        if (seasons.size > 1) {
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    items(seasons, key = { it.guid }) { season ->
                        val index = seasons.indexOf(season)
                        TvChip(
                            season.title.ifEmpty { "第${season.seasonNumber}季" },
                            selected = index == selectedSeason,
                            onClick = {
                                selectedSeason = index
                                scope.launch { loadEpisodes(season) }
                            },
                            focusRequester = regFocus("season:$index"),
                            focusId = "season:$index",
                            onFocused = { onDetailFocused(it) },
                        )
                    }
                }
            }
        }
        if (episodes.isNotEmpty()) {
            item {
                Column {
                    Text(
                        "选集（${episodes.size}）", color = TextMain,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    // 小按钮多列：96dp 列宽约 8 列，一屏先见 3 行
                    // （有季切换时 2 行），其余在网格内滚动。
                    val visibleRows = if (seasons.size > 1) 2 else 3
                    val totalRows = (episodes.size + 7) / 8
                    val rows = minOf(totalRows, visibleRows)
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(96.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp, vertical = 6.dp,
                        ),
                        modifier = Modifier.height(
                            (rows * 40 + (rows - 1) * 10 + 12).dp
                        ),
                    ) {
                        items(episodes, key = { it.guid }) { ep ->
                            val index = episodes.indexOf(ep)
                            TvButton(
                                ep.title.ifEmpty { "第${index + 1}集" },
                                onClick = {
                                    onPlay(
                                        ep.guid,
                                        ep.title.ifEmpty { "第${index + 1}集" },
                                        episodes,
                                        index,
                                        playHints,
                                    )
                                },
                                modifier = Modifier.fillMaxWidth().height(40.dp),
                                focusRequester = regFocus("episode:$index"),
                                focusId = "episode:$index",
                                onFocused = { onDetailFocused(it) },
                            )
                        }
                    }
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    session: Session,
    store: SessionStore,
    api: FnApi,
    onBack: () -> Unit,
    onSwitch: (Session) -> Unit = {},
    onLogout: () -> Unit,
) {
    var diagText by remember { mutableStateOf(app.fnstream.mobile.core.Perf.summaryText() + "\n" + app.fnstream.mobile.core.PosterDiag.samplesText() + "\n" + app.fnstream.mobile.core.TmdbFill.diagLine() + "\n" + Diag.dump()) }
    // 诊断日志自动更新（0.2.1 去掉刷新按钮）
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(3000)
            diagText = app.fnstream.mobile.core.Perf.summaryText() +
                "\n" + app.fnstream.mobile.core.PosterDiag.samplesText() +
                "\n" + app.fnstream.mobile.core.TmdbFill.diagLine() +
                "\n" + Diag.dump()
        }
    }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    // 设置初始焦点由首个卡片控件承接，
    // 方向键下移进订阅/播放设置
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 40.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "设置", color = TextMain,
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        // 1.0.25 去掉扫码连接飞牛入口，初始焦点落直接订阅卡
        // 首个控件；配对走下方服务器卡原配对码方式。
        DirectSubsCard(store, session, api, firstFocus)
        PlaybackSettingsCard()
        // 多服务器 / 远端连接（池田追加）：局域网+远端地址列表，
            // 切换保留各自配对令牌，证书 pin 按主机分别保存。
            // 远端支持 DDNS/反代域名直达 5667；FN ID 授权未跑通不支持。
            var servers by remember {
                mutableStateOf(store.loadServers().ifEmpty { listOf(session) })
            }
            var remoteAddress by remember { mutableStateOf("") }
            var newPairCode by remember { mutableStateOf("") }
            var serverStatus by remember { mutableStateOf("") }
            var showConnectScan by remember { mutableStateOf(false) }
            var certPrompt by remember {
                mutableStateOf<ApiException?>(null)
            }
            var pendingPair by remember {
                mutableStateOf<Pair<String, String>?>(null)
            }
            val serverScope = rememberCoroutineScope()
            fun doPairNewServer(addr: String, code: String) {
                remoteAddress = addr
                newPairCode = code
                val base = ServerUrl.normalize(addr)
                if (base.isEmpty() || !PairCode.isValid(code)) {
                    serverStatus = "先填新 NAS 地址与 8 位配对码"
                    return
                }
                serverStatus = "配对登录中…"
                serverScope.launch {
                    try {
                        val srv = api.pair(
                            base, code, session.deviceName,
                        )
                        store.addServer(srv)
                        store.saveSession(srv)
                        servers = store.loadServers()
                        newPairCode = ""
                        serverStatus = "已配对并切换到新服务器"
                        onSwitch(srv)
                    } catch (e: ApiException) {
                        if (e.kind == ApiErrorKind.CERT &&
                            e.certFingerprint.isNotEmpty()
                        ) {
                            pendingPair = addr to code
                            certPrompt = e
                            serverStatus = ""
                        } else {
                            serverStatus = e.userMessage()
                        }
                    } catch (e: Exception) {
                        serverStatus = "配对失败：${e.message}"
                    }
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = Surface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("服务器 / 远端连接", color = TextMain,
                        style = MaterialTheme.typography.titleMedium)
                    Text(
                        "可保存多台 NAS / 多个地址（局域网、DDNS、反代域名），" +
                            "切换保留各自配对令牌。远端地址填域名直达 5667；" +
                            "fnos.net 门户与 FN ID 授权暂不支持。",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    servers.forEach { srv ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(srv.base, color = TextMain,
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    srv.username.ifEmpty { "设备配对" } +
                                        if (srv.base == session.base) " · 当前" else "",
                                    color = TextSub,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (srv.base != session.base) {
                                TvButton("切换", onClick = {
                                    store.saveSession(srv)
                                    onSwitch(srv)
                                })
                                Spacer(Modifier.width(8.dp))
                                TvButton("删除", onClick = {
                                    store.removeServer(srv)
                                    servers = store.loadServers()
                                })
                            }
                        }
                    }
                    TvButton(
                        "扫码连接飞牛 · 一次填地址+配对码",
                        onClick = { showConnectScan = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    NasDiscoveryCard(onPick = { nas ->
                        remoteAddress = nas.ip
                        serverStatus = "已填入发现的 NAS ${nas.title}，" +
                            "填配对码后点配对新服务器"
                    })
                    QrOutlinedTextField(
                        value = remoteAddress,
                        onValueChange = { remoteAddress = it },
                        scanLabel = "远端地址",
                        label = { Text("远端地址（DDNS/反代域名）") },
                        placeholder = { Text("如 nas.example.com:5667") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvButton("保存为远端地址", onClick = {
                            val base = ServerUrl.normalize(remoteAddress)
                            if (base.isEmpty()) {
                                serverStatus = "地址无法识别"
                            } else {
                                // 同一 NAS 远端地址：复用本机设备令牌，
                                // 服务端仍按设备前缀鉴权。
                                val remote = session.copy(base = base)
                                store.addServer(remote)
                                servers = store.loadServers()
                                remoteAddress = ""
                                serverStatus = "已保存远端地址，点切换并测通；" +
                                    "证书不一致时会弹信任确认"
                            }
                        })
                        TvButton("自动测速选通", onClick = {
                            serverStatus = "测速中…"
                            serverScope.launch {
                                var best: Session? = null
                                var bestMs = Long.MAX_VALUE
                                val lines = mutableListOf<String>()
                                for (srv in servers) {
                                    val t0 = System.currentTimeMillis()
                                    val ok = runCatching {
                                        api.validate(srv)
                                    }.getOrDefault(false)
                                    val ms = System.currentTimeMillis() - t0
                                    lines += "${srv.base} " +
                                        if (ok) "${ms}ms" else "不通"
                                    if (ok && ms < bestMs) {
                                        bestMs = ms; best = srv
                                    }
                                }
                                serverStatus = lines.joinToString("；")
                                val b = best
                                if (b != null && b.base != session.base) {
                                    store.saveSession(b)
                                    onSwitch(b)
                                }
                            }
                        })
                    }
                    QrOutlinedTextField(
                        value = newPairCode,
                        onValueChange = { newPairCode = it },
                        scanLabel = "新 NAS 配对码",
                        label = { Text("新 NAS 配对码（配合上面地址）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TvButton("配对新服务器", onClick = {
                        doPairNewServer(remoteAddress, newPairCode)
                    })
                    if (serverStatus.isNotEmpty()) {
                        Text(serverStatus, color = Accent,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (showConnectScan) {
                ConnectScanDialog(
                    onPair = { addr, code ->
                        showConnectScan = false
                        doPairNewServer(addr, code)
                    },
                    onDismiss = { showConnectScan = false },
                )
            }
            certPrompt?.let { e ->
                AlertDialog(
                    containerColor = ThemeState.palette.sheetBg,
                    titleContentColor = TextMain,
                    textContentColor = TextMain,
                    shape = androidx.compose.foundation.shape
                        .RoundedCornerShape(24.dp),
                    onDismissRequest = {
                        certPrompt = null
                        serverStatus = "已取消信任该证书，未登录。"
                    },
                    title = { Text("证书不受信任") },
                    text = {
                        Text(
                            "主机 ${e.certHost} 的证书不受系统信任。\n" +
                                "SHA-256 指纹：\n${e.certFingerprint}\n" +
                                "只有确认这是你自己的 NAS 才信任；" +
                                "按遥控 OK 信任并继续登录。",
                        )
                    },
                    confirmButton = {
                        val trustFocus = remember { FocusRequester() }
                        LaunchedEffect(Unit) {
                            runCatching { trustFocus.requestFocus() }
                        }
                        TvButton(
                            "信任此证书并继续",
                            focusRequester = trustFocus,
                            onClick = {
                                store.trustFingerprint(
                                    e.certHost, e.certFingerprint,
                                )
                                certPrompt = null
                                pendingPair?.let { (addr, code) ->
                                    doPairNewServer(addr, code)
                                }
                            },
                        )
                    },
                    dismissButton = {
                        TvButton("取消", onClick = {
                            certPrompt = null
                            serverStatus = "已取消信任该证书，未登录。"
                        })
                    },
                )
            }
            // TMDB 元数据补全设置（池田改定）：Key 在 app 里填，
            // Keystore 加密保存；海报失败时直连 TMDB 补图。
            var tmdbKey by remember { mutableStateOf("") }
            var tmdbSaved by remember { mutableStateOf(store.loadTmdbKey().isNotEmpty()) }
            var tmdbStatus by remember { mutableStateOf("") }
            val tmdbScope = rememberCoroutineScope()
            Card(
                colors = CardDefaults.cardColors(containerColor = Surface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TMDB 元数据补全", color = TextMain,
                        style = MaterialTheme.typography.titleMedium)
                    Text(
                        "海报加载失败时按片名+年份从 TMDB 补海报/简介/评分。" +
                            "在这里填你的 TMDB API Key（v3 Key 或 v4 读访问令牌均可），" +
                            "加密保存在本机，不上传。成人条目不补全。" +
                            if (tmdbSaved) "当前已保存 Key。" else "当前未填 Key。",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    QrOutlinedTextField(
                        value = tmdbKey,
                        onValueChange = { tmdbKey = it },
                        scanLabel = "TMDB Key",
                        label = { Text("TMDB Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvButton("保存 Key", onClick = {
                            if (tmdbKey.isBlank()) {
                                tmdbStatus = "先填 Key 再保存"
                            } else {
                                store.saveTmdbKey(tmdbKey)
                                tmdbSaved = true
                                tmdbKey = ""
                                tmdbStatus = "已加密保存，回海报墙后自动生效"
                            }
                        })
                        TvButton("测试连接", onClick = {
                            val k = tmdbKey.ifBlank { store.loadTmdbKey() }
                            if (k.isBlank()) {
                                tmdbStatus = "先填 Key 再测试"
                            } else {
                                tmdbStatus = "测试中…"
                                tmdbScope.launch {
                                    tmdbStatus =
                                        app.fnstream.mobile.core.TmdbDirect.test(k)
                                }
                            }
                        })
                        if (tmdbSaved) {
                            TvButton("清除", onClick = {
                                store.clearTmdbKey()
                                tmdbSaved = false
                                tmdbStatus = "已清除本机 Key"
                            })
                        }
                    }
                    if (tmdbStatus.isNotEmpty()) {
                        Text(tmdbStatus, color = Accent,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        TvButton(
            "复制诊断日志（已脱敏）",
            onClick = { clipboard.setText(AnnotatedString(diagText)) },
            modifier = Modifier.fillMaxWidth(),
        )
            Card(
                colors = CardDefaults.cardColors(containerColor = Surface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    diagText,
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        TvButton("清除已信任的自签证书", onClick = {
            store.clearTrustedCerts()
            Diag.log("cert", "已清除已信任证书指纹")
            diagText = Diag.dump()
        })
        TvButton(
            if (session.mode == SessionMode.DEVICE) {
                "退出登录（清除本机设备令牌）"
            } else {
                "退出登录"
            },
            onClick = onLogout,
            modifier = Modifier.fillMaxWidth(),
        )
        if (session.mode == SessionMode.DEVICE) {
            Text(
                "退出只清除本机保存的设备令牌；要在 NAS 上撤销这台设备，" +
                    "去 fnStream 管理台「设备配对」里撤销。",
                color = TextSub,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoritesScreen(
    session: Session,
    api: FnApi,
    store: SessionStore,
    onBack: () -> Unit,
    onItem: (MediaItem) -> Unit,
) {
    var tab by remember { mutableIntStateOf(FavoritesCache.tab) }
    var favorites by remember { mutableStateOf(FavoritesCache.favorites) }
    var history by remember {
        mutableStateOf(
            FavoritesCache.history?.filter {
                it.guid !in store.loadHiddenRecent()
            }
        )
    }
    var error by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<MediaItem?>(null) }
    var pendingClearAll by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun load() {
        error = ""
        try {
            favorites = api.favorites(session)
            FavoritesCache.favorites = favorites
        } catch (e: ApiException) {
            favorites = emptyList()
            error = "收藏加载失败：${e.userMessage()}"
        }
        try {
            history = api.continueWatching(session)
                .filter { it.guid !in store.loadHiddenRecent() }
            FavoritesCache.history = history
        } catch (_: ApiException) {
            history = emptyList()
        }
    }
    LaunchedEffect(Unit) { load() }
    val favFocus = remember { FocusRequester() }
    val favPosterFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (FocusMemory.favoritesGuid.isEmpty()) {
            runCatching { favFocus.requestFocus() }
        }
    }
    LaunchedEffect(favorites, history, tab) {
        val list = (if (tab == 0) favorites else history).orEmpty()
        if (list.any { it.guid == FocusMemory.favoritesGuid }) {
            runCatching { favPosterFocus.requestFocus() }
        }
    }
    val favGridState = rememberLazyGridState()
    PreloadPosters((if (tab == 0) favorites else history).orEmpty()) {
        (favGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) + 1
    }

    /** 删除历史：先本地隐藏保底，再尝试同步服务端并回查验证。 */
    fun deleteHistoryItems(items: List<MediaItem>, label: String) {
        if (items.isEmpty()) return
        store.hideRecentMany(items.map { it.guid })
        val guids = items.map { it.guid }.toSet()
        history = history.orEmpty().filter { it.guid !in guids }
        FavoritesCache.history = history
        HomeCache.continueItems =
            HomeCache.continueItems.filter { it.guid !in guids }
        store.saveRecentCache(HomeCache.continueItems)
        status = "已删除$label，正在同步服务端历史…"
        scope.launch {
            var attempted = false
            for (item in items) {
                if (api.deleteHistory(session, item.guid)) attempted = true
            }
            val remaining = runCatching {
                api.continueWatching(session).count { it.guid in guids }
            }.getOrDefault(guids.size)
            status = if (attempted && remaining == 0) {
                "已删除$label（服务端历史已同步删除）"
            } else {
                "已本地隐藏$label（服务端无历史删除接口，未同步）"
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 10.dp)
            .onPreviewKeyEvent { event ->
                // 观看历史页按菜单键调出一键清除历史
                if (tab == 1 &&
                    event.type == KeyEventType.KeyDown &&
                    (event.key.nativeKeyCode ==
                        android.view.KeyEvent.KEYCODE_MENU ||
                        event.key.nativeKeyCode ==
                        android.view.KeyEvent.KEYCODE_BUTTON_MODE)
                ) {
                    if (!history.isNullOrEmpty()) pendingClearAll = true
                    true
                } else {
                    false
                }
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "收藏 / 历史", color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
            if (tab == 1) {
                Spacer(Modifier.width(18.dp))
                Text(
                    "长按 OK 删除单条 · 菜单键一键清除历史",
                    color = TextSub,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf("我的收藏", "观看历史").forEachIndexed { i, name ->
                TvChip(
                    name,
                    selected = tab == i,
                    onClick = { tab = i; FavoritesCache.tab = i },
                    focusRequester = if (i == 0) favFocus else null,
                    big = true,
                )
            }
            if (tab == 1 && !history.isNullOrEmpty()) {
                TvButton("一键清除历史", onClick = { pendingClearAll = true })
            }
        }
        if (status.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(status, color = Accent)
        }
        Spacer(Modifier.height(6.dp))
        val items = if (tab == 0) favorites else history
        when {
            items == null -> LoadingBox("加载中…")
            items.isEmpty() -> EmptyBox(
                if (error.isNotEmpty()) error
                else if (tab == 0) "暂无收藏，详情页点「收藏」按钮收藏"
                else "暂无观看历史"
            )
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val wall = app.fnstream.mobile.core.PosterWallLayout
                    .layout(maxWidth.value, maxHeight.value)
                LazyVerticalGrid(
                columns = GridCells.Fixed(
                    app.fnstream.mobile.core.PosterWallLayout.COLUMNS
                ),
                state = favGridState,
                contentPadding = PaddingValues(
                    horizontal = wall.sidePadDp.dp,
                    vertical = app.fnstream.mobile.core.PosterWallLayout
                        .CONTENT_PAD_V_DP.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(
                    app.fnstream.mobile.core.PosterWallLayout.H_GAP_DP.dp
                ),
                verticalArrangement = Arrangement.spacedBy(
                    app.fnstream.mobile.core.PosterWallLayout.V_GAP_DP.dp
                ),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(items, key = { it.guid + it.title }) { item ->
                    MediaCard(
                        item,
                        focusRequester = if (
                            item.guid == FocusMemory.favoritesGuid
                        ) {
                            favPosterFocus
                        } else {
                            null
                        },
                        onLongClick = if (tab == 1) {
                            { pendingDelete = item }
                        } else {
                            null
                        },
                    ) {
                        FocusMemory.favoritesGuid = item.guid
                        onItem(item)
                    }
                }
                }
            }
        }
    }
    pendingDelete?.let { target ->
        TvSheet(
            title = "删除观看历史",
            onDismiss = { pendingDelete = null },
        ) {
            val confirmFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                runCatching { confirmFocus.requestFocus() }
            }
            Text(
                "删除「${target.displayTitle}」的观看历史？\n" +
                    "将尝试同步删除服务端历史；服务端无删除接口时本地隐藏。",
                color = TextMain,
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvButton(
                    "删除",
                    onClick = {
                        pendingDelete = null
                        deleteHistoryItems(
                            listOf(target), "「${target.displayTitle}」",
                        )
                        runCatching { favFocus.requestFocus() }
                    },
                    focusRequester = confirmFocus,
                )
                TvButton("取消", onClick = { pendingDelete = null })
            }
        }
    }
    if (pendingClearAll) {
        TvSheet(
            title = "一键清除历史",
            onDismiss = { pendingClearAll = false },
        ) {
            val confirmFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                runCatching { confirmFocus.requestFocus() }
            }
            Text(
                "清除全部 ${history.orEmpty().size} 条观看历史？\n" +
                    "将尝试同步删除服务端历史；服务端无删除接口时本地隐藏，" +
                    "本机不再显示，换设备还会出现。收藏不受影响。",
                color = TextMain,
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvButton(
                    "全部清除",
                    onClick = {
                        val all = history.orEmpty()
                        pendingClearAll = false
                        deleteHistoryItems(all, "全部观看历史")
                        runCatching { favFocus.requestFocus() }
                    },
                    focusRequester = confirmFocus,
                )
                TvButton("取消", onClick = { pendingClearAll = false })
            }
        }
    }
}
