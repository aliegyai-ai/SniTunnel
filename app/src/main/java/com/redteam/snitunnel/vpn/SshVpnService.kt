package com.redteam.snitunnel.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import java.net.DatagramSocket
import java.net.Socket
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.MainActivity
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.TunnelStats
import com.redteam.snitunnel.net.Protector
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONObject
import com.redteam.snitunnel.describe
import com.redteam.snitunnel.hint
import com.redteam.snitunnel.tun2socks.TProxyService
import com.redteam.snitunnel.userMessage
import java.io.File
import kotlin.concurrent.thread

class SshVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.redteam.snitunnel.CONNECT"
        const val ACTION_DISCONNECT = "com.redteam.snitunnel.DISCONNECT"
        private const val TAG = "Service"
        private const val NOTIF_CHANNEL = "sni_tunnel_vpn"
        private const val NOTIF_ID = 1001
        // 8500 كانت كبيرة جدًا وغير واقعية لأي شبكة حقيقية (موبايل داتا/واي فاي) —
        // بتخلّي الحزم الكبيرة تتضرب بصمت (MTU black-hole) فيوصل بس حاجات صغيرة
        // ("متصل" بس من غير تصفّح حقيقي). 1400 رقم آمن معتمد في أغلب تطبيقات الـ VPN.
        private const val MTU = 1400
        private const val MAPDNS_ADDR = "198.18.0.2"
        private const val UDPGW_DNS_ADDR = "8.8.8.8"
        /** كل IPv4 ماعدا 10/8 و172.16/12 و192.168/16 و169.254/16 و224/3 */
        private val PUBLIC_V4 = listOf(
            "0.0.0.0" to 5, "8.0.0.0" to 7, "11.0.0.0" to 8, "12.0.0.0" to 6, "16.0.0.0" to 4, "32.0.0.0" to 3, "64.0.0.0" to 2, "128.0.0.0" to 3, "160.0.0.0" to 5, "168.0.0.0" to 8, "169.0.0.0" to 9, "169.128.0.0" to 10, "169.192.0.0" to 11, "169.224.0.0" to 12, "169.240.0.0" to 13, "169.248.0.0" to 14, "169.252.0.0" to 15, "169.255.0.0" to 16, "170.0.0.0" to 7, "172.0.0.0" to 12, "172.32.0.0" to 11, "172.64.0.0" to 10, "172.128.0.0" to 9, "173.0.0.0" to 8, "174.0.0.0" to 7, "176.0.0.0" to 4, "192.0.0.0" to 9, "192.128.0.0" to 11, "192.160.0.0" to 13, "192.169.0.0" to 16, "192.170.0.0" to 15, "192.172.0.0" to 14, "192.176.0.0" to 12, "192.192.0.0" to 10, "193.0.0.0" to 8, "194.0.0.0" to 7, "196.0.0.0" to 6, "200.0.0.0" to 5, "208.0.0.0" to 4
        )
    }

    private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var mtu: Int = MTU

    /** المسارات: كل IPv4 (ما عدا الشبكة المحلية لو مطلوب) + IPv6 مقفول جوه النفق لو مطلوب */
    private fun applyRoutes(b: Builder, st: com.redteam.snitunnel.AppSettings) {
        if (st.bypassLan && Build.VERSION.SDK_INT >= 33) {
            b.addRoute("0.0.0.0", 0)
            listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "169.254.0.0" to 16, "224.0.0.0" to 4)
                .forEach { (a, p) -> try { b.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName(a), p)) } catch (_: Exception) {} }
        } else if (st.bypassLan) {
            // أندرويد أقدم من 13: كل IPv4 العامة ماعدا النطاقات المحلية
            PUBLIC_V4.forEach { (a, p) -> b.addRoute(a, p) }
        } else {
            b.addRoute("0.0.0.0", 0)
        }
        if (st.blockIpv6) {
            // IPv6 بيدخل الواجهة ومابيطلعش (hev مش معمول له IPv6) — فالتطبيقات ترجع لـ IPv4 جوه النفق
            try { b.addAddress("fd00:5e7:7e1::2", 128); b.addRoute("::", 0) } catch (_: Exception) {}
        }
    }

    private fun applyPerApp(b: Builder, st: com.redteam.snitunnel.AppSettings) {
        val list = st.perAppList
        when {
            st.perAppMode == "include" && list.isNotEmpty() ->
                list.forEach { pkg -> try { b.addAllowedApplication(pkg) } catch (_: Exception) {} }
            else -> {
                try { b.addDisallowedApplication(packageName) } catch (_: Exception) {}
                if (st.perAppMode == "exclude")
                    list.forEach { pkg -> try { b.addDisallowedApplication(pkg) } catch (_: Exception) {} }
            }
        }
    }
    @Volatile private var tunnelManager: TunnelManager? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var nativeRunning = false
    @Volatile private var shouldRun = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    /** VpnService.protect() بنوعيه، عشان WsSshBridge/SimpleDns يستخدموه برضه */
    private val serviceProtector = object : Protector {
        override fun protect(socket: Socket): Boolean = this@SshVpnService.protect(socket)
        override fun protect(socket: DatagramSocket): Boolean = this@SshVpnService.protect(socket)
    }

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppLog.init(this)
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                AppLog.i(TAG, "المستخدم طلب قطع الاتصال")
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val profileJson = intent.getStringExtra("profileJson")
                val profile = profileJson?.let { ServerProfile.fromJson(JSONObject(it)) }
                if (profile == null) {
                    AppLog.e(TAG, "طلب اتصال من غير بروفايل")
                    return START_NOT_STICKY
                }
                if (!profile.protocol.implemented) {
                    AppLog.w(TAG, "بروتوكول ${profile.protocol.label} لسه مش مفعّل")
                    setState(VpnStatus.ERROR, "${profile.protocol.label} لسه قيد التفعيل في تحديث قادم")
                    return START_NOT_STICKY
                }
                val cfg = if (profile.protocol.isXray) {
                    val trojan = profile.protocol == ProtocolType.TROJAN
                    val smart = profile.protocol == ProtocolType.SMART
                    val backups = com.redteam.snitunnel.net.AddressPool.parse(profile.backupAddresses)
                    TunnelConfig(
                        // بيانات ssh80 — بتستخدم في الوضع الذكي كآخر محاولة
                        serverIp = profile.serverIp, port = profile.port,
                        username = if (smart) profile.username.trim() else "",
                        password = if (smart) profile.password.trim() else "",
                        sniList = emptyList(),
                        hostKeyFingerprint = if (smart) profile.hostKeyFingerprint.trim() else "",
                        transport = when {
                            smart -> TransportMode.SMART
                            trojan -> TransportMode.TROJAN
                            else -> TransportMode.VLESS
                        },
                        vServer = profile.vServer.trim(), vPort = profile.vPort,
                        vUuid = if (trojan) profile.vPassword.trim() else profile.vUuid.trim(),
                        vProto = if (trojan) "trojan" else "vless",
                        vPassword = profile.vPassword.trim(),
                        vPath = profile.vPath.trim(), vTls = profile.vSecurity.equals("tls", true),
                        vHost = profile.vHost.trim(), vSni = profile.vSni.trim(),
                        vMux = profile.vMux,
                        vPayload = profile.vPayload,
                        smartVlessPath = profile.vPath.trim().ifBlank { "/vless" },
                        smartTrojanPath = profile.vTrojanPath.trim().ifBlank { "/trojan" },
                        backupAddresses = backups,
                        plHost = profile.plHost.trim(), plPort = profile.plPort,
                        plTls = false, plUseProxy = true, plUsePayload = true,
                        plPayload = profile.plPayload, plSni = profile.plSni.trim(),
                        plTlsVersion = profile.plTlsVersion,
                        plProxy = profile.plProxy.trim(),
                        udpgwPort = profile.plUdpgwPort.coerceIn(0, 65535),
                        udpgwDns = profile.plUdpgwPort > 0 && profile.plUdpgwDns
                    )
                } else if (profile.protocol == ProtocolType.SHADOWSOCKS) {
                    TunnelConfig(
                        serverIp = "", port = 0, username = "", password = "",
                        sniList = emptyList(), hostKeyFingerprint = "",
                        transport = TransportMode.SHADOWSOCKS,
                        ssServer = profile.ssServer,
                        ssPort = profile.ssPort,
                        ssSni = profile.ssSni,
                        ssPassword = profile.ssPassword,
                        ssMethod = profile.ssMethod,
                        ssCertRaw = profile.ssCertRaw
                    )
                } else {
                    TunnelConfig(
                        serverIp = profile.serverIp,
                        port = profile.port,
                        username = profile.username.trim(),
                        password = profile.password.trim(),
                        sniList = profile.sniList.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            .ifEmpty { listOf("www.microsoft.com") },
                        hostKeyFingerprint = profile.hostKeyFingerprint,
                        transport = when (profile.protocol) {
                            ProtocolType.SSH_WS -> TransportMode.WEBSOCKET_CDN
                            ProtocolType.SSH_DNSTT -> TransportMode.DNSTT
                            else -> if (profile.protocol.isSshFamily) TransportMode.HTTP_PAYLOAD else TransportMode.DIRECT_SNI
                        },
                        wsUrl = profile.wsUrl,
                        wsIpOverride = profile.wsIpOverride,
                        wsCustomDns = profile.wsCustomDns,
                        wsFragmentTls = profile.wsFragmentTls,
                        plHost = profile.plHost.trim(),
                        plPort = profile.plPort,
                        plTls = profile.protocol.usesTls,
                        plUseProxy = profile.protocol.usesProxy,
                        plUsePayload = profile.protocol.usesPayload,
                        udpgwPort = if (profile.protocol.isSshFamily) profile.plUdpgwPort.coerceIn(0, 65535) else 0,
                        udpgwDns = profile.protocol.isSshFamily && profile.plUdpgwPort > 0 && profile.plUdpgwDns,
                        plSni = profile.plSni.trim(),
                        plTlsVersion = profile.plTlsVersion,
                        plPayload = profile.plPayload,
                        dnsttMode = profile.dnsttMode,
                        dnsttResolver = profile.dnsttResolver.trim(),
                        dnsttNameserver = profile.dnsttNameserver.trim(),
                        dnsttPubkey = profile.dnsttPubkey.trim(),
                        plProxy = if (profile.protocol.usesProxy) profile.plProxy.trim() else "",
                        plProxyUser = if (profile.plProxyAuth) profile.plProxyUser.trim() else "",
                        plProxyPass = if (profile.plProxyAuth) profile.plProxyPass.trim() else "",
                        backupAddresses = if (profile.protocol.usesProxy)
                            com.redteam.snitunnel.net.AddressPool.parse(profile.backupAddresses) else emptyList()
                    )
                }
                // ملحوظة: الباسورد عمره ما بيتسجّل
                val target = when (cfg.transport) {
                    TransportMode.WEBSOCKET_CDN -> cfg.wsUrl
                    TransportMode.DNSTT -> "DNSTT ${cfg.dnsttMode} ${cfg.dnsttResolver} → ${cfg.dnsttNameserver} udpgw=${cfg.udpgwPort}"
                    TransportMode.HTTP_PAYLOAD -> "${cfg.plHost}:${cfg.plPort}" +
                        (if (cfg.plProxy.isNotBlank()) " via proxy ${cfg.plProxy}" else "") +
                        " payload=${cfg.plUsePayload} udpgw=${cfg.udpgwPort}" +
                        " tls=${cfg.plTls}${if (cfg.plTls) " SNI=${cfg.plSni}" else ""}"
                    TransportMode.SHADOWSOCKS -> "${cfg.ssServer}:${cfg.ssPort} SNI=${cfg.ssSni}"
                    TransportMode.VLESS, TransportMode.TROJAN -> "${cfg.vProto} ${cfg.vServer}:${cfg.vPort} host=${cfg.vHost} path=${cfg.vPath} tls=${cfg.vTls} mux=${cfg.vMux}"
                    TransportMode.SMART -> "SMART ${cfg.vServer}:${cfg.vPort} (vless+trojan${if (cfg.hostKeyFingerprint.isNotBlank()) "+ssh80" else ""}) mux=${cfg.vMux}"
                    TransportMode.DIRECT_SNI -> "${cfg.serverIp}:${cfg.port} SNIs=${cfg.sniList.joinToString(",")}"
                }
                AppLog.i(TAG, "—— طلب اتصال: ${profile.name} (${cfg.transport}) → $target (user=${cfg.username})")
                startForegroundSafe()
                startTunnel(cfg)
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(cfg: TunnelConfig) {
        if (worker != null) {
            AppLog.w(TAG, "في اتصال شغال أو جاري — تجاهلت الطلب")
            return
        }
        setState(VpnStatus.CONNECTING, "جاري الاتصال...")
        shouldRun = true
        VpnStateHolder.stats.value = TunnelStats()   // إحصائيات جلسة جديدة
        registerNetworkLogger()

        worker = thread(name = "tunnel-worker") {
            try {
                // 1) اتصال SSH + SOCKS
                val manager = TunnelManager(protector = serviceProtector, nativeLibDir = applicationInfo.nativeLibraryDir,
                    networkDns = { com.redteam.snitunnel.net.NetDns.servers(this) },
                    workDir = cacheDir.absolutePath)
                manager.connect(cfg)
                tunnelManager = manager

                // 2) واجهة TUN
                val st = com.redteam.snitunnel.AppSettings(this)
                mtu = st.mtu
                val builder = Builder()
                    .setSession("SNI Tunnel")
                    .setMtu(mtu)
                    .addAddress("10.0.0.2", 32)
                applyRoutes(builder, st)
                // DNS: لو udpgw DNS شغال → DNS حقيقي بيعدّي جوه udpgw ويتحل على السيرفر،
                // وإلا بيتجاوب محلياً من hev (mapdns) وأسماء المواقع بتتحل على السيرفر
                val customDns = st.vpnDns.split(",", " ").map { it.trim() }.filter { it.isNotBlank() }
                if (customDns.isNotEmpty() && (manager.dnsViaUdpgw || manager.usesXray)) {
                    // DNS مخصص — بيعدّي جوه النفق (UDP عبر udpgw أو xray)
                    customDns.forEach { d -> try { builder.addDnsServer(d) } catch (_: Exception) {} }
                } else if (manager.dnsViaUdpgw) builder.addDnsServer(UDPGW_DNS_ADDR) else builder.addDnsServer(MAPDNS_ADDR)

                applyPerApp(builder, st)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

                val fd = builder.establish() ?: throw IllegalStateException("فشل إنشاء واجهة TUN")
                tunFd = fd
                AppLog.i(TAG, "واجهة TUN اتعملت (MTU=$mtu lan=${st.bypassLan} ipv6Block=${st.blockIpv6} apps=${st.perAppMode}/${st.perAppList.size})")

                // 3) config الخاص بـ hev-socks5-tunnel
                val configPath = writeTproxyConfig(manager.socksPort, manager.udpOverUdpgw, !manager.dnsViaUdpgw)

                // 4) تشغيل tun2socks
                if (!TProxyService.TProxyStartService(configPath, fd.fd)) {
                    throw IllegalStateException("فشل تشغيل tun2socks")
                }
                nativeRunning = true
                AppLog.i(TAG, "tun2socks اشتغل")

                val now = System.currentTimeMillis()
                VpnStateHolder.updateStats {
                    it.copy(connectedSinceMs = now, sessions = it.sessions + 1, lastConnectMs = manager.lastConnectMs)
                }
                setState(VpnStatus.CONNECTED, "متصل عبر ${manager.activeSni ?: cfg.sniList.first()}")
                AppLog.i(TAG, "✔ متصل عبر ${manager.activeSni ?: cfg.sniList.first()} (اتصال خد ${manager.lastConnectMs}ms)")

                // 5) مراقبة الاتصال وإعادته تلقائياً لو قطع
                superviseConnection(cfg)
            } catch (e: InterruptedException) {
                // اتقفل بإيد المستخدم
            } catch (e: Exception) {
                if (shouldRun) {
                    AppLog.e(TAG, "فشل الاتصال", e)
                    recordFailure(e)
                    setState(VpnStatus.ERROR, "خطأ: ${e.userMessage()}")
                    stopTunnel(keepErrorState = true)
                }
            }
        }
    }

    private fun recordFailure(e: Throwable) {
        val reason = e.hint() ?: e.describe().take(120)
        VpnStateHolder.updateStats {
            it.copy(failures = it.failures + 1, lastError = reason, lastErrorAt = System.currentTimeMillis())
        }
    }

    /** بيشيك كل 5 ثواني؛ لو الـ SSH وقع بيعيده من غير ما يلمس الـ TUN */
    private fun superviseConnection(cfg: TunnelConfig) {
        while (shouldRun) {
            try { Thread.sleep(5000) } catch (_: InterruptedException) { return }
            if (!shouldRun) return
            sampleTraffic()
            val mgr = tunnelManager
            if (mgr == null || !mgr.isConnected()) {
                AppLog.w(TAG, "النفق وقع — ${mgr?.diag() ?: "manager=null"}")
                VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0, reconnects = it.reconnects + 1) }
                setState(VpnStatus.CONNECTING, "جاري إعادة الاتصال...")
                reconnect(cfg)
            }
        }
    }

    /** بيقرا عدّاد البيانات من tun2socks (إجمالي الجلسة) */
    private fun sampleTraffic() {
        try {
            val st = TProxyService.TProxyGetStats() ?: return
            if (st.size >= 4) {
                VpnStateHolder.updateStats { it.copy(txBytes = st[1], rxBytes = st[3]) }
            }
        } catch (_: Throwable) {}
    }

    /** إعادة المحاولة بانتظار متزايد: 2 → 4 → 8 ... لحد 30 ثانية */
    private fun reconnect(cfg: TunnelConfig) {
        var delayMs = 2000L
        var attempt = 0
        while (shouldRun) {
            attempt++
            try {
                tunnelManager?.disconnect()
                tunnelManager = null
                AppLog.i(TAG, "إعادة اتصال — محاولة $attempt")
                val mgr = TunnelManager(protector = serviceProtector, nativeLibDir = applicationInfo.nativeLibraryDir,
                    networkDns = { com.redteam.snitunnel.net.NetDns.servers(this) },
                    workDir = cacheDir.absolutePath)
                mgr.connect(cfg)
                if (!shouldRun) { mgr.disconnect(); return }
                tunnelManager = mgr
                VpnStateHolder.updateStats {
                    it.copy(connectedSinceMs = System.currentTimeMillis(), lastConnectMs = mgr.lastConnectMs)
                }
                setState(VpnStatus.CONNECTED, "متصل عبر ${mgr.activeSni ?: cfg.sniList.first()}")
                AppLog.i(TAG, "✔ رجع الاتصال بعد $attempt محاولة (${mgr.lastConnectMs}ms)")
                return
            } catch (e: Exception) {
                if (!shouldRun) return
                AppLog.w(TAG, "محاولة إعادة الاتصال $attempt فشلت", e)
                recordFailure(e)
                setState(VpnStatus.CONNECTING, "إعادة المحاولة بعد ${delayMs / 1000} ث... (${e.hint() ?: "فشل"})")
                try { Thread.sleep(delayMs) } catch (_: InterruptedException) { return }
                delayMs = (delayMs * 2).coerceAtMost(30000L)
            }
        }
    }

    private fun writeTproxyConfig(socksPort: Int, udpgw: Boolean, mapDns: Boolean): String {
        // udpgw: SOCKS5 UDP ASSOCIATE عادي → UdpgwSocks5Server → badvpn-udpgw على السيرفر
        // غير كده: UDP-in-TCP لـ hev-socks5-server على السيرفر
        val udpMode = if (udpgw) "udp" else "tcp"
        val mapdns = if (!mapDns) "" else """
            mapdns:
              address: $MAPDNS_ADDR
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000"""
        val yaml = ("""
            tunnel:
              mtu: $mtu
            socks5:
              address: 127.0.0.1
              port: $socksPort
              udp: '$udpMode'""" + mapdns + """
            misc:
              task-stack-size: 20480
              log-level: warn
        """).trimIndent()
        val f = File(filesDir, "tproxy.yml")
        f.writeText(yaml)
        return f.absolutePath
    }

    // ---------- تسجيل تغيّرات الشبكة الأصلية (واي فاي/بيانات) لتفسير الانقطاعات ----------
    private fun registerNetworkLogger() {
        if (netCallback != null) return
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()   // الافتراضي بيستبعد شبكات الـ VPN، فبنشوف الشبكات الحقيقية بس
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    AppLog.i("Net", "شبكة متاحة: ${describeNet(cm, network)}")
                }
                override fun onLost(network: Network) {
                    AppLog.w("Net", "شبكة اتفقدت: ${describeNet(cm, network)}")
                }
            }
            cm.registerNetworkCallback(req, cb)
            netCallback = cb
        } catch (e: Exception) {
            AppLog.w("Net", "تعذّر تسجيل مراقب الشبكة", e)
        }
    }

    private fun describeNet(cm: ConnectivityManager, n: Network): String {
        val caps = try { cm.getNetworkCapabilities(n) } catch (_: Exception) { null }
        val type = when {
            caps == null -> "غير معروف"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "بيانات الموبايل"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "أخرى"
        }
        return "$type ($n)"
    }

    private fun unregisterNetworkLogger() {
        val cb = netCallback ?: return
        netCallback = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {}
    }

    @Synchronized
    private fun stopTunnel(keepErrorState: Boolean = false) {
        AppLog.i(TAG, "إيقاف النفق${if (keepErrorState) " (بسبب خطأ)" else ""}")
        shouldRun = false
        val w = worker
        worker = null
        if (w != null && w != Thread.currentThread()) w.interrupt()

        sampleTraffic()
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
        unregisterNetworkLogger()
        VpnStateHolder.updateStats { it.copy(connectedSinceMs = 0) }

        if (!keepErrorState) setState(VpnStatus.DISCONNECTED, "غير متصل")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        AppLog.w(TAG, "النظام سحب صلاحية الـ VPN (onRevoke) — غالباً تطبيق VPN تاني اشتغل")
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
