package app.fnstream.mobile.core

import java.net.URI

/** 服务器地址归一化：用户只填 IP/域名时默认飞牛影视 5666。 */
object ServerUrl {

    fun normalize(input: String): String {
        var s = input.trim()
            .replace('：', ':')
            .trim('"', '\'', ' ')
        if (s.isEmpty()) return ""
        val lower = s.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            s = "http://$s"
        }
        val uri = try {
            URI(s)
        } catch (_: Exception) {
            return ""
        }
        val host = uri.host ?: return ""
        val scheme = (uri.scheme ?: "http").lowercase()
        val port = when {
            uri.port != -1 -> uri.port
            scheme == "https" -> -1 // https 无端口按 443，不强加 5667，避免反代域名被改坏
            else -> 5666
        }
        val hostPart = if (host.contains(':')) "[$host]" else host
        // 保留反代子路径前缀（如 https://example.com/fn），去掉尾部斜杠与已知页面尾巴
        var path = (uri.path ?: "").trimEnd('/')
        for (tail in listOf("/v/online-admin", "/v", "/login", "/signin")) {
            if (path.endsWith(tail)) {
                path = path.removeSuffix(tail)
                break
            }
        }
        return buildString {
            append(scheme).append("://").append(hostPart)
            if (port != -1) append(':').append(port)
            append(path)
        }
    }

    fun hostOf(base: String): String =
        try {
            URI(base).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }

    fun isRemotePortal(input: String): Boolean {
        val s = input.trim().lowercase()
        return s.contains("fnos.net") || s.contains("5ddd.com")
    }

    /** 把服务端返回的相对/绝对地址解析成可请求地址；空返回空。 */
    fun resolve(base: String, raw: String?): String {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty() || v == "null") return ""
        if (v.startsWith("http://") || v.startsWith("https://")) return v
        if (v.startsWith("//")) {
            val scheme = base.substringBefore("://", "http")
            return "$scheme:$v"
        }
        return base.trimEnd('/') + "/" + v.trimStart('/')
    }

    fun sameHost(a: String, b: String): Boolean {
        val ha = hostOf(a)
        return ha.isNotEmpty() && ha == hostOf(b)
    }

    private data class Origin(val scheme: String, val host: String, val port: Int)

    private fun originOf(url: String): Origin? {
        val uri = try { URI(url) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        val port = when {
            uri.port != -1 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        return Origin(scheme, host, port)
    }

    /**
     * 令牌可否发往 url（1.0.15 修「令牌降级带出」）：
     * 同 host 且 scheme 不降级（https 的令牌绝不发 http）、
     * 端口须一致，唯一例外飞牛 5666(http)->5667(https) 升级对。
     * 旧 sameHost 只比 host，https://NAS:5667 的设备令牌会被
     * 带到 http://NAS:任意端口，明文可截获。
     */
    fun canSendToken(base: String, url: String): Boolean {
        val b = originOf(base) ?: return false
        val u = originOf(url) ?: return false
        if (b.host != u.host) return false
        if (b.scheme == "https" && u.scheme == "http") return false
        if (b.port == u.port) return true
        // 飞牛升级对：base http:5666，目标 https:5667
        return b.scheme == "http" && b.port == 5666 &&
            u.scheme == "https" && u.port == 5667
    }

    /**
     * 重定向可否跟随并继续带凭证（1.0.15）：同 host 且不降级；
     * http:5666 -> https:5667 是 NAS 正常升级跳转，必须放行；
     * https -> http 一律拦截（降级带令牌/密码）。
     */
    fun canFollowRedirect(currentBase: String, nextBase: String): Boolean {
        val c = originOf(currentBase) ?: return false
        val n = originOf(nextBase) ?: return false
        if (c.host != n.host) return false
        return !(c.scheme == "https" && n.scheme == "http")
    }

    /**
     * 解析重定向 Location，返回 (新 base, 新 path)。
     * 关键：绝对 Location 的 scheme/host/port 必须保留——NAS 常把
     * http://IP:5666 跳到 https://IP:5667，只取 path 回原 base 重发
     * 会原地循环（真机「重定向次数过多」根因）。相对 Location 按
     * 当前完整 URL 解析。反代子路径前缀若仍是新 path 前缀则保留在 base。
     * 解析失败返回 null。
     */
    fun resolveRedirect(
        currentBase: String,
        currentPath: String,
        location: String,
    ): Pair<String, String>? {
        val loc = location.trim()
        if (loc.isEmpty()) return null
        val next = try {
            URI(currentBase.trimEnd('/') + currentPath).resolve(loc)
        } catch (_: Exception) {
            return null
        }
        val scheme = next.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = next.host?.lowercase() ?: return null
        val hostPart = if (host.contains(':')) "[$host]" else host
        val origin = buildString {
            append(scheme).append("://").append(hostPart)
            if (next.port != -1) append(':').append(next.port)
        }
        var path = next.rawPath?.ifEmpty { "/" } ?: "/"
        if (!next.rawQuery.isNullOrEmpty()) path += "?" + next.rawQuery
        // 保留反代前缀：当前 base 带 /fn 且新 path 仍以 /fn/ 开头时，
        // 前缀留在 base、path 剥掉前缀，后续接口拼接不重复。
        val prefix = try {
            URI(currentBase).rawPath.orEmpty().trimEnd('/')
        } catch (_: Exception) {
            ""
        }
        if (prefix.isNotEmpty() && (path == prefix || path.startsWith("$prefix/") ||
                path.startsWith("$prefix?"))
        ) {
            val rest = path.removePrefix(prefix).ifEmpty { "/" }
            return (origin + prefix) to rest
        }
        return origin to path
    }

    /** 诊断展示用：scheme://host[:port] + path，不带 query（防签名/令牌进日志）。 */
    fun display(base: String, path: String): String =
        base.trimEnd('/') + path.substringBefore('?')
}

/**
 * 重定向循环检测：同一 (method, 完整 URL 去 query) 再次出现即循环。
 * 纯逻辑，可单测。
 */
class RedirectTracker {
    private val visited = mutableSetOf<String>()
    val chain = mutableListOf<String>()

    /**
     * 记录一跳请求；返回 true 表示已访问过（循环）。
     * 键含 Cookie：网关 Set-Cookie 后跳回同地址、带新 Cookie 重发是合法一跳，
     * 同 Cookie 再跳同地址才是循环。chain 展示不含 Cookie 值。
     */
    fun record(method: String, base: String, path: String, cookie: String = ""): Boolean {
        val display = "$method ${ServerUrl.display(base, path)}"
        chain += display
        return !visited.add("$display|$cookie")
    }
}

/**
 * 网关 Cookie 表（内存，不落盘）：服务端 Set-Cookie 后重定向回同地址时
 * 必须带回，否则每跳都被当新访客再跳一次形成循环。纯逻辑，可单测。
 */
class CookieJar {
    private val byHost = mutableMapOf<String, MutableMap<String, String>>()

    @Synchronized
    fun capture(host: String, setCookieHeaders: List<String>) {
        if (host.isEmpty()) return
        val table = byHost.getOrPut(host.lowercase()) { mutableMapOf() }
        for (raw in setCookieHeaders) {
            val first = raw.substringBefore(';').trim()
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            val value = first.substring(eq + 1).trim()
            if (value.isEmpty() || raw.lowercase().contains("max-age=0")) {
                table.remove(name)
            } else {
                table[name] = value
            }
        }
    }

    /** 组 Cookie 头：mode=relay 恒带（飞牛网关形态），令牌与已捕获 Cookie 随后。 */
    @Synchronized
    fun header(host: String, token: String): String {
        val parts = mutableListOf("mode=relay")
        if (token.isNotEmpty()) parts += "Trim-MC-token=$token"
        byHost[host.lowercase()]?.forEach { (k, v) ->
            if (!k.equals("mode", true) && !k.equals("Trim-MC-token", true)) {
                parts += "$k=$v"
            }
        }
        return parts.joinToString("; ")
    }
}
