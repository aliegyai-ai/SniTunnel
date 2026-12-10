package com.redteam.snitunnel.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.redteam.snitunnel.MainActivity
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.tun2socks.TProxyService
import java.io.File
import kotlin.concurrent.thread

class SshVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.redteam.snitunnel.CONNECT"
        const val ACTION_DISCONNECT = "com.redteam.snitunnel.DISCONNECT"
        private const val NOTIF_CHANNEL = "sni_tunnel_vpn"
        private const val NOTIF_ID = 1001
        private const val MTU = 8500
        private const val MAPDNS_ADDR = "198.18.0.2"
    }

    private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var tunnelManager: TunnelManager? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var nativeRunning = false
    @Volatile private var shouldRun = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> { stopTunnel(); return START_NOT_STICKY }
            ACTION_CONNECT -> {
                val cfg = TunnelConfig(
                    serverIp = intent.getStringExtra("ip") ?: "",
                    port = intent.getIntExtra("port", 443),
                    username = intent.getStringExtra("user") ?: "",
                    password = intent.getStringExtra("pass") ?: "",
                    sniList = (intent.getStringExtra("sni") ?: "www.microsoft.com").split(",").map { it.trim() }.filter { it.isNotEmpty() },
                    hostKeyFingerprint = intent.getStringExtra("fp") ?: "",
                    transport = when (intent.getStringExtra("transport")) {
                        "ws" -> TransportMode.WEBSOCKET_CDN
                        "payload" -> TransportMode.HTTP_PAYLOAD
                        else -> TransportMode.DIRECT_SNI
                    },
                    wsUrl = intent.getStringExtra("wsUrl") ?: "",
                    httpPayload = intent.getStringExtra("httpPayload") ?: "",
                    customHost = intent.getStringExtra("customHost") ?: "",
                    customSni = intent.getStringExtra("customSni") ?: "",
                    customPort = intent.getIntExtra("customPort", 80)
                )
                startForegroundSafe()
                startTunnel(cfg)
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(cfg: TunnelConfig) {
        if (worker != null) return
        setState(VpnStatus.CONNECTING, "جاري الاتصال...")
        shouldRun = true

        worker = thread(name = "tunnel-worker") {
            try {
                val manager = TunnelManager(protector = { sock -> protect(sock) })
                manager.connect(cfg)
                tunnelManager = manager

                val builder = Builder()
                    .setSession("SNI Tunnel")
                    .setMtu(MTU)
                    .addAddress("10.0.0.2", 32)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(MAPDNS_ADDR)

                try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

                val fd = builder.establish() ?: throw IllegalStateException("فشل إنشاء واجهة TUN")
                tunFd = fd

                val configPath = writeTproxyConfig(manager.socksPort)

                if (!TProxyService.TProxyStartService(configPath, fd.fd)) {
                    throw IllegalStateException("فشل تشغيل tun2socks")
                }
                nativeRunning = true

                val active = manager.activeSni ?: cfg.sniList.first()
                setState(VpnStatus.CONNECTED, "متصل عبر $active")

                superviseConnection(cfg)
            } catch (e: InterruptedException) {
            } catch (e: Exception) {
                if (shouldRun) {
                    setState(VpnStatus.ERROR, "خطأ: ${e.message}")
                    stopTunnel(keepErrorState = true)
                }
            }
        }
    }

    private fun superviseConnection(cfg: TunnelConfig) {
        while (shouldRun) {
            try { Thread.sleep(5000) } catch (_: InterruptedException) { return }
            if (!shouldRun) return
            val mgr = tunnelManager
            if (mgr == null || !mgr.isConnected()) {
                setState(VpnStatus.CONNECTING, "جاري إعادة الاتصال...")
                reconnect(cfg)
            }
        }
    }

    private fun reconnect(cfg: TunnelConfig) {
        var delayMs = 2000L
        while (shouldRun) {
            try {
                tunnelManager?.disconnect()
                tunnelManager = null
                val mgr = TunnelManager(protector = { sock -> protect(sock) })
                mgr.connect(cfg)
                if (!shouldRun) { mgr.disconnect(); return }
                tunnelManager = mgr
                val active = mgr.activeSni ?: cfg.sniList.first()
                setState(VpnStatus.CONNECTED, "متصل عبر $active")
                return
            } catch (e: Exception) {
                if (!shouldRun) return
                setState(VpnStatus.CONNECTING, "إعادة المحاولة بعد ${delayMs / 1000} ث...")
                try { Thread.sleep(delayMs) } catch (_: InterruptedException) { return }
                delayMs = (delayMs * 2).coerceAtMost(30000L)
            }
        }
    }

    private fun writeTproxyConfig(socksPort: Int): String {
        val yaml = """
            tunnel:
              mtu: $MTU
            socks5:
              address: 127.0.0.1
              port: $socksPort
              udp: 'udp'
            mapdns:
              address: $MAPDNS_ADDR
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
            misc:
              task-stack-size: 20480
              log-level: warn
        """.trimIndent()
        val f = File(filesDir, "tproxy.yml")
        f.writeText(yaml)
        return f.absolutePath
    }

    @Synchronized
    private fun stopTunnel(keepErrorState: Boolean = false) {
        shouldRun = false
        val w = worker
        worker = null
        if (w != null && w != Thread.currentThread()) w.interrupt()

        try {
            if (nativeRunning) {
                TProxyService.TProxyStopService()
                nativeRunning = false
            }
        } catch (_: Throwable) {}
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null
        try { tunnelManager?.disconnect() } catch (_: Exception) {}
        tunnelManager = null

        if (!keepErrorState) setState(VpnStatus.DISCONNECTED, "غير متصل")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (shouldRun || worker != null) stopTunnel()
        super.onDestroy()
    }

    private fun startForegroundSafe() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL, "VPN Tunnel", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val tapIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, NOTIF_CHANNEL)
        else
            @Suppress("DEPRECATION") Notification.Builder(this)

        val notif: Notification = builder
            .setContentTitle("SNI Tunnel")
            .setContentText("النفق شغّال")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(tapIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun setState(s: VpnStatus, msg: String) {
        VpnStateHolder.status.value = s
        VpnStateHolder.message.value = msg
    }
}
