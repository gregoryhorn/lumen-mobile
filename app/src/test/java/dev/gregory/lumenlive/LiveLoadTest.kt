package dev.gregory.lumenlive

import org.junit.Assert.*
import org.junit.Test

class LiveLoadTest {
    @Test fun retryReopensMissingCatalogButBypassesCacheForListedCategory() {
        assertEquals(LiveRetry.Restore, liveRetry(false, false, false))
        assertEquals(LiveRetry.Catalog, liveRetry(true, false, false))
        assertEquals(LiveRetry.Catalog, liveRetry(true, true, false))
        assertEquals(LiveRetry.Category, liveRetry(true, true, true))
    }

    @Test fun loadingReplacesZeroAndStaleErrors() {
        val status = liveStatus(0, true, "Previous failure", false, false, false)
        assertEquals("LOADING", status.heading)
        assertEquals("Loading channels…", status.message)
        assertFalse(status.retry)
    }

    @Test fun emptyCatalogCanBeRetried() {
        val status = liveStatus(0, false, null, false, false, false)
        assertTrue(status.retry)
        assertTrue(status.message!!.contains("categories"))
    }

    @Test fun failedCategoryOffersRetryEvenWithFilters() {
        val status = liveStatus(0, false, "Could not load News.", true, true, true)
        assertEquals("Could not load News.", status.message)
        assertTrue(status.retry)
    }

    @Test fun filteredEmptinessIsNotARequestFailure() {
        val status = liveStatus(0, false, null, true, false, true)
        assertFalse(status.retry)
        assertTrue(status.message!!.contains("search"))
        assertEquals("1 CHANNEL", liveStatus(1, false, null, true, false, true).heading)
    }
}
