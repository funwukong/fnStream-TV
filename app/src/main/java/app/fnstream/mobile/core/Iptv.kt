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
    val tvgName: String = "",
    /** 来源：sub=app 直接订阅，fpk=飞流直播（NAS 测活活线）。 */
    val source: String = "sub",
    /** 线路要求的 User-Agent / Referer（fpk 随线下发，播放时带上）。 */
    val ua: String = "",
    val referer: String = "",
    /**
     * 逐线请求头（1.0.13）：#EXTHTTP/#EXTVLCOPT/#KODIPROP/行尾
     * 管道参数解析的全部头（含 Origin/自定义头），三引擎播放带上；
     * ua/referer 为其中两项的快捷字段（fpk 旧路兼容）。
     */
    val headers: Map<String, String> = emptyMap(),
    /** 线路声明格式：hls/dash/ism/ts/mp4 等，空=按地址嗅探。 */
    val format: String = "",
    /** DRM 声明（KODIPROP license_*），只解析传递 EXO，不内置密钥。 */
    val drm: DrmDecl? = null,
    /** fpk 接口附带的当前/下一节目（无则空）。 */
    val epgNow: String = "",
    val epgNext: String = "",
) {
    /** 播放实际带上的头：逐线头为准，ua/referer 快捷字段补缺。 */
    fun effectiveHeaders(): Map<String, String> {
        if (headers.isEmpty() && ua.isEmpty() && referer.isEmpty()) {
            return emptyMap()
        }
        val out = LinkedHashMap<String, String>()
        if (ua.isNotEmpty()) out["User-Agent"] = ua
        if (referer.isNotEmpty()) out["Referer"] = referer
        LineHeaders.mergeInto(out, headers)
        return out
    }
}


/**
 * 直播广告分类/频道过滤（纯逻辑，可单测）：订阅源里混入的
 * 作者/捐赠/卖软件类广告条目，fpk 与 app 直接订阅两来源都过滤。
 * 归一化去空格符号、全角转半角、大小写不敏感后做包含匹配；
 * 短语均为完整广告话术，正常 4K 频道（如 CCTV-4K、4K频道分组）
 * 不含完整短语，不误杀。
 */
object LiveAdFilter {
    private val PHRASES = listOf(
        "软件作者", "资源宝藏库", "制作维护", "捐赠5元获取",
        "频道密码", "捐赠10元可获取", "4K高清影视软件2个",
        "最新本版电视家", "捐赠30元可获取", "最新港澳台直播",
        "65元U盘版港澳台软件", "包稳定流畅长期能用",
        "含10个电视应用", "捐赠后留言领取", "感谢支持",
    )

    /** 归一化：全角转半角、小写、只留字母数字（含中文）。 */
    fun normalize(text: String): String = buildString {
        for (c in text) {
            val half = when (c) {
                in '０'..'９' -> '0' + (c - '０')
                in 'Ａ'..'Ｚ' -> 'A' + (c - 'Ａ')
                in 'ａ'..'ｚ' -> 'a' + (c - 'ａ')
                else -> c
            }
            if (half.isLetterOrDigit()) append(half.lowercaseChar())
        }
    }

    private val normalizedPhrases = PHRASES.map { normalize(it) }

    /** 频道名或分类命中任一广告短语即广告条目。 */
    fun isAd(name: String, group: String): Boolean {
        val n = normalize(name)
        val g = normalize(group)
        return normalizedPhrases.any { it in n || it in g }
    }

    fun isAd(channel: IptvChannel): Boolean = isAd(channel.name, channel.group)

    fun filter(channels: List<IptvChannel>): List<IptvChannel> =
        channels.filterNot { isAd(it) }
}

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

    fun parse(text: String, baseUrl: String = ""): List<IptvChannel> {
        val clean = text.removePrefix("\uFEFF")
        val isM3u = clean.lineSequence().any {
            val t = it.trim()
            t.startsWith("#EXTM3U", true) || t.startsWith("#EXTINF", true)
        }
        val raw = if (isM3u) parseM3u(clean, baseUrl) else parseTxt(clean)
        val seen = HashSet<String>()
        return borrowChannelLogos(
            LiveAdFilter.filter(raw)
                .filter { seen.add(it.name + "\n" + it.url) }
                .take(MAX_CHANNELS)
        )
    }

    private fun isStreamUrl(s: String): Boolean =
        SCHEMES.any { s.startsWith(it, true) } && !s.contains(' ')

    private fun parseM3u(text: String, baseUrl: String = ""): List<IptvChannel> {
        val out = mutableListOf<IptvChannel>()
        var pendingName = ""
        var pendingGroup = ""
        var pendingLogo = ""
        var pendingTvgId = ""
        var pendingTvgName = ""
        var extGrp = ""
        var epgUrl = ""
        // 逐线头/format/DRM 待定状态：标签行累积，地址行落到该线后清零
        val pendingHeaders = LinkedHashMap<String, String>()
        var pendingFormat = ""
        var pendingDrmType: DrmType? = null
        var pendingLicenseKey: String? = null
        val pendingLicenseHeaders = LinkedHashMap<String, String>()
        fun resetPending() {
            pendingName = ""; pendingGroup = ""; pendingLogo = ""
            pendingTvgId = ""; pendingTvgName = ""
            pendingHeaders.clear(); pendingFormat = ""
            pendingDrmType = null; pendingLicenseKey = null
            pendingLicenseHeaders.clear()
        }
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
                    pendingLogo = listOf(
                        "tvg-logo", "logo", "channel-logo", "icon",
                    ).map { cleanLogoUrl(attr(line, it), baseUrl) }
                        .firstOrNull { it.isNotEmpty() }.orEmpty()
                    pendingTvgId = attr(line, "tvg-id")
                    pendingTvgName = attr(line, "tvg-name")
                    // EXTINF 内嵌头属性（部分订阅写法）
                    val extUa = attr(line, "http-user-agent")
                    if (extUa.isNotEmpty()) {
                        LineHeaders.mergeInto(
                            pendingHeaders, mapOf("User-Agent" to extUa),
                        )
                    }
                    val extRef = attr(line, "http-referrer")
                        .ifEmpty { attr(line, "http-referer") }
                    if (extRef.isNotEmpty()) {
                        LineHeaders.mergeInto(
                            pendingHeaders, mapOf("Referer" to extRef),
                        )
                    }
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
                line.startsWith("#EXTHTTP", true) -> {
                    LineHeaders.mergeInto(
                        pendingHeaders, LineHeaders.parseExtHttp(line),
                    )
                }
                line.startsWith("#EXTVLCOPT", true) -> {
                    LineHeaders.mergeInto(
                        pendingHeaders, LineHeaders.parseExtVlcOpt(line),
                    )
                }
                line.startsWith("#KODIPROP", true) -> {
                    val kp = KodiPropParser.parse(line)
                    LineHeaders.mergeInto(pendingHeaders, kp.headers)
                    if (kp.format.isNotEmpty()) pendingFormat = kp.format
                    if (kp.drmType != null) pendingDrmType = kp.drmType
                    if (kp.licenseKey != null) {
                        pendingLicenseKey = kp.licenseKey
                    }
                    LineHeaders.mergeInto(
                        pendingLicenseHeaders, kp.licenseHeaders,
                    )
                }
                line.startsWith("#") -> Unit // 其它标签行忽略
                else -> {
                    // 行尾管道参数最后套用，覆盖标签头
                    val pipe = LineHeaders.parsePipe(line)
                    if (isStreamUrl(pipe.url)) {
                        val headers = LinkedHashMap<String, String>()
                        LineHeaders.mergeInto(headers, pendingHeaders)
                        LineHeaders.mergeInto(headers, pipe.headers)
                        val drm = if (pendingDrmType != null ||
                            pendingLicenseKey != null
                        ) {
                            DrmDecl(
                                type = pendingDrmType ?: DrmType.UNKNOWN,
                                licenseKey = pendingLicenseKey.orEmpty(),
                                licenseHeaders =
                                    LinkedHashMap(pendingLicenseHeaders),
                            )
                        } else {
                            null
                        }
                        out += IptvChannel(
                            name = pendingName.ifEmpty { "未命名频道" },
                            url = pipe.url,
                            group = pendingGroup.ifEmpty { extGrp }
                                .ifEmpty { "未分组" },
                            logo = pendingLogo,
                            tvgId = pendingTvgId,
                            epgUrl = epgUrl,
                            tvgName = pendingTvgName,
                            ua = headers["User-Agent"].orEmpty(),
                            referer = headers["Referer"].orEmpty(),
                            headers = headers,
                            format = pipe.format
                                .ifEmpty { pendingFormat },
                            drm = drm,
                        )
                    }
                    resetPending()
                }
            }
        }
        return out
    }

    // 属性正则按 key 预编译：每频道约 9 次 attr，旧写法每次编译，
    // 1 万频道订阅 = 约 9 万次正则编译，是直播列表冻结源之一。
    private val attrRegexes = HashMap<String, Regex>()

    /** 取 #EXTINF 属性值：双引号/单引号/无引号，key 词边界。 */
    private fun attr(line: String, key: String): String {
        val regex = synchronized(attrRegexes) {
            attrRegexes.getOrPut(key) {
                Regex(
                    "(?i)(?:^|[\\s,])" + Regex.escape(key) +
                        "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s,]+))"
                )
            }
        }
        val m = regex.find(line) ?: return ""
        return m.groupValues[1].ifEmpty { m.groupValues[2] }
            .ifEmpty { m.groupValues[3] }.trim()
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
            // txt 同样兼容行尾管道参数（逐线头/format）
            val pipe = LineHeaders.parsePipe(url)
            if (isStreamUrl(pipe.url)) {
                out += IptvChannel(
                    name = name.ifEmpty { "未命名频道" },
                    url = pipe.url,
                    group = group,
                    ua = pipe.headers["User-Agent"].orEmpty(),
                    referer = pipe.headers["Referer"].orEmpty(),
                    headers = pipe.headers,
                    format = pipe.format,
                )
            }
        }
        return out
    }
}
