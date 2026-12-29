package dev.gregory.lumenlive.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import dev.gregory.lumenlive.trakt.Trakt
import dev.gregory.lumenlive.trakt.TraktState
import kotlinx.coroutines.launch

@Composable internal fun TraktSheet(manage: Boolean = true, close: () -> Unit) {
    val context = LocalContext.current
    val trakt = remember(context) { Trakt(context) }
    val scope = rememberCoroutineScope()
    val account = remember { FocusRequester() }
    var state by remember(trakt) { mutableStateOf(TraktState(linked = trakt.isLinked())) }
    var sync by remember(trakt) { mutableStateOf(trakt.syncEnabled) }
    var busy by remember { mutableStateOf(false) }
    var activation by remember { mutableStateOf<Pair<String, String>?>(null) }
    var confirming by remember { mutableStateOf(false) }
    BackHandler { if (confirming) confirming = false else close() }

    fun submit(operation: suspend () -> TraktState) {
        if (busy) return
        busy = true
        scope.launch {
            state = operation()
            activation = null
            sync = trakt.syncEnabled
            busy = false
        }
    }

    val code = activation
    when {
        code != null -> {
            Label("Open this address on your phone or computer", 24, dim)
            Label(code.first, 34, white, true)
            Label("Enter this code and approve Lumen", 24, dim)
            Label(code.second, 64, cream, true, 6f)
            Label("Waiting for approval…", 23, mint)
        }
        busy -> Label(if (state.linked) "Disconnecting…" else "Connecting…", 24, dim)
        confirming -> {
            Label("Disconnect Trakt from this TV?", 26, white, true)
            Label("This turns off playback sync for everyone on this TV. Your Trakt history stays intact.", 22, dim)
        }
        else -> {
            if (!trakt.configured) Label("Trakt is not configured in this build. A Trakt client ID is required.", 24, cream)
            else {
                Label(if (state.linked) "Trakt is connected on this TV." else "Connect Trakt", 26, white, true)
                Label("The connection is shared on this TV until you disconnect.", 22, dim)
                Label("Playback sync shares progress and watched titles with Trakt. Sync is off by default.", 22, dim)
            }
            state.error?.let { Label(it, 23, cream, true) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(20.u)) {
        Action("Close", if (manage) "Settings" else "Back", action = close)
        val modifier = Modifier.focusRequester(account)
        when {
            confirming -> Action("Trakt account", "Cancel", true, modifier = modifier) { confirming = false }
            state.linked && trakt.configured -> {
                Action("Trakt account", if (sync) "Playback sync: On" else "Playback sync: Off",
                    primary = sync, enabled = !busy, modifier = modifier.width(300.u)) {
                    sync = !sync
                    trakt.syncEnabled = sync
                }
            }
            !state.linked && trakt.configured -> {
                Action("Trakt account", if (busy) "Cancel" else "Connect", true, modifier = modifier) {
                    if (busy) close() else submit {
                        trakt.connect { url, userCode -> activation = url to userCode }
                    }
                }
            }
        }
        if (state.linked) Action("Disconnect", if (confirming) "Confirm" else "Disconnect", enabled = !busy) {
            if (confirming) {
                confirming = false
                submit { trakt.disconnect() }
            } else {
                confirming = true
            }
        }
    }
    LaunchedEffect(confirming, busy, state.linked) {
        if (confirming || (!busy && trakt.configured)) account.requestFocus()
    }
}
