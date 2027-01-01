package app.fnstream.mobile

import app.fnstream.mobile.core.DevicePaths
import app.fnstream.mobile.core.FocusPatrol
import app.fnstream.mobile.core.FocusRestorePolicy
import app.fnstream.mobile.core.LiveStartPolicy
import app.fnstream.mobile.core.MpvEndDecision
import app.fnstream.mobile.core.MpvEndPolicy
import app.fnstream.mobile.core.PairResponse
import app.fnstream.mobile.core.RequestGen
import app.fnstream.mobile.core.ServerUrl
import app.fnstream.mobile.core.Session
import app.fnstream.mobile.core.SessionMode
import app.fnstream.mobile.core.ZhiboParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.15 奥尼清单核实选定批：1 MPV 结束原因、2 选台优先、
 * 3 令牌不降级、7 订阅收敛（存储层真机验）、8 Surface 重建
 * （代际 key 真机验）、9 续播/竞态/焦点、10 服务端契约+焦点巡检。
 * 契约夹具按 fpk 1.7.7 实际响应形态写（example.com 假数据）。
 */
class Tv115Test {

    // 1 MPV 错误不跳集
    @Test fun mpvEndNotLoadedIsError() {
        assertEquals(
            MpvEndDecision.ERROR,
            MpvEndPolicy.decide(false, false, 0.0, 3600.0),
        )
        assertEquals(
            MpvEndDecision.ERROR,
            MpvEndPolicy.decide(false, true, 3600.0, 3600.0),
        )
    }

    @Test fun mpvEndMidStreamBreakIsError() {
        assertEquals(
            MpvEndDecision.ERROR,
            MpvEndPolicy.decide(true, false, 120.0, 3600.0),
        )
        // 直播无时长：流结束是断线
        assertEquals(
            MpvEndDecision.ERROR,
            MpvEndPolicy.decide(true, false, 600.0, -1.0),
        )
    }

    @Test fun mpvEndRealEofIsEnded() {
        assertEquals(
            MpvEndDecision.ENDED,
            MpvEndPolicy.decide(true, true, 100.0, 3600.0),
        )
        assertEquals(
            MpvEndDecision.ENDED,
            MpvEndPolicy.decide(true, false, 3599.0, 3600.0),
        )
        assertEquals(
            MpvEndDecision.ENDED,
            MpvEndPolicy.decide(true, false, 99.0, 100.0),
        )
    }

    // 2 显式选台优先于记忆
    @Test fun liveExplicitStartBeatsMemory() {
        assertEquals(5, LiveStartPolicy.resolve(5, 100, 3, true))
        assertEquals(0, LiveStartPolicy.resolve(0, 100, 3, true))
    }

    @Test fun liveMemoryOnlyWhenNoExplicit() {
        assertEquals(3, LiveStartPolicy.resolve(-1, 100, 3, true))
        assertEquals(0, LiveStartPolicy.resolve(-1, 100, 3, false))
        assertEquals(0, LiveStartPolicy.resolve(999, 100, 999, true))
        assertEquals(-1, LiveStartPolicy.resolve(0, 0, 0, true))
    }

    // 3 令牌不降级
    @Test fun tokenNotSentOnDowngrade() {
        assertFalse(
            ServerUrl.canSendToken(
                "https://nas.example.com:5667",
                "http://nas.example.com:5666/v/api/v1/item/list",
            )
        )
        assertFalse(
            ServerUrl.canSendToken(
                "https://nas.example.com:5667",
                "https://nas.example.com:9999/v/x",
            )
        )
        assertFalse(
            ServerUrl.canSendToken(
                "https://nas.example.com:5667",
                "https://other.example.com:5667/v/x",
            )
        )
    }

    @Test fun tokenSentSameOriginAndUpgradePair() {
        assertTrue(
            ServerUrl.canSendToken(
                "https://nas.example.com:5667",
                "https://nas.example.com:5667/v/x",
            )
        )
        assertTrue(
            ServerUrl.canSendToken(
                "http://nas.example.com:5666",
                "https://nas.example.com:5667/v/x",
            )
        )
        assertTrue(
            ServerUrl.canSendToken(
                "http://nas.example.com:5666",
                "http://nas.example.com:5666/v/x",
            )
        )
    }

    @Test fun redirectDowngradeBlockedUpgradeAllowed() {
        assertTrue(
            ServerUrl.canFollowRedirect(
                "http://nas.example.com:5666",
                "https://nas.example.com:5667",
            )
        )
        assertFalse(
            ServerUrl.canFollowRedirect(
                "https://nas.example.com:5667",
                "http://nas.example.com:5666",
            )
        )
        assertFalse(
            ServerUrl.canFollowRedirect(
                "http://nas.example.com:5666",
                "http://other.example.com:5666",
            )
        )
    }

    @Test fun authHeadersEmptyOnDowngrade() {
        val session = Session(
            base = "https://nas.example.com:5667",
            username = "u", token = "t",
            mode = SessionMode.DEVICE,
        )
        assertTrue(
            DevicePaths.authHeaders(
                session, "http://nas.example.com:5666/v/x",
            ).isEmpty()
        )
        assertTrue(
            DevicePaths.authHeaders(
                session, "https://nas.example.com:5667/v/x",
            ).containsKey(DevicePaths.HEADER)
        )
    }

    @Test fun deviceResolveNormalizesOriginToBase() {
        val resolved = DevicePaths.resolve(
            "https://nas.example.com:5667",
            "http://nas.example.com:5666/online/abc.jpg",
            SessionMode.DEVICE,
        )
        assertEquals(
            "https://nas.example.com:5667/v/api/ext/device/online/abc.jpg",
            resolved,
        )
    }

    // 9 竞态代际
    @Test fun requestGenDiscardsStale() {
        val gen = RequestGen()
        val first = gen.next()
        val second = gen.next()
        assertFalse(gen.isCurrent(first))
        assertTrue(gen.isCurrent(second))
        gen.invalidate()
        assertFalse(gen.isCurrent(second))
    }

    // 10 焦点巡检 + 恢复策略
    @Test fun focusPatrolAuditClean() {
        assertTrue(FocusPatrol.audit().isEmpty())
        assertTrue(
            FocusPatrol.audit(
                mapOf("a" to "x", "b" to "x"),
                listOf("a", "b", "c"),
            ).size == 2
        )
    }

    @Test fun focusRestorePicksRegisteredOnly() {
        assertEquals(
            "episode:3",
            FocusRestorePolicy.pickRestore(
                "episode:3", listOf("play", "episode:3"),
            ),
        )
        // 原目标消失：同组最近或第一个兜底，不丢焦点
        assertEquals(
            "episode:8",
            FocusRestorePolicy.pickRestore(
                "episode:9", listOf("play", "episode:8", "episode:2"),
            ),
        )
        assertEquals(
            "play",
            FocusRestorePolicy.pickRestore(
                "episode:9", listOf("play"),
            ),
        )
    }

    // 10 服务端契约：配对响应
    @Test fun contractPairResponse() {
        val root = JSONObject(
            """{"code":0,"data":{"device_token":"tok-example",""" +
                """"account_name":"alice","is_admin":1}}"""
        )
        val session = PairResponse.parse(
            root, "https://nas.example.com:5667", "TV",
        )
        assertEquals("tok-example", session.token)
        assertEquals("alice", session.username)
        assertTrue(session.isAdmin)
        assertEquals(SessionMode.DEVICE, session.mode)
    }

    @Test(expected = Exception::class)
    fun contractPairMissingTokenThrows() {
        PairResponse.parse(
            JSONObject("""{"code":0,"data":{}}"""),
            "https://nas.example.com:5667", "TV",
        )
    }

    // 10 服务端契约：飞流直播频道（category 优先、活线扁平化）
    @Test fun contractZhiboChannels() {
        val root = JSONObject(
            """{"code":0,"data":{"version":7,"channels":[""" +
                """{"name":"CCTV-1","category":"中央","group":"旧分组",""" +
                """"logo":"","epg_now":"新闻","lines":[""" +
                """{"url":"https://example.com/a.m3u8","ua":"UA1"},""" +
                """{"url":"https://example.com/b.m3u8"}]},""" +
                """{"name":"无线台","category":"地方","lines":[]}],""" +
                """"probe":{"enabled":true,"last_at":123,"alive":2,"total":3}}}"""
        )
        val result = ZhiboParser.parseObject(root)
        assertEquals(2, result.channels.size)
        assertEquals("中央", result.channels[0].group)
        assertEquals("UA1", result.channels[0].ua)
        assertEquals(listOf("中央" to 1), result.categories)
        assertEquals(7L, result.version)
        assertTrue(result.probeText.contains("活 2/3"))
    }

    @Test fun contractZhiboEmptyAndBadJson() {
        assertTrue(ZhiboParser.parse("not json").channels.isEmpty())
        assertTrue(
            ZhiboParser.parse("""{"code":0,"data":{}}""")
                .channels.isEmpty()
        )
    }
}
