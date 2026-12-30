package app.fnstream.mobile.core

/** TV 主题（1.0.9 池田拍板只留三套）：深蓝灰横幅推荐、影院、
 *  Liquid Glass 液态玻璃。旧偏好迁移：浅色三套→深蓝灰，
 *  纯黑/深灰→影院，未知→影院，不白屏。 */
enum class TvTheme(val key: String, val label: String) {
    DEEP_BLUE_GRAY("deep_blue_gray", "深蓝灰横幅推荐"),
    CINEMA("cinema", "影院"),
    LIQUID_GLASS("liquid_glass", "Liquid Glass 液态玻璃");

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

    fun load(context: android.content.Context): TvTheme =
        TvTheme.fromKey(
            context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY, null)
        )

    fun save(context: android.content.Context, theme: TvTheme) {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY, theme.key).apply()
    }
}
