package app.fnstream.mobile.core

import java.util.TimeZone

/** XMLTV 节目（EPG）。无数据时界面明示无节目单，不造假节目。 */
data class EpgProgram(
    val channelId: String,
    val title: String,
    val startMs: Long,
    val stopMs: Long,
    val desc: String = "",
) {
    fun progress(nowMs: Long): Float =
        if (stopMs <= startMs) 0f
        else ((nowMs - startMs).toFloat() / (stopMs - startMs))
            .coerceIn(0f, 1f)
}

data class EpgData(
    val byChannelId: Map<String, List<EpgProgram>>,
    val nameToId: Map<String, String>,
    val iconById: Map<String, String> = emptyMap(),
) {
    // 归一索引懒建一次（首个 logoFor/programsFor 时），之后 O(1) 查找。
    // 旧写法每次调用全表扫描并逐条算归一键（内含正则编译），
    // 台标回填数千台 × 数百频道 = 主线程秒级冻结。
    // putIfAbsent 保持旧扫描「首个命中」的语义与顺序。
    private val iconByLowerId: Map<String, String> by lazy {
        val out = HashMap<String, String>()
        for ((id, icon) in iconById) out.putIfAbsent(id.lowercase(), icon)
        out
    }
    private val idByNameKey: Map<String, String> by lazy {
        val out = HashMap<String, String>()
        for ((name, id) in nameToId) {
            out.putIfAbsent(ChannelNameNormalizer.key(name), id)
        }
        out
    }
    private val iconByNameKey: Map<String, String> by lazy {
        val out = HashMap<String, String>()
        for ((id, icon) in iconById) {
            out.putIfAbsent(ChannelNameNormalizer.key(id), icon)
        }
        out
    }

    fun logoFor(tvgId: String, tvgName: String, name: String): String {
        iconById[tvgId]?.let { return it }
        if (tvgId.isNotEmpty()) {
            iconByLowerId[tvgId.lowercase()]?.let { return it }
        }
        for (n in listOf(name, tvgName)) {
            if (n.isEmpty()) continue
            nameToId[n]?.let { id -> iconById[id]?.let { return it } }
            val k = ChannelNameNormalizer.key(n)
            idByNameKey[k]?.let { id -> iconById[id]?.let { return it } }
            iconByNameKey[k]?.let { return it }
        }
        return ""
    }
    /** 按 tvg-id 优先、频道名兜底匹配节目表。 */
    fun programsFor(tvgId: String, channelName: String): List<EpgProgram> {
        if (tvgId.isNotEmpty()) {
            byChannelId[tvgId]?.let { return it }
        }
        nameToId[channelName]?.let { id ->
            byChannelId[id]?.let { return it }
        }
        val k = ChannelNameNormalizer.key(channelName)
        idByNameKey[k]?.let { id -> byChannelId[id]?.let { return it } }
        return byChannelId[channelName].orEmpty()
    }
}

/**
 * XMLTV 解析（纯逻辑可单测）：programme 的 start/stop/channel +
 * title/desc，channel 的 display-name 映射。流式 indexOf 扫描并限量，
 * 大文件不建 DOM。时间格式 yyyyMMddHHmmss [±HHMM]。
 * 旧写法 DOTALL 大正则扫全文件 + 每节目多次正则编译，6 万节目
 * 桌面实测 718ms；流式扫描+预编译后约 3 倍（真机差距更大）。
 */
object EpgParser {
    private const val MAX_PROGRAMS = 60_000

    private val iconRegex = Regex(
        "<icon\\b[^>]*\\bsrc\\s*=\\s*[\"'']([^\"'']+)[\"'']",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 扫描 <tag ...>...</tag> 块（大小写不敏感），action 返回 false 停止。
     * 自闭合块跳过；属性值含 '>' 与旧正则 [^>]* 同样不支持。
     */
    private inline fun scanBlocks(
        xml: String,
        tag: String,
        action: (attrs: String, body: String) -> Boolean,
    ) {
        val open = "<$tag"
        val close = "</$tag>"
        var pos = 0
        while (pos < xml.length) {
            val start = xml.indexOf(open, pos, ignoreCase = true)
            if (start < 0) return
            val afterTag = start + open.length
            val boundary = xml.getOrNull(afterTag)
            if (boundary != null && (boundary.isLetterOrDigit() ||
                    boundary == '-' || boundary == '_')
            ) {
                pos = afterTag
                continue
            }
            val gt = xml.indexOf('>', afterTag)
            if (gt < 0) return
            val attrs = xml.substring(afterTag, gt)
            if (attrs.trimEnd().endsWith("/")) {
                pos = gt + 1
                continue
            }
            val closeIdx = xml.indexOf(close, gt + 1, ignoreCase = true)
            if (closeIdx < 0) return
            val body = xml.substring(gt + 1, closeIdx)
            if (!action(attrs, body)) return
            pos = closeIdx + close.length
        }
    }

    /** 取 body 内首个 <tag ...>文本</tag>，无则 null。 */
    private fun tagText(body: String, tag: String): String? {
        val open = "<$tag"
        var pos = 0
        while (pos < body.length) {
            val start = body.indexOf(open, pos, ignoreCase = true)
            if (start < 0) return null
            val afterTag = start + open.length
            val boundary = body.getOrNull(afterTag)
            if (boundary != null && (boundary.isLetterOrDigit() ||
                    boundary == '-' || boundary == '_')
            ) {
                pos = afterTag
                continue
            }
            val gt = body.indexOf('>', afterTag)
            if (gt < 0) return null
            if (body.substring(afterTag, gt).trimEnd().endsWith("/")) {
                return ""
            }
            val closeIdx = body.indexOf(
                "</$tag>", gt + 1, ignoreCase = true,
            )
            if (closeIdx < 0) return null
            return body.substring(gt + 1, closeIdx)
        }
        return null
    }

    fun parse(xml: String, baseUrl: String = ""): EpgData {
        val nameToId = mutableMapOf<String, String>()
        val iconById = mutableMapOf<String, String>()
        scanBlocks(xml, "channel") { attrs, body ->
            val id = attr(attrs, "id")
            if (id.isNotEmpty()) {
                iconRegex.find(body)?.let { im ->
                    val logo = cleanLogoUrl(
                        decodeXml(im.groupValues[1]), baseUrl,
                    )
                    if (logo.isNotEmpty()) iconById.putIfAbsent(id, logo)
                }
                var rest = body
                while (true) {
                    val name = tagText(rest, "display-name") ?: break
                    val decoded = decodeXml(name).trim()
                    if (decoded.isNotEmpty()) {
                        nameToId.putIfAbsent(decoded, id)
                    }
                    val idx = rest.indexOf(
                        "</display-name>", ignoreCase = true,
                    )
                    if (idx < 0) break
                    rest = rest.substring(idx + 15)
                }
            }
            true
        }
        val byId = mutableMapOf<String, MutableList<EpgProgram>>()
        var count = 0
        scanBlocks(xml, "programme") { attrs, body ->
            if (count >= MAX_PROGRAMS) {
                false
            } else {
                val channelId = attr(attrs, "channel")
                val start = parseXmltvTime(attr(attrs, "start"))
                val stop = parseXmltvTime(attr(attrs, "stop"))
                if (channelId.isNotEmpty() && start > 0 && stop > start) {
                    val title = tagText(body, "title")
                        ?.let { decodeXml(it).trim() }.orEmpty()
                    if (title.isNotEmpty()) {
                        val desc = tagText(body, "desc")
                            ?.let { decodeXml(it).trim() }.orEmpty()
                        byId.getOrPut(channelId) { mutableListOf() } +=
                            EpgProgram(
                                channelId = channelId,
                                title = title,
                                startMs = start,
                                stopMs = stop,
                                desc = desc,
                            )
                        count++
                    }
                }
                true
            }
        }
        return EpgData(
            byChannelId = byId.mapValues { (_, list) ->
                list.sortedBy { it.startMs }
            },
            nameToId = nameToId,
            iconById = iconById,
        )
    }

    /**
     * 当前节目 + 后续节目。programs 已按 startMs 排序（parse 保证），
     * 二分定位，不再全表 filter+sort。未排序输入结果可能不全，
     * 调用方均为 parse 产物。
     */
    fun currentAndUpcoming(
        programs: List<EpgProgram>,
        nowMs: Long,
        upcomingLimit: Int = 6,
    ): Pair<EpgProgram?, List<EpgProgram>> {
        if (programs.isEmpty()) return null to emptyList()
        // 首个 startMs > nowMs 的下标
        var lo = 0
        var hi = programs.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (programs[mid].startMs <= nowMs) lo = mid + 1 else hi = mid
        }
        val nextIdx = lo
        // 当前节目保持旧语义：按表序首个覆盖 nowMs 的（防重叠表）
        val current = programs.firstOrNull {
            nowMs in it.startMs until it.stopMs
        }
        val upcoming = programs.subList(
            nextIdx, minOf(programs.size, nextIdx + upcomingLimit),
        ).toList()
        return current to upcoming
    }

    /**
     * XMLTV 时间转 epoch ms。带 ±HHMM 按偏移换算；无时区按设备本地
     * 时区理解（国内 XMLTV 源无时区时写的是北京时间，旧写法按 UTC
     * 处理导致节目单差 8 小时）。纯算术换算，不建 Calendar
     * （6 万节目 x 2 时间旧写法建 12 万个 Calendar）。
     * @param defaultOffsetMinutes 无时区时的偏移分钟，null=本地时区。
     */
    fun parseXmltvTime(
        raw: String,
        defaultOffsetMinutes: Int? = null,
    ): Long {
        val text = raw.trim()
        if (text.length < 14) return 0
        val digits = text.take(14)
        if (!digits.all { it.isDigit() }) return 0
        val year = digits.substring(0, 4).toInt()
        val month = digits.substring(4, 6).toInt()
        val day = digits.substring(6, 8).toInt()
        val hour = digits.substring(8, 10).toInt()
        val minute = digits.substring(10, 12).toInt()
        val second = digits.substring(12, 14).toInt()
        if (month !in 1..12 || day !in 1..31 || hour > 23 ||
            minute > 59 || second > 60
        ) {
            return 0
        }
        val days = daysFromCivil(year, month, day)
        var ms = ((days * 24 + hour) * 60 + minute) * 60_000L +
            second * 1000L
        val tz = text.drop(14).trim()
        val offsetMinutes = if (tz.length >= 5 &&
            (tz[0] == '+' || tz[0] == '-')
        ) {
            val tzDigits = tz.drop(1).take(4)
            if (tzDigits.all { it.isDigit() }) {
                val v = tzDigits.substring(0, 2).toInt() * 60 +
                    tzDigits.substring(2, 4).toInt()
                if (tz[0] == '+') v else -v
            } else {
                null
            }
        } else {
            null
        }
        // 本地时间 = UTC + offset，故 UTC = 本地 - offset
        val offset = offsetMinutes ?: defaultOffsetMinutes
            ?: (TimeZone.getDefault().getOffset(ms) / 60_000)
        ms -= offset * 60_000L
        return ms
    }

    /** Howard Hinnant days-from-civil：公历日期 -> 1970-01-01 起天数。 */
    private fun daysFromCivil(y0: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) y0 - 1 else y0
        val era = if (y >= 0) y else y - 399
        val yoe = era / 400
        val yoeRem = era - yoe * 400
        val mp = if (month > 2) month - 3 else month + 9
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoeRem * 365 + yoeRem / 4 - yoeRem / 100 + doy
        return yoe * 146097L + doe - 719468L
    }

    /** 取 attrs 中 key="value"（大小写不敏感、词边界），手动扫描。 */
    private fun attr(attrs: String, key: String): String {
        var pos = 0
        while (pos < attrs.length) {
            val idx = attrs.indexOf(key, pos, ignoreCase = true)
            if (idx < 0) return ""
            val prev = attrs.getOrNull(idx - 1)
            if (prev != null && (prev.isLetterOrDigit() || prev == '_')) {
                pos = idx + key.length
                continue
            }
            var i = idx + key.length
            while (i < attrs.length && attrs[i].isWhitespace()) i++
            if (i >= attrs.length || attrs[i] != '=') {
                pos = idx + key.length
                continue
            }
            i++
            while (i < attrs.length && attrs[i].isWhitespace()) i++
            if (i >= attrs.length || attrs[i] != '"') {
                pos = idx + key.length
                continue
            }
            val endQuote = attrs.indexOf('"', i + 1)
            if (endQuote < 0) return ""
            return attrs.substring(i + 1, endQuote).trim()
        }
        return ""
    }

    private val cdataRegex =
        Regex("""<!\[CDATA\[(.*?)]]>""", RegexOption.DOT_MATCHES_ALL)
    private val tagRegex = Regex("""<[^>]+>""")

    fun decodeXml(raw: String): String {
        // 快速路径：无实体/标签/CDATA 的标题简介（绝大多数）原样返回
        if ('&' !in raw && '<' !in raw) return raw
        return raw
            .replace(cdataRegex) { it.groupValues[1] }
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
            .replace(tagRegex, "")
    }
}
