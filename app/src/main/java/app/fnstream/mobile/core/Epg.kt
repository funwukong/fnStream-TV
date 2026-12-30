package app.fnstream.mobile.core

import java.util.Calendar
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
    fun logoFor(tvgId: String, tvgName: String, name: String): String {
        iconById[tvgId]?.let { return it }
        iconById.entries.firstOrNull {
            it.key.equals(tvgId, true)
        }?.let { return it.value }
        for (n in listOf(name, tvgName)) {
            if (n.isEmpty()) continue
            nameToId[n]?.let { id -> iconById[id]?.let { return it } }
            val k = ChannelNameNormalizer.key(n)
            nameToId.entries.firstOrNull {
                ChannelNameNormalizer.key(it.key) == k
            }?.let { e -> iconById[e.value]?.let { return it } }
            iconById.entries.firstOrNull {
                ChannelNameNormalizer.key(it.key) == k
            }?.let { return it.value }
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
        nameToId.entries.firstOrNull {
            ChannelNameNormalizer.key(it.key) == k
        }?.let { e -> byChannelId[e.value]?.let { return it } }
        return byChannelId[channelName].orEmpty()
    }
}

/**
 * XMLTV 解析（纯逻辑可单测）：programme 的 start/stop/channel +
 * title/desc，channel 的 display-name 映射。正则扫描并限量，
 * 大文件不建 DOM。时间格式 yyyyMMddHHmmss [±HHMM]。
 */
object EpgParser {
    private const val MAX_PROGRAMS = 60_000

    private val programmeRegex = Regex(
        """<programme\b([^>]*)>(.*?)</programme>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val channelRegex = Regex(
        """<channel\b([^>]*)>(.*?)</channel>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val titleRegex = Regex(
        """<title\b[^>]*>(.*?)</title>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val descRegex = Regex(
        """<desc\b[^>]*>(.*?)</desc>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val displayNameRegex = Regex(
        """<display-name\b[^>]*>(.*?)</display-name>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    fun parse(xml: String, baseUrl: String = ""): EpgData {
        val nameToId = mutableMapOf<String, String>()
        val iconById = mutableMapOf<String, String>()
        val iconRegex = Regex(
            "<icon\\b[^>]*\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE,
        )
        for (match in channelRegex.findAll(xml)) {
            val id = attr(match.groupValues[1], "id")
            if (id.isEmpty()) continue
            iconRegex.find(match.groupValues[2])?.let { im ->
                val logo = cleanLogoUrl(
                    decodeXml(im.groupValues[1]), baseUrl,
                )
                if (logo.isNotEmpty()) iconById.putIfAbsent(id, logo)
            }
            for (nameMatch in displayNameRegex.findAll(match.groupValues[2])) {
                val name = decodeXml(nameMatch.groupValues[1]).trim()
                if (name.isNotEmpty()) nameToId.putIfAbsent(name, id)
            }
        }
        val byId = mutableMapOf<String, MutableList<EpgProgram>>()
        var count = 0
        for (match in programmeRegex.findAll(xml)) {
            if (count >= MAX_PROGRAMS) break
            val attrs = match.groupValues[1]
            val channelId = attr(attrs, "channel")
            val start = parseXmltvTime(attr(attrs, "start"))
            val stop = parseXmltvTime(attr(attrs, "stop"))
            if (channelId.isEmpty() || start <= 0 || stop <= start) continue
            val body = match.groupValues[2]
            val title = titleRegex.find(body)
                ?.let { decodeXml(it.groupValues[1]).trim() }
                .orEmpty()
            if (title.isEmpty()) continue
            val desc = descRegex.find(body)
                ?.let { decodeXml(it.groupValues[1]).trim() }
                .orEmpty()
            byId.getOrPut(channelId) { mutableListOf() } += EpgProgram(
                channelId = channelId,
                title = title,
                startMs = start,
                stopMs = stop,
                desc = desc,
            )
            count++
        }
        return EpgData(
            byChannelId = byId.mapValues { (_, list) ->
                list.sortedBy { it.startMs }
            },
            nameToId = nameToId,
            iconById = iconById,
        )
    }

    /** 当前节目 + 后续节目（按时间）。 */
    fun currentAndUpcoming(
        programs: List<EpgProgram>,
        nowMs: Long,
        upcomingLimit: Int = 6,
    ): Pair<EpgProgram?, List<EpgProgram>> {
        val current = programs.firstOrNull {
            nowMs in it.startMs until it.stopMs
        }
        val upcoming = programs
            .filter { it.startMs > nowMs }
            .sortedBy { it.startMs }
            .take(upcomingLimit)
        return current to upcoming
    }

    /** XMLTV 时间转 epoch ms；无时区按 UTC 处理（源站通常带时区）。 */
    fun parseXmltvTime(raw: String): Long {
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
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(year, month - 1, day, hour, minute, second)
        var ms = cal.timeInMillis
        // 时区偏移 ±HHMM：本地时间 = UTC + offset，故 UTC = 本地 - offset
        val tz = text.drop(14).trim()
        if (tz.length >= 5 && (tz[0] == '+' || tz[0] == '-')) {
            val tzDigits = tz.drop(1).take(4)
            if (tzDigits.all { it.isDigit() }) {
                val offsetMs = (tzDigits.substring(0, 2).toInt() * 60 +
                    tzDigits.substring(2, 4).toInt()) * 60_000L
                ms += if (tz[0] == '+') -offsetMs else offsetMs
            }
        }
        return ms
    }

    private fun attr(attrs: String, key: String): String {
        val regex = Regex(
            """\b${Regex.escape(key)}\s*=\s*"([^"]*)"""",
            RegexOption.IGNORE_CASE,
        )
        return regex.find(attrs)?.groupValues?.get(1)?.trim().orEmpty()
    }

    fun decodeXml(raw: String): String = raw
        .replace(Regex("""<!\[CDATA\[(.*?)]]>""", RegexOption.DOT_MATCHES_ALL)) {
            it.groupValues[1]
        }
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
        .replace(Regex("""<[^>]+>"""), "")
}
