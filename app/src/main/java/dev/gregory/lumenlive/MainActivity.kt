package dev.gregory.lumenlive

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.gregory.lumenlive.ui.*
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.XtreamClient
import dev.hermes.tvui.*

class MainActivity : ComponentActivity() {
    private lateinit var live: LiveController
    private lateinit var remote: PlayerRemote
    private val demandApi = XtreamClient()
    private lateinit var demand: DemandPlayback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.decorView.post { window.insetsController?.hide(android.view.WindowInsets.Type.systemBars()) }
        // Request the advertised native mode for this window only. The TV/OS still controls the UI buffer size.
        display?.supportedModes?.firstOrNull { it.physicalWidth == 3840 && it.physicalHeight == 2160 && it.refreshRate in 59.9f..60.1f }
            ?.let { mode -> window.attributes = window.attributes.apply { preferredDisplayModeId = mode.modeId } }
        live = LiveController(applicationContext, lifecycleScope)
        remote = PlayerRemote(live)
        demand = DemandPlayback(applicationContext, demandApi)
        setContent { Root() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::live.isInitialized && event.action == KeyEvent.ACTION_DOWN) live.titleLibrary.interruptIdle()
        return (::demand.isInitialized && demand.handle(event)) ||
            (::remote.isInitialized && remote.key(event)) || super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        LibraryJob.foreground(this)
        restoreBoxVolume(this)
    }

    override fun onStop() {
        if (::remote.isInitialized) { remote.reset(); live.leavePlayback() }
        if (::demand.isInitialized) demand.stop()
        if (live.account != null && !isChangingConfigurations) LibraryJob.background(this)
        super.onStop()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable private fun Root() {
        val session = rememberTvWindowSession()
        var sheet by remember { mutableStateOf<Sheet?>(null) }
        var section by rememberSaveable { mutableStateOf(Destination.Live) }
        var showGuide by rememberSaveable { mutableStateOf(false) }
        val player = live.channel
        val onDemand = demand.selection
        val account = live.account
        val showAccount = live.account == null || live.editing
        LaunchedEffect(account) {
            if (account == null) { section = Destination.Live; showGuide = false; demand.stop() }
        }
        SideEffect {
            if (player != null || onDemand != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        BackHandler(player != null || onDemand != null || sheet != null || live.editing || showGuide) {
            when {
                player != null -> remote.back()
                onDemand != null -> demand.stop()
                sheet is Sheet.SignOut -> sheet = Sheet.Settings
                sheet != null -> sheet = null
                live.editing -> live.edit(false)
                showGuide -> showGuide = false
            }
        }
        var command by remember(account) { mutableStateOf<String?>(null) }
        fun browseAction(name: String) {
            when {
                name == "Settings" && section == Destination.Live -> sheet = Sheet.Settings
                name == "Guide" -> showGuide = true
                section != Destination.Live -> command = name
                name == "Search" -> sheet = Sheet.Search
                else -> sheet = Sheet.Groups
            }
        }
        val accessibility = Modifier.onPreviewKeyEvent { key ->
            val e = key.nativeKeyEvent
            if (showAccount || sheet != null || player != null || onDemand != null || showGuide)
                return@onPreviewKeyEvent false
            val action: () -> Unit = when (e.keyCode) {
                KeyEvent.KEYCODE_PROG_RED -> if (section == Destination.Live) ({ showGuide = true }) else return@onPreviewKeyEvent false
                KeyEvent.KEYCODE_PROG_GREEN -> { { browseAction("Search") } }
                KeyEvent.KEYCODE_PROG_YELLOW -> { { browseAction("Filters") } }
                KeyEvent.KEYCODE_PROG_BLUE -> { { browseAction("Settings") } }
                else -> return@onPreviewKeyEvent false
            }
            if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) action()
            true
        }.semantics { testTagsAsResourceId = BuildConfig.DEBUG }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).then(accessibility)) {
            val scale = (maxWidth / 1920.dp).coerceAtLeast(.1f)
            val phase = ambientPhase(player == null && onDemand == null && sheet == null && !showAccount)
            CompositionLocalProvider(Grid provides scale, Ambient provides phase) {
                if (player == null && onDemand == null) Masthead(
                    when {
                        showAccount -> "Connect"
                        showGuide -> "Programme Guide"
                        else -> section.title
                    }, !showAccount && !showGuide && sheet == null
                )
                if (showAccount || account == null) Connect(live, session, if (live.editing) ({ live.edit(false) }) else null)
                else key(account, live.languages) {
                    demandApi.languages = live.languages
                    IdleDemandCache(account, demandApi, live.titleLibrary,
                        enabled = player == null && onDemand == null && !live.busy && live.message == null)
                    val browsing = player == null && onDemand == null && sheet == null && !showGuide
                    val content = Modifier.fillMaxSize().padding(start = 50.u, top = 180.u, end = 50.u, bottom = 22.u)
                    val selectedTab = { session.focusBridge.enterScene("destinations") }
                    fun contentScene() = when (section) {
                        Destination.Live -> liveScene
                        Destination.Movies -> "demand-movies"
                        Destination.Series -> "demand-series"
                    }
                    if (showGuide) {
                        Guide(live, session, active = player == null && sheet == null, backToLive = { showGuide = false }) { sheet = it }
                    } else {
                        DestinationTabs(session, section, { session.focusBridge.enterScene(contentScene()) },
                            select = { if (section == it) session.focusBridge.enterScene(contentScene()) else section = it },
                            action = { name -> browseAction(name) })
                        if (section == Destination.Live) {
                            LiveBrowser(live, session, content, browsing, { sheet = it }, { showGuide = true }, selectedTab)
                        }
                    }
                    val visited = visitedSections(section)
                    for ((destination, kind) in listOf(Destination.Movies to DemandKind.Movies, Destination.Series to DemandKind.Series)) key(destination) {
                        val shown = destination == section && !showGuide
                        if (shown || destination in visited) {
                            CompositionLocalProvider(Ambient provides (if (shown) phase else null)) {
                                DemandBrowser(kind = kind, account = account, api = demandApi, library = live.titleLibrary, session = session,
                                    modifier = if (shown && onDemand == null) content else content.alpha(0f).semantics { hideFromAccessibility() },
                                    active = shown && browsing,
                                    onPlay = { title, id, ext, episode, sync -> demand.start(account, DemandSelection(title, id, ext, episode, sync)) },
                                    keyNavUp = selectedTab, command = if (shown) command else null, consumeCommand = { command = null }, openSettings = { sheet = Sheet.Settings })
                            }
                        }
                    }
                    GuideSheet(live, session, sheet, { sheet = null }, { sheet = it })
                }
                if (player != null) PlayerScreen(live, player, remote, session)
                if (onDemand != null && account != null) DemandPlayerScreen(demand, onDemand, account, session)
            }
        }
    }

    @Composable private fun visitedSections(current: Destination): Set<Destination> {
        var visited by remember { mutableStateOf(emptySet<Destination>()) }
        SideEffect { if (current !in visited) visited = visited + current }
        return visited
    }
}

private enum class Destination(val title: String) { Live("Live TV"), Movies("Movies"), Series("Series") }

@Composable private fun DestinationTabs(
    session: TvWindowSession, current: Destination, down: () -> Boolean,
    select: (Destination) -> Unit, action: (String) -> Unit,
) {
    val state = rememberSaveableTvSceneState("destinations", TvFocusAddress("destinations", "main", current.title))
    TvScene(session, state, Modifier.fillMaxWidth().padding(start = 50.u, top = 102.u, end = 50.u),
        onUnconsumedDirection = { it == TvDirection.Down && down() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.u), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            for (destination in Destination.entries) {
                val mark = when (destination) {
                    Destination.Live -> Mark.Volume
                    Destination.Movies -> Mark.Play
                    Destination.Series -> Mark.Apps
                }
                NavPill(destination.title, destination.title, mark, destination == current,
                    width = if (destination == Destination.Series) 181 else 200) { select(destination) }
            }
            Box(Modifier.padding(horizontal = 7.u).size(1.u, 32.u).background(cream.copy(alpha = .65f)))
            if (current == Destination.Live) NavPill("Open programme guide", "Guide", Mark.Schedule, outlined = false, width = 143) { action("Guide") }
            val scope = if (current == Destination.Live) "live channels" else current.title
            NavPill("Find $scope", "Search", Mark.Search, outlined = false, width = 154) { action("Search") }
            NavPill("Filter $scope", "Filters", Mark.Audio, outlined = false, width = 149) { action("Filters") }
            Spacer(Modifier.weight(1f))
            NavPill("App settings", "Settings", Mark.Settings) { action("Settings") }
        }
    }
}
