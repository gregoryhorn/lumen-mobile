package dev.gregory.lumenlive.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayTitleTest {
    @Test fun onlyStripEpisodePrefixWhenCoordinatesMatch() {
        val raw = "Example Series - S01E02 - The Beginning"
        val episode = dev.gregory.lumenlive.xtream.DemandEpisode("1", raw, 1, 2, "mp4")
        assertEquals("The Beginning", displayEpisodeTitle(episode))
        assertEquals(raw, displayEpisodeTitle(episode.copy(number = 3)))
        assertEquals(raw, displayEpisodeTitle(episode.copy(coordinatesTrusted = false)))
    }
    @Test fun searchCannotBringExcludedRowsBack() = kotlinx.coroutines.runBlocking {
        val rows = listOf("EN - Arrival", "4K-DE - Arrival", "IL- Arrival", "AL - Arrival", "AR - Arrival", "Arrival שלום", "Arrival العربية", "4K-AR - Arrival")
            .mapIndexed { i, name -> dev.gregory.lumenlive.xtream.DemandTitle(i.toString(), name) }
        val standard = dev.gregory.lumenlive.xtream.BrowseLanguages()
        assertEquals(listOf(rows.first()), matchingDemandTitles(rows, "arrival", standard))
        assertEquals(5, matchingDemandTitles(rows, "Arrival", standard.copy(other = true)).size)
        assertEquals(4, matchingDemandTitles(rows, "Arrival", standard.copy(arabic = true)).size)
        assertEquals(rows, matchingDemandTitles(rows, "Arrival", standard.copy(other = true, arabic = true)))
    }
    @Test fun multipleTags() {
        val names = listOf("Drama", "Comédie", "Action", "Comedy")
        val titles = names.indices.map { dev.gregory.lumenlive.xtream.DemandTitle(it.toString(), "Film $it") }
        val saved = names.indices.associate { it.toString() to dev.gregory.lumenlive.metadata.TitleMetadata(
            listOf(names[it]), (2020 + it).toString()) }
        val filter = TitleFilters(setOf("Comedy", "Action"), setOf(2020, 2021, 2022))
        assertEquals(titles.slice(1..2), filter.apply(titles, saved))
        assertEquals(setOf("Comedy"), filter.genres.toggle("Action"))
        assertEquals(emptySet<Int>(), filter.years.toggle(null))
    }
    @Test fun commonGenreLabels() {
        assertEquals(listOf("Comedy"), filterGenres("Comédie"))
        assertEquals(listOf("Action", "Adventure"), filterGenres("حركة ومغامرة"))
        assertEquals(listOf("Drama"), filterGenres("דרמה"))
        assertEquals(listOf("Science Fiction", "Fantasy"), filterGenres("Sci-Fi & Fantasy"))
    }
    @Test fun providerLabels() {
        assertEquals("NETFLIX SERIES 4K DV", categoryLabel("NETFLIX  SERIES ⁴ᴷ ³⁸⁴⁰ᴾ ᴰᵒˡᵇʸ ⱽᶦˢᶦᵒⁿ"))
        assertEquals("House of the Dragon (2022)", displayTitle("4K-OSN+ - House of the Dragon (2022) (US)").label)
        assertEquals("Past Lives", displayTitle("4K-OSN+ - Past Lives (2023)").title)
        assertEquals("2025", displayTitle("4K-D+  -Pita Hall (2025)").year)
        assertEquals("Film", displayTitle("EN | Film").title)
    }
    @Test fun preserveTitleAndSensitiveMarkers() {
        for (title in listOf("1917", "It", "Up", "Spider-Man: Homecoming", "WALL-E", "XXX - Title", "M - A City", "2001: A Space Odyssey", "(500) Days of Summer")) {
            assertEquals(title, displayTitle(title).label)
        }
    }
}
