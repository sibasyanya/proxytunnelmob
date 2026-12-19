package com.example.vpn

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.MainActivity
import com.example.model.TunnelStatus

class ProxyTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val currentStatus = TunnelRuntimeState.status.value
        if (currentStatus == TunnelStatus.CONNECTED || currentStatus == TunnelStatus.CONNECTING) {
            ProxyVpnService.stopService(applicationContext)
            syncTileState()
            return
        }

        val prepareIntent = VpnService.prepare(applicationContext)
        if (prepareIntent != null) {
            // VPN permission not yet granted — launch MainActivity to prompt user
            val activityIntent = Intent(applicationContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_AUTO_CONNECT, true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    applicationContext,
                    100,
                    activityIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(activityIntent)
            }
            return
        }

        ProxyVpnService.startService(applicationContext)
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        val status = TunnelRuntimeState.status.value
        tile.label = "ProxyTunnel"
        tile.state = when (status) {
            TunnelStatus.CONNECTED -> Tile.STATE_ACTIVE
            TunnelStatus.CONNECTING -> Tile.STATE_ACTIVE
            TunnelStatus.DISCONNECTED, TunnelStatus.ERROR -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (status) {
                TunnelStatus.CONNECTED -> "On"
                TunnelStatus.CONNECTING -> "..."
                TunnelStatus.ERROR -> "Error"
                TunnelStatus.DISCONNECTED -> "Off"
            }
        }
        tile.updateTile()
    }

    companion object {
        const val EXTRA_AUTO_CONNECT = "extra_auto_connect"
    }
}
