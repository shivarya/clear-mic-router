package com.clearmic.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.IBinder
import com.clearmic.BuildConfig
import com.clearmic.core.DiagnosticsLog
import com.clearmic.core.Prefs
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import rikka.shizuku.Shizuku

/**
 * App-process side of the Shizuku upgrade: checks availability/permission, binds
 * [HfpPolicyService] under the shell uid for each operation, and persists the returned
 * policy snapshot in [Prefs.savedPolicies] so restore survives process death.
 */
class ShizukuHfpProfileController(
    context: Context,
    private val prefs: Prefs,
) : HfpProfileController {

    private val appContext = context.applicationContext
    private var lastFailed = false

    override fun status(): ShizukuStatus = when {
        !pingShizuku() ->
            if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
        !hasPermission() -> ShizukuStatus.NO_PERMISSION
        lastFailed -> ShizukuStatus.FAILED
        prefs.savedPolicies.isNotEmpty() -> ShizukuStatus.APPLIED
        else -> ShizukuStatus.READY
    }

    override fun requestPermission() {
        runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE) }
    }

    override suspend fun setCallAudioForbidden(forbid: Boolean): Boolean {
        if (!pingShizuku() || !hasPermission()) return false
        val ok = if (forbid) applyForbid() else restoreSaved()
        lastFailed = !ok
        poke()
        return ok
    }

    override suspend fun setBudsCallOutput(enable: Boolean): Boolean {
        if (!pingShizuku() || !hasPermission()) return false
        val result = withService { if (enable) it.pinCallOutputToBuds() else it.clearCallOutputPin() }
            ?: return false
        if (enable) {
            val pinned = runCatching { JSONArray(result) }.getOrNull()
            if (pinned == null || pinned.length() == 0) {
                DiagnosticsLog.add("Shizuku", "Earbud output: no connected earbuds to pin yet (will apply on connect)")
                return true
            }
            var anyOk = false
            for (i in 0 until pinned.length()) {
                val entry = pinned.optJSONObject(i) ?: continue
                val ok = entry.optInt("status", -1) == 0
                anyOk = anyOk || ok
                DiagnosticsLog.add(
                    "Shizuku",
                    "Keep call output in earbuds: ${entry.optString("name")} ok=$ok",
                )
            }
            return anyOk
        }
        DiagnosticsLog.add("Shizuku", "Cleared earbud call-output pin: $result")
        return true
    }

    override suspend fun isCallOutputOnBuds(): Boolean? {
        if (!pingShizuku() || !hasPermission()) return null
        val type = withService { it.currentCallOutputType() } ?: return null
        if (type < 0) return null
        return type in BUD_OUTPUT_TYPES
    }

    private suspend fun applyForbid(): Boolean {
        val result = withService { it.applyForbid() } ?: return false
        val applied = runCatching { JSONArray(result) }.getOrNull() ?: return false
        if (applied.length() == 0) {
            DiagnosticsLog.add("Shizuku", "No connected headsets to forbid (will apply on connect)")
            return true
        }
        var anyOk = false
        for (i in 0 until applied.length()) {
            val entry = applied.optJSONObject(i) ?: continue
            anyOk = anyOk || entry.optBoolean("ok", false)
            DiagnosticsLog.add(
                "Shizuku",
                "Forbid call audio: ${entry.optString("name")} profile=${entry.optInt("profile")} " +
                    "ok=${entry.optBoolean("ok")}",
            )
        }
        if (anyOk) prefs.savedPolicies = mergePolicies(prefs.savedPolicies, applied)
        return anyOk
    }

    private suspend fun restoreSaved(): Boolean {
        val saved = prefs.savedPolicies
        if (saved.isEmpty()) return true
        val result = withService { it.restore(saved) } ?: return false
        DiagnosticsLog.add("Shizuku", "Restore call audio: $result")
        prefs.savedPolicies = ""
        return true
    }

    /** Bind the shell-uid user service, run [block], then unbind (kills the helper process). */
    private suspend fun <T> withService(block: (IHfpPolicyService) -> T): T? {
        var connection: ServiceConnection? = null
        val service = withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        if (cont.isActive) cont.resume(IHfpPolicyService.Stub.asInterface(binder))
                    }

                    override fun onServiceDisconnected(name: ComponentName) {}

                    override fun onNullBinding(name: ComponentName) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                connection = conn
                try {
                    Shizuku.bindUserService(userServiceArgs, conn)
                } catch (t: Throwable) {
                    DiagnosticsLog.add("Shizuku", "bindUserService failed: ${t.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        if (service == null) {
            DiagnosticsLog.add("Shizuku", "User service did not bind within ${BIND_TIMEOUT_MS}ms")
            connection?.let { runCatching { Shizuku.unbindUserService(userServiceArgs, it, true) } }
            return null
        }
        return try {
            block(service)
        } catch (t: Throwable) {
            DiagnosticsLog.add("Shizuku", "User service call failed: ${t.message}")
            null
        } finally {
            connection?.let { runCatching { Shizuku.unbindUserService(userServiceArgs, it, true) } }
        }
    }

    private fun pingShizuku(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    private fun hasPermission(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun isShizukuInstalled(): Boolean = runCatching {
        appContext.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Union of old + new snapshots, deduped by device+profile (re-applies must not lose entries). */
    private fun mergePolicies(oldJson: String, new: JSONArray): String {
        val merged = JSONArray()
        val seen = mutableSetOf<String>()
        val old = runCatching { JSONArray(oldJson) }.getOrNull() ?: JSONArray()
        for (array in listOf(new, old)) {
            for (i in 0 until array.length()) {
                val entry = array.optJSONObject(i) ?: continue
                val key = "${entry.optString("addr")}/${entry.optInt("profile")}"
                if (seen.add(key)) merged.put(entry)
            }
        }
        return merged.toString()
    }

    companion object {
        const val PERMISSION_REQUEST_CODE = 4711
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val BIND_TIMEOUT_MS = 10_000L

        /** AudioDeviceInfo output types that mean "you're hearing it in the earbuds". */
        private val BUD_OUTPUT_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
        )

        private val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, HfpPolicyService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("hfp")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        /** Bumped so the UI re-reads [ShizukuHfpProfileController.status] after async events. */
        private val _refreshTicker = MutableStateFlow(0)
        val refreshTicker: StateFlow<Int> = _refreshTicker.asStateFlow()

        fun poke() {
            _refreshTicker.value++
        }
    }
}
