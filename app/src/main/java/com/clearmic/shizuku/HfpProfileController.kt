package com.clearmic.shizuku

/**
 * Reliability upgrade: while routing is enabled, set the connected earbuds' call-audio
 * profiles (HFP, and LE Audio on 13+) to CONNECTION_POLICY_FORBIDDEN so the Bluetooth stack
 * never claims the call route at all. Calls then land on the phone mic + earpiece/speaker
 * natively — no route fight — and the earbuds keep A2DP for media between calls.
 *
 * Honest scope note: this does NOT keep call audio in the earbuds. Android cannot carry
 * call audio over A2DP; with call-audio profiles off, the buds simply sit calls out.
 *
 * Toggling a system Bluetooth profile needs BLUETOOTH_PRIVILEGED, which a normal app can
 * never hold — but Shizuku's shell uid does, so the real work happens in
 * [HfpPolicyService] running under Shizuku (no root needed).
 */
enum class ShizukuStatus {
    /** Shizuku app is not installed. */
    NOT_INSTALLED,

    /** Installed but its service isn't running (needs a start via wireless debugging/root). */
    NOT_RUNNING,

    /** Running, but the user hasn't granted this app the Shizuku permission. */
    NO_PERMISSION,

    /** Ready to apply. */
    READY,

    /** Call-audio profiles are currently forbidden for at least one headset. */
    APPLIED,

    /** Last operation failed — see the route log. */
    FAILED,
}

interface HfpProfileController {
    fun status(): ShizukuStatus

    /** Ask Shizuku for permission (result arrives via the listener in MainActivity). */
    fun requestPermission()

    /**
     * Forbid (true) or restore (false) the call-audio profiles of connected headsets.
     * Returns true when the operation succeeded or there was nothing to do.
     */
    suspend fun setCallAudioForbidden(forbid: Boolean): Boolean

    /**
     * Pin (true) or clear (false) call *output* onto the connected earbuds' A2DP sink, so the
     * listener keeps hearing through the earbuds while the mic (with HFP forbidden) uses the
     * phone. Only meaningful alongside [setCallAudioForbidden]. Returns true on success or when
     * there was nothing to do (e.g. no earbuds connected yet).
     */
    suspend fun setBudsCallOutput(enable: Boolean): Boolean

    /**
     * Whether call output is *actually* on the earbuds right now (true) or the platform
     * overrode the pin back to the phone earpiece/speaker (false); null if it can't be
     * determined. Call mid-call — many phones suspend A2DP during a call and refuse to route
     * call audio there regardless of the pin, so this is how the app reports the truth instead
     * of assuming the pin worked.
     */
    suspend fun isCallOutputOnBuds(): Boolean?
}
