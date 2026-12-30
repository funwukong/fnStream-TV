package app.fnstream.mobile.core

/**
 * 原生引擎轨道（1.0.13 借鉴 webhtv 原生引擎轨道列表思路自研）：
 * MPV 用 track-list 属性、IJK 用 getTrackInfo/selectTrack 列
 * 音轨/字幕轨并切换，不再只能切回 EXO；引擎列不出时界面明示。
 * 本文件只放纯模型与标签/过滤逻辑，引擎调用在 NativeEngine。
 */
enum class NativeTrackKind { AUDIO, SUBTITLE, VIDEO }

data class NativeTrack(
    /** 引擎内轨道 id（MPV track-list id / IJK 轨道下标）。 */
    val id: Int,
    val kind: NativeTrackKind,
    val label: String,
    val lang: String = "",
    val codec: String = "",
    val selected: Boolean = false,
) {
    fun displayLabel(): String {
        val kindLabel = when (kind) {
            NativeTrackKind.AUDIO -> "音轨"
            NativeTrackKind.SUBTITLE -> "字幕"
            NativeTrackKind.VIDEO -> "视轨"
        }
        val parts = listOf(label, lang, codec)
            .filter { it.isNotEmpty() }.distinct()
        return kindLabel + " · " +
            parts.joinToString(" · ").ifEmpty { "轨道 $id" }
    }
}

object NativeTracks {
    /** MPV track-list/N/type 字符串映射。 */
    fun mpvKind(type: String): NativeTrackKind? = when (type.lowercase()) {
        "audio" -> NativeTrackKind.AUDIO
        "sub" -> NativeTrackKind.SUBTITLE
        "video" -> NativeTrackKind.VIDEO
        else -> null
    }

    /** IJK ITrackInfo 类型常量映射（1视 2音 3/4字幕）。 */
    fun ijkKind(type: Int): NativeTrackKind? = when (type) {
        1 -> NativeTrackKind.VIDEO
        2 -> NativeTrackKind.AUDIO
        3, 4 -> NativeTrackKind.SUBTITLE
        else -> null
    }

    /**
     * MPV 一条 track-list 记录（属性已由引擎层读出）转模型；
     * type 不认识返回 null。title 为空时用 lang/codec 兜底标签。
     */
    fun fromMpv(
        id: Int, type: String, title: String, lang: String,
        codec: String, selected: Boolean,
    ): NativeTrack? {
        val kind = mpvKind(type) ?: return null
        return NativeTrack(
            id = id, kind = kind,
            label = title.trim(),
            lang = lang.trim(), codec = codec.trim(),
            selected = selected,
        )
    }

    fun fromIjk(
        index: Int, type: Int, lang: String, infoInline: String,
        selected: Boolean,
    ): NativeTrack? {
        val kind = ijkKind(type) ?: return null
        return NativeTrack(
            id = index, kind = kind,
            label = infoInline.trim(),
            lang = lang.trim(),
            selected = selected,
        )
    }

    fun filter(
        tracks: List<NativeTrack>, kind: NativeTrackKind,
    ): List<NativeTrack> = tracks.filter { it.kind == kind }

    /** MPV 选中属性名：音轨 aid、字幕 sid、视轨 vid；关闭字幕用 no。 */
    fun mpvSelectProperty(kind: NativeTrackKind): String = when (kind) {
        NativeTrackKind.AUDIO -> "aid"
        NativeTrackKind.SUBTITLE -> "sid"
        NativeTrackKind.VIDEO -> "vid"
    }
}
