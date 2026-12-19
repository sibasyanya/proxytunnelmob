package com.example.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.example.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = SettingsRepository(context.applicationContext).getSettingsOnce()
                if (settings.autoStartOnBoot) {
                    val prepareIntent = VpnService.prepare(context.applicationContext)
                    if (prepareIntent == null) {
                        ProxyVpnService.startService(context.applicationContext)
                    } else {
                        TunnelRuntimeState.appendLog(
                            "WARN",
                            "Auto-start skipped: VPN permission required"
                        )
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
