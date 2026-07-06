package com.clearmic.audio

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.clearmic.core.DiagnosticsLog
import java.util.concurrent.Executor

/**
 * Detects when *any* call becomes active by watching the audio focus mode, not the
 * telephony state. This is deliberate: cellular calls move the system to
 * [AudioManager.MODE_IN_CALL] while VoIP apps (WhatsApp, Teams, Meet) move it to
 * [AudioManager.MODE_IN_COMMUNICATION]. Listening on the mode covers both, whereas
 * TelephonyManager would miss every VoIP call.
 */
class CallStateMonitor(
    context: Context,
    private val onCallActive: () -> Unit,
    private val onCallEnded: () -> Unit,
) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val executor = Executor { it.run() }
    private var lastInCall = false

    private val listener = AudioManager.OnModeChangedListener { mode ->
        val inCall = mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL
        if (inCall == lastInCall) return@OnModeChangedListener
        lastInCall = inCall
        Log.i(TAG, "Audio mode -> $mode (inCall=$inCall)")
        DiagnosticsLog.add("Call", "Audio mode -> ${modeName(mode)} (inCall=$inCall)")
        if (inCall) onCallActive() else onCallEnded()
    }

    fun start() {
        lastInCall = audioManager.mode.let {
            it == AudioManager.MODE_IN_COMMUNICATION || it == AudioManager.MODE_IN_CALL
        }
        audioManager.addOnModeChangedListener(executor, listener)
        if (lastInCall) onCallActive()
    }

    fun stop() {
        audioManager.removeOnModeChangedListener(listener)
    }

    companion object {
        private const val TAG = "CallStateMonitor"

        private fun modeName(mode: Int): String = when (mode) {
            AudioManager.MODE_NORMAL -> "NORMAL"
            AudioManager.MODE_RINGTONE -> "RINGTONE"
            AudioManager.MODE_IN_CALL -> "IN_CALL"
            AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            AudioManager.MODE_CALL_SCREENING -> "CALL_SCREENING"
            else -> "MODE_$mode"
        }
    }
}
