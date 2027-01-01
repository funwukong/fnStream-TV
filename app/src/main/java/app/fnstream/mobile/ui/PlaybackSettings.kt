package app.fnstream.mobile.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fnstream.mobile.core.DecodePolicy

/**
 * 播放设置（照参考图）：播放引擎 / mpv.conf / gpu-next / vulkan /
 * 渲染方式 Surface / 缩放比例 / 长按倍速 / 后台播放 / 预载设置 /
 * User-Agent。
 */
object PlaybackPrefs {
    private const val PREFS = "player_prefs"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun gpuNext(context: Context): Boolean =
        prefs(context).getBoolean("mpv_gpu_next", false)

    fun saveGpuNext(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("mpv_gpu_next", on).apply()

    fun vulkan(context: Context): Boolean =
        prefs(context).getBoolean("mpv_vulkan", false)

    fun saveVulkan(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("mpv_vulkan", on).apply()

    /** 缩放比例：0原始 1填充 2拉伸。 */
    fun scaleMode(context: Context): Int =
        prefs(context).getInt("scale_mode", 0).coerceIn(0, 2)

    fun saveScaleMode(context: Context, mode: Int) =
        prefs(context).edit().putInt("scale_mode", mode.coerceIn(0, 2)).apply()

    fun scaleLabel(mode: Int): String = when (mode) {
        1 -> "填充"
        2 -> "拉伸"
        else -> "原始"
    }

    /** 长按倍速（倍），默认 3 倍。 */
    fun longPressSpeed(context: Context): Float =
        prefs(context).getFloat("long_press_speed", 3.0f)

    fun saveLongPressSpeed(context: Context, speed: Float) =
        prefs(context).edit().putFloat("long_press_speed", speed).apply()

    /** 后台播放，默认开。 */
    fun backgroundPlay(context: Context): Boolean =
        prefs(context).getBoolean("background_play", true)

    fun saveBackgroundPlay(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("background_play", on).apply()

    /** 直播 OSD 诊断（解码器/分辨率/live lag/判定），默认关。 */
    fun osdDiag(context: Context): Boolean =
        prefs(context).getBoolean("live_osd_diag", false)

    fun saveOsdDiag(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("live_osd_diag", on).apply()

    /** 画质锁档（1.0.16）：自动最高码率/锁4K/1080/720。 */
    fun qualityLock(context: Context) =
        app.fnstream.mobile.core.HiFi.QualityLock.parse(
            prefs(context).getString("quality_lock", null))

    fun saveQualityLock(
        context: Context,
        lock: app.fnstream.mobile.core.HiFi.QualityLock,
    ) = prefs(context).edit().putString("quality_lock", lock.name).apply()

    /** 音频路径（1.0.16）：自动直通探测/强制混音。 */
    fun audioPref(context: Context) =
        app.fnstream.mobile.core.HiFi.AudioPref.parse(
            prefs(context).getString("audio_pref", null))

    fun saveAudioPref(
        context: Context,
        pref: app.fnstream.mobile.core.HiFi.AudioPref,
    ) = prefs(context).edit().putString("audio_pref", pref.name).apply()

    /**
     * 隧道模式：1.0.25 默认关（硬件 MediaCodec 直出
     * Surface 为默认路径，隧道在部分电视黑屏还要等拉黑；
     * 参考 FongMi 硬件直出）。旧偏好显式开过的不丢，
     * 高级设置里仍可改；黑屏自动关并拉黑口径不变。
     */
    fun tunnel(context: Context): Boolean =
        prefs(context).getBoolean("tunnel_mode", false)

    fun saveTunnel(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("tunnel_mode", on).apply()

    fun tunnelBlacklisted(context: Context): Boolean =
        prefs(context).getBoolean("tunnel_blacklisted", false)

    fun saveTunnelBlacklisted(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("tunnel_blacklisted", on).apply()

    /** 帧率仅无缝匹配，默认开。 */
    fun frameRateSeamless(context: Context): Boolean =
        prefs(context).getBoolean("frame_rate_seamless", true)

    fun saveFrameRateSeamless(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("frame_rate_seamless", on).apply()

    fun ijkPreset(context: Context): DecodePolicy.IjkPreset =
        DecodePolicy.IjkPreset.parse(
            prefs(context).getString("ijk_live_preset", null)
        )

    fun saveIjkPreset(context: Context, preset: DecodePolicy.IjkPreset) =
        prefs(context).edit().putString("ijk_live_preset", preset.name).apply()

    fun softLoad(context: Context): DecodePolicy.SoftLoad =
        DecodePolicy.SoftLoad.parse(
            prefs(context).getString("soft_load", null)
        )

    fun saveSoftLoad(context: Context, load: DecodePolicy.SoftLoad) =
        prefs(context).edit().putString("soft_load", load.name).apply()

    /** 解码路径学习档案（不改用户引擎/硬软设置）。 */
    fun decodePathRecords(
        context: Context,
    ): List<DecodePolicy.PathRecord> = DecodePolicy.decodeRecords(
        prefs(context).getString("decode_path_records", "") ?: ""
    )

    fun saveDecodePathRecords(
        context: Context, records: List<DecodePolicy.PathRecord>,
    ) = prefs(context).edit()
        .putString("decode_path_records", DecodePolicy.encodeRecords(records))
        .apply()

    /** 直播缓冲档（1.0.21）：稳定默认/均衡/低延迟。 */
    fun liveBufferMode(context: Context) =
        app.fnstream.mobile.core.LiveBufferPolicy.Mode.parse(
            prefs(context).getString("live_buffer_mode", null))

    fun saveLiveBufferMode(
        context: Context,
        mode: app.fnstream.mobile.core.LiveBufferPolicy.Mode,
    ) = prefs(context).edit().putString("live_buffer_mode", mode.name).apply()

    /** 上一轮直播重缓冲次数，EXO 缓冲自动档用。 */
    fun lastRebufferCount(context: Context): Int =
        prefs(context).getInt("live_rebuffer_count", 0)

    fun saveLastRebufferCount(context: Context, count: Int) =
        prefs(context).edit().putInt("live_rebuffer_count", count).apply()

    /** 预载：下一集预载开关与提前秒数。 */
    fun preload(context: Context): Boolean =
        prefs(context).getBoolean("preload_next", true)

    fun savePreload(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("preload_next", on).apply()

    fun preloadSec(context: Context): Int =
        prefs(context).getInt("preload_sec", 60)

    fun savePreloadSec(context: Context, sec: Int) =
        prefs(context).edit().putInt("preload_sec", sec).apply()

    fun userAgent(context: Context): String =
        prefs(context).getString("user_agent", "fnStream-TV/1.0.0")
            ?.ifBlank { "fnStream-TV/1.0.0" } ?: "fnStream-TV/1.0.0"

    fun saveUserAgent(context: Context, ua: String) =
        prefs(context).edit().putString("user_agent", ua.trim()).apply()

    /** mpv.conf 原文（每行 key=value，# 注释），MPV 引擎启动时套用。 */
    fun mpvConf(context: Context): String =
        prefs(context).getString("mpv_conf", "") ?: ""

    fun saveMpvConf(context: Context, text: String) =
        prefs(context).edit().putString("mpv_conf", text).apply()

    /** HLS 广告拦截（1.0.13）：默认开，加密清单不拦，可关。 */
    fun hlsAdBlock(context: Context): Boolean =
        prefs(context).getBoolean("hls_ad_block", true)

    fun saveHlsAdBlock(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("hls_ad_block", on).apply()

    /** MPV 后端档位（1.0.13）：自动沿用旧 gpu-next/vulkan 开关。 */
    fun mpvBackendTier(
        context: Context,
    ): app.fnstream.mobile.core.MpvBackendTier =
        app.fnstream.mobile.core.MpvBackendTier.fromKey(
            prefs(context).getString("mpv_backend_tier", null)
        )

    fun saveMpvBackendTier(
        context: Context,
        tier: app.fnstream.mobile.core.MpvBackendTier,
    ) = prefs(context).edit()
        .putString("mpv_backend_tier", tier.key).apply()

    /** 播放倍速持久化（1.0.13 换源换集/重进保持一致）。 */
    fun playSpeed(context: Context): Float =
        app.fnstream.mobile.core.PlaybackContinuity.normalizeSpeed(
            prefs(context).getFloat("play_speed", 1.0f)
        )

    fun savePlaySpeed(context: Context, speed: Float) =
        prefs(context).edit().putFloat(
            "play_speed",
            app.fnstream.mobile.core.PlaybackContinuity
                .normalizeSpeed(speed),
        ).apply()

    /** 解析 mpv.conf 为选项表（纯逻辑可单测）。 */
    fun parseMpvConf(text: String): Map<String, String> =
        text.lines().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                return@mapNotNull null
            }
            val idx = trimmed.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = trimmed.substring(0, idx).trim()
            val value = trimmed.substring(idx + 1).trim()
            if (key.isEmpty()) null else key to value
        }.toMap()
}

/** 设置行（参考图形态）：整行绿底、左名右值、焦点白描边，OK 切换/打开。 */
@Composable
private fun SettingRow(
    name: String,
    value: String,
    onClick: () -> Unit,
) {
    var focused by remember {
        mutableStateOf(false)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(
                RoundedCornerShape(10.dp)
            )
            .background(
                if (focused) {
                    Accent
                } else {
                    ThemeState.palette.chipBg
                }
            )
            .border(
                if (focused) 3.dp else 0.dp,
                if (focused) {
                    ThemeState.palette.focusBorder
                } else {
                    Color.Transparent
                },
                RoundedCornerShape(10.dp),
            )
            .onFocusChanged {
                focused = it.isFocused
            }
            .clickable { onClick() }
            .padding(
                horizontal = 18.dp, vertical = 14.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name, color = if (focused) ThemeState.palette.focusFg else TextMain,
            style = MaterialTheme
                .typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (value.isNotEmpty()) {
            Text(
                value, color = if (focused) ThemeState.palette.focusFg else TextMain,
                style = MaterialTheme
                    .typography.bodyLarge,
            )
        }
    }
}

/**
 * 播放设置卡（1.0.25 精简，池田要求解码设置太多该去掉去掉）：
 * 主区只留必要项——播放引擎 / 解码方式（自动/硬件
 * MediaCodec/FFmpeg 软解，参考 FongMi）/ 指定解码器 /
 * 缩放 / 长按倍速 / 后台 / 预载 / User-Agent / HLS 广告
 * 拦截；隧道/缓冲档/gpu-next/vulkan/MPV 后端/画质锁/
 * 音频直通/IJK 预设/软解降负载/OSD 诊断/帧率/mpv.conf
 * 等折叠进「高级设置」默认收起。所有旧偏好键不变，
 * 迁移不丢（显式改过的值在高级设置里原样保留）。
 */
@Composable
fun PlaybackSettingsCard() {
    val context = LocalContext.current
    var engine by remember {
        mutableStateOf(EnginePrefs.load(context))
    }
    var decodeMode by remember {
        mutableStateOf(DecodePrefs.load(context))
    }
    var gpuNext by remember {
        mutableStateOf(PlaybackPrefs.gpuNext(context))
    }
    var vulkan by remember {
        mutableStateOf(PlaybackPrefs.vulkan(context))
    }
    var scaleMode by remember {
        mutableIntStateOf(
            PlaybackPrefs.scaleMode(context)
        )
    }
    var longSpeed by remember {
        mutableStateOf(
            PlaybackPrefs.longPressSpeed(context)
        )
    }
    var background by remember {
        mutableStateOf(
            PlaybackPrefs.backgroundPlay(context)
        )
    }
    var osdDiag by remember {
        mutableStateOf(PlaybackPrefs.osdDiag(context))
    }
    var liveBufferMode by remember {
        mutableStateOf(PlaybackPrefs.liveBufferMode(context))
    }
    var qualityLock by remember {
        mutableStateOf(PlaybackPrefs.qualityLock(context))
    }
    var audioPref by remember {
        mutableStateOf(PlaybackPrefs.audioPref(context))
    }
    var tunnel by remember {
        mutableStateOf(PlaybackPrefs.tunnel(context))
    }
    var frameRate by remember {
        mutableStateOf(PlaybackPrefs.frameRateSeamless(context))
    }
    var ijkPreset by remember {
        mutableStateOf(PlaybackPrefs.ijkPreset(context))
    }
    var softLoad by remember {
        mutableStateOf(PlaybackPrefs.softLoad(context))
    }
    var preload by remember {
        mutableStateOf(PlaybackPrefs.preload(context))
    }
    var preloadSec by remember {
        mutableIntStateOf(
            PlaybackPrefs.preloadSec(context)
        )
    }
    var hlsAdBlock by remember {
        mutableStateOf(PlaybackPrefs.hlsAdBlock(context))
    }
    var mpvTier by remember {
        mutableStateOf(PlaybackPrefs.mpvBackendTier(context))
    }
    var showMpvConf by remember {
        mutableStateOf(false)
    }
    var showUa by remember {
        mutableStateOf(false)
    }
    var showPreload by remember {
        mutableStateOf(false)
    }
    var mpvConfText by remember {
        mutableStateOf(PlaybackPrefs.mpvConf(context))
    }
    var specifiedDecoder by remember {
        mutableStateOf(DecodePrefs.specifiedDecoder(context))
    }
    val decoderNames = remember { DecodePrefs.videoDecoderNames() }
    var showAdvanced by remember { mutableStateOf(false) }
    var uaText by remember {
        mutableStateOf(PlaybackPrefs.userAgent(context))
    }
    Column(
        Modifier
            .fillMaxWidth()
            .glass(16.dp)
            .padding(16.dp),
        verticalArrangement =
            Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "播放设置", color = TextMain,
            style = MaterialTheme
                .typography.titleLarge,
        )
        SettingRow("播放引擎", engine.label) {
            engine = engine.next()
            EnginePrefs.save(context, engine)
        }
        SettingRow("解码方式", decodeMode.label) {
            decodeMode = decodeMode.next()
            DecodePrefs.save(context, decodeMode)
        }
        SettingRow(
            "指定解码器",
            specifiedDecoder.ifEmpty { "自动（不指定）" },
        ) {
            val options = listOf("") + decoderNames
            val pos = options.indexOf(specifiedDecoder)
            specifiedDecoder = options[(pos + 1) % options.size]
            DecodePrefs.saveSpecifiedDecoder(context, specifiedDecoder)
        }
        SettingRow("缩放比例", PlaybackPrefs.scaleLabel(scaleMode)) {
            scaleMode = (scaleMode + 1) % 3
            PlaybackPrefs.saveScaleMode(context, scaleMode)
        }
        SettingRow(
            "长按倍速",
            "${longSpeed.toInt()} 倍",
        ) {
            longSpeed = when (longSpeed) {
                2.0f -> 3.0f
                3.0f -> 4.0f
                4.0f -> 1.5f
                else -> 2.0f
            }
            PlaybackPrefs.saveLongPressSpeed(context, longSpeed)
        }
        SettingRow("后台播放", if (background) "开" else "关") {
            background = !background
            PlaybackPrefs.saveBackgroundPlay(context, background)
        }
        SettingRow(
            "预载设置",
            if (preload) "开 · 提前 ${preloadSec} 秒" else "关",
        ) { showPreload = true }
        SettingRow("User-Agent", uaText) { showUa = true }
        SettingRow(
            "HLS广告拦截",
            (if (hlsAdBlock) "开" else "关") + " · " +
                app.fnstream.mobile.core.HlsAdStats.summary(),
        ) {
            hlsAdBlock = !hlsAdBlock
            PlaybackPrefs.saveHlsAdBlock(context, hlsAdBlock)
        }
        SettingRow(
            "高级设置",
            if (showAdvanced) "收起" else "展开",
        ) { showAdvanced = !showAdvanced }
        if (showAdvanced) {
            SettingRow("mpv.conf", if (mpvConfText.isBlank()) "" else "已自定义") {
                showMpvConf = true
            }
            SettingRow("gpu-next", if (gpuNext) "开" else "关") {
                gpuNext = !gpuNext
                PlaybackPrefs.saveGpuNext(context, gpuNext)
            }
            SettingRow("vulkan", if (vulkan) "开" else "关") {
                vulkan = !vulkan
                PlaybackPrefs.saveVulkan(context, vulkan)
            }
            SettingRow("MPV后端档位", mpvTier.label) {
                mpvTier = mpvTier.next()
                PlaybackPrefs.saveMpvBackendTier(context, mpvTier)
            }
            SettingRow("画质锁档", qualityLock.label) {
                qualityLock = qualityLock.next()
                PlaybackPrefs.saveQualityLock(context, qualityLock)
            }
            SettingRow("音频直通", audioPref.label) {
                audioPref = audioPref.next()
                PlaybackPrefs.saveAudioPref(context, audioPref)
            }
            SettingRow("高真探测", HiFiProbe.summary(context)) {}
            SettingRow("直播缓冲档", liveBufferMode.label) {
                liveBufferMode = liveBufferMode.next()
                PlaybackPrefs.saveLiveBufferMode(context, liveBufferMode)
            }
            SettingRow("直播OSD诊断", if (osdDiag) "开" else "关") {
                osdDiag = !osdDiag
                PlaybackPrefs.saveOsdDiag(context, osdDiag)
            }
            SettingRow("隧道模式", if (tunnel) "开" else "关") {
                tunnel = !tunnel
                PlaybackPrefs.saveTunnel(context, tunnel)
                if (tunnel) PlaybackPrefs.saveTunnelBlacklisted(context, false)
            }
            SettingRow("帧率无缝匹配", if (frameRate) "开" else "关") {
                frameRate = !frameRate
                PlaybackPrefs.saveFrameRateSeamless(context, frameRate)
            }
            SettingRow("IJK直播预设", ijkPreset.label) {
                ijkPreset = ijkPreset.next()
                PlaybackPrefs.saveIjkPreset(context, ijkPreset)
            }
            SettingRow("软解降负载", softLoad.label) {
                softLoad = softLoad.next()
                PlaybackPrefs.saveSoftLoad(context, softLoad)
            }
            SettingRow(
                "MPV版本",
                app.fnstream.mobile.core.MpvBackendPolicy
                    .versionSummary("", ""),
            ) {}
            SettingRow("杜比视界路径", DolbyVisionProbe.summary(context)) {}
            Text(
                "三引擎 EXO/IJK/MPV 直播点播共用；gpu-next/vulkan/mpv.conf " +
                    "只对 MPV 生效；长按 OK 倍速播放、松开恢复。" +
                    "HLS 广告拦截只对 EXO 生效（加密清单不拦，误杀熔断放行），" +
                    "MPV/IJK 内部拉清单拦不了。指定解码器只对 EXO 生效，" +
                    "改后重进播放生效。MPV native 本包未升级" +
                    "（离线仓只有 libmpv-android 1.0.0），后端档位改后重进播放生效。",
                color = TextSub,
                style = MaterialTheme
                    .typography.bodySmall,
            )
        }
    }
    if (showMpvConf) {
        TvSheet(title = "mpv.conf", onDismiss = { showMpvConf = false }) {
            Column(
                verticalArrangement =
                    Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "每行 key=value，如 hwdec=mediacodec-copy、" +
                        "cache=yes；MPV 引擎启动时套用，改后重进播放生效。",
                    color = TextSub,
                )
                QrOutlinedTextField(
                    value = mpvConfText,
                    onValueChange = { mpvConfText = it },
                    scanLabel = "mpv.conf",
                    label = { Text("mpv.conf") },
                    singleLine = false,
                    modifier = Modifier
                        .fillMaxWidth(),
                )
                Row(
                    horizontalArrangement =
                        Arrangement
                            .spacedBy(12.dp),
                ) {
                    TvButton("保存", onClick = {
                        PlaybackPrefs.saveMpvConf(context, mpvConfText)
                        showMpvConf = false
                    })
                    TvButton("清空", onClick = {
                        mpvConfText = ""
                        PlaybackPrefs.saveMpvConf(context, "")
                    })
                    TvButton("取消", onClick = { showMpvConf = false })
                }
            }
        }
    }
    if (showUa) {
        TvSheet(title = "User-Agent", onDismiss = { showUa = false }) {
            Column(
                verticalArrangement =
                    Arrangement.spacedBy(12.dp),
            ) {
                QrOutlinedTextField(
                    value = uaText,
                    onValueChange = { uaText = it },
                    scanLabel = "User-Agent",
                    label = {
                        Text("User-Agent")
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth(),
                )
                Row(
                    horizontalArrangement =
                        Arrangement
                            .spacedBy(12.dp),
                ) {
                    TvButton("保存", onClick = {
                        PlaybackPrefs.saveUserAgent(context, uaText)
                        uaText = PlaybackPrefs.userAgent(context)
                        showUa = false
                    })
                    TvButton("恢复默认", onClick = {
                        uaText = "fnStream-TV/1.0.0"
                        PlaybackPrefs.saveUserAgent(context, uaText)
                    })
                    TvButton("取消", onClick = { showUa = false })
                }
            }
        }
    }
    if (showPreload) {
        TvSheet(title = "预载设置", onDismiss = { showPreload = false }) {
            Column(
                verticalArrangement =
                    Arrangement.spacedBy(8.dp),
            ) {
                SettingRow(
                    "预载下一集", if (preload) "开" else "关",
                ) {
                    preload = !preload
                    PlaybackPrefs.savePreload(context, preload)
                }
                SettingRow("提前预载", "${preloadSec} 秒") {
                    preloadSec = when (preloadSec) {
                        30 -> 60
                        60 -> 120
                        120 -> 0
                        else -> 30
                    }
                    PlaybackPrefs.savePreloadSec(context, preloadSec)
                }
                Text(
                    "点播剩余时间到提前秒数时后台预取下一集播放地址，" +
                        "切集更快；不预下载视频文件。",
                    color = TextSub,
                )
                TvButton("完成", onClick = { showPreload = false })
            }
        }
    }
}
