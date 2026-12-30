package app.fnstream.mobile.core

/**
 * TV 缩放规格（0.2.1 真机反馈：190dp 海报一屏只见一行多、详情被截）。
 * 以 1080p / density 2（960×540dp）为基准核算：
 * 点播页顶栏 36 + 间距 6 + 胶囊行 44 + 间距 4 + 页边距 20 ≈ 110dp，
 * 海报网格可用约 430dp；列宽 130dp 时 6 列实际约 136dp，
 * 海报高约 204dp，标题条叠在海报底部不另占高，
 * 两行 = 204×2 + 行距 12 + 网格内边距 8 = 428dp，一屏两行。
 * 焦点放大 1.05 的溢出（约 5dp）小于行距/内边距，不裁切。
 */
object TvScale {
    /** 海报墙最小列宽（原 190dp）。 */
    const val POSTER_MIN_WIDTH_DP = 160
    const val POSTER_COLUMNS = 5
    const val POSTER_GAP_H_DP = 18
    const val POSTER_GAP_V_DP = 16
    const val GRID_PADDING_H_DP = 10
    const val GRID_PADDING_V_DP = 8

    /** 首页最近观看卡宽（与海报墙同规格）。 */
    const val RECENT_CARD_WIDTH_DP = 162

    /** 首页六大按钮高（原 132dp）。 */
    const val HOME_BUTTON_HEIGHT_DP = 92

    /** 详情选集按钮最小列宽（原 150dp 大按钮）。 */
    const val EPISODE_MIN_WIDTH_DP = 96
    const val EPISODE_GAP_DP = 10
    const val EPISODE_BUTTON_HEIGHT_DP = 38

    /** 焦点放大倍数：海报/按钮统一 1.05，溢出不超间距不裁切。 */
    const val FOCUS_SCALE = 1.05f

    /** 给定列宽的海报卡高：竖版 2:3，标题条叠加不另占高。 */
    fun posterCardHeightDp(columnWidthDp: Int): Int =
        (columnWidthDp * 3 + 1) / 2

    /** Adaptive 网格实际列数与列宽（与 Compose GridCells.Adaptive 同口径）。 */
    fun gridColumns(availableWidthDp: Int, minWidthDp: Int, gapDp: Int): Int {
        if (availableWidthDp <= 0) return 1
        return maxOf(1, (availableWidthDp + gapDp) / (minWidthDp + gapDp))
    }

    fun gridColumnWidthDp(availableWidthDp: Int, minWidthDp: Int, gapDp: Int): Int {
        val cols = gridColumns(availableWidthDp, minWidthDp, gapDp)
        return (availableWidthDp - gapDp * (cols - 1)) / cols
    }

    /** 一屏能完整看到的海报行数。 */
    fun visiblePosterRows(
        gridHeightDp: Int,
        columnWidthDp: Int,
        gapVDp: Int = POSTER_GAP_V_DP,
        paddingVDp: Int = GRID_PADDING_V_DP,
    ): Int {
        val card = posterCardHeightDp(columnWidthDp)
        var rows = 0
        var used = paddingVDp * 2
        while (used + card + (if (rows > 0) gapVDp else 0) <= gridHeightDp) {
            used += card + (if (rows > 0) gapVDp else 0)
            rows++
        }
        return rows
    }

    /** 选集网格一屏列数（详情页多列小按钮）。 */
    fun episodeColumns(availableWidthDp: Int): Int =
        gridColumns(availableWidthDp, EPISODE_MIN_WIDTH_DP, EPISODE_GAP_DP)
}
