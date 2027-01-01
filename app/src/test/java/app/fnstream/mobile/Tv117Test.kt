package app.fnstream.mobile

import app.fnstream.mobile.core.LiveOverlayPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.17 直播菜单：不自动弹出、只有菜单键调出、进度条随菜单。 */
class Tv117Test {
    @Test fun playAtNeverShowsControls() {
        // 切台/切线/重连/自动换台/选台播放后菜单一律收起
        assertFalse(LiveOverlayPolicy.controlsAfterPlayAt())
    }

    @Test fun onlyMenuKeyOpensControls() {
        assertTrue(LiveOverlayPolicy.keyOpensControls(isMenuKey = true))
        assertFalse(LiveOverlayPolicy.keyOpensControls(isMenuKey = false))
    }

    @Test fun autoHideEvenWhenNotPlaying() {
        // 缓冲/暂停/原生引擎未报播放中：到期仍隐藏，不粘住
        assertTrue(
            LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = true, channelMenuOpen = false,
                epgOpen = false, trackOpen = false, isPlaying = false,
                scheduledGeneration = 3, currentGeneration = 3,
            ),
        )
        // 地址列表/节目单/轨道浮层开着仍不误杀
        assertFalse(
            LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = true, channelMenuOpen = true,
                epgOpen = false, trackOpen = false, isPlaying = false,
                scheduledGeneration = 3, currentGeneration = 3,
            ),
        )
    }

    @Test fun okStillOpensChannelListNotMenu() {
        assertEquals(
            LiveOverlayPolicy.OkAction.OPEN_CHANNEL_LIST,
            LiveOverlayPolicy.okAction(
                channelMenuOpen = false, epgOpen = false,
                trackOpen = false, controlsVisible = false,
                controlsFocused = false,
            ),
        )
        // 自动切换仍被地址列表延后（OK 优先口径不变）
        assertTrue(LiveOverlayPolicy.shouldDeferAutoSwitch(true))
    }
}
