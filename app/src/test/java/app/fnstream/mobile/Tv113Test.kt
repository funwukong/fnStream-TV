package app.fnstream.mobile

import app.fnstream.mobile.core.CustomTheme
import app.fnstream.mobile.core.DolbyVisionPolicy
import app.fnstream.mobile.core.DrmDecl
import app.fnstream.mobile.core.DrmType
import app.fnstream.mobile.core.DvCapability
import app.fnstream.mobile.core.DvPath
import app.fnstream.mobile.core.DvSessionFallback
import app.fnstream.mobile.core.FocusRestorePolicy
import app.fnstream.mobile.core.HlsAdFilter
import app.fnstream.mobile.core.HlsAdStats
import app.fnstream.mobile.core.IptvParser
import app.fnstream.mobile.core.KodiPropParser
import app.fnstream.mobile.core.LineHeaders
import app.fnstream.mobile.core.MpvBackendPolicy
import app.fnstream.mobile.core.MpvBackendTier
import app.fnstream.mobile.core.NativeTrackKind
import app.fnstream.mobile.core.NativeTracks
import app.fnstream.mobile.core.PlaybackContinuity
import app.fnstream.mobile.core.TvTheme
import app.fnstream.mobile.core.Wallpaper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.13 Silent1566/webhtv 借鉴 3-4-5-9-10-11-12-14-15 单测。 */
class Tv113Test {

    // ---- 3 逐线头解析 ----

    @Test fun extHttpAndVlcOptAndKodiPropMerge() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="央视",CCTV1
            #EXTHTTP:{"User-Agent":"UA-1","Origin":"https://o.example"}
            #EXTVLCOPT:http-referrer=https://ref.example/
            #KODIPROP:inputstream.adaptive.stream_headers=X-Custom=abc&User-Agent=UA-2
            https://example.com/cctv1.m3u8
        """.trimIndent()
        val ch = IptvParser.parse(m3u).single()
        assertEquals("UA-2", ch.headers["User-Agent"])
        assertEquals("https://o.example", ch.headers["Origin"])
        assertEquals("https://ref.example/", ch.headers["Referer"])
        assertEquals("abc", ch.headers["X-Custom"])
        assertEquals("UA-2", ch.ua)
        assertEquals("https://ref.example/", ch.referer)
    }

    @Test fun pipeParamsOverrideTagsAndFormat() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1,频道A
            #EXTVLCOPT:http-user-agent=TagUA
            https://example.com/a.m3u8|User-Agent=PipeUA&Referer=https://r.example&Origin=https://o.example&format=hls
        """.trimIndent()
        val ch = IptvParser.parse(m3u).single()
        assertEquals("https://example.com/a.m3u8", ch.url)
        assertEquals("PipeUA", ch.headers["User-Agent"])
        assertEquals("https://r.example", ch.headers["Referer"])
        assertEquals("https://o.example", ch.headers["Origin"])
        assertEquals("hls", ch.format)
    }

    @Test fun pipeHeaderJsonAndColonForms() {
        val json = LineHeaders.parsePipe(
            "https://e.com/x.m3u8|header={\"User-Agent\":\"JUA\",\"X-A\":\"1\"}"
        )
        assertEquals("JUA", json.headers["User-Agent"])
        assertEquals("1", json.headers["X-A"])
        val colon = LineHeaders.parsePipe(
            "https://e.com/x.m3u8|header=User-Agent: CUA"
        )
        assertEquals("CUA", colon.headers["User-Agent"])
        // 地址本身含 | 无 = 不拆
        val plain = LineHeaders.parsePipe("https://e.com/x|y.m3u8")
        assertEquals("https://e.com/x|y.m3u8", plain.url)
    }

    @Test fun txtPipeCompat() {
        val txt = """
            央视,#genre#
            CCTV1,https://example.com/1.m3u8|ua=TxtUA&format=dash
        """.trimIndent()
        val ch = IptvParser.parse(txt).single()
        assertEquals("https://example.com/1.m3u8", ch.url)
        assertEquals("TxtUA", ch.headers["User-Agent"])
        assertEquals("dash", ch.format)
    }

    @Test fun headerSanitizeAndMpvEscape() {
        val clean = LineHeaders.sanitize(
            mapOf(
                "user-agent" to "UA\r\nInjected: x",
                "Bad Name" to "v",
                "x-custom-head" to "ok",
            )
        )
        assertEquals("UAInjected: x", clean["User-Agent"])
        assertFalse(clean.containsKey("Bad Name"))
        assertEquals("ok", clean["X-Custom-Head"])
        val fields = LineHeaders.mpvHeaderFields(
            mapOf("Cookie" to "a=1,b=2")
        )
        assertEquals("Cookie: a=1\\,b=2", fields)
    }

    // ---- 14 DRM 声明解析 ----

    @Test fun kodiPropDrmClearKey() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1,加密台
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100
            #KODIPROP:inputstream.adaptive.manifest_type=mpd
            https://example.com/drm.mpd
        """.trimIndent()
        val ch = IptvParser.parse(m3u).single()
        assertEquals("dash", ch.format)
        assertEquals(DrmType.CLEARKEY, ch.drm?.type)
        val json = ch.drm!!.clearKeyKeySetJson()
        assertTrue(json.contains("\"kty\":\"oct\""))
        // hex 转 base64url 后不含原 hex 明文串
        assertFalse(json.contains("0011223344556677"))
    }

    @Test fun kodiPropDrmWidevineLicenseHeaders() {
        val type = KodiPropParser.parse(
            "#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha"
        )
        assertEquals(DrmType.WIDEVINE, type.drmType)
        val decl = DrmDecl(
            type = DrmType.WIDEVINE,
            licenseKey = "https://lic.example/wv|User-Agent=LicUA",
            licenseHeaders = mapOf("X-Token" to "t1"),
        )
        assertEquals("https://lic.example/wv", decl.licenseUrl())
        assertEquals("LicUA", decl.mergedLicenseHeaders()["User-Agent"])
        assertEquals("t1", decl.mergedLicenseHeaders()["X-Token"])
        // 无声明不造假
        assertFalse(DrmDecl().isDeclared)
        assertEquals("", DrmDecl(DrmType.CLEARKEY, "garbage")
            .clearKeyKeySetJson())
    }

    // ---- 4 详情焦点恢复 ----

    @Test fun focusRestoreExactAndNearest() {
        val ids = listOf(
            "action:play", "line:g1", "episode:0", "episode:1",
            "episode:2",
        )
        assertEquals(
            "episode:1",
            FocusRestorePolicy.pickRestore("episode:1", ids),
        )
        // 原集消失（换季集数变少）落同组最近
        assertEquals(
            "episode:2",
            FocusRestorePolicy.pickRestore("episode:9", ids),
        )
        assertEquals(
            "action:play",
            FocusRestorePolicy.pickRestore("gone", ids, "action:play"),
        )
        assertNull(FocusRestorePolicy.pickRestore("x", emptyList()))
        assertEquals(
            "line:guid-1",
            FocusRestorePolicy.stableId("line", "guid-1"),
        )
    }

    // ---- 5 换源换集保持进度倍速 ----

    @Test fun continuityKeepPositionAndSpeed() {
        // 换源保持进度，不二次跳片头
        assertEquals(
            30.0,
            PlaybackContinuity.resolveStartSec(30.0, 0.0, 3600.0, 90),
            0.001,
        )
        // 换集用续播点
        assertEquals(
            600.0,
            PlaybackContinuity.resolveStartSec(-1.0, 600.0, 3600.0, 90),
            0.001,
        )
        // 全新起播跳片头
        assertEquals(
            90.0,
            PlaybackContinuity.resolveStartSec(-1.0, 0.0, 3600.0, 90),
            0.001,
        )
        // 新线时长更短：起播点封顶片尾前 5 秒不越界播完
        assertEquals(
            595.0,
            PlaybackContinuity.resolveStartSec(3000.0, 0.0, 600.0, 0),
            0.001,
        )
        // 倍速归一
        assertEquals(1.5f, PlaybackContinuity.normalizeSpeed(1.5f))
        assertEquals(1.0f, PlaybackContinuity.normalizeSpeed(1.33f))
        assertEquals(2.0f, PlaybackContinuity.normalizeSpeed(2.0f))
    }

    // ---- 9 原生引擎轨道 ----

    @Test fun nativeTrackMapping() {
        val mpvAudio = NativeTracks.fromMpv(
            2, "audio", "中文", "zh", "aac", true,
        )!!
        assertEquals(NativeTrackKind.AUDIO, mpvAudio.kind)
        assertTrue(mpvAudio.displayLabel().contains("音轨"))
        assertTrue(mpvAudio.displayLabel().contains("中文"))
        val mpvSub = NativeTracks.fromMpv(
            3, "sub", "", "en", "ass", false,
        )!!
        assertEquals(NativeTrackKind.SUBTITLE, mpvSub.kind)
        assertNull(NativeTracks.fromMpv(1, "attachment", "", "", "", false))
        val ijk = NativeTracks.fromIjk(1, 2, "zh", "aac stereo", true)!!
        assertEquals(NativeTrackKind.AUDIO, ijk.kind)
        assertEquals(
            NativeTrackKind.SUBTITLE,
            NativeTracks.fromIjk(2, 4, "", "", false)?.kind,
        )
        assertNull(NativeTracks.fromIjk(0, 5, "", "", false))
        assertEquals("aid", NativeTracks.mpvSelectProperty(
            NativeTrackKind.AUDIO))
        assertEquals("sid", NativeTracks.mpvSelectProperty(
            NativeTrackKind.SUBTITLE))
        assertEquals(
            1,
            NativeTracks.filter(
                listOf(mpvAudio, mpvSub), NativeTrackKind.AUDIO,
            ).size,
        )
    }

    // ---- 10 HLS 广告拦截 ----

    private fun playlist(vararg segments: String): String =
        buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:10")
            for (seg in segments) {
                appendLine("#EXTINF:10.0,")
                appendLine(seg)
            }
            appendLine("#EXT-X-ENDLIST")
        }

    @Test fun hlsAdSegmentsFilteredAndCounted() {
        val text = playlist(
            "https://e.com/main1.ts",
            "https://ads.example.com/ad/preroll1.ts",
            "https://e.com/main2.ts",
            "https://e.com/main3.ts",
        )
        val result = HlsAdFilter.filter(text)
        assertEquals(1, result.removedSegments)
        assertFalse(result.text.contains("preroll1"))
        assertTrue(result.text.contains("main1.ts"))
        HlsAdStats.resetForTest()
        HlsAdStats.record(result)
        assertEquals(1, HlsAdStats.removedSegments)
        assertTrue(HlsAdStats.summary().contains("1"))
        HlsAdStats.resetForTest()
    }

    @Test fun hlsCueBlockFiltered() {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            main1.ts
            #EXT-X-CUE-OUT:30
            #EXTINF:10.0,
            cuead1.ts
            #EXTINF:10.0,
            cuead2.ts
            #EXT-X-CUE-IN
            #EXTINF:10.0,
            main2.ts
            #EXTINF:10.0,
            main3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val result = HlsAdFilter.filter(text)
        assertEquals(2, result.removedSegments)
        assertEquals(1, result.removedCueBlocks)
        assertFalse(result.text.contains("cuead"))
        assertTrue(result.text.contains("main2.ts"))
    }

    @Test fun hlsEncryptedMasterAndFuseNotFiltered() {
        val encrypted = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:10.0,
            https://ads.example.com/ad/x.ts
            #EXTINF:10.0,
            main.ts
        """.trimIndent()
        val enc = HlsAdFilter.filter(encrypted)
        assertEquals(0, enc.removedSegments)
        assertTrue(enc.skippedReason.contains("加密"))

        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000
            https://e.com/ad/variant.m3u8
        """.trimIndent()
        assertEquals(0, HlsAdFilter.filter(master).removedSegments)

        // 拟删过半熔断放行
        val mostlyAd = playlist(
            "https://e.com/ad/1.ts",
            "https://e.com/ad/2.ts",
            "https://e.com/main.ts",
        )
        val fused = HlsAdFilter.filter(mostlyAd)
        assertEquals(0, fused.removedSegments)
        assertTrue(fused.skippedReason.contains("熔断"))

        // 开关关直通
        assertEquals(
            0,
            HlsAdFilter.filter(
                playlist("https://e.com/ad/1.ts", "m.ts", "n.ts"),
                enabled = false,
            ).removedSegments,
        )
    }

    // ---- 11 杜比视界路径 ----

    @Test fun dolbyVisionPathDecision() {
        assertEquals(7, DolbyVisionPolicy.profileOfCodecs("dvhe.07.06"))
        assertEquals(8, DolbyVisionPolicy.profileOfCodecs("dvh1.08.01"))
        assertEquals(0, DolbyVisionPolicy.profileOfCodecs("hvc1.2.4"))
        val native = DvCapability(
            nativeDecoder = true, nativeProfiles = setOf(5, 7, 8),
            hevcDecoder = true,
        )
        assertEquals(
            DvPath.NATIVE, DolbyVisionPolicy.decide(7, native),
        )
        val converter = DvCapability(
            rpuConverter = true, hevcDecoder = true,
        )
        assertEquals(
            DvPath.P81_CONVERT,
            DolbyVisionPolicy.decide(7, converter),
        )
        // 无原生无转换组件（当前包内实况）落 HDR10 基底层并明示
        val baseOnly = DvCapability(hevcDecoder = true)
        assertEquals(
            DvPath.HDR10_BASE, DolbyVisionPolicy.decide(7, baseOnly),
        )
        assertTrue(
            DolbyVisionPolicy.describe(7, baseOnly)
                .contains("无 RPU 转换组件")
        )
        assertEquals(
            "video/hevc",
            DolbyVisionPolicy.preferredVideoMime(DvPath.HDR10_BASE),
        )
        // Profile 5 单层无基底层无原生 -> 不支持明示
        assertEquals(
            DvPath.UNSUPPORTED, DolbyVisionPolicy.decide(5, baseOnly),
        )
        assertEquals(
            DvPath.NOT_DV, DolbyVisionPolicy.decide(0, baseOnly),
        )
    }

    @Test fun dvFallbackOnceNoLoop() {
        val fb = DvSessionFallback()
        fb.begin(DvPath.NATIVE)
        assertEquals(DvPath.HDR10_BASE, fb.onFailure())
        assertNull(fb.onFailure())
        assertTrue(fb.usedFallback)
    }

    // ---- 12 MPV 后端档位 ----

    @Test fun mpvBackendTierResolve() {
        // 自动沿用旧开关（旧偏好不丢）
        val auto = MpvBackendPolicy.resolve(
            MpvBackendTier.AUTO, legacyGpuNext = true,
            legacyVulkan = false,
        )
        assertEquals("gpu-next", auto.vo)
        assertEquals("opengl", auto.gpuApi)
        val compat = MpvBackendPolicy.resolve(
            MpvBackendTier.COMPAT, legacyGpuNext = true,
            legacyVulkan = true,
        )
        assertEquals("gpu", compat.vo)
        assertEquals("opengl", compat.gpuApi)
        val quality = MpvBackendPolicy.resolve(
            MpvBackendTier.QUALITY, legacyGpuNext = false,
            legacyVulkan = false,
        )
        assertEquals("gpu-next", quality.vo)
        assertEquals("vulkan", quality.gpuApi)
        assertEquals(
            MpvBackendTier.AUTO, MpvBackendTier.fromKey("unknown"),
        )
        assertTrue(
            MpvBackendPolicy.versionSummary("", "")
                .contains("libmpv-android 1.0.0")
        )
    }

    // ---- 15 自定义主题色 + 壁纸 ----

    @Test fun customColorParseAndDerive() {
        assertEquals(0xFFE50914L, CustomTheme.parseColorCode("#E50914"))
        assertEquals(0xFFE50914L, CustomTheme.parseColorCode("e50914"))
        assertEquals(0xFFFF0000L, CustomTheme.parseColorCode("#F00"))
        assertNull(CustomTheme.parseColorCode("#GGGGGG"))
        assertNull(CustomTheme.parseColorCode("red"))
        assertNull(CustomTheme.parseColorCode(""))
        assertEquals("#E50914", CustomTheme.toHex(0xFFE50914L))
        val derived = CustomTheme.derive(0xFFE50914L)
        assertEquals(0xFFE50914L, derived.accent)
        // 底色比主题色暗、选中底比主题色亮
        assertTrue(
            CustomTheme.luminance(derived.bg) <
                CustomTheme.luminance(derived.accent)
        )
        assertTrue(
            CustomTheme.luminance(derived.selectedBg) >
                CustomTheme.luminance(derived.accent)
        )
        // 旧主题偏好迁移不丢，自定义 key 可识别
        assertEquals(TvTheme.CUSTOM, TvTheme.fromKey("custom"))
        assertEquals(TvTheme.CINEMA, TvTheme.fromKey("pure_black_left"))
        assertEquals(
            TvTheme.DEEP_BLUE_GRAY, TvTheme.fromKey("ice_blue"),
        )
    }

    @Test fun wallpaperChoiceAndUrlValidate() {
        assertEquals(Wallpaper.NONE, Wallpaper.fromKey(null))
        assertEquals(Wallpaper.AURORA, Wallpaper.fromKey("aurora"))
        assertTrue(
            Wallpaper.isValidWallpaperUrl("https://e.com/w.jpg")
        )
        assertFalse(Wallpaper.isValidWallpaperUrl("ftp://e.com/w.jpg"))
        assertFalse(Wallpaper.isValidWallpaperUrl("not a url"))
        assertEquals(Wallpaper.DEEP_SPACE, Wallpaper.NONE.next())
    }
}
