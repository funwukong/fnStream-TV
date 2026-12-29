package app.fnstream.mobile.core

import org.json.JSONObject
import java.net.URI
import java.util.Base64

/**
 * 安卓端海报匹配（池田拍板）：服务端在线海报 /online/<token>.jpg 的
 * token 是原图 URL（或 JSON{u,c,p,h}）的 base64url。安卓端直接解出
 * 图床地址直连加载，不经 NAS 网关/服务端回源队列——真机 API 几十毫秒
 * 而海报经网关全超时，绕开这条链。解不出/直连失败再回退 NAS 代理地址。
 * 只用接口已给字段，不外查搜索，成人库同样不外查。
 */
object PosterMatch {

    /** 从海报地址解出直连候选（主图+候选图），非 token 形态回空。 */
    fun directCandidates(posterUrl: String): List<String> {
        val path = try {
            URI(posterUrl).rawPath.orEmpty()
        } catch (_: Exception) {
            posterUrl.substringBefore('?')
        }
        val marker = "/online/"
        val at = path.indexOf(marker)
        if (at < 0) return emptyList()
        var tok = path.substring(at + marker.length)
        tok = tok.substringBefore('/').substringBefore('?')
        for (suffix in listOf(".jpg", ".jpeg", ".png", ".webp")) {
            if (tok.endsWith(suffix, true)) {
                tok = tok.dropLast(suffix.length)
                break
            }
        }
        if (tok.isEmpty()) return emptyList()
        val decoded = try {
            val padded = tok + "=".repeat((4 - tok.length % 4) % 4)
            String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<String>()
        fun add(u: String?) {
            var v = u?.trim().orEmpty()
            if (v.startsWith("//")) v = "https:$v"
            if ((v.startsWith("http://") || v.startsWith("https://")) && v !in out) {
                out += v
            }
        }
        if (decoded.startsWith("{")) {
            try {
                val o = JSONObject(decoded)
                add(o.optString("u"))
                val c = o.optJSONArray("c")
                if (c != null) for (i in 0 until c.length()) add(c.optString(i))
            } catch (_: Exception) {
                return emptyList()
            }
        } else {
            add(decoded)
        }
        return out
    }

    /**
     * 候选顺序：接口多字段里的第三方直连图 → token 解出的直连图 →
     * NAS 代理地址（原 poster）兜底。去重保序。
     */
    fun orderedCandidates(
        resolvedPosters: List<String>,
        nasHost: String,
    ): List<String> {
        // 三档分开收集再拼：第三方直连 → token 解出直连 → NAS 代理，
        // 不能按输入顺序混进同一个 direct 桶（proxy 在前时 token 图会抢到第三方前面）。
        val thirdParty = mutableListOf<String>()
        val tokenDirect = mutableListOf<String>()
        val proxy = mutableListOf<String>()
        for (p in resolvedPosters) {
            if (p.isBlank()) continue
            val host = try {
                URI(p).host.orEmpty()
            } catch (_: Exception) {
                ""
            }
            if (host.isNotEmpty() && !host.equals(nasHost, true) &&
                (p.startsWith("http://") || p.startsWith("https://"))
            ) {
                if (p !in thirdParty) thirdParty += p
            } else {
                for (d in directCandidates(p)) if (d !in tokenDirect) tokenDirect += d
                if (p !in proxy) proxy += p
            }
        }
        val out = mutableListOf<String>()
        for (u in thirdParty + tokenDirect + proxy) if (u !in out) out += u
        return out
    }

    /** 已匹配成功候选的进程内缓存：同片重进直接用成功地址（上限 1000，批次A第6项）。 */
    private val matched = TimedCache<String, String>(maxEntries = 1000)

    fun rememberMatched(key: String, url: String) {
        if (key.isNotEmpty()) matched.put(key, url)
    }

    fun matchedFor(key: String): String? = matched.get(key)
}
