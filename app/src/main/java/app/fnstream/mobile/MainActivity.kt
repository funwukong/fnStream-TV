package app.fnstream.mobile

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import app.fnstream.mobile.core.FnApi
import app.fnstream.mobile.core.SessionStore
import app.fnstream.mobile.ui.Accent
import app.fnstream.mobile.ui.Bg
import app.fnstream.mobile.ui.FnApp
import app.fnstream.mobile.ui.Surface as UiSurface
import app.fnstream.mobile.ui.TextMain
import app.fnstream.mobile.ui.TextSub

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // 冷启动计时起点：进程启动时刻（取不到退回 onCreate 时刻）
        app.fnstream.mobile.core.Startup.processStartElapsedMs =
            runCatching { Process.getStartElapsedRealtime() }
                .getOrDefault(SystemClock.elapsedRealtime())
        super.onCreate(savedInstanceState)
        val store = SessionStore(this)
        val api = FnApi(store)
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
                    FnApp(store, api)
                }
            }
        }
    }
}
