package app.fnstream.mobile.core

import org.json.JSONObject

/**
 * 逐线请求头与 DRM 声明（1.0.13 借鉴 webhtv 逐线头解析思路自研，
 * 未抄 GPL 代码）：m3u 的 #EXTHTTP / #EXTVLCOPT / #KODIPROP 与
 * 地址行尾管道参数（url|User-Agent=..&Referer=..、url|header=..、
 * url|format=hls）解析到每条线路，Origin/自定义头/format 随线
 * 传递，三引擎播放带上。txt 格式同样兼容管道参数。
 *
 * 合并顺序：标签按出现顺序套用，行尾管道参数最后套用（优先级
 * 最高）；同名头后者覆盖前者。头名规范化（ua→User-Agent、
 * referrer→Referer），值去 CRLF 防注入，数量/长度封顶。
 */
object LineHeaders {
    const val MAX_HEADERS = 16
    const val MAX_VALUE_LEN = 1024

    private val ALIASES = mapOf(
        "ua" to "User-Agent",
        "useragent" to "User-Agent",
        "user-agent" to "User-Agent",
        "referrer" to "Referer",
        "referer" to "Referer",
        "origin" to "Origin",
        "cookie" to "Cookie",
        "authorization" to "Authorization",
    )

    private val NAME_RE = Regex("^[A-Za-z0-9!#\$%&'*+.^_`|~-]+$")

    /** 头名规范化：别名映射，其余按段首字母大写；非法名返回空。 */
    fun canonicalName(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty() || !NAME_RE.matches(name)) return ""
        ALIASES[name.lowercase()]?.let { return it }
        return name.split('-').joinToString("-") { seg ->
            seg.lowercase().replaceFirstChar { it.uppercaseChar() }
        }
    }

    /** 头值清洗：去首尾空白与 CR/LF，封顶长度。 */
    fun cleanValue(raw: String): String =
        raw.replace("\r", "").replace("\n", "").trim()
            .take(MAX_VALUE_LEN)

    /** 把一批头并入目标表（规范化+清洗+封顶），返回目标表。 */
    fun mergeInto(
        target: LinkedHashMap<String, String>,
        incoming: Map<String, String>,
    ): LinkedHashMap<String, String> {
        for ((k, v) in incoming) {
            val name = canonicalName(k)
            val value = cleanValue(v)
            if (name.isEmpty() || value.isEmpty()) continue
            if (name !in target && target.size >= MAX_HEADERS) continue
            target[name] = value
        }
        return target
    }

    fun sanitize(headers: Map<String, String>): Map<String, String> =
        mergeInto(LinkedHashMap(), headers)

    /** %XX 解码（不把 + 当空格，UA 里 + 是字面量）。 */
    fun pctDecode(raw: String): String {
        if (!raw.contains('%')) return raw
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length) {
                val hex = raw.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    bytes.write(v)
                    i += 3
                    continue
                }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /**
     * 解析 k=v&k2=v2 形态（KODIPROP stream_headers / 管道参数共用）。
     * 值做 %XX 解码；无 = 的段忽略。header 段特殊处理见 parsePipe。
     */
    fun parseKeyValues(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (part in text.split('&')) {
            val seg = part.trim()
            if (seg.isEmpty()) continue
            val idx = seg.indexOf('=')
            if (idx <= 0) continue
            val key = pctDecode(seg.substring(0, idx)).trim()
            val value = pctDecode(seg.substring(idx + 1)).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
        }
        return out
    }

    /** #EXTHTTP:{"User-Agent":"...","Referer":"..."} JSON 头。 */
    fun parseExtHttp(line: String): Map<String, String> {
        val json = line.substringAfter(':', "").trim()
        if (!json.startsWith("{")) return emptyMap()
        val obj = try {
            JSONObject(json)
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k).trim()
            if (v.isNotEmpty()) out[k] = v
        }
        return sanitize(out)
    }

    /**
     * #EXTVLCOPT:http-user-agent=.. / http-referrer=.. /
     * http-origin=.. / http-header=Name: Value（可多条）。
     * 返回单条头（名→值），非头选项返回空表。
     */
    fun parseExtVlcOpt(line: String): Map<String, String> {
        val body = line.substringAfter(':', "").trim()
        val idx = body.indexOf('=')
        if (idx <= 0) return emptyMap()
        val key = body.substring(0, idx).trim().lowercase()
        val value = body.substring(idx + 1).trim()
        if (value.isEmpty()) return emptyMap()
        return when (key) {
            "http-user-agent" -> sanitize(mapOf("User-Agent" to value))
            "http-referrer", "http-referer" ->
                sanitize(mapOf("Referer" to value))
            "http-origin" -> sanitize(mapOf("Origin" to value))
            "http-header" -> parseColonHeader(value)
            else -> emptyMap()
        }
    }

    /** "Name: Value" 单条头（可 ; 分隔多条）。 */
    fun parseColonHeader(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (part in text.split(';')) {
            val seg = part.trim()
            val idx = seg.indexOf(':')
            if (idx <= 0) continue
            val name = seg.substring(0, idx).trim()
            val value = seg.substring(idx + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                out[name] = value
            }
        }
        return sanitize(out)
    }

    /** 管道参数解析结果：干净地址 + 头 + format。 */
    data class PipeResult(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val format: String = "",
    )

    /**
     * 地址行尾管道参数：url|User-Agent=..&Referer=..&Origin=..、
     * url|header={"User-Agent":".."}、url|header=Name: Value、
     * url|format=hls（可与头组合）。右侧不含 = 时不拆（地址本身
     * 含 | 的极端情况保原样）。
     */
    fun parsePipe(rawUrl: String): PipeResult {
        val url = rawUrl.trim()
        val pipe = url.indexOf('|')
        if (pipe <= 0) return PipeResult(url)
        val right = url.substring(pipe + 1).trim()
        if (!right.contains('=')) return PipeResult(url)
        val cleanUrl = url.substring(0, pipe).trim()
        val headers = LinkedHashMap<String, String>()
        var format = ""
        var rest = right
        // header={json} 先摘出（JSON 内含 &/= 不能按 & 切）
        val headerJson = extractHeaderJson(rest)
        if (headerJson != null) {
            mergeInto(headers, parseExtHttp("x:$headerJson"))
            rest = rest.replace("header=$headerJson", "")
                .trim().trim('&').trim()
        }
        for ((k, v) in parseKeyValues(rest)) {
            when (k.lowercase()) {
                "format", "manifest_type", "type" ->
                    format = normalizeFormat(v)
                "header", "headers" -> {
                    // header=Name: Value 或 header=k=v;k2=v2
                    if (v.contains(':') && !v.contains('=')) {
                        mergeInto(headers, parseColonHeader(v))
                    } else {
                        mergeInto(
                            headers,
                            parseKeyValues(v.replace(';', '&')),
                        )
                    }
                }
                else -> mergeInto(headers, mapOf(k to v))
            }
        }
        return PipeResult(cleanUrl, headers, format)
    }

    private fun extractHeaderJson(text: String): String? {
        val marker = "header={"
        val start = text.lowercase().indexOf(marker)
        if (start < 0) return null
        val jsonStart = start + "header=".length
        var depth = 0
        var inStr = false
        var i = jsonStart
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' && (i == 0 || text[i - 1] != '\\') ->
                    inStr = !inStr
                !inStr && c == '{' -> depth++
                !inStr && c == '}' -> {
                    depth--
                    if (depth == 0) return text.substring(jsonStart, i + 1)
                }
            }
            i++
        }
        return null
    }

    /** format 归一：hls/m3u8、dash/mpd、ism、ts、mp4 等小写。 */
    fun normalizeFormat(raw: String): String =
        when (raw.trim().lowercase()) {
            "m3u8", "hls" -> "hls"
            "mpd", "dash" -> "dash"
            "ism", "smoothstreaming", "mss" -> "ism"
            else -> raw.trim().lowercase()
        }

    /** MPV http-header-fields 拼装：逗号分隔，值内逗号/反斜杠转义。 */
    fun mpvHeaderFields(headers: Map<String, String>): String =
        headers.entries.joinToString(",") { (k, v) ->
            val esc = v.replace("\\", "\\\\").replace(",", "\\,")
            "$k: $esc"
        }
}

/** DRM 类型（只解析订阅声明，不内置任何密钥）。 */
enum class DrmType { CLEARKEY, WIDEVINE, PLAYREADY, UNKNOWN }

/**
 * DRM 声明（1.0.13 借鉴 webhtv KODIPROP 解析思路自研）：
 * #KODIPROP:inputstream.adaptive.license_type / license_key /
 * license_headers / manifest_type 随频道解析传递给 EXO。
 * licenseKey 原样保存（ClearKey 为 kid:key、Widevine 为许可证
 * 地址可带 |头管道），绝不写日志、绝不内置。
 */
data class DrmDecl(
    val type: DrmType = DrmType.UNKNOWN,
    val licenseKey: String = "",
    val licenseHeaders: Map<String, String> = emptyMap(),
) {
    val isDeclared: Boolean
        get() = type != DrmType.UNKNOWN || licenseKey.isNotEmpty()

    /** Widevine/PlayReady 许可证地址（去掉 |头管道部分）。 */
    fun licenseUrl(): String =
        licenseKey.substringBefore('|').trim()

    /** 许可证请求头：license_headers + license_key 管道头合并。 */
    fun mergedLicenseHeaders(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        LineHeaders.mergeInto(out, licenseHeaders)
        val pipe = licenseKey.substringAfter('|', "")
        if (pipe.contains('=')) {
            LineHeaders.mergeInto(out, LineHeaders.parseKeyValues(pipe))
        }
        return out
    }

    /**
     * ClearKey kid:key 对（hex 或 base64url 原样），多对以 ; 或 ,
     * 分隔；JSON 形态 {"keys":[{"kid":"..","k":".."}]} 也认。
     * 解析不出返回空表（界面明示声明无法识别，不造假密钥）。
     */
    fun clearKeyPairs(): List<Pair<String, String>> {
        val raw = licenseKey.trim()
        if (raw.isEmpty()) return emptyList()
        if (raw.startsWith("{")) {
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return emptyList()
            }
            val arr = obj.optJSONArray("keys") ?: return emptyList()
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val kid = item.optString("kid").trim()
                val k = item.optString("k").trim()
                if (kid.isNotEmpty() && k.isNotEmpty()) out += kid to k
            }
            return out
        }
        return raw.split(';', ',').mapNotNull { part ->
            val seg = part.trim()
            val idx = seg.indexOf(':')
            if (idx <= 0) return@mapNotNull null
            val kid = seg.substring(0, idx).trim()
            val k = seg.substring(idx + 1).trim()
            if (kid.isEmpty() || k.isEmpty()) null else kid to k
        }
    }

    /**
     * ClearKey 本地密钥集 JSON（Media3 LocalMediaDrmCallback 用）：
     * hex 的 kid/key 转 base64url，本身是 base64url 的原样保留。
     * 无有效对返回空串。
     */
    fun clearKeyKeySetJson(): String {
        val pairs = clearKeyPairs()
        if (pairs.isEmpty()) return ""
        val keys = pairs.joinToString(",") { (kid, k) ->
            "{\"kty\":\"oct\",\"kid\":\"${toBase64Url(kid)}\"," +
                "\"k\":\"${toBase64Url(k)}\"}"
        }
        return "{\"keys\":[$keys],\"type\":\"temporary\"}"
    }

    companion object {
        fun typeOf(raw: String): DrmType =
            when (raw.trim().lowercase()) {
                "clearkey", "org.w3.clearkey", "clear-key" ->
                    DrmType.CLEARKEY
                "com.widevine.alpha", "widevine" -> DrmType.WIDEVINE
                "com.microsoft.playready", "playready" ->
                    DrmType.PLAYREADY
                else -> DrmType.UNKNOWN
            }

        private fun toBase64Url(value: String): String {
            val v = value.trim()
            val isHex = v.length % 2 == 0 &&
                v.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            if (!isHex) return v
            val bytes = ByteArray(v.length / 2) { i ->
                v.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(bytes)
        }
    }
}

/** #KODIPROP 一行解析结果：头 / format / DRM 声明增量。 */
data class KodiPropResult(
    val headers: Map<String, String> = emptyMap(),
    val format: String = "",
    val drmType: DrmType? = null,
    val licenseKey: String? = null,
    val licenseHeaders: Map<String, String> = emptyMap(),
)

object KodiPropParser {
    /**
     * #KODIPROP:inputstream.adaptive.stream_headers=..、
     * manifest_headers=..、manifest_type=mpd、license_type=..、
     * license_key=..、license_headers=..；也认不带前缀的
     * stream_headers/license_key 等短名。其它属性忽略。
     */
    fun parse(line: String): KodiPropResult {
        val body = line.substringAfter(':', "").trim()
        val idx = body.indexOf('=')
        if (idx <= 0) return KodiPropResult()
        val key = body.substring(0, idx).trim().lowercase()
            .substringAfterLast('.')
        val value = body.substring(idx + 1).trim()
        if (value.isEmpty()) return KodiPropResult()
        return when (key) {
            "stream_headers", "manifest_headers", "headers" ->
                KodiPropResult(
                    headers = LineHeaders.sanitize(
                        LineHeaders.parseKeyValues(value)
                    )
                )
            "manifest_type" ->
                KodiPropResult(format = LineHeaders.normalizeFormat(value))
            "license_type" ->
                KodiPropResult(drmType = DrmDecl.typeOf(value))
            "license_key" -> KodiPropResult(licenseKey = value)
            "license_headers" ->
                KodiPropResult(
                    licenseHeaders = LineHeaders.sanitize(
                        LineHeaders.parseKeyValues(value)
                    )
                )
            else -> KodiPropResult()
        }
    }
}
