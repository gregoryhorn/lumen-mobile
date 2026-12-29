package dev.gregory.lumenlive.trakt

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DiscoveryTest {
    private val today = LocalDate.parse("2026-10-03")

    @Test fun seriesProgressUsesEpisodes() {
        val feed = Feed.Progress
        assertEquals("sync/playback/episodes?page=2&limit=30&extended=full", feed.path(true, 2))
        val row = feed.parse(JSONArray("""[{"show":{"title":"Clouds"},"episode":{"season":1,"number":3},"progress":41.8}]"""), true, today).single()
        assertEquals("Clouds", row.title)
        assertTrue(row.detail.contains("S1 E3"))
        assertTrue(row.detail.contains("42%"))
    }

    @Test fun smartListsUseReleaseDateRuntimeAndRating() {
        val rows = JSONArray("""[
            {"movie":{"title":"Rain","released":"2025-01-01","runtime":99,"rating":7.2}},
            {"movie":{"title":"Snow","released":"2026-10-03","runtime":85,"rating":6.8}},
            {"movie":{"title":"Fog","released":"2026-10-04","runtime":80,"rating":9.2}},
            {"movie":{"title":"Sun","released":"2024-02-03","runtime":124,"rating":8.1}}]""")
        assertEquals(listOf("Snow", "Rain"), Feed.Short.parse(rows, false, today).map { it.title })
        assertEquals(listOf("Sun", "Rain", "Snow"), Feed.Rated.parse(rows, false, today).map { it.title })
        assertEquals("sync/watchlist/shows/added/desc?page=1&limit=100&extended=full", Feed.Rated.path(true, 1))
    }

    @Test fun directRecommendationsAndNestedLists() {
        val direct = JSONArray("""[{"title":"Wind","year":2026,"overview":"A day at sea"}]""")
        assertEquals("A day at sea", Feed.Picks.parse(direct, true, today).single().overview)
        val rows = JSONArray("""[{}, {"movie":{"title":"Rain"},"watchers":23,"watched_at":"2026-03-02T10:00:00Z"}]""")
        assertEquals("23 watching", Feed.Trending.parse(rows, false, today).single().detail)
        assertEquals("2026-03-02 UTC", Feed.History.parse(rows, false, today).single().detail)
        assertEquals("Rain", Feed.Watchlist.parse(rows, false, today).single().title)
        assertEquals("sync/history/movies?page=3&limit=30&extended=full", Feed.History.path(false, 3))
    }

    @Test fun calendarExcludesPastAndWeekBoundary() {
        val rows = JSONArray(listOf("02", "03", "09", "10").map {
            org.json.JSONObject("""{"first_aired":"2026-10-${it}T00:00:00Z","show":{"title":"Wind"},"episode":{"season":2,"number":1}}""")
        })
        assertEquals(2, upcoming(rows, java.time.Instant.parse("2026-10-03T00:00:00Z")).size)
    }

    @Test fun renewOnceOn401Only() {
        var renewals = 0
        val result = withRenewal(false, { renewals++ }) {
            if (renewals == 0) throw Failure("", 401)
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(1, renewals)
        assertThrows(Failure::class.java) {
            withRenewal(true, { renewals++ }) { throw Failure("", 401) }
        }
        assertThrows(Failure::class.java) {
            withRenewal(false, { renewals++ }) { throw Failure("", 429) }
        }
        assertEquals(2, renewals)
    }
}
