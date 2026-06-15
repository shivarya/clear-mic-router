package com.clearmic.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.clearmic.audio.CommunicationRouter
import com.clearmic.audio.MicTester
import com.clearmic.core.Prefs
import com.clearmic.core.RouterState
import com.clearmic.service.RoutingService

@Composable
fun HomeScreen(onRequestPermissions: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }

    val enabled by RouterState.enabled.collectAsState()
    val active by RouterState.active.collectAsState()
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
                "Forces the Pixel's own microphone (and Clear Calling) during calls, instead of " +
                    "your earbuds' weaker mic.",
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
                            Text(
                                statusLine(enabled, active, micLabel),
                                style = MaterialTheme.typography.bodySmall,
                            )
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

                    Text("Listen through", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = output == CommunicationRouter.Output.EARPIECE,
                            onClick = {
                                output = CommunicationRouter.Output.EARPIECE
                                prefs.output = output
                            },
                            label = { Text("Earpiece") },
                        )
                        FilterChip(
                            selected = output == CommunicationRouter.Output.SPEAKER,
                            onClick = {
                                output = CommunicationRouter.Output.SPEAKER
                                prefs.output = output
                            },
                            label = { Text("Speaker") },
                        )
                    }
                    Text(
                        "Note: using the phone mic also moves call audio to the phone (earpiece or " +
                            "speaker). To keep audio in your earbuds while using the phone mic, use " +
                            "the Bluetooth trick below.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            RecordTestCard(output = output, hasPerms = hasPerms)

            TestRoutingCard(output = output, hasPerms = hasPerms)

            GuidanceCard()
        }
    }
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
                )
                FilterChip(
                    selected = !processed,
                    enabled = state == RecState.IDLE,
                    onClick = { processed = false },
                    label = { Text("Raw mic") },
                )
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
 * Lets the user verify [CommunicationRouter] picks the phone's built-in mic without placing a
 * real call — useful since testing the real thing requires calling someone.
 */
@Composable
private fun TestRoutingCard(output: CommunicationRouter.Output, hasPerms: Boolean) {
    val context = LocalContext.current
    val router = remember { CommunicationRouter(context) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Test routing (no call needed)", fontWeight = FontWeight.SemiBold)
            Text(
                "Opens a fake communication session and asks Android to switch to the phone's " +
                    "mic, the same call the app makes when a real call starts. Carries no audio " +
                    "— just confirms the routing API works on this device.",
                style = MaterialTheme.typography.bodySmall,
            )
            result?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            }
            Button(
                enabled = hasPerms,
                onClick = {
                    if (!testing) {
                        val ok = router.startSimulatedSession(output)
                        result = if (ok) "✅ Switched to: ${router.currentLabel()}"
                        else "❌ No built-in device available / request rejected"
                        testing = true
                    } else {
                        router.endSimulatedSession()
                        result = "Stopped — routing returned to default."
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
            Text("Get the best result (free)", fontWeight = FontWeight.SemiBold)

            Text("1. Keep earbuds for listening, use phone mic", fontWeight = FontWeight.Medium)
            Text(
                "Bluetooth settings → Realme Buds Air 8 → turn OFF \"Call audio\" (HFP), keep " +
                    "\"Media audio\" ON. Call audio plays in the buds; the Pixel uses its own mic " +
                    "and Clear Calling fully engages.",
                style = MaterialTheme.typography.bodySmall,
            )

            Spacer(Modifier.height(4.dp))
            Text("2. For pocket calls, max the earbuds' own ENC", fontWeight = FontWeight.Medium)
            Text(
                "Realme Link → Buds Air 8 → set noise cancellation to Max/Deep, run the Ear Fit " +
                    "Test, and update firmware. When the phone is in your pocket, the earbuds' mic " +
                    "is all you have — make it as strong as possible.",
                style = MaterialTheme.typography.bodySmall,
            )

            Spacer(Modifier.height(4.dp))
            Text("3. Distance matters when using the phone mic", fontWeight = FontWeight.Medium)
            Text(
                "30–50 cm (in hand / on desk) is the sweet spot for Clear Calling; ~1 m is fine in " +
                    "moderate noise; in a pocket the phone mic can't hear you — turn this off there.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun statusLine(enabled: Boolean, active: Boolean, micLabel: String): String = when {
    active -> "Active now — $micLabel"
    enabled -> "Watching for calls"
    else -> "Off"
}

private fun hasRequiredPermissions(context: Context): Boolean {
    val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
    val bt = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
    return mic == PackageManager.PERMISSION_GRANTED && bt == PackageManager.PERMISSION_GRANTED
}
