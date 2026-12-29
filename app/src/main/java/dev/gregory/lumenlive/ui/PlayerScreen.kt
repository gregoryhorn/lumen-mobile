package dev.gregory.lumenlive.ui

import android.view.KeyEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.guide.isOn
import dev.gregory.lumenlive.playback.Phase
import dev.gregory.lumenlive.xtream.Channel
import dev.hermes.tvui.*
import kotlinx.coroutines.delay
import java.time.Instant

internal class PlayerRemote(private val app: LiveController) {
    var shown by mutableStateOf(false)
    var lastInput by mutableIntStateOf(0)
        private set
    private var openingKey: Int? = null
    fun key(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (openingKey == code) {
            if (event.action == KeyEvent.ACTION_UP) openingKey = null
            return true
        }
        if (app.channel == null) return false
        if (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            if (event.action != KeyEvent.ACTION_DOWN) return true
            if (event.repeatCount == 0 && app.playback.phase == Phase.Watching) app.step(if (code == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
            return true
        }
        if (code !in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            lastInput++
            if (!shown && app.playback.phase == Phase.Watching) {
                openingKey = code; shown = true; return true
            }
        }
        return false
    }

    fun reset() { shown = false; openingKey = null }
    fun back() {
        if (shown && app.playback.phase != Phase.Failed) shown = false
        else { reset(); app.leavePlayback() }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable internal fun PlayerScreen(app: LiveController, station: Channel, remote: PlayerRemote, session: TvWindowSession) {
    val player = app.playback.player
    val phase = app.playback.phase
    val failureMessage = app.playback.failure?.viewerMessage.takeIf { phase == Phase.Failed }
    val title = when (phase) {
        Phase.Tuning -> "Tuning ${station.name}…"
        Phase.Watching -> "Playing ${station.name}"
        Phase.Failed -> "Could not play ${station.name}"
    }
    val accessibility = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    val visible = remote.shown || phase != Phase.Watching
    val motion = rememberTvSurfaceMotion(visible)
    val heading = rememberTvSurfaceMotion(phase != Phase.Watching || visible)
    val mode = if (phase == Phase.Failed) "recovery" else "player"
    val state = rememberSaveableTvSceneState(mode, TvFocusAddress(mode,"main",if (phase == Phase.Failed) "Retry playback" else "Return to guide"))
    LaunchedEffect(visible, phase, remote.lastInput) {
        if (visible && phase == Phase.Watching && accessibility?.isEnabled != true) { delay(6_000); remote.shown = false }
    }
    LaunchedEffect(visible, mode) { if (visible) { withFrameNanos { }; session.focusBridge.enterScene(mode) } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { context ->
            PlayerView(context).apply {
                useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                isFocusable = false; isFocusableInTouchMode = false
                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        }, modifier = Modifier.fillMaxSize(), update = { it.player = player }, onRelease = { it.player = null })
        // First-frame state remains available to accessibility even after chrome disappears.
        Box(Modifier.align(Alignment.TopStart).padding(36.u).semantics { liveRegion = LiveRegionMode.Polite }) {
            if (phase != Phase.Watching || visible || heading.keepComposed) {
                Column(BrushPanel(Modifier.padding(2.u).tvSurfaceTravel(heading, 0.u, (-24).u, fadeSurface = true), 24).padding(horizontal = 24.u, vertical = 10.u),
                    verticalArrangement = Arrangement.spacedBy(4.u)) {
                    Label(title, 23, white, true)
                    if (failureMessage != null) Label(failureMessage, 18, dim)
                }
            } else {
                Box(Modifier.size(1.u).semantics { contentDescription = title })
            }
        }
        if (visible || motion.keepComposed) {
            TvScene(session, state, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent, Color(0xb0070e13))))) {
                    val bar = Modifier.align(Alignment.BottomCenter).padding(bottom = 65.u).width(1100.u).height(86.u)
                        .tvSurfaceTravel(motion, originX = 0.u, originY = 46.u, originScaleX = .98f, originScaleY = 1f, fadeSurface = true)
                    Row(BrushPanel(bar, 43).padding(horizontal = 16.u), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.u)) {
                        if (visible) {
                            Spot("Return to guide", Modifier.size(176.u, 57.u), cream, 29, "Guide", action = { remote.reset(); app.leavePlayback() }) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.u), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Mark.Home, 25, ink, true); Label("Guide", 21, ink, true)
                                }
                            }
                            if (phase == Phase.Failed) {
                                Action("Retry playback", "Retry", action = app::retry)
                            } else {
                                if (app.adjacent(-1) != null) Spot("Previous channel", Modifier.size(51.u), radius = 24, action = { app.step(-1) }) { Icon(Mark.Previous) }
                                if (app.adjacent(1) != null) Spot("Next channel", Modifier.size(51.u), radius = 24, action = { app.step(1) }) { Icon(Mark.Next) }
                                Column(Modifier.weight(1f)) {
                                    val now = Instant.now().epochSecond
                                    val data = app.schedules[station.id].orEmpty()
                                    val current = data.firstOrNull { it.isOn(now) }
                                    val next = data.firstOrNull { it.start > now }
                                    Label(station.name, 24, white, true)
                                    Label(listOfNotNull(current?.let { "Now: ${it.title}" }, next?.let { "Next: ${it.title}" })
                                        .joinToString("   ·   ").ifEmpty { "Programme information unavailable" }, 18, dim)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
