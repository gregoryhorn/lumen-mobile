package dev.gregory.lumenlive.xtream

import dev.gregory.lumenlive.guide.LiveCategoryEntry
import dev.gregory.lumenlive.ui.DemandBrowseState
import dev.gregory.lumenlive.ui.DemandLoad
import dev.gregory.lumenlive.ui.demandSections
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OnDemandTest {
    @Test fun cachedFutureDateDoesNotExcuseMissingSeriesInfoOrProviderErrors() {
        for (body in listOf("{}", """{"error":"denied"}""", """{"info":[]}""", """{"info":{}}""",
            """{"info":{"error":"denied"}}""", """{"info":{"name":"Film"},"error":"denied"}""")) {
            assertThrows(XtreamFailure::class.java) {
                OnDemandPayload.episodes(Buffer().writeUtf8(body), upcoming = true)
            }
        }
        val valid = """{"info":[],"episodes":{"1":[{"id":7,"episode_num":1}]}}"""
        assertEquals("7", OnDemandPayload.episodes(Buffer().writeUtf8(valid), upcoming = true).single().id)
    }

    @Test fun unreleasedSeriesMayHaveDetailsButNoEpisodeSection() {
        val rows = OnDemandPayload.episodes(Buffer().writeUtf8("""{"info":{"genre":"Drama","releaseDate":"2027-02-08"}}"""), upcoming = true)
        assertEquals(0, rows.size)
    }

    @Test
    fun allStartsWithEligibleGroupsAndDeduplicatesWithinKind() = runBlocking {
        val calls = mutableListOf<String>()
        val browse = DemandBrowseState({ listOf(Group("1", "FR| Films"), Group("2", "UK| Drama"),
            Group("3", "Empty", 0), Group("4", "US| XXX"), Group("5", "FR| XXX")) }, { _, id ->
            calls += id
            listOf(DemandTitle("shared", "First $id"), DemandTitle(id, "Movie $id"))
        }) { emptyList() }
        for (kind in DemandKind.entries) {
            val state = browse[kind]
            state.loadGroups()
            assertEquals("All $kind", state.group?.name)
            state.loadTitles()
            assertEquals(listOf("shared", "2", "4"), state.titles.items.map { it.id })
            state.toggleSection("UK")
            val visible = demandSections(state.groups.items, state.collapsed)
            assertEquals(listOf("all", "4"), visible.filterIsInstance<LiveCategoryEntry.Category>().map { it.group.id })
            state.toggleSection("UK")
            assertEquals(5, demandSections(state.groups.items, state.collapsed).size)
            val all = state.group!!.id
            state.selectGroup("4")
            state.loadTitles()
            assertEquals("First 4", state.titles.items.first().name)
            state.selectGroup(all)
            state.loadTitles()
        }
        assertEquals(listOf("2", "4", "2", "4"), calls)
    }

    @Test
    fun firstPageCanBeBrowsedDuringInterruptedLoadAndRetryKeepsSuccesses() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val state = DemandBrowseState({ listOf(Group("1", "A"), Group("2", "B"), Group("3", "C")) }, { _, id ->
            calls += id
            when {
                id == "1" -> listOf(DemandTitle("1", "First"))
                id == "3" -> emptyList()
                !started.isCompleted -> { started.complete(Unit); awaitCancellation() }
                calls.count { it == "2" } == 2 -> throw XtreamFailure("Unavailable")
                else -> listOf(DemandTitle("2", "Second"))
            }
        }) { emptyList() }[DemandKind.Movies]
        state.loadGroups()
        val load = launch { state.loadTitles() }
        started.await()
        assertEquals("First", state.titles.items.single().name)
        load.cancelAndJoin()
        state.loadTitles()
        assertEquals(true, state.titles.showsRetry)
        assertEquals(listOf("all", "1", "2"), state.groups.items.map { it.id })
        state.retryTitles()
        state.loadTitles()
        assertEquals(listOf("First", "Second"), state.titles.items.map { it.name })
        assertEquals(listOf("1", "2", "2", "3", "2"), calls)
    }

    @Test
    fun moviesKeepProviderOrderAndIgnoreRowsFromAnotherCategory() {
        val result = OnDemandPayload.titles(Buffer().writeUtf8("""[
            {"stream_id":8,"category_id":"4","name":"Film B","container_extension":" .MP4 "},
            {"stream_id":"8","category_id":4,"name":"Duplicate","container_extension":"mkv"},
            {"stream_id":10,"category_id":12,"name":"Other category"},
            {"stream_id":11,"category_id":{},"name":"Invalid category"},
            {"stream_id":12,"name":"Film A","container_extension":"../../mp4"},
            {"series_id":5,"name":"Not a movie"}
        ]"""), DemandKind.Movies, "4")
        assertEquals(listOf(DemandTitle("8", "Film B", "mp4", identityTrusted = false), DemandTitle("12", "Film A")), result)
    }

    @Test
    fun seriesTitlesUseSeriesIdAndHaveNoPlaybackFormat() {
        val result = OnDemandPayload.titles(Buffer().writeUtf8("""[
            {"stream_id":100,"series_id":"21","category_id":4,"name":"Series B","container_extension":"mkv"},
            {"series_id":20,"name":"Series A"},
            {"stream_id":22,"name":"Not a series"}
        ]"""), DemandKind.Series, "4")
        assertEquals(listOf(DemandTitle("21", "Series B"), DemandTitle("20", "Series A")), result)
    }

    @Test
    fun rejectsUnscopedCategoryValuesBeforeMakingARequest() {
        val account = Account(Portal.parse("https://invalid.test"), "fixture-user", "fixture-password")
        for (kind in DemandKind.entries) for (id in listOf("", "0", "-1", "all", "4\n", " 4 ")) {
            val failure = assertThrows(XtreamFailure::class.java) {
                runBlocking { XtreamClient().demandTitles(account, kind, id) }
            }
            assertEquals("Select a valid on-demand category.", failure.userMessage)
        }
    }

    @Test
    fun categoriesKeepProviderOrderWithoutLiveLanguageFiltering() {
        val result = OnDemandPayload.groups(Buffer().writeUtf8("""[
            {"category_id":4,"category_name":"FR| Films"},
            {"category_id":"2","category_name":"UK| Films"},
            {"category_id":"0","category_name":"All"},
            {"category_id":"4","category_name":"Duplicate"}
        ]"""))
        assertEquals(listOf(Group("4", "FR| Films"), Group("2", "UK| Films")), result)
    }

    @Test
    fun ambiguousEpisodeFieldsCannotBeResolvedByFallbackOrLastValue() {
        val rows = OnDemandPayload.episodes(Buffer().writeUtf8("""{"episodes":{"1":[
            {"id":1,"season":"unknown","episode_num":1},
            {"id":2,"season":2,"season":1,"episode_num":2},
            {"id":3,"episode_num":2,"episode_num":3}
        ]}}"""))
        assertEquals(listOf(1, 2, 3), rows.map { it.number })
        assertEquals(emptyList<DemandEpisode>(), rows.filter { it.coordinatesTrusted })
    }

    @Test
    fun keyedEpisodesAreSortedNumericallyAndDeduplicatedById() {
        val result = OnDemandPayload.episodes(Buffer().writeUtf8("""{"seasons":[{"season_number":9}],"episodes":{
            "10":[{"id":400,"episode_num":"01","title":"Later","container_extension":"MKV"}],
            "2":[{"id":"203","episode_num":"3","name":"Third","container_extension":"MP4"},
                 {"id":"202","episode_num":2,"title":"Second"},
                 {"id":201,"episode_num":" 1 ","title":"First"},
                 {"id":"201","episode_num":7,"title":"Repeated"},
                 {"id":999,"episode_num":-1,"title":"Bad number"}],
            "0":[{"id":12,"episode_num":1,"title":"Special"}]
        }}"""))
        assertEquals(listOf(
            DemandEpisode("12", "Special", 0, 1, ""),
            DemandEpisode("201", "First", 2, 1, "", coordinatesTrusted = false),
            DemandEpisode("202", "Second", 2, 2, ""),
            DemandEpisode("203", "Third", 2, 3, "mp4"),
            DemandEpisode("400", "Later", 10, 1, "mkv"),
        ), result)
    }

    @Test
    fun arrayEpisodesUseExplicitSeasonNumbersRatherThanInventingThem() {
        val result = OnDemandPayload.episodes(Buffer().writeUtf8("""{"episodes":[
            {"id":19,"season":"3","episode_num":1,"title":"Explicit","container_extension":".ts"},
            [{"id":12,"season":1,"episode_num":"2","title":"Nested"}],
            {"id":14,"episode_num":2,"title":"Unknown season"},
            {"id":13,"season":1.5,"episode_num":1,"title":"Non-integer season"}
        ]}"""))
        assertEquals(listOf(DemandEpisode("12", "Nested", 1, 2, ""), DemandEpisode("19", "Explicit", 3, 1, "ts")), result)
    }

    @Test
    fun sparseSeasonBucketsUseRowMetadataRatherThanPhpArrayKeys() {
        val result = OnDemandPayload.episodes(Buffer().writeUtf8("""{"episodes":{"2":{
            "3000000091":{"id":"31","episode_num":3,"title":"Third","container_extension":"mkv"},
            "4":{"id":"30","episode_num":1,"title":"First"},
            "8":{"id":"30","episode_num":8,"title":"Duplicate"},
            "42":{"title":"Missing playback ID","episode_num":2}
        },"1":[]}}"""))
        assertEquals(listOf(DemandEpisode("30", "First", 2, 1, "", coordinatesTrusted = false), DemandEpisode("31", "Third", 2, 3, "mkv")), result)
    }

    @Test
    fun keepsPlayableNamedEpisodesWithNoEpisodeNumberWithoutInventingOne() {
        val result = OnDemandPayload.episodes(Buffer().writeUtf8("""{"episodes":{"2":[
            {"id":40,"title":"Bonus"},
            {"id":41,"episode_num":null,"title":"Interview"},
            {"id":42,"episode_num":1,"title":"First"},
            {"id":43,"episode_num":-1,"title":"Invalid number"}
        ]}}"""))
        assertEquals(listOf(
            DemandEpisode("42", "First", 2, 1, ""),
            DemandEpisode("40", "Bonus", 2, 0, ""),
            DemandEpisode("41", "Interview", 2, 0, ""),
        ), result)
    }

    @Test
    fun seriesRetryKeepsTheSelectionAndReportsOnlyFixedFailureStages() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}/edge", true), "fixture-user", "fixture-password")
            val client = XtreamClient()
            val title = DemandTitle("series/with + spaces", "Fixture series")
            val diagnostics = mutableListOf<SeriesMetadataFailure>()
            val state = DemandBrowseState({ emptyList() }, { _, _ -> emptyList() }) { seriesId ->
                client.demandEpisodes(account, seriesId, diagnostics::add)
            }[DemandKind.Series]
            server.enqueue(MockResponse().setResponseCode(503).setBody("fixture-status-body"))
            server.enqueue(MockResponse().setHeader("Content-Length", 8 * 1024 * 1024 + 1))
            server.enqueue(MockResponse().setBody("""{"episodes":"synthetic-invalid-shape"}"""))
            server.enqueue(MockResponse().setBody("""{"episodes":{"1":{"7":{"id":"12","episode_num":2,"title":"Second"}}}}"""))

            state.openSeries(title)
            assertEquals(0, server.requestCount)
            for (message in listOf("The portal returned HTTP 503.", "The portal response is too large.", "The portal returned an invalid response.")) {
                runBlocking { state.loadEpisodes() }
                assertEquals(title, state.series)
                assertEquals(message, (state.episodes as DemandLoad.Failed).message)
                state.retryEpisodes()
            }
            runBlocking { state.loadEpisodes() }
            assertEquals(listOf(DemandEpisode("12", "Second", 1, 2, "")), state.episodes.items)
            assertEquals(listOf(
                SeriesMetadataFailure.REQUEST_REJECTED,
                SeriesMetadataFailure.BEFORE_DECODE,
                SeriesMetadataFailure.DURING_DECODE,
            ), diagnostics)
            assertEquals(4, server.requestCount)
            repeat(4) {
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl)
                assertEquals("/edge/player_api.php", request.encodedPath)
                assertEquals("get_series_info", request.queryParameter("action"))
                assertEquals(title.id, request.queryParameter("series_id"))
                assertEquals(setOf("username", "password", "action", "series_id"), request.queryParameterNames)
            }
        }
    }

    @Test
    fun emptyTitlesAndEpisodesAreNotInvalidResponses() {
        assertEquals(emptyList<DemandTitle>(), OnDemandPayload.titles(Buffer().writeUtf8("[]"), DemandKind.Movies, "4"))
        for (body in listOf("""{"episodes":[]}""", """{"episodes":{"1":[],"2":{}}}""")) {
            assertEquals(emptyList<DemandEpisode>(), OnDemandPayload.episodes(Buffer().writeUtf8(body)))
        }
    }

    @Test
    fun capsTitleRowsAndEpisodeItemsEvenWhenEntriesAreTiny() {
        val titles = Buffer().writeUtf8("[").writeUtf8("0,".repeat(30_000)).writeUtf8("0]")
        val titleFailure = assertThrows(XtreamFailure::class.java) {
            OnDemandPayload.titles(titles, DemandKind.Movies, "4")
        }
        assertEquals("This category has too many titles to display.", titleFailure.userMessage)

        val episodes = Buffer().writeUtf8("""{"episodes":[""").writeUtf8("[],".repeat(10_000)).writeUtf8("[]]}")
        val episodeFailure = assertThrows(XtreamFailure::class.java) { OnDemandPayload.episodes(episodes) }
        assertEquals("This series has too many episodes to display.", episodeFailure.userMessage)
    }

    @Test
    fun unsafeEpisodePayloadsFailWithoutExposingProviderData() {
        val deep = "[".repeat(40) + "0" + "]".repeat(40)
        for (body in listOf(
            """{"info":{"name":"secret-canary"}}""",
            """{"episodes":"secret-canary"}""",
            """{"episodes":[{"id":1,"title":"secret-canary"}]}""",
            """{"episodes":{"1":{"7":{"episode_num":1,"title":"secret-canary"}}}}""",
            """{"episodes":[]}"secret-canary"""",
            """{"episodes":[],"secret-canary":$deep}""",
            """{"episodes":[{"title":"secret-canary"""",
        )) {
            val failure = assertThrows(XtreamFailure::class.java) {
                OnDemandPayload.episodes(Buffer().writeUtf8(body))
            }
            assertEquals("The portal returned an invalid response.", failure.userMessage)
        }
    }
}
