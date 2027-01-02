package app.fnstream.mobile

import app.fnstream.mobile.core.DecodeMode
import app.fnstream.mobile.core.DecodeSelect
import app.fnstream.mobile.core.LiveBufferPolicy
import app.fnstream.mobile.core.LiveStallPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0.25 以 1.0.22 为基线（不要 1.0.23 置顶/1.0.24 的 1-8）：
 * 一次扫码连接、精简解码设置、只取证实无害的播放修复。
 */
class Tv125Test {

    private fun src(path: String): String {
        val candidates = listOf(
            File(path), File("app/$path"), File("../app/$path"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到源文件 $path")
    }

    @Test fun baseline122No124Stable() {
        val live = src("src/main/java/app/fnstream/mobile/ui/Live.kt")
        // 基线播放器重建口径，1.0.24 不重建/缓存/预载/重试整套不在
        assertTrue(
            live.contains(
                "remember(decodeMode, tunnelOn, bufferMode)",
            ),
        )
        for (gone in listOf(
            "LiveStablePolicy", "LivePreloader", "MutableLoadControl",
            "DecoderWarm", "LiveCacheDataSourceFactory",
            "LiveLoadErrorPolicy", "video/mp2t",
        )) {
            assertFalse("$gone 应已撤掉", live.contains(gone))
        }
        assertFalse(
            File(
                "src/main/java/app/fnstream/mobile/ui/LiveStable.kt",
            ).exists() || File(
                "app/src/main/java/app/fnstream/mobile/ui/LiveStable.kt",
            ).exists(),
        )
        // 基线缓冲时长上限 90 秒，无字节上限钳水位
        assertEquals(
            90_000,
            LiveBufferPolicy.profile(
                LiveBufferPolicy.Mode.STABLE,
            ).maxBufferMs,
        )
        val decode = src(
            "src/main/java/app/fnstream/mobile/ui/PlayerDecode.kt",
        )
        assertFalse(decode.contains("setTargetBufferBytes"))
        // 点播保留原策略，直播调用独立的自适应选档入口。
        assertTrue(live.contains("player.applyLiveDecodeCap(context, decodeMode, abrCapHeight)"))
        assertTrue(decode.contains("applyLiveDecodeCap("))
        assertTrue(decode.contains("setForceHighestSupportedBitrate(LiveBitratePolicy.forceHighest(live))"))
        // 清理 1.0.24 分片缓存残留
        assertTrue(live.contains("\"live-segments\""))
        assertTrue(live.contains("deleteRecursively()"))
    }

    @Test fun containerErrorFastRecovery() {
        // 修「631 容器错误反复黑屏」：先换引擎，再切线，
        // 不走同台重连；冷却不吞明确报错
        assertTrue(
            LiveStallPolicy.isContainerError(
                "播放失败（ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED）",
            ),
        )
        assertEquals(
            LiveStallPolicy.Recovery.SWITCH_ENGINE,
            LiveStallPolicy.containerRecovery(true, 2),
        )
        assertEquals(
            LiveStallPolicy.Recovery.SWITCH_LINE,
            LiveStallPolicy.containerRecovery(false, 2),
        )
        assertEquals(
            LiveStallPolicy.Recovery.GIVE_UP,
            LiveStallPolicy.containerRecovery(false, 0),
        )
        val live = src("src/main/java/app/fnstream/mobile/ui/Live.kt")
        assertTrue(
            live.contains("(container || decodeFailure) && switchEngineFallback(reason)"),
        )
        assertTrue(live.contains("!container && !decodeFailure &&"))
        assertTrue(live.contains("reconnectJob?.isActive == true"))
        // TS 不强制 mime（基线 hls/dash/ism 口径）
        assertTrue(live.contains("\"hls\", \"m3u8\" -> \"application/x-mpegURL\""))
    }

    @Test fun startThresholdLowered() {
        // 修「切引擎黑屏间隙含 2 秒人为等积水」：起播 1 秒，
        // 重缓冲门槛不变
        assertEquals(
            1_000,
            LiveBufferPolicy.profile(
                LiveBufferPolicy.Mode.STABLE,
            ).startMs,
        )
        assertEquals(
            5_000,
            LiveBufferPolicy.profile(
                LiveBufferPolicy.Mode.STABLE,
            ).rebufferMs,
        )
    }

    @Test fun hardwareMediacodecDefaultSpecifiedDecoder() {
        assertEquals(DecodeMode.HARDWARE_FIRST, DecodeMode.parse(null))
        assertEquals(DecodeMode.SOFTWARE, DecodeMode.parse("SOFTWARE"))
        assertEquals("硬件 MediaCodec", DecodeMode.HARDWARE_FIRST.label)
        val names = listOf(
            "c2.android.avc.decoder", "OMX.hisi.video.decoder.avc",
        )
        assertEquals(
            listOf("OMX.hisi.video.decoder.avc"),
            DecodeSelect.order(names, DecodeMode.HARDWARE_FIRST),
        )
        assertEquals(
            "c2.android.avc.decoder",
            DecodeSelect.order(
                names, DecodeMode.HARDWARE_FIRST,
                "c2.android.avc.decoder",
            ).first(),
        )
        assertEquals(
            listOf("OMX.hisi.video.decoder.avc"),
            DecodeSelect.order(
                names, DecodeMode.HARDWARE_FIRST, "不存在的解码器",
            ),
        )
        val settings = src(
            "src/main/java/app/fnstream/mobile/ui/PlaybackSettings.kt",
        )
        // 隧道默认关（硬件直出），旧显式偏好键不变
        assertTrue(settings.contains("getBoolean(\"tunnel_mode\", false)"))
    }

    @Test fun settingsSlimAdvancedFolded() {
        val settings = src(
            "src/main/java/app/fnstream/mobile/ui/PlaybackSettings.kt",
        )
        val advancedAt = settings.indexOf("SettingRow(\n            \"高级设置\"")
        assertTrue(advancedAt > 0)
        for (name in listOf("播放引擎", "解码方式", "指定解码器")) {
            val at = settings.indexOf("SettingRow(\"$name\"")
                .takeIf { it >= 0 }
                ?: settings.indexOf("\"$name\",")
            assertTrue("$name 应在主区", at in 0 until advancedAt)
        }
        for (name in listOf("隧道模式", "直播缓冲档", "gpu-next")) {
            assertTrue(
                "$name 应在高级区",
                settings.indexOf("\"$name\"") > advancedAt,
            )
        }
        assertTrue(
            settings.contains(
                "var showAdvanced by remember { mutableStateOf(false) }",
            ),
        )
        val decode = src(
            "src/main/java/app/fnstream/mobile/ui/PlayerDecode.kt",
        )
        for (key in listOf(
            "tunnel_mode", "live_buffer_mode", "mpv_gpu_next",
            "mpv_vulkan",
        )) {
            assertTrue("偏好键 $key 保留", settings.contains(key))
        }
        assertTrue(decode.contains("specified_decoder"))
    }

    @Test fun oneScanConnectDirectLogin() {
        val app = src("src/main/java/app/fnstream/mobile/ui/App.kt")
        assertFalse(app.contains("FeiniuConnectCard"))
        assertTrue(app.contains("扫码连接飞牛 · 一次填地址+配对码"))
        assertTrue(app.contains("新 NAS 配对码"))
        assertTrue(app.contains("配对新服务器"))
        assertTrue(app.contains("飞流 fnStream v1.0.26"))
    }
}
