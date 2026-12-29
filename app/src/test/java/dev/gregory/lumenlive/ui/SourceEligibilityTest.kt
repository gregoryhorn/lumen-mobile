package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.xtream.DemandTitle
import dev.gregory.lumenlive.xtream.Group
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceEligibilityTest {
    @Test fun conflictsBlockAllAndNamedGroupsButKeepFirstPlaybackRow() = runBlocking {
        val pages = mutableMapOf(
            "1" to listOf(DemandTitle("7", "Clouds (2020)"), DemandTitle("8", "River"), DemandTitle("9", "EN - Lake (2020)")),
            "2" to listOf(DemandTitle("7", "Rain (2020)"), DemandTitle("8", "River (2020)"), DemandTitle("9", "lake [2020]")),
            "3" to listOf(DemandTitle("8", "River (2021)"), DemandTitle("10", "Coast", identityTrusted = false)),
        )
        val browser = DemandDestinationState(
            { listOf(Group(ALL_DEMAND, "All Movies"), Group("1", "Drama"), Group("2", "Family"), Group("3", "Comedy")) },
            { null }, { pages.getValue(it) }, { _, _ -> }, { emptyList() })
        browser.loadGroups()
        browser.loadTitles()
        assertEquals(pages.getValue("1").map { it.name } + "Coast", browser.titles.items.map { it.name })
        for (group in listOf(ALL_DEMAND, "1", "2")) {
            browser.selectGroup(group)
            browser.loadTitles()
            assertFalse(browser.syncSourceAllowed("7"))
            assertFalse(browser.syncSourceAllowed("8"))
            assertTrue(browser.syncSourceAllowed("9"))
            assertFalse(browser.syncSourceAllowed("10"))
        }
        pages["1"] = listOf(DemandTitle("9", "Forest (2020)"))
        browser.selectGroup("1")
        browser.loadTitles()
        browser.selectGroup(ALL_DEMAND)
        assertFalse(browser.syncSourceAllowed("9"))
    }

    @Test fun namedGroupRequiresFinishedClassification() = runBlocking {
        val browser = DemandDestinationState(
            { listOf(Group(ALL_DEMAND, "All Movies"), Group("1", "Drama"), Group("2", "Family")) },
            { null }, { listOf(DemandTitle("7", "Clouds (2020)")) }, { _, _ -> }, { emptyList() })
        browser.loadGroups()
        browser.selectGroup("1")
        browser.loadTitles()
        assertFalse(browser.syncSourceAllowed("7"))
        browser.selectGroup(ALL_DEMAND)
        browser.loadTitles()
        browser.selectGroup("1")
        assertTrue(browser.syncSourceAllowed("7"))
        assertFalse(browser.syncSourceAllowed("8"))
    }
}
