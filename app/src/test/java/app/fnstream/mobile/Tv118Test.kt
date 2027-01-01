package app.fnstream.mobile

import app.fnstream.mobile.core.PlaybackMenuPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.18 点播菜单与直播统一：菜单键才弹、6 秒自动隐藏。 */
class Tv118Test {
    @Test fun vodStartsWithoutMenuLikeLive() {
        assertFalse(PlaybackMenuPolicy.initialControlsVisible())
    }

    @Test fun onlyMenuKeyOpensVodMenu() {
        assertTrue(PlaybackMenuPolicy.keyOpensControls(isMenuKey = true))
        assertFalse(PlaybackMenuPolicy.keyOpensControls(isMenuKey = false))
    }

    @Test fun scrubAndDirectionNeverOpenMenu() {
        // 菜单隐藏时左右 scrub / 上下键不调出菜单
        assertFalse(PlaybackMenuPolicy.controlsAfterScrub(false))
        assertFalse(PlaybackMenuPolicy.controlsAfterDirection(false))
        // 菜单开着时保持开着（进度条在菜单上方随菜单显隐）
        assertTrue(PlaybackMenuPolicy.controlsAfterScrub(true))
        assertTrue(PlaybackMenuPolicy.controlsAfterDirection(true))
    }

    @Test fun autoHideLikeLive() {
        // 到期隐藏（暂停/缓冲同样，判定不看播放状态）
        assertTrue(
            PlaybackMenuPolicy.shouldAutoHideControls(
                controlsVisible = true, sheetOpen = false,
                scrubbing = false,
                scheduledGeneration = 2, currentGeneration = 2,
            ),
        )
        // 弹层开着不隐藏
        assertFalse(
            PlaybackMenuPolicy.shouldAutoHideControls(
                controlsVisible = true, sheetOpen = true,
                scrubbing = false,
                scheduledGeneration = 2, currentGeneration = 2,
            ),
        )
        // 正在拉进度不隐藏
        assertFalse(
            PlaybackMenuPolicy.shouldAutoHideControls(
                controlsVisible = true, sheetOpen = false,
                scrubbing = true,
                scheduledGeneration = 2, currentGeneration = 2,
            ),
        )
        // 菜单内有新按键（代次变化）旧计时不误杀
        assertFalse(
            PlaybackMenuPolicy.shouldAutoHideControls(
                controlsVisible = true, sheetOpen = false,
                scrubbing = false,
                scheduledGeneration = 2, currentGeneration = 3,
            ),
        )
    }
}
