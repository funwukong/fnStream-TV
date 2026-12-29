package app.fnstream.mobile.core

import org.json.JSONArray
import org.json.JSONObject

data class Session(
    val base: String,
    val username: String,
    /** 原生模式为飞牛账号令牌，设备模式为 fnStream 设备令牌；均加密保存。 */
    val token: String,
    val mode: SessionMode = SessionMode.NATIVE,
    /** 设备模式绑定账号是否管理员（服务端配对响应 is_admin）。 */
    val isAdmin: Boolean = false,
    /** 设备模式本机设备名（配对时填写）。 */
    val deviceName: String = "",
)

data class Library(
    val guid: String,
    val title: String,
    val category: String,
    val poster: String,
)

data class MediaItem(
    val guid: String,
    val title: String,
    val type: String,
    val poster: String,
    val overview: String = "",
    val year: String = "",
    val score: String = "",
    val isFavorite: Boolean = false,
    val parentGuid: String = "",
    val parentTitle: String = "",
    val tvTitle: String = "",
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val ts: Double = 0.0,
    val duration: Double = 0.0,
    val ancestorName: String = "",
    val genres: List<String> = emptyList(),
    val numberOfEpisodes: Int = 0,
    val numberOfSeasons: Int = 0,
    val canPlay: Boolean = true,
    val posterCandidates: List<String> = emptyList(),
    val isAdult: Boolean = false,
    val rawPoster: String = "",
) {
    val displayTitle: String
        get() = title
            .removePrefix("【在线】")
            .substringBefore(" ·")
            .trim()
            .ifEmpty { title }

    val isDirectory: Boolean get() = type.equals("Directory", true)
    val isTv: Boolean get() = type.equals("TV", true)
    val isEpisode: Boolean get() = type.equals("Episode", true)
    val isSeason: Boolean get() = type.equals("Season", true)
}

data class LineChoice(
    val label: String,
    val bitrate: Long,
)

data class PlaySession(
    val itemGuid: String,
    val mediaGuid: String,
    val videoGuid: String,
    val title: String,
    val resumeSec: Double,
    val durationSec: Double,
    val streamUrl: String,
    val wrapper: String,
    val lines: List<LineChoice> = emptyList(),
)

/** 宽松解析：服务端字段形态多变（字符串/数字/数组），解析失败不整页崩。 */
object Parse {

    fun libraries(root: JSONObject, base: String, mode: SessionMode = SessionMode.NATIVE): List<Library> {
        val arr = dataArray(root)
        val out = mutableListOf<Library>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val guid = o.str("guid")
            if (guid.isEmpty()) continue
            val title = o.str("title").ifEmpty { o.str("name") }
            if (title.isEmpty()) continue
            out += Library(
                guid = guid,
                title = title,
                category = o.str("category"),
                poster = DevicePaths.resolve(base, firstPoster(o), mode),
            )
        }
        return out
    }

    fun items(root: JSONObject, base: String, mode: SessionMode = SessionMode.NATIVE): Pair<List<MediaItem>, Int> {
        val data = root.opt("data")
        val arr: JSONArray
        var total = -1
        when (data) {
            is JSONArray -> arr = data
            is JSONObject -> {
                arr = data.optJSONArray("list") ?: JSONArray()
                total = data.optInt("total", -1)
            }
            else -> arr = JSONArray()
        }
        val out = mutableListOf<MediaItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            item(o, base, mode)?.let { out += it }
        }
        if (total < 0) total = out.size
        return out to total
    }

    fun item(o: JSONObject, base: String, mode: SessionMode = SessionMode.NATIVE): MediaItem? {
        val guid = o.str("guid")
        if (guid.isEmpty()) return null
        val title = o.str("title").ifEmpty { o.str("name") }
        val year = o.str("release_date").take(4)
            .ifEmpty { o.str("air_date").take(4) }
            .ifEmpty { o.str("year") }
        val scoreRaw = o.str("vote_average")
        val score = scoreRaw.toDoubleOrNull()
            ?.takeIf { it > 0 }
            ?.let { String.format("%.1f", it) }
            .orEmpty()
        return MediaItem(
            guid = guid,
            title = title,
            type = o.str("type"),
            poster = DevicePaths.resolve(base, firstPoster(o), mode),
            overview = o.str("overview"),
            year = if (year.all { it.isDigit() }) year else "",
            score = score,
            isFavorite = o.optInt("is_favorite", 0) == 1 ||
                o.optBoolean("is_favorite", false),
            parentGuid = o.str("parent_guid"),
            parentTitle = o.str("parent_title"),
            tvTitle = o.str("tv_title"),
            seasonNumber = o.optInt("season_number", 0),
            episodeNumber = o.optInt("episode_number", 0),
            ts = o.optDouble("ts", 0.0),
            duration = o.optDouble("duration", 0.0),
            ancestorName = o.str("ancestor_name"),
            genres = stringList(o.optJSONArray("genres")),
            numberOfEpisodes = o.optInt("number_of_episodes", 0),
            numberOfSeasons = o.optInt("number_of_seasons", 0),
            canPlay = !o.has("can_play") || o.isNull("can_play") || o.optInt("can_play", 1) != 0,
            isAdult = o.optBoolean("adult", false) ||
                o.optBoolean("is_adult", false) ||
                o.optInt("adult", 0) == 1 || o.optInt("is_adult", 0) == 1 ||
                listOf(o.str("category"), o.str("ancestor_name"),
                    o.str("type_name")).any {
                    it.contains("成人") || it.contains("福利") ||
                        it.contains("adult", true) || it.contains("18+")
                },
            rawPoster = listOf("poster","posters","backdrops","vod_pic","pic","cover")
                .mapNotNull { k -> o.opt(k)?.takeIf { it != JSONObject.NULL }?.let { "$k=${it.toString().take(90)}" } }
                .joinToString(" | "),
            posterCandidates = PosterMatch.orderedCandidates(
                allPosters(o).map { DevicePaths.resolve(base, it, mode) },
                ServerUrl.hostOf(base),
            ),
        )
    }

    fun detail(root: JSONObject, base: String, mode: SessionMode = SessionMode.NATIVE): MediaItem? {
        val data = root.optJSONObject("data") ?: return null
        return item(data, base, mode)
    }

    fun lines(root: JSONObject): List<LineChoice> {
        val data = root.optJSONObject("data") ?: return emptyList()
        val arr = data.optJSONArray("qualities") ?: return emptyList()
        val out = mutableListOf<LineChoice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = o.str("resolution").ifEmpty { o.str("label") }
            val bitrate = o.optLong("bitrate", 0)
            if (label.isNotEmpty()) out += LineChoice(label, bitrate)
        }
        return out
    }

    private fun dataArray(root: JSONObject): JSONArray {
        val data = root.opt("data")
        return when (data) {
            is JSONArray -> data
            is JSONObject -> data.optJSONArray("list") ?: JSONArray()
            else -> JSONArray()
        }
    }

    /** 接口多字段海报候选：竖图优先，横图兜底；嵌套对象/数组递归找图键
     *  （官方本地条目 poster 可能是对象、logos 数组、images 字典）。 */
    private fun allPosters(o: JSONObject): List<String> {
        val out = mutableListOf<String>()
        fun add(v: String) { if (v.isNotBlank() && v !in out) out += v }
        fun walk(v: Any?, depth: Int) {
            if (depth > 3) return
            when (v) {
                is String -> add(v)
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), depth + 1)
                is JSONObject -> {
                    for (k in listOf("url", "path", "src", "href")) {
                        val str = v.str(k); if (str.isNotBlank()) add(str)
                    }
                    val keys = v.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val lk = k.lowercase()
                        if (listOf("poster", "cover", "thumb", "image", "pic", "logo", "backdrop", "still")
                                .any { lk.contains(it) }) walk(v.opt(k), depth + 1)
                    }
                }
            }
        }
        for (key in listOf(
            "poster", "posters", "vod_pic", "pic", "cover", "image", "images",
            "thumb", "thumbnail", "primary_image", "still_path", "logos",
            "tv_poster", "parent_poster", "backdrop", "backdrops",
        )) walk(o.opt(key), 0)
        return out.filter { it.startsWith("http") || it.startsWith("/") || it.startsWith("v/") }
    }

    private fun firstPoster(o: JSONObject): String = allPosters(o).firstOrNull().orEmpty()

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            when (v) {
                is String -> if (v.isNotBlank()) out += v
                is JSONObject -> {
                    val name = v.str("name")
                    if (name.isNotBlank()) out += name
                }
            }
        }
        return out
    }

    fun JSONObject.str(key: String): String {
        val v = opt(key) ?: return ""
        if (v == JSONObject.NULL) return ""
        val s = v.toString().trim()
        return if (s == "null") "" else s
    }
}
