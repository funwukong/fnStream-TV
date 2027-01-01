package app.fnstream.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.NasDiscovery
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 局域网自动发现 NAS 卡（1.0.26）：进连接/登录/设置服务器卡
 * 自动搜同网段飞牛 NAS，点选只填地址免手打 IP，仍走原设备
 * 配对（8 位配对码）。搜不到明示原因与手动兜底，不假装成功。
 */
@Composable
fun NasDiscoveryCard(
    onPick: (NasDiscovery.Found) -> Unit,
    modifier: Modifier = Modifier,
) {
    var found by remember { mutableStateOf<List<NasDiscovery.Found>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var done by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var segments by remember { mutableStateOf<List<NasDiscovery.Segment>>(emptyList()) }
    var finished by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    fun start() {
        if (scanning) return
        val segs = NasDiscovery.localSegments()
        segments = segs
        found = emptyList()
        done = 0
        total = segs.sumOf { it.hosts.size }
        finished = false
        if (segs.isEmpty()) {
            finished = true
            return
        }
        scanning = true
        job = scope.launch {
            try {
                val result = NasDiscovery.discover(segs) { d, t, snapshot ->
                    done = d
                    total = t
                    found = snapshot
                }
                found = result
                Diag.log(
                    "discover",
                    "局域网发现完成 网段=${segs.size} 探=${total} " +
                        "发现=${result.size} " +
                        "确认fnStream=${result.count { it.confidence == NasDiscovery.Confidence.FNSTREAM }}",
                )
            } catch (_: Exception) {
                // 取消/异常不覆盖已发现结果，状态行明示
            } finally {
                scanning = false
                finished = true
            }
        }
    }

    // 进页自动搜一次；离页取消在途扫描，不后台扫网
    LaunchedEffect(Unit) { start() }
    DisposableEffect(Unit) {
        onDispose { job?.cancel() }
    }

    Column(
        modifier.fillMaxWidth().glass(16.dp).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "自动发现局域网 NAS", color = TextMain,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    when {
                        segments.isEmpty() && finished ->
                            "没拿到本机局域网地址（电视可能没连有线/Wi-Fi），" +
                                "请手动填 NAS 地址或扫码连接"
                        scanning ->
                            "正在搜索同网段飞牛 NAS… $done/$total" +
                                if (found.isEmpty()) "" else "，已发现 ${found.size} 台"
                        found.isNotEmpty() ->
                            "发现 ${found.size} 台，点选填入地址，再填配对码登录"
                        finished ->
                            "同网段没发现飞牛 NAS：确认电视与 NAS 同一局域网、" +
                                "NAS 已开机；也可手动填地址或扫码连接"
                        else -> "打开本页自动搜索同网段飞牛 NAS"
                    },
                    color = TextSub,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (segments.isNotEmpty()) {
                    Text(
                        "本机 ${segments.joinToString("、") { it.localIp }}" +
                            " · 只探同网段 5666，不带凭证",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            if (scanning) {
                TvButton("停止搜索", onClick = { job?.cancel() })
            } else {
                TvButton(
                    if (finished) "重新搜索" else "搜索 NAS",
                    onClick = { start() },
                )
            }
        }
        found.forEach { nas ->
            Row(
                Modifier.fillMaxWidth().glass(14.dp).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        nas.title, color = TextMain,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        nas.confidence.label + " · ${nas.latencyMs}ms",
                        color = TextSub,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TvButton("选这台", onClick = { onPick(nas) })
            }
        }
        if (scanning && found.isEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                "搜索中，稍等几秒…", color = Accent,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
