package app.fnstream.mobile.core

import org.json.JSONArray
import org.json.JSONObject

enum class DirectSubKind { LIVE, VOD }

/**
 * 设置「直接订阅」一条：直播 m3u/txt 或点播订阅链接。
 * 地址可能带令牌，只存本机；日志/诊断/清单只记条数与状态，不记原文。
 */
data class DirectSub(
    val id: String,
    val name: String,
    val url: String,
    val kind: DirectSubKind,
    val enabled: Boolean = true,
)

object DirectSubCodec {
    fun encode(subs: List<DirectSub>): String {
        val arr = JSONArray()
        subs.forEach { sub ->
            arr.put(
                JSONObject()
                    .put("id", sub.id)
                    .put("name", sub.name)
                    .put("url", sub.url)
                    .put("kind", sub.kind.name.lowercase())
                    .put("enabled", sub.enabled)
            )
        }
        return arr.toString()
    }

    fun decode(json: String): List<DirectSub> {
        val arr = try {
            JSONArray(json)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<DirectSub>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").trim()
            if (url.isEmpty()) continue
            out += DirectSub(
                id = o.optString("id").ifEmpty { "sub-$i" },
                name = o.optString("name").ifEmpty { "订阅${i + 1}" },
                url = url,
                kind = if (o.optString("kind").equals("vod", true)) {
                    DirectSubKind.VOD
                } else {
                    DirectSubKind.LIVE
                },
                enabled = o.optBoolean("enabled", true),
            )
        }
        return out
    }

    /** 启用的直播订阅合并频道：按名称+地址去重保序（启停影响合并列表）。 */
    fun mergeLiveChannels(
        perSub: List<Pair<DirectSub, List<IptvChannel>>>,
    ): List<IptvChannel> {
        val seen = HashSet<String>()
        val out = mutableListOf<IptvChannel>()
        perSub.filter { it.first.enabled && it.first.kind == DirectSubKind.LIVE }
            .forEach { (_, channels) ->
                channels.forEach { ch ->
                    if (seen.add(ch.name + "\n" + ch.url)) out += ch
                }
            }
        return borrowChannelLogos(out)
    }
}

/**
 * 点播订阅测试拉取的条目计数（纯逻辑，可单测）：识别常见形态
 * （JSON 数组 / data|list|sites 数组 / m3u / txt 行），只数条目不入库。
 * 客户端无服务端导入接口，点播订阅保存+探活后明示待服务端导入。
 */
object VodSubProbe {
    data class Result(val count: Int, val format: String)

    fun countEntries(text: String): Result {
        val clean = text.removePrefix("\uFEFF").trim()
        if (clean.isEmpty()) return Result(0, "空内容")
        // m3u / txt 直播形态也能数（用户可能把直播订阅填成点播）
        val channels = IptvParser.parse(clean)
        if (channels.isNotEmpty() &&
            (clean.contains("#EXTINF", true) || clean.contains("#genre#", true))
        ) {
            return Result(channels.size, "m3u/txt 频道表")
        }
        if (clean.startsWith("[") || clean.startsWith("{")) {
            runCatching {
                if (clean.startsWith("[")) {
                    return Result(JSONArray(clean).length(), "JSON 数组")
                }
                val obj = JSONObject(clean)
                for (key in listOf(
                    "data", "list", "sites", "items", "plugins",
                    "sources", "channels", "result",
                )) {
                    val v = obj.opt(key)
                    if (v is JSONArray) return Result(v.length(), "JSON.$key 数组")
                    if (v is JSONObject) {
                        for (inner in listOf("list", "items", "sites")) {
                            val arr = v.optJSONArray(inner)
                            if (arr != null) {
                                return Result(arr.length(), "JSON.$key.$inner 数组")
                            }
                        }
                    }
                }
                // TVBox 配置类：sites/lives/parses 任一计数
                val lives = obj.optJSONArray("lives")?.length() ?: 0
                if (lives > 0) return Result(lives, "JSON.lives 数组")
                return Result(obj.length(), "JSON 对象（字段数）")
            }
        }
        val lines = clean.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .count { it.contains("http://", true) || it.contains("https://", true) }
        return if (lines > 0) {
            Result(lines, "文本链接行")
        } else {
            Result(0, "无法识别的格式")
        }
    }
}
