package app.fnstream.mobile

import app.fnstream.mobile.core.QrFill
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0.25 一次扫码连接飞牛（取代旧扫码推送确认/去扫码）：
 * 手机双框地址+配对码，推送直接登录，证书遥控 OK 信任。
 */
class Tv123Test {
    private fun src(path: String): String {
        val candidates = listOf(
            File("src/main/java/$path"),
            File("app/src/main/java/$path"),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test fun oneScanAddressAndCodeDirectLogin() {
        val page = QrFill.connectFormPage("tok123")
        assertTrue(page.contains("name=\"address\""))
        assertTrue(page.contains("name=\"code\""))
        assertTrue(page.contains("NAS 地址"))
        assertTrue(page.contains("配对码（令牌"))
        val app = src("app/fnstream/mobile/ui/App.kt")
        // 旧推送确认卡不在，一次扫码入口在登录/连接/设置
        assertFalse(app.contains("FeiniuConnectCard"))
        assertTrue(app.contains("扫码连接飞牛 · 一次填地址+配对码"))
        assertTrue(app.contains("ConnectScanDialog("))
        // 推送后直接配对登录，不二次确认填入
        assertTrue(app.contains("doPairWith(addr, code)"))
        assertTrue(app.contains("doScanPair(addr, code)"))
        assertTrue(app.contains("doPairNewServer(addr, code)"))
        // 证书信任焦点落信任按钮，遥控 OK
        assertTrue(app.contains("信任此证书并继续"))
        assertTrue(app.contains("trustFocus.requestFocus()"))
        // 原配对码手填保留
        assertTrue(app.contains("新 NAS 配对码"))
        assertTrue(app.contains("飞流 fnStream v1.0.26"))
    }
}
