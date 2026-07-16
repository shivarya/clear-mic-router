package com.clearmic.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import com.clearmic.core.DiagnosticsLog
import com.clearmic.core.LostReason
import com.clearmic.core.RouterState
import com.clearmic.core.RouteStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Forces the call's communication route onto the phone's built-in audio path so the phone's
 * own uplink noise suppression (Pixel "Clear Calling", OEM equivalents) engages, instead of
 * the (single-mic) Bluetooth earbud's mic.
 *
 * IMPORTANT tradeoff baked into Android's API:
 * [AudioManager.setCommunicationDevice] selects ONE device for the whole communication
 * route — mic AND output are coupled, and call audio can never ride A2DP. Winning the route
 * therefore moves the entire call to the phone (mic + earpiece/speaker); the earbuds sit out
 * the call and resume media afterwards. There is no "phone mic + buds output" split.
 *
 * Why a state machine instead of a one-shot set: TWS earbuds bring their SCO / LE Audio link
 * up a beat *after* the call starts, and VoIP apps (WhatsApp in particular) run their own
 * routing client — either will silently steal the route back. [beginHold] registers a
 * communication-device listener and re-asserts with capped retries until the route sticks,
 * then reports honestly (see [RouteStatus]) when the platform, the OEM, or the user wins.
 *
 * [beginHold]/[endHold] are the only routing path — used for real calls (RoutingService),
 * the in-app mic test (MicTester), and the no-call "test routing" button alike, so every one
 * of them gets the same retry/verification guarantees instead of a weaker one-shot fallback.
 */
class CommunicationRouter(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Owns all hold-session coroutines; cancelled wholesale in [shutdown]. */
    private val internalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Preferred built-in output to pair with the built-in mic. */
    enum class Output { EARPIECE, SPEAKER }

    // ---- Hold-session state (all access synchronized on this) ----
    private var sessionScope: CoroutineScope? = null
    private var sessionJob: Job? = null
    private var epoch = 0
    private var output = Output.EARPIECE
    private var status = RouteStatus.IDLE
    private var callStartUptime = 0L
    private var stealCount = 0
    private var consecutiveRejects = 0
    private var lateStealCount = 0
    private var lastLateStealUptime = 0L
    private var pendingReassert: Job? = null
    private var listenerRegistered = false

    private val deviceListener = AudioManager.OnCommunicationDeviceChangedListener { device ->
        onDeviceChanged(device, synthetic = false)
    }

    /**
     * Start holding the phone-mic route for the duration of a call. Safe to call from any
     * thread; all delayed work runs as children of this router's own internal scope, so a
     * fresh [beginHold] or [shutdown] always cancels whatever the previous session queued.
     */
    @Synchronized
    fun beginHold(desired: Output) {
        if (status != RouteStatus.IDLE) cleanupLocked()
        epoch++
        output = desired
        callStartUptime = SystemClock.uptimeMillis()
        stealCount = 0
        consecutiveRejects = 0
        lateStealCount = 0
        lastLateStealUptime = 0L
        RouterState.setLastStealer(null)
        val job = SupervisorJob(internalScope.coroutineContext[Job])
        sessionJob = job
        sessionScope = CoroutineScope(internalScope.coroutineContext + job)
        audioManager.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, deviceListener)
        listenerRegistered = true
        setStatusLocked(RouteStatus.ASSERTING)
        DiagnosticsLog.add("Router", "Hold session started (want $output)")
        val myEpoch = epoch
        sessionScope?.launch { initialAssert(myEpoch) }
        sessionScope?.launch { routeWatchdog(myEpoch) }
    }

    /** End the hold session: report the outcome, release the route, return to IDLE. */
    @Synchronized
    fun endHold() {
        if (sessionJob == null && status == RouteStatus.IDLE) return
        val stealer = RouterState.lastStealerLabel.value
        val outcome = when (status) {
            RouteStatus.HELD, RouteStatus.FIGHTING ->
                "Held phone mic" + if (stealCount > 0) " ($stealCount grab(s) fought off)" else ""
            RouteStatus.LOST -> when (RouterState.lostReason.value) {
                LostReason.REJECTED_BY_OS -> "Lost — this phone rejects in-call routing by apps"
                LostReason.BT_KEEPS_WINNING -> "Lost — ${stealer ?: "Bluetooth"} kept taking the route"
                LostReason.USER_ROUTE_CHANGE -> "Yielded to your route choice (${stealer ?: "other device"})"
                LostReason.NONE -> "Lost"
            }
            RouteStatus.ASSERTING -> "Call ended before routing settled"
            RouteStatus.IDLE -> null
        }
        outcome?.let { DiagnosticsLog.setLastCallOutcome(it) }
        cleanupLocked()
    }

    // ---- Test entry points (mic tester / "test routing" button) ----
    // Both go through beginHold/endHold — the exact same retry, verification and give-up
    // logic real calls get — so a test result is trustworthy evidence of what a real call
    // would do, instead of a weaker one-shot approximation.

    /**
     * Test-only: opens a fake "in communication" audio session (no actual call) and starts a
     * real hold session on it. Flags itself via [RouterState.simulatedSessionActive] so the
     * routing service's own call monitor ignores the mode change. Pair with [endSimulatedSession].
     */
    fun startSimulatedSession(desired: Output) {
        RouterState.setSimulatedSession(true)
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        beginHold(desired)
    }

    /** Ends a session started with [startSimulatedSession]. */
    fun endSimulatedSession() {
        endHold()
        audioManager.mode = AudioManager.MODE_NORMAL
        RouterState.setSimulatedSession(false)
    }

    /** What the platform currently considers the active communication device. */
    fun currentLabel(): String =
        audioManager.communicationDevice?.let { describe(it) } ?: "Default"

    /** Cancel all pending work and release resources. Call when the owner is done with this router. */
    @Synchronized
    fun shutdown() {
        cleanupLocked()
        internalScope.cancel()
    }

    // ---- State machine internals ----

    private suspend fun initialAssert(myEpoch: Int) {
        // Attempts at t=0 / 0.5s / 1.5s / 3.5s — TWS SCO/LE links and OEM stacks often
        // aren't ready to accept the switch at the instant the mode changes.
        for (delayMs in listOf(0L, 500L, 1000L, 2000L)) {
            if (delayMs > 0) delay(delayMs)
            val held = synchronized(this) {
                if (epoch != myEpoch || status == RouteStatus.LOST || status == RouteStatus.IDLE) return
                if (status == RouteStatus.FIGHTING) return // listener path took over
                if (trySetLocked("initial assert")) {
                    setStatusLocked(RouteStatus.HELD)
                    true
                } else {
                    false
                }
            }
            if (held) return // routeWatchdog keeps verifying from here
        }
        synchronized(this) {
            if (epoch != myEpoch) return
            loseLocked(LostReason.REJECTED_BY_OS, "OS rejected all initial attempts")
        }
    }

    /**
     * Some stacks grab the route without ever firing the device-changed callback. Worst
     * offender: telecom-managed calls (WhatsApp on recent Android) where the system audio-mode
     * owner outranks us — our [AudioManager.setCommunicationDevice] returns true but the route
     * never actually moves, so there is no event to react to. Poll for the whole hold session
     * and synthesize the missed events; without this the state machine can sit in HELD showing
     * "phone mic active" while the call is really still on the Bluetooth mic.
     */
    private suspend fun routeWatchdog(myEpoch: Int) {
        while (true) {
            delay(WATCHDOG_PERIOD_MS)
            synchronized(this) {
                if (epoch != myEpoch || status == RouteStatus.LOST || status == RouteStatus.IDLE) return
            }
            val current = audioManager.communicationDevice
            if (current != null && isBuiltIn(current)) continue
            val actionable = synchronized(this) {
                if (epoch != myEpoch || status == RouteStatus.LOST || status == RouteStatus.IDLE) return
                // While ASSERTING the initial-assert retries own the route; don't count steals yet.
                if (status == RouteStatus.HELD || status == RouteStatus.FIGHTING) {
                    DiagnosticsLog.add(
                        "Router",
                        "Watchdog: route is ${current?.let { describe(it) } ?: "none"} — " +
                            "grab without callback (the call's app may control routing)",
                    )
                    true
                } else {
                    false
                }
            }
            if (actionable) onDeviceChanged(current, synthetic = true)
        }
    }

    @Synchronized
    private fun onDeviceChanged(device: AudioDeviceInfo?, synthetic: Boolean) {
        if (status == RouteStatus.IDLE) return // not holding (mic tester / no call)
        val label = device?.let { describe(it) } ?: "none"
        if (!synthetic) DiagnosticsLog.add("Route", "Communication device -> $label")
        if (status == RouteStatus.LOST) return // observe only, for the log
        when {
            device == null ->
                // Route momentarily cleared (SCO teardown step etc.) — re-assert shortly.
                scheduleReassertLocked(300, "route cleared")
            isBuiltIn(device) -> {
                RouterState.setMicLabel(describe(device))
                // Earpiece<->speaker flips (dialer / WhatsApp buttons) still use the phone
                // mic — goal met, never fight those.
                if (status != RouteStatus.HELD) setStatusLocked(RouteStatus.HELD)
            }
            isBluetoothish(device) -> handleStealLocked(device)
            else ->
                // Wired/USB headset: hardware with its own proper mic — yield to the user.
                loseLocked(LostReason.USER_ROUTE_CHANGE, "yielded to ${describe(device)}")
        }
    }

    private fun handleStealLocked(device: AudioDeviceInfo) {
        val now = SystemClock.uptimeMillis()
        stealCount++
        RouterState.setLastStealer(describe(device))
        DiagnosticsLog.add("Router", "Route grab #$stealCount by ${describe(device)}")
        if (stealCount > MAX_STEALS) {
            loseLocked(LostReason.BT_KEEPS_WINNING, "gave up after $stealCount grabs")
            return
        }
        val sinceStart = now - callStartUptime
        if (sinceStart > EARLY_WINDOW_MS) {
            // Late grabs are likely the user tapping the in-call route picker: fight once,
            // yield on repeat.
            lateStealCount++
            if (lateStealCount >= 2 && now - lastLateStealUptime < LATE_REPEAT_WINDOW_MS) {
                loseLocked(
                    LostReason.USER_ROUTE_CHANGE,
                    "route re-picked ${sinceStart / 1000}s into call — assuming user choice",
                )
                return
            }
            lastLateStealUptime = now
        }
        setStatusLocked(RouteStatus.FIGHTING)
        scheduleReassertLocked(REASSERT_DEBOUNCE_MS, "grab by ${describe(device)}")
    }

    private fun scheduleReassertLocked(delayMs: Long, why: String) {
        val myEpoch = epoch
        pendingReassert?.cancel()
        pendingReassert = sessionScope?.launch {
            delay(delayMs)
            synchronized(this@CommunicationRouter) {
                if (epoch != myEpoch || status == RouteStatus.LOST || status == RouteStatus.IDLE) {
                    return@launch
                }
                if (trySetLocked("re-assert: $why")) {
                    confirmHeldLaterLocked(myEpoch)
                } else {
                    consecutiveRejects++
                    if (consecutiveRejects >= 2) {
                        loseLocked(LostReason.REJECTED_BY_OS, "OS rejected re-assert twice")
                    } else {
                        scheduleReassertLocked(700, "retry after reject")
                    }
                }
            }
        }
    }

    /** After a successful re-assert, flip FIGHTING back to HELD once the route stays quiet. */
    private fun confirmHeldLaterLocked(myEpoch: Int) {
        val stealsAtSchedule = stealCount
        sessionScope?.launch {
            delay(2000)
            synchronized(this@CommunicationRouter) {
                if (epoch != myEpoch || status != RouteStatus.FIGHTING) return@launch
                if (stealCount == stealsAtSchedule) setStatusLocked(RouteStatus.HELD)
            }
        }
    }

    private fun trySetLocked(why: String): Boolean {
        val target = pickBuiltInDevice(output) ?: run {
            DiagnosticsLog.add("Router", "No built-in communication device available ($why)")
            return false
        }
        val ok = audioManager.setCommunicationDevice(target)
        DiagnosticsLog.add("Router", "${if (ok) "Set" else "REJECTED"} ${describe(target)} ($why)")
        Log.i(TAG, "${if (ok) "Set" else "Rejected"} ${describe(target)} ($why)")
        if (ok) {
            consecutiveRejects = 0
            RouterState.setMicLabel(describe(target))
        }
        return ok
    }

    private fun loseLocked(reason: LostReason, detail: String) {
        pendingReassert?.cancel()
        pendingReassert = null
        setStatusLocked(RouteStatus.LOST, reason)
        DiagnosticsLog.add("Router", "LOST ($reason): $detail")
        Log.w(TAG, "Hold lost ($reason): $detail")
        // Listener stays registered so the rest of the call is still captured in the log.
    }

    private fun setStatusLocked(newStatus: RouteStatus, reason: LostReason = LostReason.NONE) {
        status = newStatus
        RouterState.setStatus(newStatus, reason)
    }

    private fun cleanupLocked() {
        pendingReassert = null
        sessionJob?.cancel()
        sessionJob = null
        sessionScope = null
        if (listenerRegistered) {
            audioManager.removeOnCommunicationDeviceChangedListener(deviceListener)
            listenerRegistered = false
        }
        runCatching { audioManager.clearCommunicationDevice() }
        RouterState.setMicLabel("Default")
        setStatusLocked(RouteStatus.IDLE)
    }

    private fun pickBuiltInDevice(desired: Output): AudioDeviceInfo? {
        val wanted = when (desired) {
            Output.EARPIECE -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            Output.SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        val devices = audioManager.availableCommunicationDevices
        return devices.firstOrNull { it.type == wanted }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    private fun isBuiltIn(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ||
            device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    private fun isBluetoothish(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID,
        -> true
        else -> false
    }

    private fun describe(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece + phone mic"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker + phone mic"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth headset (HFP)"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth media (A2DP)"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE speaker"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        else -> "Type ${device.type}"
    }

    companion object {
        private const val TAG = "CommunicationRouter"
        private const val MAX_STEALS = 5
        private const val EARLY_WINDOW_MS = 10_000L
        private const val LATE_REPEAT_WINDOW_MS = 15_000L
        private const val REASSERT_DEBOUNCE_MS = 400L
        private const val WATCHDOG_PERIOD_MS = 2_000L
    }
}
