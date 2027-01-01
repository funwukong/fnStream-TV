package app.fnstream.mobile.core

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.random.Random

enum class ApiErrorKind {
    NETWORK, TIMEOUT, HTML, AUTH_EXPIRED, DEVICE_EXPIRED, PASSWORD, SERVER, PARSE, CERT, REDIRECT
}

/** 证书问题分类：链不受系统信任（自签）/ 链正规但签发域名与访问主机对不上（如飞牛 fnos.net 证书用 IP 访问）。 */
enum class CertReason { UNTRUSTED_CHAIN, HOSTNAME_MISMATCH }

class ApiException(
    val kind: ApiErrorKind,
    message: String,
    val httpCode: Int = 0,
    val serverCode: Int = 0,
    val certHost: String = "",
    val certFingerprint: String = "",
    val certCn: String = "",
    val certSans: List<String> = emptyList(),
    val certReason: CertReason? = null,
) : Exception(message) {
    fun userMessage(): String = when (kind) {
        ApiErrorKind.NETWORK -> "连不上服务器：${message.orEmpty()}"
        ApiErrorKind.TIMEOUT -> "请求超时（${message.orEmpty()}），可点重试"
        ApiErrorKind.HTML -> "地址返回的是网页不是接口数据：${message.orEmpty()}"
        ApiErrorKind.AUTH_EXPIRED -> "登录已过期，请重新登录"
        ApiErrorKind.DEVICE_EXPIRED ->
            "设备配对已失效（设备令牌可能已被撤销或过期），请重新配对：" +
                "去 fnStream 管理台「设备配对」生成新配对码，再在本机重新配对。" +
                (if (message.isNullOrBlank()) "" else "服务端原话：$message")
        ApiErrorKind.PASSWORD ->
            "服务端拒绝登录（HTTP $httpCode，code=$serverCode" +
                (if (message.isNullOrBlank()) "" else "，服务端原话：$message") +
                "）。飞牛可能对该端口的无签名第三方请求做了限制，" +
                "请改用上方「设备配对」，或试下方其它登录方式里的「网页授权登录」；" +
                "诊断日志已记录 code/msg 供定责。"
        ApiErrorKind.SERVER -> message.orEmpty()
        ApiErrorKind.PARSE -> "服务端返回无法解析：$message"
        ApiErrorKind.CERT -> "证书不受信任：$message"
        ApiErrorKind.REDIRECT -> "服务器重定向异常：$message"
    }
}

/** 服务端叶子证书摘要（供信任弹窗展示与诊断脱敏记录）。 */
data class CertInfo(
    val fingerprint: String,
    val cn: String,
    val sans: List<String>,
) {
    companion object {
        fun of(cert: X509Certificate): CertInfo {
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            val fp = digest.joinToString(":") { "%02X".format(it) }
            val sans = try {
                cert.subjectAlternativeNames.orEmpty()
                    .filter { it.size >= 2 && (it[0] == 2 || it[0] == 7) }
                    .map { it[1].toString() }
            } catch (_: Exception) {
                emptyList()
            }
            return CertInfo(fp, extractCn(cert.subjectX500Principal.name), sans)
        }

        /** 从 DN 里取 CN（处理简单转义；取不到返回空）。 */
        fun extractCn(dn: String): String {
            val m = Regex("""(?i)(?:^|,)\s*CN=((?:\\.|[^,])*)""").find(dn) ?: return ""
            return m.groupValues[1].replace("\\,", ",").replace("\\=", "=").trim()
        }
    }
}

/**
 * 证书 pin 判定：主机名校验通过直接放行；对不上时只有叶子指纹与用户
 * 已确认保存的 pin 完全一致才放行。无 pin / 证书已变化一律拒绝并走
 * 显式信任弹窗（取消即不放行）。绝不全局关主机名校验。
 */
object CertPin {
    fun allow(hostnameMatches: Boolean, leafFingerprint: String, trustedFingerprint: String?): Boolean =
        hostnameMatches ||
            (leafFingerprint.isNotEmpty() && leafFingerprint == trustedFingerprint)
}

private class CertUntrustedException(
    val host: String,
    val info: CertInfo,
) : CertificateException("untrusted certificate for $host")

/**
 * 飞牛影视接口客户端（干净重写，只借鉴协议形态）。
 * - 登录 POST /v/api/v1/login；请求带 Authorization + Trim-MC-token cookie。
 * - POST body 追加 nonce；不内置任何官方签名密钥，先验证 5666 入口无 Authx 可通。
 * - 重定向只跟随同主机（scheme/port 可变并回写 base），防密码/令牌被带到外站；
 *   网关 Set-Cookie 内存捕获并回放，登录恒带 Cookie: mode=relay。
 * - 设备配对模式：全部接口改走 /v/api/ext/device 前缀 + 设备令牌头，
 *   由 fnStream 服务端在 NAS 内代理飞牛接口，绕开 5666/5667 Authx 签名限制；
 *   响应同主机 /v/... URL 改写到设备前缀，第三方 URL 不改不带令牌。
 * - https 证书（自签链 / 飞牛 fnos.net 证书用 IP 访问主机名对不上）：默认拒绝，
 *   用户显式确认后按 主机+指纹 pin；证书变化重新确认。API/海报/播放共用同一 client。
 */
class FnApi(private val trustedFingerprint: (String) -> String?) {

    constructor(store: SessionStore) : this({ store.trustedFingerprint(it) })

    private val clients = mutableMapOf<String, OkHttpClient>()
    private val cookieJar = CookieJar()

    /** 每主机最近一次见到的叶子证书（链校验/主机名校验时记录，供报错弹窗展示）。 */
    private val lastCert = java.util.concurrent.ConcurrentHashMap<String, CertInfo>()

    @Synchronized
    fun httpClient(base: String): OkHttpClient {
        val host = ServerUrl.hostOf(base)
        val trustKey = trustedFingerprint(host).orEmpty()
        val key = "$base|$trustKey"
        clients[key]?.let { return it }
        val client = buildClient(host)
        clients.clear()
        clients[key] = client
        return client
    }

    /**
     * 海报专用 client：与 API 共用连接池/证书 pin（TLS 复用），
     * 但独立 Dispatcher 并发上限 4：真机 12 并发齐射把 fnOS 网关
     * TLS 连接队列打满、海报全挂超 12 秒（API 单请求却 24-370ms）；
     * 4 并发复用连接池逐批出图，不与网关抢连接，
     * 跟随重定向（逐跳鉴权剥离在 authInterceptor），单图总
     * 超时封顶不无限转。
     */
    fun posterClient(session: Session): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        }
        return httpClient(session.base).newBuilder()
            .dispatcher(dispatcher)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(posterDiagInterceptor(ServerUrl.hostOf(session.base)))
            .addNetworkInterceptor(authInterceptor(session))
            .build()
    }

    /** 播放专用 client：跟随重定向（HLS 跳转常见），分片并发放宽。 */
    fun playerClient(session: Session): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 16
        }
        return httpClient(session.base).newBuilder()
            .dispatcher(dispatcher)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor(authInterceptor(session))
            .build()
    }

    private fun buildClient(host: String): OkHttpClient {
        val builder = OkHttpClient.Builder()
            // 连接超时 12s：局域网正常握手 <1s，8s 整齐超时是
            // 网关连接队列拥塞；放宽只作兜底，服务端预算/单飞与
            // 连接复用才是主修（见 mediadb 上游预算）。
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            // 连接池加大空闲复用：API/海报/播放共用同一池，
            // 海报墙后接口请求复用已握手 TLS 连接，不再每请求
            // 新握手排队（默认空闲仅 5 条）。
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .followSslRedirects(false)
        if (host.isNotEmpty()) {
            val trustManager = FingerprintTrustManager(host, { trustedFingerprint(host) }) { info ->
                lastCert[host.lowercase()] = info
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), null)
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
            builder.hostnameVerifier(HostnameVerifier { hostname, session ->
                if (defaultVerifier.verify(hostname, session)) return@HostnameVerifier true
                // 链正规但签发域名与访问主机对不上（飞牛 fnos.net 证书用 IP 访问）：
                // 只对绑定的 NAS 主机、且叶子指纹与用户已确认 pin 完全一致才放行；
                // 否则记录证书信息并拒绝，由上层弹显式信任确认。第三方主机不套 pin。
                if (!hostname.equals(host, true)) return@HostnameVerifier false
                val leaf = try {
                    session.peerCertificates.firstOrNull() as? X509Certificate
                } catch (_: Exception) {
                    null
                } ?: return@HostnameVerifier false
                val info = CertInfo.of(leaf)
                lastCert[host.lowercase()] = info
                CertPin.allow(false, info.fingerprint, trustedFingerprint(host))
            })
        }
        return builder.build()
    }

    private class FingerprintTrustManager(
        private val host: String,
        private val trusted: () -> String?,
        private val onLeaf: (CertInfo) -> Unit,
    ) : X509TrustManager {
        private val default: X509TrustManager by lazy {
            val factory = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm()
            )
            factory.init(null as java.security.KeyStore?)
            factory.trustManagers.filterIsInstance<X509TrustManager>().first()
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            default.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull()
            if (leaf != null) onLeaf(CertInfo.of(leaf))
            try {
                default.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                if (leaf == null) throw e
                val info = CertInfo.of(leaf)
                if (trusted() == info.fingerprint) return
                throw CertUntrustedException(host, info)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            default.acceptedIssuers
    }

    suspend fun login(base: String, username: String, password: String): Session {
        val body = loginBody(username, password)
        val (root, finalBase) =
            callWithBase(base, "/v/api/v1/login", "POST", "", body, isLogin = true)
        val data = root.optJSONObject("data")
        val token = data?.optString("token").orEmpty()
            .ifEmpty { root.optString("token") }
        if (token.isEmpty()) {
            throw ApiException(ApiErrorKind.PARSE, "登录响应缺少 token")
        }
        if (finalBase != base) {
            Diag.log(
                "login",
                "登录地址经重定向更新为 ${ServerUrl.display(finalBase, "")}，后续请求直达"
            )
        }
        Diag.log("login", "登录成功 host=${ServerUrl.hostOf(finalBase)}")
        return Session(finalBase, username.trim(), token)
    }


    /**
     * 设备配对：POST /v/api/ext/device/pair {code, device_name}（契约原文，
     * 不加 nonce）。复用同主机重定向跟随（5666 跳 https 5667 回写 base）
     * 与证书 pin 逻辑；失败 code!=0 时中文 msg 原样（脱敏）抛出，
     * 配对码错误/过期不误报成令牌失效。配对码与设备令牌不进日志。
     */
    suspend fun pair(base: String, code: String, deviceName: String): Session {
        val name = deviceName.trim().ifEmpty { "Android 手机" }
        val body = JSONObject()
            .put("code", PairCode.normalize(code))
            .put("device_name", name)
        val (root, finalBase) = callWithBase(
            base, DevicePaths.PAIR_PATH, "POST", "", body,
            addNonce = false, originHeaders = true,
        )
        val session = PairResponse.parse(root, finalBase, name)
        if (finalBase != base) {
            Diag.log(
                "pair",
                "配对地址经重定向更新为 ${ServerUrl.display(finalBase, "")}，后续请求直达"
            )
        }
        Diag.log("pair", "设备配对成功 host=${ServerUrl.hostOf(finalBase)} admin=${session.isAdmin}")
        return session
    }


    /** 会话接口统一入口：设备模式改前缀 + 设备头，原生模式原路径 + 飞牛令牌。 */
    private suspend fun sessionCall(
        session: Session,
        path: String,
        method: String,
        body: JSONObject?,
        readTimeoutSec: Long = 30,
    ): JSONObject = call(
        session.base,
        DevicePaths.mapPath(path, session.mode),
        method,
        session.token,
        body,
        readTimeoutSec = readTimeoutSec,
        mode = session.mode,
    )

    /**
     * 网页授权预检：用 pin 感知原生请求读 sys/config 拿 app_id。
     * 0.1.3 靠 WebView 打开 /v/ 空壳页再 JS fetch，页面/证书任一环失败
     * 就停黑屏；原生预检先把入口、证书、app_id 定责清楚，再直达授权页。
     * 返回 (app_id, 最终 base)。候选入口 https 5667 优先、原地址兜底。
     */
    suspend fun webOAuthConfig(base: String): Pair<String, String> {
        val candidates = listOf(WebOAuth.webOrigin(base), base.trimEnd('/')).distinct()
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                val (root, finalBase) = callWithBase(
                    candidate, "/v/api/v1/sys/config", "GET", "", null,
                )
                val appId = WebOAuth.appIdFromConfig(root.toString())
                if (appId.isNotEmpty()) {
                    Diag.log(
                        "weblogin",
                        "原生预检拿到 app_id base=${ServerUrl.display(finalBase, "")}",
                    )
                    return appId to finalBase
                }
                lastError = ApiException(
                    ApiErrorKind.SERVER,
                    "NAS 未返回授权 app_id（${WebOAuth.codeMsgSummary(root.toString())}）",
                )
            } catch (e: Exception) {
                lastError = e
                Diag.log(
                    "weblogin",
                    "原生预检失败 base=${ServerUrl.display(candidate, "")} " +
                        "err=${e.message.orEmpty().take(120)}",
                )
            }
        }
        throw lastError ?: ApiException(ApiErrorKind.SERVER, "读取 NAS 授权配置失败")
    }

    /** 网页授权换令牌的原生兜底（JS fetch 失败时用；同主机 pin 感知请求）。 */
    suspend fun exchangeOAuthCode(origin: String, code: String): Pair<String, String> {
        val body = JSONObject().put("source", "Trim-NAS").put("code", code)
        val (root, finalBase) = callWithBase(origin, "/v/api/v1/auth", "POST", "", body)
        val token = WebOAuth.tokenFromAuth(root.toString())
        if (token.isEmpty()) {
            throw ApiException(
                ApiErrorKind.SERVER,
                "换令牌被服务端拒绝（${WebOAuth.codeMsgSummary(root.toString())}）",
            )
        }
        return token to finalBase
    }

    suspend fun validate(session: Session): Boolean {
        return try {
            sessionCall(
                session, "/v/api/v1/user/info", "GET", null,
                readTimeoutSec = 10,
            )
            true
        } catch (e: ApiException) {
            // 设备令牌失效不返回 false（上层会清会话误报），抛 DEVICE_EXPIRED
            // 由上层保留数据、引导重新配对；原生令牌过期才返回 false 回登录。
            if (e.kind == ApiErrorKind.AUTH_EXPIRED) false else throw e
        }
    }

    /**
     * fpk 电视直播对接：GET /v/api/ext/device/zhibo/channels
     * （设备配对令牌，NAS 测活只出活线，分类动态、顺序稳定）。
     * 原生登录模式无设备令牌，明示需设备配对，不假装有数据。
     */
    suspend fun zhiboChannels(session: Session): ZhiboResult {
        if (session.mode != SessionMode.DEVICE) {
            throw ApiException(
                ApiErrorKind.DEVICE_EXPIRED,
                "飞流直播需设备配对连接 NAS，当前不是配对模式",
            )
        }
        val root = call(
            session.base, "/v/api/ext/device/zhibo/channels",
            "GET", session.token, null, mode = SessionMode.DEVICE,
        )
        val result = ZhiboParser.parseObject(root)
        Diag.log(
            "zhibo",
            "飞流直播频道线 ${result.channels.size} 条，" +
                "分类 ${result.categories.size} 个",
        )
        return result
    }

    // mediadb/list 单飞：启动校验/首页/下拉刷新并发同请求只发
    // 一次，不连发重试放大网关拥塞（真机 11:33-11:34 连发超时）。
    private var librariesInflight: Pair<String, Deferred<List<Library>>>? = null

    suspend fun libraries(session: Session): List<Library> =
        coroutineScope {
            val key = session.base + "|" + session.mode + "|" +
                session.token.hashCode()
            val existing = synchronized(this@FnApi) { librariesInflight }
            if (existing != null && existing.first == key &&
                existing.second.isActive
            ) {
                Diag.log("api", "mediadb/list 并发合并（单飞）")
                return@coroutineScope existing.second.await()
            }
            val deferred = async { librariesWithRetry(session) }
            synchronized(this@FnApi) { librariesInflight = key to deferred }
            try {
                deferred.await()
            } finally {
                synchronized(this@FnApi) {
                    if (librariesInflight?.second === deferred) {
                        librariesInflight = null
                    }
                }
            }
        }

    private suspend fun librariesWithRetry(session: Session): List<Library> {
        var last: ApiException? = null
        // 列表类超时分级：读超时 20s（服务端上游预算 3s+虚拟库
        // 构造，正常 <2s）；仅连接/读取超时或网络错误退避重试
        // 1 次（1.5s），鉴权/服务端错误不重试、不连发。
        for (attempt in 0..1) {
            try {
                val root = sessionCall(
                    session, "/v/api/v1/mediadb/list", "GET", null,
                    readTimeoutSec = 20,
                )
                return Parse.libraries(root, session.base, session.mode)
            } catch (e: ApiException) {
                last = e
                if (attempt == 0 &&
                    (e.kind == ApiErrorKind.TIMEOUT ||
                        e.kind == ApiErrorKind.NETWORK)
                ) {
                    Diag.log("api", "mediadb/list 失败退避 1.5s 后重试一次 kind=${e.kind}")
                    delay(1500)
                } else {
                    throw e
                }
            }
        }
        throw last ?: ApiException(ApiErrorKind.SERVER, "媒体库加载失败")
    }

    suspend fun continueWatching(session: Session): List<MediaItem> {
        val root = sessionCall(session, "/v/api/v1/play/list", "GET", null)
        return Parse.items(root, session.base, session.mode).first
    }

    /**
     * 尝试同步删除服务端观看历史：飞牛/fnStream 无公开历史删除接口，
     * 依次尝试常见形态，任一成功返回 true；调用方须回查 play/list
     * 验证是否真删掉，不能只凭接口不报错就宣称已同步。
     */
    suspend fun deleteHistory(session: Session, guid: String): Boolean {
        val attempts: List<suspend () -> Unit> = listOf(
            {
                sessionCall(
                    session, "/v/api/v1/play/delete", "POST",
                    JSONObject().put("item_guid", guid),
                )
            },
            {
                sessionCall(
                    session,
                    "/v/api/v1/play/list/${encodePath(guid)}",
                    "DELETE", null,
                )
            },
        )
        for (attempt in attempts) {
            try {
                attempt()
                return true
            } catch (_: Exception) {
                // 继续试下一种形态
            }
        }
        return false
    }

    suspend fun libraryItems(
        session: Session,
        ancestorGuid: String,
        page: Int,
        pageSize: Int = 60,
    ): Pair<List<MediaItem>, Int> {
        val body = JSONObject()
            .put("ancestor_guid", ancestorGuid)
            .put("page", page)
            .put("page_size", pageSize)
        val root = sessionCall(session, "/v/api/v1/item/list", "POST", body)
        return Parse.items(root, session.base, session.mode)
    }

    suspend fun children(session: Session, parentGuid: String): List<MediaItem> {
        val body = JSONObject()
            .put("parent_guid", parentGuid)
            .put("ancestor_guid", parentGuid)
            .put("page", 1)
            .put("page_size", 200)
        val root = sessionCall(session, "/v/api/v1/item/list", "POST", body)
        return Parse.items(root, session.base, session.mode).first
    }

    suspend fun favorites(session: Session): List<MediaItem> {
        val body = JSONObject().put("type", "all")
            .put("page", 1).put("page_size", 200)
        val root = sessionCall(session, "/v/api/v1/favorite/list", "POST", body)
        return Parse.items(root, session.base, session.mode).first
    }

    suspend fun search(session: Session, query: String): List<MediaItem> {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val root = sessionCall(
            session, "/v/api/v1/search/list?q=$encoded",
            "GET", null, readTimeoutSec = 45
        )
        return Parse.items(root, session.base, session.mode).first
    }

    suspend fun detail(session: Session, guid: String): MediaItem? {
        val root = sessionCall(
            session, "/v/api/v1/item/${encodePath(guid)}",
            "GET", null
        )
        return Parse.detail(root, session.base, session.mode)
    }

    /** TMDB 补全：走服务端设备接口，Key 不下发；成人不外查。 */
    suspend fun tmdbFill(session: Session, item: MediaItem): TmdbMeta? {
        if (session.mode != SessionMode.DEVICE || item.isAdult) {
            TmdbFill.noteReason(
                if (item.isAdult) "adult_skip" else "native_mode")
            return null
        }
        val body = JSONObject()
            .put("title", item.displayTitle)
            .put("year", item.year)
            .put("kind", if (item.isTv || item.numberOfSeasons > 0) "tv" else "movie")
            .put("adult", false)
        val root = call(
            session.base, "/v/api/ext/device/tmdb", "POST",
            session.token, body, readTimeoutSec = 15,
            mode = session.mode,
        )
        val data = root.optJSONObject("data") ?: return null
        if (!data.optBoolean("matched", false)) {
            TmdbFill.noteReason(data.optString("reason", "no_match"))
            val hint = data.optString("hint")
            if (hint.isNotEmpty()) Diag.log("tmdb", hint)
            return null
        }
        val vote = data.optDouble("vote_average", 0.0)
        return TmdbMeta(
            poster = data.optString("poster"),
            backdrop = data.optString("backdrop"),
            overview = data.optString("overview"),
            score = if (vote > 0) String.format("%.1f", vote) else "",
            confidence = data.optDouble("confidence", 0.0),
        )
    }

    suspend fun seasons(session: Session, guid: String): List<MediaItem> {
        val root = sessionCall(
            session, "/v/api/v1/season/list/${encodePath(guid)}",
            "GET", null
        )
        return Parse.items(root, session.base, session.mode).first
    }

    suspend fun episodes(session: Session, seasonGuid: String): List<MediaItem> {
        val root = sessionCall(
            session, "/v/api/v1/episode/list/${encodePath(seasonGuid)}",
            "GET", null
        )
        return Parse.items(root, session.base, session.mode).first
    }

    suspend fun setFavorite(session: Session, guid: String, favorite: Boolean) {
        val body = JSONObject().put("guid", guid)
        if (favorite) {
            sessionCall(session, "/v/api/v1/item/favorite", "PUT", body)
        } else {
            sessionCall(session, "/v/api/v1/item/favorite", "DELETE", body)
        }
    }

    /** play/info 取 media_guid 与续播点，再 play/play 取 play_link；stream 取线路菜单。 */
    suspend fun playSession(
        session: Session,
        itemGuid: String,
        title: String,
        bitrate: Long = 0,
    ): PlaySession {
        val infoBody = JSONObject().put("item_guid", itemGuid)
        val info = sessionCall(session, "/v/api/v1/play/info", "POST", infoBody)
        val data = info.optJSONObject("data")
            ?: throw ApiException(ApiErrorKind.PARSE, "play/info 无 data")
        val mediaGuid = data.optString("media_guid")
        val videoGuid = data.optString("video_guid")
        val resume = data.optDouble("ts", 0.0)
        val duration = data.optDouble("duration", 0.0)
        val itemObj = data.optJSONObject("item")
        val realTitle = itemObj?.optString("title").orEmpty()
            .ifEmpty { title }
        if (mediaGuid.isEmpty()) {
            throw ApiException(ApiErrorKind.SERVER, "服务端未返回可播放的 media_guid")
        }

        // 批次A第3项：stream 与 play 都只依赖 media_guid，并行拉取；
        // 各自失败语义不变（线路菜单可空、play 失败回退 media/range）。
        val (lines, playResult) = coroutineScope {
            val linesDef = async {
                try {
                    val streamBody = JSONObject()
                        .put("media_guid", mediaGuid)
                    val stream = sessionCall(
                        session, "/v/api/v1/stream", "POST", streamBody
                    )
                    Parse.lines(stream)
                } catch (e: ApiException) {
                    Diag.log(
                        "play",
                        "取线路菜单失败 kind=${e.kind} msg=${e.message}",
                    )
                    emptyList()
                }
            }
            val playDef = async {
                val playBody = JSONObject()
                    .put("media_guid", mediaGuid)
                    .put("video_guid", videoGuid)
                if (bitrate > 0) playBody.put("bitrate", bitrate)
                try {
                    val play = sessionCall(
                        session, "/v/api/v1/play/play", "POST", playBody
                    )
                    val pd = play.optJSONObject("data")
                    DevicePaths.resolve(
                        session.base, pd?.optString("play_link"),
                        session.mode,
                    ) to pd?.optString("wrapper").orEmpty()
                } catch (e: ApiException) {
                    Diag.log(
                        "play",
                        "play/play 失败 kind=${e.kind}，回退 media/range",
                    )
                    "" to ""
                }
            }
            linesDef.await() to playDef.await()
        }
        var streamUrl = playResult.first
        var wrapper = playResult.second
        if (streamUrl.isEmpty()) {
            streamUrl = session.base.trimEnd('/') +
                DevicePaths.mapPath(
                    "/v/api/v1/media/range/" + encodePath(mediaGuid), session.mode
                )
            wrapper = "HLS"
        }
        Diag.log(
            "play",
            "取流成功 wrapper=$wrapper lines=${lines.size} resume=${resume.toInt()}s"
        )
        return PlaySession(
            itemGuid = itemGuid,
            mediaGuid = mediaGuid,
            videoGuid = videoGuid,
            title = realTitle,
            resumeSec = resume,
            durationSec = duration,
            streamUrl = streamUrl,
            wrapper = wrapper,
            lines = lines,
        )
    }

    suspend fun reportProgress(
        session: Session,
        itemGuid: String,
        mediaGuid: String,
        videoGuid: String,
        positionSec: Double,
        durationSec: Double,
    ) {
        val body = JSONObject()
            .put("item_guid", itemGuid)
            .put("media_guid", mediaGuid)
            .put("video_guid", videoGuid)
            .put("ts", positionSec)
            .put("duration", durationSec)
        try {
            sessionCall(session, "/v/api/v1/play/record", "POST", body)
        } catch (e: ApiException) {
            Diag.log("record", "进度上报失败 kind=${e.kind} msg=${e.message}")
        }
    }

    suspend fun call(
        base: String,
        path: String,
        method: String,
        token: String,
        body: JSONObject?,
        isLogin: Boolean = false,
        readTimeoutSec: Long = 30,
        mode: SessionMode = SessionMode.NATIVE,
        addNonce: Boolean = true,
        originHeaders: Boolean = isLogin,
    ): JSONObject = callWithBase(
        base, path, method, token, body, isLogin, readTimeoutSec, mode, addNonce, originHeaders
    ).first

    /**
     * 带重定向跟随的请求，返回 (响应 JSON, 最终 base)。
     * 跟随规则：同主机才跟（scheme/port 可变，如 5666 http 跳 5667 https，
     * 保留新 scheme/port 回写 base）；跨主机拦截防密码/令牌外泄；
     * 方法与 body 全程保留（API 登录跳转不能降 GET）；最多 5 跳，
     * 同一 URL 重复出现立即判循环。跳链脱敏记入诊断并附在报错里。
     */
    suspend fun callWithBase(
        base: String,
        path: String,
        method: String,
        token: String,
        body: JSONObject?,
        isLogin: Boolean = false,
        readTimeoutSec: Long = 30,
        mode: SessionMode = SessionMode.NATIVE,
        addNonce: Boolean = true,
        originHeaders: Boolean = isLogin,
    ): Pair<JSONObject, String> = withContext(Dispatchers.IO) {
        var currentBase = base.trimEnd('/')
        var currentPath = path
        val tracker = RedirectTracker()
        var hops = 0
        while (true) {
            if (tracker.record(
                    method, currentBase, currentPath,
                    cookieJar.header(ServerUrl.hostOf(currentBase), if (mode == SessionMode.DEVICE) "" else token)
                )) {
                throw ApiException(
                    ApiErrorKind.REDIRECT,
                    "重定向循环（$hops 跳）：${tracker.chain.joinToString(" → ")}"
                )
            }
            val started = System.currentTimeMillis()
            try {
                val result = callOnce(
                    currentBase, currentPath, method, token, body,
                    readTimeoutSec, originHeaders, mode, addNonce
                )
                Diag.log(
                    "api",
                    "$method ${ServerUrl.display(currentBase, currentPath)} -> " +
                        "${result.first} ${System.currentTimeMillis() - started}ms" +
                        if (hops > 0) "（经 $hops 跳重定向）" else ""
                )
                return@withContext result.second to currentBase
            } catch (e: RedirectSignal) {
                hops++
                val next = ServerUrl.resolveRedirect(currentBase, currentPath, e.location)
                    ?: throw ApiException(
                        ApiErrorKind.REDIRECT,
                        "HTTP ${e.code} 的 Location 无法解析（跳链：" +
                            tracker.chain.joinToString(" → ") + "）",
                        httpCode = e.code,
                    )
                Diag.log(
                    "api",
                    "$method ${ServerUrl.display(currentBase, currentPath)} -> " +
                        "HTTP ${e.code} 跳往 ${ServerUrl.display(next.first, next.second)}" +
                        "（第 $hops 跳）"
                )
                if (!ServerUrl.canFollowRedirect(currentBase, next.first)) {
                    throw ApiException(
                        ApiErrorKind.REDIRECT,
                        "服务器重定向到其它主机 ${ServerUrl.display(next.first, next.second)}，" +
                            "已拦截以防密码/令牌外泄；若填的是 fnos.net 远程地址，" +
                            "阶段0不支持，请用局域网/域名直连",
                        httpCode = e.code,
                    )
                }
                if (hops > 5) {
                    throw ApiException(
                        ApiErrorKind.REDIRECT,
                        "重定向超过 5 跳：${tracker.chain.joinToString(" → ")} → " +
                            ServerUrl.display(next.first, next.second),
                        httpCode = e.code,
                    )
                }
                currentBase = next.first
                currentPath = next.second
            } catch (e: ApiException) {
                Diag.log(
                    "api",
                    "$method ${ServerUrl.display(currentBase, currentPath)} 失败 " +
                        "kind=${e.kind} http=${e.httpCode} code=${e.serverCode} " +
                        "${System.currentTimeMillis() - started}ms"
                )
                throw if (isLogin) classifyLogin(e) else e
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw ApiException(ApiErrorKind.SERVER, "unreachable")
    }

    private class RedirectSignal(val code: Int, val location: String) : Exception()

    private fun classifyLogin(e: ApiException): ApiException {
        // 只把明确的凭证类服务端原话归为 PASSWORD，其余 SERVER 原样带 code/msg
        // 显示，避免把签名缺失/账号锁定/二步验证误报成密码问题。
        val msg = (e.message ?: "").lowercase()
        val credential = msg.contains("password") || msg.contains("密码") ||
            msg.contains("credential") || msg.contains("invalid user")
        Diag.log(
            "login",
            "登录被服务端拒绝 kind=${e.kind} http=${e.httpCode} code=${e.serverCode} " +
                "msg=${(e.message ?: "").take(120)} credentialClass=$credential"
        )
        return if (e.kind == ApiErrorKind.SERVER && credential) {
            ApiException(ApiErrorKind.PASSWORD, e.message ?: "", e.httpCode, e.serverCode)
        } else {
            e
        }
    }

    private fun callOnce(
        base: String,
        path: String,
        method: String,
        token: String,
        body: JSONObject?,
        readTimeoutSec: Long,
        originHeaders: Boolean = false,
        mode: SessionMode = SessionMode.NATIVE,
        addNonce: Boolean = true,
    ): Pair<Int, JSONObject> {
        val hasBody = method in listOf("POST", "PUT", "PATCH", "DELETE")
        val payload = if (hasBody) {
            val obj = JSONObject(body?.toString() ?: "{}")
            // 配对请求按契约原文 {code, device_name}，不加 nonce；其余与飞牛 Web 形态一致。
            if (addNonce) obj.put("nonce", Random.nextInt(100000, 1000000).toString())
            obj.toString()
        } else {
            ""
        }
        val builder = Request.Builder()
            .url(base.trimEnd('/') + path)
            .header("x-trim-client", "web")
            .header("x-trim-client-version", "616")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            // 与飞牛 Web/AniBox 协议形态对齐：原生登录时 Authorization 恒带（空值），
            // 并带同源 Origin/Referer，避免网关把无来源请求当第三方直连限制。
            // 设备模式只带设备令牌头，绝不把设备令牌冒充 Authorization/Trim-MC-token。
        if (mode == SessionMode.DEVICE) {
            if (token.isNotEmpty()) builder.header(DevicePaths.HEADER, token)
        } else {
            builder.header("Authorization", token)
        }
        if (originHeaders) {
            val origin = base.trimEnd('/')
            builder.header("Origin", origin)
                .header("Referer", "$origin/v/")
        }
        builder.header(
            "Cookie",
            cookieJar.header(
                ServerUrl.hostOf(base),
                if (mode == SessionMode.DEVICE) "" else token
            )
        )
        val requestBody = payload.toRequestBody(JSON_MEDIA)
        when (method) {
            "POST" -> builder.post(requestBody)
            "PUT" -> builder.put(requestBody)
            "PATCH" -> builder.patch(requestBody)
            "DELETE" -> builder.delete(requestBody)
            else -> builder.get()
        }
        val client = httpClient(base).newBuilder()
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .build()
        val response = try {
            client.newCall(builder.build()).execute()
        } catch (e: SSLPeerUnverifiedException) {
            // 链正规但主机名对不上（飞牛 fnos.net 证书用 IP 访问）：旧版没接这个
            // 异常，英文原文直抛且不弹信任框。现按证书信息走显式信任流程。
            throw certException(base, CertReason.HOSTNAME_MISMATCH, findCertException(e))
        } catch (e: SSLHandshakeException) {
            throw certException(base, CertReason.UNTRUSTED_CHAIN, findCertException(e))
        } catch (e: SSLException) {
            throw certException(base, CertReason.UNTRUSTED_CHAIN, findCertException(e))
        } catch (e: SocketTimeoutException) {
            // 区分连接阶段与读取阶段：真机 mediadb/list 恰 8s 超时
            // 是连接/TLS 握手没完成（网关连接队列），不是服务端
            // 处理慢（那会命中 30s 读超时）。文案与诊断分开记。
            val connectPhase = (e.message ?: "").contains("connect", true)
            Diag.log(
                "api",
                "超时阶段=${if (connectPhase) "连接" else "读取"} " +
                    "path=${ServerUrl.display(base, path)}",
            )
            throw ApiException(
                ApiErrorKind.TIMEOUT,
                if (connectPhase) "连接 NAS 超时，NAS 或网关繁忙"
                else "NAS 响应超时，服务端处理较慢",
            )
        } catch (e: UnknownHostException) {
            throw ApiException(ApiErrorKind.NETWORK, "域名无法解析，请检查地址")
        } catch (e: ConnectException) {
            throw ApiException(ApiErrorKind.NETWORK, "连接被拒绝，请确认地址、端口与 NAS 在线")
        } catch (e: IOException) {
            Diag.log("api", "网络异常 ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
            throw ApiException(ApiErrorKind.NETWORK, "网络错误，请检查网络、NAS 地址与端口")
        }
        response.use { resp ->
            cookieJar.capture(
                ServerUrl.hostOf(base), resp.headers.values("Set-Cookie")
            )
            if (resp.code in listOf(301, 302, 303, 307, 308)) {
                val location = resp.header("Location").orEmpty()
                if (location.isEmpty()) {
                    throw ApiException(
                        ApiErrorKind.REDIRECT,
                        "HTTP ${resp.code} 无 Location（${ServerUrl.display(base, path)}）",
                        httpCode = resp.code,
                    )
                }
                throw RedirectSignal(resp.code, location)
            }
            val text = resp.body?.string().orEmpty().trim()
            if (text.startsWith("<")) {
                throw ApiException(
                    ApiErrorKind.HTML,
                    "HTTP ${resp.code} 返回网页。常见原因：地址填成 fnos.net 远程门户、" +
                        "端口不是飞牛影视 5666/5667、或反代路径不对",
                    httpCode = resp.code,
                )
            }
            val root = try {
                JSONObject(text)
            } catch (_: Exception) {
                throw ApiException(
                    ApiErrorKind.PARSE,
                    "HTTP ${resp.code} 返回非 JSON（${text.take(60)}）",
                    httpCode = resp.code,
                )
            }
            val code = root.optInt("code", 0)
            // 服务端 msg 脱敏后才进界面/日志（防回显令牌、签名进诊断）。
            val msg = Diag.sanitize(root.optString("msg")).trim()
            val authRejected = code == -2 || msg.contains("auth expired", true) ||
                resp.code == 401 || isDeviceTokenRejected(mode, msg)
            if (authRejected && token.isNotEmpty()) {
                // 带令牌请求被拒才是令牌失效；配对/登录本身被拒（无令牌）
                // 走下方 SERVER 带服务端中文原话，不误报「已过期」。
                throw ApiException(
                    if (mode == SessionMode.DEVICE) {
                        ApiErrorKind.DEVICE_EXPIRED
                    } else {
                        ApiErrorKind.AUTH_EXPIRED
                    },
                    msg,
                    httpCode = resp.code, serverCode = code,
                )
            }
            if (code != 0) {
                throw ApiException(
                    ApiErrorKind.SERVER,
                    msg.ifEmpty { "请求失败 code=$code" },
                    httpCode = resp.code, serverCode = code,
                )
            }
            if (!resp.isSuccessful) {
                throw ApiException(
                    ApiErrorKind.SERVER, "HTTP ${resp.code}",
                    httpCode = resp.code, serverCode = code,
                )
            }
            return resp.code to root
        }
    }

    /** 组装中文证书错误（带弹窗所需的指纹/CN/SAN），诊断只记脱敏摘要，不抛英文原文。 */
    private fun certException(
        base: String,
        reason: CertReason,
        cert: CertUntrustedException?,
    ): ApiException {
        val host = ServerUrl.hostOf(base)
        val info = cert?.info ?: lastCert[host.lowercase()]
        Diag.log(
            "cert",
            "证书校验未通过 host=$host reason=$reason cn=${info?.cn.orEmpty()} " +
                "fp=${info?.fingerprint?.take(11).orEmpty()}…"
        )
        val message = when (reason) {
            CertReason.HOSTNAME_MISMATCH ->
                "主机 $host 的证书签发域名与访问地址对不上" +
                    "（飞牛证书通常签给 fnos.net 域名，用 IP 访问会出现此提示）"
            CertReason.UNTRUSTED_CHAIN ->
                "主机 $host 的证书未被系统信任（自签证书会出现此提示）"
        }
        return ApiException(
            ApiErrorKind.CERT,
            message,
            certHost = host,
            certFingerprint = info?.fingerprint.orEmpty(),
            certCn = info?.cn.orEmpty(),
            certSans = info?.sans.orEmpty(),
            certReason = reason,
        )
    }

    private fun findCertException(e: Throwable): CertUntrustedException? {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is CertUntrustedException) return cur
            cur = cur.cause
        }
        return null
    }

    private fun encodePath(segment: String): String =
        java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    companion object {
        /**
         * 设备令牌被拒的服务端原话判定（HTTP 可能 200 + code!=0）：
         * 须同时提到设备/令牌/配对与失效类词，避免把播放地址过期等误判。
         */
        fun isDeviceTokenRejected(mode: SessionMode, msg: String): Boolean {
            if (mode != SessionMode.DEVICE) return false
            val subject = msg.contains("设备") || msg.contains("令牌") ||
                msg.contains("配对") || msg.contains("device", true)
            val rejected = msg.contains("失效") || msg.contains("无效") ||
                msg.contains("撤销") || msg.contains("过期") ||
                msg.contains("不存在") || msg.contains("未配对") ||
                msg.contains("revoked", true) || msg.contains("invalid", true)
            return subject && rejected
        }

        /** 登录 payload 形态（与飞牛 Web 一致；密码原样不 trim，避免改动真实密码）。 */
        fun loginBody(username: String, password: String): JSONObject = JSONObject()
            .put("app_name", "trimemedia-web")
            .put("username", username.trim())
            .put("password", password)

        const val USER_AGENT = "Mozilla/5.0 (Linux; Android) fnStreamTV/1.0.0"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
