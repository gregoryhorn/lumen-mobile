package dev.gregory.lumenlive.mobile

import androidx.compose.runtime.saveable.SaverScope
import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.ui.DemandBrowseState
import dev.gregory.lumenlive.ui.DemandLoad
import dev.gregory.lumenlive.ui.TitleFilters
import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.BrowseLanguages
import dev.gregory.lumenlive.xtream.DemandEpisode
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.DemandTitle
import dev.gregory.lumenlive.xtream.Portal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PhoneDemandStateTest {
    private val title = DemandTitle("42", "The Voyage")

    @Test fun restoreAllTagChoices() {
        val filters = TitleFilters(setOf("Comedy", "Drama"), setOf(2021, 2023), newest = true, highlyRated = true)
        val saved = with(phoneDemandFilterSaver) { SaverScope { true }.save(filters) }
        assertEquals(filters, phoneDemandFilterSaver.restore(requireNotNull(saved)))
    }

    @Test fun waitForLaterPagesButStopOnFailureOrRemoval() {
        val page = listOf(DemandTitle("12", "The Voyage"))
        assertEquals(TitleRestore.Pending, restoreTitle("42", DemandLoad.Waiting()))
        assertEquals(TitleRestore.Pending, restoreTitle("42", DemandLoad.Partial(page)))
        assertEquals(TitleRestore.Found(title), restoreTitle("42", DemandLoad.Partial(page + title)))
        assertEquals(TitleRestore.Unavailable, restoreTitle("42", DemandLoad.Ready(page)))
        assertEquals(TitleRestore.Unavailable, restoreTitle("42", DemandLoad.Partial(page, failed = true)))
        assertEquals(TitleRestore.Unavailable, restoreTitle("42", DemandLoad.Failed(null)))
        assertNull(restoreTitle(null, DemandLoad.Ready(page)))
    }

    @Test fun dismissOnlyAfterACompleteCatalogueConfirmsRemoval() {
        val ready = DemandLoad.Ready(listOf(title))
        val failed = DemandLoad.Failed(null)
        val partial = DemandLoad.Partial(emptyList<DemandTitle>(), failed = true)
        assertEquals(TitleRestore.Pending, restorePhoneTitle("99", failed, failed))
        assertEquals(TitleRestore.Pending, restorePhoneTitle("99", ready, partial))
        assertEquals(TitleRestore.Found(title), restorePhoneTitle(title.id, ready, partial))
        assertEquals(TitleRestore.Unavailable, restorePhoneTitle("99", ready, ready))
    }

    @Test fun reopenSeriesDetailsFromTheSessionWithoutResolvingTheShelfAgain() = runBlocking {
        val episode = DemandEpisode("56", "After the storm", 2, 4, "mp4")
        val browse = DemandBrowseState(
            { error("No category load expected") },
            { _, _ -> error("No title load expected") },
            { listOf(episode) },
        )
        val account = Account(Portal.parse("https://example.invalid"), "fixture", "fixture")
        val session = PhoneDemandSession(account, BrowseLanguages(), browse)
        val shelf = "shelf:Watchlist"
        session.open(DemandKind.Series, shelf, title, null)
        val original = requireNotNull(session.opened(DemandKind.Series, shelf, title.id))
        original.info = TitleMetadata(description = "A new voyage")
        browse[DemandKind.Series].loadEpisodes()

        val returned = requireNotNull(session.opened(DemandKind.Series, shelf, title.id))
        assertSame(original, returned)
        assertEquals("A new voyage", returned.info?.description)
        assertEquals(listOf(episode), browse[DemandKind.Series].episodes.items)
        assertNull(session.opened(DemandKind.Movies, shelf, title.id))
        assertNull(session.opened(DemandKind.Series, "other", title.id))
        session.close()
        assertNull(session.opened(DemandKind.Series, shelf, title.id))
    }
}