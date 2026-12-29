package app.fnstream.mobile.core

/**
 * 首页 Hero 横幅选片（影院深色风）：优先最近观看里第一条有海报的，
 * 其次最近观看第一条，再其次媒体库条目；全空返回 null，首页走
 * 品牌占位横幅，不空白、不阻塞首屏（只用已有缓存数据，不发请求）。
 */
object HomeHero {
    fun pick(
        continueItems: List<MediaItem>,
        libraryItems: List<MediaItem> = emptyList(),
    ): MediaItem? =
        continueItems.firstOrNull { it.poster.isNotEmpty() }
            ?: continueItems.firstOrNull()
            ?: libraryItems.firstOrNull { it.poster.isNotEmpty() }
            ?: libraryItems.firstOrNull()

    /** Hero 元信息行：年份 · ★评分 · 类型 · 集数，空字段跳过。 */
    fun metaLine(item: MediaItem): String = listOf(
        item.year,
        if (item.score.isNotEmpty()) "★${item.score}" else "",
        item.genres.take(3).joinToString(" / "),
        when {
            item.episodeNumber > 0 -> "第${item.episodeNumber}集"
            item.numberOfEpisodes > 0 -> "共${item.numberOfEpisodes}集"
            else -> ""
        },
    ).filter { it.isNotEmpty() }.joinToString(" · ")
}
