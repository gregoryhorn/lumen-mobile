package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.xtream.DemandEpisode
import org.junit.Assert.*
import org.junit.Test

class SyncIdentityTest {
    private val data = TitleMetadata(listOf("Drama"), "2020-10-16")
    @Test fun requireKnownSourceAndConsistentYear() {
        assertNull(syncIdentity("Clouds (2019)", data, true))
        assertNull(syncIdentity("Clouds", null, true))
        assertNull(syncIdentity("Clouds", data.copy(genres = emptyList()), true))
        assertNull(syncIdentity("Clouds", data, false))
        val film = requireNotNull(syncIdentity("4K-TOP - Clouds (2020)", data, true))
        assertEquals("Clouds", film.title)
        assertEquals(2020, film.year)
        assertTrue(film.movie)
    }
    @Test fun seriesRequiresEpisodeCoordinates() {
        val episode = DemandEpisode("1", "Pilot", 1, 1, "mp4")
        assertNull(syncIdentity("Example", data, true, episode.copy(number = 0)))
        assertNull(syncIdentity("Example", data, true, episode.copy(coordinatesTrusted = false)))
        val show = requireNotNull(syncIdentity("Example", data, true, episode))
        assertFalse(show.movie)
        assertEquals(1, show.episode)
    }
}
