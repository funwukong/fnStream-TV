package app.fnstream.mobile.core

/**
 * 主题自定义颜色代码 + 壁纸（1.0.13 借鉴 webhtv 主题自定义
 * 思路自研）：三套内置主题外加自定义主题色输入（颜色代码
 * 校验）与壁纸选择持久化，全表面收口（调色板由自定义色
 * 派生），旧偏好（原主题 key）不丢、切回即恢复。
 */
object CustomTheme {

    /** 默认自定义色（深空蓝），未填过时用。 */
    const val DEFAULT_COLOR_HEX = "#1D6FD1"

    /**
     * 颜色代码校验：#RRGGBB / RRGGBB / #AARRGGBB / #RGB。
     * 合法返回 ARGB Long，非法返回 null（界面明示格式错误）。
     */
    fun parseColorCode(raw: String): Long? {
        val s = raw.trim().removePrefix("#")
        if (s.isEmpty() || !s.all {
                it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
            }
        ) {
            return null
        }
        return when (s.length) {
            3 -> {
                val r = s[0].toString().repeat(2)
                val g = s[1].toString().repeat(2)
                val b = s[2].toString().repeat(2)
                "FF$r$g$b".toLongOrNull(16)
            }
            6 -> "FF$s".toLongOrNull(16)
            8 -> s.toLongOrNull(16)
            else -> null
        }
    }

    fun isValidColorCode(raw: String): Boolean =
        parseColorCode(raw) != null

    /** ARGB 转 #RRGGBB 显示。 */
    fun toHex(argb: Long): String =
        "#%06X".format(argb and 0xFFFFFF)

    private fun channel(argb: Long, shift: Int): Int =
        ((argb shr shift) and 0xFF).toInt()

    /** 颜色混合：factor 0=原色 1=目标色。 */
    fun mix(argb: Long, target: Long, factor: Float): Long {
        val f = factor.coerceIn(0f, 1f)
        fun ch(shift: Int): Long {
            val a = channel(argb, shift)
            val b = channel(target, shift)
            return (a + (b - a) * f).toInt().coerceIn(0, 255).toLong()
        }
        return (0xFFL shl 24) or (ch(16) shl 16) or
            (ch(8) shl 8) or ch(0)
    }

    fun darken(argb: Long, factor: Float): Long =
        mix(argb, 0xFF000000L, factor)

    fun lighten(argb: Long, factor: Float): Long =
        mix(argb, 0xFFFFFFFFL, factor)

    /** 相对亮度（0..1），选焦点前景色用。 */
    fun luminance(argb: Long): Double {
        val r = channel(argb, 16) / 255.0
        val g = channel(argb, 8) / 255.0
        val b = channel(argb, 0) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /**
     * 由自定义主题色派生整套调色板色值（ARGB Long）：
     * 深色底（主题色压暗）、accent=原色、焦点底=原色、
     * 选中底=原色提亮、光晕=原色与互补偏移。文字恒浅色
     * （TV 深色面可读性），焦点前景按亮度选黑/白。
     */
    data class DerivedPalette(
        val bg: Long, val surface: Long, val accent: Long,
        val focusBg: Long, val focusFg: Long,
        val selectedBg: Long, val selectedFg: Long,
        val glow1: Long, val glow2: Long, val sheetBg: Long,
        val cardTitleFocused: Long,
    )

    fun derive(argb: Long): DerivedPalette {
        val base = argb or 0xFF000000L
        val focusFg = if (luminance(base) > 0.6) {
            0xFF141418L
        } else {
            0xFFFFFFFFL
        }
        return DerivedPalette(
            bg = darken(base, 0.88f),
            surface = darken(base, 0.72f),
            accent = base,
            focusBg = base,
            focusFg = focusFg,
            selectedBg = lighten(base, 0.82f),
            selectedFg = darken(base, 0.55f),
            glow1 = base,
            glow2 = mix(base, 0xFF3A3A46L, 0.55f),
            sheetBg = darken(base, 0.80f),
            cardTitleFocused = darken(base, 0.35f),
        )
    }

    /** 预置自定义色（设置页一键选，也可手填代码）。 */
    val PRESET_COLORS = listOf(
        "#E50914", "#1D6FD1", "#18C97E", "#FF8A00",
        "#7C4DFF", "#FF4081", "#00B8D4", "#FFC24D",
        // MonkTV 风暖红（配暖墨黑壁纸+影院/自定义主题）
        "#FF3B30",
    )
}

/** 壁纸选择：无（主题光晕）/预置渐变/自定义图片地址。 */
enum class Wallpaper(val key: String, val label: String) {
    NONE("none", "主题光晕"),
    DEEP_SPACE("deep_space", "深空"),
    AURORA("aurora", "极光"),
    SUNSET("sunset", "落日"),
    INK_GREEN("ink_green", "墨绿"),
    // 1.0.14 借 MonkTV tv-tour 主题思路（只借思路自研配色）：
    // 暖墨黑底+白字+红色点缀，内容优先少边框
    MONK_INK("monk_ink", "暖墨黑"),
    CUSTOM_URL("custom_url", "自定义图片");

    fun next(): Wallpaper =
        entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(key: String?): Wallpaper =
            entries.firstOrNull { it.key == key } ?: NONE

        /** 自定义壁纸地址校验：只收 http/https 图片地址。 */
        fun isValidWallpaperUrl(url: String): Boolean {
            val u = url.trim()
            return (u.startsWith("http://", true) ||
                u.startsWith("https://", true)) &&
                !u.contains(' ') && u.length > 10
        }
    }
}
