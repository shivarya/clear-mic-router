package com.clearmic.core

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory ring buffer of routing events, surfaced in the UI as the "Route log" card.
 * This is the debugging story for devices we can't touch: a user on any OEM can copy the
 * log after a call and paste it into an issue, showing exactly who stole the route and
 * how the hold state machine responded.
 */
object DiagnosticsLog {

    data class Entry(val wallClock: Long, val tag: String, val message: String) {
        fun format(): String = "${TIME_FORMAT.format(Date(wallClock))} [$tag] $message"
    }

    private const val MAX_ENTRIES = 200
    private val buffer = ArrayDeque<Entry>(MAX_ENTRIES)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** One-line verdict for the most recent call, e.g. "Held (2 re-asserts)". */
    private val _lastCallOutcome = MutableStateFlow<String?>(null)
    val lastCallOutcome: StateFlow<String?> = _lastCallOutcome.asStateFlow()

    @Synchronized
    fun add(tag: String, message: String) {
        if (buffer.size >= MAX_ENTRIES) buffer.removeFirst()
        buffer.addLast(Entry(System.currentTimeMillis(), tag, message))
        _entries.value = buffer.toList()
    }

    fun setLastCallOutcome(outcome: String) {
        _lastCallOutcome.value = outcome
        add("Outcome", outcome)
    }

    /** Full log as plain text (newest last) for the clipboard. */
    @Synchronized
    fun dump(): String = buffer.joinToString("\n") { it.format() }

    private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
}
