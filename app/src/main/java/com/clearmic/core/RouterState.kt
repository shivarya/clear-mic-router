package com.clearmic.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide source of truth shared between the UI, the Quick Settings tile, and the
 * foreground service. Kept as a singleton so the tile can flip state without the Activity
 * being alive.
 */
object RouterState {

    /** User intent: should we force the phone mic whenever a call is active? */
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Whether routing is actually applied right now (a call is active AND enabled). */
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** Human-readable description of the mic currently carrying the call. */
    private val _micLabel = MutableStateFlow("Default")
    val micLabel: StateFlow<String> = _micLabel.asStateFlow()

    fun setEnabled(value: Boolean) {
        _enabled.value = value
    }

    fun setActive(value: Boolean) {
        _active.value = value
    }

    fun setMicLabel(value: String) {
        _micLabel.value = value
    }
}
