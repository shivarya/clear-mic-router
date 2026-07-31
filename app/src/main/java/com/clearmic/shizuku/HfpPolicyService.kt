package com.clearmic.shizuku

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.Keep
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Runs inside a Shizuku user service process under the shell uid (2000), which holds
 * BLUETOOTH_PRIVILEGED — so the hidden BluetoothProfile#setConnectionPolicy() calls that a
 * normal app can never make succeed here. This is what lets the app turn the earbuds'
 * "Phone calls" toggle off/on programmatically.
 *
 * All Bluetooth work goes through the ordinary profile proxies; only setConnectionPolicy /
 * getConnectionPolicy are hidden APIs, unlocked with HiddenApiBypass.
 */
@Keep
@SuppressLint("MissingPermission") // shell uid holds BLUETOOTH_CONNECT + BLUETOOTH_PRIVILEGED
class HfpPolicyService() : IHfpPolicyService.Stub() {

    private var providedContext: Context? = null

    /** Shizuku v13+ passes a Context when this constructor exists. */
    @Keep
    constructor(context: Context) : this() {
        providedContext = context
    }

    init {
        HiddenApiBypass.addHiddenApiExemptions("")
    }

    private val context: Context by lazy {
        providedContext ?: runCatching { systemContext() }.getOrNull()
            ?: error("No usable context in Shizuku process")
    }

    /**
     * Resolving the adapter inside the Shizuku user-service (shell uid) process is finicky:
     * the Context Shizuku hands us has no BLUETOOTH_SERVICE registered, so the obvious
     * `context.getSystemService(...)` returns null (this used to make every forbid a silent
     * no-op). Try each context we can obtain, then fall back to the static default adapter,
     * which resolves through the `IBluetoothManager` binder that the shell uid can reach.
     */
    private val adapter: BluetoothAdapter? by lazy { resolveAdapter() }

    private fun resolveAdapter(): BluetoothAdapter? {
        val tiers = listOf<Pair<String, () -> BluetoothAdapter?>>(
            "providedContext.getSystemService" to {
                (providedContext?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            },
            "systemContext.getSystemService" to {
                (systemContext().getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            },
            "getDefaultAdapter" to {
                @Suppress("DEPRECATION")
                BluetoothAdapter.getDefaultAdapter()
            },
            "IBluetoothManager binder" to { adapterFromBinder() },
        )
        for ((name, resolve) in tiers) {
            val result = runCatching { resolve() }
            val adapter = result.getOrNull()
            if (adapter != null) {
                Log.i(TAG, "BluetoothAdapter resolved via $name")
                return adapter
            }
            Log.w(TAG, "adapter tier '$name' -> ${result.exceptionOrNull()?.let { "threw ${it.javaClass.simpleName}: ${it.message}" } ?: "null"}")
        }
        return null
    }

    /**
     * Last resort: the Shizuku process never ran the app bootstrap (ActivityThread) that
     * registers BluetoothFrameworkInitializer, so getDefaultAdapter() reports
     * "BluetoothServiceManager is null". Construct and register a BluetoothServiceManager
     * ourselves (its ServiceRegisterer resolves the `bluetooth_manager` binder lazily, which
     * the shell uid can reach), then getDefaultAdapter() constructs normally.
     */
    private fun adapterFromBinder(): BluetoothAdapter? {
        val fwInit = Class.forName("android.bluetooth.BluetoothFrameworkInitializer")
        val setter = fwInit.getDeclaredMethod(
            "setBluetoothServiceManager",
            Class.forName("android.os.BluetoothServiceManager"),
        ).apply { isAccessible = true }
        val bsm = Class.forName("android.os.BluetoothServiceManager")
            .getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        // No-op if the framework was already primed (throws IllegalStateException, ignore).
        runCatching { setter.invoke(null, bsm) }
        @Suppress("DEPRECATION")
        return BluetoothAdapter.getDefaultAdapter()
    }

    override fun destroy() {
        Log.i(TAG, "destroy() — exiting user service process")
        System.exit(0)
    }

    override fun applyForbid(): String {
        val results = JSONArray()
        for (profile in callAudioProfiles()) {
            withProfileProxy(profile) { proxy ->
                val devices = runCatching { proxy.connectedDevices }.getOrDefault(emptyList())
                for (device in devices) {
                    val prev = getConnectionPolicy(proxy, device)
                    val ok = setConnectionPolicy(proxy, device, POLICY_FORBIDDEN)
                    Log.i(TAG, "forbid ${device.address} profile=$profile prev=$prev ok=$ok")
                    results.put(
                        JSONObject()
                            .put("addr", device.address)
                            .put("name", runCatching { device.name }.getOrNull() ?: device.address)
                            .put("profile", profile)
                            .put("prevPolicy", prev)
                            .put("ok", ok),
                    )
                }
            }
        }
        return results.toString()
    }

    override fun restore(savedJson: String): String {
        val results = JSONArray()
        val saved = runCatching { JSONArray(savedJson) }.getOrNull() ?: return results.toString()
        // Group saved entries by profile so each proxy is opened once.
        val byProfile = mutableMapOf<Int, MutableList<String>>()
        for (i in 0 until saved.length()) {
            val entry = saved.optJSONObject(i) ?: continue
            if (!entry.optBoolean("ok", false)) continue
            byProfile.getOrPut(entry.optInt("profile")) { mutableListOf() }
                .add(entry.optString("addr"))
        }
        for ((profile, addrs) in byProfile) {
            withProfileProxy(profile) { proxy ->
                for (addr in addrs) {
                    val device = runCatching { adapter?.getRemoteDevice(addr) }.getOrNull() ?: continue
                    val ok = setConnectionPolicy(proxy, device, POLICY_ALLOWED)
                    // Nudge the stack to bring the profile back up right away; policy alone
                    // may wait for the next connection cycle.
                    if (ok) runCatching { invokeHidden(proxy, "connect", device) }
                    Log.i(TAG, "restore $addr profile=$profile ok=$ok")
                    results.put(JSONObject().put("addr", addr).put("profile", profile).put("ok", ok))
                }
            }
        }
        return results.toString()
    }

    override fun dumpStatus(): String {
        val sb = StringBuilder("uid=${android.os.Process.myUid()}")
        for (profile in callAudioProfiles()) {
            val listed = withProfileProxy(profile) { proxy ->
                runCatching { proxy.connectedDevices }.getOrDefault(emptyList()).joinToString {
                    "${it.address} policy=${getConnectionPolicy(proxy, it)}"
                }
            }
            sb.append("; profile $profile: ").append(listed ?: "proxy unavailable")
        }
        return sb.toString()
    }

    /**
     * Pin the telephony/communication output strategy (STRATEGY_PHONE) to the connected
     * earbuds' A2DP sink. Together with the HFP forbid (which strips SCO so the mic falls to
     * the phone's built-in mic), this is what keeps the *listener* in the earbuds while the
     * *talker* uses the phone mic — Android's default would drop call output onto the phone
     * earpiece once SCO is gone. Uses the hidden AudioSystem role API, which the shell uid can
     * call because it holds MODIFY_AUDIO_ROUTING.
     */
    override fun pinCallOutputToBuds(): String {
        val results = JSONArray()
        val a2dpDevices = withProfileProxy(BluetoothProfile.A2DP) { proxy ->
            runCatching { proxy.connectedDevices }.getOrDefault(emptyList())
        }.orEmpty()
        if (a2dpDevices.isEmpty()) {
            Log.w(TAG, "pinCallOutputToBuds: no connected A2DP device")
            return results.toString()
        }
        val strategy = phoneStrategyId()
        val attrs = a2dpDevices.map {
            audioDeviceAttributes(roleOutput, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, it.address)
        }
        val status = runCatching { setDevicesRoleForStrategy(strategy, deviceRolePreferred, attrs) }
            .getOrElse {
                Log.w(TAG, "setDevicesRoleForStrategy failed", it)
                return results.toString()
            }
        for (device in a2dpDevices) {
            Log.i(TAG, "pin call output ${device.address} strategy=$strategy status=$status")
            results.put(
                JSONObject()
                    .put("addr", device.address)
                    .put("name", runCatching { device.name }.getOrNull() ?: device.address)
                    .put("strategy", strategy)
                    .put("status", status),
            )
        }
        return results.toString()
    }

    override fun clearCallOutputPin(): String {
        val strategy = phoneStrategyId()
        val status = runCatching { clearDevicesRoleForStrategy(strategy, deviceRolePreferred) }
            .getOrElse {
                Log.w(TAG, "clearDevicesRoleForStrategy failed", it)
                -1
            }
        Log.i(TAG, "clear call output pin strategy=$strategy status=$status")
        return JSONObject().put("strategy", strategy).put("status", status).toString()
    }

    override fun currentCallOutputType(): Int = runCatching {
        val voiceAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
        val devices = getDevicesForAttributes(voiceAttrs)
        val first = devices.firstOrNull() ?: return -1
        audioDeviceAttributesClass.getMethod("getType").invoke(first) as Int
    }.getOrElse {
        Log.w(TAG, "currentCallOutputType failed", it)
        -1
    }

    @Suppress("UNCHECKED_CAST")
    private fun getDevicesForAttributes(attrs: AudioAttributes): List<Any> = runCatching {
        audioSystemClass.getMethod("getDevicesForAttributes", AudioAttributes::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, attrs, false) as List<Any>
    }.recoverCatching {
        audioSystemClass.getMethod("getDevicesForAttributes", AudioAttributes::class.java)
            .invoke(null, attrs) as List<Any>
    }.getOrDefault(emptyList())

    // ---- Hidden AudioSystem role API (privileged output routing) ----

    private val audioSystemClass by lazy { Class.forName("android.media.AudioSystem") }
    private val audioDeviceAttributesClass by lazy { Class.forName("android.media.AudioDeviceAttributes") }
    private val roleOutput by lazy { audioDeviceAttributesClass.getField("ROLE_OUTPUT").getInt(null) }
    private val deviceRolePreferred by lazy { audioSystemClass.getField("DEVICE_ROLE_PREFERRED").getInt(null) }

    private fun audioDeviceAttributes(role: Int, type: Int, address: String): Any =
        audioDeviceAttributesClass
            .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
            .newInstance(role, type, address)

    private fun setDevicesRoleForStrategy(strategy: Int, role: Int, devices: List<Any>): Int =
        audioSystemClass.getMethod(
            "setDevicesRoleForStrategy",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, List::class.java,
        ).invoke(null, strategy, role, devices) as Int

    private fun clearDevicesRoleForStrategy(strategy: Int, role: Int): Int =
        audioSystemClass.getMethod(
            "clearDevicesRoleForStrategy",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        ).invoke(null, strategy, role) as Int

    /**
     * The product-strategy id that governs voice-call output. Resolve it by asking which
     * strategy handles USAGE_VOICE_COMMUNICATION; fall back to the stable legacy STRATEGY_PHONE
     * id (1) if the hidden strategy list isn't reachable.
     */
    private fun phoneStrategyId(): Int = runCatching {
        val apsClass = Class.forName("android.media.audiopolicy.AudioProductStrategy")
        @Suppress("UNCHECKED_CAST")
        val strategies = apsClass.getMethod("getAudioProductStrategies").invoke(null) as List<Any>
        val voiceAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
        for (s in strategies) {
            val supports = runCatching {
                apsClass.getMethod("supportsAudioAttributes", AudioAttributes::class.java)
                    .invoke(s, voiceAttrs) as Boolean
            }.getOrDefault(false)
            if (supports) return@runCatching apsClass.getMethod("getId").invoke(s) as Int
        }
        PHONE_STRATEGY_FALLBACK
    }.getOrDefault(PHONE_STRATEGY_FALLBACK)

    private fun callAudioProfiles(): List<Int> = buildList {
        add(BluetoothProfile.HEADSET)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(BluetoothProfile.LE_AUDIO)
    }

    private fun <T> withProfileProxy(profile: Int, block: (BluetoothProfile) -> T): T? {
        val bt = adapter ?: run {
            Log.w(TAG, "No BluetoothAdapter in shell process")
            return null
        }
        val latch = CountDownLatch(1)
        var proxy: BluetoothProfile? = null
        val requested = bt.getProfileProxy(
            context,
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, pr: BluetoothProfile) {
                    proxy = pr
                    latch.countDown()
                }

                override fun onServiceDisconnected(p: Int) {}
            },
            profile,
        )
        if (!requested) {
            Log.w(TAG, "getProfileProxy($profile) refused")
            return null
        }
        if (!latch.await(3, TimeUnit.SECONDS)) {
            Log.w(TAG, "getProfileProxy($profile) timed out")
            return null
        }
        val p = proxy ?: return null
        return try {
            block(p)
        } finally {
            runCatching { bt.closeProfileProxy(profile, p) }
        }
    }

    private fun setConnectionPolicy(proxy: BluetoothProfile, device: BluetoothDevice, policy: Int): Boolean =
        runCatching {
            proxy.javaClass
                .getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.javaPrimitiveType)
                .invoke(proxy, device, policy) as? Boolean ?: false
        }.getOrElse {
            Log.w(TAG, "setConnectionPolicy failed", it)
            false
        }

    private fun getConnectionPolicy(proxy: BluetoothProfile, device: BluetoothDevice): Int =
        runCatching {
            proxy.javaClass
                .getMethod("getConnectionPolicy", BluetoothDevice::class.java)
                .invoke(proxy, device) as? Int ?: POLICY_UNKNOWN
        }.getOrDefault(POLICY_UNKNOWN)

    private fun invokeHidden(proxy: BluetoothProfile, method: String, device: BluetoothDevice) {
        proxy.javaClass.getMethod(method, BluetoothDevice::class.java).invoke(proxy, device)
    }

    private fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(thread) as Context
    }

    companion object {
        private const val TAG = "HfpPolicyService"

        // BluetoothProfile.CONNECTION_POLICY_* are @SystemApi; values are stable.
        private const val POLICY_FORBIDDEN = 0
        private const val POLICY_ALLOWED = 100
        private const val POLICY_UNKNOWN = -1

        // Legacy STRATEGY_PHONE id — the audio policy engine's voice-call output strategy.
        // Used only if the hidden AudioProductStrategy list can't be queried.
        private const val PHONE_STRATEGY_FALLBACK = 1
    }
}
