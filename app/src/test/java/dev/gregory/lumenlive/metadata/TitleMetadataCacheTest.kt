package dev.gregory.lumenlive.metadata

import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.DemandEpisode
import dev.gregory.lumenlive.xtream.DemandKind.Movies
import dev.gregory.lumenlive.xtream.DemandKind.Series
import dev.gregory.lumenlive.xtream.OnDemandPayload
import dev.gregory.lumenlive.xtream.Portal
import dev.gregory.lumenlive.xtream.XtreamClient
import okio.Buffer
import dev.gregory.lumenlive.xtream.DemandTitle
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TitleMetadataCacheTest {
    @Test fun pageRetainsConflictsAndExplicitYearsButLegacyOnlyPlays() = runBlocking {
        val cache = TitleMetadataCache(folder.root)
        val rows = OnDemandPayload.titles(Buffer().writeUtf8("""[
            {"stream_id":7,"name":"Lake"}, {"stream_id":7,"name":"River"},
            {"stream_id":8,"name":"Rain"}, {"stream_id":8,"name":"Rain (2020)"}
        ]"""), Movies, "1")
        cache.writePage(account, Movies, "1", rows)
        val saved = TitleMetadataCache(folder.root).page(account, Movies, "1")!!
        assertEquals("Lake", saved.first().name)
        assertFalse(saved.first().identityTrusted)
        assertTrue(saved.last().identityTrusted)
        assertEquals(2020, saved.last().alternateYear)

        val file = folder.root.walkTopDown().single { it.extension == "page" }
        DataOutputStream(file.outputStream()).use {
            it.writeInt(-2)
            it.writeInt(1)
            it.writeUTF("7")
            it.writeUTF("Lake")
            it.writeUTF("mp4")
            it.writeUTF("")
        }
        assertEquals(DemandTitle("7", "Lake", "mp4", identityTrusted = false, legacyPage = true),
            cache.page(account, Movies, "1")!!.single())
    }

    @get:Rule val folder = TemporaryFolder()

    private val portal = Portal.parse("https://fictional.invalid/portal-canary")
    private val account = Account(portal, "account-canary", "password-canary")
    private val details = TitleMetadata(
        genres = listOf("Science fiction", "Drame"),
        releaseDate = "2024-06-01",
        description = "Une histoire à Montréal.",
        rating = 8.5,
    )

    @Test
    fun movieAndSeriesMetadataAndPostersSurviveReopeningWithoutExpiring() = runBlocking {
        val cache = TitleMetadataCache(folder.root)
        cache.write(account, Movies, "7", details)
        cache.write(account, Series, "7", TitleMetadata())
        cache.writePoster(account, Movies, "7", byteArrayOf(1, 2, 3))
        cache.writePoster(account, Series, "7", byteArrayOf(4, 5, 6))
        folder.root.walkTopDown().filter { it.isFile }.forEach { it.setLastModified(1_000L) }

        val reopened = TitleMetadataCache(folder.root)
        assertEquals(details, reopened.read(account, Movies, "7"))
        assertEquals(TitleMetadata(), reopened.read(account, Series, "7"))
        assertNull(reopened.read(account, Series, "8"))
        assertArrayEquals(byteArrayOf(1, 2, 3), reopened.readPoster(account, Movies, "7"))
        assertArrayEquals(byteArrayOf(4, 5, 6), reopened.readPoster(account, Series, "7"))
        assertNull(reopened.readPoster(account, Series, "8"))
    }

    @Test
    fun accountIdentityAndPosterUrlStayOffDisk() = runBlocking {
        val cache = TitleMetadataCache(folder.root)
        val posterUrl = "https://fictional.invalid/poster-canary.jpg?token=url-canary"
        val id = "../id-canary"
        cache.write(account, Movies, id, details.copy(posterUrl = posterUrl))
        cache.writePoster(account, Movies, id, byteArrayOf(1))

        val otherUser = Account(portal, "other-account", "unrelated")
        val otherPortal = Account(Portal.parse("https://other.invalid"), account.username, "unrelated")
        for (other in listOf(otherUser, otherPortal)) {
            assertNull(cache.read(other, Movies, id))
            assertNull(cache.readPoster(other, Movies, id))
        }
        assertEquals(details, cache.read(account, Movies, id))
        val canaries = listOf("portal-canary", "account-canary", "password-canary", "id-canary", "poster-canary", "url-canary")
        folder.root.walkTopDown().forEach { entry ->
            val contents = if (entry.isFile) entry.readText() else ""
            for (canary in canaries) {
                assertFalse(entry.name.contains(canary))
                assertFalse(contents.contains(canary))
            }
        }
    }

    @Test
    fun conflictingEpisodeCoordinatesStayDistinctFromTrustedRowsAfterReopening() = runBlocking {
        val rows = OnDemandPayload.episodes(Buffer().writeUtf8("""{"episodes":{"1":[
            {"id":7,"season":2,"episode_num":1,"title":"Clouds"},
            {"id":8,"season":1,"episode_num":2,"title":"Rain"}
        ]}}"""))
        TitleMetadataCache(folder.root).writeEpisodes(account, "7", rows)
        val reopened = TitleMetadataCache(folder.root).readEpisodes(account, "7")!!
        assertEquals(rows, reopened)
        assertEquals(DemandEpisode("8", "Rain", 1, 2, ""), reopened.first())
        assertTrue(reopened.first().coordinatesTrusted)
        assertEquals(DemandEpisode("7", "Clouds", 2, 1, "", coordinatesTrusted = false), reopened.last())
    }

    @Test
    fun legacyEpisodeCoordinatesRequireFreshProviderData() = runBlocking {
        val rows = OnDemandPayload.episodes(Buffer().writeUtf8(
            """{"episodes":{"1":[{"id":7,"episode_num":1,"title":"Clouds"}]}}""",
        ))
        TitleMetadataCache(folder.root).writeEpisodes(account, "7", rows)
        folder.root.walk().single { it.extension == "episodes" }.writeText(
            """[{"id":"7","name":"Clouds","season":1,"number":1,"extension":""}]""",
        )
        val reopened = TitleMetadataCache(folder.root)
        assertFalse(reopened.readEpisodes(account, "7")!!.single().coordinatesTrusted)
        reopened.writeEpisodes(account, "7", rows)
        assertTrue(reopened.readEpisodes(account, "7")!!.single().coordinatesTrusted)
    }

    @Test
    fun seriesEpisodeRecordsSurviveReopeningAndDistinguishEmptyFromMissing() = runBlocking {
        val episodes = listOf(DemandEpisode("801", "Épisode", 2, 3, "mkv"))
        val cache = TitleMetadataCache(folder.root)
        cache.writeEpisodes(account, "7", episodes)
        cache.writeEpisodes(account, "8", emptyList())
        cache.write(account, Movies, "7", details)
        val reopened = TitleMetadataCache(folder.root)
        assertEquals(episodes, reopened.readEpisodes(account, "7"))
        assertEquals(emptyList<DemandEpisode>(), reopened.readEpisodes(account, "8"))
        assertNull(reopened.readEpisodes(account, "9"))
        assertNull(reopened.read(account, Series, "7"))
        assertNull(reopened.readEpisodes(Account(portal, "other-account", "unrelated"), "7"))
        reopened.clear()
        assertNull(cache.readEpisodes(account, "7"))
        assertNull(cache.readEpisodes(account, "8"))
    }

    @Test
    fun posterStorageIsIndependentAndClearLeavesUnrelatedFilesAlone() = runBlocking {
        val cache = TitleMetadataCache(folder.root)
        val unrelated = folder.newFile("live-groups-v1").apply { writeText("untouched") }
        cache.writePoster(account, Series, "7", byteArrayOf(4))
        assertNull(cache.read(account, Series, "7"))
        cache.write(account, Series, "7", details)
        cache.clear()

        val reopened = TitleMetadataCache(folder.root)
        assertNull(reopened.read(account, Series, "7"))
        assertNull(reopened.readPoster(account, Series, "7"))
        assertEquals("untouched", unrelated.readText())
    }

    @Test
    fun incompleteStagedWriteDoesNotHideCommittedDetails() = runBlocking {
        val cache = TitleMetadataCache(folder.root)
        cache.write(account, Movies, "7", details)
        val record = folder.root.walkTopDown().single { it.extension == "details" }
        val staged = File(record.parentFile, "${record.name}.new").apply { writeText("{") }

        val reopened = TitleMetadataCache(folder.root)
        assertEquals(details, reopened.read(account, Movies, "7"))
        reopened.write(account, Movies, "7", TitleMetadata())
        assertEquals(TitleMetadata(), cache.read(account, Movies, "7"))
        assertFalse(staged.exists())
    }

    @Test
    fun readsBundledRecordsInPlaceAndOverlaysLocalWrites() = runBlocking {
        val source = folder.newFolder("source")
        val writer = TitleMetadataCache(source)
        val rows = listOf(DemandTitle("7", "Movie", "mp4"))
        val episodes = listOf(DemandEpisode("8", "Episode", 1, 1, "mkv"))
        writer.write(account, Movies, "7", details.copy(posterUrl = "expected"))
        writer.writePoster(account, Movies, "7", byteArrayOf(3, 4))
        writer.write(account, Series, "7", TitleMetadata(posterUrl = "expected"))
        writer.writeEpisodes(account, "7", episodes)
        writer.writePage(account, Movies, "fresh", rows)
        writer.writePage(account, Series, "old", rows)
        source.walk().single { it.extension == "page" && it.parentFile?.name == "Series" }.setLastModified(1000L)

        val local = folder.newFolder("local")
        val apk = pack(File(source, "title-metadata-v1"))
        FileInputStream(apk).channel.use { channel ->
            val cache = TitleMetadataCache(local, SeedCatalogue(channel, 6L, apk.length() - 6))
            assertEquals(details, cache.read(account, Movies, "7"))
            assertTrue(cache.complete(account, Movies, "7"))
            assertFalse(cache.complete(account, Series, "7"))
            assertEquals(episodes, cache.readEpisodes(account, "7"))
            assertArrayEquals(byteArrayOf(3, 4), cache.readPoster(account, Movies, "7"))
            assertEquals(rows, cache.page(account, Movies, "fresh"))
            assertNull(cache.page(account, Series, "old"))
            assertNull(cache.read(Account(portal, "other", "unused"), Movies, "7"))
            assertEquals(mapOf("7" to details.copy(description = null)), cache.saved(account, Movies, rows))
            assertTrue(local.list()!!.isEmpty())

            cache.write(account, Movies, "7", TitleMetadata(rating = 2.0))
            cache.writePoster(account, Series, "7", byteArrayOf(1))
            assertTrue(cache.complete(account, Series, "7"))
            assertEquals(2.0, cache.saved(account, Movies, rows)["7"]?.rating)
            cache.clear()
            assertEquals(details, cache.read(account, Movies, "7"))
        }
    }

    @Test fun publicRecordsUseExactNormalizedNamesAndNeverBecomeProviderRecords() = runBlocking {
        val source = folder.newFolder("publicSource")
        val local = folder.newFolder("local")
        val path = "2dbde70bb0d4bcbde489e74873e21ade47069e41a88d2e04c3bd4eff865a7154" // i café (2022)
        fun record(kind: String, suffix: String, data: ByteArray) = File(source, "public/$kind/$path.$suffix").apply {
            parentFile!!.mkdirs()
            writeBytes(data)
        }
        record("Movies", "details", """{"genres":["Drama"],"description":"Bundled synopsis","releaseDate":"2022-01-01",
            "rating":8,"posterUrl":"ignored","id":"10","extension":"wrong"}""".toByteArray())
        record("Movies", "poster", byteArrayOf(1, 2))
        record("Movies", "poster.244", byteArrayOf(3, 4))
        record("Series", "details", """{"genres":["Mystery"]}""".toByteArray())
        record("Series", "episodes", """[{"id":"10","name":"Not authorized","season":1,"number":1,"extension":"mkv"}]""".toByteArray())
        val apk = pack(source)
        FileInputStream(apk).channel.use { channel ->
            val cache = TitleMetadataCache(local, publicCatalogue = SeedCatalogue(channel, 6L, apk.length() - 6))
            val title = DemandTitle("99", "　Ｉ\u0085CAFE\u0301\t  (2022) ", "mp4")
            val other = Account(portal, "other", "fixture")
            assertEquals("i café (2022)", publicTitleKey(title.name))
            val bundled = cache.read(account, Movies, title)!!
            assertEquals(TitleMetadata(listOf("Drama"), "2022-01-01", "Bundled synopsis", 8.0,
                fromPublicCatalogue = true), bundled)
            assertEquals(bundled, cache.read(other, Movies, title.copy(id = "201")))
            assertEquals(listOf("Mystery"), cache.read(other, Series, title)?.genres)
            assertNull(cache.read(other, Movies, title.copy(name = "I Café")))
            assertNull(cache.read(other, Movies, title.copy(name = "I Café (2021)")))
            assertNull(cache.read(other, Movies, title.copy(identityTrusted = false)))
            assertNull(cache.read(account, Movies, title.id))
            assertFalse(cache.complete(account, Movies, title.id))
            assertNull(cache.page(account, Movies, title.id))
            assertNull(cache.readEpisodes(account, title.id))
            assertArrayEquals(byteArrayOf(1, 2), cache.readPublicPoster(Movies, title))
            assertArrayEquals(byteArrayOf(3, 4), cache.publicGridArtwork(Movies, title, 244)?.bytes)
            assertTrue(cache.publicGridArtwork(Movies, title, 244)!!.compact)
            assertArrayEquals(byteArrayOf(1, 2), cache.publicGridArtwork(Movies, title, 245)?.bytes)
            assertNull(cache.gridArtwork(account, Movies, title.id, 244))
            assertEquals(mapOf("99" to bundled.copy(description = null)), cache.saved(account, Movies, listOf(title)))
            assertTrue(local.list()!!.isEmpty())

            val own = TitleMetadata(genres = listOf("Comedy"))
            cache.write(account, Movies, title.id, own)
            cache.writePoster(account, Movies, title.id, byteArrayOf(5, 6))
            assertArrayEquals(byteArrayOf(5, 6), cache.gridArtwork(account, Movies, title.id, 244)?.bytes)
            assertEquals(own, cache.read(account, Movies, title))
            assertEquals(own, cache.saved(account, Movies, listOf(title))[title.id])
            assertEquals(bundled, cache.read(other, Movies, title))

            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                val current = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "viewer", "fixture")
                val session = CoroutineScope(Job())
                try {
                    val library = TitleLibrary(cache, session)
                    val api = XtreamClient()
                    assertEquals(listOf("Mystery"), library.details(api, current, Series, title).genres)
                    assertEquals(0, server.requestCount)
                    server.enqueue(MockResponse().setBody("""{"episodes":{"1":[
                        {"id":37,"episode_num":1,"title":"Current episode","container_extension":"mp4"}]}}"""))
                    val episode = library.episodes(api, current, title.id).single()
                    assertEquals("37", episode.id)
                    assertEquals("mp4", episode.extension)
                    assertEquals("99", server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.queryParameter("series_id"))
                    assertNull(cache.readEpisodes(other, title.id))
                    assertEquals(episode, cache.readEpisodes(current, title.id)?.single())
                } finally {
                    session.cancel()
                }
            }
        }
    }

    private fun pack(root: File): File {
        val files = root.walk().filter { it.isFile }.associateBy { it.relativeTo(root).invariantSeparatorsPath }
        return folder.newFile("fixture.apk").also { apk ->
            DataOutputStream(apk.outputStream()).use { out ->
                out.writeBytes("prefix")
                out.writeBytes("LUM1")
                out.writeInt(files.size)
                var offset = 8L + files.keys.sumOf { 22L + it.length }
                for ((path, file) in files) {
                    out.writeUTF(path)
                    out.writeLong(file.lastModified())
                    out.writeLong(offset)
                    out.writeInt(file.length().toInt())
                    offset += file.length()
                }
                files.values.forEach { out.write(it.readBytes()) }
            }
        }
    }
}
