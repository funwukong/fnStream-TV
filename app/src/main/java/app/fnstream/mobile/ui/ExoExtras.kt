package app.fnstream.mobile.ui

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.DolbyVisionPolicy
import app.fnstream.mobile.core.DrmDecl
import app.fnstream.mobile.core.DrmType
import app.fnstream.mobile.core.DvCapability
import app.fnstream.mobile.core.HlsAdFilter
import app.fnstream.mobile.core.HlsAdStats
import app.fnstream.mobile.core.IptvChannel
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * HLS 广告拦截拦截器（1.0.13）：只处理 .m3u8/清单响应，
 * 规则过滤广告分片并计数；加密/主清单/熔断时原样放行
 * （判定在 core HlsAdFilter）。开关现读偏好，关即直通。
 * 只对 EXO 生效（MPV/IJK 内部拉清单无法拦截，设置页明示）。
 */
class HlsAdInterceptor(
    private val enabled: () -> Boolean,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (!enabled() || !response.isSuccessful) return response
        val url = request.url.toString().lowercase()
        val contentType = response.header("Content-Type")
            .orEmpty().lowercase()
        val looksPlaylist = url.contains(".m3u8") ||
            contentType.contains("mpegurl") ||
            contentType.contains("vnd.apple")
        if (!looksPlaylist) return response
        val body = response.body ?: return response
        // 清单体积封顶：超大响应不读不拦，避免拖慢/爆内存
        val length = body.contentLength()
        if (length > MAX_PLAYLIST_BYTES) return response
        // peek 不消费原 body：不拦截时原样返回，零副作用
        val text = try {
            response.peekBody(MAX_PLAYLIST_BYTES).string()
        } catch (_: Exception) {
            return response
        }
        if (!text.trimStart().startsWith("#EXTM3U")) return response
        val result = HlsAdFilter.filter(text, enabled = true)
        if (result.removedSegments == 0) return response
        if (result.removedSegments > 0) {
            HlsAdStats.record(result)
            Diag.log(
                "hls-ad",
                "拦截广告分片 ${result.removedSegments} 个" +
                    "（CUE 段 ${result.removedCueBlocks}）",
            )
        }
        return response.newBuilder()
            .body(
                result.text.toResponseBody(
                    "application/vnd.apple.mpegurl".toMediaType()
                )
            )
            .removeHeader("Content-Length")
            .build()
    }

    companion object {
        const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
    }
}

/**
 * DRM 声明传递 EXO（1.0.13）：KODIPROP license_type/key/headers
 * 解析结果随频道进 MediaItem DrmConfiguration + 会话管理器。
 * ClearKey 用 LocalMediaDrmCallback（密钥来自用户订阅声明，
 * 包内不内置任何密钥）；Widevine/PlayReady 用许可证地址+
 * 请求头。无声明返回 null/UNSUPPORTED，不影响普通频道。
 */
object DrmExo {
    fun uuidOf(type: DrmType): java.util.UUID? = when (type) {
        DrmType.CLEARKEY -> C.CLEARKEY_UUID
        DrmType.WIDEVINE -> C.WIDEVINE_UUID
        DrmType.PLAYREADY -> C.PLAYREADY_UUID
        DrmType.UNKNOWN -> null
    }

    /** 频道 DRM 声明→MediaItem DrmConfiguration（无声明 null）。 */
    fun drmConfiguration(channel: IptvChannel?): MediaItem.DrmConfiguration? {
        val drm = channel?.drm ?: return null
        if (!drm.isDeclared) return null
        val uuid = uuidOf(drm.type) ?: return null
        val builder = MediaItem.DrmConfiguration.Builder(uuid)
        if (drm.type != DrmType.CLEARKEY) {
            val url = drm.licenseUrl()
            if (url.startsWith("http://", true) ||
                url.startsWith("https://", true)
            ) {
                builder.setLicenseUri(url)
            }
            val headers = drm.mergedLicenseHeaders()
            if (headers.isNotEmpty()) {
                builder.setLicenseRequestHeaders(headers)
            }
        }
        return builder.build()
    }

    /**
     * 会话管理器提供者：现读当前频道 DRM 声明建管理器。
     * ClearKey 本地密钥集为空（声明无法识别）时明示不支持，
     * 不造假密钥；许可证地址缺失同理。
     */
    fun sessionManagerProvider(
        currentDrm: () -> DrmDecl?,
        dataSourceFactory: DataSource.Factory,
    ): DrmSessionManagerProvider = DrmSessionManagerProvider { mediaItem ->
        val drm = currentDrm()
        if (drm == null || !drm.isDeclared ||
            mediaItem.localConfiguration?.drmConfiguration == null
        ) {
            return@DrmSessionManagerProvider DrmSessionManager.DRM_UNSUPPORTED
        }
        val uuid = uuidOf(drm.type)
            ?: return@DrmSessionManagerProvider DrmSessionManager.DRM_UNSUPPORTED
        val callback: androidx.media3.exoplayer.drm.MediaDrmCallback? =
            if (drm.type == DrmType.CLEARKEY) {
                val keySet = drm.clearKeyKeySetJson()
                if (keySet.isEmpty()) {
                    Diag.log("drm", "ClearKey 声明无法识别，无本地密钥集")
                    null
                } else {
                    LocalMediaDrmCallback(
                        keySet.toByteArray(Charsets.UTF_8)
                    )
                }
            } else {
                val url = drm.licenseUrl()
                if (!url.startsWith("http://", true) &&
                    !url.startsWith("https://", true)
                ) {
                    Diag.log("drm", "许可证地址缺失，DRM 不可用")
                    null
                } else {
                    HttpMediaDrmCallback(url, dataSourceFactory).apply {
                        drm.mergedLicenseHeaders().forEach { (k, v) ->
                            setKeyRequestProperty(k, v)
                        }
                    }
                }
            }
        if (callback == null) {
            return@DrmSessionManagerProvider DrmSessionManager.DRM_UNSUPPORTED
        }
        Diag.log("drm", "DRM 会话 ${drm.type}（声明来自订阅）")
        DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(
                uuid, FrameworkMediaDrm.DEFAULT_PROVIDER,
            )
            .setPlayClearSamplesWithoutKeys(true)
            .build(callback)
    }
}

/**
 * 杜比视界能力探测（1.0.13）：枚举 MediaCodecList 的
 * video/dolby-vision 硬件解码器与 profile、HEVC 硬解、
 * 显示 HDR10、包内 RPU 转换组件（libdovi.so 是否存在，
 * 当前包内没有→转换档跳过并明示）。结果缓存。
 */
object DolbyVisionProbe {
    @Volatile private var cached: DvCapability? = null

    fun capability(context: Context): DvCapability {
        cached?.let { return it }
        val result = runCatching {
            var nativeDv = false
            val profiles = mutableSetOf<Int>()
            var hevc = false
            val list = android.media.MediaCodecList(
                android.media.MediaCodecList.REGULAR_CODECS,
            )
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                val types = info.supportedTypes.map { it.lowercase() }
                if (MimeTypes.VIDEO_H265 in types &&
                    app.fnstream.mobile.core.DecodeSelect
                        .isHardwareDecoder(info.name)
                ) {
                    hevc = true
                }
                if (!DolbyVisionPolicy.isDolbyVisionMime(
                        types.firstOrNull {
                            DolbyVisionPolicy.isDolbyVisionMime(it)
                        }
                    )
                ) {
                    continue
                }
                if (!app.fnstream.mobile.core.DecodeSelect
                        .isHardwareDecoder(info.name)
                ) {
                    continue
                }
                nativeDv = true
                runCatching {
                    val caps = info.getCapabilitiesForType(
                        MimeTypes.VIDEO_DOLBY_VISION
                    )
                    for (pl in caps.profileLevels) {
                        // MediaCodecInfo.CodecProfileLevel.profile
                        // 对 DV 即 profile 号（1/2/4/5/7/8 等）
                        if (pl.profile in 1..9) profiles += pl.profile
                    }
                }
            }
            var displayHdr10 = false
            runCatching {
                val wm = context.getSystemService(
                    Context.WINDOW_SERVICE
                ) as android.view.WindowManager
                @Suppress("DEPRECATION")
                val hdr = wm.defaultDisplay.hdrCapabilities
                displayHdr10 = hdr.supportedHdrTypes.any {
                    it == android.view.Display.HdrCapabilities
                        .HDR_TYPE_HDR10
                }
            }
            // RPU 转换组件探测：native 库目录有 libdovi.so 才算有
            val nativeDir = context.applicationInfo.nativeLibraryDir
            val hasDovi = nativeDir != null &&
                java.io.File(nativeDir, "libdovi.so").exists()
            DvCapability(
                nativeDecoder = nativeDv,
                nativeProfiles = profiles,
                rpuConverter = hasDovi,
                displayHdr10 = displayHdr10,
                hevcDecoder = hevc,
            )
        }.getOrDefault(DvCapability())
        Diag.log(
            "dv",
            "DV 探测 原生=${result.nativeDecoder}" +
                " profiles=${result.nativeProfiles}" +
                " RPU转换组件=${result.rpuConverter}" +
                " HDR10显示=${result.displayHdr10}" +
                " HEVC硬解=${result.hevcDecoder}",
        )
        cached = result
        return result
    }

    fun summary(context: Context): String {
        val cap = capability(context)
        return when {
            cap.nativeDecoder ->
                "原生 DV 解码" +
                    if (cap.nativeProfiles.isNotEmpty()) {
                        "（Profile ${cap.nativeProfiles.sorted()
                            .joinToString("/")}）"
                    } else {
                        ""
                    }
            cap.rpuConverter -> "无原生，RPU 转换 P8.1"
            cap.hevcDecoder ->
                "无原生且包内无 RPU 转换组件，DV7/8 走 HDR10 基底层"
            else -> "本机无 DV/HEVC 硬解，DV 流可能播不了"
        }
    }
}
