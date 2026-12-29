package dev.gregory.lumenlive.mobile

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.gregory.lumenlive.LiveController
import dev.gregory.lumenlive.trakt.Trakt
import dev.gregory.lumenlive.trakt.TraktState

private enum class SettingsPrompt { Pairing, Disconnect, Disconnecting, SignOut }

@Composable
internal fun PhoneSettings(live: LiveController) {
    val context = LocalContext.current
    val trakt = remember(context) { Trakt(context) }
    var state by remember(trakt) { mutableStateOf(TraktState(linked = trakt.isLinked())) }
    var sync by remember(trakt) { mutableStateOf(trakt.syncEnabled) }
    var prompt by remember(trakt) { mutableStateOf<SettingsPrompt?>(null) }
    val languages = live.languages
    val action = Modifier.fillMaxWidth().heightIn(min = 48.dp)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsPanel("Languages") {
            Note("English and unlabelled content stay visible. Filters use provider labels, not audio tracks.")
            SettingsSwitch("Arabic", languages.arabic, !live.busy) {
                live.updateLanguages(live.languages.copy(arabic = it))
            }
            SettingsSwitch("Other languages", languages.other, !live.busy) {
                live.updateLanguages(live.languages.copy(other = it))
            }
            if (live.busy) Note("Updating catalogue…")
        }
        SettingsPanel("Trakt") {
            if (!trakt.configured) Note("Trakt is unavailable in this build.")
            state.error?.let { Label(it, color = Gold, lines = Int.MAX_VALUE) }
            if (state.linked) {
                Label("Connected on this device", color = Cyan)
                if (trakt.configured) {
                    Note("Playback sync shares your progress and watched titles with Trakt.")
                    SettingsSwitch("Playback sync", sync) {
                        trakt.syncEnabled = it
                        sync = it
                    }
                }
                Chip("Disconnect Trakt", modifier = action) { prompt = SettingsPrompt.Disconnect }
            } else if (trakt.configured) {
                Note("Connect to see your personal lists and calendar. Playback sync starts off.")
                Chip("Connect Trakt", selected = true, modifier = action) { prompt = SettingsPrompt.Pairing }
            }
        }
        SettingsPanel("Provider account") {
            Chip("Sign out", modifier = action) { prompt = SettingsPrompt.SignOut }
        }
    }

    val current = prompt ?: return
    val dismiss = { if (prompt != SettingsPrompt.Disconnecting) prompt = null }
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            when (current) {
                SettingsPrompt.Pairing -> SettingsPanel("Connect Trakt") {
                    var activation by remember { mutableStateOf<Pair<String, String>?>(null) }
                    LaunchedEffect(trakt) {
                        state = trakt.connect { url, code -> activation = url to code }
                        sync = trakt.syncEnabled
                        prompt = null
                    }
                    val details = activation
                    if (details == null) Note("Requesting a code…")
                    else Activation(details.first, details.second)
                    Chip("Cancel", modifier = action, onClick = dismiss)
                }
                SettingsPrompt.Disconnect -> SettingsPanel("Disconnect Trakt?") {
                    Note("This turns off playback sync on this device. Your Trakt history stays intact.")
                    Chip("Cancel", modifier = action, onClick = dismiss)
                    Chip("Disconnect", modifier = action) { prompt = SettingsPrompt.Disconnecting }
                }
                SettingsPrompt.Disconnecting -> SettingsPanel("Disconnecting…") {
                    LaunchedEffect(trakt) {
                        state = trakt.disconnect()
                        sync = trakt.syncEnabled
                        prompt = null
                    }
                }
                SettingsPrompt.SignOut -> SettingsPanel("Sign out of Lumen?") {
                    Note("This removes the saved provider login, recent channels and cached catalogue from this device.")
                    if (state.linked) Note("Trakt stays connected. To unlink it first, cancel and tap Disconnect Trakt.")
                    Chip("Cancel", modifier = action, onClick = dismiss)
                    Chip("Sign out", modifier = action) {
                        prompt = null
                        live.signOut()
                    }
                }
            }
        }
    }
}

@Composable
private fun Activation(url: String, code: String) {
    val browser = LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    Note("Open the address below, enter this code and approve Lumen. Then return here.")
    Label(code, size = 28, color = Gold, bold = true, lines = 2)
    Label(url, color = Cyan, lines = Int.MAX_VALUE)
    val uri = Uri.parse(url)
    if (uri.scheme == "https" && uri.host in setOf("trakt.tv", "www.trakt.tv", "auth.trakt.tv")) {
        Chip("Open Trakt", selected = true, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            failed = runCatching { browser.openUri(url) }.isFailure
        }
    }
    Note(if (failed) "Could not open a browser. Use the address on another device." else "Waiting for approval…")
}

@Composable
private fun SettingsPanel(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label(title, size = 19, bold = true, lines = 2)
        content()
    }
}

@Composable
private fun Note(text: String) = Label(text, size = 14, color = Muted, lines = Int.MAX_VALUE)

@Composable
private fun SettingsSwitch(text: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label(text, Modifier.weight(1f), lines = 3)
        Label(if (checked) "On" else "Off", color = if (enabled && checked) Cyan else Muted, bold = true)
    }
}
