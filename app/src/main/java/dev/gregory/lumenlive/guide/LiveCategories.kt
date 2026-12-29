package dev.gregory.lumenlive.guide

import dev.gregory.lumenlive.xtream.BrowseLanguages
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.LiveLabels
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface LiveCategoryEntry {
    data class Heading(val title: String) : LiveCategoryEntry
    data class Category(val group: Group) : LiveCategoryEntry
}

/** One category list shared by the Live TV browser and Filters. */
internal class LiveCategories(val groups: List<Group> = emptyList()) {
    val entries: List<LiveCategoryEntry> = buildList {
        for ((prefix, categories) in groups.groupBy { LiveLabels.providerPrefix(it.name) }) {
            add(LiveCategoryEntry.Heading(prefix ?: "Other"))
            categories.forEach { add(LiveCategoryEntry.Category(it)) }
        }
    }

    fun visibleEntries(folded: List<String>): List<LiveCategoryEntry> {
        if (folded.isEmpty()) return entries
        var hidden = false
        return entries.filter { row ->
            if (row is LiveCategoryEntry.Heading) hidden = row.title in folded
            row is LiveCategoryEntry.Heading || !hidden
        }
    }

    fun entryIndex(id: String?): Int = entries.indexOfFirst { it is LiveCategoryEntry.Category && it.group.id == id }

    // Only call after a usable, unsearched load. Empty results are session-only evidence.
    fun afterScopedLoad(id: String, rows: ChannelIndex): LiveCategories =
        if (rows.channels.isNotEmpty() || groups.none { it.id == id }) this
        else LiveCategories(groups.filterNot { it.id == id })
}

/** Preserve eligible cached rows, but only a fresh scoped response can establish emptiness. */
internal suspend fun indexCachedLiveGroup(group: Group, cached: List<Channel>, languages: BrowseLanguages = BrowseLanguages()): ChannelIndex? {
    if (group.streamCount == 0L || !languages.category(group.name)) return null
    val context = currentCoroutineContext()
    val adult = LiveLabels.adultCategory(group.name)
    val eligible = cached.filter { row ->
        context.ensureActive()
        row.groupId == group.id && !LiveLabels.isChannelDivider(row.name) && languages.channel(row.name, adult)
    }
    return eligible.takeIf { it.isNotEmpty() }?.let { ChannelIndex.build(it) }
}
