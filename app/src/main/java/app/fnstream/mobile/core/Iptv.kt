package app.fnstream.mobile.core

/** IPTV 直播频道（订阅解析结果）。服务端直播模块已切除，直播走用户自填订阅。 */
data class IptvChannel(
    val name: String,
    val url: String,
    val group: String = "未分组",
    val logo: String = "",
    /** EPG 匹配 id（m3u tvg-id），无则按频道名匹配。 */
    val tvgId: String = "",
    /** 订阅头 x-tvg-url/url-tvg 的 XMLTV 地址（同订阅频道共用）。 */
    val epgUrl: String = "",
)

/**
 * IPTV 订阅解析（纯逻辑，可单测）：支持 m3u（#EXTM3U 头 x-tvg-url/
 * url-tvg、#EXTINF 的 group-title/tvg-logo/tvg-name/tvg-id、#EXTGRP）
 * 与 txt（「分组,#genre#」+「名称,URL」，无 EPG 信息）。
 * 只收 http/https/rtsp/rtmp 地址，去重保序；无有效频道返回空表，
 * 界面明示填订阅地址，不造假频道占位。
 */
object IptvParser {
    private const val MAX_CHANNELS = 10_000
    private val SCHEMES = listOf("http://", "https://", "rtsp://", "rtmp://")

    fun parse(text: String): List<IptvChannel> {
        val clean = text.removePrefix("\uFEFF")
        val isM3u = clean.lineSequence().any {
            val t = it.trim()
            t.startsWith("#EXTM3U", true) || t.startsWith("#EXTINF", true)
        }
        val raw = if (isM3u) parseM3u(clean) else parseTxt(clean)
        val seen = HashSet<String>()
        return raw.filter { seen.add(it.name + "\n" + it.url) }
            .take(MAX_CHANNELS)
    }

    private fun isStreamUrl(s: String): Boolean =
        SCHEMES.any { s.startsWith(it, true) } && !s.contains(' ')

    private fun parseM3u(text: String): List<IptvChannel> {
        val out = mutableListOf<IptvChannel>()
        var pendingName = ""
        var pendingGroup = ""
        var pendingLogo = ""
        var pendingTvgId = ""
        var extGrp = ""
        var epgUrl = ""
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U", true) -> {
                    // EPG 地址：x-tvg-url / url-tvg / tvg-url，多个取第一个
                    val raw = listOf("x-tvg-url", "url-tvg", "tvg-url")
                        .map { attr(line, it) }
                        .firstOrNull { it.isNotEmpty() }
                        .orEmpty()
                    epgUrl = raw.split(",").map { it.trim() }
                        .firstOrNull {
                            it.startsWith("http://", true) ||
                                it.startsWith("https://", true)
                        }.orEmpty()
                }
                line.startsWith("#EXTINF", true) -> {
                    pendingGroup = attr(line, "group-title")
                    pendingLogo = attr(line, "tvg-logo")
                    pendingTvgId = attr(line, "tvg-id")
                    val comma = commaOutsideQuotes(line)
                    pendingName = if (comma >= 0) {
                        line.substring(comma + 1).trim()
                    } else {
                        ""
                    }
                    if (pendingName.isEmpty()) pendingName = attr(line, "tvg-name")
                }
                line.startsWith("#EXTGRP", true) -> {
                    extGrp = line.substringAfter(':', "").trim()
                }
                line.startsWith("#") -> Unit // 其它标签行忽略
                else -> {
                    if (isStreamUrl(line)) {
                        out += IptvChannel(
                            name = pendingName.ifEmpty { "未命名频道" },
                            url = line,
                            group = pendingGroup.ifEmpty { extGrp }
                                .ifEmpty { "未分组" },
                            logo = pendingLogo,
                            tvgId = pendingTvgId,
                            epgUrl = epgUrl,
                        )
                    }
                    pendingName = ""; pendingGroup = ""; pendingLogo = ""
                    pendingTvgId = ""
                }
            }
        }
        return out
    }

    /** 取 #EXTINF 属性值：key="value" 或 key=value 两种形态。 */
    private fun attr(line: String, key: String): String {
        val idx = line.indexOf(key, ignoreCase = true)
        if (idx < 0) return ""
        var i = idx + key.length
        while (i < line.length && (line[i] == ' ' || line[i] == '=')) i++
        if (i >= line.length) return ""
        return if (line[i] == '"') {
            val end = line.indexOf('"', i + 1)
            if (end < 0) line.substring(i + 1).trim()
            else line.substring(i + 1, end).trim()
        } else {
            line.substring(i).takeWhile { it != ' ' && it != ',' }.trim()
        }
    }

    private fun commaOutsideQuotes(line: String): Int {
        var inQuotes = false
        for (i in line.indices) {
            when (line[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) return i
            }
        }
        return -1
    }

    private fun parseTxt(text: String): List<IptvChannel> {
        val out = mutableListOf<IptvChannel>()
        var group = "未分组"
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.contains("#genre#", true)) {
                group = line.substringBefore(',').trim()
                    .ifEmpty { "未分组" }
                continue
            }
            // 名称,URL：以「,http」等形态切分，名称里带逗号也不误切；
            // 兜底最后一个逗号；再兜底空格分隔。
            var name = ""
            var url = ""
            val schemeIdx = SCHEMES.map { line.indexOf(",$it", ignoreCase = true) }
                .filter { it >= 0 }.minOrNull()
            when {
                schemeIdx != null -> {
                    name = line.substring(0, schemeIdx).trim()
                    url = line.substring(schemeIdx + 1).trim()
                }
                line.contains(',') -> {
                    name = line.substringBeforeLast(',').trim()
                    url = line.substringAfterLast(',').trim()
                }
                line.contains(' ') -> {
                    name = line.substringBefore(' ').trim()
                    url = line.substringAfter(' ').trim()
                }
            }
            if (isStreamUrl(url)) {
                out += IptvChannel(
                    name = name.ifEmpty { "未命名频道" },
                    url = url,
                    group = group,
                )
            }
        }
        return out
    }
}
