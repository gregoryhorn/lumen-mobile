package dev.gregory.lumenlive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import dev.gregory.lumenlive.R
import androidx.compose.ui.text.font.FontStyle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.guide.*
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Program
import dev.hermes.tvui.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface Sheet {
    data object Groups : Sheet
    data object Categories : Sheet
    data object Search : Sheet
    data object Settings : Sheet
    data object Trakt : Sheet
    data object SignOut : Sheet
    data class Programme(val channel: Channel, val program: Program, val origin: String, val lineup: ChannelIndex) : Sheet
}

@Composable internal fun Guide(
    app: LiveController, session: TvWindowSession, active: Boolean, backToLive: () -> Unit, open: (Sheet) -> Unit,
) {
    val lineup = app.guideChannels
    val channels = lineup.channels
    val returnKey = app.returnKey
    val returnChannel = remember(returnKey) { channelFromKey(returnKey) }
    val startChannel = lineup.positionOf(returnChannel ?: app.lastChannelInGroup) ?: 0
    val list = rememberLazyListState(startChannel)
    val now by liveScheduleClock(app, lineup, list, active)
    val loadMarks = rememberUpdatedState(active)
    var page by remember(lineup) { mutableIntStateOf(0) }
    val from = now / HALF_HOUR * HALF_HOUR + WINDOW * page
    val initial = remember(lineup, startChannel) { channels.getOrNull(startChannel)?.let { channelKey(it.id) } ?: "Retry" }
    val state = rememberSaveableTvSceneState("guide", TvFocusAddress("guide", "main", initial))
    val requesters = remember { mutableStateMapOf<String, FocusRequester>() }
    var requested by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var timeAnchor by remember { mutableStateOf<Long?>(null) }
    val groupName = app.groupName ?: "Channel groups"
    val toolbar = listOf("Guide", "Groups", "Now", "Search", "Filters", "Settings")
    val showRetry = channels.isEmpty() && !app.busy

    LaunchedEffect(lineup, state, active, showRetry) {
        if (!active) return@LaunchedEffect
        session.focusBridge.enterScene("guide")
        if (returnKey != null && returnKey in toolbar) {
            if (returnKey == "Guide") timeAnchor = null
            requested = -1 to returnKey
            return@LaunchedEffect
        }
        if (channels.isNotEmpty()) {
            val station = channels[startChannel]
            val restored = returnKey?.takeIf { returnChannel == station.id }
            val window = app.schedules[station.id].orEmpty().within(from)
            val target = restored?.takeIf { it == channelKey(station.id) || window.any { p -> programmeKey(station.id, p.start) == it } }
                ?: entryKey(station.id, window, now)
            if (list.layoutInfo.visibleItemsInfo.none { it.index == startChannel }) list.scrollToItem(startChannel)
            requested = startChannel to target
        } else if (showRetry) requested = -1 to "Retry"
    }
    GuideFocusRequest(active, list, requesters) { requested }
    fun jumpToNow() {
        page = 0
        timeAnchor = null
        val index = list.firstVisibleItemIndex
        channels.getOrNull(index)?.let { station ->
            requested = index to entryKey(station.id, app.schedules[station.id].orEmpty().within(now / HALF_HOUR * HALF_HOUR), now)
        }
    }
    val guideKeys = Modifier.onPreviewKeyEvent { event ->
        if (!active) return@onPreviewKeyEvent false
        val key = event.key
        if (key != Key.DirectionUp && key != Key.DirectionDown && key != Key.DirectionLeft && key != Key.DirectionRight) return@onPreviewKeyEvent false
        val focused = state.focused?.item
        if (focused in toolbar) {
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
            val pos = toolbar.indexOf(focused)
            when (key) {
                Key.DirectionLeft -> toolbar.getOrNull(pos - 1)?.let { requested = -1 to it }
                Key.DirectionRight -> toolbar.getOrNull(pos + 1)?.let { requested = -1 to it }
                Key.DirectionDown -> {
                    val index = list.firstVisibleItemIndex
                    val row = channels.getOrNull(index)
                    if (row != null) requested = index to entryKey(row.id, app.schedules[row.id].orEmpty().within(from), maxOf(now, from))
                    else if (showRetry) requested = -1 to "Retry"
                }
            }
            return@onPreviewKeyEvent true
        }
        val index = lineup.positionOf(channelFromKey(focused)) ?: return@onPreviewKeyEvent false
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
        val station = channels[index]
        val schedule = app.schedules[station.id].orEmpty()
        val programmes = schedule.within(from)
        val slot = programmes.indexOfFirst { programmeKey(station.id, it.start) == focused }
        when (key) {
            Key.DirectionUp, Key.DirectionDown -> {
                val target = index + if (key == Key.DirectionUp) -1 else 1
                val row = channels.getOrNull(target)
                if (row != null) {
                    val anchor = timeAnchor ?: programmes.getOrNull(slot)?.let { if (it.isOn(now)) now else it.start } ?: now
                    timeAnchor = anchor
                    requested = target to entryKey(row.id, app.schedules[row.id].orEmpty().within(from), anchor)
                } else if (target < 0) requested = -1 to "Groups"
            }
            Key.DirectionLeft -> {
                timeAnchor = null
                requested = when {
                    slot > 0 -> index to programmeKey(station.id, programmes[slot-1].start)
                    page > 0 -> {
                        page--
                        val previous = schedule.within(from - WINDOW).lastOrNull()
                        index to (previous?.let { programmeKey(station.id, it.start) } ?: channelKey(station.id))
                    }
                    slot == 0 -> index to channelKey(station.id)
                    else -> -1 to "Guide"
                }
            }
            Key.DirectionRight -> {
                timeAnchor = null
                val next = if (slot == -1) programmeAtAnchor(programmes, now) ?: programmes.firstOrNull() else programmes.getOrNull(slot+1)
                if (next != null) requested = index to programmeKey(station.id, next.start)
                else if (schedule.any { it.end > from + WINDOW }) {
                    page++
                    requested = index to entryKey(station.id, schedule.within(from + WINDOW), from + WINDOW)
                }
            }
        }
        true
    }
    TvScene(session, state, Modifier.fillMaxSize().then(guideKeys)) {
        Column(Modifier.fillMaxSize().padding(start = 52.u, top = 92.u, end = 52.u)) {
            GuideToolbar(groupName, app.query, app.genres.size, from, now, requesters, backToLive, ::jumpToNow) { sheet ->
                app.focusOnReturn(state.focused?.item)
                open(sheet)
            }
            Spacer(Modifier.height(16.u))
            if (channels.isEmpty()) {
                Label(app.message ?: when {
                    app.busy -> "Loading live channels…"
                    app.genres.isNotEmpty() -> "No channels match these filters in this group."
                    app.query.isNotEmpty() -> "No matching channels"
                    app.group != null -> "No live channels in this group"
                    else -> "No channel groups available"
                }, 22, dim)
                Spacer(Modifier.height(20.u))
                val clearSearch = app.query.isNotEmpty() && app.message == null
                val clearGenres = app.genres.isNotEmpty() && app.message == null
                val action = if (clearGenres) "Reset genres" else if (clearSearch) "Clear search" else "Retry"
                if (showRetry) Action("Retry", action, true, true,
                    Modifier.registered("Retry", requesters)) {
                    if (clearGenres) app.applyGenres(emptySet()) else if (clearSearch) app.search() else app.retryChannels()
                }
            } else {
                GuideSelection(app, lineup, now, from, loadMarks) { state.focused?.item }
                if (app.message != null) Label(app.message.orEmpty(), 18, cream)
                Box(Modifier.weight(1f)) {
                    ScheduleGrid(channels, app, from, now, list, requesters, loadMarks) { channel, program, origin ->
                        if (program == null || program.isOn(now)) app.watch(channel, origin, lineup)
                        else { app.focusOnReturn(origin); open(Sheet.Programme(channel, program, origin, lineup)) }
                    }
                }
                GuideFooter(app, from, now, page) { state.focused?.item }
            }
        }
    }
}

@Composable private fun GuideFocusRequest(
    active: Boolean, list: androidx.compose.foundation.lazy.LazyListState,
    requesters: Map<String, FocusRequester>, pending: () -> Pair<Int, String>?,
) {
    if (!active) return
    val requested = pending() ?: return
    LaunchedEffect(requested, list, requesters) {
        val (index, target) = requested
        if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
        val requester = withTimeoutOrNull(800) { snapshotFlow { requesters[target] }.filterNotNull().first() } ?: return@LaunchedEffect
        repeat(3) {
            withFrameNanos { }
            if (requester.requestFocus()) return@LaunchedEffect
        }
    }
}

@Composable private fun Modifier.registered(id: String, requests: MutableMap<String, FocusRequester>): Modifier {
    val requester = remember(id) { FocusRequester() }
    DisposableEffect(requests, id, requester) {
        requests[id] = requester
        onDispose { if (requests[id] == requester) requests.remove(id) }
    }
    return focusRequester(requester)
}

@Composable private fun DividerTick() {
    Spacer(Modifier.size(1.u, 28.u).background(line))
}

@Composable private fun GuideToolbar(
    group: String, query: String, genreCount: Int, from: Long, now: Long, requests: MutableMap<String, FocusRequester>,
    back: () -> Unit, reset: () -> Unit, show: (Sheet) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(50.u), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.u)) {
        Spot("Guide", Modifier.size(150.u, 48.u).registered("Guide", requests), description = "Live TV", action = back) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("← ", 32, mint, true)
                Label("Live TV", 24, white, true)
            }
        }
        DividerTick()
        Spot("Groups", Modifier.size(280.u, 48.u).registered("Groups", requests), cream, 24, group,
            action = { show(Sheet.Categories) }) {
            Row(Modifier.padding(horizontal = 20.u), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.u)) {
                Box(Modifier.weight(1f, fill = false)) { Label(group, 23, ink, true) }
                Icon(Mark.Down, 22, ink)
            }
        }
        DividerTick()
        val date = remember(from, now) {
            val zone = ZoneId.systemDefault()
            val day = Instant.ofEpochSecond(from).atZone(zone).toLocalDate()
            if (day == Instant.ofEpochSecond(now).atZone(zone).toLocalDate()) "Today"
            else day.format(DateTimeFormatter.ofPattern("EEE d MMM"))
        }
        Box(Modifier.size(24.u, 22.u).border(2.u, mint, RoundedCornerShape(4.u))) {
            Spacer(Modifier.fillMaxWidth().offset(y = 6.u).height(2.u).background(mint))
            for (x in listOf(6, 16)) Spacer(Modifier.offset(x.u, (-3).u).size(2.u, 7.u).background(mint))
        }
        Label(date, 23, white, true)
        DividerTick()
        ToolbarItem("Now", "Now", Mark.Play, 125, requests, reset)
        DividerTick()
        ToolbarItem("Search", if (query.isBlank()) "Search" else "Search: $query", Mark.Search,
            if (query.isBlank()) 160 else 315, requests) { show(Sheet.Search) }
        DividerTick()
        ToolbarItem("Filters", if (genreCount == 0) "Filters" else "Filters ($genreCount)", Mark.Audio, 150, requests) { show(Sheet.Groups) }
        Spacer(Modifier.weight(1f))
        ToolbarItem("Settings", "Settings", Mark.Settings, 170, requests) { show(Sheet.Settings) }
    }
}

@Composable private fun ToolbarItem(
    id: String, title: String, icon: Mark, width: Int, requests: MutableMap<String, FocusRequester>, action: () -> Unit,
) {
    Spot(id, Modifier.size(width.u, 48.u).registered(id, requests), description = title, action = action) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.u)) {
            Icon(icon, 26, mint)
            Label(title, 23, white, true)
        }
    }
}

private fun Program.progress(now: Long) = ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f)

// Keep focus reads out of the lazy list. A channel without a schedule remains tunable.
@Composable private fun GuideSelection(
    app: LiveController, lineup: ChannelIndex, now: Long, from: Long, loadMarks: State<Boolean>, focus: () -> String?,
) {
    val focused = focus()
    val station = channelFromKey(focused)?.let(lineup::channel) ?: lineup.channels.first()
    val schedule = app.schedules[station.id]
    val selected = remember(schedule, station.id, focused, now, from) {
        schedule?.firstOrNull { programmeKey(station.id, it.start) == focused }
            ?: schedule?.within(from)?.firstOrNull { it.isOn(now) }
    }
    Row(Modifier.fillMaxWidth().height(150.u), horizontalArrangement = Arrangement.spacedBy(32.u),
        verticalAlignment = Alignment.CenterVertically) {
        val art = remember(station.name) { channelArtwork(station.name) }
        val bounds = Modifier.size(400.u, 146.u)
        if (selected?.title?.replace(" ", "").equals("RedBullTV", true)) {
            Image(painterResource(R.drawable.redbull_tv), null, bounds.clip(RoundedCornerShape(10.u)), contentScale = ContentScale.Crop)
        } else if (art != null) ChannelMark(art, bounds, loadMarks)
        else Box(bounds.background(panel, RoundedCornerShape(10.u)).padding(16.u), contentAlignment = Alignment.Center) {
            Label(station.name, 26, cream, true)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.u)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.u)) {
                if (selected?.isOn(now) == true) {
                    Box(Modifier.background(Color(0xffdc2541), RoundedCornerShape(6.u)).padding(10.u, 3.u)) {
                        Label("LIVE", 19, white, true)
                    }
                }
                Label(selected?.title ?: station.name, 34, white, true)
            }
            if (selected != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.u)) {
                    Box(Modifier.widthIn(max = 720.u)) { Label(station.name, 23, white, true) }
                    DividerTick()
                    Label("${showTime(selected.start)} – ${showTime(selected.end)}", 23, white)
                }
                val next = schedule?.firstOrNull { it.start >= selected.end }
                val summary = selected.description?.takeUnless { text ->
                    text.trimEnd { !it.isLetterOrDigit() }.trimStart().equals(
                        selected.title.trimEnd { !it.isLetterOrDigit() }.trimStart(), true)
                }
                if (summary != null) Label(summary, 21, dim)
                else if (next != null) Label("Next   ${showTime(next.start)}   ·   ${next.title}", 21, dim)
                if (selected.isOn(now)) {
                    Spacer(Modifier.height(2.u))
                    Box(Modifier.size(530.u, 6.u).background(line, RoundedCornerShape(3.u))) {
                        Spacer(Modifier.fillMaxHeight().fillMaxWidth(selected.progress(now)).background(cream))
                    }
                }
            } else Label(if (schedule == null) "Loading schedule…" else "No programme information", 22, dim)
        }
    }
}

@Composable private fun GuideFooter(app: LiveController, from: Long, now: Long, page: Int, focus: () -> String?) {
    val key = focus()
    val id = channelFromKey(key)
    val schedule = app.schedules[id].orEmpty()
    val selected = schedule.firstOrNull { programmeKey(id.orEmpty(), it.start) == key }
    Row(Modifier.fillMaxWidth().height(65.u), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.u)) {
        Box(Modifier.background(cream, RoundedCornerShape(6.u)).padding(10.u, 2.u)) { Label("OK", 19, ink, true) }
        Label(when {
            id == null -> "Select"
            selected != null && !selected.isOn(now) -> "Details"
            else -> "Watch"
        }, 21, white, true)
        DividerTick()
        Label("↩", 29, white)
        Label("Back", 21, white, true)
        if (page > 0 || schedule.any { it.end > from + WINDOW }) {
            DividerTick()
            if (page > 0) { Icon(Mark.Left, 23, mint); Label("Earlier", 21) }
            if (schedule.any { it.end > from + WINDOW }) { Icon(Mark.Right, 23, mint); Label("Later", 21) }
        }
    }
}

@Composable private fun ScheduleGrid(
    channels: List<Channel>, app: LiveController, from: Long, now: Long,
    scroll: androidx.compose.foundation.lazy.LazyListState, requests: MutableMap<String, FocusRequester>,
    loadMarks: State<Boolean>, select: (Channel, Program?, String) -> Unit,
) {
    val nameWidth = 410.u
    val gap = 10.u
    val nameStyle = TextStyle(color = white, fontSize = 20.tsp, fontWeight = FontWeight.SemiBold)
    val measureText = rememberTextMeasurer()
    val textHeight = remember(measureText, nameStyle) { measureText.measure("Ag", style = nameStyle).size.height }
    val minHeight = maxOf(43.u, with(LocalDensity.current) { textHeight.toDp() } + 12.u)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("programme-grid").semantics { contentDescription = "Live guide" }) {
        val width = (maxWidth - nameWidth - gap).coerceAtLeast(1.dp)
        val timelineTop = 56.u
        val rowGap = 8.u
        val focusInset = 6.u
        // Keep up to 12 readable rows. Network work follows the actual visible keys.
        val (rowHeight, viewport) = with(LocalDensity.current) {
            val gapPx = rowGap.roundToPx()
            val padding = focusInset.roundToPx() * 2
            val available = (maxHeight.roundToPx() - timelineTop.roundToPx() - padding + gapPx).coerceAtLeast(1)
            val count = (available / (minHeight.roundToPx() + gapPx).coerceAtLeast(1)).coerceIn(1, 12)
            val pitch = available / count
            (pitch - gapPx).coerceAtLeast(1).toDp() to (pitch * minOf(channels.size, count) - gapPx + padding).toDp()
        }
        val origin = nameWidth + gap
        val marker = origin + width * ((now - from).toFloat() / WINDOW)
        val showMarker = now in from until from + WINDOW
        Column {
            Box(Modifier.height(timelineTop).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                val slots = (WINDOW / HALF_HOUR).toInt()
                repeat(slots + 1) { col ->
                    val tick = origin + width * (col.toFloat() / slots)
                    val left = (tick - 64.u).coerceAtMost(origin + width - 128.u)
                    val nearMarker = showMarker && marker > left - 58.u && marker < left + 186.u
                    val labelX = if (nearMarker) {
                        if (tick <= marker) marker - 190.u else marker + 62.u
                    } else left
                    Box(Modifier.offset(x = labelX).width(128.u), contentAlignment = Alignment.Center) {
                        Label(showTime(from + HALF_HOUR * col), 20, white, true)
                    }
                    Spacer(Modifier.align(Alignment.BottomStart).offset(x = tick - 1.u).size(1.u, 10.u).background(line))
                }
            }
            LazyColumn(
                modifier = Modifier.height(viewport), state = scroll,
                verticalArrangement = Arrangement.spacedBy(rowGap),
                contentPadding = PaddingValues(vertical = focusInset),
            ) {
                items(channels, key = { it.id }, contentType = { "channel" }) { station ->
                    val id = channelKey(station.id)
                    val schedule by remember(app, station.id) {
                        derivedStateOf(referentialEqualityPolicy()) { app.schedules[station.id] }
                    }
                    val shows = remember(schedule, from) { schedule?.within(from).orEmpty() }
                    Row(Modifier.height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        Spot(id, Modifier.size(nameWidth, rowHeight).registered(id, requests), clear, 7, "Tune ${station.name}",
                            action = { select(station, null, id) }) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 6.u), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.u)) {
                                val artwork = remember(station.name) { channelArtwork(station.name) }
                                val badge = Modifier.size(86.u, 42.u)
                                if (artwork != null) ChannelMark(artwork, badge, loadMarks)
                                else Box(badge, contentAlignment = Alignment.Center) { Icon(Mark.Display, 28, dim) }
                                BasicText(remember(station.name) { guideStationLabel(station.name) },
                                    Modifier.weight(1f), style = nameStyle,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Box(Modifier.size(width, rowHeight)) {
                            if (shows.isEmpty()) {
                                Box(Modifier.fillMaxSize().background(panel, RoundedCornerShape(7.u)).padding(start = 16.u),
                                    contentAlignment = Alignment.CenterStart) {
                                    BasicText(if (schedule == null) "…" else "No programme information",
                                        style = TextStyle(color = dim, fontSize = 20.tsp, fontStyle = FontStyle.Italic))
                                }
                            }
                            shows.forEach { programme ->
                                val key = programmeKey(station.id, programme.start)
                                val left = width * ((maxOf(from, programme.start) - from).toFloat() / WINDOW)
                                val right = width * ((minOf(from + WINDOW, programme.end) - from).toFloat() / WINDOW)
                                val cell = (right - left - 7.u).coerceAtLeast(1.dp)
                                val active = programme.isOn(now)
                                Spot(key, Modifier.offset(x = left).size(cell, rowHeight).registered(key, requests), panel, 7,
                                    "${station.name}, ${programme.title}, ${if (active) "On now" else showTime(programme.start)}",
                                    action = { select(station, programme, key) }) {
                                    if (cell > 44.u) Row(Modifier.fillMaxWidth().padding(horizontal = 15.u),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.weight(1f)) { Label(programme.title, 20, white, active) }
                                        if (programme.end > from + WINDOW) Icon(Mark.Right, 20, white)
                                    }
                                    if (active) Spacer(Modifier.align(Alignment.BottomStart).height(3.u)
                                        .fillMaxWidth(programme.progress(now)).background(mint))
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showMarker) {
            Box(Modifier.zIndex(1f).offset(x = marker, y = timelineTop - 10.u).width(2.u)
                .height(viewport + 10.u - focusInset).background(mint.copy(alpha = .82f)))
            val shape = RoundedCornerShape(8.u)
            Box(Modifier.zIndex(2f).offset(x = marker - 56.u, y = 10.u).size(112.u, 36.u)
                .background(ink, shape).border(2.u, mint, shape), contentAlignment = Alignment.Center) {
                Label(showTime(now), 20, mint, true)
            }
        }
    }
}
private val redundantUhd = Regex("""(?i)\s+UHD\s+(?:3840|2160)P(?=\+?\s*(?:\([^)]*\))?$)""")

private fun guideStationLabel(name: String): String {
    val label = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC)
    return if (label.startsWith("4K:", ignoreCase = true))
        label.replace(redundantUhd, "").replace("(LIVE-EVENT)", "· Live", ignoreCase = true)
            .replace("(EVENT)", "· Event", ignoreCase = true)
            .substringAfter(':').trimStart().let { "4K · $it" }
    else label
}
