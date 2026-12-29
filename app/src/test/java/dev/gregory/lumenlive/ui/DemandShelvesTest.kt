package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.trakt.Shelf
import dev.gregory.lumenlive.trakt.ShelfItem
import dev.gregory.lumenlive.xtream.DemandTitle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DemandShelvesTest {
    @Test fun legacyBrowseDoesNotGrantSyncOrOverrideConflicts() = runBlocking {
        val row = DemandTitle("1", "Rain (2025)", identityTrusted = false, legacyPage = true)
        val browser = DemandBrowseState(
            { listOf(dev.gregory.lumenlive.xtream.Group("1", "Fixture One"), dev.gregory.lumenlive.xtream.Group("2", "Fixture Two")) },
            { _, group -> if (group == "1") listOf(row, row.copy(id = "2")) else listOf(row.copy(id = "2", name = "Rain (1990)")) },
            { emptyList() },
        )[dev.gregory.lumenlive.xtream.DemandKind.Movies]
        browser.loadGroups()
        browser.loadTitles()
        val grid = matchShelf(listOf(ShelfItem("Rain", 2025)), browser.titles.items, browser::shelfCandidate) { emptyMap() }
        assertEquals(listOf("1"), grid.titles.items.map { it.id })
        assertFalse(browser.syncSourceAllowed("1"))
    }

    @Test fun firstScreenStopsBeforeNextCategoryUntilRequested() = runBlocking {
        val calls = mutableListOf<String>()
        val state = DemandBrowseState(
            { listOf(dev.gregory.lumenlive.xtream.Group("1", "Fixture One"), dev.gregory.lumenlive.xtream.Group("2", "Fixture Two")) },
            { _, group -> calls.add(group); (1..15).map { DemandTitle("$group$it", "Sample $group $it") } },
            { emptyList() },
        )[dev.gregory.lumenlive.xtream.DemandKind.Series]
        state.loadGroups()
        state.loadTitles(15)
        assertEquals(listOf("1"), calls)
        assertEquals(15, state.titles.items.size)
        assertTrue(state.titles is DemandLoad.Partial)
        state.loadTitles(30)
        assertEquals(listOf("1", "2"), calls)
        assertEquals(30, state.titles.items.size)
        assertTrue(state.titles is DemandLoad.Ready)
    }

    @Test fun categoriesBelongToTheirLibrary() {
        assertEquals(listOf(Shelf.Continue, Shelf.Watchlist, Shelf.Trending, Shelf.Recommended,
            Shelf.Popular, Shelf.Released, Shelf.History), shelfGroups(false).values.toList())
        assertEquals(listOf(Shelf.Continue, Shelf.Next, Shelf.Watchlist, Shelf.Calendar,
            Shelf.Trending, Shelf.Recommended, Shelf.History), shelfGroups(true).values.toList())
    }

    @Test fun onlyMatchedProviderRowsInFeedOrderWithFirstEpisodeAndNoDuplicate() = runBlocking {
        val library = listOf(DemandTitle("1", "EN | Arrival (2016)"), DemandTitle("2", "Dune (1984)"),
            DemandTitle("3", "Dune"), DemandTitle("4", "Alien (1979)"), DemandTitle("5", "Other"))
        val feed = listOf(ShelfItem("Dune", 2021, "25% played"), ShelfItem("Arrival", 2016),
            ShelfItem("Alien", 1979), ShelfItem("Dune", 2021, "Older"), ShelfItem("Missing", 2000))
        val grid = matchShelf(feed, library, { it.id != "4" }) {
            assertEquals(listOf("3"), it.map { row -> row.id })
            mapOf("3" to 2021)
        }
        assertEquals(listOf("3", "1"), grid.titles.items.map { it.id })
        assertEquals("25% played", grid.notes["3"]?.note)
    }
}
