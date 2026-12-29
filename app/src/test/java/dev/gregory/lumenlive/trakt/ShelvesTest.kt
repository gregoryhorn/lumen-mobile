package dev.gregory.lumenlive.trakt

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class ShelvesTest {
    private val now = ZonedDateTime.parse("2026-10-03T12:00:00+04:00")
    private val media = """{"title":"Rain","year":2025,"ids":{"trakt":9}}"""
    private val episode = """{"season":2,"number":4}"""

    @Test fun pausedEpisodesRequireSafeIdentitiesAndRealProgress() = runBlocking {
        val row = """{"show":$media,"episode":$episode,"progress":41.8}"""
        val items = loadShelf(Shelf.Continue, true, now) {
            assertEquals("sync/playback/episodes?page=1&limit=100", it)
            listOf(row, row.replace("Rain", "a/b"), row.replace("Rain", "Unknown"), row.replace("2025", "null"),
                row.replace("2,", "0,"), row.replace("41.8", "100"), row.replace("41.8", "null")).toString()
        }
        assertEquals(listOf(ShelfItem("Rain", 2025, "42% played", 2, 4)), items)
    }
    @Test fun listCarriesPosterAndMetadataWithoutPerTitleLookups() = runBlocking {
        var requests = 0
        val item = loadShelf(Shelf.Trending, false, now) {
            requests++
            """[{"movie":{"title":"Rain","year":2025,"ids":{"trakt":9},"images":{"poster":["media.trakt.tv/movies/9/medium/poster.webp"]},"released":"2025-01-03","rating":7.1,"genres":["drama"]}}]"""
        }.single()
        assertEquals(1, requests)
        val details = requireNotNull(item.details)
        assertEquals("https://media.trakt.tv/movies/9/medium/poster.webp", details.posterUrl)
        assertEquals("2025-01-03", details.releaseDate)
        assertEquals(7.1, details.rating)
        assertEquals(listOf("drama"), details.genres)
    }

    @Test fun weeklyRankingPagesAndDeduplicates() = runBlocking {
        var page = 0
        val row = """{"movie":$media}"""
        val items = loadShelf(Shelf.Popular, false, now) {
            assertEquals("movies/watched/weekly?page=${++page}&limit=100", it)
            if (page == 1) List(100) { row }.toString() else "[$row]".replace("Rain", "Clouds")
        }
        assertEquals(listOf("Rain", "Clouds"), items.map { it.title })
    }

    @Test fun releasesNewestFirstWithoutFutureDates() = runBlocking {
        val items = loadShelf(Shelf.Released, false, now) { path ->
            assertEquals("calendars/all/movies/2026-09-04/30", path)
            listOf("01", "04", "03").map {
                """{"released":"2026-10-$it","movie":${media.replace("Rain", "Rain $it")}}"""
            }.toString()
        }
        assertEquals(listOf("2026-10-03", "2026-10-01"), items.map { it.note })
    }

    @Test fun calendarUsesLocalMidnightAndSevenDates() = runBlocking {
        val items = loadShelf(Shelf.Calendar, true, now) { path ->
            assertEquals("calendars/my/shows/2026-10-02/9", path)
            listOf("02T19:59", "02T20:00", "09T20:00").mapIndexed { index, it ->
                """{"first_aired":"2026-10-${it}:00Z","show":$media,"episode":${episode.replace("4", (index + 3).toString())}}"""
            }.toString()
        }
        assertEquals(listOf(ShelfItem("Rain", 2025, "2026-10-03", 2, 4)), items)
    }

    @Test fun nextUsesOnlyAiredProgressAndPositiveShowIds() = runBlocking {
        val items = loadShelf(Shelf.Next, true, now) { path ->
            when (path) {
                "sync/watched/shows?extended=noseasons" -> listOf(9, 10, 11, -1).map {
                    """{"show":${media.replace(":9", ":$it")}}"""
                }.toString()
                else -> {
                    assertTrue(path.endsWith("/progress/watched?extended=full&specials=false&count_specials=false"))
                    val day = when (path.split('/')[1]) {
                        "9" -> "02"
                        "10" -> "04"
                        "11" -> return@loadShelf """{"next_episode":null}"""
                        else -> error(path)
                    }
                    """{"next_episode":{"season":2,"number":${if (day == "02") 4 else 5},"first_aired":"2026-10-${day}T12:00:00Z"}}"""
                }
            }
        }
        assertEquals(listOf(ShelfItem("Rain", 2025, season = 2, episode = 4)), items)
    }
}
