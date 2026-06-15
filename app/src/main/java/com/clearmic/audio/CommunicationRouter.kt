package com.clearmic.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import com.clearmic.core.RouterState

/**
 * Forces the call's communication route onto the phone's built-in audio path so that the
 * Pixel's multi-mic array + Clear Calling engage, instead of the (single-mic) Bluetooth
 * headset's HFP mic.
 *
 * IMPORTANT tradeoff baked into Android's API:
 * [AudioManager.setCommunicationDevice] selects ONE device for the whole communication
 * route — mic AND output are coupled. Selecting a built-in device therefore moves call
 * audio output to the phone earpiece/speaker too. That is fine when the phone is in your
 * hand; to keep listening through the earbuds while using the phone mic you must instead
 * drop the headset's HFP profile (see [com.clearmic.shizuku.HfpProfileController]), which
 * lets the earbuds stay on A2DP for output while the mic falls back to the phone.
 */
class CommunicationRouter(context: Context) {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Preferred built-in output to pair with the built-in mic. */
    enum class Output { EARPIECE, SPEAKER }

    /**
     * Route the active call to the phone's built-in path.
     * @return true if a built-in communication device was selected.
     */
    fun engagePhoneMic(output: Output): Boolean {
        val target = pickBuiltInDevice(output) ?: run {
            Log.w(TAG, "No built-in communication device available")
            return false
        }
        val ok = audioManager.setCommunicationDevice(target)
        if (ok) {
            RouterState.setMicLabel(describe(target))
            Log.i(TAG, "Communication device set to ${describe(target)}")
        } else {
            Log.w(TAG, "setCommunicationDevice rejected for ${describe(target)}")
        }
        return ok
    }

    /** Hand routing back to the platform default (e.g. the Bluetooth headset). */
    fun release() {
        audioManager.clearCommunicationDevice()
        RouterState.setMicLabel("Default")
        Log.i(TAG, "Communication device cleared")
    }

    /**
     * Test-only: opens a fake "in communication" audio session (no actual call) so
     * [engagePhoneMic] and [getCommunicationDevice] can be exercised without placing a real
     * call. Carries no audio anywhere — it only proves the routing API picks the phone's mic.
     * Pair with [endSimulatedSession].
     */
    fun startSimulatedSession(output: Output): Boolean {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        return engagePhoneMic(output)
    }

    /** Ends a session started with [startSimulatedSession]. */
    fun endSimulatedSession() {
        release()
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    /** What the platform currently considers the active communication device. */
    fun currentLabel(): String =
        audioManager.communicationDevice?.let { describe(it) } ?: "Default"

    private fun pickBuiltInDevice(output: Output): AudioDeviceInfo? {
        val wanted = when (output) {
            Output.EARPIECE -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            Output.SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        val devices = audioManager.availableCommunicationDevices
        return devices.firstOrNull { it.type == wanted }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    private fun describe(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece + phone mic"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker + phone mic"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth headset (HFP)"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        else -> "Type ${device.type}"
    }

    companion object {
        private const val TAG = "CommunicationRouter"
    }
}
