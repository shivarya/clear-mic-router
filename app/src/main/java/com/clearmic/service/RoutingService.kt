package com.clearmic.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothLeAudio
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.clearmic.MainActivity
import com.clearmic.R
import com.clearmic.audio.CallStateMonitor
import com.clearmic.audio.CommunicationRouter
import com.clearmic.core.DiagnosticsLog
import com.clearmic.core.LostReason
import com.clearmic.core.Prefs
import com.clearmic.core.RouterState
import com.clearmic.core.RouteStatus
import com.clearmic.shizuku.HfpProfileController
import com.clearmic.shizuku.ShizukuHfpProfileController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * While running, this foreground service listens for call start/end and holds the
 * phone-mic routing for the duration of each call (see CommunicationRouter's state
 * machine). It claims no mic itself — it only changes the communication device — but uses
 * a microphone-typed foreground service so the routing survives Doze and the screen
 * turning off mid-call. When the Shizuku upgrade is enabled it also keeps connected
 * headsets' call-audio profiles forbidden so there is no route fight at all.
 */
class RoutingService : LifecycleService() {

    private lateinit var router: CommunicationRouter
    private lateinit var prefs: Prefs
    private lateinit var shizuku: HfpProfileController
    private var monitor: CallStateMonitor? = null
    private var notifJob: Job? = null
    private var receiverRegistered = false

    /** Re-applies the Shizuku policy when a headset (re)connects while we're enabled. */
    private val headsetReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
            if (state != BluetoothProfile.STATE_CONNECTED) return
            DiagnosticsLog.add("Service", "Headset connected (${intent.action?.substringAfterLast('.')})")
            if (prefs.enabled && prefs.shizukuUpgradeEnabled) {
                lifecycleScope.launch {
                    // Let the stack finish its connection burst before pulling the profile.
                    delay(1500)
                    shizuku.setCallAudioForbidden(true)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        router = CommunicationRouter(this)
        prefs = Prefs(this)
        shizuku = ShizukuHfpProfileController(this, prefs)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopRouting()
                return START_NOT_STICKY
            }
        }
        if (!startForegroundCompat()) return START_NOT_STICKY
        startMonitoring()
        return START_STICKY
    }

    private fun startMonitoring() {
        if (monitor != null) return
        RouterState.setEnabled(true)
        DiagnosticsLog.add("Service", "Routing service started")
        monitor = CallStateMonitor(
            context = this,
            onCallActive = {
                if (prefs.enabled && !RouterState.simulatedSessionActive.value) {
                    router.beginHold(prefs.output)
                }
            },
            onCallEnded = {
                router.endHold()
            },
        ).also { it.start() }

        notifJob = lifecycleScope.launch {
            combine(
                RouterState.status,
                RouterState.micLabel,
                RouterState.lostReason,
            ) { _, _, _ -> }.collect { updateNotification() }
        }

        registerHeadsetReceiver()
        if (prefs.shizukuUpgradeEnabled) {
            lifecycleScope.launch { shizuku.setCallAudioForbidden(true) }
        }
    }

    private fun stopRouting() {
        monitor?.stop()
        monitor = null
        notifJob?.cancel()
        notifJob = null
        router.endHold()
        RouterState.setEnabled(false)
        unregisterHeadsetReceiver()
        DiagnosticsLog.add("Service", "Routing service stopping")
        if (prefs.shizukuUpgradeEnabled && prefs.savedPolicies.isNotEmpty()) {
            // Give the buds their call audio back before the service goes away.
            lifecycleScope.launch {
                shizuku.setCallAudioForbidden(false)
                finishStop()
            }
        } else {
            finishStop()
        }
    }

    private fun finishStop() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        monitor?.stop()
        monitor = null
        router.endHold()
        router.shutdown()
        unregisterHeadsetReceiver()
        RouterState.setEnabled(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    private fun registerHeadsetReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addAction(BluetoothLeAudio.ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED)
            }
        }
        // These are protected system broadcasts (only the BT stack can send them), so
        // exporting the receiver is safe — and required, since they come from the
        // Bluetooth app's uid, not the system uid.
        ContextCompat.registerReceiver(this, headsetReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
    }

    private fun unregisterHeadsetReceiver() {
        if (!receiverRegistered) return
        runCatching { unregisterReceiver(headsetReceiver) }
        receiverRegistered = false
    }

    /**
     * @return false when the OS refuses the foreground promotion (e.g. a Quick Settings tap
     * from the lockscreen lands outside the FGS-start exemption) — this used to crash the
     * whole process with ForegroundServiceStartNotAllowedException.
     */
    private fun startForegroundCompat(): Boolean {
        val notification = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            DiagnosticsLog.add("Service", "OS denied foreground start — open the app and re-enable")
            RouterState.setEnabled(false)
            stopSelf()
            false
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, RoutingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Clear Mic Router")
            .setContentText(notificationText())
            .setSmallIcon(R.drawable.ic_mic_tile)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
    }

    private fun notificationText(): String = when (RouterState.status.value) {
        RouteStatus.HELD -> "Phone mic active — ${RouterState.micLabel.value}"
        RouteStatus.ASSERTING -> "Call detected — engaging phone mic…"
        RouteStatus.FIGHTING -> "Re-applying phone mic — Bluetooth grabbed the call…"
        RouteStatus.LOST -> when (RouterState.lostReason.value) {
            LostReason.BT_KEEPS_WINNING ->
                "Bluetooth kept taking the call — try the Shizuku upgrade in the app"
            LostReason.REJECTED_BY_OS ->
                "This phone blocks in-call routing by apps — see the app for options"
            LostReason.USER_ROUTE_CHANGE ->
                "Yielded to your route choice" +
                    (RouterState.lastStealerLabel.value?.let { " — $it" } ?: "")
            LostReason.NONE -> "Routing lost this call"
        }
        RouteStatus.IDLE -> "Watching for calls — phone mic will engage automatically"
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, "Call routing", NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Shows when phone-mic routing is watching or active" }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_STOP = "com.clearmic.STOP"
        private const val CHANNEL_ID = "routing"
        private const val NOTIF_ID = 42

        fun start(context: Context) {
            val intent = Intent(context, RoutingService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, RoutingService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
