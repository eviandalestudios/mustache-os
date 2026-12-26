package com.eviandalestudios.mustache.parent

import android.app.KeyguardManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.eviandalestudios.mustache.link.APP_PERMISSIONS
import com.eviandalestudios.mustache.link.AppInfo
import com.eviandalestudios.mustache.link.AppRule
import com.eviandalestudios.mustache.link.Bedtime
import com.eviandalestudios.mustache.link.Block
import com.eviandalestudios.mustache.link.LogEvent
import com.eviandalestudios.mustache.link.Pairing
import com.eviandalestudios.mustache.link.PlayerStatus
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Page(val title: String) { HOME(""), APPS("Apps"), TIME("Time"), ACTIVITY("Activity"), MAINTENANCE("Maintenance"), PLAYER("This player") }

class MainActivity : ComponentActivity() {
    private val model: ParentModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val bars = if (night) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        enableEdgeToEdge(bars, bars)
        if (savedInstanceState == null) testPairing(intent)
        // While the app is open, keep asking: the player answers only when it's awake.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { model.poll(); delay(5_000) } }
        }
        setContent { ParentTheme { App(model, ::scan, ::withBluetooth, ::prove) } }
    }

    private var afterAsking: (() -> Unit)? = null
    private val askBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (model.bluetoothAllowed) afterAsking?.invoke()
        else model.message = "Without that permission this phone can only use Wi-Fi. You can allow it in Android's settings for Mustache OS Parent Controls."
        afterAsking = null
    }

    private fun withBluetooth(then: () -> Unit) {
        if (model.bluetoothAllowed) then()
        else { afterAsking = then; askBluetooth.launch(BluetoothPhone.PERMISSIONS.toTypedArray()) }
    }

    private var afterProof: (() -> Unit)? = null
    private val askProof = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) afterProof?.invoke()
        afterProof = null
    }

    /**
     * What opens the player up asks for this phone's own screen lock (fingerprint, face or PIN)
     * first: the phone may be unlocked in a child's hands. No screen lock, no opening up.
     */
    private fun prove(why: String, then: () -> Unit) {
        val lock = getSystemService(KeyguardManager::class.java)
        if (!lock.isDeviceSecure) {
            model.message = "Give this phone a screen lock first, in Android's settings. Otherwise any child who picks it up could do this."
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            afterProof = then
            @Suppress("DEPRECATION") // the way for Android 10 and older
            askProof.launch(lock.createConfirmDeviceCredentialIntent("Is it you?", why) ?: return)
            return
        }
        // Not the way above: asked twice in a short time, newer Android can close that question before it shows.
        BiometricPrompt.Builder(this).setTitle("Is it you?").setDescription(why)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build().authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = then()
                override fun onAuthenticationError(code: Int, text: CharSequence) {
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) model.message = "Nothing changed: $text"
                }
            })
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); testPairing(intent) }

    /** Emulators have no camera: test builds take the code from adb, see tools/parent-test.py. */
    private fun testPairing(i: Intent) {
        if (!BuildConfig.DEBUG) return
        val code = Pairing.decode(i.getStringExtra("pair") ?: return) ?: return
        model.pair(i.getStringExtra("host")?.let { code.copy(hosts = listOf(it)) }?.encode() ?: code.encode())
    }

    private val scanner = registerForActivityResult(ScanContract()) { r ->
        val code = r.contents
        if (code != null) model.pair(code)
        else if (r.originalIntent?.hasExtra(Intents.Scan.MISSING_CAMERA_PERMISSION) == true)
            model.message = "Scanning needs the camera. You can allow it in Android's settings for Mustache OS Parent Controls."
    }

    private fun scan() = scanner.launch(
        ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false)
            .setPrompt("Point the camera at the code on the player")
    )
}

@Composable
private fun App(m: ParentModel, scan: () -> Unit, withBluetooth: (() -> Unit) -> Unit, prove: Prove) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val player = m.player
    if (player == null && page != Page.HOME) page = Page.HOME
    BackHandler(page != Page.HOME) { page = Page.HOME }
    Box(Modifier.fillMaxSize().background(Paper).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        // A fresh scroll position per page.
        androidx.compose.runtime.key(page) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                if (player == null) Welcome(m, scan)
                else {
                    if (page != Page.HOME) {
                        TextButton({ page = Page.HOME }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("← ${player.name}", color = LakeText) }
                        Text(page.title, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.displaySmall)
                        DoubleRule()
                        ReachNote(m, player)
                    }
                    when (page) {
                        Page.HOME -> Home(m, player, scan) { page = it }
                        Page.APPS -> Apps(m, player)
                        Page.TIME -> Time(m, player)
                        Page.ACTIVITY -> Activity(m, player)
                        Page.MAINTENANCE -> MaintenancePage(m, player, if (player.isSample) { _, then -> then() } else prove)
                        Page.PLAYER -> ThisPlayer(m, player, scan, withBluetooth)
                    }
                }
                Spacer(Modifier.height(72.dp))
            }
        }
        m.bluetoothOffer?.let { code ->
            AlertDialog({ m.bluetoothOffer = null },
                { TextButton({ m.bluetoothOffer = null; withBluetooth { m.pair(code, bluetooth = true) } }) { Text("Use Bluetooth", color = LakeText) } },
                dismissButton = { TextButton({ m.bluetoothOffer = null }) { Text("Cancel", color = LakeText) } }, containerColor = Card,
                title = { Text("Not found on this Wi-Fi", style = MaterialTheme.typography.headlineSmall) },
                text = { Text("Put this phone on the same Wi-Fi as the player and scan again, or connect with Bluetooth. Keep the code open on the player and stay close to it.") })
        }
        m.message?.let { text ->
            LaunchedEffect(text) { delay(7_000); m.message = null }
            Text(
                text, Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth().background(Ink)
                    .clickable { m.message = null }.padding(16.dp), color = Paper,
            )
        }
    }
}

@Composable
private fun Welcome(m: ParentModel, scan: () -> Unit) {
    Label("Eviandale Studios")
    Text("Mustache OS Parent Controls", Modifier.padding(top = 4.dp, bottom = 14.dp), style = MaterialTheme.typography.displaySmall)
    DoubleRule()
    Text("Choose the apps on your child's Mustache OS player, set time limits and a bedtime, and see what was used.", Modifier.padding(top = 20.dp))
    Section("Connect a player") {
        Line("1. On the player, open Maintenance", "Tap the top right corner 5 times fast, then enter your PIN.")
        Line("2. Tap Parent phone", "A code appears on its screen.")
        Line("3. Scan it with this phone", if (BluetoothPhone.POSSIBLE) "Use the same Wi-Fi if you can. Bluetooth works too." else "Use the same Wi-Fi as the player.")
    }
    MainButton("Scan the code", Modifier.padding(top = 20.dp).fillMaxWidth(), onClick = scan)
    QuietButton("Try a sample player", Modifier.padding(top = 10.dp).fillMaxWidth()) { m.trySample() }
    Small("Your phone talks straight to the player. There is no account, and nothing is sent to us or anyone else.", Modifier.padding(top = 16.dp))
    PrivacyLink()
}

/** Google Play wants the privacy policy in the app too, not only in the store. */
@Composable
private fun PrivacyLink() {
    val browser = LocalUriHandler.current
    // A phone without a browser can't open it; the lines above it say the same in short.
    TextButton({ runCatching { browser.openUri("https://eviandalestudios.com/mustacheosparentcontrols/privacy") } },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("Privacy policy", color = LakeText) }
}

@Composable
private fun ReachNote(m: ParentModel, p: Player) {
    val text = when {
        p.isSample -> "This is a sample player, to look around. Nothing here changes a real one."
        m.reach == Reach.REMOVED -> "The player no longer knows this phone. Scan its code again, or remove it here under This player."
        m.reach == Reach.AWAY && p.waiting != null ->
            "The player is asleep or out of reach. Your changes are kept here and sent the next time this app reaches it."
        m.reach == Reach.AWAY -> "The player is asleep or out of reach. Last seen ${ago(p.seenAt)}. Its rules keep working."
        else -> return
    }
    Text(text, Modifier.padding(top = 14.dp).fillMaxWidth().background(Wash).padding(14.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Home(m: ParentModel, p: Player, scan: () -> Unit, go: (Page) -> Unit) {
    val s = p.status
    if (m.players.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        m.players.forEach { other ->
            TextButton({ m.select(other.pairing.id) }) { Text(other.name, color = if (other === p) Ink else LakeText) }
        }
    }
    Label(if (m.players.size > 1) "Mustache OS Parent Controls" else p.name)
    Text(headline(m, p), Modifier.padding(top = 4.dp, bottom = 14.dp), style = MaterialTheme.typography.displaySmall)
    DoubleRule()
    ReachNote(m, p)
    if (s == null) return
    ClockNote(m, p)

    val usedMin = today(s) / 60
    val limit = dayLimit(p)
    Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(minutes(usedMin), style = MaterialTheme.typography.headlineSmall)
        Small(if (limit == null) "today, no daily limit" else "of ${minutes(limit.toLong())} today", Modifier.padding(bottom = 3.dp))
    }
    if (limit != null) Bar(if (limit == 0) 1f else usedMin.toFloat() / limit, Modifier.padding(top = 8.dp))
    Small("Battery ${s.batteryPercent}%" + (if (s.charging) ", charging" else "") + (if (m.overBluetooth) ". Connected with Bluetooth" else ""), Modifier.padding(top = 8.dp))

    val paused = p.rules.paused
    if (paused) MainButton("Let it play again", Modifier.padding(top = 20.dp).fillMaxWidth()) { m.change { it.copy(paused = false) } }
    else MainButton("Pause the player now", Modifier.padding(top = 20.dp).fillMaxWidth()) { m.change { it.copy(paused = true) } }

    Section("Extra time") {
        val free = s.freeUntil > System.currentTimeMillis()
        Small(
            if (free) "No limits or bedtime until ${clock(s.freeUntil)}."
            else "Limits and bedtime are off for that long, starting now.", Modifier.padding(bottom = 10.dp),
        )
        if (free) QuietButton("End extra time", Modifier.fillMaxWidth()) { m.giveTime(0) }
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (min in listOf(15, 30, 60)) QuietButton(minutes(min.toLong()), Modifier.weight(1f), !paused) { m.giveTime(min) }
        }
    }
    Section("Rules") {
        val allowed = s.apps.count { isAllowed(p, it.pkg, it.allowed) }
        Line("Apps", "$allowed of ${s.apps.size} allowed", { go(Page.APPS) }) { Arrow() }
        Line("Time limits and bedtime", timeSummary(p), { go(Page.TIME) }) { Arrow() }
    }
    Section("More") {
        Line("Activity", "What was used, and when", { go(Page.ACTIVITY) }) { Arrow() }
        Line("Maintenance", "Restart, Wi-Fi, PIN, installing apps", { go(Page.MAINTENANCE) }) { Arrow() }
        Line("This player", "Name, volume limit, version, remove", { go(Page.PLAYER) }) { Arrow() }
        Line("Add another player", onClick = scan) { Arrow() }
    }
}

@Composable fun Arrow() = Text("→", color = LakeText, style = MaterialTheme.typography.titleMedium)

@Composable
private fun Bar(part: Float, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(10.dp).background(Wash)) {
    Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().background(Lake))
}

@Composable
private fun Apps(m: ParentModel, p: Player) {
    var limitFor by remember { mutableStateOf<String?>(null) }
    var permissionsFor by remember { mutableStateOf<String?>(null) }
    Small("Apps installed on the player. To install a new one, go to Maintenance and turn on Install apps.", Modifier.padding(top = 16.dp, bottom = 8.dp))
    for (app in p.status?.apps.orEmpty()) {
        val on = isAllowed(p, app.pkg, app.allowed)
        val limit = p.rules.apps[app.pkg]?.limitMin
        // Only an app that is on the player's home screen, and asks for something, has a choice here.
        val asks = app.asks.orEmpty().filter { it in APP_PERMISSIONS }
        val choice = on && app.allowed && asks.isNotEmpty()
        val may = app.may.orEmpty().mapNotNull { APP_PERMISSIONS[it] }
        Line(app.label, if (!choice) null else if (may.isEmpty()) "Uses nothing extra. Tap to change." else "May use: " + may.joinToString(", ").lowercase(),
            if (choice) ({ permissionsFor = app.pkg }) else null, end = {
            if (on) TextButton({ limitFor = app.pkg }) { Text(limit?.let { minutes(it.toLong()) + " a day" } ?: "Set limit", color = LakeText) }
            Switch(
                on, { new -> m.change { it.copy(apps = it.apps + (app.pkg to AppRule(new, limit))) } },
                Modifier.semantics { contentDescription = "Allow ${app.label}" },
                colors = SwitchDefaults.colors(checkedTrackColor = LakeText),
            )
        })
    }
    limitFor?.let { pkg ->
        LimitDialog(p.status?.apps?.find { it.pkg == pkg }?.label ?: pkg, p.rules.apps[pkg]?.limitMin, { limitFor = null }) { min ->
            m.change { it.copy(apps = it.apps + (pkg to AppRule(true, min))) }
        }
    }
    p.status?.apps?.find { it.pkg == permissionsFor }?.let { app ->
        PermissionDialog(app, { permissionsFor = null }) { may -> m.allowToUse(app.pkg, may) }
    }
}

/** What one app may use besides playing. The player never asks the child; this is where it is decided. */
@Composable
private fun PermissionDialog(app: AppInfo, close: () -> Unit, set: (List<String>) -> Unit) {
    val asks = app.asks.orEmpty().filter { it in APP_PERMISSIONS }
    var may by remember { mutableStateOf(app.may.orEmpty().filter { it in asks }) }
    AlertDialog(
        onDismissRequest = close, containerColor = Card, shape = androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
        title = { Text(app.label, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Small("What this app may use on the player. Everything is off until you turn it on.", Modifier.padding(bottom = 8.dp))
                for (id in asks) {
                    val name = APP_PERMISSIONS[id] ?: id
                    Line(name) {
                        Switch(
                            id in may, { on -> may = if (on) may + id else may - id },
                            Modifier.semantics { contentDescription = "$name for ${app.label}" },
                            colors = SwitchDefaults.colors(checkedTrackColor = LakeText),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ set(may); close() }) { Text("Save", color = LakeText) } },
        dismissButton = { TextButton(close) { Text("Cancel", color = LakeText) } },
    )
}

/** Bedtime and the daily limit go by the player's clock. Say so when that isn't the clock the parent looks at. */
@Composable
private fun ClockNote(m: ParentModel, p: Player) {
    val zone = p.status?.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: return
    val now = Instant.now()
    val apart = (zone.rules.getOffset(now).totalSeconds - ZoneId.systemDefault().rules.getOffset(now).totalSeconds) / 60
    if (apart == 0) return
    val there = now.atZone(zone).toLocalTime().format(DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
    Column(Modifier.padding(top = 14.dp).fillMaxWidth().background(Wash).padding(14.dp)) {
        Text(
            "The player's clock is ${minutes(abs(apart).toLong())} ${if (apart < 0) "behind" else "ahead of"} this phone: there it is $there. " +
                "Bedtime and daily limits go by the player's clock.",
            style = MaterialTheme.typography.bodyMedium,
        )
        QuietButton("Use this phone's time zone", Modifier.padding(top = 10.dp).fillMaxWidth(), m.reach == Reach.OK) { m.useThisTimeZone() }
    }
}

@Composable
private fun Time(m: ParentModel, p: Player) {
    val ctx = LocalContext.current
    val r = p.rules
    var weekday by remember { mutableStateOf<Boolean?>(null) }
    ClockNote(m, p)
    Section("Daily limit, all apps together") {
        Line("Monday to Friday", r.weekdayLimitMin?.let { minutes(it.toLong()) } ?: "No limit", { weekday = true }) { Arrow() }
        Line("Saturday and Sunday", r.weekendLimitMin?.let { minutes(it.toLong()) } ?: "No limit", { weekday = false }) { Arrow() }
        Small("Listening with the screen off counts too.", Modifier.padding(top = 10.dp))
    }
    Section("Bedtime") {
        val bed = r.bedtime
        Line("Bedtime", if (bed == null) "Off" else "Nothing plays from ${time(bed.from)} to ${time(bed.to)}") {
            Switch(bed != null, { on -> m.change { it.copy(bedtime = if (on) Bedtime(20 * 60, 7 * 60) else null) } },
                Modifier.semantics { contentDescription = "Bedtime" }, colors = SwitchDefaults.colors(checkedTrackColor = LakeText))
        }
        if (bed != null) {
            fun pick(start: Int, set: (Int) -> Bedtime) = TimePickerDialog(ctx, { _, h, min ->
                val b = set(h * 60 + min)
                if (b.from == b.to) m.message = "Start and end can't be the same." else m.change { it.copy(bedtime = b) }
            }, start / 60, start % 60, DateFormat.is24HourFormat(ctx)).show()
            Line("Starts", time(bed.from), { pick(bed.from) { bed.copy(from = it) } }) { Arrow() }
            Line("Ends", time(bed.to), { pick(bed.to) { bed.copy(to = it) } }) { Arrow() }
        }
    }
    weekday?.let { wd ->
        LimitDialog(if (wd) "Monday to Friday" else "Saturday and Sunday", if (wd) r.weekdayLimitMin else r.weekendLimitMin, { weekday = null }) { min ->
            m.change { if (wd) it.copy(weekdayLimitMin = min) else it.copy(weekendLimitMin = min) }
        }
    }
}

@Composable
private fun LimitDialog(title: String, now: Int?, close: () -> Unit, set: (Int?) -> Unit) =
    ChoiceDialog(title, listOf(null, 15, 30, 45, 60, 90, 120, 180, 240), now, { min -> min?.let { minutes(it.toLong()) } ?: "No limit" }, close, set)

@Composable
fun <T> ChoiceDialog(title: String, choices: List<T>, now: T?, name: (T) -> String, close: () -> Unit, set: (T) -> Unit) = AlertDialog(
    onDismissRequest = close, containerColor = Card, shape = androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
    title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
    text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            for (c in choices)
                Text(
                    name(c),
                    Modifier.fillMaxWidth().clickable { set(c); close() }.background(if (c == now) Wash else Card).padding(14.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
        }
    },
    confirmButton = { TextButton(close) { Text("Cancel", color = LakeText) } },
)

@Composable
private fun Activity(m: ParentModel, p: Player) {
    LaunchedEffect(m.reach) { m.loadLog() }
    val s = p.status ?: return
    val names = s.apps.associate { it.pkg to it.label }
    // The player counts by its own days.
    val first = LocalDate.now(zoneOf(s))
    val days = (0L..6L).map { first.minusDays(it) }
    val totals = days.map { d -> s.usage.find { it.date == d.toString() }?.total ?: 0L }
    val most = totals.max().coerceAtLeast(1)
    Section("Last 7 days") {
        days.forEachIndexed { i, d ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Small(dayName(d, first), Modifier.width(92.dp), Ink)
                Bar(totals[i].toFloat() / most, Modifier.weight(1f))
                Small(minutes(totals[i] / 60), Modifier.width(92.dp).padding(start = 10.dp), Ink)
            }
        }
    }
    val today = s.usage.find { it.date == days[0].toString() }?.seconds.orEmpty().entries.sortedByDescending { it.value }
    if (today.isNotEmpty()) Section("Today, by app") {
        for ((pkg, sec) in today) Line(names[pkg] ?: pkg) { Small(minutes(sec / 60), color = Ink) }
    }
    val log = m.log
    if (log == null) { Section("Log") { Small(if (m.reach == Reach.OK || m.reach == Reach.LOOKING) "Loading..." else "The log is on the player. It shows here when the player is awake.") }; return }
    if (log.isEmpty()) { Section("Log") { Small("Nothing yet.") }; return }
    for ((day, events) in log.groupBy { Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).toLocalDate() })
        Section(dayName(day)) { for (e in events) Line(what(e, names), clock(e.at)) }
}

@Composable
private fun ThisPlayer(m: ParentModel, p: Player, scan: () -> Unit, withBluetooth: (() -> Unit) -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var loudness by remember { mutableStateOf(false) }
    Line("Name", p.name, { renaming = true }) { Text("Change", color = LakeText) }
    p.status?.let {
        Line("Model", it.model)
        Line("Mustache OS", it.version)
        it.zone?.let { zone -> Line("Time zone", zone.substringAfterLast('/').replace('_', ' ')) }
    }
    val loudest = p.status?.volumeLimit
    if (loudest != null) Line("Volume limit", if (loudest >= 100) "No limit" else "Up to $loudest%", { loudness = true }) { Text("Change", color = LakeText) }
    val bt = p.rules.bluetooth
    if (bt || BluetoothPhone.POSSIBLE) Line("Bluetooth", when {
        !BluetoothPhone.POSSIBLE -> "On for another phone. This one needs Android 12 or newer for it, so it uses Wi-Fi."
        bt && !m.bluetoothAllowed -> "On, but this phone may not use it. Turn it off and on again to allow it."
        bt && p.status?.bluetoothProblem != null -> p.status.bluetoothProblem
        else -> "Reach the player from close by when there's no Wi-Fi. Uses a little of its battery."
    }) {
        Switch(bt, { on ->
            if (on) withBluetooth { m.change { it.copy(bluetooth = true) } } else m.change { it.copy(bluetooth = false) }
        }, Modifier.semantics { contentDescription = "Bluetooth" }, colors = SwitchDefaults.colors(checkedTrackColor = LakeText))
    }
    if (m.reach == Reach.REMOVED) MainButton("Scan the code again", Modifier.padding(top = 20.dp).fillMaxWidth(), onClick = scan)
    QuietButton("Remove this player", Modifier.padding(top = 20.dp).fillMaxWidth()) { removing = true }
    Small("Mustache OS Parent Controls ${BuildConfig.VERSION_NAME}, by Eviandale Studios. Everything stays on this phone and the player.", Modifier.padding(top = 20.dp))
    PrivacyLink()
    if (renaming) {
        var name by remember { mutableStateOf(p.name) }
        AlertDialog({ renaming = false }, { TextButton({ m.rename(name); renaming = false }) { Text("Save", color = LakeText) } },
            containerColor = Card, title = { Text("Name this player", style = MaterialTheme.typography.headlineSmall) },
            text = { OutlinedTextField(name, { name = it.take(30) }, singleLine = true) })
    }
    if (loudness) ChoiceDialog("How loud can it go?", listOf(100, 80, 70, 60, 50, 40, 30), loudest, { if (it == 100) "No limit" else "$it%" }, { loudness = false }, m::limitVolume)
    if (removing) AlertDialog({ removing = false }, { TextButton({ removing = false; m.forget() }) { Text("Remove", color = Star) } },
        dismissButton = { TextButton({ removing = false }) { Text("Cancel", color = LakeText) } }, containerColor = Card,
        title = { Text("Remove ${p.name}?", style = MaterialTheme.typography.headlineSmall) },
        text = { Text("This phone can't control it any more. If no other phone is connected, its time limits, bedtime, app choices and log are cleared.") })
}

// ---- Words ----

private fun isAllowed(p: Player, pkg: String, onPlayer: Boolean) = p.rules.apps[pkg]?.allowed ?: onPlayer

/** The player's days are the ones that count: its "today" can be another date than this phone's. */
private fun zoneOf(s: PlayerStatus?): ZoneId = s?.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

private fun today(s: PlayerStatus) = s.usage.find { it.date == LocalDate.now(zoneOf(s)).toString() }?.total ?: 0L

private fun dayLimit(p: Player): Int? =
    if (LocalDate.now(zoneOf(p.status)).dayOfWeek.value >= 6) p.rules.weekendLimitMin else p.rules.weekdayLimitMin

private fun headline(m: ParentModel, p: Player): String {
    val s = p.status
    if (m.reach == Reach.REMOVED) return "Not connected"
    if (s == null || m.reach == Reach.AWAY) return "Out of reach"
    if (p.rules.paused) return "Paused"
    if (s.unlocked) return "Unlocked for a grown-up"
    val app = s.apps.find { it.pkg == s.inUse }
    if (app != null) return "Using ${app.label}"
    val blocks = s.apps.filter { it.allowed }.map { it.block }
    return when {
        blocks.isNotEmpty() && blocks.all { it == Block.BEDTIME } -> "Bedtime"
        blocks.isNotEmpty() && blocks.all { it != null } -> "Time's up for today"
        else -> "Not in use"
    }
}

private fun timeSummary(p: Player): String {
    val r = p.rules
    val limit = when {
        r.weekdayLimitMin == null && r.weekendLimitMin == null -> "No daily limit"
        r.weekdayLimitMin == r.weekendLimitMin -> minutes(r.weekdayLimitMin!!.toLong()) + " a day"
        else -> "Mon to Fri ${r.weekdayLimitMin?.let { minutes(it.toLong()) } ?: "no limit"}, weekend ${r.weekendLimitMin?.let { minutes(it.toLong()) } ?: "no limit"}"
    }
    return limit + (r.bedtime?.let { ". Bedtime ${time(it.from)} to ${time(it.to)}" } ?: ". No bedtime")
}

private fun what(e: LogEvent, names: Map<String, String>): String {
    val app = e.app?.let { names[it] ?: it } ?: "An app"
    return when (e.kind) {
        LogEvent.Kind.USED -> "$app, ${if (e.seconds < 60) "under a minute" else minutes(e.seconds / 60)}"
        LogEvent.Kind.BLOCKED -> "$app stopped: " + when (e.by) {
            Block.BEDTIME.name -> "bedtime"
            Block.PAUSED.name -> "paused"
            Block.NOT_ALLOWED.name -> "not allowed any more"
            else -> "time was up"
        }
        LogEvent.Kind.RULES_CHANGED -> "Rules changed from ${e.by}"
        LogEvent.Kind.TIME_GIVEN -> if (e.seconds == 0L) "Extra time ended from ${e.by}" else "${minutes(e.seconds / 60)} extra from ${e.by}"
        LogEvent.Kind.MAINTENANCE -> if (e.by == null) "Maintenance opened with the PIN" else when (e.what) {
            "unlock" -> "Unlocked"
            "lock" -> "Locked again"
            "installs-on" -> "Installing apps turned on"
            "installs-off" -> "Installing apps turned off"
            "pc-on" -> "PC connection turned on"
            "pc-off" -> "PC connection turned off"
            "restart" -> "Restarted"
            "update" -> "Mustache OS update started"
            "pin" -> "New PIN set"
            "wifi" -> "Wi-Fi network chosen"
            else -> "Maintenance"
        } + " from ${e.by}"
        LogEvent.Kind.WRONG_PIN -> "Wrong PIN"
        LogEvent.Kind.PHONE_ADDED -> "${e.by} connected"
        LogEvent.Kind.PHONE_REMOVED -> "${e.by} removed"
        LogEvent.Kind.STARTED -> "Player turned on"
    }
}

private fun dayName(d: LocalDate, today: LocalDate = LocalDate.now()): String = when (d) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> d.format(DateTimeFormatter.ofPattern("EEE, MMM d"))
}

private fun time(min: Int): String = LocalTime.of((min / 60) % 24, min % 60).format(DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
private fun clock(at: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date(at))
private fun ago(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when { min < 2 -> "just now"; min < 60 -> "$min min ago"; min < 1440 -> "${min / 60} h ago"; else -> "${min / 1440} days ago" }
}
