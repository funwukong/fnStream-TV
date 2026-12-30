package app.fnstream.mobile

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.MediaItem
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.SessionStore
import app.fnstream.mobile.core.Startup
import app.fnstream.mobile.ui.Accent
import app.fnstream.mobile.ui.Bg
import app.fnstream.mobile.ui.FnApp
import app.fnstream.mobile.ui.buildPosterImageLoader
import app.fnstream.mobile.ui.Surface as UiSurface
import app.fnstream.mobile.ui.TextMain
import app.fnstream.mobile.ui.TextSub
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** 启动预加载结果（IO 线程完成，不压首帧）。 */
private data class BootData(
    val session: Session?,
    val lastScreen: String,
    val recent: List<MediaItem>,
    val hidden: Set<String>,
    val imageLoader: ImageLoader,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // 冷启动计时起点：进程启动时刻（取不到退回 onCreate 时刻）
        Startup.processStartElapsedMs =
            runCatching { Process.getStartElapsedRealtime() }
                .getOrDefault(SystemClock.elapsedRealtime())
        Startup.markStage("Activity创建", SystemClock.elapsedRealtime())
        super.onCreate(savedInstanceState)
        val store = SessionStore(this)
        val api = FnApi(store)
        // 启动优化（1.0.1 黑屏根因）：旧版首帧组合内同步读
        // SharedPreferences+Keystore 解密会话+最近缓存 JSON+
        // 构建 Coil 磁盘缓存，全部压在首帧前，窗口背景近黑
        // 故整段黑屏。现在先 setContent 显示品牌骨架首帧，
        // 上述工作移 IO 线程，完成后再进 FnApp。
        // MPV/IJK 原生库不在启动加载，只在播放引擎创建时加载。
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    background = Bg,
                    surface = UiSurface,
                    onBackground = TextMain,
                    onSurface = TextMain,
                    onSurfaceVariant = TextSub,
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Bg) {
                    var boot by remember { mutableStateOf<BootData?>(null) }
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        Startup.markStage(
                            "首帧", SystemClock.elapsedRealtime(),
                        )
                        // 1.0.5 第3批：会话/最近/隐藏/ImageLoader 并行，
                        // 不再串行等 IO（首帧骨架已显示，不压首帧）
                        val data = withContext(Dispatchers.IO) {
                            coroutineScope {
                                val sessionD = async { store.loadSession() }
                                val recentD = async { store.loadRecentCache() }
                                val hiddenD = async { store.loadHiddenRecent() }
                                val session = sessionD.await()
                                val loaderD = async {
                                    buildPosterImageLoader(
                                        this@MainActivity,
                                        if (session != null) {
                                            api.posterClient(session)
                                        } else {
                                            okhttp3.OkHttpClient()
                                        },
                                    )
                                }
                                BootData(
                                    session,
                                    if (session != null) {
                                        store.loadLastScreen()
                                    } else {
                                        ""
                                    },
                                    recentD.await(), hiddenD.await(),
                                    loaderD.await(),
                                )
                            }
                        }
                        Startup.markStage(
                            "会话加载完", SystemClock.elapsedRealtime(),
                        )
                        boot = data
                    }
                    val data = boot
                    if (data == null) {
                        BootShell()
                    } else {
                        FnApp(
                            store = store,
                            api = api,
                            initialSession = data.session,
                            initialLastScreen = data.lastScreen,
                            initialRecent = data.recent,
                            initialHidden = data.hidden,
                            initialImageLoader = data.imageLoader,
                        )
                    }
                }
            }
        }
        Startup.markStage("setContent", SystemClock.elapsedRealtime())
    }
}

/** 首帧骨架：品牌+进度，真实加载在后台进行，不是遮黑屏的静态图。 */
@Composable
private fun BootShell() {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(R.drawable.icon_64),
            contentDescription = "飞流",
            modifier = Modifier.width(72.dp).height(72.dp)
                .clip(RoundedCornerShape(18.dp)),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "飞流 fnStream", color = TextMain,
            style = MaterialTheme.typography.headlineMedium,
        )
        Spacer(Modifier.height(20.dp))
        CircularProgressIndicator(color = Accent)
        Spacer(Modifier.height(12.dp))
        Text("正在启动…", color = TextSub)
    }
}
