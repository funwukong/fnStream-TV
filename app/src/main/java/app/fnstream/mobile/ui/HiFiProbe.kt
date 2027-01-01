package app.fnstream.mobile.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.view.Display
import app.fnstream.mobile.core.HiFi

/** 高真探测（1.0.16）：显示 HDR 声明 + 音频输出设备直通编码，缓存。 */
object HiFiProbe {
    @Volatile private var hdrTypes: Set<String>? = null
    @Volatile private var encodings: Set<Int>? = null

    fun displayHdrTypes(context: Context): Set<String> {
        hdrTypes?.let { return it }
        val result = runCatching<Set<String>> {
            val wm = context.getSystemService(Context.WINDOW_SERVICE)
                as android.view.WindowManager
            @Suppress("DEPRECATION")
            val types = wm.defaultDisplay.hdrCapabilities.supportedHdrTypes
            types.toList().mapNotNull {
                when (it) {
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "DV"
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                    Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                    else -> null
                }
            }.toSet()
        }.getOrDefault(emptySet())
        hdrTypes = result
        return result
    }

    fun audioEncodings(context: Context): Set<Int> {
        encodings?.let { return it }
        val result = runCatching<Set<Int>> {
            val am = context.getSystemService(Context.AUDIO_SERVICE)
                as AudioManager
            val out = mutableSetOf<Int>()
            for (d in am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (d.type == AudioDeviceInfo.TYPE_HDMI ||
                    d.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                    d.type == AudioDeviceInfo.TYPE_HDMI_EARC ||
                    d.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                ) {
                    out += d.encodings.toSet()
                }
            }
            out
        }.getOrDefault(emptySet())
        encodings = result
        return result
    }

    fun summary(context: Context): String =
        "显示HDR " + displayHdrTypes(context)
            .ifEmpty { setOf("无声明") }.joinToString("/") +
            " · 音频直通编码 " + audioEncodings(context)
            .ifEmpty { setOf(-1) }.joinToString("/") {
                if (it < 0) "无" else it.toString()
            }

    /** 锁档选轨：轨道组内单遍选最高码率变体并 override（AUTO 不 override 保 ABR）。 */
    fun applyQualityLock(
        player: androidx.media3.exoplayer.ExoPlayer,
        tracks: androidx.media3.common.Tracks,
        lock: HiFi.QualityLock,
    ) {
        if (lock == HiFi.QualityLock.AUTO_HIGHEST) return
        for (group in tracks.groups) {
            if (group.type != androidx.media3.common.C.TRACK_TYPE_VIDEO) continue
            if (group.length < 2) continue
            val variants = (0 until group.length).map { i ->
                val f = group.getTrackFormat(i)
                HiFi.Variant(
                    f.width, f.height, f.bitrate, f.frameRate,
                    f.codecs, f.sampleMimeType, group.isTrackSupported(i),
                )
            }
            val pick = HiFi.pickVariant(variants, lock)
            if (pick >= 0 && !group.isTrackSelected(pick)) {
                player.trackSelectionParameters =
                    player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(
                            androidx.media3.common.TrackSelectionOverride(
                                group.mediaTrackGroup, pick,
                            )
                        ).build()
            }
            return
        }
    }
}
