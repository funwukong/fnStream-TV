package app.fnstream.mobile

import app.fnstream.mobile.core.Diag
import app.fnstream.mobile.core.Parse
import app.fnstream.mobile.core.ServerUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {

    @Test
    fun normalizeBareIpAddsDefaultPort() {
        assertEquals("http://192.168.1.10:5666", ServerUrl.normalize("192.168.1.10"))
        assertEquals("http://192.168.1.10:5666", ServerUrl.normalize("192.168.1.10:5666"))
        assertEquals("http://nas.local:8000", ServerUrl.normalize("http://nas.local:8000/"))
    }

    @Test
    fun normalizeHttpsDomainKeepsNoPort() {
        assertEquals("https://nas.example.com", ServerUrl.normalize("https://nas.example.com"))
        assertEquals(
            "https://nas.example.com:5667",
            ServerUrl.normalize("https://nas.example.com:5667/v")
        )
        assertEquals(
            "https://example.com/fn",
            ServerUrl.normalize("https://example.com/fn/")
        )
    }

    @Test
    fun normalizeRejectsGarbage() {
        assertEquals("", ServerUrl.normalize(""))
        assertEquals("", ServerUrl.normalize("   "))
    }

    @Test
    fun remotePortalDetected() {
        assertTrue(ServerUrl.isRemotePortal("https://fnos.net/abc123"))
        assertTrue(ServerUrl.isRemotePortal("abc.fnos.net"))
        assertFalse(ServerUrl.isRemotePortal("192.168.1.10"))
    }

    @Test
    fun resolveRelativePoster() {
        assertEquals(
            "http://192.168.1.10:5666/v/img/a.jpg",
            ServerUrl.resolve("http://192.168.1.10:5666", "/v/img/a.jpg")
        )
        assertEquals(
            "https://cdn.example.com/a.jpg",
            ServerUrl.resolve("http://192.168.1.10:5666", "https://cdn.example.com/a.jpg")
        )
        assertEquals("", ServerUrl.resolve("http://x", ""))
        assertEquals("", ServerUrl.resolve("http://x", null))
    }

    @Test
    fun parseLibraries() {
        val root = JSONObject(
            """{"code":0,"data":[
              {"guid":"g1","title":"电影","category":"Movie","poster":"/p1.jpg"},
              {"guid":"g2","name":"热门短剧","category":"TV","posters":["/p2.jpg"]},
              {"guid":"","title":"坏数据"}
            ]}"""
        )
        val libs = Parse.libraries(root, "http://192.168.1.10:5666")
        assertEquals(2, libs.size)
        assertEquals("热门短剧", libs[1].title)
        assertEquals("http://192.168.1.10:5666/p2.jpg", libs[1].poster)
    }

    @Test
    fun parseItemsWithTotal() {
        val root = JSONObject(
            """{"code":0,"data":{"total":120,"list":[
              {"guid":"a","title":"【在线】测试剧 ·更新至10集","type":"TV",
               "poster":"https://img.example.com/a.jpg","release_date":"2026",
               "vote_average":"8.26","is_favorite":1,"number_of_episodes":20},
              {"guid":"b","title":"电影B","type":"Movie","poster":"",
               "release_date":"2025-01-02","vote_average":"0"}
            ]}}"""
        )
        val (items, total) = Parse.items(root, "http://nas:5666")
        assertEquals(120, total)
        assertEquals(2, items.size)
        assertEquals("测试剧", items[0].displayTitle)
        assertEquals("2026", items[0].year)
        assertEquals("8.3", items[0].score)
        assertTrue(items[0].isFavorite)
        assertEquals("", items[1].score)
        assertEquals("", items[1].poster)
    }

    @Test
    fun parseSearchArrayShape() {
        val root = JSONObject(
            """{"code":0,"data":[{"guid":"x","title":"片","type":"Movie"}]}"""
        )
        val (items, total) = Parse.items(root, "http://nas:5666")
        assertEquals(1, items.size)
        assertEquals(1, total)
    }

    @Test
    fun parseLines() {
        val root = JSONObject(
            """{"code":0,"data":{"qualities":[
              {"resolution":"线路A","bitrate":1001},
              {"resolution":"4K","bitrate":1002},
              {"resolution":"","bitrate":0}
            ]}}"""
        )
        val lines = Parse.lines(root)
        assertEquals(2, lines.size)
        assertEquals(1002L, lines[1].bitrate)
    }

    @Test
    fun diagSanitizesSecrets() {
        val out = Diag.sanitize(
            "GET https://nas.example.com/v/play?token=abc123&sig=deadbeef " +
                "Authorization: Bearer xyz password=hunter2 " +
                "hash 0123456789abcdef0123456789abcdef01234567"
        )
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("0123456789abcdef0123456789abcdef"))
    }

    @Test
    fun parsePosterNestedShapes() {
        val root = JSONObject(
            """{"code":0,"data":{"list":[
              {"guid":"a","title":"A","poster":{"url":"https://img.example.com/a.jpg"}},
              {"guid":"b","title":"B","logos":[{"path":"/v/api/v1/media/poster/b.jpg"}]},
              {"guid":"c","title":"C","images":{"poster":"https://img.example.com/c.jpg"}},
              {"guid":"d","title":"D","poster":"","posters":"/online/abc.jpg?crop=16x9"}
            ],"total":4}}"""
        )
        val (items, _) = Parse.items(root, "https://nas.local:5667")
        assertEquals("https://img.example.com/a.jpg", items[0].poster)
        assertTrue(items[1].poster.endsWith("/media/poster/b.jpg"))
        assertEquals("https://img.example.com/c.jpg", items[2].poster)
        assertTrue(items[3].posterCandidates.isNotEmpty())
    }
}
