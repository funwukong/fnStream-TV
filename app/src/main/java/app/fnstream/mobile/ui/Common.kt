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
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import androidx.compose.foundation.Image
import app.fnstream.mobile.core.MediaItem

// Liquid Glass 液态玻璃主题（池田拍板）：深色底+渐变光晕，半透明
// 毛玻璃面+高光边缘+大圆角。性能降级：不用实时背景模糊（海报墙
// 滚动必卡），以半透明渐变+1dp 高光描边模拟玻璃质感。
val Bg = Color(0xFF06231A)
val Surface = Color(0x66143D2C) // 半透明玻璃面
val GlassBorder = Color(0x59FFFFFF) // 高光边缘
val Accent = Color(0xFF3EE6A8)
val TextMain = Color(0xFFF2F7FB)
val TextSub = Color(0xFFA9BCCB)

val GlassBrush = androidx.compose.ui.graphics.Brush.linearGradient(
    listOf(Color(0x59FFFFFF), Color(0x331E5C42), Color(0x1A0A2E22), Color(0x40FFFFFF))
)
val SpecularBrush = androidx.compose.ui.graphics.Brush.linearGradient(
    listOf(Color(0xE6FFFFFF), Color(0x33FFFFFF), Color(0x1A3EE6A8), Color(0x99FFFFFF))
)

/** 玻璃卡片修饰：半透明渐变+高光描边+大圆角。 */
fun Modifier.glass(radius: androidx.compose.ui.unit.Dp = 20.dp): Modifier =
    this.clip(RoundedCornerShape(radius))
        .background(GlassBrush)
        .border(1.2.dp, SpecularBrush, RoundedCornerShape(radius))

/**
 * TV 遥控焦点强高亮：聚焦放大 1.05 + 4dp 亮绿强描边 + 高亮底色，
 * 大屏远距离一眼可辨，不只细框。所有可聚焦元素统一走它或 TvButton。
 */
@Composable
fun Modifier.tvFocus(radius: androidx.compose.ui.unit.Dp = 16.dp): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this.onFocusChanged { focused = it.isFocused }
        .scale(if (focused) 1.05f else 1f)
        .background(
            if (focused) Color(0x593EE6A8) else Color.Transparent,
            RoundedCornerShape(radius),
        )
        .border(if (focused) 4.dp else 0.dp,
            if (focused) Accent else Color.Transparent,
            RoundedCornerShape(radius))
}

/**
 * TV 大按钮：聚焦时整块亮绿高亮底 + 深色字 + 4dp 白描边 + 放大，
 * 未聚焦玻璃底。selected 为当前选中态（胶囊/线路/倍速等）。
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
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (big) 20.dp else 14.dp)
    // 焦点深绿底+白字+白描边强高亮（首页参考图形态）
    val bg = when {
        !enabled -> Color(0x33445555)
        focused -> Color(0xFF0B6B3A)
        selected -> Color(0xE6E8FFF3)
        else -> Color(0x66102E22)
    }
    val fg = when {
        !enabled -> TextSub
        focused -> Color.White
        selected -> Color(0xFF0B3D2A)
        else -> TextMain
    }
    Box(
        modifier = modifier
            .scale(if (focused) 1.05f else 1f)
            .clip(shape)
            .background(bg)
            .border(
                if (focused) 4.dp else 1.dp,
                if (focused) Color.White else GlassBorder,
                shape,
            )
            .onFocusChanged { focused = it.isFocused }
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
                vertical = if (big) 12.dp else 7.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) {
                androidx.compose.material3.Icon(
                    androidx.compose.ui.res.painterResource(icon),
                    contentDescription = text,
                    tint = fg,
                    modifier = Modifier.height(if (big) 36.dp else 22.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
            Text(
                text,
                color = fg,
                style = if (big) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** TV 胶囊（分类/分组/季/收藏历史切换）：同 TvButton 的强焦点，圆角全圆。 */
@Composable
fun TvChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .scale(if (focused) 1.06f else 1f)
            .clip(shape)
            .background(
                when {
                    focused -> Color(0xFF0B6B3A)
                    selected -> Color(0xE6E8FFF3)
                    else -> Color(0x66102E22)
                }
            )
            .border(
                if (focused) 4.dp else 1.dp,
                if (focused) Color.White else GlassBorder,
                shape,
            )
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (focused) Color.White else if (selected) Color(0xFF06301F) else TextMain,
            style = MaterialTheme.typography.bodyLarge,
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
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .scale(if (focused) 1.03f else 1f)
            .clip(shape)
            .background(if (focused) Color(0xFF0B6B3A) else Color.Transparent)
            .border(
                if (focused) 4.dp else 0.dp,
                if (focused) Color.White else Color.Transparent,
                shape,
            )
            .onFocusChanged { focused = it.isFocused }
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
                focused -> Color.White
                selected -> Accent
                else -> TextMain
            },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (sub.isNotEmpty()) {
            Text(
                sub,
                color = if (focused) Color(0xFFD8F5E4) else TextSub,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * TV 弹层（替代手机底部抽屉）：居中对话框，遥控方向键逐行，
 * 返回键关闭；关闭后由调用方把焦点恢复到触发按钮。
 */
@Composable
fun TvSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xF214202E))
                .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
                .padding(20.dp),
        ) {
            Text(
                title,
                color = TextMain,
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

/**
 * 焦点记忆（优化1）：从详情返回时焦点回到原海报。
 * 各列表页点海报前记录 guid，返回重组后滚动并聚焦该卡。
 */
object FocusMemory {
    var homeGuid: String = ""
    var vodGuid: String = ""
    var searchGuid: String = ""
    var favoritesGuid: String = ""
}

/**
 * 海报预加载下一屏（批次A第2项）：从当前可见末尾之后预加载 count 张，
 * 而非永远前 24 张；解码尺寸与 Poster 同档，缓存键带尺寸档位互不覆盖。
 * startIndex 由调用方按列表 layoutInfo 给出（可见末尾+1）。
 */
@Composable
fun PreloadPosters(
    items: List<MediaItem>,
    count: Int = 24,
    startIndex: () -> Int = { 0 },
) {
    val context = LocalContext.current
    val loader = coil.compose.LocalImageLoader.current
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val w = app.fnstream.mobile.core.PosterSize.widthPx(130, density)
    val h = app.fnstream.mobile.core.PosterSize.heightPx(w)
    LaunchedEffect(items, w) {
        androidx.compose.runtime.snapshotFlow { startIndex() }
            .distinctUntilChanged()
            .collect { start ->
                items.drop(start.coerceAtLeast(0)).take(count)
                    .map { it.poster }.filter { it.isNotEmpty() }
                    .forEach { url ->
                        loader.enqueue(
                            ImageRequest.Builder(context)
                                .data(url)
                                .size(w, h)
                                .memoryCacheKey(url + "#r0#" + w)
                                .diskCacheKey(url + "#" + w + "x" + h)
                                .build()
                        )
                    }
            }
    }
}

/** 全屏背景：深色底+双色光晕渐变，玻璃面在其上透出层次。 */
@Composable
fun GlassBackground(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xFF04150F))) {
        // 多彩光晕透过半透明玻璃面：绿主调+青/紫/暖黄光斑
        listOf(
            Triple(Color(0xFF18C97E), 0f, 0f),
            Triple(Color(0xFF12B5D6), 900f, 500f),
            Triple(Color(0xFF7C4DFF), 200f, 1500f),
            Triple(Color(0xFFFFC24D), 1000f, 1900f),
        ).forEach { (c, x, y) ->
            Box(Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.radialGradient(
                    colors = listOf(c.copy(alpha = 0.55f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(x, y), radius = 900f,
                )))
        }
        content()
    }
}

@Composable
fun Poster(item: MediaItem, modifier: Modifier = Modifier, widthDp: Int = 130) {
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
            if (hit != null && hit in base) listOf(hit) + base.filter { it != hit }
            else base
        }
        var index by remember(item.guid, item.poster) { mutableIntStateOf(0) }
        var round by remember(item.guid, item.poster) { mutableIntStateOf(0) }
        // TMDB 补全海报：候选全失败/无候选时匹配，本地缓存命中直接用
        var tmdbPoster by remember(item.guid) {
            mutableStateOf(
                app.fnstream.mobile.core.TmdbFill.cached(item)?.poster.orEmpty())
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
                CircularProgressIndicator(color = Accent, modifier = Modifier.padding(16.dp))
            } else {
                Text(
                    if (candidates.isEmpty()) "无海报，点此重试"
                    else "海报加载失败，点此重试",
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(8.dp).clickable {
                        app.fnstream.mobile.core.TmdbFill.forget(item)
                        index = 0; round++
                    },
                )
            }
        } else {
            // 根因修复：此前 rememberAsyncImagePainter 只在 Success 时才挂到
            // Image 上，painter 无尺寸约束永不发请求、恒 Loading（全路线海报
            // 全无、TMDB 图也一样）。AsyncImage 始终挂载并给显式尺寸。
            var state by remember(current, round) {
                mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
            }
            val density =
                androidx.compose.ui.platform.LocalDensity.current.density
            val posterW =
                app.fnstream.mobile.core.PosterSize.widthPx(widthDp, density)
            val posterH =
                app.fnstream.mobile.core.PosterSize.heightPx(posterW)
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(current)
                    .size(posterW, posterH)
                    .memoryCacheKey(current + "#r" + round + "#" + posterW)
                    .diskCacheKey(current + "#" + posterW + "x" + posterH)
                    .build(),
                contentDescription = item.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onState = { state = it },
            )
            LaunchedEffect(state, index, round, current) {
                when (val st = state) {
                    is AsyncImagePainter.State.Success -> {
                        app.fnstream.mobile.core.PosterDiag.result(current, "成功")
                        app.fnstream.mobile.core.PosterMatch
                            .rememberMatched(item.guid, current)
                    }
                    is AsyncImagePainter.State.Error -> {
                        app.fnstream.mobile.core.PosterDiag.result(
                            current, "失败 ${st.result.throwable.javaClass.simpleName}")
                        if (!exhausted) index++ else tmdbPoster = ""
                    }
                    is AsyncImagePainter.State.Loading -> {
                        delay(8_000)
                        if (state is AsyncImagePainter.State.Loading) {
                            app.fnstream.mobile.core.PosterDiag.result(current, "8秒仍加载")
                            if (!exhausted) index++ else tmdbPoster = ""
                        }
                    }
                    is AsyncImagePainter.State.Empty -> Unit
                }
            }
            if (state !is AsyncImagePainter.State.Success) {
                CircularProgressIndicator(color = Accent, modifier = Modifier.padding(16.dp))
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
    // 遥控长按 OK：combinedClickable 的 onLongClick 只响应触摸长按，
    // 电视遥控长按中心键不会触发（真机反馈历史长按删不掉的根因）。
    // 这里在预览键事件里按 repeat/时长判定长按并吞掉松开，避免误触点击。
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
                if (focused) Accent else Color.Transparent,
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
                    .background(Color(0xE60B6B3A))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            // 标题条叠在海报底部（0.2.1 缩放：一屏两行，标题不另占高）：
            // 标题单行省略 + 年份评分同行小字，进度条贴底边。
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        if (focused) Color(0xE60B6B3A) else Color(0xCC0A1F16)
                    )
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    item.displayTitle.ifEmpty { "未命名" },
                    color = Color.White,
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
                        color = if (focused) Color(0xFFD8F5E4) else TextSub,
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
                            .background(Color(0xFF2A4A3A), RoundedCornerShape(2.dp))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(pct.toFloat()).height(3.dp)
                                .background(Accent, RoundedCornerShape(2.dp))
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
            Text("出错了", color = TextMain, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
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
