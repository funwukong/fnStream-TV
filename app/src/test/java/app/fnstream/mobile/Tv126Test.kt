package app.fnstream.mobile

import app.fnstream.mobile.core.NasDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.0.26 局域网自动发现 NAS：限量扫描、形态判定、点选填地址。 */
class Tv126Test {

    private fun src(path: String): String {
        val candidates = listOf(
            File(path), File("app/$path"), File("../app/$path"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到源文件 $path")
    }

    @Test fun hostsForSlash24ExcludesSelfNetworkBroadcast() {
        val hosts = NasDiscovery.hostsFor("192.168.1.20", 24)
        assertEquals(253, hosts.size)
        assertFalse(hosts.contains("192.168.1.20"))
        assertFalse(hosts.contains("192.168.1.0"))
        assertFalse(hosts.contains("192.168.1.255"))
        assertTrue(hosts.contains("192.168.1.10"))
    }

    @Test fun hostsForWidePrefixCappedToLocalSlash24() {
        // /16 只扫本机所在 /24，不扫 65534 台
        val hosts = NasDiscovery.hostsFor("10.0.5.20", 16)
        assertEquals(253, hosts.size)
        assertTrue(hosts.all { it.startsWith("10.0.5.") })
        // /25 按实际子网
        val narrow = NasDiscovery.hostsFor("192.168.1.200", 25)
        assertEquals(125, narrow.size)
        assertTrue(narrow.all {
            it.substringAfterLast('.').toInt() in 129..254
        })
        assertTrue(NasDiscovery.hostsFor("不是IP", 24).isEmpty())
        assertTrue(NasDiscovery.hostsFor("192.168.1.2", 32).isEmpty())
    }

    @Test fun classifyFeiniuMarkers() {
        val ip = "192.168.1.10"
        assertEquals(
            NasDiscovery.Confidence.FEINIU,
            NasDiscovery.classifyFeiniu(
                ip,
                NasDiscovery.ProbeResponse(
                    200, body = """{"code":0,"data":{"nas_oauth":{"app_id":"x"}}}""",
                ),
            ),
        )
        assertEquals(
            NasDiscovery.Confidence.FEINIU,
            NasDiscovery.classifyFeiniu(
                ip,
                NasDiscovery.ProbeResponse(
                    200, body = """{"code":1,"msg":"invalid sign"}""",
                ),
            ),
        )
        // 同主机跳 5667 是飞牛网关形态
        assertEquals(
            NasDiscovery.Confidence.FEINIU,
            NasDiscovery.classifyFeiniu(
                ip,
                NasDiscovery.ProbeResponse(
                    302, location = "https://192.168.1.10:5667/v/",
                ),
            ),
        )
        // 跳外站不认，普通网页只算疑似
        assertEquals(
            NasDiscovery.Confidence.SUSPECT,
            NasDiscovery.classifyFeiniu(
                ip,
                NasDiscovery.ProbeResponse(
                    302, location = "https://example.com:5667/",
                ),
            ),
        )
        assertEquals(
            NasDiscovery.Confidence.SUSPECT,
            NasDiscovery.classifyFeiniu(
                ip, NasDiscovery.ProbeResponse(200, body = "<html>hello</html>"),
            ),
        )
        assertEquals(
            NasDiscovery.Confidence.SUSPECT,
            NasDiscovery.classifyFeiniu(ip, null),
        )
    }

    @Test fun fnStreamPairRouteOnly405Confirms() {
        assertTrue(
            NasDiscovery.isFnStreamPairRoute(
                NasDiscovery.ProbeResponse(405),
            ),
        )
        assertFalse(
            NasDiscovery.isFnStreamPairRoute(
                NasDiscovery.ProbeResponse(404),
            ),
        )
        assertFalse(
            NasDiscovery.isFnStreamPairRoute(
                NasDiscovery.ProbeResponse(200, body = "<html>spa</html>"),
            ),
        )
        assertFalse(NasDiscovery.isFnStreamPairRoute(null))
    }

    @Test fun parseResponseAndSortDedup() {
        val resp = NasDiscovery.parseResponse(
            "HTTP/1.1 302 Found\r\nLocation: https://192.168.1.10:5667/v/\r\n" +
                "Content-Length: 0\r\n\r\nbody",
        )
        assertEquals(302, resp.status)
        assertEquals("https://192.168.1.10:5667/v/", resp.location)
        assertEquals("body", resp.body)

        val sorted = NasDiscovery.sortFound(
            listOf(
                NasDiscovery.Found(
                    "192.168.1.30", NasDiscovery.Confidence.SUSPECT, 5,
                ),
                NasDiscovery.Found(
                    "192.168.1.10", NasDiscovery.Confidence.FEINIU, 5,
                ),
                NasDiscovery.Found(
                    "192.168.1.10", NasDiscovery.Confidence.FNSTREAM, 9,
                ),
                NasDiscovery.Found(
                    "192.168.1.2", NasDiscovery.Confidence.FEINIU, 5,
                ),
            ),
        )
        assertEquals(
            listOf("192.168.1.10", "192.168.1.2", "192.168.1.30"),
            sorted.map { it.ip },
        )
        assertEquals(
            NasDiscovery.Confidence.FNSTREAM, sorted.first().confidence,
        )
        assertEquals("http://192.168.1.10:5666", sorted.first().base)
    }

    @Test fun discoveryWiringAndNoCredentialProbe() {
        val core = src(
            "src/main/java/app/fnstream/mobile/core/NasDiscovery.kt",
        )
        // 探针不带凭证、不 POST 空配对码、不探管理端点
        assertFalse(core.contains("\"POST"))
        assertTrue(core.contains("\"GET \$path HTTP/1.1"))
        assertFalse(core.contains("device/accounts"))
        assertFalse(core.contains("Authorization"))
        assertTrue(core.contains("/v/api/v1/sys/config"))
        assertTrue(core.contains("DevicePaths.PAIR_PATH"))
        assertTrue(core.contains("MAX_SEGMENTS = 2"))

        val app = src("src/main/java/app/fnstream/mobile/ui/App.kt")
        // 登录/连接/设置三处点选填地址
        assertEquals(3, app.split("NasDiscoveryCard(onPick").size - 1)
        assertTrue(app.contains("address = nas.ip"))
        assertTrue(app.contains("discoveredAddr = nas.ip"))
        assertTrue(app.contains("remoteAddress = nas.ip"))
        assertTrue(app.contains("飞流 fnStream v1.0.26"))

        val ui = src(
            "src/main/java/app/fnstream/mobile/ui/NasDiscoveryUi.kt",
        )
        assertTrue(ui.contains("自动发现局域网 NAS"))
        assertTrue(ui.contains("LaunchedEffect(Unit) { start() }"))
        assertTrue(ui.contains("没发现飞牛 NAS"))
    }
}
