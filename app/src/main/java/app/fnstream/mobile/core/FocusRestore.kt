package app.fnstream.mobile.core

/**
 * 详情/弹层焦点恢复（1.0.13 借鉴 webhtv 焦点记忆思路自研）：
 * 动态按钮（线路/选集/季/动作/播放菜单）用稳定 ID 接入焦点链，
 * 弹窗/选集关闭或从播放返回详情时，焦点回到原卡片/原按钮；
 * 原目标已消失（换季集数变少等）时落到同组最近一个，不丢焦点。
 */
object FocusRestorePolicy {

    /** 稳定 ID：kind + 业务键（guid/序号），同内容重组不变。 */
    fun stableId(kind: String, key: String): String =
        kind + ":" + key.trim()

    /**
     * 选恢复目标：lastId 还在可用表里就回它；不在时按同 kind
     * 前缀找序号最近的（id 形如 episode:12 时比数字距离）；
     * 都没有回 fallbackId（须在可用表内），再没有回第一个。
     */
    fun pickRestore(
        lastId: String,
        availableIds: List<String>,
        fallbackId: String = "",
    ): String? {
        if (availableIds.isEmpty()) return null
        if (lastId.isNotEmpty() && lastId in availableIds) return lastId
        val kind = lastId.substringBefore(':', "")
        val lastNum = lastId.substringAfter(':', "").toIntOrNull()
        if (kind.isNotEmpty() && lastNum != null) {
            val sameKind = availableIds.filter {
                it.substringBefore(':', "") == kind
            }
            val nearest = sameKind.minByOrNull { id ->
                val n = id.substringAfter(':', "").toIntOrNull()
                if (n == null) Int.MAX_VALUE else kotlin.math.abs(n - lastNum)
            }
            if (nearest != null) return nearest
        }
        if (fallbackId.isNotEmpty() && fallbackId in availableIds) {
            return fallbackId
        }
        return availableIds.first()
    }
}

/**
 * 播放连续性（1.0.13 换源换集保持进度倍速一致性）：
 * - 换源/换线/换引擎（同集）：保持当前进度与倍速；
 * - 换集：倍速保持，进度用新集续播点（不带上一集进度）；
 * - 起播点封顶：不越过片尾（防新线时长更短 seek 过头直接
 *   播完跳下一集），跳片头只在起播点小于片头时生效。
 */
object PlaybackContinuity {

    /** 倍速档位归一：只认菜单档位，非法回 1.0。 */
    val SPEED_STEPS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    fun normalizeSpeed(speed: Float): Float =
        SPEED_STEPS.minByOrNull { kotlin.math.abs(it - speed) }
            ?.takeIf { kotlin.math.abs(it - speed) < 0.01f } ?: 1.0f

    /**
     * 起播点判定（秒）：
     * keepPosition>=0 为换源保持进度；否则用续播点 resumeSec
     * （>5 秒且离片尾 >15 秒才续）；最后套跳片头与片尾封顶。
     */
    fun resolveStartSec(
        keepPosition: Double,
        resumeSec: Double,
        durationSec: Double,
        skipIntroSec: Int,
    ): Double {
        var start = when {
            keepPosition >= 0 -> keepPosition
            resumeSec > 5 &&
                (durationSec <= 0 || resumeSec < durationSec - 15) ->
                resumeSec
            else -> 0.0
        }
        // 跳片头只在全新起播（无保持进度/无续播点）时生效：
        // 换源保持进度时再跳一次会把进度往前拽，破坏一致性
        if (start == 0.0 && skipIntroSec > 0) {
            start = skipIntroSec.toDouble()
        }
        if (durationSec > 0) {
            // 片尾留 5 秒余量，防 seek 到结尾触发播完连播
            val cap = (durationSec - 5).coerceAtLeast(0.0)
            if (start > cap) start = cap
        }
        return start.coerceAtLeast(0.0)
    }
}
