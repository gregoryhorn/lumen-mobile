package dev.gregory.lumenlive

import dev.gregory.lumenlive.guide.ChannelIndex
import dev.gregory.lumenlive.guide.LiveCategories
import dev.gregory.lumenlive.guide.LiveCategoryEntry
import dev.gregory.lumenlive.guide.indexCachedLiveGroup
import dev.gregory.lumenlive.xtream.BrowseLanguages
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.LiveLabels
import dev.gregory.lumenlive.xtream.readLiveChannels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiveCategoriesTest {
    private val ukNews = Group("1", "UK| News")
    private val usNews = Group("2", "US: News")
    private val ukSports = Group("3", "|uk| Sports")
    private val other = Group("4", "Unlabelled fixture")
    private val catalog = listOf(ukNews, usNews, ukSports, other)

    @Test fun `folding hides only children and restores provider order`() {
        val groups = LiveCategories(catalog)
        val folded = groups.visibleEntries(listOf("UK", "Other"))
        assertEquals(listOf(LiveCategoryEntry.Heading("UK"), LiveCategoryEntry.Heading("US"),
            LiveCategoryEntry.Category(usNews), LiveCategoryEntry.Heading("Other")), folded)
        assertEquals(groups.entries, groups.visibleEntries(emptyList()))
        assertEquals(catalog, groups.groups)
    }

    @Test fun `prefix headings collect nonadjacent categories without changing original names or startup order`() {
        val categories = LiveCategories(catalog)
        assertEquals(catalog, categories.groups)
        assertEquals(listOf(
            LiveCategoryEntry.Heading("UK"), LiveCategoryEntry.Category(ukNews), LiveCategoryEntry.Category(ukSports),
            LiveCategoryEntry.Heading("US"), LiveCategoryEntry.Category(usNews),
            LiveCategoryEntry.Heading("Other"), LiveCategoryEntry.Category(other),
        ), categories.entries)
        assertEquals(4, categories.entryIndex(usNews.id))
    }

    @Test fun `a successful scoped result with no eligible rows hides its category until fresh categories are created`() = runBlocking {
        val categories = LiveCategories(catalog)
        val rows = readLiveChannels("""[{"stream_id":5,"category_id":2,"name":"DE: Fixture news"}]""".reader(), usNews)
        assertTrue(rows.isEmpty())
        val shown = categories.afterScopedLoad(usNews.id, ChannelIndex.build(rows))
        assertEquals(listOf(ukNews, ukSports, other), shown.groups)
        assertFalse(LiveCategoryEntry.Heading("US") in shown.entries)
        assertEquals(catalog, LiveCategories(catalog).groups)
    }

    @Test fun `a successful populated category is retained even when search within it finds nothing`() = runBlocking {
        val categories = LiveCategories(catalog)
        val full = ChannelIndex.build(listOf(Channel("4", "News", ukNews.id, "")))
        assertTrue(full.search("not present").channels.isEmpty())
        assertSame(categories, categories.afterScopedLoad(ukNews.id, full))
    }

    @Test fun `legacy nonempty cached rows stay usable but legacy empty results do not`() = runBlocking {
        val kept = Channel("4", "UK| Fictional news", ukNews.id, "")
        val noLongerEligible = Channel("5", "|DE| Fictional news", ukNews.id, "")
        assertNull(indexCachedLiveGroup(ukNews, emptyList()))
        assertNull(indexCachedLiveGroup(ukNews, listOf(noLongerEligible)))
        assertEquals(listOf(kept), indexCachedLiveGroup(ukNews, listOf(kept, noLongerEligible))?.channels)
    }

    @Test fun `changing languages locally retains only eligible groups and their own channels`() = runBlocking {
        val english = Channel("4", "UK| Fictional news", ukNews.id, "")
        val foreign = Channel("5", "DE: Fictional news", ukNews.id, "")
        val unrelated = english.copy(id = "6", groupId = usNews.id)
        val rows = listOf(english, foreign, unrelated)
        assertEquals(listOf(english, foreign), indexCachedLiveGroup(ukNews, rows, BrowseLanguages(other = true))?.channels)
        assertEquals(listOf(english), indexCachedLiveGroup(ukNews, rows, BrowseLanguages())?.channels)
        assertNull(indexCachedLiveGroup(ukNews.copy(name = "DE: News"), rows, BrowseLanguages()))
    }

    @Test fun `provider FOR ADULTS category keeps foreign-labelled channels scoped to that category`() = runBlocking {
        val adult = Group("8", "FOR ADULTS")
        val payload = """[{"stream_id":1,"category_id":8,"name":"DE: Fixture one"},
            {"stream_id":2,"category_id":9,"name":"DE: Another group"}]"""
        val expected = Channel("1", "DE: Fixture one", "8", "")
        assertTrue(LiveLabels.adultCategory(adult.name))
        assertFalse(LiveLabels.adultCategory("Cooking for adults"))
        assertTrue(readLiveChannels(payload.reader(), adult).isEmpty())
        assertTrue(indexCachedLiveGroup(adult, listOf(expected))?.channels.isNullOrEmpty())
        val enabled = BrowseLanguages(other = true)
        assertEquals(listOf(expected), readLiveChannels(payload.reader(), adult, enabled))
        assertEquals(listOf(expected), indexCachedLiveGroup(adult, listOf(expected), enabled)?.channels)
    }

    @Test fun `hash-framed dividers are not channels and cannot keep a category visible`() = runBlocking {
        val adult = Group("8", "FOR ADULTS")
        val divider = Channel("1", "#### Divider name ####", adult.id, "")
        val source = """[{"stream_id":1,"category_id":8,"name":"#### Divider name ####"}]"""
        val rows = readLiveChannels(source.reader(), adult)
        assertTrue(rows.isEmpty())
        assertTrue(LiveCategories(listOf(adult)).afterScopedLoad(adult.id, ChannelIndex.build(rows)).groups.isEmpty())
        assertNull(indexCachedLiveGroup(adult, listOf(divider)))
        assertFalse(LiveLabels.isChannelDivider("UK| News #4"))
        assertFalse(LiveLabels.isChannelDivider("#1 News #2"))
        assertTrue(LiveLabels.isChannelDivider("####NAME#####"))
    }
}