package dev.gregory.lumenlive.xtream

import org.junit.Assert.*
import org.junit.Test

class BrowseLanguagesTest {
    @Test fun arabicRequiresItsOwnSwitch() {
        for (label in listOf("AR-SHAM - Show", "AR-SUBS - Breaking Bad", "4K-AR - Show", "|AR| News",
                "UK: العربية", "AR: Movies", "Arabic Drama", "MBC 2", "AR-DE - Show", "EN - راس الغول")) {
            for (other in listOf(false, true)) {
                val off = BrowseLanguages(other = other)
                val on = off.copy(arabic = true)
                assertFalse(label, off.category(label) || off.title(label) || off.channel(label, true))
                assertTrue(label, on.category(label) && on.title(label) && on.channel(label, false))
            }
        }
    }
    @Test fun otherLanguagesRemainIndependent() {
        val normal = BrowseLanguages()
        assertTrue(normal.title("EN - Arrival"))
        assertTrue(normal.title("The Art of Racing"))
        assertTrue(normal.category("UK| BBC"))
        assertFalse(normal.title("4K-FR - Interstellar"))
        assertTrue(normal.copy(other = true).title("4K-FR - Interstellar"))
        assertTrue(normal.copy(other = true).category("DE| News"))
    }
}
