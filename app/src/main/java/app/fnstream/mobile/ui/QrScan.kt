package app.fnstream.mobile.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fnstream.mobile.core.QrFill
import app.fnstream.mobile.core.QrFillServer
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.delay

/** 用 zxing（Apache-2.0）把 URL 编成二维码位图。 */
fun qrBitmap(content: String, sizePx: Int = 720): Bitmap? = runCatching {
    val hints = mapOf(
        EncodeHintType.MARGIN to 2,
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bitmap.setPixel(
                x, y,
                if (matrix[x, y]) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE,
            )
        }
    }
    bitmap
}.getOrNull()

/**
 * 扫码填写卡（参考池田给的形态自研）：点输入框或「扫码」按钮弹卡，
 * 左二维码、右「使用手机扫描二维码或浏览器访问局域网地址」提示与
 * 当前值预览，底部选择/确定/取消。手机提交后先回显预览，
 * 电视点「确定」才填入，「取消」丢弃，「选择」切换手动编辑。
 * token 一次一用、5 分钟过期、填完/取消即关；无局域网 IP 明示。
 */
@Composable
fun ScanFillDialog(
    label: String,
    currentValue: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var expired by remember { mutableStateOf(false) }
    var received by remember { mutableStateOf(false) }
    var manualEdit by remember { mutableStateOf(false) }
    var pendingValue by remember { mutableStateOf(currentValue) }
    var remainingSec by remember { mutableStateOf((QrFill.TTL_MS / 1000).toInt()) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val sensitive = label.contains("密码") || label.contains("Key", true) ||
        label.contains("配对码")

    val server = remember {
        QrFillServer(
            label = label,
            onValue = { value ->
                mainHandler.post {
                    pendingValue = value
                    received = true
                }
            },
            onExpired = {
                mainHandler.post { expired = true }
            },
        )
    }
    DisposableEffect(server) {
        val started = server.start()
        if (started == null) {
            error = "未检测到局域网 IP：请确认电视已连接 Wi-Fi 或有线网络，" +
                "且与手机在同一局域网，再重新打开。"
        } else {
            url = started
        }
        onDispose { server.stop() }
    }
    LaunchedEffect(url, expired, received) {
        if (url.isEmpty() || expired || received) return@LaunchedEffect
        while (true) {
            val remain = server.session.remainingMs(System.currentTimeMillis())
            remainingSec = (remain / 1000).toInt()
            if (remain <= 0) {
                expired = true
                break
            }
            delay(1000)
        }
    }

    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
    LaunchedEffect(received) {
        if (received) runCatching { confirmFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Row(
            Modifier
                .fillMaxWidth(0.72f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF21C1C22))
                .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                .padding(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左：二维码（白底保证扫码识别率）
            Box(
                Modifier
                    .size(280.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    error.isNotEmpty() -> Text(
                        "无局域网", color = Color(0xFF333333),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    expired && !received -> Text(
                        "已过期", color = Color(0xFF333333),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    url.isNotEmpty() -> {
                        val bitmap = remember(url) { qrBitmap(url) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "扫码填写二维码",
                                modifier = Modifier.size(252.dp),
                            )
                        } else {
                            Text("二维码生成失败", color = Color(0xFF333333))
                        }
                    }
                    else -> Text("启动中…", color = Color(0xFF333333))
                }
            }
            Spacer(Modifier.width(28.dp))
            // 右：提示 + 地址 + 值预览 + 选择/确定/取消
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "使用手机扫描二维码",
                    color = TextMain,
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    "或浏览器访问局域网地址（填写「$label」）",
                    color = TextMain,
                    style = MaterialTheme.typography.titleMedium,
                )
                when {
                    error.isNotEmpty() -> Text(error, color = Accent)
                    received -> Text(
                        "手机已提交，核对下方内容后点「确定」填入。",
                        color = Accent,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    expired -> Text(
                        "二维码已过期（5 分钟），取消后重新打开生成。",
                        color = Accent,
                    )
                    url.isNotEmpty() -> {
                        Text(
                            url,
                            color = TextSub,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "一次有效，剩余 ${remainingSec / 60}:" +
                                "%02d".format(remainingSec % 60) +
                                "；只在自家可信局域网使用。",
                            color = TextSub,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    else -> Text("正在启动局域网填写服务…", color = TextSub)
                }
                Spacer(Modifier.height(4.dp))
                if (manualEdit) {
                    OutlinedTextField(
                        value = pendingValue,
                        onValueChange = { pendingValue = it },
                        label = { Text(label) },
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    // 当前值预览（敏感字段打码，只显长度）
                    Column {
                        Text(
                            when {
                                pendingValue.isEmpty() -> "（尚未填写）"
                                sensitive ->
                                    "••••••（${pendingValue.length} 字符）"
                                else -> pendingValue
                            },
                            color = TextMain,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Box(
                            Modifier.fillMaxWidth().height(1.dp)
                                .background(Color(0x99FFFFFF))
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton(
                        if (manualEdit) "收起编辑" else "选择",
                        onClick = { manualEdit = !manualEdit },
                    )
                    TvButton(
                        "确定",
                        onClick = { onConfirm(pendingValue) },
                        focusRequester = confirmFocus,
                    )
                    TvButton(
                        "取消",
                        onClick = onDismiss,
                        focusRequester = cancelFocus,
                    )
                }
                Text(
                    "「选择」可手动编辑；手机提交后点「确定」填入，「取消」丢弃。",
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/**
 * 带扫码卡的输入框：所有输入框统一用它。遥控聚焦输入框按 OK
 * 或点旁边「扫码」按钮弹二维码卡；手机提交后电视确定填入
 * （走 onValueChange 与手输同路）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    scanLabel: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    label: @Composable () -> Unit,
    placeholder: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    var showQr by remember { mutableStateOf(false) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            placeholder = placeholder,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
            trailingIcon = trailingIcon,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextMain, unfocusedTextColor = TextMain,
                focusedLabelColor = Accent, unfocusedLabelColor = TextSub,
                focusedBorderColor = Accent, unfocusedBorderColor = GlassBorder,
                focusedPlaceholderColor = TextSub,
                unfocusedPlaceholderColor = TextSub,
                cursorColor = Accent,
                focusedContainerColor = ThemeState.palette.chipBg,
                unfocusedContainerColor = ThemeState.palette.chipBg,
            ),
            modifier = Modifier.weight(1f)
                .onPreviewKeyEvent { event ->
                    // 点输入框（OK/回车）弹二维码卡，照参考形态
                    if (event.type == KeyEventType.KeyDown &&
                        (event.nativeKeyEvent.keyCode ==
                            KeyEvent.KEYCODE_DPAD_CENTER ||
                            event.nativeKeyEvent.keyCode ==
                            KeyEvent.KEYCODE_ENTER ||
                            event.nativeKeyEvent.keyCode ==
                            KeyEvent.KEYCODE_NUMPAD_ENTER)
                    ) {
                        showQr = true
                        true
                    } else {
                        false
                    }
                }
                .then(fieldModifier),
        )
        Spacer(Modifier.width(10.dp))
        TvButton("扫码", onClick = { showQr = true })
    }
    if (showQr) {
        ScanFillDialog(
            label = scanLabel,
            currentValue = value,
            onConfirm = { filled ->
                showQr = false
                onValueChange(filled)
            },
            onDismiss = { showQr = false },
        )
    }
}

/**
 * 订阅单入口扫码卡：电视只一个入口，微信扫码后手机页出现
 * 订阅名称 + 订阅地址两个输入框，填完回传电视自动保存
 * （onPair 回调后关闭，不再电视二次确认）。
 */
@Composable
fun SubscriptionScanDialog(
    kindLabel: String,
    onPair: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var expired by remember { mutableStateOf(false) }
    var remainingSec by remember {
        mutableStateOf((QrFill.TTL_MS / 1000).toInt())
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val server = remember {
        QrFillServer(
            label = kindLabel,
            onValue = {},
            onExpired = { mainHandler.post { expired = true } },
            subscriptionMode = true,
            onPair = { name, address ->
                mainHandler.post { onPair(name, address) }
            },
        )
    }
    DisposableEffect(server) {
        val started = server.start()
        if (started == null) {
            error = "未检测到局域网 IP：请确认电视与手机在同一局域网。"
        } else {
            url = started
        }
        onDispose { server.stop() }
    }
    LaunchedEffect(url, expired) {
        if (url.isEmpty() || expired) return@LaunchedEffect
        while (true) {
            val remain = server.session.remainingMs(System.currentTimeMillis())
            remainingSec = (remain / 1000).toInt()
            if (remain <= 0) {
                expired = true
                break
            }
            delay(1000)
        }
    }
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Row(
            Modifier
                .fillMaxWidth(0.72f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF21C1C22))
                .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                .padding(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(280.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    error.isNotEmpty() -> Text(
                        "无局域网", color = Color(0xFF333333),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    expired -> Text(
                        "已过期", color = Color(0xFF333333),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    url.isNotEmpty() -> {
                        val bitmap = remember(url) { qrBitmap(url) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "扫码添加订阅二维码",
                                modifier = Modifier.size(252.dp),
                            )
                        } else {
                            Text("二维码生成失败", color = Color(0xFF333333))
                        }
                    }
                    else -> Text("启动中…", color = Color(0xFF333333))
                }
            }
            Spacer(Modifier.width(28.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "微信扫码添加$kindLabel",
                    color = TextMain,
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    "扫码后在微信里填订阅名称和订阅地址，" +
                        "点发送即回传电视自动保存。",
                    color = TextMain,
                    style = MaterialTheme.typography.titleMedium,
                )
                when {
                    error.isNotEmpty() -> Text(error, color = Accent)
                    expired -> Text(
                        "二维码已过期（5 分钟），取消后重新打开生成。",
                        color = Accent,
                    )
                    url.isNotEmpty() -> {
                        Text(
                            url, color = TextSub,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "一次有效，剩余 ${remainingSec / 60}:" +
                                "%02d".format(remainingSec % 60),
                            color = TextSub,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    else -> Text("正在启动局域网填写服务…", color = TextSub)
                }
                Spacer(Modifier.height(6.dp))
                TvButton(
                    "取消", onClick = onDismiss,
                    focusRequester = cancelFocus,
                )
            }
        }
    }
}

/**
 * 连接飞牛单入口扫码卡（1.0.25 一次扫码）：手机页 NAS 地址 +
 * 配对码（令牌）两框一起填，推送后 onPair 回调电视直接
 * 配对登录，不再电视二次确认填入；证书信任弹窗遥控 OK。
 */
@Composable
fun ConnectScanDialog(
    onPair: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var expired by remember { mutableStateOf(false) }
    var remainingSec by remember {
        mutableStateOf((QrFill.TTL_MS / 1000).toInt())
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val server = remember {
        QrFillServer(
            label = "连接飞牛",
            onValue = {},
            onExpired = { mainHandler.post { expired = true } },
            connectMode = true,
            onPair = { address, code ->
                mainHandler.post { onPair(address, code) }
            },
        )
    }
    DisposableEffect(server) {
        val started = server.start()
        if (started == null) {
            error = "未检测到局域网 IP：请确认电视与手机在同一局域网。"
        } else {
            url = started
        }
        onDispose { server.stop() }
    }
    LaunchedEffect(url, expired) {
        if (url.isEmpty() || expired) return@LaunchedEffect
        while (true) {
            val remain = server.session
                .remainingMs(System.currentTimeMillis())
            remainingSec = (remain / 1000).toInt()
            if (remain <= 0) {
                expired = true
                break
            }
            delay(1000)
        }
    }
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Row(
            Modifier
                .fillMaxWidth(0.72f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF21C1C22))
                .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                .padding(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(280.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    error.isNotEmpty() -> Text(
                        "无局域网", color = Color(0xFF333333),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    expired -> Text(
                        "已过期", color = Color(0xFF333333),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    url.isNotEmpty() -> {
                        val bitmap = remember(url) { qrBitmap(url) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "扫码连接飞牛二维码",
                                modifier = Modifier.size(252.dp),
                            )
                        } else {
                            Text("二维码生成失败", color = Color(0xFF333333))
                        }
                    }
                    else -> Text("启动中…", color = Color(0xFF333333))
                }
            }
            Spacer(Modifier.width(28.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "扫码连接飞牛",
                    color = TextMain,
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    "扫码后在手机上一次填 NAS 地址和配对码（令牌），" +
                        "点发送电视直接配对登录，不用扫第二次；" +
                        "弹出证书信任时按遥控 OK 信任。",
                    color = TextMain,
                    style = MaterialTheme.typography.titleMedium,
                )
                when {
                    error.isNotEmpty() -> Text(error, color = Accent)
                    expired -> Text(
                        "二维码已过期（5 分钟），取消后重新打开生成。",
                        color = Accent,
                    )
                    url.isNotEmpty() -> {
                        Text(
                            url, color = TextSub,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "一次有效，剩余 ${remainingSec / 60}:" +
                                "%02d".format(remainingSec % 60),
                            color = TextSub,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    else -> Text("正在启动局域网填写服务…", color = TextSub)
                }
                Spacer(Modifier.height(6.dp))
                TvButton(
                    "取消", onClick = onDismiss,
                    focusRequester = cancelFocus,
                )
            }
        }
    }
}
