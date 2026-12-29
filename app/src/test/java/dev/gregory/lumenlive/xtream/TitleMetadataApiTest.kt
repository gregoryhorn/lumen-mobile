package dev.gregory.lumenlive.xtream

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleMetadataApiTest {
    @Test
    fun movieUsesVodActionAndFallsBackByField() = withPortal { server, account ->
        server.enqueue(MockResponse().setBody("""{
          "info": {"genre":" Drame / Fantaisie, drame ","plot":"Lâ€™Ã©tÃ© à São Paulo.",
                   "rating":"7.8","releasedate":"", "movie_image":"http://cdn.example.test/bad.jpg"},
          "movie_data": {"stream_id":18,"release_date":"2023-06-30","description":"Not preferred",
                         "cover":"https://cdn.example.test/posters/a.jpg"},
          "episodes": {"1":[{"id":100,"episode_num":1,"title":"Not a movie episode"}]}
        }"""))
        val info = runBlocking { XtreamClient().titleInfo(account, DemandKind.Movies, "movie/18 +") }
        assertEquals(listOf("Drame", "Fantaisie"), info.metadata.genres)
        assertEquals("L’été à São Paulo.", info.metadata.description)
        assertEquals("2023-06-30", info.metadata.releaseDate)
        assertEquals(7.8, info.metadata.rating)
        assertEquals("https://cdn.example.test/posters/a.jpg", info.metadata.posterUrl)
        assertNull(info.episodes)
        assertRequest(server, "get_vod_info", "vod_id", "movie/18 +")
    }

    @Test
    fun seriesReadsDetailsAndEpisodesFromOneResponse() = withPortal { server, account ->
        server.enqueue(MockResponse().setBody("""{
          "seasons": [{"season_number":1}],
          "info": {"cover":"https://cdn.example.test/cover.webp","genre":[{"id":2,"name":" Mystery "},"Sci-Fi"],
                   "releaseDate":"2021-04-02","overview":"A first line.\nA second line.","rating_5based":4.25},
          "episodes": {"1":{"7":{"id":"20","episode_num":2,"title":"Fixture episode","container_extension":"mkv"}}},
          "movie_data": {"rating":1},"rating":2
        }"""))
        val info = runBlocking { XtreamClient().titleInfo(account, DemandKind.Series, "19") }
        assertEquals(listOf("Mystery", "Sci-Fi"), info.metadata.genres)
        assertEquals("2021-04-02", info.metadata.releaseDate)
        assertEquals("A first line.\nA second line.", info.metadata.description)
        assertEquals(8.5, info.metadata.rating)
        assertEquals("https://cdn.example.test/cover.webp", info.metadata.posterUrl)
        assertEquals(listOf(DemandEpisode("20", "Fixture episode", 1, 2, "mkv")), info.episodes)
        assertRequest(server, "get_series_info", "series_id", "19")
    }

    @Test
    fun badEpisodesDoNotDiscardValidSeriesDetails() {
        val client = XtreamClient()
        withPortal { server, account ->
            for ((body, expected) in listOf(
                """{"info":{},"episodes":[]}""" to emptyList<DemandEpisode>(),
                """{"info":{}}""" to null,
                """{"info":{},"episodes":"ignored-marker"}""" to null,
            )) {
                server.enqueue(MockResponse().setBody(body))
                val result = runBlocking { client.titleInfo(account, DemandKind.Series, "7") }
                assertEquals(expected, result.episodes)
                assertEquals(emptyList<String>(), result.metadata.genres)
                assertNull(result.metadata.description)
                assertNull(result.metadata.rating)
                assertNull(result.metadata.releaseDate)
                assertNull(result.metadata.posterUrl)
            }
        }
    }

    @Test
    fun corruptDetailsAndTransportFailuresStayRetryableAndSanitized() = withPortal { server, account ->
        val client = XtreamClient()
        val tooDeep = "[".repeat(40) + "0" + "]".repeat(40)
        for (body in listOf(
            """{"episodes": [], "plot":"private-marker"}""",
            """{"info":"private-marker"}""",
            """{"info":{},"ignored":$tooDeep}""",
            """{"info":{"plot":"private-marker"""",
            """{"info":{}} false""",
        )) {
            server.enqueue(MockResponse().setBody(body))
            val failure = assertThrows(XtreamFailure::class.java) {
                runBlocking { client.titleMetadata(account, DemandKind.Series, "7") }
            }
            assertEquals("The portal returned an invalid response.", failure.userMessage)
            assertNull(failure.cause)
        }
        server.enqueue(MockResponse().setResponseCode(503).setBody("private-marker"))
        val failure = assertThrows(XtreamFailure::class.java) {
            runBlocking { client.titleMetadata(account, DemandKind.Movies, "7") }
        }
        assertEquals(503, failure.status)
        assertEquals("The portal returned HTTP 503.", failure.userMessage)
        server.enqueue(MockResponse().setHeader("Content-Length", 16 * 1024 * 1024))
        val oversized = assertThrows(XtreamFailure::class.java) {
            runBlocking { client.titleMetadata(account, DemandKind.Series, "7") }
        }
        assertEquals("The portal response is too large.", oversized.userMessage)
        server.enqueue(MockResponse().setBody("""{"movie_data":{"plot":"Fallback"}}"""))
        assertEquals("Fallback", runBlocking { client.titleMetadata(account, DemandKind.Movies, "7") }.description)
    }

    @Test
    fun persistedPosterUrlsAndFetchRejectUnsafeDestinations() {
        for (url in listOf(
            "http://cdn.example.test/a.jpg", "https://cdn.example.test/a.jpg?", "https://cdn.example.test/a.jpg#",
            "https://name@cdn.example.test/a.jpg", "https://cdn.example.test/a b.jpg", "https://cdn.example.test:8443/a.jpg",
            "https://127.0.0.1/a.jpg", "https://[::1]/a.jpg", "https://[fc00::1]/a.jpg", "https://[::ffff:192.168.1.1]/a.jpg",
            "https://2130706433/a.jpg", "https://localhost./a.jpg", "https://photos.local/a.jpg",
        )) {
            assertNull(parseTitlePosterUrl(url))
            assertNull(runBlocking { fetchTitlePoster(url) })
        }
        assertEquals("https://cdn.example.test/a%20b.jpg", parseTitlePosterUrl("https://cdn.example.test/a%20b.jpg").toString())
    }

    @Test
    fun titleMetadataDoesNotKeepAccountValuesInPosterPath() = withPortal { server, account ->
        server.enqueue(MockResponse().setBody("""{"info":{
            "cover":"https://cdn.example.test/path/%66ixturePass.jpg",
            "movie_image":"https://cdn.example.test/path/fixtureUser/poster.jpg",
            "poster":"https://cdn.example.test/path/clean.jpg"
        }}"""))
        val result = runBlocking { XtreamClient().titleMetadata(account, DemandKind.Movies, "7") }
        assertEquals("https://cdn.example.test/path/clean.jpg", result.posterUrl)
    }

    @Test
    fun posterDnsRejectsMixedAndSpecialUseAddresses() {
        val public = listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("2606:4700::1111"))
        assertEquals(public, requirePublicPosterAddresses(public))
        for (literal in listOf("0.1.2.3", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.2.3", "172.16.2.3",
            "192.168.1.1", "192.0.2.1", "198.18.0.1", "224.0.0.1", "240.0.0.1", "fe80::1", "::1", "fc00::1",
            "64:ff9b::7f00:1", "2002:a00:1::1", "2001:db8::1")) {
            val mixed = public + InetAddress.getByName(literal)
            assertThrows(UnknownHostException::class.java) { requirePublicPosterAddresses(mixed) }
        }
        assertThrows(UnknownHostException::class.java) { requirePublicPosterAddresses(emptyList()) }
    }

    @Test
    fun posterReaderRejectsWrongTypesAndUnknownLengthOverflows() {
        val bytes = Buffer().writeUtf8("fixture image body")
        val size = bytes.size
        assertNull(readTitlePoster(bytes.clone(), "text/html", size) { _, _ -> true })
        assertNull(readTitlePoster(bytes.clone(), "image/png", size) { _, _ -> false })
        assertNull(readTitlePoster(bytes.clone(), "image/png", size + 1) { _, _ -> true })
        val oversize = Buffer().write(ByteArray(2 * 1024 * 1024 + 1))
        assertNull(readTitlePoster(oversize, "image/png", -1) { _, _ -> true })
        assertEquals("fixture image body", readTitlePoster(bytes, "image/png", -1) { _, _ -> true }?.decodeToString())
    }

    @Test
    fun posterDimensionsCapBothAspectExtremesAndTotalPixels() {
        assertTrue(permissiblePosterDimensions(2000, 2000))
        assertFalse(permissiblePosterDimensions(3072, 3072))
        assertFalse(permissiblePosterDimensions(6000, 10))
        assertFalse(permissiblePosterDimensions(320, -1))
    }

    private fun withPortal(block: (MockWebServer, Account) -> Unit) {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val portal = Portal.parse("http://127.0.0.1:${server.port}/edge", allowFixture = true)
            block(server, Account(portal, "fixtureUser", "fixturePass"))
        }
    }

    private fun assertRequest(server: MockWebServer, action: String, parameter: String, id: String) {
        assertEquals(1, server.requestCount)
        val request = requireNotNull(server.takeRequest(1, SECONDS)?.requestUrl)
        assertEquals("/edge/player_api.php", request.encodedPath)
        assertEquals(action, request.queryParameter("action"))
        assertEquals(id, request.queryParameter(parameter))
        assertEquals(setOf("username", "password", "action", parameter), request.queryParameterNames)
    }
}
