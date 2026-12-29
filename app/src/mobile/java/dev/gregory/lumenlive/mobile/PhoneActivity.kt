package dev.gregory.lumenlive.mobile

import android.app.Application
import dev.gregory.lumenlive.R
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.gregory.lumenlive.*
import dev.gregory.lumenlive.playback.Phase
import dev.gregory.lumenlive.playback.PlaybackFailure
import dev.gregory.lumenlive.ui.DemandPlayback
import dev.gregory.lumenlive.ui.IdleDemandCache
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.XtreamClient

internal val Gold = Color(0xffffd37d)
internal val Cyan = Color(0xff68efe1)
internal val Muted = Color(0xffa2b6bf)
internal val Panel = Color(0xff11202a)
internal val Ink = Color(0xff050b11)

@Composable internal fun Label(text: String, modifier: Modifier = Modifier, size: Int = 15,
    color: Color = Color.White, bold: Boolean = false, lines: Int = 1, minLines: Int = 1) {
    BasicText(text, modifier, style = TextStyle(color = color, fontSize = size.sp,
        lineHeight = (size * 1.32f).sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal),
        minLines = minLines, maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable internal fun Chip(text: String, selected: Boolean = false,
    modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    PhoneControl(modifier, selected, enabled = enabled, onClick = onClick) { foreground ->
        Label(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), size = 14,
            color = foreground, bold = true, lines = 2)
    }
}

@Composable internal fun Field(value: String, hint: String, modifier: Modifier = Modifier,
    secret: Boolean = false, search: Boolean = false, onChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val shape = RoundedCornerShape(14.dp)
    BasicTextField(value, onChange, modifier.fillMaxWidth().heightIn(min = 52.dp)
        .onFocusChanged { focused = it.isFocused }.background(Panel, shape)
        .border(1.dp, if (focused) Cyan else Color(0xff264451), shape).padding(15.dp), singleLine = true,
        textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Cyan),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = when {
            secret -> KeyboardType.Password
            hint.startsWith("Portal") -> KeyboardType.Uri
            else -> KeyboardType.Text
        }, imeAction = if (search) ImeAction.Search else ImeAction.Default),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }), decorationBox = { content -> Box {
            if (value.isEmpty()) Label(hint, color = Muted, size = 16)
            content()
        } })
}

internal class PhoneSession(app: Application) : AndroidViewModel(app) {
    val live = LiveController(app, viewModelScope, persistGuide = true, restoreLineup = true)
    val api = XtreamClient()
    val vod = DemandPlayback(app, api)
    // In-memory only; survives player routing and Activity recreation on rotation.
    var demand: PhoneDemandSession? = null
    var portal by mutableStateOf("")
    var user by mutableStateOf("")
    var password by mutableStateOf("")
    fun stop() { vod.stop(); live.onBackground() }
    override fun onCleared() = stop()
}

class PhoneActivity : ComponentActivity() {
    private val session by viewModels<PhoneSession>()
    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.isNavigationBarContrastEnforced = false
        setContent {
            val current = session
            val playing = current.live.channel != null || current.vod.selection != null
            DisposableEffect(playing) {
                if (playing) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
                }
                onDispose {
                    if (playing) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }
            // Keep even the native PlayerView inside Android's clock, cutout and button bounds.
            Box(Modifier.fillMaxSize().background(Color.Black)
                .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout))
                .imePadding().background(Ink).clipToBounds()) {
                val account = current.live.account
                if (account == null) {
                    SideEffect { current.demand = null }
                    Login(current)
                } else key(account) {
                    LaunchedEffect(Unit) { current.password = ""; current.user = ""; current.portal = "" }
                    val languages = current.live.languages
                    current.api.languages = languages
                    val demand = rememberPhoneDemandSession(current, account, languages)
                    val network = remember { getSystemService(android.net.ConnectivityManager::class.java) }
                    val unmetered by produceState(false, network) {
                        val listener = object : android.net.ConnectivityManager.NetworkCallback() {
                            override fun onCapabilitiesChanged(n: android.net.Network, c: android.net.NetworkCapabilities) {
                                value = c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                            }
                            override fun onLost(n: android.net.Network) { value = false }
                        }
                        network.registerDefaultNetworkCallback(listener)
                        awaitDispose { network.unregisterNetworkCallback(listener) }
                    }
                    IdleDemandCache(account, current.api, current.live.titleLibrary,
                        !playing && !current.live.busy && current.live.message == null && unmetered)
                    val holder = rememberSaveableStateHolder()
                    if (!playing) holder.SaveableStateProvider("browse") { Browse(current, demand) }
                    else Watch(current)
                }
            }
        }
    }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) session.live.titleLibrary.interruptIdle()
        return super.dispatchTouchEvent(ev)
    }
    override fun onStart() { super.onStart(); LibraryJob.foreground(this) }
    override fun onStop() {
        if (!isChangingConfigurations) {
            session.stop()
            if (session.live.account != null) LibraryJob.background(this)
        }
        super.onStop()
    }
}

@Composable private fun Login(s: PhoneSession) {
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxWidth().height(220.dp)) {
        Image(painterResource(R.drawable.aurora), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Ink.copy(alpha = .20f), Ink))))
    }
    val intro: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.phone_icon), null, Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)))
                Label("L U M E N", Modifier.padding(start = 12.dp), size = 17, color = Cyan, bold = true)
            }
            PhoneNotice(PhoneNoticeKind.Empty, "Connect your TV service", Modifier.fillMaxWidth(),
                detail = "Sign in with your provider’s Xtream Codes account to browse and watch.")
    }
    val fields: @Composable () -> Unit = {
            Field(s.portal, "Portal URL") { s.portal = it }
            Field(s.user, "Username") { s.user = it }
            Field(s.password, "Password", secret = true) { s.password = it }
            if (s.live.busy) PhoneNotice(PhoneNoticeKind.Loading, "Connecting…", Modifier.fillMaxWidth())
            else s.live.message?.let {
                PhoneNotice(PhoneNoticeKind.Error, "Could not connect", Modifier.fillMaxWidth(), detail = it)
            }
            Chip("Connect", true, Modifier.fillMaxWidth(), enabled = !s.live.busy) {
                focus.clearFocus(); s.live.connect(s.portal.trim(), s.user.trim(), s.password)
            }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val spacing = Arrangement.spacedBy(12.dp)
        if (maxWidth >= 600.dp && maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp, 12.dp),
                horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = spacing) { intro() }
                Column(Modifier.weight(1.25f), verticalArrangement = spacing) { fields() }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(26.dp, 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Column(Modifier.widthIn(max = 420.dp), verticalArrangement = spacing) {
                    intro()
                    Spacer(Modifier.height(8.dp))
                    fields()
                }
            }
        }
    }
}

@Composable private fun Browse(s: PhoneSession, demand: PhoneDemandSession) {
    val tabs = PhoneTab.entries
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val holder = rememberSaveableStateHolder()
    val demandHolder = key(demand.languages) { rememberSaveableStateHolder() }
    val phase = phoneAmbientPhase()
    fun selectTab(index: Int) {
        if (tab == index) return
        // A deliberate tab change can lead to Trakt relinking; re-resolve shelf titles on return.
        demand.close()
        tab = index
    }
    BackHandler(tab != 0) { selectTab(0) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp && maxHeight < maxWidth
        Row(Modifier.fillMaxSize()) {
            if (wide) Column(Modifier.width(80.dp).fillMaxHeight().selectableGroup().background(Color(0xff09151c))
                .verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PhoneOrbit(phase, Modifier.padding(vertical = 3.dp))
                tabs.forEach { item -> PhoneTabButton(item, tab == item.ordinal, Modifier.fillMaxWidth()) { selectTab(item.ordinal) } }
            }
            Column(Modifier.weight(1f)) {
                if (!wide) PhoneMasthead(tabs[tab], phase)
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    key(demand.languages) {
                        val tabHolder = if (tab == 1 || tab == 2) demandHolder else holder
                        tabHolder.SaveableStateProvider(tab) {
                            Box(Modifier.fillMaxSize().then(phoneEnterMotion())) {
                                when (tab) {
                                    0, 3 -> PhoneLive(s.live, tab == 3)
                                    1, 2 -> PhoneDemand(s.live, s.api, demand, if (tab == 1) DemandKind.Movies else DemandKind.Series) {
                                        s.live.account?.let { account -> s.vod.start(account, it) }
                                    }
                                    else -> PhoneSettings(s.live)
                                }
                            }
                        }
                    }
                }
                if (!wide) {
                    Spacer(Modifier.fillMaxWidth().height(1.dp).background(Color(0xff264451)))
                    Row(Modifier.fillMaxWidth().selectableGroup().background(Color(0xff09151c)).padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        tabs.forEach { item -> PhoneTabButton(item, tab == item.ordinal, Modifier.weight(1f)) { selectTab(item.ordinal) } }
                    }
                }
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable private fun Watch(s: PhoneSession) {
    val item = s.vod.selection
    val playback = if (item != null) s.vod.playback else s.live.playback
    val player = playback.player
    val phase = playback.phase
    fun exit() { if (item != null) s.vod.stop() else s.live.leavePlayback() }
    BackHandler { exit() }
    var controls by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { ctx -> PlayerView(ctx).apply {
            controllerShowTimeoutMs = 3500
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { controls = it == android.view.View.VISIBLE })
        } }, modifier = Modifier.fillMaxSize(), update = {
            it.setShowBuffering(if (phase == Phase.Watching) PlayerView.SHOW_BUFFERING_ALWAYS else PlayerView.SHOW_BUFFERING_NEVER)
            it.player = player
        }, onRelease = { it.player = null })
        Column(Modifier.fillMaxSize()) {
            if (controls || phase == Phase.Failed) Row(Modifier.fillMaxWidth()
                .then(phoneEnterMotion()).background(Color.Black.copy(alpha = .75f)).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("Back") { exit() }
                Label(item?.name ?: s.live.channel?.name.orEmpty(), Modifier.weight(1f).padding(horizontal = 4.dp), bold = true)
                if (item == null) {
                    Chip("Prev") { s.live.step(-1) }
                    Chip("Next") { s.live.step(1) }
                }
            }
            if (phase != Phase.Watching) Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp),
                contentAlignment = Alignment.Center) {
                val notice = Modifier.widthIn(max = 380.dp).verticalScroll(rememberScrollState())
                if (phase == Phase.Tuning) PhoneNotice(PhoneNoticeKind.Loading, "Opening stream…", notice)
                else {
                    val detail = when (val failure = playback.failure) {
                        PlaybackFailure.Decoder -> "This phone could not decode the stream."
                        PlaybackFailure.Unknown, null -> "Try again or go back to browsing."
                        else -> failure.viewerMessage
                    }
                    PhoneNotice(PhoneNoticeKind.Error, "Stream unavailable", notice, detail = detail) {
                        Chip("Retry", true) { if (item == null) s.live.retry() else s.live.account?.let { s.vod.start(it, item) } }
                    }
                }
            }
        }
    }
}