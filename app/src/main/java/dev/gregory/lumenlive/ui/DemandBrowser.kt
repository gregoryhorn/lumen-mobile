package dev.gregory.lumenlive.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.gregory.lumenlive.guide.LiveCategoryEntry
import dev.gregory.lumenlive.metadata.awaitRecoveredPoster
import dev.gregory.lumenlive.metadata.TitleLibrary
import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.xtream.*
import dev.gregory.lumenlive.trakt.SyncTitle
import dev.hermes.tvui.TvFocusAddress
import dev.hermes.tvui.TvMotionItem
import dev.hermes.tvui.tvFocusLift
import dev.hermes.tvui.TvScene
import dev.hermes.tvui.TvWindowSession
import dev.hermes.tvui.rememberSaveableTvSceneState
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun demandScene(kind: DemandKind): String = "demand-${kind.name.lowercase(Locale.ROOT)}"

/** Host once, including while the viewer is on Live TV. */
@Composable
internal fun IdleDemandCache(account: Account, api: XtreamClient, library: TitleLibrary, enabled: Boolean) {
    val owner = LocalActivity.current as? LifecycleOwner ?: return
    if (enabled) LaunchedEffect(owner, account, api, library) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { library.cacheWhileIdle(api, account) }
    }
}

/** Hoist this above destination routing to retain the account's cache if a tab is disposed. */
@Composable
internal fun rememberDemandBrowseState(
    account: Account, api: XtreamClient, library: TitleLibrary, hideFifaPlusSeries: Boolean = false,
): DemandBrowseState = remember(account, api, library, api.languages, hideFifaPlusSeries) {
    val eligibility = api.languages
    DemandBrowseState(
        { kind -> api.demandGroups(account, kind) },
        { kind, id ->
            val titles = library.titles(api, account, kind, id)
            withContext(Dispatchers.Default) {
                titles.filter { ensureActive(); eligibility.title(it.name) }
            }
        },
        { id -> library.episodes(api, account, id) },
        languages = eligibility,
        hideFifaPlusSeries = hideFifaPlusSeries,
    )
}

/** The host owns the tabs and fullscreen player; keeping this composed preserves the playback origin. */
@Composable
internal fun DemandBrowser(
    kind: DemandKind,
    account: Account,
    api: XtreamClient,
    library: TitleLibrary,
    session: TvWindowSession,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    browseState: DemandBrowseState = rememberDemandBrowseState(account, api, library),
    onPlay: (name: String, id: String, extension: String, isEpisode: Boolean, sync: SyncTitle?) -> Unit,
    keyNavUp: () -> Boolean,
    command: String? = null,
    consumeCommand: () -> Unit = {},
    openSettings: () -> Unit = {},
) {
    val destination = browseState[kind]
    key(account, destination) {
        DemandContent(kind, destination, account, api, library, session, modifier, active, onPlay, keyNavUp, command, consumeCommand, openSettings)
    }
}

@Composable
private fun DemandContent(
    kind: DemandKind,
    destination: DemandDestinationState,
    account: Account,
    api: XtreamClient,
    library: TitleLibrary,
    session: TvWindowSession,
    modifier: Modifier,
    active: Boolean,
    onPlay: (String, String, String, Boolean, SyncTitle?) -> Unit,
    keyNavUp: () -> Boolean,
    command: String?,
    consumeCommand: () -> Unit,
    openSettings: () -> Unit,
) {
    val sceneId = demandScene(kind)
    val scene = rememberSaveableTvSceneState(sceneId)
    val focus = remember { DemandFocus() }
    var editingSearch by remember { mutableStateOf(false) }
    var playOrigin by remember { mutableStateOf<DemandTarget?>(null) }
    var request by remember { mutableStateOf<DemandTarget?>(null) }
    var prompt by remember { mutableStateOf<Pair<DemandTitle, DemandTarget>?>(null) }
    var lastPrompt by remember { mutableStateOf<DemandTitle?>(null) }
    var info by remember { mutableStateOf<TitleMetadata?>(null) }
    var poster by remember { mutableStateOf<Bitmap?>(null) }
    var failure by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var filtersVisible by remember { mutableStateOf(false) }
    var visitedFilters by remember { mutableStateOf(false) }
    val draft = remember { mutableStateOf(TitleFilters()) }
    var filters by remember { mutableStateOf(TitleFilters()) }
    var storedVersion by remember { mutableIntStateOf(0) }
    val isMovie = kind == DemandKind.Movies
    val groups = destination.groups
    val shelves = remember(kind) { shelfGroups(!isMovie) }
    var shelfId by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val shelf = shelfId?.let(shelves::get)
    val group = if (shelf != null) Group(requireNotNull(shelfId), shelf.label) else destination.group
    val source = destination.titles
    val gridData = shelf?.let {
        rememberShelf(it, !isMovie, source, active, attempt, destination) { candidates ->
            library.saved(account, kind, candidates).mapNotNull { (id, details) ->
                details.releaseDate?.take(4)?.toIntOrNull()?.let { year -> id to year }
            }.toMap()
        }
    }
    val titles = gridData?.titles ?: source
    var saved by remember(group?.id) { mutableStateOf<SavedDetails?>(null) }
    val query = destination.query
    val series = destination.series
    val episodes = destination.episodes
    var refreshing by remember(series) { mutableStateOf(false) }
    var refreshMiss by remember(series) { mutableStateOf(false) }
    LaunchedEffect(active, series, refreshing) {
        if (active && refreshing) {
            refreshMiss = !library.foreground {
                destination.refreshEpisodes { id -> library.episodes(api, account, id, refresh = true) }
            }
            refreshing = false
        }
    }
    val interactive = active && !editingSearch && prompt == null && !filtersVisible
    val covers = remember(account, kind, Grid.current) { GridCovers() }
    val categoryList = rememberLazyListState()
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val titleList = key(group?.id, query, filters) {
        val window = remember { androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow(
            aheadFraction = .34f, behindFraction = 1f) }
        rememberLazyListState(cacheWindow = window)
    }
    val episodeList = key(series?.id) { rememberLazyListState() }
    val mainList = if (series == null) titleList else episodeList
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current

    LaunchedEffect(active, groups) { if (active) library.foreground { destination.loadGroups() } }
    val listing = interactive && series == null
    val match = key(group?.id) { demandResults(listing, titles, query, filters, saved, api.languages) }
    val result = match?.rows.orEmpty()
    val pending = match == null || match.source !== titles.items || (filters.active && match.details !== saved)
    // Progressive All updates must not cancel the next in-flight category.
    val titleRequest = if (source is DemandLoad.Waiting && source.retrying) source else source.showsRetry
    val context = androidx.compose.ui.platform.LocalContext.current
    val sync = remember(context) { context.getSharedPreferences("trakt-sync", 0) }
    val browsePage = shelf == null && group?.id == ALL_DEMAND && query.isEmpty() && !filters.active &&
        !sync.getBoolean("enabled", false)
    val pageSize = COLUMNS * 3
    var limit by remember(group?.id, browsePage) { mutableIntStateOf(pageSize) }
    LaunchedEffect(listing, group?.id, titleRequest, browsePage, limit) {
        if (listing) library.foreground {
            destination.loadTitles(if (browsePage) limit else Int.MAX_VALUE, library::yieldToRemote)
        }
    }
    LaunchedEffect(active, series?.id, episodes) { if (active) library.foreground { destination.loadEpisodes() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(active, prompt, retry, lifecycle) {
        val title = prompt?.first ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        failure = false
        try {
            library.foreground {
                val local = library.details(api, account, kind, title)
                val matched = gridData?.notes?.get(title.id)?.details
                info = if (matched == null) local else local.copy(
                    genres = matched.genres.ifEmpty { local.genres },
                    releaseDate = matched.releaseDate ?: local.releaseDate,
                    rating = matched.rating ?: local.rating,
                )
                storedVersion++
                poster = library.poster(account, kind, title)
            }
            // Waiting inside foreground would prevent the idle pass from repairing the cover.
            if (poster == null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (poster == null) poster = library.lastArtwork.awaitRecoveredPoster(kind, title.id) {
                    library.poster(account, kind, title)
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { if (info == null) failure = true }
    }
    val readSaved = (active && filtersVisible) || (listing && filters.active)
    LaunchedEffect(readSaved, titles, storedVersion) {
        if (readSaved && (saved?.source !== titles.items || saved?.version != storedVersion)) {
            saved = SavedDetails(titles.items, storedVersion, library.saved(account, kind, titles.items))
        }
    }

    val collapsed = destination.collapsed
    val categories = destination.categories
    val visibleCategories = remember(categories, collapsed, shelves) { withShelves(categories.visible(collapsed), shelves) }
    val positions = remember(visibleCategories) {
        buildMap { visibleCategories.forEachIndexed { index, entry -> put(categoryKey(entry), index) } }
    }
    fun categoryTarget(): DemandTarget? {
        val selected = group ?: return null
        val prefix = LiveLabels.providerPrefix(selected.name) ?: "Other"
        val id = if (shelf == null && selected.id != ALL_DEMAND && prefix in destination.collapsed) "prefix:$prefix" else selected.id
        val key = categoryId(id)
        return positions[key]?.let { DemandTarget(Pane.Categories, it, key) }
    }

    fun openTitles() {
        val origin = series?.let { shown ->
            val row = destination.seriesRow
            if (result.getOrNull(row)?.id == shown.id) DemandTarget(Pane.Main, row, titleId(shown.id)) else null
        }
        destination.closeSeries()
        focus.main = null
        request = origin ?: categoryTarget()
    }

    var shortcutOrigin by remember { mutableStateOf<DemandTarget?>(null) }
    fun closeSearch() {
        editingSearch = false
        request = shortcutOrigin ?: categoryTarget()
        shortcutOrigin = null
    }

    fun closePrompt() {
        request = prompt?.second
        prompt = null
    }

    fun closeFilters() {
        filtersVisible = false
        request = shortcutOrigin ?: categoryTarget()
        shortcutOrigin = null
    }

    LaunchedEffect(active, command) {
        if (!active || command == null) return@LaunchedEffect
        consumeCommand()
        if (!interactive) return@LaunchedEffect
        if (command == "Settings") {
            openSettings()
            return@LaunchedEffect
        }
        if (command != "Search" && command != "Filters") return@LaunchedEffect
        val origin = scene.focused?.item ?: scene.lastConfirmed?.item
        shortcutOrigin = if (focus.atTabs || origin == null) null else {
            positions[origin]?.let { DemandTarget(Pane.Categories, it, origin) }
                ?: focus.main?.takeIf { it.id == origin }
        }
        focus.atTabs = false
        request = null
        if (command == "Search") editingSearch = true else {
            storedVersion++
            draft.value = filters
            visitedFilters = true
            filtersVisible = true
        }
    }

    BackHandler(active && (editingSearch || series != null || prompt != null || filtersVisible)) {
        when {
            prompt != null -> closePrompt()
            filtersVisible -> closeFilters()
            editingSearch && ime.getBottom(density) > 0 -> keyboard?.hide()
            editingSearch -> closeSearch()
            else -> openTitles()
        }
    }

    val categoryRows = if (groups is DemandLoad.Ready && groups.items.isEmpty()) {
        demandRows(prefix = listOf(FixedDemandRow(RETRY_GROUPS, DemandRow("Reload categories", mark = Mark.Right) {
            destination.retryGroups()
        })))
    } else if (groups.showsRetry) {
        demandRows(prefix = listOf(retryRow(RETRY_GROUPS, "Retry categories", groups, destination::retryGroups)))
    } else {
        demandRows(visibleCategories, "category", ::categoryKey, positions = positions) { entry, _ -> when (entry) {
            is LiveCategoryEntry.Heading -> DemandRow(entry.title, heading = true,
                mark = if (entry.title in collapsed) Mark.Right else Mark.Down) {
                destination.toggleSection(entry.title)
            }
            is LiveCategoryEntry.Category -> {
                val selected = entry.group.id == group?.id
                DemandRow(categoryLabel(entry.group.name), selected = selected) {
                    if (selected && series != null) openTitles()
                    else if (selected && shelf != null) {
                        if (source.showsRetry) destination.retryTitles()
                        focus.main = null
                        attempt++
                    }
                    else if (selected && titles.showsRetry) destination.retryTitles()
                    else if (!selected) {
                        request = null
                        focus.main = null
                        attempt = 0
                        shelfId = entry.group.id.takeIf { it in shelves }
                        destination.setSearch("")
                        destination.selectGroup(if (shelfId == null) entry.group.id else ALL_DEMAND)
                    }
                }
            }
        } }
    }

    val mainRows = when {
        series != null -> demandRows(
            episodes.items, "episode", { episodeId(it.id) },
            prefix = buildList {
                add(FixedDemandRow(BACK_TO_TITLES, DemandRow("Back to series titles", mark = Mark.Left) { openTitles() }))
                if (episodes is DemandLoad.Ready) add(FixedDemandRow("refresh-episodes",
                    DemandRow(if (refreshing) "Refreshing episodes…" else "Refresh episodes", mark = Mark.Download) {
                        refreshMiss = false
                        refreshing = true
                    }))
                if (episodes.showsRetry) add(retryRow(RETRY_EPISODES, "Retry episodes", episodes) {
                    destination.retryEpisodes()
                    request = DemandTarget(Pane.Main, 0, BACK_TO_TITLES)
                })
            },
        ) { episode, _ ->
            DemandRow(displayTitle(episode.name).label, mark = Mark.Play, detail = episodePosition(episode)) { origin ->
                playOrigin = origin
                onPlay(displayTitle(episode.name).label, episode.id, episode.extension, true,
                    syncIdentity(series.name, info.takeIf { lastPrompt?.id == series.id }, destination.syncSourceAllowed(series.id), episode))
            }
        }
        group != null -> demandRows(
            if (browsePage && !titles.showsRetry && result.size > limit) result.subList(0, limit) else result, "title", { titleId(it.id) },
            suffix = if (shelf == null && titles.showsRetry) retryRow(RETRY_TITLES, "Retry titles", titles) {
                destination.retryTitles()
                request = categoryTarget()
            } else null,
        ) { title, _ ->
            DemandRow(title.name, detail = gridData?.notes?.get(title.id)?.let { item ->
                listOfNotNull(item.season?.let { "S$it E${item.episode}" }, item.note.takeIf(String::isNotBlank))
                    .joinToString(" · ").ifBlank { null }
            }, title = title) { origin ->
                lastPrompt = title
                info = null
                poster = null
                failure = false
                prompt = title to origin
            }
        }
        else -> demandRows()
    }

    // Keep provider order, but land on the exact episode when a personal list specifies one.
    LaunchedEffect(series, episodes, shelf) {
        val item = gridData?.notes?.get(series?.id) ?: return@LaunchedEffect
        if (item.season == null || item.episode == null || episodes !is DemandLoad.Ready) return@LaunchedEffect
        val index = episodes.items.indexOfFirst { it.coordinatesTrusted && it.season == item.season && it.number == item.episode }
        if (index >= 0) request = mainRows.target(Pane.Main, index + 2)
    }

    LaunchedEffect(interactive, session, sceneId) {
        if (!interactive) return@LaunchedEffect
        if (playOrigin != null) {
            request = playOrigin
            playOrigin = null
        } else if (request == null) session.focusBridge.enterScene(sceneId)
    }
    LaunchedEffect(interactive, groups) {
        val previous = scene.lastConfirmed?.item
        if (interactive && groups is DemandLoad.Ready && !focus.atTabs &&
            ((previous == RETRY_GROUPS && groups.items.isNotEmpty()) ||
                (previous?.startsWith(CATEGORY_PREFIX) == true && categoryRows.indexOf(previous) == -1))) {
            request = categoryRows.target(Pane.Categories, 0)
        }
    }
    // Observe the pending focus in a small restart scope, not the entire browser.
    FocusRequest {
        LaunchedEffect(interactive, request, categoryList, mainList) {
            if (!interactive) return@LaunchedEffect
            val target = request ?: return@LaunchedEffect
            val rows = if (target.pane == Pane.Categories) categoryRows else mainRows
            val list = if (target.pane == Pane.Categories) categoryList else mainList
            if (rows.matches(target)) focus.reveal(target, list)
            if (scene.focused == null) session.focusBridge.enterScene(sceneId)
            if (request == target) request = null
        }
    }

    fun move(target: DemandTarget, list: LazyListState) {
        if (focus.focusVisible(target, list)) request = null else request = target
    }

    val keys = Modifier.onPreviewKeyEvent { event ->
        if (!interactive) return@onPreviewKeyEvent false
        // During a burst the previous key may still be bringing an off-screen row into view.
        val pendingCard = request?.takeIf { it.isCard && series == null && mainRows.matches(it) }
        val id = pendingCard?.id ?: scene.focused?.item ?: return@onPreviewKeyEvent false
        val leftPane = id == RETRY_GROUPS || id.startsWith(CATEGORY_PREFIX)
        val rows = if (leftPane) categoryRows else mainRows
        val list = if (leftPane) categoryList else mainList
        val grid = !leftPane && series == null
        val index = if (grid) pendingCard?.index ?: focus.main?.takeIf { it.id == id }?.index
            else list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.index
        if (index == null) return@onPreviewKeyEvent false
        val from = DemandTarget(if (leftPane) Pane.Categories else Pane.Main, index, id)
        if (!rows.matches(from)) return@onPreviewKeyEvent false
        val direction = event.key
        if (direction != Key.DirectionUp && direction != Key.DirectionDown &&
            direction != Key.DirectionLeft && direction != Key.DirectionRight) return@onPreviewKeyEvent false
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
        if (grid) {
            covers.onInput()
            if (browsePage && direction == Key.DirectionDown && index + 2 * COLUMNS >= limit && (result.size > limit || titles is DemandLoad.Partial) && !titles.showsRetry) {
                limit += pageSize
            }
        }
        when (direction) {
            Key.DirectionUp, Key.DirectionDown -> {
                val stride = if (grid) COLUMNS else 1
                val nextIndex = if (direction == Key.DirectionUp) index - stride
                    else if (grid && index / COLUMNS < (rows.size - 1) / COLUMNS) minOf(index + stride, rows.size - 1)
                    else index + stride
                val next = rows.target(from.pane, nextIndex)
                if (direction == Key.DirectionUp && next == null) {
                    request = null
                    val moved = keyNavUp()
                    if (moved) focus.atTabs = true
                    return@onPreviewKeyEvent moved
                }
                next?.let { move(it, list) }
            }
            Key.DirectionRight -> if (leftPane) {
                val target = focus.main?.takeIf(mainRows::matches)
                    ?: mainRows.target(Pane.Main, 0)
                target?.let { move(it, mainList) }
            } else if (grid && index % COLUMNS != COLUMNS - 1) {
                rows.target(Pane.Main, index + 1)?.let { move(it, list) }
            }
            Key.DirectionLeft -> if (grid && index % COLUMNS != 0) {
                rows.target(Pane.Main, index - 1)?.let { move(it, list) }
            } else if (!leftPane) {
                categoryTarget()?.let { move(it, categoryList) }
            }
        }
        true
    }

    TvScene(session, scene, modifier.then(keys)) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(48.u)) {
            DemandColumn(
                "CATEGORIES", kind.name.uppercase(Locale.ROOT), demandStatus(groups, "categories", "No categories available"),
                categoryRows, Pane.Categories, categoryList, focus, interactive, Modifier.width(435.u),
            )
            val status = when {
                series != null && refreshMiss -> "No updated episodes available. Try Refresh episodes again."
                series != null -> demandStatus(episodes, "episodes", "No episodes available")
                group == null && groups.items.isNotEmpty() -> "Choose a category"
                group == null -> null
                gridData?.message != null -> gridData.message
                titles.showsRetry -> "${demandStatus(titles, "titles", "")} · OK on selected category to retry"
                filters.active && titles is DemandLoad.Ready && saved == null -> "Reading saved details…"
                pending && titles is DemandLoad.Ready -> "Matching titles…"
                filters.active && titles is DemandLoad.Ready && result.isEmpty() -> "No titles match these saved filters"
                query.isNotEmpty() && titles is DemandLoad.Ready && result.isEmpty() -> "No titles match your search"
                browsePage && titles is DemandLoad.Partial && result.size >= limit -> "Scroll for more"
                else -> demandStatus(titles, "titles", "No titles in this category")
            }
            if (series != null) {
                DemandColumn(displayTitle(series.name).label, null, status, mainRows, Pane.Main, mainList, focus, interactive, Modifier.weight(1f))
            } else {
                val heading = buildString {
                    append(group?.name?.let(::categoryLabel) ?: kind.name)
                    if (query.isNotEmpty()) append(" · $query")
                    if (filters.active) append(" · Filtered")
                }
                PosterGrid(covers, heading, result.size, status, mainRows, titleList, focus, interactive,
                    Modifier.weight(1f), account, kind, api, library)
            }
        }
    }
    if (active && editingSearch) DemandSearch(sceneId, query, session, modifier, { value ->
        destination.closeSeries()
        shortcutOrigin = null
        destination.setSearch(value)
        focus.main = null
        closeSearch()
    }, ::closeSearch)
    if (active) lastPrompt?.let { title ->
        TitleDetailSheet("$sceneId-detail", session, prompt != null, title, info, poster,
            if (failure) "Couldn’t load title details." else "Loading title details…".takeIf { info == null },
            if (isMovie) "Watch" else "Episodes", if (failure) ({ retry++ }) else null, play = play@{
                val origin = prompt?.second ?: return@play
                prompt = null
                if (isMovie) {
                    playOrigin = origin
                    onPlay(displayTitle(title.name).label, title.id, title.extension, false,
                        syncIdentity(title.name, info, destination.syncSourceAllowed(title.id)))
                } else {
                    destination.openSeries(title, origin.index)
                    focus.main = null
                    request = DemandTarget(Pane.Main, 0, BACK_TO_TITLES)
                }
            }, close = ::closePrompt)
    }
    if (active && visitedFilters) {
        // Freeze at dismissal for the exit animation; don't rebuild hidden options on each page.
        val closingDetails = remember(filtersVisible, group?.id) { if (filtersVisible) null else saved }
        DemandFilters("$sceneId-filters", session, filtersVisible, draft, if (filtersVisible) saved else closingDetails,
            apply = {
                destination.closeSeries()
                shortcutOrigin = null
                focus.main = null
                filters = draft.value
                closeFilters()
            }, close = ::closeFilters)
    }
}

@Composable
private fun DemandFilters(
    id: String, session: TvWindowSession, visible: Boolean, draft: MutableState<TitleFilters>, details: SavedDetails?,
    apply: () -> Unit, close: () -> Unit,
) {
    TitleFilterSheet(id, session, visible, draft.value, details?.items,
        change = { draft.value = it }, apply = apply, close = close)
}

// Identity keys prevent Compose from comparing whole metadata maps on the main thread.
private class SavedDetails(val source: List<DemandTitle>, val version: Int, val items: Map<String, TitleMetadata>)
private class DemandMatches(val source: List<DemandTitle>, val details: SavedDetails?, val rows: List<DemandTitle>)

@Composable
private fun demandResults(
    listing: Boolean, titles: DemandLoad<DemandTitle>, query: String, filters: TitleFilters, saved: SavedDetails?,
    languages: dev.gregory.lumenlive.xtream.BrowseLanguages,
): DemandMatches? {
    if (query.isEmpty() && !filters.active) return DemandMatches(titles.items, null, titles.items)
    var result by remember(query, filters, languages) { mutableStateOf<DemandMatches?>(null) }
    val details = saved.takeIf { filters.active }
    if (listing && (!filters.active || details?.source === titles.items)) {
        LaunchedEffect(titles, query, filters, details, languages) {
            if (result?.source === titles.items && result?.details === details) return@LaunchedEffect
            val rows = withContext(Dispatchers.Default) {
                val matches = matchingDemandTitles(titles.items, query, languages)
                if (details == null) matches else filters.apply(matches, details.items)
            }
            result = DemandMatches(titles.items, details, rows)
        }
    }
    return result
}

@Composable
private fun PosterGrid(
    covers: GridCovers, heading: String, count: Int, status: String?, rows: DemandRows, list: LazyListState,
    focus: DemandFocus, interactive: Boolean, modifier: Modifier,
    account: Account, kind: DemandKind, api: XtreamClient, library: TitleLibrary,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(rows)
    val height = with(LocalDensity.current) { 244.u.roundToPx() }
    // Warm only existing local art beyond the viewport. Never start speculative network work.
    if (interactive) LaunchedEffect(covers, list, lifecycle, height) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { list.firstVisibleItemIndex to latest.let { if (it.size > 0) it.id(0) else null } }.collectLatest { (first, _) ->
                if (first == 0) return@collectLatest
                delay(420)
                for (index in (first + 3) * COLUMNS until (first + 6) * COLUMNS) {
                    if (index >= latest.size) break
                    val title = latest.row(index).title ?: continue
                    covers.obtain(title.id, speculative = true) {
                        library.recoveredCover(account, kind, title, height)
                    }
                }
            }
        }
    }
    Column(modifier.fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().height(60.u).padding(horizontal = 32.u),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.u)) {
            Box(Modifier.weight(1f, fill = false)) { Label(heading, 34, white, true) }
            Label(remember(count) { if (count == 1) "1 TITLE" else String.format(Locale.US, "%,d TITLES", count) }, 18, mint, true, 2f)
            if (status != null && count != 0) {
                Box(Modifier.testTag("demand-title-status").semantics { liveRegion = LiveRegionMode.Polite }) {
                    Label(status, 18, dim)
                }
            }
        }
        if (status != null && count == 0) {
            Box(Modifier.padding(horizontal = 32.u, vertical = 24.u).testTag("demand-title-status")
                .semantics { liveRegion = LiveRegionMode.Polite }) { Label(status, 26, white, true) }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("demand-titles"), state = list) {
            items((rows.size + COLUMNS - 1) / COLUMNS, key = { rows.id(it * COLUMNS) }, contentType = { "posters" }) { line ->
                val visible = remember(list, line) {
                    derivedStateOf {
                        val layout = list.layoutInfo
                        layout.visibleItemsInfo.any {
                            it.index == line && it.offset < layout.viewportEndOffset - 1 && it.offset + it.size > 1
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().fillParentMaxHeight(1f / 3f).padding(start = 36.u, end = 36.u, top = 14.u, bottom = 4.u),
                    horizontalArrangement = Arrangement.spacedBy(14.u)) {
                    repeat(COLUMNS) { column ->
                        val index = line * COLUMNS + column
                        val target = rows.target(Pane.Main, index)
                        if (target == null) Spacer(Modifier.weight(1f)) else key(target.id) {
                            // Progressive All updates replace the row factory, but unchanged
                            // title cards keep the same selection state and display data.
                            val current = rows.row(index)
                            val row = if (current.title == null) current else remember(target, current.title, current.detail, covers) { current }
                            PosterCell(target, row, account, kind, api, library, interactive, visible,
                                list, line, covers, focus, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun FocusRequest(content: @Composable () -> Unit) { content() }

@Composable
private fun PosterCell(
    target: DemandTarget, row: DemandRow, account: Account, kind: DemandKind,
    api: XtreamClient, library: TitleLibrary, interactive: Boolean, visible: State<Boolean>,
    list: LazyListState, line: Int, covers: GridCovers, focus: DemandFocus, modifier: Modifier,
) {
    Column(modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
        val cover = row.title?.let { title ->
            rememberCover(title, account, kind, api, library, interactive, visible, list, line, covers)
        }
        val display = remember(covers, row.label) { covers.labels.get(row.label)!! }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Poster(target, row, cover, focus, interactive, listOfNotNull(display.label, row.detail).joinToString(", "),
                Modifier.aspectRatio(3f / 5f, matchHeightConstraintsFirst = true))
        }
        Box(Modifier.fillMaxWidth().height(60.u).padding(top = 11.u), contentAlignment = Alignment.TopCenter) {
            if (row.detail != null) Box(Modifier.padding(top = 23.u)) { Label(row.detail, 16, mint) }
            BasicText(display.title, maxLines = if (row.detail == null) 2 else 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = TextStyle(color = white, fontSize = 20.tsp, lineHeight = 22.tsp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        }
    }
}

// One viewport, one queue. Reversing direction can reuse the previous rows without disk or GPU work.
private class GridCovers {
    val labels = object : android.util.LruCache<String, DisplayTitle>(128) {
        override fun create(key: String) = displayTitle(key)
    }
    private var resumeAt = 0L
    fun onInput() { resumeAt = android.os.SystemClock.uptimeMillis() + 160L }
    private suspend fun yieldToInput() {
        while (true) {
            val remaining = resumeAt - android.os.SystemClock.uptimeMillis()
            if (remaining <= 0) return
            delay(remaining)
        }
    }
    private val frame = Mutex()
    private class Entry(val lock: Mutex = Mutex(), var users: Int = 0)
    private val loads = mutableMapOf<String, Entry>()
    private var visibleLoads = 0

    // All callers are main-thread effects. A speculative miss never suppresses a real fetch.
    suspend fun obtain(id: String, speculative: Boolean = false, load: suspend () -> Bitmap?): Bitmap? {
        cached.get(id)?.let { return it }
        if (speculative) {
            while (visibleLoads > 0) delay(64)
            cached.get(id)?.let { return it }
        }
        val entry = loads.getOrPut(id) { Entry() }
        entry.users++
        if (!speculative) visibleLoads++
        try {
            return entry.lock.withLock {
                cached.get(id)?.let { return it }
                yieldToInput()
                val bitmap = try { load() }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { null } ?: return null
                // Keep decoded art private until its upload slot; a cancelled cell is not a cache hit.
                frame.withLock {
                    do {
                        yieldToInput()
                        val prepared = withFrameNanos {
                            if (android.os.SystemClock.uptimeMillis() < resumeAt) false else {
                                bitmap.prepareToDraw()
                                cached.put(id, bitmap)
                                true
                            }
                        }
                    } while (!prepared)
                }
                bitmap
            }
        } finally {
            if (!speculative) visibleLoads--
            if (--entry.users == 0) loads.remove(id)
        }
    }

    val cached = object : android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
}

@Composable
private fun rememberCover(
    title: DemandTitle, account: Account, kind: DemandKind, api: XtreamClient, library: TitleLibrary,
    active: Boolean, visible: State<Boolean>, list: LazyListState, line: Int, covers: GridCovers,
): Bitmap? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val cardHeight = with(LocalDensity.current) { 244.u.roundToPx() }
    var image by remember(title, covers, cardHeight) { mutableStateOf<Bitmap?>(covers.cached.get(title.id)) }
    if (active && image == null && visible.value) LaunchedEffect(title, library, lifecycle, cardHeight) {
        covers.cached.get(title.id)?.let { image = it; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Don't start network requests for rows passing through on key repeat.
            delay(80L + 32L * (line - list.firstVisibleItemIndex).coerceIn(0, 2))
            val first = covers.obtain(title.id) { library.visiblePoster(api, account, kind, title, cardHeight) }
            image = first ?: library.lastArtwork.awaitRecoveredPoster(kind, title.id) {
                covers.obtain(title.id) { library.recoveredCover(account, kind, title, cardHeight) }
            }
        }
    }
    return image
}

@Composable
private fun Poster(
    target: DemandTarget, row: DemandRow, cover: Bitmap?, focus: DemandFocus, interactive: Boolean, spoken: String, modifier: Modifier,
) {
    val curve = 12.u
    val shape = RoundedCornerShape(curve)
    val edge = 4.u
    TvMotionItem(target.id, modifier.focusProperties { canFocus = interactive }.attachDemandFocus(target, focus)
        .testTag(target.id).semantics { contentDescription = spoken },
        focusEligible = interactive, activationEnabled = interactive && row.enabled, onSelect = { row.select(target) }) { motion ->
        Box(Modifier.fillMaxSize().tvFocusLift(motion, liftBy = .012f).drawWithCache {
            val pad = edge.toPx()
            val corner = CornerRadius(curve.toPx() + pad)
            val origin = Offset(-pad, -pad)
            val bounds = Size(size.width + pad * 2, size.height + pad * 2)
            val rim = Stroke(pad)
            val halo = List(3) { Stroke(pad * (2 + it)) }
            onDrawWithContent {
                if (motion.lift > 0f) halo.forEach {
                    drawRoundRect(cream, origin, bounds, corner, it, .095f * motion.lift)
                }
                drawContent()
                if (motion.focused) drawRoundRect(cream, origin, bounds, corner, rim)
            }
        }.clip(shape).background(ink).border(1.u, line, shape), contentAlignment = Alignment.Center) {
            if (cover != null) {
                val art = remember(cover) { cover.asImageBitmap() }
                Image(art, null, Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low)
            } else Icon(row.mark ?: Mark.Play, 34, dim)
        }
    }
}

@Composable
private fun DemandColumn(
    heading: String,
    subtitle: String?,
    status: String?,
    rows: DemandRows,
    pane: Pane,
    list: LazyListState,
    focus: DemandFocus,
    interactive: Boolean,
    modifier: Modifier,
) {
    val category = pane == Pane.Categories
    Column(modifier.fillMaxHeight()) {
        if (category) {
            Box(Modifier.height(70.u), contentAlignment = Alignment.CenterStart) { Heading(heading) }
            Box(Modifier.height(46.u).padding(start = 20.u), contentAlignment = Alignment.CenterStart) {
                Label(subtitle.orEmpty(), 20, mint, true, 2f)
            }
        } else BrowseTitle("EPISODES", heading, null, Modifier.padding(12.u))
        if (status != null) {
            val tag = if (category) "demand-category-status" else "demand-title-status"
            Box(Modifier.height(43.u).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }) {
                Label(status, 18, dim)
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag(if (category) "demand-categories" else "demand-titles"),
            state = list,
            contentPadding = PaddingValues(horizontal = if (category) 9.u else 37.u, vertical = 10.u),
            verticalArrangement = Arrangement.spacedBy(if (category) 6.u else 9.u),
        ) {
            items(rows.size, key = rows.id, contentType = rows.type) { index ->
                val target = DemandTarget(pane, index, rows.id(index))
                val row = rows.row(index)
                DemandRowView(target, row, focus, interactive, category)
            }
        }
    }
}

@Composable
private fun DemandRowView(target: DemandTarget, row: DemandRow, focus: DemandFocus, interactive: Boolean, category: Boolean) {
    val modifier = Modifier.fillMaxWidth().height(if (category) 52.u else 61.u)
        .focusProperties { canFocus = interactive }
        .attachDemandFocus(target, focus)
        .then(if (category) Modifier.semantics { selected = row.selected } else Modifier)
    Spot(target.id, modifier, fill = if (category) clear else panel, radius = 9,
        description = listOfNotNull(row.detail, row.label).joinToString(", "),
        enabled = interactive && row.enabled, action = { row.select(target) }) {
        Row(Modifier.fillMaxSize().then(if (category) Modifier.railSelection(row.selected) else Modifier)
            .padding(start = if (category && !row.heading && target.id != categoryId(ALL_DEMAND) && !target.id.startsWith("${CATEGORY_PREFIX}shelf:")) 42.u else 17.u, end = 8.u), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.u)) {
            if (row.heading) Icon(Mark.Folder, 23, mint)
            if (row.detail != null) Box(Modifier.width(96.u)) { Label(row.detail, 17, mint, true) }
            Box(Modifier.weight(1f)) {
                BasicText(row.label, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = TextStyle(color = if (row.selected) cream else white, fontSize = if (category) 21.tsp else 23.tsp,
                        lineHeight = if (category) 23.tsp else 26.tsp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
            }
            row.mark?.let { Icon(it, 19, dim) }
        }
    }
}

@Composable
private fun DemandSearch(
    sceneId: String, query: String, session: TvWindowSession, modifier: Modifier,
    apply: (String) -> Unit, close: () -> Unit,
) {
    val text = remember { TextFieldState(query) }
    val keyboard = LocalSoftwareKeyboardController.current
    val requesters = remember { List(if (query.isEmpty()) 3 else 4) { FocusRequester() } }
    var focused by remember { mutableIntStateOf(0) }
    var fieldFocused by remember { mutableStateOf(false) }
    val id = "$sceneId-search"
    val scene = rememberSaveableTvSceneState(id, TvFocusAddress(id, "main", "demand-search-apply"))
    LaunchedEffect(id) {
        // Wait for the scene and text input session, not just the focus request being accepted.
        repeat(3) {
            if (!fieldFocused) {
                withFrameNanos { }
                requesters[0].requestFocus()
            }
        }
        if (withTimeoutOrNull(500) { snapshotFlow { fieldFocused }.first { it } } == true) {
            withFrameNanos { }
            if (fieldFocused) keyboard?.show()
        }
    }
    fun select(index: Int) = Modifier.focusRequester(requesters[index]).onFocusChanged { if (it.isFocused) focused = index }
    TvScene(session, scene, modifier.onPreviewKeyEvent { event ->
        val delta = when (event.key) {
            Key.DirectionDown -> 1
            Key.DirectionUp -> -1
            else -> return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown) requesters[(focused + delta).coerceIn(0, requesters.lastIndex)].requestFocus()
        true
    }) {
        Box(Modifier.fillMaxSize().background(ink.copy(alpha = .84f)), contentAlignment = Alignment.Center) {
            Column(BrushPanel(Modifier.width(760.u), 24).padding(34.u),
                verticalArrangement = Arrangement.spacedBy(16.u)) {
                Heading("SEARCH TITLES")
                Label("Search within the selected category", 20, dim)
                val shape = RoundedCornerShape(12.u)
                BasicTextField(
                    state = text,
                    modifier = select(0).onFocusChanged { fieldFocused = it.isFocused }
                        .fillMaxWidth().testTag("demand-search-field")
                        .semantics { contentDescription = "Title search" }
                        .onPreviewKeyEvent { event ->
                            if (event.key != Key.DirectionCenter && event.key != Key.Enter) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) keyboard?.show()
                            true
                        }
                        .background(ink, shape).border(if (focused == 0) 2.u else 1.dp, if (focused == 0) cream else line, shape)
                        .padding(horizontal = 17.u, vertical = 12.u),
                    textStyle = TextStyle(color = white, fontSize = 24.tsp),
                    cursorBrush = SolidColor(mint),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    // Compose skips starting the IME input session on focus when this is false.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, showKeyboardOnFocus = true),
                    onKeyboardAction = { keyboard?.hide(); apply(text.text.toString()) },
                )
                Action("demand-search-apply", "Find titles", primary = true, modifier = select(1)) {
                    keyboard?.hide()
                    apply(text.text.toString())
                }
                if (query.isNotEmpty()) Action("demand-clear-search", "Clear search", modifier = select(2)) {
                    keyboard?.hide()
                    apply("")
                }
                Action("demand-search-cancel", "Cancel", modifier = select(requesters.lastIndex)) { keyboard?.hide(); close() }
            }
        }
    }
}

private enum class Pane { Categories, Main }
private const val COLUMNS = 5
private data class DemandTarget(val pane: Pane, val index: Int, val id: String) {
    val isCard get() = id.startsWith(TITLE_PREFIX) || id == RETRY_TITLES
    val listIndex get() = if (isCard) index / COLUMNS else index
}
private class DemandFocus {
    val requests = mutableStateMapOf<String, FocusRequester>()
    var main: DemandTarget? = null
    var atTabs = false

    fun focusVisible(target: DemandTarget, list: LazyListState): Boolean =
        isVisible(target, list) && requests[target.id]?.requestFocus() == true

    suspend fun reveal(target: DemandTarget, list: LazyListState) {
        if (focusVisible(target, list)) return
        // Existing rows can scroll immediately. Only a newly attached list needs its first layout.
        if (list.layoutInfo.totalItemsCount == 0) withFrameNanos { }
        val overflow = overflowPx(target, list)
        when {
            overflow == null -> {
                // Keep the two preceding rows when stepping below the viewport.
                val anchor = if (target.isCard && target.listIndex > list.firstVisibleItemIndex)
                    (target.listIndex - 2).coerceAtLeast(0) else target.listIndex
                list.scrollToItem(anchor)
            }
            overflow != 0 -> list.scrollBy(overflow.toFloat())
        }
        if (focusVisible(target, list)) return
        withTimeoutOrNull(500) {
            snapshotFlow { requests[target.id] }.filterNotNull().first()
        } ?: return
        if (focusVisible(target, list)) return
        repeat(3) {
            withFrameNanos { }
            if (focusVisible(target, list)) return
        }
    }

    private fun isVisible(target: DemandTarget, list: LazyListState): Boolean = overflowPx(target, list) == 0

    private fun overflowPx(target: DemandTarget, list: LazyListState): Int? {
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == target.listIndex } ?: return null
        val above = item.offset - layout.viewportStartOffset - layout.beforeContentPadding
        val below = item.offset + item.size - layout.viewportEndOffset + layout.afterContentPadding
        // Rounding three equal-height rows can put the last edge one pixel outside.
        val tolerance = if (target.isCard) 1 else 0
        return when {
            above < -tolerance -> above
            below > tolerance -> below
            else -> 0
        }
    }
}

@Composable
private fun Modifier.attachDemandFocus(target: DemandTarget, focus: DemandFocus): Modifier {
    val requester = remember(target.id) { FocusRequester() }
    DisposableEffect(focus, target.id, requester) {
        focus.requests[target.id] = requester
        onDispose { if (focus.requests[target.id] == requester) focus.requests.remove(target.id) }
    }
    return focusRequester(requester).onFocusChanged {
        if (it.isFocused) {
            focus.atTabs = false
            if (target.pane == Pane.Main) focus.main = target
        }
    }
}

private fun categoryKey(entry: LiveCategoryEntry) = when (entry) {
    is LiveCategoryEntry.Heading -> categoryId("prefix:${entry.title}")
    is LiveCategoryEntry.Category -> categoryId(entry.group.id)
}

private class DemandRows(
    val size: Int, val id: (Int) -> String, val type: (Int) -> String, val row: (Int) -> DemandRow,
    private val positions: Map<String, Int>,
) {
    fun matches(target: DemandTarget): Boolean = target.index in 0 until size && id(target.index) == target.id
    fun indexOf(key: String): Int = positions[key] ?: -1
    fun target(pane: Pane, index: Int): DemandTarget? =
        if (index in 0 until size) DemandTarget(pane, index, id(index)) else null
}

private class DemandRow(
    val label: String, val detail: String? = null, val mark: Mark? = null, val selected: Boolean = false,
    val title: DemandTitle? = null, val enabled: Boolean = true, val heading: Boolean = false, val select: (DemandTarget) -> Unit,
)
private data class FixedDemandRow(val id: String, val row: DemandRow)

private fun <T> demandRows(
    entries: List<T>, type: String, key: (T) -> String, prefix: List<FixedDemandRow> = emptyList(),
    positions: Map<String, Int> = emptyMap(), suffix: FixedDemandRow? = null,
    row: (T, Int) -> DemandRow,
): DemandRows = DemandRows(
    prefix.size + entries.size + (if (suffix == null) 0 else 1),
    { i -> if (i == prefix.size + entries.size) requireNotNull(suffix).id else prefix.getOrNull(i)?.id ?: key(entries[i - prefix.size]) },
    { i -> if (i < prefix.size || i == prefix.size + entries.size) "action" else type },
    { i -> if (i == prefix.size + entries.size) requireNotNull(suffix).row else prefix.getOrNull(i)?.row ?: row(entries[i - prefix.size], i - prefix.size) },
    positions,
)

private fun demandRows(prefix: List<FixedDemandRow> = emptyList()): DemandRows =
    demandRows(emptyList<Nothing>(), "action", { error("No data rows") }, prefix) { _, _ -> error("No data rows") }

private fun retryRow(id: String, label: String, result: DemandLoad<*>, action: () -> Unit): FixedDemandRow =
    FixedDemandRow(id, DemandRow(if (result is DemandLoad.Waiting) "Retrying…" else label, mark = Mark.Right,
        enabled = result is DemandLoad.Failed || result is DemandLoad.Partial) { action() })

private fun demandStatus(load: DemandLoad<*>, label: String, empty: String): String? = when (load) {
    is DemandLoad.Waiting -> "Loading $label…"
    is DemandLoad.Failed -> listOfNotNull("Couldn't load $label", load.message).joinToString(". ")
    is DemandLoad.Partial -> if (load.failed) "Some categories unavailable" else "Loading more…"
    is DemandLoad.Ready -> empty.takeIf { load.items.isEmpty() }
}

private fun episodePosition(episode: DemandEpisode): String? {
    val season = episode.season.takeIf { it > 0 }?.let { "S$it" }
    val number = episode.number.takeIf { it > 0 }?.let { "E$it" }
    return if (season == null && number == null) null else listOfNotNull(season, number).joinToString(" ")
}

private const val CATEGORY_PREFIX = "demand-category:"
private fun categoryId(id: String) = "$CATEGORY_PREFIX$id"
private const val TITLE_PREFIX = "demand-title:"
private fun titleId(id: String) = "$TITLE_PREFIX$id"
private fun episodeId(id: String) = "demand-episode:$id"
private const val BACK_TO_TITLES = "demand-back-to-titles"
private const val RETRY_GROUPS = "demand-retry-categories"
private const val RETRY_TITLES = "demand-retry-titles"
private const val RETRY_EPISODES = "demand-retry-episodes"