package com.clearmic

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.clearmic.core.Prefs
import com.clearmic.service.RoutingService
import com.clearmic.shizuku.ShizukuHfpProfileController
import com.clearmic.ui.HomeScreen
import com.clearmic.ui.theme.ClearMicTheme
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* UI re-reads granted state on resume */ }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> ShizukuHfpProfileController.poke() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }
        rearmServiceIfEnabled()
        setContent {
            ClearMicTheme {
                HomeScreen(onRequestPermissions = ::requestNeededPermissions)
            }
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        super.onDestroy()
    }

    /**
     * The "enabled" pref survives process death (crash, reboot, swipe-away) but the routing
     * service doesn't, and nothing restarts it — the user is left believing routing is armed
     * while calls silently stay on the Bluetooth mic. Opening the app is the one reliable
     * foreground moment where we may start the mic-typed FGS, so reconcile here.
     */
    private fun rearmServiceIfEnabled() {
        val granted = { p: String ->
            ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        }
        if (Prefs(this).enabled &&
            granted(Manifest.permission.RECORD_AUDIO) &&
            granted(Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            RoutingService.start(this)
        }
    }

    private fun requestNeededPermissions() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(needed.toTypedArray())
    }
}
