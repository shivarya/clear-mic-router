package com.clearmic.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the route-hold state machine currently is for the ongoing (or absent) call. */
enum class RouteStatus { IDLE, ASSERTING, HELD, FIGHTING, LOST }

/** Why the state machine stopped fighting for the phone mic (only meaningful when LOST). */
enum class LostReason { NONE, REJECTED_BY_OS, BT_KEEPS_WINNING, USER_ROUTE_CHANGE }

/**
 * Process-wide source of truth shared between the UI, the Quick Settings tile, and the
 * foreground service. Kept as a singleton so the tile can flip state without the Activity
 * being alive.
 */
object RouterState {

    /** User intent: should we force the phone mic whenever a call is active? */
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Where the hold state machine is for the current call (IDLE when no call). */
    private val _status = MutableStateFlow(RouteStatus.IDLE)
    val status: StateFlow<RouteStatus> = _status.asStateFlow()

    /** Why we gave up, when [status] is [RouteStatus.LOST]. */
    private val _lostReason = MutableStateFlow(LostReason.NONE)
    val lostReason: StateFlow<LostReason> = _lostReason.asStateFlow()

    /** Label of the device that last stole the route from us (e.g. "Bluetooth LE headset"). */
    private val _lastStealerLabel = MutableStateFlow<String?>(null)
    val lastStealerLabel: StateFlow<String?> = _lastStealerLabel.asStateFlow()

    /** Human-readable description of the mic currently carrying the call. */
    private val _micLabel = MutableStateFlow("Default")
    val micLabel: StateFlow<String> = _micLabel.asStateFlow()

    /**
     * True while the in-app mic test / simulated session holds MODE_IN_COMMUNICATION, so the
     * routing service does not mistake our own test for a real call.
     */
    private val _simulatedSessionActive = MutableStateFlow(false)
    val simulatedSessionActive: StateFlow<Boolean> = _simulatedSessionActive.asStateFlow()

    /** Whether routing is actually applied right now (a call is active AND we hold the route). */
    val active: Boolean
        get() = _status.value == RouteStatus.HELD || _status.value == RouteStatus.FIGHTING

    fun setEnabled(value: Boolean) {
        _enabled.value = value
    }

    fun setStatus(status: RouteStatus, reason: LostReason = LostReason.NONE) {
        _status.value = status
        _lostReason.value = reason
    }

    fun setLastStealer(label: String?) {
        _lastStealerLabel.value = label
    }

    fun setMicLabel(value: String) {
        _micLabel.value = value
    }

    fun setSimulatedSession(active: Boolean) {
        _simulatedSessionActive.value = active
    }
}
