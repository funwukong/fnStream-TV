package app.fnstream.mobile.core

/**
 * 有界 LRU 缓存（批次A第6项）：TV 长时间不杀进程，无界 Map 只涨不落。
 * maxEntries 淘汰最久未访问项；ttlMs>0 时过期视为未命中并移除。
 * 线程安全；now 可注入便于单测。
 */
class TimedCache<K, V>(
    private val maxEntries: Int,
    private val ttlMs: Long = 0,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<V>(val value: V, val at: Long)

    private val map = object : LinkedHashMap<K, Entry<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<K, Entry<V>>,
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: K): V? {
        val e = map[key] ?: return null
        if (ttlMs > 0 && now() - e.at >= ttlMs) {
            map.remove(key)
            return null
        }
        return e.value
    }

    @Synchronized
    fun put(key: K, value: V) {
        map[key] = Entry(value, now())
    }

    @Synchronized
    fun remove(key: K) {
        map.remove(key)
    }

    @Synchronized
    fun contains(key: K): Boolean = get(key) != null

    @Synchronized
    fun clear() {
        map.clear()
    }

    @Synchronized
    fun size(): Int = map.size
}

/** 海报解码尺寸档位（批次A第2项）：按显示宽选档，留焦点放大余量不降画质。 */
object PosterSize {
    private val tiers = listOf(240, 320, 480, 600)

    /** widthDp 显示宽、density 屏幕密度 → 解码宽 px（高按 2:3）。 */
    fun widthPx(widthDp: Int, density: Float): Int {
        val need = widthDp * density * 1.15f
        return tiers.firstOrNull { it >= need } ?: tiers.last()
    }

    fun heightPx(widthPx: Int): Int = widthPx * 3 / 2
}
