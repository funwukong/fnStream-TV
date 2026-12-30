package app.fnstream.mobile.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fnstream.mobile.core.ApiException
import app.fnstream.mobile.core.CertInfo
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.ServerUrl
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.SessionStore
import app.fnstream.mobile.core.WebOAuth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

private data class CertPrompt(
    val host: String,
    val cn: String,
    val fingerprint: String,
    val handler: SslErrorHandler,
)

/**
 * 网页授权登录（局域网同源）：原生预检拿 app_id → 直达 /signin 官方授权页
 * 由用户在 NAS 页面登录 → 回调 code 后同源 fetch 换 token（原生兜底）。
 * 密码只进 NAS 页面，不经本 App；不内置官方签名密钥。
 *
 * 0.1.4 黑屏修复：0.1.3 先开 http /v/ 空壳页、证书指纹反射取不到就
 * handler.cancel()、WebView 无底色且无错误/进度/超时层，失败即整屏黑。
 * 本版白底 + 进度/状态/错误/超时诊断层，任何失败都明示原因可重试/返回，
 * 证书不一致弹窗确认，绝不静默停黑屏。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebLoginDialog(
    base: String,
    usernameHint: String,
    store: SessionStore,
    api: FnApi,
    onSuccess: (Session) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val nasHost = remember(base) { ServerUrl.hostOf(base) }
    var status by remember { mutableStateOf("正在准备网页授权…") }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var stage by remember { mutableStateOf("config") } // config/signin/exchange/done
    var origin by remember { mutableStateOf(WebOAuth.webOrigin(base)) }
    var finished by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var directMode by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var pageFinished by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf("") }
    var lastError by remember { mutableStateOf("") }
    var consoleSummary by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var preflightVerified by remember { mutableStateOf(false) }
    var certPrompt by remember { mutableStateOf<CertPrompt?>(null) }
    var exchangeCodeValue by remember { mutableStateOf("") }
    var nativeExchangeTried by remember { mutableStateOf(false) }

    fun diagnostic(): String = buildString {
        append("阶段：").append(
            when (stage) {
                "config" -> "读取授权配置"
                "signin" -> "NAS 授权页"
                "exchange" -> "换取令牌"
                else -> stage
            }
        )
        append("\n当前地址：").append(WebOAuth.displayUrl(currentUrl))
        if (lastError.isNotEmpty()) append("\n最后错误：").append(lastError)
        if (consoleSummary.isNotEmpty()) append("\n页面控制台：").append(consoleSummary)
    }

    fun fail(msg: String) {
        val clean = WebOAuth.sanitizeDiagnostic(msg)
        status = clean
        lastError = clean
        errorMessage = clean
        Diag.log("weblogin", clean.take(200))
    }

    fun retry(direct: Boolean = directMode) {
        directMode = direct
        errorMessage = null
        lastError = ""
        consoleSummary = ""
        progress = 0
        pageFinished = false
        currentUrl = ""
        stage = "config"
        finished = false
        nativeExchangeTried = false
        exchangeCodeValue = ""
        status = if (direct) "正在直接打开 NAS 页面…" else "正在准备网页授权…"
        webView?.stopLoading()
        webView = null
        attempt++
    }

    fun onToken(token: String, tokenOrigin: String) {
        if (finished || token.isEmpty()) return
        finished = true
        stage = "done"
        errorMessage = null
        val finalOrigin = tokenOrigin.ifEmpty { origin }
        status = "已拿到授权令牌，正在验证…"
        scope.launch {
            val session = Session(
                finalOrigin,
                usernameHint.trim().ifEmpty { "网页授权" },
                token,
            )
            try {
                if (api.validate(session)) {
                    Diag.log("weblogin", "网页授权登录成功 host=${ServerUrl.hostOf(finalOrigin)}")
                    onSuccess(session)
                } else {
                    finished = false
                    fail("授权令牌验证未通过（user/info 拒绝），请截图此页定责")
                }
            } catch (e: Exception) {
                Diag.log("weblogin", "令牌验证网络异常，保留会话：${e.message?.take(80)}")
                onSuccess(session)
            }
        }
    }

    fun nativeExchange(code: String, reason: String) {
        if (nativeExchangeTried || finished || code.isEmpty()) return
        nativeExchangeTried = true
        status = "页面换令牌未成功，正在用原生请求兜底换令牌…"
        Diag.log("weblogin", "原生兜底换令牌 reason=${reason.take(80)}")
        scope.launch {
            try {
                val (token, finalBase) = api.exchangeOAuthCode(origin, code)
                onToken(token, finalBase)
            } catch (e: Exception) {
                val msg = (e as? ApiException)?.userMessage() ?: e.message.orEmpty()
                fail("换令牌失败：$msg。请截图此页定责，或按遥控返回键回到原生登录。")
            }
        }
    }

    fun exchangeCode(view: WebView?, code: String) {
        if (stage == "exchange" || finished) return
        stage = "exchange"
        exchangeCodeValue = code
        nativeExchangeTried = false
        errorMessage = null
        status = "已获取授权码，正在换取令牌…"
        val pageUrl = view?.url.orEmpty()
        if (view == null || ServerUrl.hostOf(pageUrl) != nasHost) {
            nativeExchange(code, "无同源页面")
            return
        }
        val js = """
            (function(){
              var nonce=String(Math.floor(100000+Math.random()*900000));
              fetch('/v/api/v1/auth',{method:'POST',credentials:'include',
                headers:{'Content-Type':'application/json','x-trim-client':'web'},
                body:JSON.stringify({source:'Trim-NAS',code:${jsString(code)},nonce:nonce})})
              .then(function(r){return r.text();})
              .then(function(t){ if(window.__fnstreamBridge) window.__fnstreamBridge.onAuthResponse(t, location.origin); })
              .catch(function(e){ if(window.__fnstreamBridge) window.__fnstreamBridge.onBridgeError('换令牌请求失败：'+String(e)); });
            })()
        """.trimIndent()
        view.post { view.evaluateJavascript(js, null) }
    }

    fun fetchAppId(view: WebView) {
        if (stage != "config") return
        status = "正在读取 NAS 授权配置…"
        val js = """
            (function(){
              fetch('/v/api/v1/sys/config',{credentials:'include',
                headers:{'x-trim-client':'web'}})
              .then(function(r){return r.text();})
              .then(function(t){ if(window.__fnstreamBridge) window.__fnstreamBridge.onConfigResponse(t, location.origin); })
              .catch(function(e){ if(window.__fnstreamBridge) window.__fnstreamBridge.onBridgeError('读取授权配置失败：'+String(e)); });
            })()
        """.trimIndent()
        view.post { view.evaluateJavascript(js, null) }
    }

    /** 返回 true 表示已拦截（外站/回调），WebView 不再继续加载该 URL。 */
    fun handleUrl(view: WebView, url: String?): Boolean {
        if (url.isNullOrBlank() || finished) return false
        if (url == "about:blank") return false
        currentUrl = url
        val host = ServerUrl.hostOf(url)
        if (host.isNotEmpty() && host != nasHost) {
            view.stopLoading()
            fail("页面跳到了其它主机（${WebOAuth.displayUrl(url)}），已停止网页授权（防令牌外泄）")
            return true
        }
        val code = WebOAuth.oauthCodeFromUrl(url)
        if (code.isNotEmpty()) {
            origin = WebOAuth.originOf(url).ifEmpty { origin }
            exchangeCode(view, code)
            return true
        }
        if (url.contains("/signin")) {
            stage = "signin"
            origin = WebOAuth.originOf(url).ifEmpty { origin }
            status = "请在 NAS 授权页完成登录（密码只输入在 NAS 页面里）"
        }
        return false
    }

    val bridge = remember {
        object {
            private fun postMain(block: () -> Unit) {
                val view = webView
                if (view != null) view.post(block) else scope.launch { block() }
            }

            private fun sameHost(): Boolean {
                val u = webView?.url ?: return false
                return ServerUrl.hostOf(u) == nasHost
            }

            @JavascriptInterface
            fun onConfigResponse(text: String, pageOrigin: String) = postMain {
                if (!sameHost()) return@postMain
                val appId = WebOAuth.appIdFromConfig(text)
                if (appId.isEmpty()) {
                    fail(
                        "NAS 未返回授权 app_id（${WebOAuth.codeMsgSummary(text)}）。" +
                            "可能该入口也限制无签名请求；请截图定责，" +
                            "或等 fnStream 服务端设备配对方案。"
                    )
                    return@postMain
                }
                origin = pageOrigin.ifEmpty { origin }
                stage = "signin"
                pageFinished = false
                progress = 0
                status = "正在跳转 NAS 授权页…"
                Diag.log("weblogin", "已拿到 app_id，跳授权页")
                webView?.loadUrl(WebOAuth.signinUrl(origin, appId))
            }

            @JavascriptInterface
            fun onAuthResponse(text: String, pageOrigin: String) = postMain {
                if (!sameHost()) return@postMain
                val token = WebOAuth.tokenFromAuth(text)
                if (token.isEmpty()) {
                    nativeExchange(
                        exchangeCodeValue,
                        "页面换令牌被拒 ${WebOAuth.codeMsgSummary(text)}",
                    )
                    return@postMain
                }
                onToken(token, pageOrigin)
            }

            @JavascriptInterface
            fun onBridgeError(msg: String) = postMain {
                if (!sameHost()) return@postMain
                if (stage == "exchange" && exchangeCodeValue.isNotEmpty()) {
                    nativeExchange(exchangeCodeValue, msg)
                } else {
                    fail(msg)
                }
            }
        }
    }

    // 首屏超时：20 秒未完成首屏（或换令牌无结果）给出诊断，不黑屏干等。
    LaunchedEffect(attempt, pageFinished, stage) {
        if (finished || errorMessage != null) return@LaunchedEffect
        if (pageFinished && stage != "exchange") return@LaunchedEffect
        delay(20_000)
        if (!finished && errorMessage == null &&
            (!pageFinished || stage == "exchange")
        ) {
            if (stage == "exchange" && exchangeCodeValue.isNotEmpty() &&
                !nativeExchangeTried
            ) {
                nativeExchange(exchangeCodeValue, "页面换令牌超时")
            } else {
                fail("网页授权加载超时（20 秒无首屏或无结果），请重试或截图诊断定责")
            }
        }
    }

    // 准备阶段：原生预检拿 app_id 后直达授权页；直接模式开 NAS 页面兜底。
    LaunchedEffect(attempt) {
        var view: WebView? = null
        repeat(100) {
            view = webView
            if (view != null) return@repeat
            delay(50)
        }
        val target = view ?: return@LaunchedEffect
        if (directMode) {
            origin = WebOAuth.webOrigin(base)
            stage = "config"
            status = "正在打开 NAS 页面…"
            currentUrl = "$origin/v/"
            target.loadUrl("$origin/v/")
            return@LaunchedEffect
        }
        status = "正在读取 NAS 授权配置（原生预检）…"
        try {
            val (appId, finalBase) = api.webOAuthConfig(base)
            origin = finalBase
            preflightVerified = finalBase.startsWith("https://", true) &&
                ServerUrl.hostOf(finalBase) == nasHost &&
                !store.trustedFingerprint(nasHost).isNullOrEmpty()
            stage = "signin"
            status = "正在打开 NAS 授权页…"
            val url = WebOAuth.signinUrl(origin, appId)
            currentUrl = url
            target.loadUrl(url)
        } catch (e: Exception) {
            val msg = (e as? ApiException)?.userMessage() ?: e.message.orEmpty()
            fail("读取 NAS 授权配置失败：$msg。可重试、直接打开 NAS 页面，或按遥控返回键回到原生登录。")
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            certPrompt?.handler?.cancel()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    certPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = {
                prompt.handler.cancel()
                certPrompt = null
                fail("已取消信任网页证书，网页授权停止。可重试或按遥控返回键回到原生登录。")
            },
            title = { Text("网页证书确认") },
            text = {
                Text(
                    "访问主机：${prompt.host}\n" +
                        "证书签发给：${prompt.cn.ifEmpty { "（未知）" }}\n" +
                        "SHA-256 指纹：${prompt.fingerprint.ifEmpty { "（WebView 未能读取）" }}\n\n" +
                        "飞牛证书通常签给 fnos.net 域名，用局域网 IP 访问会出现此确认。" +
                        "确认这是你的 NAS 后再信任；不确认请取消。"
                )
            },
            confirmButton = {
                TvButton(
                    if (prompt.fingerprint.isNotEmpty()) "信任此证书" else "仍要继续一次",
                    onClick = {
                    if (prompt.fingerprint.isNotEmpty()) {
                        store.trustFingerprint(prompt.host, prompt.fingerprint)
                    }
                    certPrompt = null
                    errorMessage = null
                    status = "已信任证书，正在继续打开授权页…"
                    Diag.log(
                        "weblogin",
                        "用户确认信任 WebView 证书 host=${prompt.host} " +
                            "pinned=${prompt.fingerprint.isNotEmpty()}",
                    )
                    prompt.handler.proceed()
                })
            },
            dismissButton = {
                TvButton("取消", onClick = {
                    prompt.handler.cancel()
                    certPrompt = null
                    fail("已取消信任网页证书，网页授权停止。可重试或按遥控返回键回到原生登录。")
                })
            },
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text("网页授权登录", color = TextMain)
            Spacer(Modifier.height(4.dp))
            Text(status, color = TextSub)
            Spacer(Modifier.height(6.dp))
            if (!pageFinished && errorMessage == null && !finished) {
                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = Accent,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = Accent,
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "按遥控返回键回到原生登录",
                    color = TextSub,
                    modifier = Modifier.weight(1f),
                )
                TvButton("重试", onClick = { retry() }, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White),
            ) {
                key(attempt) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webView = this
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                // 白底先行：页面未渲染/失败时不再整屏黑
                                setBackgroundColor(AndroidColor.WHITE)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                @Suppress("DEPRECATION")
                                settings.databaseEnabled = true
                                settings.cacheMode = WebSettings.LOAD_DEFAULT
                                settings.loadsImagesAutomatically = true
                                settings.blockNetworkImage = false
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.textZoom = 100
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(false)
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.mixedContentMode =
                                    WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.userAgentString =
                                    "Mozilla/5.0 (Linux; Android 14; Mobile) " +
                                        "AppleWebKit/537.36 (KHTML, like Gecko) " +
                                        "Chrome/131.0.0.0 Mobile Safari/537.36"
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance()
                                    .setAcceptThirdPartyCookies(this, true)
                                addJavascriptInterface(bridge, "__fnstreamBridge")
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(
                                        view: WebView,
                                        newProgress: Int,
                                    ) {
                                        progress = newProgress
                                    }

                                    override fun onConsoleMessage(
                                        consoleMessage: ConsoleMessage,
                                    ): Boolean {
                                        if (consoleMessage.messageLevel() ==
                                            ConsoleMessage.MessageLevel.ERROR ||
                                            consoleMessage.messageLevel() ==
                                            ConsoleMessage.MessageLevel.WARNING
                                        ) {
                                            val summary = WebOAuth.sanitizeDiagnostic(
                                                "${consoleMessage.messageLevel()} " +
                                                    consoleMessage.message().orEmpty() +
                                                    " @${consoleMessage.sourceId().orEmpty()}" +
                                                    ":${consoleMessage.lineNumber()}"
                                            )
                                            consoleSummary = summary
                                            Diag.log("weblogin-console", summary)
                                        }
                                        return true
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView,
                                        request: WebResourceRequest,
                                    ): Boolean = handleUrl(view, request.url?.toString())

                                    override fun onPageStarted(
                                        view: WebView,
                                        url: String?,
                                        favicon: Bitmap?,
                                    ) {
                                        if (url != null && url != "about:blank") {
                                            currentUrl = url
                                            pageFinished = false
                                            if (stage == "signin") {
                                                status = "正在加载 NAS 授权页…"
                                            }
                                        }
                                        handleUrl(view, url)
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        if (url.isNullOrBlank() || url == "about:blank") return
                                        currentUrl = url
                                        progress = 100
                                        pageFinished = true
                                        Diag.log(
                                            "weblogin",
                                            "页面加载完成 ${WebOAuth.displayUrl(url)} stage=$stage",
                                        )
                                        handleUrl(view, url)
                                        if (stage == "config" &&
                                            ServerUrl.hostOf(url) == nasHost
                                        ) {
                                            origin = WebOAuth.originOf(url).ifEmpty { origin }
                                            fetchAppId(view)
                                        } else if (stage == "signin" && errorMessage == null) {
                                            status = "请在 NAS 授权页完成登录" +
                                                "（密码只输入在 NAS 页面里）"
                                        }
                                    }

                                    override fun onReceivedError(
                                        view: WebView,
                                        request: WebResourceRequest,
                                        error: WebResourceError,
                                    ) {
                                        val msg = "页面资源加载失败" +
                                            "（${error.errorCode} ${error.description}）" +
                                            " ${WebOAuth.displayUrl(request.url?.toString())}"
                                        lastError = WebOAuth.sanitizeDiagnostic(msg)
                                        Diag.log("weblogin", lastError)
                                        if (request.isForMainFrame) {
                                            fail("授权页加载失败：$lastError。可重试或按遥控返回键回到原生登录。")
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView,
                                        request: WebResourceRequest,
                                        errorResponse: WebResourceResponse,
                                    ) {
                                        val msg = "HTTP ${errorResponse.statusCode} " +
                                            WebOAuth.displayUrl(request.url?.toString())
                                        lastError = msg
                                        Diag.log("weblogin", "页面 HTTP 错误 $msg")
                                        if (request.isForMainFrame &&
                                            errorResponse.statusCode >= 500
                                        ) {
                                            fail("授权页服务器错误：$msg。可重试或截图定责。")
                                        }
                                    }

                                    override fun onRenderProcessGone(
                                        view: WebView,
                                        detail: RenderProcessGoneDetail,
                                    ): Boolean {
                                        fail("网页渲染进程已退出，请点重试重新打开授权页")
                                        return true
                                    }

                                    override fun onReceivedSslError(
                                        view: WebView,
                                        handler: SslErrorHandler,
                                        error: SslError,
                                    ) {
                                        val host = ServerUrl.hostOf(error.url.orEmpty())
                                        val pin = store.trustedFingerprint(host)
                                        val fp = sslFingerprint(error)
                                        if (WebOAuth.shouldProceedSsl(
                                                host, nasHost, fp, pin, preflightVerified,
                                            )
                                        ) {
                                            Diag.log(
                                                "weblogin",
                                                "WebView 证书放行 host=$host " +
                                                    "fpReadable=${fp.isNotEmpty()} " +
                                                    "preflight=$preflightVerified",
                                            )
                                            handler.proceed()
                                        } else if (host == nasHost) {
                                            // 不一致/未确认：弹窗让用户决定，不静默取消黑屏
                                            status = "等待确认网页证书…"
                                            certPrompt = CertPrompt(
                                                host = host,
                                                cn = error.certificate.issuedTo.cName.orEmpty(),
                                                fingerprint = fp,
                                                handler = handler,
                                            )
                                        } else {
                                            handler.cancel()
                                            fail(
                                                "网页跳到其它主机的证书校验，已停止" +
                                                    "（${WebOAuth.displayUrl(error.url)}）"
                                            )
                                        }
                                    }
                                }
                                loadUrl("about:blank")
                            }
                        },
                        onRelease = { view ->
                            view.stopLoading()
                            view.destroy()
                            if (webView == view) webView = null
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (!pageFinished && errorMessage == null && !finished) {
                    Column(
                        Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.92f))
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(color = Accent)
                        Spacer(Modifier.height(10.dp))
                        Text(status, color = Color(0xFF334155))
                    }
                }

                errorMessage?.let { message ->
                    Column(
                        Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(16.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("网页授权未完成", color = Color(0xFF0F172A))
                        Spacer(Modifier.height(8.dp))
                        Text(message, color = Color(0xFF475569))
                        Spacer(Modifier.height(8.dp))
                        Text(diagnostic(), color = Color(0xFF64748B))
                        Spacer(Modifier.height(16.dp))
                        TvButton(
                            "重试网页授权",
                            onClick = { retry(direct = false) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        TvButton(
                            "直接打开 NAS 页面",
                            onClick = { retry(direct = true) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "按遥控返回键回到原生登录",
                            color = Color(0xFF64748B),
                        )
                    }
                }
            }
        }
    }
}

private fun jsString(s: String): String =
    "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

/** 从 WebView SslError 提取叶子证书 SHA-256 指纹（与原生 pin 同格式；取不到返回空走预检/弹窗）。 */
private fun sslFingerprint(error: SslError): String = try {
    val b = android.os.Bundle()
    error.certificate.javaClass
        .getMethod("saveState", android.os.Bundle::class.java)
        .invoke(error.certificate, b)
    @Suppress("DEPRECATION")
    val bytes = b.getByteArray("x509-certificate")
    if (bytes == null) {
        ""
    } else {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
        CertInfo.of(cert).fingerprint
    }
} catch (_: Exception) {
    ""
}
