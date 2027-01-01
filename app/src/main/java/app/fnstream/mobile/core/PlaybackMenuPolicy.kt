package app.fnstream.mobile.core

/**
 * 点播菜单与直播菜单统一（1.0.18）。
 *
 * 纯逻辑可单测，Player.kt 只按这里的结论改状态：
 * - 进点播默认无菜单，只有菜单键调出（与直播一致）；
 * - 方向键快退/快进（scrub）与上下键不调出菜单，
 *   scrub 目标由中央浮层显示，菜单开着时保持开着；
 * - 菜单 6 秒自动隐藏不以播放中为门，缓冲/暂停同样
 *   收起；弹层开着或正在拉进度时不隐藏，菜单内有按键
 *   （代次变化）旧计时作废重新计时。
 */
object PlaybackMenuPolicy {

    /** 进点播初始菜单状态：隐藏，与进直播一致。 */
    fun initialControlsVisible(): Boolean = false

    /** 菜单键是唯一能把隐藏菜单调出的键；其余键永不调出。 */
    fun keyOpensControls(isMenuKey: Boolean): Boolean = isMenuKey

    /**
     * scrub（左右快退/快进）后的菜单状态：不调出菜单，
     * 原本开着保持开着，原本隐藏保持隐藏。
     */
    fun controlsAfterScrub(currentVisible: Boolean): Boolean =
        currentVisible

    /** 上下方向键（非短剧切集）不调出菜单，保持原状态。 */
    fun controlsAfterDirection(currentVisible: Boolean): Boolean =
        currentVisible

    /**
     * 菜单自动隐藏是否生效：弹层（选集/线路/倍速/轨道/
     * 跳过）开着、正在拉进度、或计时后又有按键时不隐藏；
     * 播放/暂停/缓冲不参与判定，与直播一致。
     */
    fun shouldAutoHideControls(
        controlsVisible: Boolean,
        sheetOpen: Boolean,
        scrubbing: Boolean,
        scheduledGeneration: Int,
        currentGeneration: Int,
    ): Boolean =
        controlsVisible && !sheetOpen && !scrubbing &&
            scheduledGeneration == currentGeneration
}
