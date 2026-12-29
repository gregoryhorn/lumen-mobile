package dev.gregory.lumenlive.ui

import android.content.Context
import android.view.KeyEvent
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.gregory.lumenlive.playback.LivePlayback
import dev.gregory.lumenlive.playback.Phase
import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.XtreamClient
import dev.hermes.tvui.*

internal data class DemandSelection(val name: String, val id: String, val extension: String, val episode: Boolean,
    val sync: dev.gregory.lumenlive.trakt.SyncTitle? = null)

internal class DemandPlayback(context: Context, private val api: XtreamClient) {
    val playback = LivePlayback(context, api.mediaHttp)
    var selection by mutableStateOf<DemandSelection?>(null)
        private set

    var controls by mutableStateOf(true)
    var interaction by mutableIntStateOf(0)
    private var opening: Int? = null
    fun handle(event: KeyEvent): Boolean {
        if (selection == null) return false
        if (opening == event.keyCode) {
            if (event.action == KeyEvent.ACTION_UP) opening = null
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.keyCode !in listOf(KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) return false
        interaction++
        if (controls) return false
        opening = event.keyCode
        controls = true
        return true
    }

    fun start(account: Account, item: DemandSelection) {
        stop()
        controls = true
        opening = null
        selection = item
        try { playback.tune(api.onDemandStream(account, item.id, item.extension, item.episode), sync = item.sync) {} }
        catch (_: Exception) { api.clearMediaSession(); playback.failed() }
    }

    fun stop() {
        if (selection == null) return
        playback.stop()
        api.clearMediaSession()
        selection = null
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable internal fun DemandPlayerScreen(
    source: DemandPlayback, item: DemandSelection, account: Account, session: TvWindowSession,
) {
    val player = source.playback.player
    val phase = source.playback.phase
    var show by remember(item) { mutableStateOf(true) }
    var playing by remember(player) { mutableStateOf(player?.isPlaying == true) }
    var ended by remember(player) { mutableStateOf(player?.playbackState == Player.STATE_ENDED) }
    LaunchedEffect(playing, source.interaction, phase) {
        if (playing && phase == Phase.Watching) {
            delay(5500)
            source.controls = false
        } else source.controls = true
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { ended = state == Player.STATE_ENDED }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    val scene = rememberSaveableTvSceneState("demand-player", TvFocusAddress("demand-player", "main", "Return to titles"))
    LaunchedEffect(session, source.controls) { if (source.controls) { withFrameNanos { }; session.focusBridge.enterScene("demand-player") } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { context -> PlayerView(context).apply {
            useController = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } }, modifier = Modifier.fillMaxSize(), update = { it.player = player }, onRelease = { it.player = null })
        val visible = source.controls || phase != Phase.Watching
        val motion = rememberTvSurfaceMotion(visible)
        val heading = rememberTvSurfaceMotion(visible && (show || phase != Phase.Watching))
        if (visible || motion.keepComposed) TvScene(session, scene, Modifier.fillMaxSize(), onUnconsumedDirection = { true }) {
            Box(Modifier.fillMaxSize().padding(40.u)) {
                val status = when (phase) {
                    Phase.Tuning -> "Loading ${item.name}…"
                    Phase.Watching -> when { ended -> "Finished: ${item.name}"; playing -> "Playing ${item.name}"; else -> item.name }
                    Phase.Failed -> "Could not play ${item.name}"
                }
                if ((visible && (show || phase != Phase.Watching)) || heading.keepComposed) {
                    Column(BrushPanel(Modifier.align(Alignment.TopStart).tvSurfaceTravel(heading, 0.u, (-24).u, fadeSurface = true), 24).padding(horizontal = 24.u, vertical = 12.u)
                        .semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.u)) {
                        Label(status, 25, white, true)
                        if (phase == Phase.Failed) source.playback.failure?.viewerMessage?.let { Label(it, 21, white) }
                    }
                }
                Row(BrushPanel(Modifier.align(Alignment.BottomCenter).tvSurfaceTravel(motion, 0.u, 46.u, fadeSurface = true), 28).padding(15.u), horizontalArrangement = Arrangement.spacedBy(14.u)) {
                    Action("Return to titles", "Back to browse", true, action = source::stop)
                    if (phase == Phase.Failed) Action("Retry on demand", "Retry") { source.start(account, item) }
                    if (phase == Phase.Watching) {
                        Action("Seek backward", "−10 seconds") { player?.seekBack() }
                        Action("Pause or play", if (ended) "Replay" else if (playing) "Pause" else "Play") {
                            if (playing) player?.pause() else { if (ended) player?.seekTo(0L); player?.play() }
                        }
                        Action("Seek forward", "+10 seconds") { player?.seekForward() }
                        Action("On demand title", if (show) "Hide title" else "Show title") { show = !show }
                    }
                }
            }
        }
    }
}
