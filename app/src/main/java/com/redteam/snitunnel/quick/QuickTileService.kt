package com.redteam.snitunnel.quick

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.redteam.snitunnel.MainActivity
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.ProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** زرار SNI Tunnel في الإشعارات السريعة: لمسة = اتصال/قطع بالسيرفر النشط */
class QuickTileService : TileService() {
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        job?.cancel()
        job = CoroutineScope(Dispatchers.Main).launch {
            VpnStateHolder.status.collectLatest { render(it) }
        }
    }

    override fun onStopListening() {
        job?.cancel(); job = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (!VpnControl.toggle(applicationContext)) {
            // محتاج صلاحية VPN أو مفيش سيرفر — نفتح التطبيق
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(i)
            }
        }
    }

    private fun render(s: VpnStatus) {
        val t = qsTile ?: return
        t.state = when (s) {
            VpnStatus.CONNECTED, VpnStatus.CONNECTING -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            t.subtitle = when (s) {
                VpnStatus.CONNECTED -> ProfileStore.get(this).active?.name ?: "Connected"
                VpnStatus.CONNECTING -> "Connecting…"
                VpnStatus.ERROR -> "Error"
                VpnStatus.DISCONNECTED -> "Off"
            }
        }
        t.updateTile()
    }
}
