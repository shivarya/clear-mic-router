package com.clearmic.shizuku

/**
 * Optional premium path: keep listening through the earbuds (A2DP) while the call mic
 * falls back to the phone's built-in mic + Clear Calling.
 *
 * The only way to achieve the "earbuds out + phone mic" split without root is to drop the
 * headset's Hands-Free Profile (HFP) connection while leaving A2DP (media) connected.
 * A normal app cannot toggle a system Bluetooth profile, but a Shizuku-backed process
 * (ADB shell privilege, no root) can call the hidden
 * BluetoothHeadset#setConnectionPolicy(device, CONNECTION_POLICY_FORBIDDEN) / connect()
 * via reflection.
 *
 * This is intentionally a stub: the reflective hidden-API calls must be validated on a
 * real Pixel 10 with Shizuku running, so we ship the public-API path first (see
 * [com.clearmic.audio.CommunicationRouter]) and light this up after device testing.
 */
interface HfpProfileController {
    /** True once Shizuku is installed, running, and has granted permission. */
    val isAvailable: Boolean

    /** Forbid HFP on the active headset so call audio stays on A2DP and the mic falls back to the phone. */
    fun suspendHeadsetHfp(): Boolean

    /** Restore HFP so the headset works normally again after the call. */
    fun restoreHeadsetHfp(): Boolean
}

/** No-op implementation used until the Shizuku integration is validated on-device. */
class NoopHfpProfileController : HfpProfileController {
    override val isAvailable: Boolean = false
    override fun suspendHeadsetHfp(): Boolean = false
    override fun restoreHeadsetHfp(): Boolean = false
}
