@file:Suppress("UNUSED_PARAMETER")
package com.redteam.snitunnel.vpn

class SshVpnService : android.app.Service() {
    override fun onBind(i: android.content.Intent?): android.os.IBinder? = null
    companion object {
        const val ACTION_CONNECT = "com.redteam.snitunnel.CONNECT"
        const val ACTION_DISCONNECT = "com.redteam.snitunnel.DISCONNECT"
        const val ACTION_SWITCH = "com.redteam.snitunnel.SWITCH"
        const val ACTION_REAPPLY_APPS = "com.redteam.snitunnel.REAPPLY_APPS"
        const val EXTRA_BY = "by"
        const val BY_USER = "user"
        const val BY_HUNTER = "hunter"
        const val BY_WIFI = "wifi"
        fun reconfigureTunnel(ctx: android.content.Context, onlyHysteria: Boolean) {}
    }
}
