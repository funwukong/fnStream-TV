package app.fnstream.mobile.core

/**
 * 直播浮层优先级（1.0.4 修「直播时显示菜单/OK 地址列表一闪又没了」）。
 *
 * 纯逻辑可单测，Live.kt 只按这里的结论改状态：
 * - 进直播默认无菜单、无地址列表，只有菜单键/OK 调用才出；
 * - OK 调地址列表优先于自动切换：列表打开期间自动换台/切线/
 *   失败回退一律延后，不关列表、不改当前台抢焦点；
 * - 底部菜单自动隐藏只在没有浮层、且计时期间没有新的调用时生效，
 *   刚打开的列表不会被旧计时误杀。
 */
object LiveOverlayPolicy {

    enum class OkAction {
        /** 调出直播地址列表（左分类右频道）。 */
        OPEN_CHANNEL_LIST,

        /** 关闭节目单浮层。 */
        CLOSE_EPG,

        /** 交给当前聚焦控件激活（菜单按钮/列表行/轨道行）。 */
        ACTIVATE_FOCUSED,
    }

    /**
     * OK 键分工：
     * - 节目单开着：OK 关闭节目单；
     * - 地址列表/轨道浮层开着：OK 激活聚焦行（选台/选轨）；
     * - 底部菜单开着且焦点真在菜单控件上：OK 激活该按钮；
     * - 其余（含菜单开着但焦点已落空到根节点）：OK 一律调地址列表，
     *   不被底部菜单拦截成无反应/一闪。
     */
    fun okAction(
        channelMenuOpen: Boolean,
        epgOpen: Boolean,
        trackOpen: Boolean,
        controlsVisible: Boolean,
        controlsFocused: Boolean,
    ): OkAction = when {
        epgOpen -> OkAction.CLOSE_EPG
        channelMenuOpen || trackOpen -> OkAction.ACTIVATE_FOCUSED
        controlsVisible && controlsFocused -> OkAction.ACTIVATE_FOCUSED
        else -> OkAction.OPEN_CHANNEL_LIST
    }

    /**
     * 自动切换（失败重连/自动换台/切线/引擎回退/降级）是否必须延后：
     * 地址列表打开期间一律延后，用户选台或关列表后再执行，
     * 保证 OK 调出的列表不被自动功能盖掉/关闭。
     */
    fun shouldDeferAutoSwitch(channelMenuOpen: Boolean): Boolean =
        channelMenuOpen

    /**
     * 底部菜单自动隐藏是否生效：有地址列表/节目单/轨道浮层时不隐藏；
     * 计时开始后又有新的菜单调用（代次变化）时旧计时作废，
     * 不误杀刚打开的菜单/列表。
     */
    fun shouldAutoHideControls(
        controlsVisible: Boolean,
        channelMenuOpen: Boolean,
        epgOpen: Boolean,
        trackOpen: Boolean,
        isPlaying: Boolean,
        scheduledGeneration: Int,
        currentGeneration: Int,
    ): Boolean =
        // 1.0.17 修「直播菜单粘住不消失」：自动隐藏不再以
        // isPlaying 为门——缓冲/暂停/原生引擎未报播放中时
        // 菜单同样到期收起，不长期盖画面。isPlaying 保留
        // 参数兼容旧调用与单测签名，不再参与判定。
        controlsVisible &&
            !channelMenuOpen && !epgOpen && !trackOpen &&
            scheduledGeneration == currentGeneration

    /**
     * 1.0.17「直播不自动弹出菜单」：底部菜单（含其上方进度条）
     * 只由菜单键调出。切台/切线/重连/自动换台/选台播放后
     * 一律收起菜单，频道浮层（台号+台名）不受影响。
     */
    fun controlsAfterPlayAt(): Boolean = false

    /** 菜单键是唯一能把隐藏菜单调出的键；其余键永不调出。 */
    fun keyOpensControls(isMenuKey: Boolean): Boolean = isMenuKey
}
