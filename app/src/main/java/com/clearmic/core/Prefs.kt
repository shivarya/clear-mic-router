package com.clearmic.core

import android.content.Context
import com.clearmic.audio.CommunicationRouter

/** Tiny SharedPreferences wrapper for the handful of settings the app keeps. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("clear_mic", Context.MODE_PRIVATE)

    /** Master switch: auto-engage the phone mic when a call starts. */
    var enabled: Boolean
        get() = sp.getBoolean(KEY_ENABLED, false)
        set(value) = sp.edit().putBoolean(KEY_ENABLED, value).apply()

    /** Which built-in output to pair with the phone mic. */
    var output: CommunicationRouter.Output
        get() = if (sp.getString(KEY_OUTPUT, OUTPUT_EARPIECE) == OUTPUT_SPEAKER) {
            CommunicationRouter.Output.SPEAKER
        } else {
            CommunicationRouter.Output.EARPIECE
        }
        set(value) = sp.edit()
            .putString(KEY_OUTPUT, if (value == CommunicationRouter.Output.SPEAKER) OUTPUT_SPEAKER else OUTPUT_EARPIECE)
            .apply()

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_OUTPUT = "output"
        private const val OUTPUT_EARPIECE = "earpiece"
        private const val OUTPUT_SPEAKER = "speaker"
    }
}
