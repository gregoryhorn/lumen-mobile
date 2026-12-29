package dev.gregory.lumenlive.trakt

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackApiTest {
    private val film = SyncTitle("Clouds", 2020, ordinary = true)
    private val row = """{"type":"movie","movie":{"title":"Clouds","year":2020,"ids":{"trakt":42}}}"""

    @Test fun onlyUniqueExactMatchesCanWrite() = runBlocking {
        val api = PlaybackSync({ true }) { _, _ -> "[$row,${row.replace("42", "43")}]" }
        assertNull(api.match(film))
        assertNull(api.match(film.copy(year = 2019)))
        assertNull(api.match(film.copy(title = "Cloud")))
        val unknown = PlaybackSync({ true }) { _, _ -> "[${row.replace("42", "0")}]" }
        assertNull(unknown.match(film))
    }

    @Test fun disabledAndIncompleteSelectionsNeverSearch() = runBlocking {
        var enabled = false
        val api = PlaybackSync({ enabled }) { _, _ -> error("Unexpected request") }
        assertNull(api.match(film))
        enabled = true
        assertNull(api.match(film.copy(year = null)))
        assertNull(api.match(film.copy(season = 1)))
        assertNull(api.match(film.copy(ordinary = false)))
    }

    private fun fullPage(kind: String, page: Int) = (1..100).joinToString(prefix = "[", postfix = "]") {
        """{"$kind":{"ids":{"trakt":${page * 100 + it}}},"progress":50}"""
    }

    @Test fun resumesEpisodeOnSecondPage() = runBlocking {
        val paths = mutableListOf<String>()
        val api = PlaybackSync({ true }) { path, _ ->
            paths += path
            if (paths.size == 1) fullPage("episode", 1)
            else """[{"episode":{"ids":{"trakt":42}},"progress":75}]"""
        }
        assertEquals(75.0, api.progress(MatchedItem("episode", 42)))
        assertEquals(listOf("sync/playback/episodes?page=1&limit=100", "sync/playback/episodes?page=2&limit=100"), paths)
    }

    @Test fun onlyCompleteHistoryConfirmsMissingMovie() = runBlocking {
        val movie = MatchedItem("movie", 42)
        for (last in listOf("[]", null, "[{}]")) {
            var calls = 0
            val api = PlaybackSync({ true }) { _, _ -> if (++calls == 1) fullPage("movie", 1) else last }
            val result = runCatching { api.progress(movie) }
            assertEquals(2, calls)
            if (last == "[]") assertNull(result.getOrThrow()) else assertTrue(result.isFailure)
        }
    }

    @Test fun fullPagesAtLookupLimitDoNotConfirmAbsence() = runBlocking {
        var calls = 0
        val api = PlaybackSync({ true }) { _, _ -> if (++calls <= 10) fullPage("movie", calls) else "[]" }
        assertTrue(runCatching { api.progress(MatchedItem("movie", 42)) }.isFailure)
        assertEquals(10, calls)
    }

    @Test fun unavailableProgressIsNotAnEmptyHistory() = runBlocking {
        val item = MatchedItem("movie", 42)
        val unavailable = PlaybackSync({ true }) { _, _ -> null }
        assertTrue(runCatching { unavailable.progress(item) }.isFailure)
        val empty = PlaybackSync({ true }) { _, _ -> "[]" }
        assertNull(empty.progress(item))
    }

    @Test fun movieProgressAndScrobbleUseOnlyMatchedId() = runBlocking {
        var enabled = true
        val writes = mutableListOf<String>()
        val api = PlaybackSync({ enabled }) { path, body ->
            when {
                path.startsWith("search/movie?") -> "[$row]"
                path.startsWith("sync/playback/movies?") -> """[{"movie":{"ids":{"trakt":8}},"progress":87},{"movie":{"ids":{"trakt":42}},"progress":31.5}]"""
                else -> {
                    val payload = requireNotNull(body)
                    assertEquals(setOf("movie", "progress"), payload.keys().asSequence().toSet())
                    assertEquals(42, payload.getJSONObject("movie").getJSONObject("ids").getInt("trakt"))
                    writes += "$path:${payload.getDouble("progress")}"
                    "{}"
                }
            }
        }
        val item = requireNotNull(api.match(film))
        assertEquals(31.5, api.progress(item)!!, 0.0)
        api.pause(item, 45.5)
        api.finish(item)
        enabled = false
        api.pause(item, 70.0)
        assertEquals(listOf("scrobble/pause:45.5", "scrobble/stop:100.0"), writes)
    }

    @Test fun episodeUsesEpisodeNotSeriesId() = runBlocking {
        val api = PlaybackSync({ true }) { path, body ->
            when {
                path.startsWith("search/show?") -> "[${row.replace("movie", "show")}]"
                path.startsWith("shows/42/seasons/2/episodes/") -> """{"season":2,"number":3,"ids":{"trakt":99}}"""
                path == "scrobble/stop" -> {
                    assertEquals(99, body!!.getJSONObject("episode").getJSONObject("ids").getInt("trakt"))
                    "{}"
                }
                else -> error("Unexpected request")
            }
        }
        assertNull(api.match(film.copy(season = 2, episode = 4)))
        api.finish(requireNotNull(api.match(film.copy(season = 2, episode = 3))))
    }
}
