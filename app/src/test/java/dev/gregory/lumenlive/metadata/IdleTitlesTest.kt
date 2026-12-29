package dev.gregory.lumenlive.metadata

import dev.gregory.lumenlive.xtream.*
import dev.gregory.lumenlive.xtream.DemandKind.*
import java.net.InetAddress
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IdleTitlesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun resumedPassSkipsCompletedWorkButRecoversInterruptedArtwork() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val portal = Portal.parse("http://127.0.0.1:${server.port}", true)
            val account = Account(portal, "viewer", "fixture")
            val cache = TitleMetadataCache(folder.root)
            val api = XtreamClient()
            val reply = """{"info":{"genre":"Drama","cover":"https://images.example.org/poster.jpg"}}"""
            server.enqueue(MockResponse().setBody(reply))
            val started = CompletableDeferred<Unit>()
            val job = launch {
                IdleTitles(cache, api, account, poster = { started.complete(Unit); awaitCancellation() })
                    .warm(Movies, "8")
            }
            withTimeout(5000) { started.await() }
            job.cancelAndJoin()
            assertEquals(listOf("Drama"), cache.read(account, Movies, "8")?.genres)
            assertNull(cache.readPoster(account, Movies, "8"))
            server.enqueue(MockResponse().setBody(reply))
            val reopened = TitleMetadataCache(folder.root)
            val worker = IdleTitles(reopened, api, account, poster = { byteArrayOf(3) })
            worker.warm(Movies, "8")
            worker.warm(Movies, "8")
            assertEquals(2, server.requestCount)
            assertArrayEquals(byteArrayOf(3), reopened.readPoster(account, Movies, "8"))
            assertNull(reopened.read(Account(portal, "second", "fixture"), Movies, "8"))
            assertNull(reopened.read(account, Series, "8"))
            assertFalse(folder.root.walk().filter { it.isFile }.any { "poster.jpg" in it.readText() })
        }
    }

    @Test fun idlePassUsesOnlyEligibleCategoriesAndReopensWithoutRepeatedInfo() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "viewer", "fixture")
            val api = XtreamClient()
            val categories = """[{"category_id":1,"category_name":"FR| Films"},
                {"category_id":2,"category_name":"UK| Films"},
                {"category_id":3,"category_name":"Empty","stream_count":0}]"""
            fun enqueue(body: String) { server.enqueue(MockResponse().setBody(body)) }
            enqueue(categories)
            enqueue("[]")
            enqueue("""[{"stream_id":8,"name":"Film","category_id":2}]""")
            enqueue("""{"info":{"genre":"Drama"}}""")
            enqueue(categories)
            enqueue("[]")
            withTimeout(10_000) {
                repeat(2) { IdleTitles(TitleMetadataCache(folder.root), api, account).resume() }
            }
            assertEquals(6, server.requestCount)
            val paths = List(server.requestCount) { server.takeRequest().requestUrl!! }
            assertEquals(listOf("2"), paths.mapNotNull { it.queryParameter("category_id") })
            assertEquals(listOf("8"), paths.mapNotNull { it.queryParameter("vod_id") })
        }
    }

    @Test fun outageDefersOnlyFailedRequestsUntilHealthyWorkFinishes() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "viewer", "fixture")
            val cache = TitleMetadataCache(folder.root)
            val pass = IdleTitles(cache, XtreamClient(), account)
            fun enqueue(body: String) = server.enqueue(MockResponse().setBody(body))
            val details = """{"info":{"genre":"Drama"}}"""
            enqueue("""[{"category_id":1,"category_name":"Films"},{"category_id":2,"category_name":"Drama"}]""")
            enqueue("[]")
            server.enqueue(MockResponse().setResponseCode(503))
            enqueue("""[{"stream_id":8,"name":"Offline"},{"stream_id":9,"name":"Broken"},
                {"stream_id":10,"name":"Healthy"}]""")
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
            enqueue("{}")
            enqueue(details)
            withTimeout(25_000) {
                val failure = runCatching { pass.resume() }.exceptionOrNull()
                assertTrue(failure is XtreamFailure)
                assertNotNull(cache.read(account, Movies, "10"))
                assertNull(cache.read(account, Movies, "8"))
                assertEquals(7, server.requestCount)
                enqueue("""[{"stream_id":11,"name":"Recovered"}]""")
                enqueue(details)
                enqueue(details)
                pass.resume()
                pass.resume()
            }
            val reopened = TitleMetadataCache(folder.root)
            for (id in listOf("8", "10", "11")) assertNotNull(reopened.read(account, Movies, id))
            assertNull(reopened.read(account, Movies, "9"))
            val requests = List(server.requestCount) { server.takeRequest().requestUrl!! }
            assertEquals(listOf("1", "2", "1"), requests.mapNotNull { it.queryParameter("category_id") })
            assertEquals(listOf("8", "8", "9", "10", "11"), requests.mapNotNull { it.queryParameter("vod_id") }.sortedBy { it.toInt() })
        }
    }

    @Test fun posterOutageRetriesWithFreshUrlWithoutRepeatingThePage() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "viewer", "fixture")
            val cache = TitleMetadataCache(folder.root)
            val client = okhttp3.OkHttpClient()
            val paths = mutableListOf<String>()
            val artwork = kotlinx.coroutines.flow.MutableStateFlow<Pair<DemandKind, String>?>(null)
            val pass = IdleTitles(cache, XtreamClient(), account,
                onArtwork = { kind, id -> artwork.value = kind to id }, poster = { url ->
                paths.add(url.substringAfterLast('/'))
                val request = okhttp3.Request.Builder().url(server.url("/poster")).build()
                client.newCall(request).awaitPoster { bytes, _ -> bytes.contentEquals(byteArrayOf(65)) }
            })
            server.enqueue(MockResponse().setBody("""[{"category_id":2,"category_name":"UK| Films"}]"""))
            server.enqueue(MockResponse().setBody("[]"))
            server.enqueue(MockResponse().setBody("""[{"stream_id":8,"name":"Film","category_id":2}]"""))
            fun detail(name: String) = MockResponse().setBody(
                """{"info":{"genre":"Drama","cover":"https://images.example.org/$name.jpg"}}""")
            server.enqueue(detail("first"))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(detail("second"))
            server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody("A"))
            withTimeout(12000) {
                val error = runCatching { pass.resume() }.exceptionOrNull() as XtreamFailure
                assertEquals(503, error.status)
                assertTrue(error.retryIdle)
                assertEquals(listOf("Drama"), cache.read(account, Movies, "8")?.genres)
                assertNull(cache.readPoster(account, Movies, "8"))
                var reads = 0
                val openPanel = async(start = CoroutineStart.UNDISPATCHED) {
                    artwork.awaitRecoveredPoster(Movies, "8") {
                        reads++
                        cache.readPoster(account, Movies, "8")
                    }
                }
                artwork.value = Series to "8"
                yield()
                artwork.value = Movies to "9"
                yield()
                assertEquals(1, reads) // Initial disk check only, neither unrelated event causes a read.
                pass.resume()
                assertArrayEquals(byteArrayOf(65), openPanel.await())
                assertEquals(2, reads)
                // A retained panel returning from Home sees the job's file without a flow event.
                artwork.value = null
                val resumed = artwork.awaitRecoveredPoster(Movies, "8") {
                    cache.readPoster(account, Movies, "8")
                }
                assertArrayEquals(byteArrayOf(65), resumed)
                pass.resume()
            }
            assertEquals(listOf("first.jpg", "second.jpg"), paths)
            assertArrayEquals(byteArrayOf(65), cache.readPoster(account, Movies, "8"))
            assertEquals(7, server.requestCount)
            assertFalse(folder.root.walk().filter { it.isFile }.any { "images.example.org" in it.readText() })
        }
    }

    @Test fun onlyCurrentEligibleScopedPagesCanBeReused() = runBlocking {
        val account = Account(Portal.parse("https://fixture.invalid"), "viewer", "fixture")
        val cache = TitleMetadataCache(folder.root)
        val rows = listOf(DemandTitle("8", "Film", "ts"))
        cache.writePage(account, Movies, "4", rows)
        val reopened = TitleMetadataCache(folder.root)
        assertEquals(rows, reopened.page(account, Movies, "4"))
        assertNull(reopened.page(account, Series, "4"))
        assertNull(reopened.page(Account(account.portal, "second", "fixture"), Movies, "4"))
        folder.root.walk().filter { it.isFile }.forEach { it.setLastModified(1L) }
        assertNull(reopened.page(account, Movies, "4"))
        cache.clear()
        assertFalse(folder.root.walk().any { it.isFile })
    }
}
