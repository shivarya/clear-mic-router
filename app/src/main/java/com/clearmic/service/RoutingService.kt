package com.clearmic.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.lifecycle.LifecycleService
import com.clearmic.MainActivity
import com.clearmic.R
import com.clearmic.audio.CallStateMonitor
import com.clearmic.audio.CommunicationRouter
import com.clearmic.core.Prefs
import com.clearmic.core.RouterState

/**
 * While running, this foreground service listens for call start/end and applies the
 * phone-mic routing for the duration of each call. It claims no mic itself — it only
 * changes the communication device — but uses a microphone-typed foreground service so
 * the routing survives Doze and the screen turning off mid-call.
 */
class RoutingService : LifecycleService() {

    private lateinit var router: CommunicationRouter
    private lateinit var prefs: Prefs
    private var monitor: CallStateMonitor? = null

    override fun onCreate() {
        super.onCreate()
        router = CommunicationRouter(this)
        prefs = Prefs(this)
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
        startForegroundCompat()
        startMonitoring()
        return START_STICKY
    }

    private fun startMonitoring() {
        if (monitor != null) return
        RouterState.setEnabled(true)
        monitor = CallStateMonitor(
            context = this,
            onCallActive = {
                if (prefs.enabled) {
                    val ok = router.engagePhoneMic(prefs.output)
                    RouterState.setActive(ok)
                    updateNotification()
                }
            },
            onCallEnded = {
                router.release()
                RouterState.setActive(false)
                updateNotification()
            },
        ).also { it.start() }
    }

    private fun stopRouting() {
        monitor?.stop()
        monitor = null
        router.release()
        RouterState.setActive(false)
        RouterState.setEnabled(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        monitor?.stop()
        monitor = null
        router.release()
        RouterState.setActive(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val active = RouterState.active.value
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, RoutingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = if (active) {
            "Phone mic active — ${RouterState.micLabel.value}"
        } else {
            "Watching for calls — phone mic will engage automatically"
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Clear Mic Router")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_mic_tile)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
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
