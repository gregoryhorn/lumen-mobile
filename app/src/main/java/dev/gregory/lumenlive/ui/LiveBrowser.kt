package dev.gregory.lumenlive.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.liveStatus
import dev.gregory.lumenlive.guide.ChannelIndex
import dev.gregory.lumenlive.guide.isOn
import dev.gregory.lumenlive.guide.LiveCategories
import dev.gregory.lumenlive.guide.LiveCategoryEntry
import dev.gregory.lumenlive.guide.channelKey
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.hermes.tvui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.Normalizer

internal const val liveScene = "live-browser"

internal fun LazyListScope.liveCategoryItems(
    categories: LiveCategories,
    headingModifier: Modifier = Modifier.fillMaxWidth(),
    folded: List<String> = emptyList(),
    toggle: ((String) -> Unit)? = null,
    entries: List<LiveCategoryEntry> = categories.visibleEntries(folded),
    category: @Composable LazyItemScope.(Group) -> Unit,
) {
    items(entries, key = { entry ->
        when (entry) {
            is LiveCategoryEntry.Heading -> "prefix:${entry.title}"
            is LiveCategoryEntry.Category -> "category:${entry.group.id}"
        }
    }, contentType = { it is LiveCategoryEntry.Heading }) { entry ->
        when (entry) {
            is LiveCategoryEntry.Heading -> if (toggle == null) {
                Row(headingModifier.padding(12.u).semantics { heading() }) { Label(entry.title, 20, mint, true) }
            } else {
                val closed = entry.title in folded
                Spot("prefix:${entry.title}", headingModifier.heightIn(min = 62.u), clear, 14,
                    (if (closed) "Expand " else "Collapse ") + entry.title, action = { toggle(entry.title) }) {
                    Row(Modifier.fillMaxWidth().padding(start = 30.u, end = 18.u), verticalAlignment = Alignment.CenterVertically) {
                        Label(entry.title, 25, mint, true, 1f)
                        Spacer(Modifier.weight(1f))
                        Icon(if (closed) Mark.Right else Mark.Down, 30, mint)
                    }
                }
            }
            is LiveCategoryEntry.Category -> category(entry.group)
        }
    }
}

// The player owns its own one-channel request. Never replace it with a covered list.
@Composable internal fun liveScheduleClock(
    app: LiveController, lineup: ChannelIndex, scroll: LazyListState, active: Boolean,
): LongState {
    val clock = remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    if (!active) return clock
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(app) {
        onDispose { if (app.channel == null) app.loadVisible(emptyList()) }
    }
    LaunchedEffect(app, lifecycle, lineup, scroll) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            fun visibleRows(): List<Channel> {
                val layout = scroll.layoutInfo
                return layout.visibleItemsInfo.mapNotNull { row ->
                    if (row.offset >= layout.viewportEndOffset || row.offset + row.size <= layout.viewportStartOffset) null
                    else (row.key as? String)?.let(lineup::channel)
                }
            }
            fun refresh(rows: List<Channel>) {
                if (app.channel == null) app.loadVisible(rows)
            }
            clock.longValue = System.currentTimeMillis() / 1000
            launch {
                while (true) {
                    delay(30_000 - System.currentTimeMillis() % 30_000)
                    clock.longValue = System.currentTimeMillis() / 1000
                    refresh(visibleRows())
                }
            }
            try {
                // snapshotFlow suppresses equal lists as the same rows move by a few pixels.
                snapshotFlow { visibleRows() }.collect { refresh(it) }
            } finally {
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && app.channel == null) {
                    app.loadVisible(emptyList())
                }
            }
        }
    }
    return clock
}

// Provider labels often contain tiny Unicode superscripts. Render those runs at a
// readable secondary size without changing the name used for tuning or speech.
private val raisedTags = Regex("[ᴬ-ᵂ⁰¹²³⁴⁵⁶⁷⁸⁹]+")

@Composable private fun LiveName(name: String, size: Int, detailSize: Int, modifier: Modifier = Modifier) {
    val small = detailSize.tsp
    val text = remember(name, small) {
        buildAnnotatedString {
            var start = 0
            for (tag in raisedTags.findAll(name)) {
                append(name.substring(start, tag.range.first))
                withStyle(SpanStyle(fontSize = small)) {
                    append(Normalizer.normalize(tag.value, Normalizer.Form.NFKC))
                }
                start = tag.range.last + 1
            }
            append(name.substring(start))
        }
    }
    BasicText(text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = white, fontSize = size.tsp, fontWeight = FontWeight.Medium))
}

@Suppress("UNUSED_PARAMETER") // Guide and Search live in the shared toolbar.
@Composable internal fun LiveBrowser(
    app: LiveController,
    session: TvWindowSession,
    modifier: Modifier,
    active: Boolean,
    open: (Sheet) -> Unit,
    guide: () -> Unit,
    keyNavUp: () -> Boolean,
) {
    val categories = app.categories
    val lineup = app.guideChannels
    val channels = lineup.channels
    val status = liveStatus(channels.size, app.busy, app.message, categories.groups.isNotEmpty(),
        app.genres.isNotEmpty(), app.query.isNotEmpty())
    val initialIndex = lineup.positionOf(app.lastChannelInGroup) ?: 0
    val scroll = rememberLazyListState(initialIndex)
    val groupScroll = rememberLazyListState()
    val preferred = remember(lineup) { channels.getOrNull(initialIndex)?.let { channelKey(it.id) } }
    val state = rememberSaveableTvSceneState(liveScene, preferred?.let { TvFocusAddress(liveScene, "main", it) })
    val activeGroup = app.group
    var folded by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val shownCategories = remember(categories, folded) { categories.visibleEntries(folded) }
    val clock = liveScheduleClock(app, lineup, scroll, active)
    val loadMarks = rememberUpdatedState(active)
    LaunchedEffect(active, activeGroup, categories.entries, state, status.retry) {
        if (!active) return@LaunchedEffect
        val groupIndex = shownCategories.indexOfFirst { it is LiveCategoryEntry.Category && it.group.id == activeGroup }
        if (groupIndex >= 0 && groupScroll.layoutInfo.visibleItemsInfo.none { it.index == groupIndex }) {
            groupScroll.scrollToItem((groupIndex - 1).coerceAtLeast(0))
        }
        session.focusBridge.enterScene(liveScene)
    }
    LaunchedEffect(lineup, active) {
        if (active && channels.isNotEmpty() && scroll.layoutInfo.visibleItemsInfo.none { it.index == initialIndex }) {
            scroll.scrollToItem(initialIndex)
        }
    }
    // The first prefix is above the first channel. Don't let spatial focus move
    // diagonally into the rail when Up is meant to leave the browser.
    val browser = modifier.onPreviewKeyEvent { event ->
        event.key == Key.DirectionUp && event.type == KeyEventType.KeyDown &&
            app.query.isEmpty() && app.genres.isEmpty() && app.message == null && channels.isNotEmpty() &&
            state.focused?.item == channelKey(channels.first().id) && keyNavUp()
    }
    TvScene(session, state, browser, onUnconsumedDirection = { it == TvDirection.Up && keyNavUp() }) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(55.u)) {
            if (categories.groups.isNotEmpty()) Column(Modifier.width(435.u)) {
                Row(Modifier.fillMaxWidth().padding(start = 6.u, end = 12.u, top = 22.u, bottom = 25.u),
                    verticalAlignment = Alignment.CenterVertically) {
                    Heading("CATEGORIES")
                    Spacer(Modifier.weight(1f))
                    CategoryRange(groupScroll)
                }
                LazyColumn(state = groupScroll, contentPadding = PaddingValues(vertical = 5.u)) {
                    liveCategoryItems(categories, folded = folded, entries = shownCategories, toggle = { prefix ->
                        folded = if (prefix in folded) folded - prefix else folded + prefix
                    }) { group ->
                        val current = group.id == activeGroup
                        Spot("live-category:${group.id}", Modifier.fillMaxWidth().heightIn(min = 52.u)
                            .padding(start = 39.u).semantics { selected = current },
                            clear, 12, "Category ${group.name}", action = { app.selectGroup(group.id) }) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.u).railSelection(current)
                                .padding(start = 28.u, end = 6.u), verticalAlignment = Alignment.CenterVertically) {
                                LiveName(group.name, 24, 20)
                            }
                        }
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 108.u), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.u)) {
                    Column(Modifier.weight(1f).semantics { heading() }.padding(top = 12.u)) {
                        Label(status.heading, 19, mint, true, 2f)
                        LiveName(app.groupName ?: "Live TV", 44, 30)
                    }
                    if (app.genres.isNotEmpty()) {
                        val tags = app.genres.joinToString(" · ")
                        Action("Live genres", if (app.genres.size <= 2) tags else "${app.genres.size} genres", true,
                            modifier = Modifier.width(300.u)) { open(Sheet.Groups) }
                    }
                    if (app.query.isNotEmpty()) {
                        Box(Modifier.widthIn(max = 400.u)) { Label("Search: ${app.query}", 22, dim) }
                        Action("Clear live search", "Clear search") { app.search() }
                    }
                }
                if (status.message != null) {
                    Label(status.message, 25, dim)
                    Spacer(Modifier.height(14.u))
                    if (status.retry) Action("Retry live category", "Retry") { app.retryChannels() }
                }
                // At 1080p: 108 header + 6 inset + 15 × 46 rows + 14 × 5 gaps + 4 inset.
                LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(5.u),
                    contentPadding = PaddingValues(top = 6.u, bottom = 4.u)) {
                    itemsIndexed(channels, key = { _, station -> station.id }, contentType = { _, _ -> "channel" }) { _, station ->
                        val showState = remember(app, station.id, clock) {
                            derivedStateOf(structuralEqualityPolicy()) {
                                val now = clock.longValue
                                app.schedules[station.id]?.firstOrNull { it.isOn(now) }?.title
                            }
                        }
                        val show = showState.value
                        Spot(channelKey(station.id), Modifier.fillMaxWidth().heightIn(min = 46.u), Color(0xff0c1012), 11,
                            "Tune ${station.name}", action = { app.watch(station, channelKey(station.id), lineup) }) {
                            Row(Modifier.fillMaxWidth().padding(start = 20.u, end = 14.u, top = 3.u, bottom = 3.u),
                                verticalAlignment = Alignment.CenterVertically) {
                                ChannelBadge(station.name, loadMarks)
                                Spacer(Modifier.width(42.u))
                                LiveName(station.name, 25, 19, Modifier.weight(.56f))
                                if (show == null) {
                                    Box(Modifier.weight(.44f).padding(start = 12.u)) { Label("No listing", 20, dim) }
                                } else Row(Modifier.weight(.44f).padding(start = 12.u),
                                    horizontalArrangement = Arrangement.spacedBy(14.u), verticalAlignment = Alignment.CenterVertically) {
                                    Label("NOW", 17, mint, true, 1f)
                                    Label(show, 22, white)
                                }
                                Spacer(Modifier.width(20.u))
                                Icon(Mark.Play, 26, mint)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun CategoryRange(scroll: LazyListState) {
    val range by remember(scroll) { derivedStateOf {
        val layout = scroll.layoutInfo
        val rows = layout.visibleItemsInfo
        if (rows.isEmpty() || (!scroll.canScrollBackward && !scroll.canScrollForward)) null
        else "${rows.first().index + 1}–${rows.last().index + 1} / ${layout.totalItemsCount}"
    } }
    range?.let { Label(it, 20, dim) }
}
