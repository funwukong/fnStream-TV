package app.fnstream.mobile

import app.fnstream.mobile.core.LiveOverlayPolicy
import app.fnstream.mobile.core.ShortDrama
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.4：直播浮层优先级 + 短剧判定/跳头尾封顶纯逻辑。 */
class Tv104Test {

    @Test
    fun okOpensChannelListByDefault() {
        // 进直播无菜单：OK 调地址列表
        assertEquals(
            LiveOverlayPolicy.OkAction.OPEN_CHANNEL_LIST,
            LiveOverlayPolicy.okAction(
                channelMenuOpen = false, epgOpen = false,
                trackOpen = false, controlsVisible = false,
                controlsFocused = false,
            ),
        )
        // 菜单开着但焦点落空：OK 仍调列表，不被菜单拦截
        assertEquals(
            LiveOverlayPolicy.OkAction.OPEN_CHANNEL_LIST,
            LiveOverlayPolicy.okAction(
                channelMenuOpen = false, epgOpen = false,
                trackOpen = false, controlsVisible = true,
                controlsFocused = false,
            ),
        )
    }

    @Test
    fun okActivatesFocusedWhenMenuOrListOpen() {
        // 底部菜单开且焦点在按钮上：OK 激活按钮
        assertEquals(
            LiveOverlayPolicy.OkAction.ACTIVATE_FOCUSED,
            LiveOverlayPolicy.okAction(
                channelMenuOpen = false, epgOpen = false,
                trackOpen = false, controlsVisible = true,
                controlsFocused = true,
            ),
        )
        // 地址列表开着：OK 选聚焦频道，不重开/不关闭列表
        assertEquals(
            LiveOverlayPolicy.OkAction.ACTIVATE_FOCUSED,
            LiveOverlayPolicy.okAction(
                channelMenuOpen = true, epgOpen = false,
                trackOpen = false, controlsVisible = false,
                controlsFocused = false,
            ),
        )
        // 节目单开着：OK 关闭节目单
        assertEquals(
            LiveOverlayPolicy.OkAction.CLOSE_EPG,
            LiveOverlayPolicy.okAction(
                channelMenuOpen = false, epgOpen = true,
                trackOpen = false, controlsVisible = false,
                controlsFocused = false,
            ),
        )
    }

    @Test
    fun autoSwitchDeferredWhileChannelListOpen() {
        assertTrue(LiveOverlayPolicy.shouldDeferAutoSwitch(true))
        assertFalse(LiveOverlayPolicy.shouldDeferAutoSwitch(false))
    }

    @Test
    fun autoHideNeverKillsOpenListOrFreshMenu() {
        // 列表打开：不自动隐藏
        assertFalse(
            LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = true, channelMenuOpen = true,
                epgOpen = false, trackOpen = false, isPlaying = true,
                scheduledGeneration = 1, currentGeneration = 1,
            ),
        )
        // 计时后又有新调用（代次变化）：旧计时作废
        assertFalse(
            LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = true, channelMenuOpen = false,
                epgOpen = false, trackOpen = false, isPlaying = true,
                scheduledGeneration = 1, currentGeneration = 2,
            ),
        )
        // 无浮层、无新调用、播放中：正常自动隐藏
        assertTrue(
            LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = true, channelMenuOpen = false,
                epgOpen = false, trackOpen = false, isPlaying = true,
                scheduledGeneration = 2, currentGeneration = 2,
            ),
        )
        // 1.0.17：暂停/缓冲时也到期隐藏，菜单不粘住盖画面
        assertTrue(
            LiveOverlayPolicy.shouldAutoHideControls(
                controlsVisible = true, channelMenuOpen = false,
                epgOpen = false, trackOpen = false, isPlaying = false,
                scheduledGeneration = 2, currentGeneration = 2,
            ),
        )
    }

    @Test
    fun shortDramaByLibraryOrCategoryText() {
        assertTrue(
            ShortDrama.isShortDrama(
                listOf("短剧库", "国产剧"), episodeCount = 1,
            ),
        )
        assertTrue(
            ShortDrama.isShortDrama(
                listOf("微短剧"), episodeCount = 0,
            ),
        )
        assertFalse(
            ShortDrama.isShortDrama(
                listOf("电视剧", "国产剧"), episodeCount = 40,
                episodeDurationsSec = List(40) { 2700.0 },
            ),
        )
    }

    @Test
    fun shortDramaByPortraitMultiEpisode() {
        assertTrue(
            ShortDrama.isShortDrama(
                listOf("国产剧"), episodeCount = 80,
                videoWidth = 720, videoHeight = 1280,
            ),
        )
        // 单条竖屏视频不按短剧（无连播对象）
        assertFalse(
            ShortDrama.isShortDrama(
                listOf("国产剧"), episodeCount = 1,
                videoWidth = 720, videoHeight = 1280,
            ),
        )
        // 横屏多集长剧不误判
        assertFalse(
            ShortDrama.isShortDrama(
                listOf("国产剧"), episodeCount = 40,
                videoWidth = 1920, videoHeight = 1080,
                episodeDurationsSec = List(40) { 2700.0 },
            ),
        )
    }

    @Test
    fun shortDramaByShortEpisodesManyCount() {
        // 60 集 × 约 2 分钟：短剧
        assertTrue(
            ShortDrama.isShortDrama(
                listOf("国产剧"), episodeCount = 60,
                episodeDurationsSec = List(60) { 120.0 },
            ),
        )
        // 12 集 × 24 分钟动画：不是短剧
        assertFalse(
            ShortDrama.isShortDrama(
                listOf("动画"), episodeCount = 12,
                episodeDurationsSec = List(12) { 1440.0 },
            ),
        )
        // 集数少时时长短也不判（可能是预告/花絮合集）
        assertFalse(
            ShortDrama.isShortDrama(
                listOf("国产剧"), episodeCount = 5,
                episodeDurationsSec = List(5) { 120.0 },
            ),
        )
        // 时长未知且无文本/竖屏信号：不造假判定
        assertFalse(
            ShortDrama.isShortDrama(
                listOf("国产剧"), episodeCount = 60,
            ),
        )
    }

    @Test
    fun shortDramaSkipCappedSoEpisodeNotEaten() {
        // 全局跳片头 90 秒套 120 秒一集：封顶到 5% = 6 秒
        assertEquals(
            6, ShortDrama.effectiveSkipIntroSec(true, 90, 120.0),
        )
        assertEquals(
            6, ShortDrama.effectiveSkipOutroSec(true, 90, 120.0),
        )
        // 没设跳过：仍不跳
        assertEquals(0, ShortDrama.effectiveSkipIntroSec(true, 0, 120.0))
        // 非短剧按设置原样
        assertEquals(
            90, ShortDrama.effectiveSkipIntroSec(false, 90, 2700.0),
        )
        // 时长未知：最多 5 秒
        assertEquals(5, ShortDrama.effectiveSkipIntroSec(true, 90, 0.0))
    }

    @Test
    fun episodeStepBounds() {
        assertEquals(1, ShortDrama.episodeStepTarget(0, 1, 80))
        assertEquals(0, ShortDrama.episodeStepTarget(1, -1, 80))
        assertEquals(-1, ShortDrama.episodeStepTarget(0, -1, 80))
        assertEquals(-1, ShortDrama.episodeStepTarget(79, 1, 80))
        assertEquals(-1, ShortDrama.episodeStepTarget(-1, 1, 80))
    }
}
