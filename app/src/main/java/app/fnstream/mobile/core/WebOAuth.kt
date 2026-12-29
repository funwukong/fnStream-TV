package app.fnstream.mobile.core

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * 网页授权登录的纯逻辑（干净重写，只借鉴飞牛 OAuth 协议形态）：
 * NAS 同源页面拿 app_id → /signin 官方授权页登录 → /v/oauth/result?code=
 * → 同源 fetch /v/api/v1/auth 换 token。全程不接触官方签名密钥，
 * 密码只输入在 NAS 自己的授权页里。
 */
object WebOAuth {

    /** 从 sys/config 响应里取 nas_oauth.app_id；取不到返回空。 */
    fun appIdFromConfig(jsonText: String): String = try {
        val root = JSONObject(jsonText)
        val data = root.optJSONObject("data")
        val oauth = data?.optJSONObject("nas_oauth") ?: root.optJSONObject("nas_oauth")
        oauth?.optString("app_id").orEmpty()
    } catch (_: Exception) {
        ""
    }

    /** 从 /v/api/v1/auth 响应里取 token；取不到返回空。 */
    fun tokenFromAuth(jsonText: String): String = try {
        val root = JSONObject(jsonText)
        val data = root.optJSONObject("data")
        data?.optString("token").orEmpty()
            .ifEmpty { data?.optString("access_token").orEmpty() }
            .ifEmpty { root.optString("token") }
    } catch (_: Exception) {
        ""
    }

    /** 服务端 code/msg 摘要（脱敏展示用，不含 token）。 */
    fun codeMsgSummary(jsonText: String): String = try {
        val root = JSONObject(jsonText)
        val code = root.optInt("code", 0)
        val msg = root.optString("msg").take(120)
        "code=$code" + if (msg.isNotEmpty()) " msg=$msg" else ""
    } catch (_: Exception) {
        "非 JSON 响应（${jsonText.take(80)}）"
    }

    fun signinUrl(origin: String, appId: String): String {
        val o = origin.trimEnd('/')
        return "$o/signin?client_id=" + URLEncoder.encode(appId, "UTF-8") +
            "&redirect_uri=" + URLEncoder.encode("$o/v/oauth/result", "UTF-8")
    }

    /** URL 是否为授权回调，返回 code（无则空）。 */
    fun oauthCodeFromUrl(url: String): String = try {
        val uri = URI(url)
        if ((uri.path ?: "").contains("/oauth/result")) {
            uri.query.orEmpty().split('&')
                .firstOrNull { it.startsWith("code=") }
                ?.removePrefix("code=")
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                .orEmpty()
        } else {
            ""
        }
    } catch (_: Exception) {
        ""
    }

    /**
     * 网页授权首选入口：局域网 http 5666 在真机必然跳 https 5667，
     * 直接以 https 5667 打开可避免 WebView 先加载 http 空壳页再跨协议跳转
     * （0.1.3 黑屏链路之一）。其它地址原样保留（含反代子路径）。
     */
    fun webOrigin(base: String): String = try {
        val uri = URI(base.trimEnd('/'))
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) {
            base.trimEnd('/')
        } else if (scheme == "http" && uri.port == 5666) {
            val hostPart = if (host.contains(':')) "[$host]" else host
            "https://$hostPart:5667" + (uri.rawPath.orEmpty().trimEnd('/'))
        } else {
            base.trimEnd('/')
        }
    } catch (_: Exception) {
        base.trimEnd('/')
    }

    /** 诊断展示 URL：只留 scheme/host/port/path，query 全剥（防 code/token 进界面与日志）。 */
    fun displayUrl(url: String?): String {
        val raw = url.orEmpty().trim()
        if (raw.isEmpty()) return "（无）"
        return try {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            if (scheme.isEmpty() || host.isEmpty()) {
                raw.substringBefore('?').take(120)
            } else {
                buildString {
                    append(scheme).append("://")
                    append(if (host.contains(':')) "[$host]" else host)
                    if (uri.port != -1) append(':').append(uri.port)
                    append(uri.rawPath.orEmpty().ifEmpty { "/" })
                }
            }
        } catch (_: Exception) {
            raw.substringBefore('?').take(120)
        }
    }

    /** 控制台/错误摘要脱敏：截断并抹掉 code/token/password 等键值。 */
    fun sanitizeDiagnostic(text: String?): String {
        var out = text.orEmpty().replace(Regex("[\\r\\n]+"), " ").trim()
        out = out.replace(
            Regex("(?i)(code|token|access_token|password|passwd|authorization|cookie)=([^&\\s\"']+)"),
            "$1=***",
        )
        out = out.replace(
            Regex("(?i)\"(code|token|access_token|password)\"\\s*:\\s*\"[^\"]*\""),
            "\"$1\":\"***\"",
        )
        return out.take(200)
    }

    /**
     * WebView SSL 放行判定（纯逻辑）：
     * - 外站一律不放行；
     * - 指纹能读到时必须与 pin 完全一致；
     * - 指纹读不到（隐藏 API 反射失败是 0.1.3 黑屏主因之一）时，
     *   只有刚用 pin 感知原生请求对同主机预检成功、且已有 pin，才放行；
     * - 其余情况返回 false，由界面弹窗让用户确认，绝不静默取消停黑屏。
     */
    fun shouldProceedSsl(
        host: String,
        nasHost: String,
        fingerprint: String,
        trustedFingerprint: String?,
        preflightVerified: Boolean,
    ): Boolean {
        if (host.isEmpty() || !host.equals(nasHost, true)) return false
        if (fingerprint.isNotEmpty()) return fingerprint == trustedFingerprint
        return preflightVerified && !trustedFingerprint.isNullOrEmpty()
    }

    fun originOf(url: String): String = try {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase() ?: return ""
        val host = uri.host?.lowercase() ?: return ""
        buildString {
            append(scheme).append("://").append(host)
            if (uri.port != -1) append(':').append(uri.port)
        }
    } catch (_: Exception) {
        ""
    }
}
