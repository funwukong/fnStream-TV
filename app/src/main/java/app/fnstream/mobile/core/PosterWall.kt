package app.fnstream.mobile.core

/**
 * 点播海报墙排版（1.0.19 修「第二行海报底部被裁」）。
 * 真机验收口径：每行六张填满宽度，一屏两行海报完整露出，
 * 第二行标题/年份评分不裁切，间隔拉开，海报白圈调细。
 * 卡宽同时受可用宽与可用高约束并保持竖版 2:3：高度不够时
 * 缩卡宽、多出的横向空间转成左右内边距，而不是裁第二行。
 */
object PosterWallLayout {
    const val COLUMNS = 6
    const val ROWS_VISIBLE = 2
    const val H_GAP_DP = 16f
    const val V_GAP_DP = 16f
    const val CONTENT_PAD_V_DP = 10f
    const val MIN_SIDE_PAD_DP = 12f
    /** 海报卡焦点白圈（原 4dp 太粗，导航分类 1.0.18 已是 2dp）。 */
    const val FOCUS_BORDER_DP = 2f
    /** 未聚焦海报边缘细边（原玻璃高光边约 1.2dp 白边叠加显粗）。 */
    const val UNFOCUSED_BORDER_DP = 0.8f
    const val FOCUS_SCALE = 1.03f

    data class Layout(
        val cardWidthDp: Float,
        val cardHeightDp: Float,
        val sidePadDp: Float,
    )

    fun layout(availableWidthDp: Float, availableHeightDp: Float): Layout {
        val byWidth = (availableWidthDp - MIN_SIDE_PAD_DP * 2 -
            H_GAP_DP * (COLUMNS - 1)) / COLUMNS
        val byHeightCardH = (availableHeightDp - CONTENT_PAD_V_DP * 2 -
            V_GAP_DP * (ROWS_VISIBLE - 1)) / ROWS_VISIBLE
        val byHeight = byHeightCardH * 2f / 3f
        val cardW = minOf(byWidth, byHeight).coerceAtLeast(1f)
        val cardH = cardW * 3f / 2f
        val sidePad = ((availableWidthDp - cardW * COLUMNS -
            H_GAP_DP * (COLUMNS - 1)) / 2f).coerceAtLeast(MIN_SIDE_PAD_DP)
        return Layout(cardW, cardH, sidePad)
    }

    /** 两行（含上下内边距与行距）是否完整落在可用高度内。 */
    fun twoRowsFit(availableHeightDp: Float, cardHeightDp: Float): Boolean =
        CONTENT_PAD_V_DP * 2 + cardHeightDp * ROWS_VISIBLE +
            V_GAP_DP * (ROWS_VISIBLE - 1) <= availableHeightDp + 0.01f
}
