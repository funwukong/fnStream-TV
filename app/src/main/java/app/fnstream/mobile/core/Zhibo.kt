package app.fnstream.mobile.core

import org.json.JSONObject

/** 直播来源组织方式：合并=同台线路合并去重一表；互切=两来源分组切换。 */
enum class LiveSourceMode { MERGE, SWITCH }

/**
 * fpk 电视直播偏好（设置勾选单独库）：
 * enabled=是否把飞流直播作为单独库接入；mode=与 app 订阅合并/互切；
 * hiddenCategories=服务端动态分类中被隐藏的分类名（持久化）。
 */
data class ZhiboPrefs(
    val enabled: Boolean = true,
    val mode: LiveSourceMode = LiveSourceMode.MERGE,
    val hiddenCategories: Set<String> = emptySet(),
)

/** fpk 直播拉取结果：频道（每线一条）+ 动态分类（名→频道数）+ 测活摘要。 */
data class ZhiboResult(
    val channels: List<IptvChannel>,
    val categories: List<Pair<String, Int>>,
    val probeText: String,
    val version: Long = 0,
)

/**
 * fpk 电视直播接口解析（纯逻辑，可单测）：
 * GET /v/api/ext/device/zhibo/channels，响应 data.channels[]，
 * 每频道 lines[] 多条活线（测活延迟排序靠前），扁平化为
 * 每线一条 IptvChannel，同名多条即左右切线。分类以服务端
 * category（管理台勾选的动态分类）为准，group 仅在 category
 * 缺失时兜底——旧版 group 优先会把管理台已隐藏/改类的频道
 * 按订阅原始分组全量显示。广告分类/频道名直接过滤不入表。
 * 台标走 cleanLogoUrl 清洗，ua/referer 随线带给播放器。
 */
object ZhiboParser {
    fun parse(jsonText: String): ZhiboResult {
        val root = try {
            JSONObject(jsonText)
        } catch (_: Exception) {
            return ZhiboResult(emptyList(), emptyList(), "响应不是 JSON")
        }
        return parseObject(root)
    }

    fun parseObject(root: JSONObject): ZhiboResult {
        val data = root.optJSONObject("data") ?: root
        val arr = data.optJSONArray("channels")
            ?: return ZhiboResult(emptyList(), emptyList(), "无频道数据")
        val out = mutableListOf<IptvChannel>()
        val catCount = linkedMapOf<String, Int>()
        for (i in 0 until arr.length()) {
            val ch = arr.optJSONObject(i) ?: continue
            val name = ch.optString("name").trim()
            if (name.isEmpty()) continue
            val category = ch.optString("category").trim()
            val rawGroup = ch.optString("group").trim()
            if (LiveAdFilter.isAd(name, category) ||
                LiveAdFilter.isAd(name, rawGroup)
            ) {
                continue
            }
            val group = category.ifEmpty { rawGroup }
                .ifEmpty { "未分组" }
            val logo = cleanLogoUrl(ch.optString("logo"))
            val lines = ch.optJSONArray("lines") ?: continue
            var added = 0
            for (j in 0 until lines.length()) {
                val line = lines.optJSONObject(j) ?: continue
                val url = line.optString("url").trim()
                if (!url.startsWith("http://", true) &&
                    !url.startsWith("https://", true)
                ) {
                    continue
                }
                // fpk 逐线头：headers 对象/origin 字段若有随线带上
                val lineHeaders = LinkedHashMap<String, String>()
                line.optJSONObject("headers")?.let { obj ->
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k).trim()
                        if (v.isNotEmpty()) lineHeaders[k] = v
                    }
                }
                val origin = line.optString("origin").trim()
                if (origin.isNotEmpty()) lineHeaders["Origin"] = origin
                val cleanHeaders = LineHeaders.sanitize(lineHeaders)
                out += IptvChannel(
                    name = name,
                    url = url,
                    group = group,
                    logo = logo,
                    tvgId = ch.optString("id"),
                    source = "fpk",
                    ua = line.optString("ua").trim()
                        .ifEmpty { cleanHeaders["User-Agent"].orEmpty() },
                    referer = line.optString("referer").trim()
                        .ifEmpty { cleanHeaders["Referer"].orEmpty() },
                    headers = cleanHeaders,
                    format = LineHeaders.normalizeFormat(
                        line.optString("format").trim()
                    ),
                    epgNow = ch.optString("epg_now").trim(),
                    epgNext = ch.optString("epg_next").trim(),
                )
                added++
            }
            if (added > 0) catCount[group] = (catCount[group] ?: 0) + 1
        }
        val probe = data.optJSONObject("probe")
        val probeText = if (probe == null) {
            ""
        } else {
            val enabled = probe.optBoolean("enabled", false)
            val lastAt = probe.optLong("last_at", 0)
            when {
                !enabled -> "NAS 测活未开启，线路未验活"
                lastAt == 0L -> "NAS 首轮测活未完成，线路未验活"
                probe.optBoolean("circuit_breaker", false) ->
                    "NAS 测活熔断，保留上一轮活线" +
                        "（活 ${probe.optInt("alive")}/${probe.optInt("total")}）"
                else -> "NAS 测活只出活线" +
                    "（活 ${probe.optInt("alive")}/${probe.optInt("total")}）"
            }
        }
        return ZhiboResult(
            channels = borrowChannelLogos(out),
            categories = catCount.entries.map { it.key to it.value },
            probeText = probeText,
            version = data.optLong("version", 0),
        )
    }
}

/**
 * 两来源组织（纯逻辑，可单测）：
 * - 先按隐藏分类过滤 fpk 频道（分类动态、勾选隐藏持久化）；
 * - MERGE：fpk 活线在前，订阅同台（归一台名）线路紧跟其后
 *   合并成同一台多线，地址去重；订阅独有台追加在后；
 * - SWITCH：不混排，调用方按 source 分组切换显示，
 *   上下换台只在当前来源列表内循环。
 */
object LiveSourceMerger {
    fun filterHidden(
        fpk: List<IptvChannel>,
        hiddenCategories: Set<String>,
    ): List<IptvChannel> =
        if (hiddenCategories.isEmpty()) {
            fpk
        } else {
            fpk.filter { it.group !in hiddenCategories }
        }

    fun merge(
        fpk: List<IptvChannel>,
        sub: List<IptvChannel>,
    ): List<IptvChannel> {
        // O(n) 合并（旧写法每插入一条全表扫首条+全表更新组末尾+
        // 列表中间插入，5k+5k 线桌面实测 3.3 秒，是直播冻结主源）。
        // 语义不变：fpk 保序去重；订阅同台线按序插到 fpk 同台
        // 最后一线之后（台名/分组以 fpk 首条为准）；订阅独有台
        // 按原序追加尾部。
        val seenUrl = HashSet<String>()
        val fpkOut = mutableListOf<IptvChannel>()
        val firstByKey = HashMap<String, IptvChannel>()
        val lastIndexByKey = HashMap<String, Int>()
        val keyCache = HashMap<String, String>()
        fun keyOf(name: String): String =
            keyCache.getOrPut(name) { ChannelNameNormalizer.key(name) }
        for (ch in fpk) {
            if (!seenUrl.add(ch.url)) continue
            val key = keyOf(ch.name)
            firstByKey.putIfAbsent(key, ch)
            lastIndexByKey[key] = fpkOut.size
            fpkOut += ch
        }
        val insertsByKey = HashMap<String, MutableList<IptvChannel>>()
        val tail = mutableListOf<IptvChannel>()
        for (ch in sub) {
            if (!seenUrl.add(ch.url)) continue
            val key = keyOf(ch.name)
            val first = firstByKey[key]
            if (first == null) {
                tail += ch
            } else {
                insertsByKey.getOrPut(key) { mutableListOf() } += ch.copy(
                    name = first.name,
                    group = first.group,
                    logo = ch.logo.ifEmpty { first.logo },
                )
            }
        }
        val out = ArrayList<IptvChannel>(fpkOut.size + sub.size)
        for ((index, ch) in fpkOut.withIndex()) {
            out += ch
            val key = keyOf(ch.name)
            if (lastIndexByKey[key] == index) {
                insertsByKey[key]?.let { out.addAll(it) }
            }
        }
        // 订阅独有台按原序追加，同名相邻保左右切线
        val tailSeen = HashSet<String>()
        for (ch in tail) {
            if (tailSeen.add(ch.name + "\n" + ch.url)) out += ch
        }
        return borrowChannelLogos(out)
    }

    /** 互切模式按来源切分（保持各自原序）。 */
    fun splitBySource(
        channels: List<IptvChannel>,
    ): Pair<List<IptvChannel>, List<IptvChannel>> =
        channels.filter { it.source == "fpk" } to
            channels.filter { it.source != "fpk" }
}

/**
 * fpk 直播刷新策略（纯逻辑，可单测）：管理台改分类勾选后，
 * 进直播页/首页进直播必须强制拉服务端最新分类与频道，
 * 不吃缓存；缓存 TTL 只兜底设置页等非入口读取，大幅缩短。
 */
object LiveRefreshPolicy {
    const val ZHIBO_CACHE_TTL_MS = 60_000L

    /** 进入直播（直播页或首页直达播放）时强制刷新 fpk。 */
    fun forceFpkOnEnterLive(): Boolean = true
}
