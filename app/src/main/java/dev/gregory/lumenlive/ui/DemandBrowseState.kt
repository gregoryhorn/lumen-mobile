package dev.gregory.lumenlive.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.gregory.lumenlive.guide.LiveCategories
import dev.gregory.lumenlive.guide.LiveCategoryEntry
import dev.gregory.lumenlive.xtream.DemandEpisode
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.DemandTitle
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.XtreamFailure
import dev.gregory.lumenlive.xtream.eligibleDemandGroups
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val ALL_DEMAND = "all"

private val fifaPlusTag = Regex("""(?:^|[\s|:/–—-])FIFA\s*\+(?=$|[\s|:/–—-])""", RegexOption.IGNORE_CASE)
private val fifaPlusTitlePrefix = Regex("""^(?:[A-Z0-9+]+[-|:]\s*)*FIFA\s*\+\s*[-|:–—]""", RegexOption.IGNORE_CASE)

internal sealed class DemandLoad<out T>(val items: List<T> = emptyList()) {
    class Waiting(val retrying: Boolean = false) : DemandLoad<Nothing>()
    class Ready<T>(items: List<T>) : DemandLoad<T>(items)
    class Failed(val message: String?, val status: Int? = null) : DemandLoad<Nothing>()
    class Partial<T>(items: List<T>, val failed: Boolean = false) : DemandLoad<T>(items)

    val showsRetry: Boolean get() = this is Failed || (this is Partial && failed) || (this is Waiting && retrying)
}

/** One in-memory browse session per signed-in account. Construction never starts a request. */
internal class DemandBrowseState(
    loadGroups: suspend (DemandKind) -> List<Group>,
    loadTitles: suspend (DemandKind, String) -> List<DemandTitle>,
    loadEpisodes: suspend (String) -> List<DemandEpisode>,
    languages: dev.gregory.lumenlive.xtream.BrowseLanguages,
    hideFifaPlusSeries: Boolean = false,
) {
    constructor(
        loadGroups: suspend (DemandKind) -> List<Group>,
        loadTitles: suspend (DemandKind, String) -> List<DemandTitle>,
        loadEpisodes: suspend (String) -> List<DemandEpisode>,
    ) : this(loadGroups, loadTitles, loadEpisodes, dev.gregory.lumenlive.xtream.BrowseLanguages())

    private val recent = LinkedHashMap<Pair<DemandKind, String>, DemandLoad.Ready<DemandTitle>>(8, .75f, true)
    private val destinations = DemandKind.entries.associateWith { kind ->
        val hideFifaPlus = hideFifaPlusSeries && kind == DemandKind.Series
        DemandDestinationState(
            {
                val raw = loadGroups(kind)
                withContext(Dispatchers.Default) {
                    val eligible = raw.eligibleDemandGroups(languages)
                    val groups = if (hideFifaPlus) eligible.filterNot { fifaPlusTag.containsMatchIn(categoryLabel(it.name)) } else eligible
                    if (groups.isEmpty()) groups else listOf(Group(ALL_DEMAND, "All $kind")) + groups
                }
            },
            { groupId -> recent[kind to groupId] },
            { groupId ->
                val titles = loadTitles(kind, groupId)
                if (hideFifaPlus) withContext(Dispatchers.Default) {
                    titles.filterNot { fifaPlusTitlePrefix.containsMatchIn(it.name.trim()) }
                } else titles
            },
            { groupId, result ->
                recent[kind to groupId] = result
                if (recent.size > 8) recent.remove(recent.keys.first())
            },
            loadEpisodes,
        )
    }

    operator fun get(kind: DemandKind): DemandDestinationState = destinations.getValue(kind)
}

// Parse provider prefixes once per group snapshot, not on every folder toggle or Left press.
internal class DemandCategories(groups: List<Group>) {
    val positions = buildMap { groups.forEachIndexed { index, group -> put(group.id, index) } }
    private val entries = buildList<LiveCategoryEntry> {
        groups.firstOrNull { it.id == ALL_DEMAND }?.let { add(LiveCategoryEntry.Category(it)) }
        addAll(LiveCategories(groups.filterNot { it.id == ALL_DEMAND }).entries)
    }

    fun visible(collapsed: Set<String>): List<LiveCategoryEntry> {
        if (collapsed.isEmpty()) return entries
        var expanded = true
        return entries.filter { entry ->
            if (entry is LiveCategoryEntry.Heading) expanded = entry.title !in collapsed
            expanded || entry is LiveCategoryEntry.Heading
        }
    }
}

internal fun demandSections(groups: List<Group>, collapsed: Set<String>) = DemandCategories(groups).visible(collapsed)

internal class DemandDestinationState(
    private val fetchGroups: suspend () -> List<Group>,
    private val cachedTitles: (String) -> DemandLoad.Ready<DemandTitle>?,
    private val fetchTitles: suspend (String) -> List<DemandTitle>,
    private val cacheTitles: (String, DemandLoad.Ready<DemandTitle>) -> Unit,
    private val fetchEpisodes: suspend (String) -> List<DemandEpisode>,
) {
    var groups: DemandLoad<Group> by mutableStateOf(DemandLoad.Waiting())
        private set
    var categories by mutableStateOf(DemandCategories(emptyList()))
        private set
    var groupIndex by mutableIntStateOf(0)
        private set
    val group: Group? get() = groups.items.getOrNull(groupIndex)
    var titles: DemandLoad<DemandTitle> by mutableStateOf(DemandLoad.Waiting())
        private set
    var seriesRow = -1
        private set
    var series: DemandTitle? by mutableStateOf(null)
        private set
    var episodes: DemandLoad<DemandEpisode> by mutableStateOf(DemandLoad.Waiting())
        private set
    var query: String by mutableStateOf("")
        private set
    private val recentEpisodes = LinkedHashMap<String, DemandLoad.Ready<DemandEpisode>>(8, .75f, true)

    var collapsed by mutableStateOf(emptySet<String>())
        private set
    fun toggleSection(name: String) {
        collapsed = if (name in collapsed) collapsed - name else collapsed + name
    }

    private val aggregation = Mutex()
    private var all = linkedMapOf<String, DemandTitle>()
    private val loaded = hashSetOf<String>()
    private val restrictedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // Named pages can be fetched independently before All or after LRU eviction.
    private val observed = java.util.concurrent.ConcurrentHashMap<String, DemandTitle>()
    private var classified: Set<String> = emptySet()
    // Local lookups can use old labels, but never grant sync authority to an old page.
    private val browseIdentities = java.util.concurrent.ConcurrentHashMap<String, DemandTitle>()

    private fun observe(title: DemandTitle) {
        val local = if (title.legacyPage) title.copy(identityTrusted = true) else title
        browseIdentities.merge(title.id, local) { first, next -> first.mergeIdentity(next) }
        observed.merge(title.id, title) { first, next -> first.mergeIdentity(next) }
    }

    // Never send provider rows to Trakt. Personal shelves only see classified, public rows.
    fun shelfCandidate(title: DemandTitle): Boolean = title.id !in restrictedIds &&
        browseIdentities[title.id]?.identityTrusted == true && !dev.gregory.lumenlive.xtream.LiveLabels.privateLabel(title.name)

    fun syncSourceAllowed(id: String): Boolean {
        val current = group ?: return false
        if (aggregate !is DemandLoad.Ready || id !in classified || observed[id]?.identityTrusted != true) return false
        return id !in restrictedIds && !dev.gregory.lumenlive.xtream.LiveLabels.privateLabel(current.name)
    }
    private var aggregate: DemandLoad<DemandTitle> = DemandLoad.Waiting()
    private fun initialTitles(id: String) = if (id == ALL_DEMAND) aggregate else cachedTitles(id) ?: DemandLoad.Waiting()

    fun setSearch(text: String) { query = text.trim() }

    suspend fun loadGroups() {
        val request = groups as? DemandLoad.Waiting ?: return
        val result = readDemand { fetchGroups() }
        val index = withContext(Dispatchers.Default) { DemandCategories(result.items) }
        if (groups !== request) return
        categories = index
        groupIndex = 0
        groups = result
        group?.let { titles = initialTitles(it.id) }
    }

    fun selectGroup(id: String) {
        val index = categories.positions[id] ?: return
        val selected = groups.items.getOrNull(index) ?: return
        closeSeries()
        if (index == groupIndex) return
        groupIndex = index
        query = ""
        titles = initialTitles(selected.id)
    }

    suspend fun loadTitles(limit: Int = Int.MAX_VALUE, beforeNext: suspend () -> Unit = {}) {
        val category = group ?: return
        if (category.id == ALL_DEMAND) return aggregation.withLock { loadAll(limit, beforeNext) }
        val request = titles as? DemandLoad.Waiting ?: return
        val result = readDemand { fetchTitles(category.id) }
        if (titles !== request) return
        if (result is DemandLoad.Ready) {
            if (result.items.isEmpty()) {
                removeEmptyGroup(category.id)
                if (titles !== request) return
                groupIndex = -1
                query = ""
            } else {
                withContext(Dispatchers.Default) { result.items.forEach(::observe) }
                if (titles !== request) return
                cacheTitles(category.id, result)
            }
        }
        titles = result
    }

    private suspend fun removeEmptyGroup(id: String) {
        val before = groups
        val selection = group
        val (remaining, index) = withContext(Dispatchers.Default) {
            val rows = before.items.filterNot { it.id == id }.takeUnless { it.size == 1 }.orEmpty()
            rows to DemandCategories(rows)
        }
        if (groups !== before || group !== selection) return
        categories = index
        groups = DemandLoad.Ready(remaining)
    }

    // Append in provider order. Publish the first page immediately; coalesce fast disk hits.
    private suspend fun loadAll(limit: Int, beforeNext: suspend () -> Unit) {
        if (aggregate is DemandLoad.Ready || aggregate.showsRetry || group?.id != ALL_DEMAND) return
        var failed = false
        var lastPublished = 0L
        for (category in groups.items) {
            if (category.id == ALL_DEMAND) continue
            if (category.id in loaded) continue
            // The portal returns whole categories. Stop before opening the next one.
            if (all.size >= limit) {
                publishAll(final = false, failed = failed, beforeNext)
                return
            }
            if (all.isNotEmpty()) beforeNext()
            val page = cachedTitles(category.id) ?: readDemand { fetchTitles(category.id) }
            if (group?.id != ALL_DEMAND) return
            if (page !is DemandLoad.Ready) {
                failed = true
                if (page is DemandLoad.Failed && page.status in listOf(401, 403, 429)) break
                continue
            }
            if (page.items.isEmpty()) {
                removeEmptyGroup(category.id)
                continue
            }
            cacheTitles(category.id, page)
            withContext(Dispatchers.Default) {
                val restricted = dev.gregory.lumenlive.xtream.LiveLabels.privateLabel(category.name)
                for (title in page.items) {
                    if (restricted) restrictedIds.add(title.id)
                    observe(title)
                    all.putIfAbsent(title.id, title)
                }
            }
            loaded += category.id
            if (lastPublished == 0L || System.nanoTime() - lastPublished > 500_000_000L) {
                publishAll(final = false, failed = false, beforeNext)
                lastPublished = System.nanoTime()
            }
        }
        publishAll(final = true, failed = failed, beforeNext)
    }

    private suspend fun publishAll(final: Boolean, failed: Boolean, beforePublish: suspend () -> Unit) {
        // All is append-only: a final status change often has no new titles.
        val items = if (aggregate.items.size == all.size) aggregate.items
            else withContext(Dispatchers.Default) { all.values.toList() }
        val completeIds = if (final && !failed) withContext(Dispatchers.Default) { all.keys.toHashSet() } else null
        // Input may have resumed during the page fetch or the snapshot copy.
        // Keep the first results immediate; do not clear resumable state before suspension.
        if (aggregate.items.isNotEmpty()) beforePublish()
        if (completeIds != null) {
            classified = completeIds
            all = linkedMapOf()
        }
        aggregate = if (final && !failed) DemandLoad.Ready(items) else DemandLoad.Partial(items, failed)
        if (group?.id == ALL_DEMAND) titles = aggregate
    }

    fun openSeries(title: DemandTitle, row: Int = -1) {
        seriesRow = row
        series = title
        episodes = recentEpisodes[title.id] ?: DemandLoad.Waiting()
    }

    fun closeSeries() {
        if (series == null) return
        series = null
        episodes = DemandLoad.Waiting()
    }

    suspend fun loadEpisodes() {
        val title = series ?: return
        val request = episodes as? DemandLoad.Waiting ?: return
        val result = readDemand { fetchEpisodes(title.id) }
        if (episodes !== request) return
        if (result is DemandLoad.Ready && result.items.isNotEmpty()) {
            recentEpisodes[title.id] = result
            if (recentEpisodes.size > 8) recentEpisodes.remove(recentEpisodes.keys.first())
        }
        episodes = result
    }

    suspend fun refreshEpisodes(fetch: suspend (String) -> List<DemandEpisode>): Boolean {
        val title = series ?: return false
        val previous = episodes
        val result = readDemand { fetch(title.id) }
        if (series !== title || episodes !== previous || result !is DemandLoad.Ready || result.items.isEmpty()) return false
        recentEpisodes[title.id] = result
        episodes = result
        return true
    }

    fun retryGroups() {
        val current = groups
        if (current is DemandLoad.Failed || (current is DemandLoad.Ready && current.items.isEmpty())) {
            aggregate = DemandLoad.Waiting()
            classified = emptySet()
            observed.clear()
            loaded.clear()
            all.clear()
            groups = DemandLoad.Waiting(retrying = true)
        }
    }
    fun retryTitles() {
        if (titles is DemandLoad.Partial && titles.showsRetry) {
            aggregate = DemandLoad.Partial(titles.items)
            titles = aggregate
        } else if (titles is DemandLoad.Failed) titles = DemandLoad.Waiting(retrying = true)
    }
    fun retryEpisodes() { if (episodes is DemandLoad.Failed) episodes = DemandLoad.Waiting(retrying = true) }
}

internal suspend fun matchingDemandTitles(
    titles: List<DemandTitle>, query: String,
    languages: dev.gregory.lumenlive.xtream.BrowseLanguages = dev.gregory.lumenlive.xtream.BrowseLanguages(),
): List<DemandTitle> {
    if (query.isBlank()) return titles
    val context = currentCoroutineContext()
    return titles.filter {
        context.ensureActive()
        it.name.contains(query, ignoreCase = true) && languages.title(it.name)
    }
}

private suspend fun <T> readDemand(fetch: suspend () -> List<T>): DemandLoad<T> {
    val result = try {
        DemandLoad.Ready(fetch())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: XtreamFailure) {
        DemandLoad.Failed(failure.userMessage, failure.status)
    } catch (_: Exception) {
        DemandLoad.Failed(null)
    }
    currentCoroutineContext().ensureActive()
    return result
}
