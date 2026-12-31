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
