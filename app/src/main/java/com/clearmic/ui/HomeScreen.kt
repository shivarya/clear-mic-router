package com.clearmic.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.clearmic.audio.CommunicationRouter
import com.clearmic.audio.MicTester
import com.clearmic.core.DiagnosticsLog
import com.clearmic.core.LostReason
import com.clearmic.core.Prefs
import com.clearmic.core.RouterState
import com.clearmic.core.RouteStatus
import com.clearmic.service.RoutingService
import com.clearmic.shizuku.ShizukuHfpProfileController
import com.clearmic.shizuku.ShizukuStatus
import kotlinx.coroutines.launch
import org.json.JSONArray

/** Fixed traffic-light colors for route status — deliberately NOT theme/dynamic-color roles,
 * so the state reads the same regardless of the user's Material You wallpaper palette. */
private val StatusGreen = Color(0xFF2E7D32)
private val StatusAmber = Color(0xFFF9A825)
private val StatusRed = Color(0xFFC62828)
private val StatusGray = Color(0xFF9E9E9E)

private fun statusColor(enabled: Boolean, status: RouteStatus): Color = when {
    !enabled -> StatusGray
    else -> when (status) {
        RouteStatus.HELD -> StatusGreen
        RouteStatus.ASSERTING, RouteStatus.FIGHTING -> StatusAmber
        RouteStatus.LOST -> StatusRed
        RouteStatus.IDLE -> StatusGray
    }
}

@Composable
private fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(10.dp).background(color, CircleShape))
}

/** Chip colors with a strong, theme-independent fill so the selected option is unmistakable. */
@Composable
private fun clearChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
)

@Composable
private fun selectedCheckIcon(selected: Boolean): @Composable (() -> Unit)? =
    if (selected) {
        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
    } else {
        null
    }

@Composable
fun HomeScreen(onRequestPermissions: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }

    val enabled by RouterState.enabled.collectAsState()
    val status by RouterState.status.collectAsState()
    val lostReason by RouterState.lostReason.collectAsState()
    val lastStealer by RouterState.lastStealerLabel.collectAsState()
    val micLabel by RouterState.micLabel.collectAsState()

    var output by remember { mutableStateOf(prefs.output) }
    var hasPerms by remember { mutableStateOf(hasRequiredPermissions(context)) }

    Scaffold { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Clear Mic Router",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Routes calls to your phone's own microphone and its built-in noise " +
                    "suppression (Clear Calling on Pixel, similar on other brands) instead of " +
                    "your earbuds' weaker mic. Works for cellular and VoIP calls (WhatsApp etc.).",
                style = MaterialTheme.typography.bodyMedium,
            )

            if (!hasPerms) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Permissions needed", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Microphone, Bluetooth and notifications are required to redirect call " +
                                "audio routing.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = {
                            onRequestPermissions()
                            hasPerms = hasRequiredPermissions(context)
                        }) { Text("Grant permissions") }
                    }
                }
            }

            // Master toggle
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.padding(end = 12.dp)) {
                            Text("Auto-engage on calls", fontWeight = FontWeight.SemiBold)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusDot(statusColor(enabled, status))
                                Text(
                                    statusLine(enabled, status, lostReason, lastStealer, micLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        Switch(
                            checked = enabled,
                            enabled = hasPerms,
                            onCheckedChange = { on ->
                                prefs.enabled = on
                                if (on) RoutingService.start(context) else RoutingService.stop(context)
                            },
                        )
                    }

                    HorizontalDivider()

                    Text("Phone output (when not using earbuds)", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val earpieceSelected = output == CommunicationRouter.Output.EARPIECE
                        FilterChip(
                            selected = earpieceSelected,
                            onClick = {
                                output = CommunicationRouter.Output.EARPIECE
                                prefs.output = output
                            },
                            label = { Text("Earpiece") },
                            leadingIcon = selectedCheckIcon(earpieceSelected),
                            colors = clearChipColors(),
                        )
                        val speakerSelected = output == CommunicationRouter.Output.SPEAKER
                        FilterChip(
                            selected = speakerSelected,
                            onClick = {
                                output = CommunicationRouter.Output.SPEAKER
                                prefs.output = output
                            },
                            label = { Text("Speaker") },
                            leadingIcon = selectedCheckIcon(speakerSelected),
                            colors = clearChipColors(),
                        )
                    }
                    Text(
                        "With the earbuds-audio mode below (Shizuku), you keep listening in your " +
                            "earbuds while only the mic moves to the phone. This Earpiece/Speaker " +
                            "choice is the fallback used when that mode is off or unavailable — " +
                            "then the whole call moves to the phone and your earbuds resume media " +
                            "afterwards.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            ShizukuCard(prefs = prefs)

            RecordTestCard(output = output, hasPerms = hasPerms)

            TestRoutingCard(output = output, hasPerms = hasPerms)

            GuidanceCard()

            RouteLogCard()
        }
    }
}

/**
 * Optional reliability upgrade: with Shizuku, the app turns the earbuds' call-audio
 * profiles off while routing is enabled, so Bluetooth never grabs the call in the first
 * place — the strongest fix for TWS earbuds and OEMs that ignore in-call routing requests.
 */
@Composable
private fun ShizukuCard(prefs: Prefs) {
    val context = LocalContext.current
    val controller = remember { ShizukuHfpProfileController(context, prefs) }
    val ticker by ShizukuHfpProfileController.refreshTicker.collectAsState()
    var status by remember { mutableStateOf(controller.status()) }
    var upgradeOn by remember { mutableStateOf(prefs.shizukuUpgradeEnabled) }
    var keepBuds by remember { mutableStateOf(prefs.keepBudsOutput) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(ticker) { status = controller.status() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Reliability upgrade (Shizuku)", fontWeight = FontWeight.SemiBold)
                if (status == ShizukuStatus.READY || status == ShizukuStatus.APPLIED ||
                    status == ShizukuStatus.FAILED
                ) {
                    Switch(
                        checked = upgradeOn,
                        onCheckedChange = { on ->
                            upgradeOn = on
                            prefs.shizukuUpgradeEnabled = on
                            scope.launch {
                                if (on) {
                                    if (RouterState.enabled.value) {
                                        controller.setCallAudioForbidden(true)
                                        if (prefs.keepBudsOutput) controller.setBudsCallOutput(true)
                                    }
                                } else {
                                    controller.setCallAudioForbidden(false)
                                    controller.setBudsCallOutput(false)
                                }
                                status = controller.status()
                            }
                        },
                    )
                }
            }

            Text(
                "Automatically turns OFF your earbuds' \"Phone calls\" (HFP) profile while routing " +
                    "is enabled, so the mic always lands on the phone with zero fighting — the most " +
                    "reliable mode on any Android brand, and the cleanest fix for WhatsApp calls. " +
                    "Needs the free Shizuku app (no root).",
                style = MaterialTheme.typography.bodySmall,
            )

            if (status == ShizukuStatus.READY || status == ShizukuStatus.APPLIED ||
                status == ShizukuStatus.FAILED
            ) {
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.padding(end = 12.dp)) {
                        Text("Keep audio in earbuds", fontWeight = FontWeight.Medium)
                        Text(
                            "You keep listening through your earbuds; only the mic uses the phone.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = keepBuds,
                        onCheckedChange = { on ->
                            keepBuds = on
                            prefs.keepBudsOutput = on
                            scope.launch {
                                if (upgradeOn && RouterState.enabled.value) {
                                    controller.setBudsCallOutput(on)
                                }
                                status = controller.status()
                            }
                        },
                    )
                }
                Text(
                    if (keepBuds) {
                        "Tries to keep call audio on your earbuds' A2DP link while the phone's mic + " +
                            "noise suppression handle your voice. Heads up: many phones suspend A2DP " +
                            "during a call and won't send call audio to the earbuds no matter what — " +
                            "then it falls back to the phone earpiece (your mic still moves to the " +
                            "phone). The app checks each call and tells you which happened in the " +
                            "route log. Best-quality earbud calls need LE Audio earbuds."
                    } else {
                        "Off: the whole call uses the phone (earpiece/speaker above). Turn on to " +
                            "try keeping the audio in your earbuds while the phone takes the mic."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            when (status) {
                ShizukuStatus.NOT_INSTALLED -> Text(
                    "Shizuku is not installed (optional). Get it from the Play Store, start it " +
                        "via wireless debugging, then come back here.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                ShizukuStatus.NOT_RUNNING -> Text(
                    "Shizuku is installed but not running. Start it in the Shizuku app, then " +
                        "tap Recheck.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                ShizukuStatus.NO_PERMISSION -> Button(onClick = { controller.requestPermission() }) {
                    Text("Grant Shizuku permission")
                }
                ShizukuStatus.READY -> Text(
                    "Ready. Turn the switch on to apply whenever routing is enabled.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                ShizukuStatus.APPLIED -> Text(
                    "Applied to: ${affectedDeviceNames(prefs.savedPolicies)}. Their \"Phone " +
                        "calls\" toggle is off until routing is disabled.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                ShizukuStatus.FAILED -> Text(
                    "Last Shizuku operation failed — see the route log below.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
            }

            if (status == ShizukuStatus.NOT_INSTALLED || status == ShizukuStatus.NOT_RUNNING) {
                TextButton(onClick = { status = controller.status() }) { Text("Recheck") }
            }

            Text(
                "Fine print: if you uninstall this app while the upgrade is applied, re-enable " +
                    "\"Phone calls\" for your earbuds manually in Bluetooth settings. Restoring " +
                    "also needs Shizuku running.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun affectedDeviceNames(savedPolicies: String): String {
    val names = mutableSetOf<String>()
    val array = runCatching { JSONArray(savedPolicies) }.getOrNull() ?: return "—"
    for (i in 0 until array.length()) {
        array.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let { names.add(it) }
    }
    return if (names.isEmpty()) "—" else names.joinToString()
}

private enum class RecState { IDLE, RECORDING, PLAYING }

/**
 * Record a few seconds of your own voice and play it back — the most direct no-call test.
 * "Processed" engages the app's real routing (phone mic + voice-communication effects) so you
 * hear what the other side would get; "Raw" is the unfiltered mic for an A/B.
 */
@Composable
private fun RecordTestCard(output: CommunicationRouter.Output, hasPerms: Boolean) {
    val context = LocalContext.current
    val tester = remember { MicTester(context) }
    var state by remember { mutableStateOf(RecState.IDLE) }
    var processed by remember { mutableStateOf(true) }
    var hasClip by remember { mutableStateOf(tester.hasRecording) }

    val routeStatus by RouterState.status.collectAsState()
    val micLabel by RouterState.micLabel.collectAsState()
    val lostReason by RouterState.lostReason.collectAsState()
    val lastStealer by RouterState.lastStealerLabel.collectAsState()

    DisposableEffect(Unit) {
        onDispose { tester.release() }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Record & hear your voice (no call)", fontWeight = FontWeight.SemiBold)
            Text(
                "The most direct test: record a few seconds, then play it back through your " +
                    "earbuds and judge the noise yourself.",
                style = MaterialTheme.typography.bodySmall,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = processed,
                    enabled = state == RecState.IDLE,
                    onClick = { processed = true },
                    label = { Text("Processed (call mode)") },
                    leadingIcon = selectedCheckIcon(processed),
                    colors = clearChipColors(),
                )
                FilterChip(
                    selected = !processed,
                    enabled = state == RecState.IDLE,
                    onClick = { processed = false },
                    label = { Text("Raw mic") },
                    leadingIcon = selectedCheckIcon(!processed),
                    colors = clearChipColors(),
                )
            }

            if (processed && state == RecState.RECORDING) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(statusColor(true, routeStatus))
                    Text(
                        "Capturing via: " + captureLine(routeStatus, lostReason, lastStealer, micLabel),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (routeStatus == RouteStatus.LOST) {
                    Text(
                        "⚠️ This clip is capturing through ${lastStealer ?: "the earbuds"}, not " +
                            "the phone mic — it will not reflect the app's real routing. Stop, " +
                            "check the guidance card below, and try again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusRed,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = hasPerms && state != RecState.PLAYING,
                    onClick = {
                        when (state) {
                            RecState.RECORDING -> {
                                tester.stopRecording()
                                hasClip = tester.hasRecording
                                state = RecState.IDLE
                            }
                            else -> {
                                val source = if (processed) MicTester.Source.PROCESSED
                                else MicTester.Source.RAW
                                tester.startRecording(source, output)
                                state = RecState.RECORDING
                            }
                        }
                    },
                ) { Text(if (state == RecState.RECORDING) "Stop recording" else "Record") }

                Button(
                    enabled = hasPerms && hasClip && state == RecState.IDLE,
                    onClick = {
                        state = RecState.PLAYING
                        tester.playback { state = RecState.IDLE }
                    },
                ) { Text("Play back") }
            }

            val hint = when (state) {
                RecState.RECORDING ->
                    if (processed) "Recording with phone mic + noise suppression… speak now."
                    else "Recording raw mic… speak now."
                RecState.PLAYING -> "Playing back…"
                RecState.IDLE -> if (hasClip) "Tip: record both modes and compare." else ""
            }
            if (hint.isNotEmpty()) {
                Text(hint, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * Lets the user verify [CommunicationRouter] holds the phone's built-in mic without placing a
 * real call. Runs the same hold session as a real call, so if your earbuds are connected and
 * fighting for the route, this test will show it (Fighting/Lost) — useful before making an
 * actual call.
 */
@Composable
private fun TestRoutingCard(output: CommunicationRouter.Output, hasPerms: Boolean) {
    val context = LocalContext.current
    val router = remember { CommunicationRouter(context) }
    var testing by remember { mutableStateOf(false) }

    val routeStatus by RouterState.status.collectAsState()
    val micLabel by RouterState.micLabel.collectAsState()
    val lostReason by RouterState.lostReason.collectAsState()
    val lastStealer by RouterState.lastStealerLabel.collectAsState()

    DisposableEffect(Unit) {
        onDispose { router.shutdown() }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Test routing (no call needed)", fontWeight = FontWeight.SemiBold)
            Text(
                "Opens a fake communication session and runs the exact same hold logic a real " +
                    "call gets — including fighting off a Bluetooth grab. Carries no audio.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (testing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(statusColor(true, routeStatus))
                    Text(
                        captureLine(routeStatus, lostReason, lastStealer, micLabel),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Button(
                enabled = hasPerms,
                onClick = {
                    if (!testing) {
                        router.startSimulatedSession(output)
                        testing = true
                    } else {
                        router.endSimulatedSession()
                        testing = false
                    }
                },
            ) { Text(if (testing) "Stop test" else "Start test") }
        }
    }
}

@Composable
private fun GuidanceCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Get the best result", fontWeight = FontWeight.SemiBold)

            Text("1. Make it bulletproof", fontWeight = FontWeight.Medium)
            Text(
                "Turn OFF \"Phone calls\" for your earbuds in Bluetooth settings — or enable " +
                    "the Shizuku upgrade above to automate exactly that. Calls then always use " +
                    "the phone mic and earpiece/speaker; the earbuds keep playing media between " +
                    "calls.",
                style = MaterialTheme.typography.bodySmall,
            )

            Spacer(Modifier.height(4.dp))
            Text("2. For pocket calls, max the earbuds' own ENC", fontWeight = FontWeight.Medium)
            Text(
                "In your earbuds' companion app, set noise cancellation to max, run the fit " +
                    "test, and update firmware. When the phone is in your pocket its mic can't " +
                    "hear you — turn this app's routing off and let the earbuds' mic work.",
                style = MaterialTheme.typography.bodySmall,
            )

            Spacer(Modifier.height(4.dp))
            Text("3. Distance matters when using the phone mic", fontWeight = FontWeight.Medium)
            Text(
                "30–50 cm (in hand / on desk) is the sweet spot for the phone's noise " +
                    "suppression; ~1 m is fine in moderate noise; in a pocket the phone mic " +
                    "can't hear you — turn this off there.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Timestamped record of routing events — the thing to copy into a bug report. */
@Composable
private fun RouteLogCard() {
    val entries by DiagnosticsLog.entries.collectAsState()
    val outcome by DiagnosticsLog.lastCallOutcome.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Route log", fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Hide" else "Show")
                }
            }
            outcome?.let {
                Text("Last call: $it", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            }
            if (expanded) {
                if (entries.isEmpty()) {
                    Text(
                        "No events yet — events appear when routing is enabled and calls happen.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        entries.takeLast(60).asReversed().forEach { entry ->
                            Text(
                                entry.format(),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                        }
                    }
                    TextButton(onClick = { clipboard.setText(AnnotatedString(DiagnosticsLog.dump())) }) {
                        Text("Copy full log")
                    }
                }
            }
        }
    }
}

private fun statusLine(
    enabled: Boolean,
    status: RouteStatus,
    lostReason: LostReason,
    lastStealer: String?,
    micLabel: String,
): String = when {
    !enabled -> "Off"
    else -> when (status) {
        RouteStatus.IDLE -> "Watching for calls"
        RouteStatus.ASSERTING -> "Call detected — engaging…"
        RouteStatus.HELD -> "Active — $micLabel"
        RouteStatus.FIGHTING -> "Re-applying — Bluetooth grabbed the route"
        RouteStatus.LOST -> when (lostReason) {
            LostReason.BT_KEEPS_WINNING ->
                "Lost this call — ${lastStealer ?: "Bluetooth"} kept winning. Try the Shizuku upgrade."
            LostReason.REJECTED_BY_OS -> "Lost — this phone rejects in-call routing by apps"
            LostReason.USER_ROUTE_CHANGE -> "Yielded to your route choice this call"
            LostReason.NONE -> "Lost this call"
        }
    }
}

private fun captureLine(
    status: RouteStatus,
    lostReason: LostReason,
    lastStealer: String?,
    micLabel: String,
): String = when (status) {
    RouteStatus.ASSERTING -> "engaging…"
    RouteStatus.HELD -> micLabel
    RouteStatus.FIGHTING -> "re-applying — $micLabel (Bluetooth is fighting back)"
    RouteStatus.LOST -> lastStealer ?: when (lostReason) {
        LostReason.REJECTED_BY_OS -> "the earbuds (phone rejected the switch)"
        else -> "the earbuds"
    }
    RouteStatus.IDLE -> "starting…"
}

private fun hasRequiredPermissions(context: Context): Boolean {
    val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
    val bt = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
    return mic == PackageManager.PERMISSION_GRANTED && bt == PackageManager.PERMISSION_GRANTED
}
