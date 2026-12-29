package dev.gregory.lumenlive.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.gregory.lumenlive.trakt.*
import dev.gregory.lumenlive.xtream.DemandTitle
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.guide.LiveCategoryEntry
import kotlinx.coroutines.*
import java.text.Normalizer

internal fun shelfGroups(series: Boolean) = buildList {
    add(Shelf.Continue)
    if (series) add(Shelf.Next)
    add(Shelf.Watchlist)
    if (series) add(Shelf.Calendar)
    add(Shelf.Trending)
    add(Shelf.Recommended)
    if (!series) { add(Shelf.Popular); add(Shelf.Released) }
    add(Shelf.History)
}.associateBy { "shelf:${it.name}" }

internal fun withShelves(provider: List<LiveCategoryEntry>, shelves: Map<String, Shelf>): List<LiveCategoryEntry> {
    if (provider.isEmpty()) return provider
    return buildList {
        add(provider.first())
        shelves.forEach { (id, shelf) -> add(LiveCategoryEntry.Category(Group(id, shelf.label))) }
        addAll(provider.drop(1))
    }
}

internal class ShelfGrid(val titles: DemandLoad<DemandTitle> = DemandLoad.Waiting(),
    val notes: Map<String, ShelfItem> = emptyMap(), val message: String? = null)

private val punctuation = Regex("""[^\p{L}\p{N}]+""")
private fun keyOf(title: String) = Normalizer.normalize(title, Normalizer.Form.NFKC)
    .lowercase().replace(punctuation, " ").trim()

// Only look up metadata for plausible candidates. Never guess between release years.
internal suspend fun matchShelf(items: List<ShelfItem>, catalogue: List<DemandTitle>,
    allowed: (DemandTitle) -> Boolean, years: suspend (List<DemandTitle>) -> Map<String, Int>): ShelfGrid {
    if (items.isEmpty()) return ShelfGrid(DemandLoad.Ready(emptyList()), message = "No entries in this list yet")
    val wanted = items.mapTo(hashSetOf()) { keyOf(it.title) }
    val candidates = mutableMapOf<String, Pair<String, Int?>>()
    val missing = mutableListOf<DemandTitle>()
    val context = currentCoroutineContext()
    for (row in catalogue) {
        context.ensureActive()
        val display = displayTitle(row.name)
        val key = keyOf(display.title)
        if (key.isBlank() || key !in wanted || !allowed(row)) continue
        val year = display.year?.toIntOrNull() ?: row.alternateYear
        candidates[row.id] = key to year
        if (year == null) missing.add(row)
    }
    val saved = if (missing.isEmpty()) emptyMap() else years(missing)
    val matches = buildMap {
        for (row in catalogue) {
            val (key, known) = candidates[row.id] ?: continue
            val year = known ?: saved[row.id] ?: continue
            putIfAbsent(key to year, row)
        }
    }
    val notes = linkedMapOf<String, ShelfItem>()
    val rows = items.mapNotNull { item ->
        val row = matches[keyOf(item.title) to item.year] ?: return@mapNotNull null
        if (notes.putIfAbsent(row.id, item) != null) return@mapNotNull null
        item.details?.posterUrl?.let { row.copy(posterUrl = it) } ?: row
    }
    return ShelfGrid(DemandLoad.Ready(rows), notes, if (rows.isEmpty()) "No matches in your library" else null)
}

@Composable internal fun rememberShelf(shelf: Shelf, series: Boolean, source: DemandLoad<DemandTitle>,
    active: Boolean, attempt: Int, destination: DemandDestinationState,
    years: suspend (List<DemandTitle>) -> Map<String, Int>): ShelfGrid {
    val context = LocalContext.current.applicationContext
    val client = remember(context) { Trakt(context) }
    val session by traktSession.collectAsState()
    var grid by remember(shelf, attempt, session) { mutableStateOf<ShelfGrid?>(null) }
    var feed by remember(shelf, attempt, session) { mutableStateOf<List<ShelfItem>?>(null) }
    LaunchedEffect(active, shelf, attempt, session) {
        if (!active || feed != null) return@LaunchedEffect
        try {
            if (!withContext(Dispatchers.IO) { client.isLinked() }) {
                grid = ShelfGrid(DemandLoad.Ready(emptyList()), message = "Link your account in Settings → Trakt")
                return@LaunchedEffect
            }
            feed = client.shelf(shelf, series, refresh = attempt > 0)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { grid = ShelfGrid(DemandLoad.Failed(null), message = "Trakt unavailable · OK on category to retry") }
    }
    LaunchedEffect(active, shelf, attempt, session, feed, source) {
        val items = feed ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        val matched = withContext(Dispatchers.Default) {
            matchShelf(items, source.items, destination::shelfCandidate, years)
        }
        grid = when {
            source.showsRetry -> ShelfGrid(matched.titles, matched.notes, "Library incomplete · OK on category to retry")
            source !is DemandLoad.Ready && items.isNotEmpty() -> ShelfGrid(
                DemandLoad.Partial(matched.titles.items), matched.notes, "Checking your library…")
            else -> matched
        }
    }
    return grid ?: remember { ShelfGrid(message = "Loading from Trakt…") }
}
