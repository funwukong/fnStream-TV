package app.fnstream.mobile.core

/** TV 主题（1.0.9 池田拍板只留三套，1.0.13 加自定义色）：
 *  深蓝灰横幅推荐、影院、Liquid Glass 液态玻璃、自定义。
 *  旧偏好迁移：浅色三套→深蓝灰，纯黑/深灰→影院，未知→影院，
 *  不白屏；自定义色/壁纸单独存键，切回内置主题不丢。 */
enum class TvTheme(val key: String, val label: String) {
    DEEP_BLUE_GRAY("deep_blue_gray", "深蓝灰横幅推荐"),
    CINEMA("cinema", "影院"),
    LIQUID_GLASS("liquid_glass", "Liquid Glass 液态玻璃"),
    CUSTOM("custom", "自定义");

    companion object {
        fun fromKey(key: String?): TvTheme = when (key) {
            "ice_blue", "rice_blue", "mist_green" -> DEEP_BLUE_GRAY
            "pure_black_left", "dark_gray_top" -> CINEMA
            else -> entries.firstOrNull { it.key == key } ?: CINEMA
        }
    }
}

object UiThemePrefs {
    private const val PREFS = "ui_prefs"
    private const val KEY = "tv_theme"
    private const val KEY_CUSTOM_COLOR = "custom_theme_color"
    private const val KEY_WALLPAPER = "wallpaper"
    private const val KEY_WALLPAPER_URL = "wallpaper_url"

    private fun prefs(context: android.content.Context) =
        context.getSharedPreferences(
            PREFS, android.content.Context.MODE_PRIVATE,
        )

    fun load(context: android.content.Context): TvTheme =
        TvTheme.fromKey(prefs(context).getString(KEY, null))

    fun save(context: android.content.Context, theme: TvTheme) {
        prefs(context).edit().putString(KEY, theme.key).apply()
    }

    /** 自定义主题色代码（#RRGGBB），未填回默认色。 */
    fun customColorHex(context: android.content.Context): String =
        prefs(context).getString(KEY_CUSTOM_COLOR, null)
            ?.takeIf { CustomTheme.isValidColorCode(it) }
            ?: CustomTheme.DEFAULT_COLOR_HEX

    fun saveCustomColorHex(
        context: android.content.Context, hex: String,
    ): Boolean {
        val argb = CustomTheme.parseColorCode(hex) ?: return false
        prefs(context).edit()
            .putString(KEY_CUSTOM_COLOR, CustomTheme.toHex(argb))
            .apply()
        return true
    }

    fun wallpaper(context: android.content.Context): Wallpaper =
        Wallpaper.fromKey(prefs(context).getString(KEY_WALLPAPER, null))

    fun saveWallpaper(
        context: android.content.Context, wallpaper: Wallpaper,
    ) {
        prefs(context).edit()
            .putString(KEY_WALLPAPER, wallpaper.key).apply()
    }

    fun wallpaperUrl(context: android.content.Context): String =
        prefs(context).getString(KEY_WALLPAPER_URL, "") ?: ""

    fun saveWallpaperUrl(
        context: android.content.Context, url: String,
    ): Boolean {
        val u = url.trim()
        if (u.isNotEmpty() && !Wallpaper.isValidWallpaperUrl(u)) {
            return false
        }
        prefs(context).edit().putString(KEY_WALLPAPER_URL, u).apply()
        return true
    }
}
