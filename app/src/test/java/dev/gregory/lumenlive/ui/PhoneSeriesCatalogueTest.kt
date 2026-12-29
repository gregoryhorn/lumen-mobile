package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.xtream.BrowseLanguages
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.DemandTitle
import dev.gregory.lumenlive.xtream.Group
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneSeriesCatalogueTest {
    @Test fun fifaPlusIsOmittedFromPhoneSeriesOnly() = runBlocking {
        val requests = mutableListOf<String>()
        fun browse(phone: Boolean) = DemandBrowseState(
            loadGroups = { listOf(Group("1", "EN | FIFA+ Series"), Group("2", "EN | Drama")) },
            loadTitles = { _, id ->
                requests += id
                when (id) {
                    "1" -> listOf(DemandTitle("a", "Tournament Archive"))
                    else -> listOf(DemandTitle("b", "FIFA+ - Draw"), DemandTitle("c", "The World Cup"))
                }
            },
            loadEpisodes = { emptyList() },
            languages = BrowseLanguages(),
            hideFifaPlusSeries = phone,
        )
        val phone = browse(true)
        val series = phone[DemandKind.Series]
        series.loadGroups()
        assertEquals(listOf(ALL_DEMAND, "2"), series.groups.items.map { it.id })
        series.loadTitles()
        assertEquals(listOf("c"), series.titles.items.map { it.id })
        assertEquals(listOf("2"), requests)
        for (unchanged in listOf(phone[DemandKind.Movies], browse(false)[DemandKind.Series])) {
            unchanged.loadGroups()
            unchanged.loadTitles()
            assertEquals(listOf("a", "b", "c"), unchanged.titles.items.map { it.id })
        }
    }
}
