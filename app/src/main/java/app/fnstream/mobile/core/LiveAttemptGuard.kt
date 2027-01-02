package app.fnstream.mobile.core

/** 单线程使用；nowMs 来自单调时钟。每次实际启动捕获新代号。 */
class LiveAttemptGuard(
    val budgetMs: Long = 45_000L,
    val maxAutoStarts: Int = 6,
) {
    init { require(budgetMs > 0 && maxAutoStarts >= 0) }

    var current: Long = 0L
        private set
    var autoStarts: Int = 0
        private set
    private var since: Long? = null

    fun isCurrent(id: Long): Boolean = id != 0L && id == current

    /** 初播或用户主动操作；自动换线、换核不能走这里。 */
    fun manualStart(): Long {
        clear()
        return ++current
    }

    /** 首次失败时调用，退避等待也计入预算。 */
    fun beginRecovery(id: Long, nowMs: Long): Boolean {
        if (!isCurrent(id)) return false
        if (since == null) since = nowMs
        return !expired(nowMs) && autoStarts < maxAutoStarts
    }

    fun expired(nowMs: Long): Boolean = since?.let { nowMs - it >= budgetMs } ?: false

    /** 延迟结束后再检查；稳定后旧任务也不能重新开启恢复。 */
    fun autoStart(id: Long, nowMs: Long): Long? {
        if (since == null || !beginRecovery(id, nowMs)) return null
        autoStarts++
        return ++current
    }

    fun stable(id: Long) {
        if (isCurrent(id)) clear()
    }

    private fun clear() {
        since = null
        autoStarts = 0
    }
}
