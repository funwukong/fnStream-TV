package app.fnstream.mobile.core

import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.0.15 修复批纯逻辑（奥尼清单核实后选定 1-2-3-4-7-8-9-10-11-12）：
 * MPV 结束原因判定、直播选台优先、请求竞态代际、焦点巡检登记。
 * 全部可单测，不依赖 Android/Compose 运行时。
 */

/** MPV END_FILE 判定结果：真播完才跳集，错误走失败换线/切引擎。 */
enum class MpvEndDecision { ENDED, ERROR }

object MpvEndPolicy {
    /**
     * libmpv Java 层 event(int) 不暴露 END_FILE 的 reason
     * （eof/error/stop/quit 无从区分，javap 核 AAR 确认），
     * 故用三证据判定：文件曾加载成功、eof-reached 属性、
     * 播放位置贴近时长尾部。任一不满足按错误处理：
     * - 未加载就 END_FILE：打开失败，绝不能当播完跳集；
     * - 直播 duration<=0/无穷：流结束是断线，走换线；
     * - 中途断流 position 远离尾部：错误。
     * 尾部容差取 max(2 秒, 时长 1%)，容忍片尾黑帧/字幕轨提前结束。
     */
    fun decide(
        fileLoaded: Boolean,
        eofReached: Boolean,
        positionSec: Double,
        durationSec: Double,
    ): MpvEndDecision {
        if (!fileLoaded) return MpvEndDecision.ERROR
        if (eofReached) return MpvEndDecision.ENDED
        if (durationSec <= 0 || positionSec <= 0) {
            return MpvEndDecision.ERROR
        }
        val tolerance = maxOf(2.0, durationSec * 0.01)
        return if (positionSec >= durationSec - tolerance) {
            MpvEndDecision.ENDED
        } else {
            MpvEndDecision.ERROR
        }
    }
}

/** 直播起播下标：显式选台优先，记忆只作无指定时兜底。 */
object LiveStartPolicy {
    /**
     * startIndex 在频道范围内即用户/入口显式指定（列表点选、
     * 首页直达已按上回频道算好下标），记忆不得覆盖；
     * startIndex 无效（<0 或越界）才用记忆下标（须频道键匹配）；
     * 都没有落 0。channels 为空返回 -1，调用方明示无频道。
     */
    fun resolve(
        startIndex: Int,
        channelCount: Int,
        memoryIndex: Int,
        memoryMatches: Boolean,
    ): Int {
        if (channelCount <= 0) return -1
        if (startIndex in 0 until channelCount) return startIndex
        if (memoryMatches && memoryIndex in 0 until channelCount) {
            return memoryIndex
        }
        return 0
    }
}

/**
 * 请求竞态代际：搜索/直播加载等「后发先至」场景，
 * 每次发起取新代际，旧代际结果回来直接丢弃，不覆盖新结果；
 * invalidate 后在途结果全部作废（退出登录/订阅变更）。
 */
class RequestGen {
    private val gen = AtomicInteger(0)

    fun next(): Int = gen.incrementAndGet()

    fun isCurrent(candidate: Int): Boolean = candidate == gen.get()

    fun invalidate() {
        gen.incrementAndGet()
    }
}

/**
 * 焦点巡检登记（1.0.15）：每页初始落点必须登记且唯一，
 * 单测巡检防新增页面漏初始焦点（遥控无落点=整页不可达）。
 * target 为语义 ID，与各页 FocusRequester 对应关系见清单；
 * 真机逐点遍历仍需人工验收，此登记只防漏登记/重名。
 */
object FocusPatrol {
    val initialTargets: Map<String, String> = linkedMapOf(
        "login" to "address",
        "home" to "vod-nav",
        "vod" to "capsule-or-first-poster",
        "live" to "refresh-subscription",
        "live-player" to "live-root",
        "search" to "query-or-restored-result",
        "favorites" to "favorites-nav-or-restored-poster",
        "detail" to "play-or-first-line-or-restored",
        "player" to "player-root",
        "connect" to "first-server",
        "settings" to "first-setting",
        "qr-scan" to "qr-cancel",
        "subscription-scan" to "subscription-cancel",
    )

    /** 巡检：页面齐全、落点非空且不重名。返回问题清单，空=通过。 */
    fun audit(
        targets: Map<String, String> = initialTargets,
        requiredScreens: List<String> = targets.keys.toList(),
    ): List<String> {
        val problems = mutableListOf<String>()
        for (screen in requiredScreens) {
            val target = targets[screen]
            if (target.isNullOrBlank()) {
                problems += "$screen 缺初始焦点落点"
            }
        }
        val duplicated = targets.values
            .groupingBy { it }.eachCount()
            .filterValues { it > 1 }.keys
        for (target in duplicated) {
            problems += "初始焦点落点重名：$target"
        }
        return problems
    }
}
