package com.clearmic.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.clearmic.core.RouterState
import com.clearmic.core.RouteStatus
import com.clearmic.service.RoutingService

/**
 * One-tap toggle in the Quick Settings shade. Turning it on starts the foreground service
 * (which then auto-engages the phone mic during calls); turning it off stops it. Lets the
 * user flip behaviour for pocket vs. hand-held calls without opening the app.
 */
class ClearMicTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        // A tap on the lockscreen is outside the tile's FGS-start exemption and used to
        // crash the service with ForegroundServiceStartNotAllowedException — unlock first.
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        val turningOn = !RouterState.enabled.value
        if (turningOn) {
            RoutingService.start(this)
            RouterState.setEnabled(true)
        } else {
            RoutingService.stop(this)
            RouterState.setEnabled(false)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val on = RouterState.enabled.value
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            !on -> "Off"
            else -> when (RouterState.status.value) {
                RouteStatus.HELD -> "Phone mic active"
                RouteStatus.ASSERTING, RouteStatus.FIGHTING -> "Engaging…"
                RouteStatus.LOST -> "Route lost"
                RouteStatus.IDLE -> "Watching for calls"
            }
        }
        tile.updateTile()
    }
}
