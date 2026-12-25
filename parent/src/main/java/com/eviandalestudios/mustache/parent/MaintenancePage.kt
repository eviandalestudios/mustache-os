package com.eviandalestudios.mustache.parent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.eviandalestudios.mustache.link.Maintenance
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.UpdateStep
import com.eviandalestudios.mustache.link.WifiNetwork

/** Asks for this phone's fingerprint or PIN, with the reason, and goes on if it was right. */
typealias Prove = (why: String, then: () -> Unit) -> Unit

private enum class Ask { WIFI, MAIN_APP, RESTART, PIN }

/** What the Maintenance screen on the player does, from here. Straight to the player, like the rest. */
@Composable
fun MaintenancePage(m: ParentModel, p: Player, prove: Prove) {
    val s = p.status ?: return
    val x = s.maintenance
    if (x == null) {
        Small("This player's Mustache OS (${s.version}) is too old for this. Update it once on the player: open Maintenance there and tap Update Mustache OS.",
            Modifier.padding(top = 16.dp))
        return
    }
    val here = m.reach == Reach.OK
    var ask by remember { mutableStateOf<Ask?>(null) }
    var joining by remember { mutableStateOf<WifiNetwork?>(null) }
    if (here) Small("These happen on the player right away.", Modifier.padding(top = 16.dp))

    Section("Mustache OS") {
        val ready = x.updateVersion
        Line("Version ${s.version}", updateText(x)) {
            if (x.update == UpdateStep.READY && ready != null)
                Action("Install $ready", here) { m.maintain(Request.InstallUpdate(ready)) }
            else if (x.update !in listOf(UpdateStep.CHECKING, UpdateStep.DOWNLOADING, UpdateStep.INSTALLING))
                Action("Check for an update", here) { m.maintain(Request.CheckUpdate) }
        }
        Line("Restart the player", "Takes about a minute. Music stops.") { Action("Restart", here) { ask = Ask.RESTART } }
    }
    Section("Open it up") {
        Toggle("Install apps", if (x.installMin > 0) "On for ${x.installMin} more min. Turn it off when you're done, then allow the new app under Apps."
            else "Opens the Play Store on the player, for 30 minutes at most.", x.installMin > 0, here) { on ->
            if (on) prove("To open the Play Store on ${p.name}") { m.maintain(Request.AllowInstalls(true)) }
            else m.maintain(Request.AllowInstalls(false))
        }
        Toggle("Unlock the player", if (x.unlockMin > 0) "Unlocked for ${x.unlockMin} more min, or until someone presses Home."
            else "For 10 minutes, or until someone presses Home. For sign-ins and questions from Android that the lock keeps away.", x.unlockMin > 0, here) { on ->
            if (on) prove("To unlock ${p.name}") { m.maintain(Request.Unlock(true)) }
            else m.maintain(Request.Unlock(false))
        }
        Toggle("PC connection", if (x.pc) "On. A PC that was allowed once can get past the lock, so turn it off when you don't need it."
            else "For setting up or repairing with a cable. Also unlocks the player for 10 minutes, to tap Allow there.", x.pc, here) { on ->
            if (on) prove("To let a PC connect to ${p.name}") { m.maintain(Request.AllowPc(true)) }
            else m.maintain(Request.AllowPc(false))
        }
        Line("PIN for Maintenance", "Forgot it? Set a new one here.") {
            Action("New PIN", here) { prove("To set a new PIN on ${p.name}") { ask = Ask.PIN } }
        }
    }
    Section("Wi-Fi") {
        Line(when {
            x.joining != null -> "Joining ${x.joining}..."
            x.wifi != null -> "Connected to ${x.wifi}"
            x.wifiConnected -> "Connected"
            else -> "Not connected"
        }, x.wifiProblem ?: if (m.overBluetooth) "This phone is talking to the player with Bluetooth." else null) {
            if (x.joining == null) Action("Networks", here) { ask = Ask.WIFI }
        }
    }
    Section("Home screen") {
        val mainApp = s.apps.find { it.pkg == x.mainApp }?.label ?: x.mainApp
        Line("Main app", "$mainApp. The big button opens it.") { Action("Choose", here) { ask = Ask.MAIN_APP } }
        Toggle("Open the main app straight away", "Instead of showing the home screen.", x.openStraight, here) { m.maintain(Request.SetOpenStraight(it)) }
        Toggle("Light look", "White screens instead of black ones.", x.light, here) { m.maintain(Request.SetLook(it)) }
    }
    Section("More") {
        Toggle("Find my player", "Keeps location on for Google's Find My Device. Uses some battery.", x.findMyPlayer, here) { m.maintain(Request.SetFindMyPlayer(it)) }
        Small("Android's own settings, connecting another phone and uninstalling Mustache OS are only in Maintenance on the player.", Modifier.padding(top = 10.dp))
    }

    when (ask) {
        Ask.WIFI -> WifiDialog(m, { ask = null }) { n ->
            ask = null
            if (n.saved || n.security == WifiNetwork.OPEN) m.maintain(Request.JoinWifi(n.ssid, n.security)) else joining = n
        }
        Ask.MAIN_APP -> ChoiceDialog("Which app should the big button open?", s.apps.map { it.pkg }, x.mainApp,
            { pkg -> s.apps.find { it.pkg == pkg }?.label ?: pkg }, { ask = null }) { m.maintain(Request.SetMainApp(it)) }
        Ask.RESTART -> AlertDialog({ ask = null },
            { TextButton({ ask = null; m.maintain(Request.Restart, "${p.name} is restarting. It answers again in about a minute.") }) { Text("Restart", color = LakeText) } },
            dismissButton = { TextButton({ ask = null }) { Text("Cancel", color = LakeText) } }, containerColor = Card,
            title = { Text("Restart ${p.name}?", style = MaterialTheme.typography.headlineSmall) },
            text = { Text("Music stops. It comes back locked, with the same rules.") })
        Ask.PIN -> SecretDialog("New PIN for ${p.name}", "6 digits. The old PIN stops working.", "Set PIN", digits = true, { it.length == 6 }, { ask = null }) {
            m.maintain(Request.SetPin(it), "The new PIN works now.")
        }
        null -> {}
    }
    joining?.let { n ->
        SecretDialog(n.ssid, "The Wi-Fi password. It goes straight to the player and isn't kept on this phone.", "Join", digits = false,
            { it.length in (if (n.security == "wep") 5 else 8)..63 }, { joining = null }) { m.maintain(Request.JoinWifi(n.ssid, n.security, it)) }
    }
}

private fun updateText(x: Maintenance) = when (x.update) {
    UpdateStep.IDLE -> "Updates come over the player's Wi-Fi."
    UpdateStep.CHECKING -> "Checking..."
    UpdateStep.LATEST -> "This is the latest version."
    UpdateStep.READY -> "Version ${x.updateVersion} is ready. The PIN, rules and apps stay as they are."
    UpdateStep.DOWNLOADING -> "Downloading: ${x.updatePercent}%"
    UpdateStep.INSTALLING -> "Installing. The player is back in a minute."
    UpdateStep.FAILED -> x.updateProblem ?: "The update didn't work."
}

@Composable
private fun Action(text: String, enabled: Boolean, onClick: () -> Unit) =
    TextButton(onClick, enabled = enabled) { Text(text, color = if (enabled) LakeText else InkSoft) }

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, enabled: Boolean, set: (Boolean) -> Unit) = Line(title, detail) {
    Switch(on, set, Modifier.semantics { contentDescription = title }, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = LakeText))
}

@Composable
private fun WifiDialog(m: ParentModel, close: () -> Unit, pick: (WifiNetwork) -> Unit) {
    LaunchedEffect(Unit) { m.lookForWifi() }
    val networks = m.wifi
    AlertDialog(
        onDismissRequest = close, containerColor = Card,
        title = { Text("Wi-Fi near the player", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (networks == null) Text("Looking...")
                else if (networks.isEmpty()) Text("The player sees no networks.")
                for (n in networks.orEmpty()) {
                    val can = !n.current && n.security != WifiNetwork.WORK
                    Column((if (can) Modifier.clickable { pick(n) } else Modifier).fillMaxWidth().padding(vertical = 10.dp)) {
                        Text(n.ssid, style = MaterialTheme.typography.titleMedium)
                        Small(when {
                            n.current -> "Connected"
                            n.saved -> "Saved"
                            n.security == WifiNetwork.OPEN -> "Open, no password"
                            n.security == WifiNetwork.WORK -> "Work or school sign-in: only on the player"
                            else -> "Password"
                        } + ". Signal ${n.bars} of 4")
                    }
                }
                if (!m.overBluetooth) Small("If the player moves to a Wi-Fi this phone isn't on, only Bluetooth reaches it. Turn that on first, under This player.",
                    Modifier.padding(top = 10.dp))
            }
        },
        confirmButton = { TextButton(close) { Text("Cancel", color = LakeText) } },
        dismissButton = { TextButton({ m.lookForWifi() }, enabled = networks != null) { Text("Look again", color = LakeText) } },
    )
}

/** A password or a PIN. */
@Composable
private fun SecretDialog(
    title: String, detail: String, action: String, digits: Boolean, good: (String) -> Boolean, close: () -> Unit, done: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(digits) } // a new PIN is there to be read and remembered
    AlertDialog(
        onDismissRequest = close, containerColor = Card,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column {
                Small(detail, Modifier.padding(bottom = 10.dp))
                OutlinedTextField(
                    text, { new -> text = if (digits) new.filter { it in '0'..'9' }.take(6) else new.take(63) }, singleLine = true,
                    visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = if (digits) KeyboardType.NumberPassword else KeyboardType.Password),
                )
                if (!digits) TextButton({ show = !show }) { Text(if (show) "Hide" else "Show", color = LakeText) }
            }
        },
        confirmButton = { TextButton({ close(); done(text) }, enabled = good(text)) { Text(action, color = if (good(text)) LakeText else InkSoft) } },
        dismissButton = { TextButton(close) { Text("Cancel", color = LakeText) } },
    )
}
