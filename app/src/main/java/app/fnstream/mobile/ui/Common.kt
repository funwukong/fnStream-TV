package app.fnstream.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import coil.ImageLoader
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import androidx.compose.foundation.Image
import app.fnstream.mobile.core.MediaItem

// 主题调色板（1.0.9 只留三套）：深蓝灰横幅推荐/影院/Liquid Glass。
// 全局 mutableState，设置页切换即全表面重组；播放/直播叠视频层
// 仍用深色半透明（视频上可读性），不随浅色主题变白。
data class TvPalette(
    val bg: Color, val surface: Color, val border: Color,
    val accent: Color, val textMain: Color, val textSub: Color,
    val focusBg: Color, val focusFg: Color, val focusBorder: Color,
    val selectedBg: Color, val selectedFg: Color, val chipBg: Color,
    val sheetBg: Color, val cardTitleBg: Color, val cardTitleFocused: Color,
    val glow1: Color, val glow2: Color, val light: Boolean,
    val glass: Boolean = false,
)

fun paletteOf(theme: app.fnstream.mobile.core.TvTheme): TvPalette =
    when (theme) {
        app.fnstream.mobile.core.TvTheme.CINEMA -> TvPalette(
            bg = Color(0xFF0B0B0F), surface = Color(0x661C1C22),
            border = Color(0x33FFFFFF), accent = Color(0xFFE50914),
            textMain = Color.White, textSub = Color(0xFFB3B3B3),
            focusBg = Color(0xFFE50914), focusFg = Color.White,
            focusBorder = Color.White,
            selectedBg = Color(0xE6FFFFFF), selectedFg = Color(0xFF141418),
            chipBg = Color(0x661C1C22), sheetBg = Color(0xF2141418),
            cardTitleBg = Color(0xCC0B0B0F),
            cardTitleFocused = Color(0xE67A0A12),
            glow1 = Color(0xFFE50914), glow2 = Color(0xFF3A3A46),
            light = false,
        )
        app.fnstream.mobile.core.TvTheme.DEEP_BLUE_GRAY -> TvPalette(
            bg = Color(0xFF10161F), surface = Color(0x661B2534),
            border = Color(0x334D6B8A), accent = Color(0xFF4DA3FF),
            textMain = Color(0xFFF2F6FB), textSub = Color(0xFF9FB3C8),
            focusBg = Color(0xFF1D6FD1), focusFg = Color.White,
            focusBorder = Color.White,
            selectedBg = Color(0xE6DCEEFF), selectedFg = Color(0xFF0E3A66),
            chipBg = Color(0x661B2534), sheetBg = Color(0xF2141D29),
            cardTitleBg = Color(0xCC10161F),
            cardTitleFocused = Color(0xE61D4E89),
            glow1 = Color(0xFF1D6FD1), glow2 = Color(0xFF24344A),
            light = false,
        )
        app.fnstream.mobile.core.TvTheme.LIQUID_GLASS -> TvPalette(
            // 真玻璃质感：深色底光晕透出，面/胶囊/卡片半透明毛玻璃
            // 渐变+高光描边+悬浮阴影（见 GlassBrush/glass/TvButton）
            bg = Color(0xFF06231A), surface = Color(0x40143D2C),
            border = Color(0x59FFFFFF), accent = Color(0xFF3EE6A8),
            textMain = Color(0xFFF2F7FB), textSub = Color(0xFFA9BCCB),
            focusBg = Color(0xFF0B6B3A), focusFg = Color.White,
            focusBorder = Color.White,
            selectedBg = Color(0xE6E8FFF3), selectedFg = Color(0xFF0B3D2A),
            chipBg = Color(0x40102E22), sheetBg = Color(0xE614202E),
            cardTitleBg = Color(0xCC0A1F16),
            cardTitleFocused = Color(0xE60B6B3A),
            glow1 = Color(0xFF18C97E), glow2 = Color(0xFF12B5D6),
            light = false, glass = true,
        )
        app.fnstream.mobile.core.TvTheme.CUSTOM -> {
            // 自定义主题色派生整套调色板（全表面收口）
            val d = app.fnstream.mobile.core.CustomTheme.derive(
                ThemeState.customColorArgb
            )
            TvPalette(
                bg = Color(d.bg), surface = Color(d.surface).copy(alpha = 0.55f),
                border = Color(d.accent).copy(alpha = 0.35f),
                accent = Color(d.accent),
                textMain = Color.White, textSub = Color(0xFFB8C2CC),
                focusBg = Color(d.focusBg), focusFg = Color(d.focusFg),
                focusBorder = Color.White,
                selectedBg = Color(d.selectedBg),
                selectedFg = Color(d.selectedFg),
                chipBg = Color(d.surface).copy(alpha = 0.55f),
                sheetBg = Color(d.sheetBg).copy(alpha = 0.96f),
                cardTitleBg = Color(d.bg).copy(alpha = 0.85f),
                cardTitleFocused = Color(d.cardTitleFocused).copy(alpha = 0.9f),
                glow1 = Color(d.glow1), glow2 = Color(d.glow2),
                light = false,
            )
        }
    }

/** 主题状态（1.0.7，1.0.8 恢复）：全局 mutableState，设置页切换即
 *  全表面重组；init 读持久化，set 切换并持久化。 */
object ThemeState {
    var theme by mutableStateOf(app.fnstream.mobile.core.TvTheme.CINEMA)
    /** 自定义主题色（ARGB），CUSTOM 主题派生调色板用。 */
    var customColorArgb by mutableStateOf(
        app.fnstream.mobile.core.CustomTheme.parseColorCode(
            app.fnstream.mobile.core.CustomTheme.DEFAULT_COLOR_HEX
        ) ?: 0xFF1D6FD1L
    )
    var wallpaper by mutableStateOf(
        app.fnstream.mobile.core.Wallpaper.NONE
    )
    var wallpaperUrl by mutableStateOf("")
    val palette: TvPalette get() = paletteOf(theme)

    fun init(context: android.content.Context) {
        theme = app.fnstream.mobile.core.UiThemePrefs.load(context)
        customColorArgb = app.fnstream.mobile.core.CustomTheme
            .parseColorCode(
                app.fnstream.mobile.core.UiThemePrefs
                    .customColorHex(context)
            ) ?: customColorArgb
        wallpaper = app.fnstream.mobile.core.UiThemePrefs
            .wallpaper(context)
        wallpaperUrl = app.fnstream.mobile.core.UiThemePrefs
            .wallpaperUrl(context)
    }

    fun set(context: android.content.Context, next: app.fnstream.mobile.core.TvTheme) {
        theme = next
        app.fnstream.mobile.core.UiThemePrefs.save(context, next)
    }

    /** 保存自定义色并切到自定义主题；代码非法返回 false 不切换。 */
    fun setCustomColor(
        context: android.content.Context, hex: String,
    ): Boolean {
        val argb = app.fnstream.mobile.core.CustomTheme
            .parseColorCode(hex) ?: return false
        if (!app.fnstream.mobile.core.UiThemePrefs
                .saveCustomColorHex(context, hex)
        ) {
            return false
        }
        customColorArgb = argb
        set(context, app.fnstream.mobile.core.TvTheme.CUSTOM)
        return true
    }

    fun setWallpaper(
        context: android.content.Context,
        next: app.fnstream.mobile.core.Wallpaper,
    ) {
        wallpaper = next
        app.fnstream.mobile.core.UiThemePrefs
            .saveWallpaper(context, next)
    }

    fun setWallpaperUrl(
        context: android.content.Context, url: String,
    ): Boolean {
        if (!app.fnstream.mobile.core.UiThemePrefs
                .saveWallpaperUrl(context, url)
        ) {
            return false
        }
        wallpaperUrl = url.trim()
        if (wallpaperUrl.isNotEmpty()) {
            setWallpaper(
                context,
                app.fnstream.mobile.core.Wallpaper.CUSTOM_URL,
            )
        }
        return true
    }
}

// 主题感知颜色：读 ThemeState.palette，组合中读取即随主题重组。
val Bg: Color get() = ThemeState.palette.bg
val Surface: Color get() = ThemeState.palette.surface
val GlassBorder: Color get() = ThemeState.palette.border
val Accent: Color get() = ThemeState.palette.accent
val TextMain: Color get() = ThemeState.palette.textMain
val TextSub: Color get() = ThemeState.palette.textSub

/** 玻璃渐变：浅色主题白玻璃，深色主题半透明深面+高光。 */
val GlassBrush: androidx.compose.ui.graphics.Brush
    get() = if (ThemeState.palette.glass) {
        // 液态玻璃面（1.0.11）：单色半透明平铺，不用多段渐变——
        // 真机图标下出现三条横向长方形玻璃带即多段渐变色带，
        // 平铺后只剩均匀毛玻璃面+高光描边，图标下无矩形层。
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(Color(0x2E1E5C42), Color(0x2E1E5C42))
        )
    } else if (ThemeState.palette.light) {
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(Color(0xE6FFFFFF), Color(0xB3FFFFFF), Color(0x99FFFFFF))
        )
    } else {
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(
                Color(0x33FFFFFF), ThemeState.palette.surface,
                Color(0x1A000000), Color(0x26FFFFFF),
            )
        )
    }

val SpecularBrush: androidx.compose.ui.graphics.Brush
    get() = if (ThemeState.palette.glass) {
        // 高光描边：顶部强高光、侧边透绿、底部回光
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(
                Color(0xE6FFFFFF), Color(0x33FFFFFF),
                Color(0x1A3EE6A8), Color(0x99FFFFFF),
            )
        )
    } else if (ThemeState.palette.light) {
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(Color(0xFFFFFFFF), ThemeState.palette.border, Color(0xFFFFFFFF))
        )
    } else {
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(
                Color(0xE6FFFFFF), Color(0x33FFFFFF),
                ThemeState.palette.accent.copy(alpha = 0.35f),
                Color(0x99FFFFFF),
            )
        )
    }

/** 海报 ImageLoader：内存+磁盘缓存，respectCacheHeaders。 */
fun buildPosterImageLoader(
    context: android.content.Context,
    client: okhttp3.OkHttpClient,
): ImageLoader = ImageLoader.Builder(context)
    .okHttpClient(client)
    .memoryCache {
        coil.memory.MemoryCache.Builder(context)
            .maxSizePercent(0.25)
            .build()
    }
    .diskCache {
        coil.disk.DiskCache.Builder()
            .directory(java.io.File(context.cacheDir, "poster_cache"))
            .maxSizeBytes(256L * 1024 * 1024)
            .build()
    }
    .respectCacheHeaders(true)
    .build()

/**
 * 玻璃卡片修饰：半透明渐变+高光描边+大圆角。Liquid Glass 主题下
 * 另加悬浮阴影与更强高光边，卡片像浮在光晕背景上；不用实时
 * 背景模糊（海报墙滚动必卡），以渐变+描边+阴影模拟毛玻璃。
 */
fun Modifier.glass(radius: androidx.compose.ui.unit.Dp = 20.dp): Modifier {
    val shape = RoundedCornerShape(
        if (ThemeState.palette.glass) radius + 6.dp else radius
    )
    val base = if (ThemeState.palette.glass) {
        this.shadow(14.dp, shape, clip = false)
    } else {
        this
    }
    return base.clip(shape)
        .background(GlassBrush)
        .border(
            if (ThemeState.palette.glass) 1.5.dp else 1.2.dp,
            SpecularBrush, shape,
        )
}

/**
 * TV 遥控焦点强高亮：聚焦放大 1.05 + 4dp 主题强描边 + 高亮底色，
 * 大屏远距离一眼可辨。所有可聚焦元素统一走它或 TvButton。
 */
@Composable
fun Modifier.tvFocus(radius: androidx.compose.ui.unit.Dp = 16.dp): Modifier {
    var focused by remember { mutableStateOf(false) }
    val p = ThemeState.palette
    return this.onFocusChanged { focused = it.isFocused }
        .scale(if (focused) 1.05f else 1f)
        .background(
            if (focused) p.accent.copy(alpha = 0.35f) else Color.Transparent,
            RoundedCornerShape(radius),
        )
        .border(
            if (focused) 4.dp else 0.dp,
            if (focused) p.focusBorder else Color.Transparent,
            RoundedCornerShape(radius),
        )
}

/**
 * TV 大按钮：聚焦整块主题高亮底 + 对比字 + 4dp 描边 + 放大，
 * 未聚焦玻璃底。selected 为当前选中态，big 为首页导航大按钮，
 * icon 为 drawable 资源（首页六按钮中文标识）。
 */
@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    big: Boolean = false,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    icon: Int? = null,
    // 稳定焦点 ID（1.0.13 焦点恢复）：聚焦时回报，供弹窗关闭回原位
    focusId: String = "",
    onFocused: (String) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val p = ThemeState.palette
    val shape = RoundedCornerShape(
        when {
            p.glass -> if (big) 28.dp else 50.dp
            big -> 20.dp
            else -> 14.dp
        }
    )
    val bg = when {
        !enabled -> p.chipBg.copy(alpha = 0.4f)
        focused -> p.focusBg
        selected -> p.selectedBg
        else -> p.chipBg
    }
    val fg = when {
        !enabled -> p.textSub
        focused -> p.focusFg
        selected -> p.selectedFg
        else -> p.textMain
    }
    Box(
        modifier = modifier
            .scale(if (focused) 1.05f else 1f)
            .then(
                if (p.glass) Modifier.shadow(10.dp, shape, clip = false)
                else Modifier
            )
            .clip(shape)
            .then(
                if (p.glass && !focused && !selected && enabled) {
                    Modifier.background(GlassBrush)
                } else {
                    Modifier.background(bg)
                }
            )
            .border(
                if (focused) 4.dp else if (p.glass) 1.5.dp else 1.dp,
                if (focused) p.focusBorder
                else if (p.glass) Color(0x99FFFFFF) else p.border,
                shape,
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && focusId.isNotEmpty()) onFocused(focusId) }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(
                horizontal = if (big) 18.dp else 14.dp,
                vertical = if (big) 8.dp else 7.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) {
                Image(
                    painter = androidx.compose.ui.res.painterResource(icon),
                    contentDescription = text,
                    modifier = Modifier
                        .height(if (big) 30.dp else 22.dp)
                        .aspectRatio(1f),
                )
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text,
                color = fg,
                style = if (big) {
                    MaterialTheme.typography.titleMedium.copy(
                        lineHeight = 22.sp,
                    )
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** TV 胶囊（分类/分组/季/收藏历史切换）：同 TvButton 强焦点，全圆角。 */
@Composable
fun TvChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    big: Boolean = false,
    focusId: String = "",
    onFocused: (String) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val p = ThemeState.palette
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .scale(if (focused) 1.06f else 1f)
            .then(
                if (p.glass) Modifier.shadow(8.dp, shape, clip = false)
                else Modifier
            )
            .clip(shape)
            .then(
                if (p.glass && !focused && !selected) {
                    Modifier.background(GlassBrush)
                } else {
                    Modifier.background(
                        when {
                            focused -> p.focusBg
                            selected -> p.selectedBg
                            else -> p.chipBg
                        }
                    )
                }
            )
            .border(
                if (focused) 4.dp else if (p.glass) 1.5.dp else 1.dp,
                if (focused) p.focusBorder
                else if (p.glass) Color(0x99FFFFFF) else p.border,
                shape,
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && focusId.isNotEmpty()) onFocused(focusId) }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() }
            .padding(
                horizontal = if (big) 22.dp else 16.dp,
                vertical = if (big) 10.dp else 6.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = when {
                focused -> p.focusFg
                selected -> p.selectedFg
                else -> p.textMain
            },
            style = if (big) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.bodyLarge
            },
            maxLines = 1,
        )
    }
}

/** TV 弹层/列表行：整行强高亮，遥控上下逐行。 */
@Composable
fun TvRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sub: String = "",
    selected: Boolean = false,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    focusId: String = "",
    onFocused: (String) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val p = ThemeState.palette
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .scale(if (focused) 1.03f else 1f)
            .clip(shape)
            .background(if (focused) p.focusBg else Color.Transparent)
            .border(
                if (focused) 4.dp else 0.dp,
                if (focused) p.focusBorder else Color.Transparent,
                shape,
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && focusId.isNotEmpty()) onFocused(focusId) }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text,
            color = when {
                focused -> p.focusFg
                selected -> p.accent
                else -> p.textMain
            },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (sub.isNotEmpty()) {
            Text(
                sub,
                color = if (focused) p.focusFg.copy(alpha = 0.85f) else p.textSub,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * TV 弹层：居中对话框，遥控方向键逐行，返回键关闭；
 * 关闭后由调用方把焦点恢复到触发按钮。
 */
@Composable
fun TvSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val p = ThemeState.palette
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(p.sheetBg)
                .border(1.dp, p.border, RoundedCornerShape(20.dp))
                .padding(20.dp),
        ) {
            Text(
                title,
                color = p.textMain,
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

/**
 * 焦点记忆：从详情返回时焦点回到原海报。
 * 各列表页点海报前记录 guid，返回重组后滚动并聚焦该卡。
 */
object FocusMemory {
    var homeGuid: String = ""
    var vodGuid: String = ""
    var searchGuid: String = ""
    var favoritesGuid: String = ""
    /** 详情页最后聚焦的动态按钮稳定 ID（从播放返回回原位）。 */
    var detailGuid: String = ""
    var detailFocusId: String = ""
}

/** 海报请求：按卡宽解码（宽*2 高*3），round 区分重试轮次缓存键。 */
fun posterRequest(
    context: android.content.Context,
    url: String,
    widthDp: Int = 162,
    round: Int = 0,
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .size(widthDp * 2, widthDp * 3)
    .memoryCacheKey(url + "#r" + round)
    .diskCacheKey(url)
    .build()

/**
 * 海报预加载下一屏：跟随可见末尾下标，提前 enqueue 后续海报进
 * Coil 缓存；distinctUntilChanged 防滚动逐帧重复入队。
 */
@Composable
fun PreloadPosters(
    items: List<MediaItem>,
    count: Int = 24,
    visibleEnd: () -> Int = { 0 },
) {
    val context = LocalContext.current
    val loader = coil.compose.LocalImageLoader.current
    LaunchedEffect(items) {
        androidx.compose.runtime.snapshotFlow { visibleEnd() }
            .distinctUntilChanged()
            .collect { end ->
                val from = end.coerceAtLeast(0)
                items.drop(from).take(count)
                    .map { it.poster }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .forEach { url ->
                        loader.enqueue(posterRequest(context, url))
                    }
            }
    }
}

/** 壁纸预置渐变（1.0.13）：深空/极光/落日/墨绿，全表面背景。 */
fun wallpaperBrush(
    wallpaper: app.fnstream.mobile.core.Wallpaper,
): androidx.compose.ui.graphics.Brush? = when (wallpaper) {
    app.fnstream.mobile.core.Wallpaper.DEEP_SPACE ->
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0xFF050914), Color(0xFF101E3C), Color(0xFF050914))
        )
    app.fnstream.mobile.core.Wallpaper.AURORA ->
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0xFF02120E), Color(0xFF0B3D2E), Color(0xFF123A5C))
        )
    app.fnstream.mobile.core.Wallpaper.SUNSET ->
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0xFF1A0B14), Color(0xFF4A1530), Color(0xFF7A2E1D))
        )
    app.fnstream.mobile.core.Wallpaper.INK_GREEN ->
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0xFF04120C), Color(0xFF0E2E20), Color(0xFF04120C))
        )
    // 暖墨黑（MonkTV tv-tour 思路）：近黑暖灰底，海报与白字跳出
    app.fnstream.mobile.core.Wallpaper.MONK_INK ->
        androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0xFF17130D), Color(0xFF100D09), Color(0xFF0A0806))
        )
    else -> null
}

/** 全屏背景：主题底色+壁纸层+双色光晕，玻璃面在其上透出层次。 */
@Composable
fun GlassBackground(content: @Composable () -> Unit) {
    val p = ThemeState.palette
    Box(Modifier.fillMaxSize().background(p.bg)) {
        // 壁纸层：预置渐变或自定义图片（加暗罩保文字可读）
        val brush = wallpaperBrush(ThemeState.wallpaper)
        if (brush != null) {
            Box(Modifier.fillMaxSize().background(brush))
        } else if (ThemeState.wallpaper ==
            app.fnstream.mobile.core.Wallpaper.CUSTOM_URL &&
            ThemeState.wallpaperUrl.isNotEmpty()
        ) {
            AsyncImage(
                model = ThemeState.wallpaperUrl,
                contentDescription = "壁纸",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize()
                    .background(Color(0x99000000))
            )
        }
        listOf(
            Triple(p.glow1, 0f, 0f),
            Triple(p.glow2, 900f, 500f),
            Triple(
                if (p.glass) Color(0xFF7C4DFF) else p.glow1, 200f, 1500f,
            ),
            Triple(
                if (p.glass) Color(0xFFFFC24D) else p.glow2, 1000f, 1900f,
            ),
        ).forEach { (c, x, y) ->
            Box(
                Modifier.fillMaxSize().background(
                    androidx.compose.ui.graphics.Brush.radialGradient(
                        colors = listOf(
                            c.copy(
                                alpha = when {
                                    p.glass -> 0.55f
                                    p.light -> 0.35f
                                    else -> 0.30f
                                }
                            ),
                            Color.Transparent,
                        ),
                        center = androidx.compose.ui.geometry.Offset(x, y),
                        radius = 900f,
                    )
                )
            )
        }
        content()
    }
}

@Composable
fun Poster(
    item: MediaItem,
    modifier: Modifier = Modifier,
    widthDp: Int = 162,
) {
    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .glass(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        val context = LocalContext.current
        val candidates = remember(item.guid, item.poster) {
            val base = item.posterCandidates.ifEmpty {
                listOf(item.poster).filter { it.isNotEmpty() }
            }
            val hit = app.fnstream.mobile.core.PosterMatch.matchedFor(item.guid)
            if (hit != null && hit in base) {
                listOf(hit) + base.filter { it != hit }
            } else {
                base
            }
        }
        var index by remember(item.guid, item.poster) { mutableIntStateOf(0) }
        var round by remember(item.guid, item.poster) { mutableIntStateOf(0) }
        // TMDB 补全海报：候选全失败/无候选时匹配，本地缓存命中直接用
        var tmdbPoster by remember(item.guid) {
            mutableStateOf(
                app.fnstream.mobile.core.TmdbFill.cached(item)?.poster.orEmpty()
            )
        }
        var tmdbTried by remember(item.guid, round) { mutableStateOf(false) }
        val exhausted = index >= candidates.size
        LaunchedEffect(exhausted, round) {
            if (exhausted && tmdbPoster.isEmpty() && !tmdbTried) {
                tmdbTried = true
                app.fnstream.mobile.core.TmdbFill.fill(item)?.let {
                    tmdbPoster = it.poster
                }
            }
        }
        val current = when {
            !exhausted -> candidates.getOrNull(index)
            tmdbPoster.isNotEmpty() -> tmdbPoster
            else -> null
        }
        LaunchedEffect(item.guid) {
            app.fnstream.mobile.core.PosterDiag.sample(item, candidates)
        }
        if (current == null) {
            if (exhausted && !tmdbTried) {
                CircularProgressIndicator(
                    color = Accent, modifier = Modifier.padding(16.dp),
                )
            } else {
                Text(
                    if (candidates.isEmpty()) "无海报，点此重试"
                    else "海报加载失败，点此重试",
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(8.dp).clickable {
                        app.fnstream.mobile.core.TmdbFill.forget(item)
                        index = 0
                        round++
                    },
                )
            }
        } else {
            // AsyncImage 始终挂载并给显式尺寸，请求必发出（旧根因修复）
            var state by remember(current, round) {
                mutableStateOf<AsyncImagePainter.State>(
                    AsyncImagePainter.State.Empty
                )
            }
            var recorded by remember(current, round) { mutableStateOf(false) }
            val startedAt = remember(current, round) {
                System.currentTimeMillis()
            }
            fun recordPosterOnce(ok: Boolean, source: String) {
                if (!recorded) {
                    recorded = true
                    app.fnstream.mobile.core.Perf.recordPoster(
                        System.currentTimeMillis() - startedAt, ok, source,
                    )
                }
            }
            AsyncImage(
                model = posterRequest(context, current, widthDp, round),
                contentDescription = item.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onState = { state = it },
            )
            LaunchedEffect(state, index, round, current) {
                when (val st = state) {
                    is AsyncImagePainter.State.Success -> {
                        app.fnstream.mobile.core.PosterDiag
                            .result(current, "成功")
                        app.fnstream.mobile.core.PosterMatch
                            .rememberMatched(item.guid, current)
                        recordPosterOnce(
                            true,
                            if (exhausted) "tmdb" else "poster",
                        )
                    }
                    is AsyncImagePainter.State.Error -> {
                        app.fnstream.mobile.core.PosterDiag.result(
                            current,
                            "失败 ${st.result.throwable.javaClass.simpleName}",
                        )
                        recordPosterOnce(false, "error")
                        if (!exhausted) index++ else tmdbPoster = ""
                    }
                    is AsyncImagePainter.State.Loading -> {
                        // 1.0.5 海报超时 3s 切下一候选，不无限转圈
                        delay(3_000)
                        if (state is AsyncImagePainter.State.Loading) {
                            app.fnstream.mobile.core.PosterDiag
                                .result(current, "3秒仍加载")
                            recordPosterOnce(false, "timeout")
                            if (!exhausted) index++ else tmdbPoster = ""
                        }
                    }
                    is AsyncImagePainter.State.Empty -> Unit
                }
            }
            if (state !is AsyncImagePainter.State.Success) {
                CircularProgressIndicator(
                    color = Accent, modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaCard(
    item: MediaItem,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val p = ThemeState.palette
    // 遥控长按 OK：combinedClickable 只响应触摸长按，预览键事件里
    // 按 repeat/时长判定长按并吞掉松开，避免误触点击。
    var longFired by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { event ->
                if (onLongClick == null) return@onPreviewKeyEvent false
                val code = event.key.nativeKeyCode
                if (code != android.view.KeyEvent.KEYCODE_DPAD_CENTER &&
                    code != android.view.KeyEvent.KEYCODE_ENTER &&
                    code != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
                ) {
                    return@onPreviewKeyEvent false
                }
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        val heldMs = event.nativeKeyEvent.eventTime -
                            event.nativeKeyEvent.downTime
                        if (!longFired &&
                            (event.nativeKeyEvent.repeatCount >= 2 ||
                                heldMs >= 600)
                        ) {
                            longFired = true
                            onLongClick()
                            true
                        } else {
                            longFired
                        }
                    }
                    KeyEventType.KeyUp -> {
                        val wasLong = longFired
                        longFired = false
                        wasLong
                    }
                    else -> false
                }
            }
            .scale(if (focused) 1.05f else 1f)
            .glass(16.dp)
            .border(
                if (focused) 4.dp else 0.dp,
                if (focused) p.focusBorder else Color.Transparent,
                RoundedCornerShape(16.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = { onClick() },
                onLongClick = onLongClick,
            )
    ) {
        Box {
            Poster(item, Modifier.fillMaxWidth())
            // 左上站源角标
            if (item.ancestorName.isNotEmpty()) {
                Text(
                    item.ancestorName,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xE6D81B60))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            // 左下集数/正片角标
            val episodeBadge = when {
                item.episodeNumber > 0 ->
                    "第${item.episodeNumber.toString().padStart(2, '0')}集"
                item.numberOfEpisodes > 0 -> "共${item.numberOfEpisodes}集"
                else -> "正片"
            }
            Text(
                episodeBadge,
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 6.dp, bottom = 52.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(p.accent.copy(alpha = 0.9f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            // 标题条叠海报底部：单行省略+年份评分，进度条贴底边
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        if (focused) p.cardTitleFocused else p.cardTitleBg
                    )
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    item.displayTitle.ifEmpty { "未命名" },
                    color = if (focused || !p.light) {
                        Color.White
                    } else {
                        p.textMain
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = listOf(
                    item.year,
                    if (item.score.isNotEmpty()) "★${item.score}" else "",
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                if (sub.isNotEmpty()) {
                    Text(
                        sub,
                        color = if (focused || !p.light) {
                            Color(0xFFD8DEE8)
                        } else {
                            p.textSub
                        },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.duration > 0 && item.ts > 0) {
                    val pct = (item.ts / item.duration).coerceIn(0.0, 1.0)
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier.fillMaxWidth().height(3.dp)
                            .background(
                                p.border, RoundedCornerShape(2.dp),
                            )
                    ) {
                        Box(
                            Modifier.fillMaxWidth(pct.toFloat()).height(3.dp)
                                .background(p.accent, RoundedCornerShape(2.dp))
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LoadingBox(text: String = "加载中…") {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Accent)
            Spacer(Modifier.height(12.dp))
            Text(text, color = TextSub)
        }
    }
}

@Composable
fun ErrorBox(message: String, onRetry: (() -> Unit)? = null) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                "出错了", color = TextMain,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(message, color = TextSub)
            if (onRetry != null) {
                Spacer(Modifier.height(16.dp))
                val retryFocus = remember {
                    androidx.compose.ui.focus.FocusRequester()
                }
                LaunchedEffect(Unit) {
                    runCatching { retryFocus.requestFocus() }
                }
                TvButton("重试", onClick = onRetry, focusRequester = retryFocus)
            }
        }
    }
}

@Composable
fun EmptyBox(message: String) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(message, color = TextSub)
    }
}

fun formatTime(sec: Double): String {
    if (sec.isNaN() || sec < 0) return "00:00"
    val total = sec.toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s)
    else "%02d:%02d".format(m, s)
}
