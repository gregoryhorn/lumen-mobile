package dev.gregory.lumenlive.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.trakt.Shelf
import dev.gregory.lumenlive.trakt.ShelfItem
import dev.gregory.lumenlive.ui.*
import dev.gregory.lumenlive.xtream.*
import dev.hermes.tvui.TvMotionRole
import dev.hermes.tvui.animateTvFloatAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberPhoneDemandSession(session: PhoneSession, account: Account, languages: BrowseLanguages): PhoneDemandSession {
    val demand = session.demand?.takeIf { it.account == account && it.languages == languages } ?: run {
        val browse = rememberDemandBrowseState(account, session.api, session.live.titleLibrary, hideFifaPlusSeries = true)
        remember(account, languages, browse) { PhoneDemandSession(account, languages, browse) }
    }
    SideEffect { session.demand = demand }
    return demand
}

internal class PhoneDemandSession(val account: Account, val languages: BrowseLanguages, val browse: DemandBrowseState) {
    private var opened by mutableStateOf<PhoneOpenTitle?>(null)

    fun opened(kind: DemandKind, destination: String, id: String?): PhoneOpenTitle? =
        opened?.takeIf { it.kind == kind && it.destination == destination && it.title.id == id }

    fun open(kind: DemandKind, destination: String, title: DemandTitle, note: ShelfItem?) {
        if (kind == DemandKind.Series) browse[kind].openSeries(title)
        opened = PhoneOpenTitle(kind, destination, title, note)
    }

    fun close() {
        browse[DemandKind.Series].closeSeries()
        opened = null
    }
}

internal class PhoneOpenTitle(val kind: DemandKind, val destination: String, val title: DemandTitle, val note: ShelfItem?) {
    var info by mutableStateOf<TitleMetadata?>(null)
    var failed by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
}

internal fun restorePhoneTitle(id: String?, titles: DemandLoad<DemandTitle>, source: DemandLoad<DemandTitle>): TitleRestore? {
    val result = restoreTitle(id, titles)
    // A shelf can look complete even when the provider catalogue underneath it failed partway through.
    return if (result == TitleRestore.Unavailable && (titles !is DemandLoad.Ready || source !is DemandLoad.Ready)) {
        TitleRestore.Pending
    } else result
}

@Composable
internal fun PhoneDemand(live: LiveController, api: XtreamClient, demand: PhoneDemandSession,
    kind: DemandKind, play: (DemandSelection) -> Unit) {
    key(kind) { Catalogue(live, api, demand, kind, play) }
}

internal val phoneDemandFilterSaver = mapSaver(
    save = { filters: TitleFilters -> mapOf(
        "genres" to ArrayList(filters.genres), "years" to ArrayList(filters.years),
        "newest" to filters.newest, "rated" to filters.highlyRated,
    ) },
    restore = { TitleFilters(
        (it["genres"] as List<*>).filterIsInstance<String>().toSet(),
        (it["years"] as List<*>).filterIsInstance<Int>().toSet(),
        it["newest"] == true, it["rated"] == true,
    ) },
)

@Composable
private fun Catalogue(live: LiveController, api: XtreamClient, demand: PhoneDemandSession, kind: DemandKind,
    play: (DemandSelection) -> Unit) {
    val account = demand.account
    val state = demand.browse[kind]
    val library = live.titleLibrary
    val focus = LocalFocusManager.current
    val series = kind == DemandKind.Series
    val shelves = remember(series) { shelfGroups(series) }
    // The host disposes Browse during playback. Only UI choices and IDs go in saved state.
    var destination by rememberSaveable { mutableStateOf(ALL_DEMAND) }
    val shelf = shelves[destination]
    val groupId = if (shelf == null) destination else ALL_DEMAND
    var choosing by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable(destination) { mutableStateOf<String?>(null) }
    var query by rememberSaveable(destination) { mutableStateOf("") }
    var filters by rememberSaveable(destination, stateSaver = phoneDemandFilterSaver) { mutableStateOf(TitleFilters()) }
    var tags by rememberSaveable(destination) { mutableStateOf(false) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    val open = demand.opened(kind, destination, selectedId)
    fun openTitle(title: DemandTitle, note: ShelfItem?) {
        demand.open(kind, destination, title, note)
        selectedId = title.id
    }
    fun closeTitle() {
        demand.close()
        selectedId = null
    }
    BackHandler(selectedId != null || choosing) {
        if (choosing) choosing = false else closeTitle()
    }
    var attempt by remember { mutableIntStateOf(0) }
    val groups = state.groups
    val group = state.group
    val source = state.titles
    if (groups is DemandLoad.Waiting) LaunchedEffect(groups) { library.foreground { state.loadGroups() } }
    if (groups.items.isEmpty()) {
        Column(Modifier.padding(16.dp)) {
            when (groups) {
                is DemandLoad.Waiting -> Label("Loading categories…", color = Muted)
                is DemandLoad.Failed -> Chip("Retry categories") { state.retryGroups() }
                else -> {
                    Label("No categories available", color = Muted)
                    Chip("Retry categories") { state.retryGroups() }
                }
            }
        }
        return
    }
    if (group?.id != groupId) {
        LaunchedEffect(groups, groupId) {
            if (groupId !in state.categories.positions) {
                closeTitle()
                notice = "Category unavailable · Showing all titles"
                destination = ALL_DEMAND
                state.selectGroup(ALL_DEMAND)
            } else state.selectGroup(groupId)
        }
        Label("Loading category…", Modifier.padding(16.dp), color = Muted)
        return
    }
    // An already-open shelf title doesn't need Trakt to resolve the match again.
    val feed = shelf?.takeIf { open == null }?.let { list ->
        rememberShelf(list, series, source, true, attempt, state) { candidates ->
            library.saved(account, kind, candidates).mapNotNull { (id, info) ->
                info.releaseDate?.take(4)?.toIntOrNull()?.let { id to it }
            }.toMap()
        }
    }
    val titles = feed?.titles ?: source
    val restored = remember(open, selectedId, titles, source) {
        if (open == null) restorePhoneTitle(selectedId, titles, source) else null
    }
    val selected = (restored as? TitleRestore.Found)?.title
    val context = LocalContext.current
    val sync = remember { context.getSharedPreferences("trakt-sync", 0).getBoolean("enabled", false) }
    val paged = group.id == ALL_DEMAND && shelf == null && !sync && query.isBlank() && !filters.active && !tags
    val grid = key(group.id, shelf, query, filters) { rememberLazyGridState() }
    // Measuring only the header during reload would clamp restored scroll to zero.
    val anchor = remember(grid) { grid.firstVisibleItemIndex }
    var limit by rememberSaveable(destination) { mutableIntStateOf(36) }
    // Don't key this on partial snapshots: All publishes while fetching the next category.
    LaunchedEffect(group.id, attempt, paged, limit, selectedId, open == null, selected == null) {
        if (open == null && selected == null) library.foreground {
            state.loadTitles(if (paged && selectedId == null) maxOf(limit, anchor + 36) else Int.MAX_VALUE, library::yieldToRemote)
        }
    }
    val needsInfo = tags || filters.active
    var saved by remember(group.id, shelf, needsInfo, titles) { mutableStateOf<Map<String, TitleMetadata>?>(null) }
    LaunchedEffect(needsInfo, titles, selectedId) {
        if (needsInfo && selectedId == null) saved = library.saved(account, kind, titles.items)
    }
    var rows by remember(group.id, shelf, query, filters) { mutableStateOf<List<DemandTitle>?>(null) }
    val metadata = saved
    LaunchedEffect(titles, query, filters, metadata, selectedId) {
        if (selectedId != null) return@LaunchedEffect
        if (filters.active && metadata == null) return@LaunchedEffect
        if (anchor > 0 && rows == null && titles is DemandLoad.Waiting) return@LaunchedEffect
        val filtered = withContext(Dispatchers.Default) {
            val matches = matchingDemandTitles(titles.items, query.trim(), api.languages)
            if (filters.active) filters.apply(matches, metadata.orEmpty()) else matches
        }
        if (rows != null || titles !is DemandLoad.Partial || filtered.size >= anchor || titles.failed) rows = filtered
    }
    if (choosing) {
        CategoryPicker(groups.items, shelves, shelf?.label ?: group.name, { choosing = false }) { id ->
            destination = id
            notice = null
            attempt = 0
            choosing = false
        }
        return
    }
    if (restored == TitleRestore.Unavailable) {
        LaunchedEffect(selectedId) {
            closeTitle()
            notice = "Title unavailable in this list"
            grid.requestScrollToItem(0)
        }
    } else if (selectedId != null) {
        if (open != null) key(open.title.id) {
            PhoneDemandDetails(library, api, account, kind, state, open, play, ::closeTitle)
        } else {
            if (selected != null) {
                val note = feed?.notes?.get(selected.id)
                SideEffect { openTitle(selected, note) }
            }
            val failed = titles is DemandLoad.Failed || source is DemandLoad.Failed ||
                (source is DemandLoad.Partial && source.failed)
            Column(Modifier.padding(16.dp)) {
                Chip("Back to $kind") { closeTitle() }
                if (failed) {
                    Label("Couldn’t load title", color = Muted)
                    Chip("Retry") { state.retryTitles(); attempt++ }
                } else Label("Loading title…", color = Muted)
            }
        }
        return
    }
    if (anchor > 0 && rows == null && !source.showsRetry) {
        Label("Loading titles…", Modifier.padding(16.dp), color = Muted)
        return
    }
    val results = rows.orEmpty()
    LazyVerticalGrid(GridCells.Adaptive(102.dp), Modifier.fillMaxSize(), state = grid,
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BoxWithConstraints {
                    val wide = maxWidth >= 540.dp
                    val category: @Composable (Modifier) -> Unit = { modifier ->
                        Chip("Categories · Trakt", modifier = modifier) { focus.clearFocus(); choosing = true }
                    }
                    val toggleTags: @Composable () -> Unit = {
                        Chip(if (tags) "Done" else "Tags", tags || filters.active) { focus.clearFocus(); tags = !tags }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field(query, "Search $kind", Modifier.weight(1f), search = true) { query = it }
                            if (query.isNotEmpty()) Chip("Clear") { query = "" }
                            if (wide) { category(Modifier); toggleTags() }
                        }
                        if (!wide) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            category(Modifier.weight(1f)); toggleTags()
                        }
                    }
                }
                if (tags) FilterTags(filters, metadata) { filters = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(shelf?.label ?: group.name, Modifier.weight(1f), 19, bold = true)
                    if (filters.active) Chip("Reset tags") { filters = TitleFilters() }
                    else if (results.isNotEmpty()) Label("${results.size} SHOWN", size = 11, color = Cyan, bold = true)
                }
                notice?.let { Label(it, color = Muted) }
                val failed = titles is DemandLoad.Failed || source is DemandLoad.Failed ||
                    (source is DemandLoad.Partial && source.failed)
                val message = when {
                    titles is DemandLoad.Failed && feed != null -> "Trakt unavailable"
                    failed -> if (results.isEmpty()) "Couldn’t load titles" else "Library incomplete"
                    feed?.message != null -> feed.message.substringBefore(" · OK")
                    titles is DemandLoad.Waiting || rows == null -> "Loading titles…"
                    titles is DemandLoad.Partial && !paged -> "${results.size} titles · Loading more…"
                    results.isEmpty() && query.isBlank() && !filters.active -> "No titles available"
                    results.isEmpty() -> "No matching titles"
                    else -> null
                }
                if (message != null) Label(message, color = Muted, lines = 3)
                if (failed) Chip("Retry") { state.retryTitles(); attempt++ }
            }
        }
        items(results, key = { it.id }) { title ->
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            val pressure = animateTvFloatAsState(if (pressed) 1f else 0f, TvMotionRole.Press)
            val shape = RoundedCornerShape(12.dp)
            Box(Modifier.clip(shape).clickable(source, null, role = Role.Button) {
                focus.clearFocus()
                notice = null
                openTitle(title, feed?.notes?.get(title.id))
            }) {
                Column(Modifier.graphicsLayer {
                    val scale = 1f - .035f * pressure.value.coerceIn(0f, 1f)
                    scaleX = scale; scaleY = scale
                }.clip(shape).background(Panel).border(1.dp, Cyan.copy(alpha = .17f), shape)) {
                    Box(Modifier.fillMaxWidth()) {
                        DemandArtwork(library, api, account, kind, title, Modifier.fillMaxWidth())
                        feed?.notes?.get(title.id)?.note?.takeIf { it.isNotBlank() }?.let {
                            Label(it, Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                .background(Ink.copy(alpha = .9f)).padding(horizontal = 7.dp, vertical = 4.dp),
                                size = 12, color = Cyan, lines = 2)
                        }
                    }
                    Label(displayTitle(title.name).label, Modifier.padding(horizontal = 7.dp, vertical = 6.dp),
                        size = 13, bold = true, lines = 2, minLines = 2)
                }
            }
        }
        if (paged && source is DemandLoad.Partial && !source.failed) item(span = { GridItemSpan(maxLineSpan) }) {
            LaunchedEffect(source) { if (source.items.size >= limit) limit = source.items.size + 36 }
            Label("Loading more…", color = Muted)
        }
    }
}

@Composable
private fun CategoryPicker(groups: List<Group>, shelves: Map<String, Shelf>, current: String?,
    close: () -> Unit, choose: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Back", onClick = close)
            Field(search, "Find a category", Modifier.weight(1f), search = true) { search = it }
        }
        val matches = remember(search, groups) { groups.filter { it.name.contains(search.trim(), true) } }
        val list = key(search) { rememberLazyListState() }
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (search.isBlank()) {
                item { Label("Trakt", color = Gold, bold = true) }
                item { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shelves.keys.toList()) { id ->
                        val label = shelves.getValue(id).label
                        Chip(label, current == label) { choose(id) }
                    }
                } }
            }
            item { Label("Categories", color = Gold, bold = true) }
            if (matches.isEmpty()) item { Label("No matching categories", color = Muted) }
            items(matches) { group ->
                PhoneControl(Modifier.fillMaxWidth(), current == group.name, onClick = { choose(group.id) }) { foreground ->
                    Label(group.name, Modifier.fillMaxWidth().padding(12.dp), color = foreground, lines = 3)
                }
            }
        }
    }
}

@Composable
private fun FilterTags(filters: TitleFilters, saved: Map<String, TitleMetadata>?, change: (TitleFilters) -> Unit) {
    val options by produceState<Pair<List<String>, List<Int>>?>(null, saved) {
        value = if (saved == null) null else withContext(Dispatchers.Default) {
            val genres = saved.values.flatMap { it.genres }.flatMap(::filterGenres).distinct().sorted()
            val years = saved.values.mapNotNull { it.releaseDate?.trim()?.take(4)?.toIntOrNull() }.distinct().sortedDescending()
            genres to years
        }
    }
    Label(when {
        options == null -> "Loading tags…"
        saved.isNullOrEmpty() -> "No saved title details for tags yet"
        else -> "Tags use saved title details"
    }, size = 13, color = Muted)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Chip("Newest first", filters.newest) { change(filters.copy(newest = !filters.newest)) } }
        item { Chip("Rated 7+", filters.highlyRated) { change(filters.copy(highlyRated = !filters.highlyRated)) } }
    }
    options?.let { (genres, years) ->
        if (genres.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(genres) { genre -> Chip(genre, genre in filters.genres) { change(filters.copy(genres = filters.genres.toggle(genre))) } }
        }
        if (years.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(years) { year -> Chip("$year", year in filters.years) { change(filters.copy(years = filters.years.toggle(year))) } }
        }
    }
}