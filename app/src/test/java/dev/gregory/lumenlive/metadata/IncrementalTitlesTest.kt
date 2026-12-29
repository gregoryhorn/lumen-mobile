package dev.gregory.lumenlive.metadata

import dev.gregory.lumenlive.xtream.*
import dev.gregory.lumenlive.xtream.DemandKind.*
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncrementalTitlesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun emptyPageAndRejectedPosterAreNotRequestedAgainOnReopen() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "viewer", "fixture")
            val cache = TitleMetadataCache(folder.root)
            cache.writePage(account, Series, "5", emptyList())
            server.enqueue(MockResponse().setBody("""{"info":{"genre":"Drama","cover":"https://images.example.org/poster.jpg"}}"""))
            IdleTitles(cache, XtreamClient(), account, poster = { null }).warm(Movies, "2")
            val reopened = TitleMetadataCache(folder.root)
            assertEquals(emptyList<DemandTitle>(), reopened.page(account, Series, "5"))
            assertTrue(reopened.complete(account, Movies, "2"))
            IdleTitles(reopened, XtreamClient(), account).warm(Movies, "2")
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun expiredPagesAddOneMovieAndUpdateEpisodesWithoutDownloadingSavedArt() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "viewer", "fixture")
            val cache = TitleMetadataCache(folder.root)
            cache.write(account, Movies, "1", TitleMetadata(listOf("Drama")))
            cache.write(account, Series, "1", TitleMetadata(listOf("Comedy")))
            cache.writeEpisodes(account, "1", listOf(DemandEpisode("11", "Pilot", 1, 1, "mp4")))
            cache.writePoster(account, Series, "1", byteArrayOf(1))
            cache.writePage(account, Movies, "4", listOf(DemandTitle("1", "Old film", "mp4")))
            folder.root.walk().filter { it.isFile }.forEach { assertTrue(it.setLastModified(1L)) }
            // The grid can save a new film's cover before details arrive.
            cache.writePoster(account, Movies, "2", byteArrayOf(2))
            fun reply(body: String) = server.enqueue(MockResponse().setBody(body))
            fun groups() {
                reply("""[{"category_id":4,"category_name":"Movies"}]""")
                reply("""[{"category_id":5,"category_name":"Series"}]""")
            }
            val info = """{"genre":"Comedy","cover":"https://images.example.org/poster.jpg"}"""
            groups()
            reply("""[{"stream_id":1,"name":"Old film"},{"stream_id":2,"name":"New film"}]""")
            reply("""{"info":$info}""")
            reply("""[{"series_id":1,"name":"Ongoing"}]""")
            reply("""{"info":$info,"episodes":{"1":[{"id":11,"episode_num":1,"title":"Pilot"},
                {"id":12,"episode_num":2,"title":"Return"}]}}""")
            var downloads = 0
            withTimeout(15000) {
                repeat(2) { pass ->
                    if (pass == 1) {
                        assertEquals(listOf("11", "12"), cache.readEpisodes(account, "1")?.map { it.id })
                        groups()
                    }
                    IdleTitles(TitleMetadataCache(folder.root), XtreamClient(), account,
                        poster = { downloads++; byteArrayOf(9) }).resume()
                }
            }
            val reopened = TitleMetadataCache(folder.root)
            assertEquals(listOf("11", "12"), reopened.readEpisodes(account, "1")?.map { it.id })
            assertEquals(setOf("1", "2"), reopened.saved(account, Movies, reopened.page(account, Movies, "4")!!).keys)
            assertEquals(0, downloads)
            val requests = List(server.requestCount) { server.takeRequest().requestUrl!! }
            assertEquals(listOf("4", "5"), requests.mapNotNull { it.queryParameter("category_id") })
            assertEquals(listOf("2"), requests.mapNotNull { it.queryParameter("vod_id") })
            assertEquals(listOf("1"), requests.mapNotNull { it.queryParameter("series_id") })
        }
    }
}
