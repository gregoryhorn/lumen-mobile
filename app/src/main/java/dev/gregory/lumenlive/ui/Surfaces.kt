package dev.gregory.lumenlive.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.guide.LiveCategoryEntry
import dev.gregory.lumenlive.guide.LiveGenre
import dev.hermes.tvui.*

@Composable internal fun AnimatedSheet(
    visible: Boolean, title: String, expanded: Boolean = false, compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = rememberTvSurfaceMotion(visible)
    if (!visible && !motion.keepComposed) return
    Box(Modifier.fillMaxSize().tvMotionBackdrop(motion, dimColor = Color(0xd5050a10)).imePadding(), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(36.u)
        val frame = Modifier.width(if (expanded) 1360.u else 900.u).then(
            Modifier.heightIn(max = if (expanded) 930.u else if (compact) 520.u else 740.u),
        )
        Column(frame.tvSurfaceTravel(
            motion, originX = 0.dp, originY = 44.u, originScaleX = .93f, originScaleY = .93f, fadeSurface = true,
        ).background(surface, shape).border(2.u, cream, shape).padding(42.u).tvSurfaceDetails(motion),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(17.u)) {
            Label(title, 40, white, true)
            if (visible) content()
        }
    }
}

@Composable internal fun Connect(app: LiveController, session: TvWindowSession, cancel: (() -> Unit)?) {
    val portal = remember { TextFieldState(app.account?.portal?.url.orEmpty()) }
    val user = remember { TextFieldState(app.account?.username.orEmpty()) }
    val password = remember { TextFieldState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val requests = remember { List(if (cancel == null) 4 else 5) { FocusRequester() } }
    var focused by remember { mutableIntStateOf(-1) }
    val state = rememberSaveableTvSceneState("connect", TvFocusAddress("connect", "main", "Connect"))
    LaunchedEffect(Unit) { withFrameNanos { }; requests.first().requestFocus() }
    TvScene(session, state, Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionUp && event.key != Key.DirectionDown) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) {
            val next = (focused + if (event.key == Key.DirectionDown) 1 else -1).coerceIn(0, requests.lastIndex)
            requests[next].requestFocus()
        }
        true
    }) {
        Box(Modifier.fillMaxSize().padding(horizontal = 55.u, vertical = 94.u), contentAlignment = Alignment.Center) {
            Column(BrushPanel(Modifier.width(900.u), 36).padding(horizontal = 54.u, vertical = 28.u),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.u)) {
                Label(if (cancel == null) "Connect to live TV" else "Edit connection", 38, white, true)
                Label("Enter your IPTV provider’s Xtream Codes details.", 21, dim)
                Field("Portal URL", portal, requests[0], { if (it) focused = 0 }, KeyboardType.Uri)
                Field("Username", user, requests[1], { if (it) focused = 1 })
                Field("Password", password, requests[2], { if (it) focused = 2 }, KeyboardType.Password)
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { Label(app.message ?: if (app.busy) "Connecting…" else " ", 20, cream) }
                Action("Connect", "Connect", true, !app.busy, Modifier.focusRequester(requests[3]).onFocusChanged { if (it.isFocused) focused = 3 }) {
                    keyboard?.hide(); app.connect(portal.text.toString(), user.text.toString(), password.text.toString())
                }
                if (cancel != null) Action("Cancel", "Cancel", modifier = Modifier.focusRequester(requests[4]).onFocusChanged { if (it.isFocused) focused = 4 }, action = cancel)
            }
        }
    }
}

@Composable private fun Field(
    title: String, value: TextFieldState, requester: FocusRequester,
    onFocus: (Boolean) -> Unit = {}, type: KeyboardType = KeyboardType.Text,
    showOnFocus: Boolean = false, submit: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val lift = animateTvFloatAsState(if (focused) 1.012f else 1f, TvMotionRole.Focus)
    val keyboard = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(22.u)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.u)) {
        Label(title, 18, dim)
        val field = Modifier.fillMaxWidth().testTag(title).semantics { contentDescription = title }
                .focusRequester(requester).onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) }
                .onPreviewKeyEvent { event ->
                    if (event.key == Key.DirectionCenter || event.key == Key.Enter) {
                        if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) keyboard?.show()
                        true
                    } else false
                }.graphicsLayer { scaleX = lift.value; scaleY = lift.value }.background(ink, shape).border(if (focused) 2.u else 1.dp, if (focused) cream else line, shape)
                .padding(horizontal = 20.u, vertical = 13.u)
        val options = KeyboardOptions(keyboardType = type, showKeyboardOnFocus = showOnFocus,
            imeAction = if (submit != null) ImeAction.Search else ImeAction.Default)
        val textStyle = TextStyle(color = white, fontSize = 24.tsp)
        val limit = remember { InputTransformation.maxLength(1024) }
        if (type == KeyboardType.Password) {
            BasicSecureTextField(value, field, inputTransformation = limit, textStyle = textStyle, cursorBrush = SolidColor(mint),
                keyboardOptions = options, textObfuscationMode = TextObfuscationMode.Hidden)
        } else {
            BasicTextField(value, field, inputTransformation = limit, textStyle = textStyle, cursorBrush = SolidColor(mint),
                onKeyboardAction = if (submit != null) ({ submit() }) else null,
                keyboardOptions = options, lineLimits = TextFieldLineLimits.SingleLine)
        }
    }
}

@Composable internal fun GuideSheet(app: LiveController, session: TvWindowSession, sheet: Sheet?, exit: () -> Unit, replace: (Sheet) -> Unit) {
    var old by remember { mutableStateOf<Sheet?>(null) }
    SideEffect { if (sheet != null) old = sheet }
    val visual = sheet ?: old ?: return
    val title = when (visual) {
        Sheet.Groups -> "Live TV filters"
        Sheet.Categories -> "Channel groups"
        Sheet.Search -> "Search live channels"
        Sheet.Settings -> "Settings"
        Sheet.Trakt -> "Trakt"
        Sheet.SignOut -> "Sign out?"
        is Sheet.Programme -> visual.program.title
    }
    val screen = "sheet:${visual::class.simpleName}"
    val start = when (visual) {
        Sheet.Groups -> "genre:${app.genres.firstOrNull() ?: LiveGenre.News}"
        Sheet.Categories -> app.categories.entries.firstOrNull()?.let { "prefix:${(it as LiveCategoryEntry.Heading).title}" } ?: "Close"
        Sheet.Search -> "Find channels"
        Sheet.Settings -> "Refresh channels"
        Sheet.Trakt -> if (dev.gregory.lumenlive.BuildConfig.TRAKT_CLIENT_ID.isBlank()) "Close" else "Trakt account"
        else -> "Close"
    }
    val state = rememberSaveableTvSceneState(screen, TvFocusAddress(screen, "main", start))
    LaunchedEffect(sheet) {
        // Search starts in the actual editor, not the managed submit button.
        if (sheet != null && sheet != Sheet.Search) { withFrameNanos { }; session.focusBridge.enterScene(screen) }
    }
    TvScene(session, state, Modifier.fillMaxSize()) {
        AnimatedSheet(sheet != null, title, expanded = visual == Sheet.Settings || visual == Sheet.Trakt) {
            when (visual) {
                Sheet.Groups -> LiveFilters(app, exit) { replace(Sheet.Categories) }
                Sheet.Categories -> {
                    val categories = app.categories
                    val selectedGroup = app.group
                    if (categories.groups.isEmpty()) {
                        Label("No channel groups available", 22, dim)
                        Action("Close", "Close", action = exit)
                    } else {
                        var folded by remember(categories) {
                            mutableStateOf(categories.entries.filterIsInstance<LiveCategoryEntry.Heading>().map { it.title })
                        }
                        val list = rememberLazyListState()
                        val width = 776.u
                        LazyColumn(state = list, contentPadding = PaddingValues(vertical = 10.u), verticalArrangement = Arrangement.spacedBy(12.u), horizontalAlignment = Alignment.CenterHorizontally) {
                            liveCategoryItems(categories, Modifier.width(width), folded, { prefix ->
                                folded = if (prefix in folded) folded - prefix else folded + prefix
                            }) { group ->
                                val selected = selectedGroup == group.id
                                Spot("group:${group.id}", Modifier.size(width, 54.u), if (selected) cream else panel, 25, group.name,
                                    action = { app.selectGroup(group.id); exit() }) { Label(group.name, 22, if (selected) ink else white) }
                            }
                        }
                    }
                }
                Sheet.Search -> SearchForm(app, exit)
                Sheet.Settings -> SettingsContent(app, exit, replace)
                Sheet.Trakt -> TraktSheet { replace(Sheet.Settings) }
                Sheet.SignOut -> {
                    DisclosureText(
                        "Remove the saved login, channel lists and title details from this TV? This won’t change your subscription.",
                        TextAlign.Center,
                    )
                    Action("Close", "Cancel", true) { replace(Sheet.Settings) }
                    Action("Confirm", "Sign out") { app.signOut(); exit() }
                }
                is Sheet.Programme -> {
                    Label("${visual.channel.name}   ·   ${showTime(visual.program.start)}–${showTime(visual.program.end)}", 22, dim)
                    Action("Close", "Close", true, action = exit)
                    Action("Watch live", "Watch live") { exit(); app.watch(visual.channel, visual.origin, visual.lineup) }
                }
            }
        }
    }
}

@Composable private fun LiveFilters(app: LiveController, exit: () -> Unit, categories: () -> Unit) {
    var draft by remember(app.genres) { mutableStateOf(app.genres) }
    Label(app.groupName ?: "Live TV", 24, mint, true)
    val preview by produceState<Int?>(null, draft, app.guideChannels, app.query, app.groupName) {
        value = null
        value = app.genrePreview(draft)
    }
    Label("Choose any genres · ${if (draft.isEmpty()) "All channels" else "${draft.size} selected"}", 22, dim)
    for (row in LiveGenre.entries.chunked(3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.u)) {
            for (genre in row) {
                val checked = genre in draft
                Spot("genre:$genre", Modifier.size(246.u, 62.u).semantics { selected = checked },
                    if (checked) androidx.compose.ui.graphics.Color(0xff123b40) else panel, 18, genre.name, action = {
                        draft = if (checked) draft - genre else draft + genre
                    }) {
                    Label(if (checked) "✓  $genre" else genre.name, 23, if (checked) mint else white, true)
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(18.u)) {
        Action("Apply genres", preview?.let { "Apply · $it" } ?: "Apply", false) { app.applyGenres(draft); exit() }
        Action("Reset genres", "Reset") { draft = emptySet() }
        Action("Back", "Back", action = exit)
    }
    Action("Channel groups", "Channel groups", modifier = Modifier.width(330.u), action = categories)
}

@Composable private fun SettingsContent(app: LiveController, exit: () -> Unit, replace: (Sheet) -> Unit) {
    Label(if (app.account != null) "Provider connected" else "Not connected", 22, dim)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.u)) {
        Column(Modifier.width(320.u), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(17.u)) {
            Action("Refresh channels", "Refresh channels", true, !app.busy) { app.refresh(); exit() }
            Heading("LANGUAGES")
            val languages = app.languages
            Action("Show Arabic", if (languages.arabic) "Arabic: On" else "Arabic: Off", languages.arabic,
                !app.busy, Modifier.width(295.u)) { app.updateLanguages(languages.copy(arabic = !languages.arabic)) }
            Action("Show other languages", if (languages.other) "Other languages: On" else "Other languages: Off",
                languages.other, !app.busy, Modifier.width(295.u)) { app.updateLanguages(languages.copy(other = !languages.other)) }
            Action("Edit connection", "Edit connection", enabled = !app.busy) { app.edit(true); exit() }
            Action("Sign out", "Sign out", enabled = !app.busy) { replace(Sheet.SignOut) }
            Action("Trakt", "Trakt") { replace(Sheet.Trakt) }
        }
        Column(BrushPanel(Modifier.weight(1f)).padding(horizontal = 32.u, vertical = 24.u),
            verticalArrangement = Arrangement.spacedBy(14.u)) {
            Label("Browse languages", 28, cream, true)
            DisclosureText("English and unlabelled content stay visible. Arabic has its own switch, separate from other languages. Filters use provider labels, not the audio track.")
            Label("Privacy & playback", 28, cream, true)
            DisclosureSection("Your subscription",
                "Lumen is a player. Your IPTV provider manages your subscription and supplies the content. " +
                    "Only watch content you have permission to access.")
            DisclosureSection("Saved on this TV",
                "Your saved login is encrypted on this TV. Sign out removes it, channel lists, and saved title details and posters. " +
                    "It doesn’t delete your provider account or cancel your subscription.")
            DisclosureSection("Playback connection",
                "Sign-in and catalog requests use encrypted HTTPS. When your provider redirects playback to an approved " +
                    "HTTP server, only the playback link and video travel unencrypted.")
        }
    }
}

@Composable private fun DisclosureSection(title: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.u)) {
        Label(title, 22, white, true)
        DisclosureText(text)
    }
}

@Composable private fun DisclosureText(text: String, alignment: TextAlign = TextAlign.Start) {
    BasicText(text, style = TextStyle(color = dim, fontSize = 22.tsp, lineHeight = 29.tsp, textAlign = alignment))
}

@Composable private fun SearchForm(app: LiveController, exit: () -> Unit) {
    val input = remember { TextFieldState(app.query) }
    val field = remember { FocusRequester() }
    val find = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var fieldFocused by remember { mutableStateOf(false) }
    val submit = { keyboard?.hide(); app.search(input.text.toString()); exit() }
    LaunchedEffect(Unit) { withFrameNanos { }; field.requestFocus() }
    LaunchedEffect(fieldFocused) { if (fieldFocused) { withFrameNanos { }; keyboard?.show() } }
    Box(Modifier.onPreviewKeyEvent { e ->
        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) find.requestFocus() else false
    }) { Field("Channel name", input, field, { fieldFocused = it }, showOnFocus = true, submit = submit) }
    Action("Find channels", "Find channels", true, modifier = Modifier.focusRequester(find).onPreviewKeyEvent { e ->
        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp) field.requestFocus() else false
    }, action = submit)
    Action("Clear", "Clear") { keyboard?.hide(); app.search(); exit() }
}
