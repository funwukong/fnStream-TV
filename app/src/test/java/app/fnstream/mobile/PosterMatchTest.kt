package app.fnstream.mobile

import app.fnstream.mobile.core.PosterMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PosterMatchTest {
    private fun tok(payload: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.toByteArray(Charsets.UTF_8))

    @Test
    fun plainTokenDecodesToDirect() {
        val url = "https://img.example.com/a/b.jpg"
        val poster = "https://nas.local:5667/v/api/ext/device/online/${tok(url)}.jpg"
        assertEquals(listOf(url), PosterMatch.directCandidates(poster))
    }

    @Test
    fun jsonTokenDecodesMainAndCandidates() {
        val payload =
            """{"u":"https://img1.example.com/x.jpg","c":["//img2.example.com/y.jpg"],"p":"pan"}"""
        val poster = "/online/${tok(payload)}.jpg?crop=16x9"
        assertEquals(
            listOf(
                "https://img1.example.com/x.jpg",
                "https://img2.example.com/y.jpg",
            ),
            PosterMatch.directCandidates(poster),
        )
    }

    @Test
    fun placeholderAndGarbageGiveEmpty() {
        assertTrue(
            PosterMatch.directCandidates(
                "/online/${tok("fnstream-placeholder://x")}.jpg"
            ).isEmpty()
        )
        assertTrue(PosterMatch.directCandidates("/online/!!!.jpg").isEmpty())
        assertTrue(PosterMatch.directCandidates("https://img.example.com/a.jpg").isEmpty())
    }

    @Test
    fun orderedDirectBeforeProxy() {
        val direct = "https://img.example.com/a.jpg"
        val proxy = "https://nas.local:5667/v/api/ext/device/online/${tok(direct)}.jpg"
        val third = "https://cdn.example.com/c.jpg"
        assertEquals(
            listOf(third, direct, proxy),
            PosterMatch.orderedCandidates(listOf(proxy, third), "nas.local"),
        )
    }
}

class TmdbFillTest {
    @org.junit.Test
    fun adultItemSkipsFill() = kotlinx.coroutines.runBlocking {
        var called = false
        app.fnstream.mobile.core.TmdbFill.handler = {
            called = true
            app.fnstream.mobile.core.TmdbMeta(poster = "https://img.example/p.jpg")
        }
        val adult = app.fnstream.mobile.core.MediaItem(
            guid = "g1", title = "成人片", type = "Movie",
            poster = "", isAdult = true,
        )
        org.junit.Assert.assertNull(
            app.fnstream.mobile.core.TmdbFill.fill(adult))
        org.junit.Assert.assertFalse(called)
        app.fnstream.mobile.core.TmdbFill.handler = null
    }
}

class TmdbDirectTest {
    @org.junit.Test
    fun parsePicksExactTitleYear() {
        val item = app.fnstream.mobile.core.MediaItem(
            guid = "g", title = "流浪地球", type = "Movie",
            poster = "", year = "2019",
        )
        val json = """{"results":[
          {"title":"流浪地球2","poster_path":"/a.jpg","release_date":"2023-01-01","vote_average":8.0},
          {"title":"流浪地球","poster_path":"/b.jpg","release_date":"2019-02-05","overview":"简介","vote_average":7.9}
        ]}"""
        val meta = app.fnstream.mobile.core.TmdbDirect.parseResults(json, item)
        org.junit.Assert.assertNotNull(meta)
        org.junit.Assert.assertTrue(meta!!.poster.endsWith("/b.jpg"))
        org.junit.Assert.assertEquals("简介", meta.overview)
    }
}
// 审计样本：服务端 inject 形态 poster/posters/backdrops=/online/token
