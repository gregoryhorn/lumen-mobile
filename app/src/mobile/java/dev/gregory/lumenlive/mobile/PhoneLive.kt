package dev.gregory.lumenlive.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.guide.LiveGenre
import dev.gregory.lumenlive.guide.channelFromKey
import dev.gregory.lumenlive.guide.channelKey
import dev.gregory.lumenlive.guide.isOn
import dev.gregory.lumenlive.ui.ChannelMark
import dev.gregory.lumenlive.ui.channelArtwork
import dev.gregory.lumenlive.ui.liveScheduleClock
import dev.gregory.lumenlive.ui.showTime
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Program

private val LivePanelShape = RoundedCornerShape(14.dp)
private val LiveCellShape = RoundedCornerShape(8.dp)
private val LiveOutline = Color(0xff30424f)
private val ProgrammeSurface = Color(0xff0b151e)
private val CurrentGroupSurface = Color(0xff211e1b)

private fun Modifier.livePanel(stroke: Color = LiveOutline, fill: Color = Panel) =
    clip(LivePanelShape).background(fill).border(1.dp, stroke, LivePanelShape)

@Composable
internal fun PhoneLive(live: LiveController, guide: Boolean) {
    val focus = LocalFocusManager.current
    val lineup = live.guideChannels
    val selected = channelFromKey(live.returnKey) ?: live.lastChannelInGroup
    val message = live.message
    val list = key(live.group, live.query, live.genres, lineup.channels.isEmpty()) {
        rememberLazyListState(lineup.positionOf(selected) ?: 0)
    }
    var picking by remember(live, guide) { mutableStateOf(false) }
    // The controller publishes trimmed queries asynchronously. Preserve spaces while typing.
    var draft by remember(live, live.group) { mutableStateOf<String?>(null) }
    val text = draft ?: live.query
    val genres = live.genres
    fun search(value: String) {
        draft = value
        live.search(value)
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // Measure the content pane after the navigation rail and safe drawing insets.
        val wide = maxWidth >= 480.dp && maxWidth > maxHeight
        val compact = wide || maxHeight < 320.dp
        var filtersOpen by remember(compact) { mutableStateOf(false) }
        val spacing = if (compact) 4.dp else 6.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            if (picking) {
                GroupPicker(live) { focus.clearFocus(); picking = false }
                return@Column
            }
            BackHandler(enabled = live.channel == null && (filtersOpen || text.isNotEmpty())) {
                focus.clearFocus()
                if (filtersOpen) filtersOpen = false else search("")
            }
            val groupControls: @Composable RowScope.() -> Unit = {
                Row(Modifier.weight(1f).heightIn(min = 48.dp)
                    .livePanel(stroke = Gold.copy(alpha = .45f), fill = CurrentGroupSurface)
                    .clickable(role = Role.Button, onClickLabel = "Choose group") {
                        focus.clearFocus()
                        filtersOpen = false
                        picking = true
                    }.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Label(live.groupName ?: "Choose a group", size = 15, color = Gold, bold = true, lines = if (wide) 1 else 2)
                        Label(when {
                            live.busy && lineup.channels.isEmpty() -> "Loading…"
                            live.busy -> "${lineup.channels.size} channels · Updating"
                            else -> "${lineup.channels.size} channels"
                        }, size = 12, color = Muted)
                    }
                    Label("Change", size = 14, color = Cyan, bold = true)
                }
                if (compact) {
                    Chip(if (genres.isEmpty()) "Genres" else "Genres (${genres.size})", filtersOpen || genres.isNotEmpty()) {
                        focus.clearFocus()
                        filtersOpen = !filtersOpen
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiveSearch(text, "Search channels", Modifier.weight(1f)) {
                    filtersOpen = false
                    search(it)
                }
                if (wide) groupControls()
            }
            if (!wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically, content = groupControls)
            if (!compact || filtersOpen) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    item(key = "all", contentType = "genre") {
                        Chip("All genres", genres.isEmpty()) { focus.clearFocus(); live.applyGenres(emptySet()) }
                    }
                    items(LiveGenre.entries, key = { it.name }, contentType = { "genre" }) { genre ->
                        val checked = genre in genres
                        Chip(genre.name, checked) {
                            focus.clearFocus()
                            live.applyGenres(if (checked) genres - genre else genres + genre)
                        }
                    }
                }
            }
            // The shared clock resolves only intersecting lazy item keys against this index.
            val browsing = live.channel == null
            val now by liveScheduleClock(live, lineup, list, active = browsing)
            val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
            val loadMarks = rememberUpdatedState(browsing && lifecycle.isAtLeast(Lifecycle.State.STARTED))
            LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(spacing),
                contentPadding = PaddingValues(bottom = 12.dp)) {
                if (!live.busy && (message != null || lineup.channels.isEmpty())) {
                    item(key = -1, contentType = "status") {
                        val filtered = text.isNotBlank() || genres.isNotEmpty()
                        Row(Modifier.fillMaxWidth().livePanel().padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(message ?: if (filtered) "No matching channels in this group." else "No channels available.",
                                Modifier.weight(1f), color = Muted, lines = 4)
                            if (message != null || !filtered) Chip("Retry") { focus.clearFocus(); live.retryChannels() }
                            else Chip("Reset filters") {
                                filtersOpen = false
                                search("")
                                live.applyGenres(emptySet())
                                focus.clearFocus()
                            }
                        }
                    }
                }
                items(lineup.channels, key = { it.id }, contentType = { "channel" }) { station ->
                    val schedule by remember(live, station.id) { derivedStateOf { live.schedules[station.id] } }
                    ChannelCard(station, station.id == selected, schedule, now, guide, wide, loadMarks) {
                        focus.clearFocus()
                        live.watch(station, channelKey(station.id), lineup)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveSearch(value: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Row(modifier.livePanel(stroke = if (focused) Cyan else LiveOutline), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, onChange, Modifier.weight(1f).heightIn(min = 48.dp)
            .onFocusChanged { focused = it.isFocused }.padding(horizontal = 10.dp),
            singleLine = true, textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
            cursorBrush = SolidColor(Cyan),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { input ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Label(hint, color = Muted, size = 16)
                    input()
                }
            })
        if (value.isNotEmpty()) {
            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(role = Role.Button) { onChange(""); focus.clearFocus() }
                .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                Label("Clear", color = Cyan, size = 14, bold = true)
            }
        }
    }
}

@Composable
private fun GroupPicker(live: LiveController, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    BackHandler {
        if (query.isNotEmpty()) { query = ""; focus.clearFocus() } else close()
    }
    val groups = live.categories.groups
    val matches = remember(groups, query) { groups.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LiveSearch(query, "Find a group", Modifier.weight(1f)) { query = it }
        Chip("Cancel", onClick = close)
    }
    if (matches.isEmpty()) {
        Label(if (groups.isEmpty()) "No groups available." else "No matching groups. Clear the search to see all groups.",
            Modifier.fillMaxWidth().livePanel().padding(12.dp), color = Muted, lines = 3)
    }
    val state = key(query) {
        rememberLazyListState(if (query.isEmpty()) matches.indexOfFirst { it.id == live.group }.coerceAtLeast(0) else 0)
    }
    LazyColumn(Modifier.fillMaxSize(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(bottom = 12.dp)) {
        items(matches, key = { it.id }, contentType = { "group" }) { group ->
            val chosen = live.group == group.id
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .livePanel(stroke = if (chosen) Gold else LiveOutline, fill = if (chosen) CurrentGroupSurface else Panel)
                .semantics { selected = chosen }.clickable(role = Role.Button) {
                    if (!chosen) live.selectGroup(group.id)
                    close()
                }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(group.name, Modifier.weight(1f), size = 15, color = if (chosen) Gold else Color.White,
                    bold = chosen, lines = 3)
                if (chosen) Label("Current", color = Gold, size = 12, bold = true)
            }
        }
    }
}

@Composable
private fun ChannelCard(
    channel: Channel, selected: Boolean, schedule: List<Program>?, now: Long, guide: Boolean, wide: Boolean,
    loadMarks: State<Boolean>, play: () -> Unit,
) {
    val current = schedule?.firstOrNull { it.isOn(now) }
    Column(Modifier.fillMaxWidth().livePanel(stroke = if (selected) Cyan.copy(alpha = .55f) else LiveOutline)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "Watch live", onClick = play)
            .padding(horizontal = 10.dp, vertical = if (wide) 6.dp else 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StationArt(channel.name, loadMarks)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Label(channel.name, size = 16, bold = true, lines = 2)
                if (current != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Label("NOW", Modifier.background(Cyan.copy(alpha = .12f), LiveCellShape)
                            .padding(horizontal = 5.dp, vertical = 1.dp), size = 11, color = Cyan, bold = true)
                        Label(if (guide) "${showTime(current.start)} – ${showTime(current.end)}" else current.title,
                            Modifier.weight(1f), size = if (guide) 12 else 14, color = if (guide) Cyan else Muted, lines = 2)
                    }
                    if (guide) Label(current.title, size = 14, bold = true, lines = 2)
                    val progress = (now - current.start).toFloat() / (current.end - current.start)
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(LiveCellShape)
                        .background(Muted.copy(alpha = .2f))
                        .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) }) {
                        Spacer(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Cyan))
                    }
                } else Label(if (schedule == null) "Loading schedule…" else "No current listing", size = 13, color = Muted)
            }
            Box(Modifier.size(32.dp).background(Cyan.copy(alpha = .1f), LiveCellShape)
                .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                Label("▶", color = Cyan, size = 15)
            }
        }
        if (guide) {
            val upcoming = remember(schedule, now) { schedule.orEmpty().filter { it.start > now } }
            var expanded by remember(channel.id) { mutableStateOf(false) }
            if (upcoming.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
                    .clip(LiveCellShape).background(ProgrammeSurface).border(1.dp, LiveOutline, LiveCellShape)) {
                    val shown = if (expanded) upcoming.size else minOf(upcoming.size, 2)
                    for (index in 0 until shown) {
                        val program = upcoming[index]
                        if (index > 0) GuideRule()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Label(showTime(program.start), Modifier.widthIn(min = 68.dp), size = 13, color = Muted)
                            Label(program.title, Modifier.weight(1f), size = 14, lines = 2)
                        }
                    }
                    if (upcoming.size > 2) {
                        GuideRule()
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { expanded = !expanded }.padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.CenterStart) {
                            Label(if (expanded) "Show less" else "Later programmes", size = 14, color = Cyan, bold = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideRule() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(LiveOutline))
}

@Composable
private fun StationArt(name: String, loadMarks: State<Boolean>) {
    val art = remember(name) { channelArtwork(name) }
    val bounds = Modifier.size(56.dp, 36.dp).clip(LiveCellShape)
    if (art != null) {
        ChannelMark(art, bounds, loadMarks)
    } else {
        Box(bounds.background(Cyan.copy(alpha = .1f)), contentAlignment = Alignment.Center) {
            Label("LIVE", size = 12, color = Cyan, bold = true)
        }
    }
}
