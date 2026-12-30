package app.fnstream.mobile.core

import java.net.URI
import java.text.Normalizer

/** 1.0.6 台名归一：EPG/台标匹配共用，CCTV5 与 CCTV5+ 严格分开。 */
object ChannelNameNormalizer {
    private val trad = mapOf(
        '衛' to '卫', '臺' to '台', '綜' to '综', '藝' to '艺',
        '國' to '国', '廣' to '广', '東' to '东', '鳳' to '凤',
        '資' to '资', '訊' to '讯', '財' to '财', '經' to '经',
        '體' to '体', '視' to '视', '樂' to '乐', '劇' to '剧',
    )

    fun key(raw: String): String {
        var s = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase()
        s = s.map { trad[it] ?: it }.joinToString("")
        s = s.replace("中央电视台", "cctv")
            .replace("央视", "cctv")
            .replace("中央", "cctv")
        val m = Regex("""cctv\s*-?\s*(\d+)\s*(\+)?""").find(s)
        if (m != null) {
            return "cctv" + m.groupValues[1] + m.groupValues[2]
        }
        s = s.replace(Regex("""[\[\(（【].*?[\]\)）】]"""), "")
        s = s.replace(Regex("""[\s\-_|·・:：/\\]"""), "")
        s = s.removeSuffix("高清").removeSuffix("hd")
            .removeSuffix("4k").removeSuffix("频道")
        return s
    }

    /** 字标：清洗后前 4 字，永不空白。 */
    fun wordmark(raw: String): String {
        val clean = raw.replace(Regex("""[\[\(（【].*"""), "").trim()
        return clean.take(4).ifEmpty { "电视" }
    }
}

/** 台标地址清洗：实体/占位/相对地址/协议相对，只留 http(s) 非 SVG。 */
fun cleanLogoUrl(raw: String, baseUrl: String = ""): String {
    var s = raw.trim().trim('"', '\'')
        .replace("&amp;", "&").replace("&#38;", "&")
    if (s.isEmpty() || s.equals("n/a", true) ||
        s.equals("null", true) || s == "-" ||
        s.endsWith(".svg", true) || s.endsWith(".ico", true)
    ) {
        return ""
    }
    if (s.startsWith("//")) s = "https:$s"
    if (!s.startsWith("http://", true) &&
        !s.startsWith("https://", true)
    ) {
        if (baseUrl.isEmpty()) return ""
        s = runCatching { URI(baseUrl).resolve(s).toString() }
            .getOrDefault("")
    }
    return if (s.startsWith("http://", true) ||
        s.startsWith("https://", true)
    ) {
        s
    } else {
        ""
    }
}

/** 同台互借台标/tvgId/EPG：缺字段从同 tvgId/归一台名兄弟线路补。 */
fun borrowChannelLogos(channels: List<IptvChannel>): List<IptvChannel> {
    val byId = channels
        .filter { it.tvgId.isNotEmpty() && it.logo.isNotEmpty() }
        .associateBy { it.tvgId.lowercase() }
    val byName = channels.filter { it.logo.isNotEmpty() }
        .associateBy { ChannelNameNormalizer.key(it.name) }
    val epgByName = channels.filter { it.epgUrl.isNotEmpty() }
        .associateBy { ChannelNameNormalizer.key(it.name) }
    return channels.map { ch ->
        val donor = byId[ch.tvgId.lowercase()]
            ?: byName[ChannelNameNormalizer.key(ch.name)]
            ?: byName[ChannelNameNormalizer.key(ch.tvgName)]
        ch.copy(
            logo = ch.logo.ifEmpty { donor?.logo.orEmpty() },
            tvgId = ch.tvgId.ifEmpty { donor?.tvgId.orEmpty() },
            epgUrl = ch.epgUrl.ifEmpty {
                donor?.epgUrl ?: epgByName[
                    ChannelNameNormalizer.key(ch.name)
                ]?.epgUrl.orEmpty()
            },
        )
    }
}
