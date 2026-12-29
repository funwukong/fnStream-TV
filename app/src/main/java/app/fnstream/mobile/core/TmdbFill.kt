package app.fnstream.mobile.core

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class TmdbMeta(
    val poster: String = "",
    val backdrop: String = "",
    val overview: String = "",
    val score: String = "",
    val confidence: Double = 0.0,
    val tmdbId: Int = 0,
    val cast: List<String> = emptyList(),
)

/**
 * TMDB 元数据补全（池田拍板）：海报候选全失败/无候选时，经服务端
 * 设备鉴权接口按片名+年份匹配。TMDB Key 只在服务端，安卓不保存、
 * 不直连 TMDB 搜索；成人条目不补全。结果本地持久缓存，失败负缓存
 * 本进程内防海报墙连发。诊断只记计数与 reason，不记片名外泄细节。
 */
object TmdbFill {
    @Volatile
    var handler: (suspend (MediaItem) -> TmdbMeta?)? = null
    @Volatile var keyProvider: (() -> String)? = null

    // 批次A第6项：正/负缓存各上限 1000，长浏览内存可控
    private val cache = TimedCache<String, TmdbMeta>(maxEntries = 1000)
    private val negative = TimedCache<String, Boolean>(maxEntries = 1000)
    private val inflight = ConcurrentHashMap<String, Boolean>()
    @Volatile private var prefs: android.content.SharedPreferences? = null

    var okCount = 0; private set
    var failCount = 0; private set
    var skipCount = 0; private set
    @Volatile var lastReason: String = ""; private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("tmdb_fill", Context.MODE_PRIVATE)
        prefs = p
        // 持久层只载入最近 1000 条，超出部分从 prefs 清掉防无限增长
        val entries = p.all.entries.toList()
        if (entries.size > 1000) {
            val drop = entries.drop(1000).map { it.key }
            p.edit().apply { drop.forEach { remove(it) } }.apply()
        }
        for ((k, v) in entries.take(1000)) {
            val s = v as? String ?: continue
            runCatching {
                val o = JSONObject(s)
                cache.put(k, TmdbMeta(
                    o.optString("poster"), o.optString("backdrop"),
                    o.optString("overview"), o.optString("score"),
                    o.optDouble("confidence", 0.0), o.optInt("tmdb_id", 0),
                    o.optJSONArray("cast")?.let { a ->
                        List(a.length()) { a.optString(it) }
                    } ?: emptyList(),
                ))
            }
        }
    }

    fun keyOf(item: MediaItem): String =
        item.displayTitle.lowercase() + "|" + item.year + "|" +
            if (item.isTv || item.numberOfSeasons > 0) "tv" else "movie"

    fun cached(item: MediaItem): TmdbMeta? = cache.get(keyOf(item))

    suspend fun fill(item: MediaItem): TmdbMeta? {
        if (item.isAdult) {
            skipCount++; lastReason = "adult_skip"
            Diag.log("tmdb", "成人条目跳过补全 skip=$skipCount")
            return null
        }
        val key = keyOf(item)
        cache.get(key)?.let { return it }
        if (negative.contains(key)) return null
        val h = handler ?: run {
            lastReason = "no_handler"; return null
        }
        if (inflight.putIfAbsent(key, true) != null) return null
        try {
            var meta = h(item)
            // 演职员补全：有 TMDB id 且本机有 Key 时拉 credits
            if (meta != null && meta.tmdbId > 0 && meta.cast.isEmpty()) {
                val k = keyProvider?.invoke().orEmpty()
                if (k.isNotEmpty()) {
                    val kind = if (item.isTv || item.numberOfSeasons > 0) "tv" else "movie"
                    val cast = runCatching {
                        TmdbDirect.credits(k, kind, meta.tmdbId)
                    }.getOrDefault(emptyList())
                    if (cast.isNotEmpty()) meta = meta.copy(cast = cast)
                }
            }
            if (meta != null && meta.poster.isNotEmpty()) {
                cache.put(key, meta)
                okCount++
                Diag.log("tmdb", "补全命中 ok=$okCount conf=${meta.confidence}")
                prefs?.edit()?.putString(key, JSONObject()
                    .put("poster", meta.poster)
                    .put("backdrop", meta.backdrop)
                    .put("overview", meta.overview)
                    .put("score", meta.score)
                    .put("confidence", meta.confidence)
                    .put("tmdb_id", meta.tmdbId)
                    .put("cast", org.json.JSONArray(meta.cast))
                    .toString())?.apply()
                return meta
            }
            negative.put(key, true)
            failCount++
            Diag.log("tmdb", "补全未命中 fail=$failCount reason=$lastReason")
            return null
        } catch (e: Exception) {
            negative.put(key, true)
            failCount++
            lastReason = "error"
            Diag.log("tmdb", "补全失败 fail=$failCount err=${e.message.orEmpty().take(80)}")
            return null
        } finally {
            inflight.remove(key)
        }
    }

    fun forget(item: MediaItem) { negative.remove(keyOf(item)) }

    fun noteReason(reason: String) { lastReason = reason }

    fun diagLine(): String =
        "tmdb ok=$okCount fail=$failCount skip=$skipCount reason=$lastReason cache=${cache.size()}"
}

/**
 * 安卓直连 TMDB（池田改定主路径）：Key 由用户在 app 设置里填、
 * Keystore 加密保存，不预填、不硬编码、不进日志。按片名+年份+
 * 类型搜索，标题归一+年份差置信度防错图，成人不补（上层拦）。
 */
object TmdbDirect {
    private fun norm(s: String): String =
        s.lowercase().replace(Regex("[\\s\\-_:：·.,，。!！?？'\"“”‘’()（）\\[\\]【】]+"), "")

    fun confidence(query: String, title: String, original: String,
                   year: String, releaseDate: String): Double {
        val q = norm(query)
        var best = 0.0
        for (c in listOf(title, original)) {
            val n = norm(c)
            if (q.isEmpty() || n.isEmpty()) continue
            var s = when {
                q == n -> 1.0
                q in n || n in q -> 0.85
                else -> {
                    val common = q.toSet().intersect(n.toSet()).size
                    common.toDouble() / maxOf(q.toSet().size, n.toSet().size)
                }
            }
            if (year.length == 4 && releaseDate.length >= 4) {
                val diff = kotlin.math.abs(
                    year.toInt() - (releaseDate.take(4).toIntOrNull() ?: year.toInt()))
                if (diff > 1 && s < 1.0) s = 0.0 else s -= 0.15 * diff
            }
            best = maxOf(best, s)
        }
        return best
    }

    fun parseResults(json: String, item: MediaItem): TmdbMeta? {
        val arr = JSONObject(json).optJSONArray("results") ?: return null
        var best: TmdbMeta? = null
        var bestScore = 0.0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val conf = confidence(
                item.displayTitle,
                o.optString("title").ifEmpty { o.optString("name") },
                o.optString("original_title").ifEmpty { o.optString("original_name") },
                item.year,
                o.optString("release_date").ifEmpty { o.optString("first_air_date") },
            )
            if (conf < 0.55 || conf <= bestScore) continue
            val posterPath = o.optString("poster_path")
            if (posterPath.isEmpty()) continue
            val vote = o.optDouble("vote_average", 0.0)
            bestScore = conf
            best = TmdbMeta(
                poster = "https://image.tmdb.org/t/p/w780$posterPath",
                backdrop = o.optString("backdrop_path").let {
                    if (it.isEmpty()) "" else "https://image.tmdb.org/t/p/w1280$it"
                },
                overview = o.optString("overview"),
                score = if (vote > 0) String.format("%.1f", vote) else "",
                confidence = conf,
                tmdbId = o.optInt("id", 0),
            )
        }
        return best
    }

    private fun get(url: String, key: String): Pair<Int, String> {
        val conn = java.net.URL(url).openConnection()
            as java.net.HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        // TMDB v3 Key 走 api_key 参数，v4 读访问令牌走 Bearer；
        // 按形态自动选：含点号的长令牌按 Bearer。
        if (key.count { it == '.' } >= 2) {
            conn.setRequestProperty("Authorization", "Bearer $key")
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to text
    }

    private fun keyParam(key: String): String =
        if (key.count { it == '.' } >= 2) ""
        else "&api_key=" + java.net.URLEncoder.encode(key, "UTF-8")

    suspend fun search(key: String, item: MediaItem): TmdbMeta? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val kind = if (item.isTv || item.numberOfSeasons > 0) "tv" else "movie"
            val q = java.net.URLEncoder.encode(item.displayTitle, "UTF-8")
            val yearParam = if (item.year.length == 4) {
                if (kind == "tv") "&first_air_date_year=${item.year}"
                else "&year=${item.year}"
            } else ""
            val url = "https://api.themoviedb.org/3/search/$kind" +
                "?query=$q&language=zh-CN&page=1&include_adult=false" +
                yearParam + keyParam(key)
            val (code, text) = get(url, key)
            if (code !in 200..299) {
                TmdbFill.noteReason("tmdb_http_$code")
                Diag.log("tmdb", "直连搜索失败 http=$code")
                return@withContext null
            }
            parseResults(text, item).also {
                if (it == null) TmdbFill.noteReason("no_match")
            }
        }

    suspend fun test(key: String): String =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val (code, _) = get(
                    "https://api.themoviedb.org/3/configuration?x=1" +
                        keyParam(key), key)
                when (code) {
                    in 200..299 -> "连接成功，Key 可用"
                    401, 403 -> "Key 无效（HTTP $code），请核对后重填"
                    else -> "TMDB 返回 HTTP $code"
                }
            } catch (e: Exception) {
                "连接失败：${e.message.orEmpty().take(80)}"
            }
        }

    suspend fun credits(key: String, kind: String, tmdbId: Int): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (tmdbId <= 0) return@withContext emptyList()
            val (code, text) = get(
                "https://api.themoviedb.org/3/$kind/$tmdbId/credits?language=zh-CN" +
                    keyParam(key), key)
            if (code !in 200..299) return@withContext emptyList()
            val cast = JSONObject(text).optJSONArray("cast")
                ?: return@withContext emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until minOf(cast.length(), 12)) {
                val o = cast.optJSONObject(i) ?: continue
                val name = o.optString("name")
                val ch = o.optString("character")
                if (name.isNotEmpty()) {
                    out += if (ch.isNotEmpty()) "$name 饰 $ch" else name
                }
            }
            out
        }

    suspend fun trending(key: String): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val (code, text) = get(
                "https://api.themoviedb.org/3/trending/all/week?language=zh-CN" +
                    keyParam(key), key)
            if (code !in 200..299) return@withContext emptyList()
            val arr = JSONObject(text).optJSONArray("results")
                ?: return@withContext emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until minOf(arr.length(), 12)) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("title").ifEmpty { o.optString("name") }
                if (t.isNotEmpty() && t !in out) out += t
            }
            out
        }
}

