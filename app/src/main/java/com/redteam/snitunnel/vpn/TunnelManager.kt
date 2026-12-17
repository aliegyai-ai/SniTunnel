package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.describe
import com.redteam.snitunnel.hint
import com.redteam.snitunnel.net.PayloadSshBridge
import com.redteam.snitunnel.net.Protector
import com.redteam.snitunnel.net.SniSSLSocketFactory
import com.redteam.snitunnel.net.ShadowsocksBridge
import com.redteam.snitunnel.net.Socks5Server
import com.redteam.snitunnel.net.WsSshBridge
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.IOException
import java.security.Security

/**
 * بيدير اتصال SSH-over-TLS ويشغّل الـ SOCKS proxy المحلي.
 * protector: دالة من الـ VpnService عشان تعمل protect() للسوكيت بتاع النفق.
 *
 * فيه وضعين للنقل (TransportMode):
 * - DIRECT_SNI: الاتصال المباشر بالسيرفر، بتمويه SNI مزيّف.
 * - WEBSOCKET_CDN: النقل بيعدّي جوه WebSocket حقيقي ورا CDN (Cloudflare)،
 *   عن طريق WsSshBridge. التمويه هنا حقيقي (شهادة ودومين حقيقيين)، مش مزيّف.
 *
 * v1.5: كل مرحلة بتتسجّل في AppLog، ومهلة وضع WebSocket بقت 20 ثانية،
 * وأي فشل في وضع WebSocket بيتعرض مع سبب الفشل الحقيقي من الجسر.
 */
class TunnelManager(
    private val protector: Protector,
    private val nativeLibDir: String = "",
    /** سيرفرات DNS بتاعة الشبكة الحالية (لـ DNSTT) — بتتجاب وقت الاتصال */
    private val networkDns: () -> List<String> = { emptyList() },
    /** مجلد قابل للكتابة (config بتاع xray) */
    private val workDir: String = "",
    /** منفذ SOCKS المحلي — 1080 للاتصال، ومنفذ حر لكل اختبار */
    val socksPort: Int = 1080,
    /** 2.94: الـ VPN بس بيلتزم بـ «حد السرعة» — الصيّاد والاختبارات وقياس المحرّكات لأ */
    private val speedLimited: Boolean = false
) {
    /** تحذير من آخر اتصال (مثلاً فحص GooseRelay المسبق فشل) — بيتعرض لو الترافيك مامرّش */
    @Volatile var lastWarning: String? = null
        private set

    /** العناوين اللي آخر اتصال ناجح عدّى منها — بتتسجّل في دفتر العناوين */
    @Volatile var lastAddresses: List<String> = emptyList()
        private set

    companion object {
        private const val TAG = "Tunnel"

        init {
            com.redteam.snitunnel.net.CryptoInit.ensure()
        }
    }


    /** مهلة كل محاولة SNI مباشر (مصافحة TLS + SSH): 8 ثواني */
    private val sniAttemptTimeoutMs = 8000

    /** مهلة وضع WebSocket: أطول لأن مصافحة Cloudflare + WS + SSH أبطأ: 20 ثانية */
    private val wsAttemptTimeoutMs = 20000

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: com.redteam.snitunnel.net.SocksFrontend? = null

    /** UDP بيعدّي عبر badvpn-udpgw (hev لازم يشتغل بـ udp: 'udp') */
    @Volatile var udpOverUdpgw: Boolean = false
        private set
    /** DNS بيعدّي جوه udpgw بعلامة DNS ويتحل على السيرفر */
    @Volatile var dnsViaUdpgw: Boolean = false
        private set
    @Volatile private var wsBridge: WsSshBridge? = null
    @Volatile private var ssBridge: ShadowsocksBridge? = null
    @Volatile private var plBridge: PayloadSshBridge? = null
    @Volatile private var dnsttBridge: com.redteam.snitunnel.net.DnsttBridge? = null
    @Volatile private var xray: com.redteam.snitunnel.net.XrayBridge? = null
    @Volatile private var goose: com.redteam.snitunnel.net.GooseBridge? = null
    @Volatile private var hysteria: com.redteam.snitunnel.net.HysteriaBridge? = null
    @Volatile private var awg: com.redteam.snitunnel.net.AwgBridge? = null
    /** AmneziaWG: SOCKS5 بتاعه بيدعم UDP، فالـ DNS المخصص بيعدّي جواه */
    val usesAwg: Boolean get() = awg != null
    /** Hysteria2: SOCKS5 بتاعه بيدعم UDP، فالـ DNS المخصص بيعدّي جواه زي Xray */
    val usesHysteria: Boolean get() = hysteria != null
    val usesXray: Boolean get() = xray != null
    /** GooseRelay: كل طلب بيلف على Google → Apps Script → السيرفر، فالفحوصات محتاجة مهلة أطول */
    val usesGoose: Boolean get() = goose != null
    /** DNSTT بطيء بطبيعته — فحص الصحة محتاج مهلة أطول */
    val usesDnstt: Boolean get() = dnsttBridge != null

    /** آخر SNI أو نقطة اتصال نجحت — للعرض في الواجهة */
    @Volatile
    var activeSni: String? = null
        private set

    /** المدة اللي أخدها آخر اتصال ناجح (مصافحة + مصادقة) بالملّي ثانية */
    @Volatile
    var lastConnectMs: Long = 0
        private set

    @Throws(Exception::class)
    fun connect(cfg: TunnelConfig) {
        com.redteam.snitunnel.net.NativeReaper.killOrphans(nativeLibDir)
        when (cfg.transport) {
            TransportMode.DIRECT_SNI, TransportMode.WEBSOCKET_CDN, TransportMode.HTTP_PAYLOAD, TransportMode.DNSTT ->
                require(cfg.hostKeyFingerprint.startsWith("SHA256:")) {
                    "بصمة الخادم (host key) مطلوبة"
                }
            TransportMode.SHADOWSOCKS, TransportMode.VLESS, TransportMode.TROJAN, TransportMode.SMART,
            TransportMode.XRAY, TransportMode.GOOSE, TransportMode.HYSTERIA, TransportMode.AMNEZIAWG -> {}
        }

        when (cfg.transport) {
            TransportMode.DIRECT_SNI -> connectDirectSni(cfg)
            TransportMode.WEBSOCKET_CDN -> connectWebSocketCdn(cfg)
            TransportMode.HTTP_PAYLOAD -> connectPayload(cfg)
            TransportMode.DNSTT -> connectDnstt(cfg)
            TransportMode.SHADOWSOCKS -> connectShadowsocks(cfg)
            TransportMode.VLESS, TransportMode.TROJAN -> connectVless(cfg)
            TransportMode.SMART -> connectSmart(cfg)
            TransportMode.XRAY -> connectXray(cfg)
            TransportMode.GOOSE -> connectGoose(cfg)
            TransportMode.HYSTERIA -> connectHysteria(cfg)
            TransportMode.AMNEZIAWG -> connectAwg(cfg)
        }
    }

    /**
     * Shadowsocks + تمويه TLS (v2ray-plugin، SNI قابل للتغيير):
     * بنشغّل sslocal (+ v2ray-plugin كعملية فرعية منه) كمحرّك حقيقي، وبيفتح
     * SOCKS5 محلي على نفس منفذ التطبيق — من غير SSH خالص في الوضع ده.
     */
    /**
     * GooseRelay: goose-client بيفتح SOCKS5 على socksPort بنفسه (زي sslocal)،
     * وبيبعت كل حاجة HTTPS لـ Google → Apps Script → goose-server على السيرفر.
     * TCP بس (مفيش UDP) — الـ DNS بيتحل عن طريق mapdns بالاسم جوه النفق.
     */
    private fun connectGoose(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val bridge = com.redteam.snitunnel.net.GooseBridge(
            nativeLibDir = nativeLibDir, workDir = workDir, socksPort = socksPort,
            scriptIds = cfg.gooseScriptIds, tunnelKey = cfg.gooseKey,
            googleHost = cfg.gooseGoogleHost.ifBlank { com.redteam.snitunnel.net.GooseBridge.DEFAULT_GOOGLE_HOST },
            sni = cfg.gooseSni.ifBlank { com.redteam.snitunnel.net.GooseBridge.DEFAULT_SNI }
        )
        // GooseRelay بيحمل TCP بس: DNS بيتحل بالاسم عن طريق mapdns، ومفيش udpgw
        udpOverUdpgw = false
        dnsViaUdpgw = false
        try {
            bridge.start()
            goose = bridge
            activeSni = "GooseRelay (Google ${cfg.gooseGoogleHost.ifBlank { com.redteam.snitunnel.net.GooseBridge.DEFAULT_GOOGLE_HOST }})"
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            lastWarning = bridge.preflight
            bridge.preflight?.let { AppLog.w(TAG, "GooseRelay: $it") }
            AppLog.i(TAG, "نجح GooseRelay خلال ${lastConnectMs}ms")
        } catch (e: Exception) {
            AppLog.e(TAG, "فشل GooseRelay — ${bridge.diag()}", e)
            try { bridge.stop() } catch (_: Exception) {}
            throw e
        }
    }

    /** Hysteria2: العميل بيتصل بالسيرفر على QUIC/UDP ويفتح SOCKS5 (TCP+UDP) على socksPort */
    private fun connectHysteria(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val bridge = com.redteam.snitunnel.net.HysteriaBridge(
            nativeLibDir = nativeLibDir, workDir = workDir, socksPort = socksPort,
            server = cfg.hyServer, port = cfg.hyPort, password = cfg.hyPassword,
            sni = cfg.hySni.ifBlank { "www.youtube.com" }, pin = cfg.hyPin, obfs = cfg.hyObfs, hop = cfg.hyHop,
            // 2.94: «حد السرعة» — Hysteria2 بيطبّقه بنفسه (bandwidth) من أول الاتصال
            limitDownKbps = if (speedLimited) com.redteam.snitunnel.net.SpeedLimit.appliedDownKbps() else 0,
            limitUpKbps = if (speedLimited) com.redteam.snitunnel.net.SpeedLimit.appliedUpKbps() else 0
        )
        // UDP بيعدّي في SOCKS5 بتاع hysteria نفسه (UDP ASSOCIATE) — مفيش udpgw
        udpOverUdpgw = true
        dnsViaUdpgw = false
        try {
            bridge.start()
            hysteria = bridge
            activeSni = "Hysteria2 (${cfg.hySni.ifBlank { "www.youtube.com" }})"
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح Hysteria2 خلال ${lastConnectMs}ms")
        } catch (e: Exception) {
            AppLog.e(TAG, "فشل Hysteria2 — ${bridge.diag()}", e)
            try { bridge.stop() } catch (_: Exception) {}
            throw e
        }
    }

    /** AmneziaWG: المحرّك بيعمل المصافحة على UDP ويفتح SOCKS5 (TCP+UDP) على socksPort */
    private fun connectAwg(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val bridge = com.redteam.snitunnel.net.AwgBridge(
            nativeLibDir = nativeLibDir, workDir = workDir, socksPort = socksPort,
            conf = cfg.awgConf, endpoint = cfg.awgEndpoint
        )
        // UDP بيعدّي في SOCKS5 بتاع المحرّك نفسه (UDP ASSOCIATE) — مفيش udpgw
        udpOverUdpgw = true
        dnsViaUdpgw = false
        try {
            bridge.start()
            awg = bridge
            activeSni = "AmneziaWG (${cfg.awgEndpoint})"
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح AmneziaWG خلال ${lastConnectMs}ms (مصافحة ${bridge.handshakeMs}ms)")
        } catch (e: Exception) {
            AppLog.e(TAG, "فشل AmneziaWG — ${bridge.diag()}", e)
            try { bridge.stop() } catch (_: Exception) {}
            throw e
        }
    }

    private fun connectShadowsocks(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        AppLog.i(TAG, "وضع Shadowsocks → ${cfg.ssServer}:${cfg.ssPort} (SNI=${cfg.ssSni})")
        val bridge = ShadowsocksBridge(
            nativeLibDir = nativeLibDir,
            localPort = socksPort,
            serverIp = cfg.ssServer,
            serverPort = cfg.ssPort,
            password = cfg.ssPassword,
            method = cfg.ssMethod,
            sni = cfg.ssSni,
            certRaw = cfg.ssCertRaw
        )
        try {
            bridge.start()
            ssBridge = bridge
            activeSni = cfg.ssSni
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح Shadowsocks خلال ${lastConnectMs}ms")
        } catch (e: Exception) {
            val took = (System.nanoTime() - t0) / 1_000_000
            AppLog.e(TAG, "فشل وضع Shadowsocks بعد ${took}ms", e)
            try { bridge.stop() } catch (_: Exception) {}
            throw e
        }
    }

    /**
     * Auto-SNI Failover:
     * بنلفّ على كل SNI في cfg.sniList بالترتيب. كل محاولة ليها مهلة 8 ثواني.
     * لو المصافحة أو الاتصال فشل/اتقطع، بنسجّل السبب وننتقل للـ SNI اللي بعده.
     * لو كل الـ SNIs فشلت، بنرمي استثناء فيه عدد المحاولات وآخر سبب.
     */
    private fun connectDirectSni(cfg: TunnelConfig) {
        val snis = cfg.sniList
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("www.microsoft.com") }

        var lastError: Exception? = null

        for ((idx, sni) in snis.withIndex()) {
            val sslFactory = SniSSLSocketFactory(spoofedSni = sni, trustAll = true)

            val client = newSshClient()
            client.connectTimeout = sniAttemptTimeoutMs          // مهلة اتصال السوكيت
            client.timeout = sniAttemptTimeoutMs                 // مهلة المصافحة/المصادقة
            client.socketFactory = sslFactory

            // التحقق من هوية السيرفر الحقيقي — أي سيرفر/وسيط تاني هيترفض
            client.addHostKeyVerifier(cfg.hostKeyFingerprint)

            val t0 = System.nanoTime()
            AppLog.i(TAG, "محاولة SNI ${idx + 1}/${snis.size}: $sni → ${cfg.serverIp}:${cfg.port}")
            try {
                // 1) اتصال TLS/443 بالـ SNI ده ثم مصافحة SSH (خلال 8 ثواني)
                client.connect(cfg.serverIp, cfg.port)
                val tConn = (System.nanoTime() - t0) / 1_000_000

                // 2) protect للسوكيت عشان النفق ما يعملش loop
                sslFactory.lastSocket?.let { protector.protect(it) }

                // 3) مصادقة
                client.authPassword(cfg.username, cfg.password)
                val tAuth = (System.nanoTime() - t0) / 1_000_000

                // بعد نجاح الاتصال: نشيل المهلة الصارمة عشان القنوات طويلة العمر
                client.timeout = 0

                // keep-alive
                enableKeepAlive(client)

                // 4) SOCKS5 المحلي
                val server = Socks5Server(client, socksPort, limited = speedLimited)
                server.start()

                ssh = client
                socks = server
                activeSni = sni
                lastConnectMs = tAuth
                AppLog.i(TAG, "نجح SNI $sni — TLS+SSH ${tConn}ms، مصادقة حتى ${tAuth}ms")
                return  // نجح — بنوقف اللفّة
            } catch (e: Exception) {
                val took = (System.nanoTime() - t0) / 1_000_000
                AppLog.w(TAG, "فشل SNI $sni بعد ${took}ms", e)
                lastError = e
                try { client.disconnect() } catch (_: Exception) {}
            }
        }

        // كل الـ SNIs فشلت
        throw IOException(
            "فشلت كل الـ SNIs (${snis.size}) — آخر سبب: ${lastError?.describe() ?: "?"}",
            lastError
        )
    }

    /**
     * نقل WebSocket ورا CDN:
     * 1) WsSshBridge بيفتح WebSocket حقيقي (TLS + شهادة حقيقية) على cfg.wsUrl،
     *    ويفتح منفذ محلي SSHJ هيتصل بيه كأي اتصال TCP عادي.
     * 2) SSHJ بيتصل بالمنفذ المحلي ده، ونفس تثبيت بصمة الـ host key بيحصل زي العادي.
     * 3) لو فشل، الاستثناء بيحمل سبب فشل الجسر الحقيقي (HTTP 525 مثلاً) مش بس "Read timed out".
     */
    private fun connectWebSocketCdn(cfg: TunnelConfig) {
        require(cfg.wsUrl.startsWith("wss://")) {
            "يجب أن يبدأ رابط WebSocket بـ wss://"
        }

        val t0 = System.nanoTime()
        AppLog.i(TAG, "وضع WebSocket → ${cfg.wsUrl} (مهلة ${wsAttemptTimeoutMs / 1000}s)")

        val bridge = WsSshBridge(
            wsUrl = cfg.wsUrl,
            protector = protector,
            ipOverride = cfg.wsIpOverride,
            customDns = cfg.wsCustomDns,
            fragmentTls = cfg.wsFragmentTls
        )
        val localPort = bridge.start()

        val client = newSshClient()
        client.connectTimeout = wsAttemptTimeoutMs
        client.timeout = wsAttemptTimeoutMs
        // ملحوظة: من غير socketFactory مخصص — اتصال TCP عادي بـ 127.0.0.1،
        // لأن التمويه (TLS الحقيقي) بيحصل جوه WsSshBridge نفسه.

        client.addHostKeyVerifier(cfg.hostKeyFingerprint)

        try {
            client.connect("127.0.0.1", localPort)
            val tConn = (System.nanoTime() - t0) / 1_000_000
            client.authPassword(cfg.username, cfg.password)
            val tAuth = (System.nanoTime() - t0) / 1_000_000

            client.timeout = 0
            enableKeepAlive(client)

            val server = Socks5Server(client, socksPort, limited = speedLimited)
            server.start()

            ssh = client
            socks = server
            wsBridge = bridge
            activeSni = cfg.wsUrl
            lastConnectMs = tAuth
            AppLog.i(TAG, "نجح WebSocket — مصافحة SSH ${tConn}ms، مصادقة حتى ${tAuth}ms")
        } catch (e: Exception) {
            val took = (System.nanoTime() - t0) / 1_000_000
            val diag = bridge.diag()
            AppLog.e(TAG, "فشل وضع WebSocket بعد ${took}ms — الجسر: $diag", e)
            try { client.disconnect() } catch (_: Exception) {}
            try { bridge.stop() } catch (_: Exception) {}
            throw IOException("${e.describe()} | WS[$diag]", e)
        }
    }

    /**
     * SSH + Payload (زي NPV / HTTP Custom):
     * PayloadSshBridge بيتصل بالسيرفر (TCP أو TLS بالـ SNI)، يبعت الـ payload،
     * يستنى 101/200، وبعدين SSHJ بيتصل بالجسر المحلي كاتصال TCP عادي.
     */
    private fun connectPayload(cfg: TunnelConfig) {
        require(cfg.plHost.isNotBlank()) { "الهوست مطلوب" }
        if (cfg.plUsePayload) require(cfg.plPayload.isNotBlank()) { "الـ Payload مطلوب" }

        val t0 = System.nanoTime()
        AppLog.i(TAG, "وضع SSH → ${cfg.plHost}:${cfg.plPort} proxy=${cfg.plUseProxy} payload=${cfg.plUsePayload} tls=${cfg.plTls} udpgw=${cfg.udpgwPort}")

        // عناوين احتياطية للـ Proxy: نجرّب الكل بالتوازي وناخد الأسرع
        var proxy = cfg.plProxy
        if (cfg.plUseProxy && cfg.backupAddresses.isNotEmpty()) {
            val defPort = cfg.plProxy.substringAfterLast(':', "").toIntOrNull() ?: cfg.plPort
            val entries = (listOf(cfg.plProxy) + cfg.backupAddresses).filter { it.isNotBlank() }
            val pick = com.redteam.snitunnel.net.AddressPool.fastest(entries, defPort, 6000,
                    com.redteam.snitunnel.net.AddressPool.wsProbe(cfg.plHost, "/", false, ""))
                ?: com.redteam.snitunnel.net.AddressPool.fastest(entries, defPort)
                ?: throw IOException("No proxy or backup address is reachable | لا يمكن الوصول إلى أي عنوان من الوسيط أو العناوين الاحتياطية. استخدم Scan Addresses.")
            AppLog.i(TAG, "Proxy المختار: $pick")
            proxy = pick
        }
        val bridge = PayloadSshBridge(
            host = cfg.plHost,
            port = cfg.plPort,
            proxy = proxy,
            useProxy = cfg.plUseProxy,
            usePayload = cfg.plUsePayload,
            useTls = cfg.plTls,
            sni = cfg.plSni,
            tlsVersion = cfg.plTlsVersion,
            payload = cfg.plPayload,
            proxyUser = cfg.plProxyUser,
            proxyPass = cfg.plProxyPass,
            protector = protector
        )
        val localPort = bridge.start()

        val client = newSshClient()
        client.connectTimeout = wsAttemptTimeoutMs
        client.timeout = wsAttemptTimeoutMs
        client.addHostKeyVerifier(cfg.hostKeyFingerprint)

        try {
            client.connect("127.0.0.1", localPort)
            val tConn = (System.nanoTime() - t0) / 1_000_000
            client.authPassword(cfg.username, cfg.password)
            val tAuth = (System.nanoTime() - t0) / 1_000_000

            client.timeout = 0
            enableKeepAlive(client)

            val server: com.redteam.snitunnel.net.SocksFrontend = if (cfg.udpgwPort > 0) {
                udpOverUdpgw = true
                dnsViaUdpgw = cfg.udpgwDns
                com.redteam.snitunnel.net.UdpgwSocks5Server(client, socksPort, cfg.udpgwPort, cfg.udpgwDns && !cfg.lite, cfg.lite, limited = speedLimited)
            } else Socks5Server(client, socksPort, limited = speedLimited)
            server.start()

            ssh = client
            socks = server
            plBridge = bridge
            activeSni = "${cfg.plHost}:${cfg.plPort}"
            lastAddresses = listOf(if (cfg.plUseProxy && proxy.isNotBlank()) proxy.substringBeforeLast(':') else cfg.plHost)
            lastConnectMs = tAuth
            AppLog.i(TAG, "نجح Payload — مصافحة SSH ${tConn}ms، مصادقة حتى ${tAuth}ms")
        } catch (e: Exception) {
            val took = (System.nanoTime() - t0) / 1_000_000
            val diag = bridge.diag()
            AppLog.e(TAG, "فشل وضع Payload بعد ${took}ms — الجسر: $diag", e)
            try { client.disconnect() } catch (_: Exception) {}
            try { bridge.stop() } catch (_: Exception) {}
            throw IOException("${e.describe()} | Payload[$diag]", e)
        }
    }

    /** SOCKS المحلي: udpgw لو المنفذ متحدد، وإلا الطريقة القديمة (hev-socks5-server على السيرفر) */
    private fun makeFrontend(client: SSHClient, cfg: TunnelConfig): com.redteam.snitunnel.net.SocksFrontend =
        if (cfg.udpgwPort > 0) {
            udpOverUdpgw = true
            dnsViaUdpgw = cfg.udpgwDns
            com.redteam.snitunnel.net.UdpgwSocks5Server(client, socksPort, cfg.udpgwPort, cfg.udpgwDns && !cfg.lite, cfg.lite, limited = speedLimited)
        } else Socks5Server(client, socksPort, limited = speedLimited)

    /**
     * SSH-DNSTT: dnstt-client بيفتح منفذ محلي، والـ SSH بيعدّي جوه استعلامات DNS.
     * بطيء (عشرات الكيلوبايت/ث) لكنه بيعدّي من شبكات كتير مقفولة.
     */
    /**
     * VLESS + WebSocket عبر Xray: xray نفسه بيفتح SOCKS5 (TCP+UDP) على socksPort،
     * فمفيش SSH ولا udpgw — hev بيكلّمه بـ UDP ASSOCIATE عادي.
     */
    /** الأنواع القديمة (VLESS/TROJAN/SMART مباشرة) — بتتحول لـ XRAY */
    private fun connectVless(cfg: TunnelConfig) = connectXray(cfg)
    private fun connectSmart(cfg: TunnelConfig) = connectXray(cfg)

    /**
     * Xray: مخرج واحد أو أكتر (Auto). في Auto بيقيس Xray كل المخارج ويستخدم الأسرع،
     * ولو واحد وقع بيتنقل للتاني من غير قطع. لو كله فشل ومعانا SSH احتياطي نستخدمه.
     */
    private fun connectXray(cfg: TunnelConfig) {
        if (cfg.xrayOuts.isEmpty()) {
            cfg.sshFallback?.let { connect(it); return }
            throw IOException("No credentials | لا توجد بيانات اتصال لأي بروتوكول. اختر Server Profile في إعداد الخادم.")
        }
        val t0 = System.nanoTime()
        AppLog.i(TAG, "وضع Xray ${cfg.vProto} → ${cfg.vServer}:${cfg.vPort} host=${cfg.vHost} net=${cfg.stream.network} sec=${cfg.stream.security} mux=${cfg.vMux} fragment=${cfg.vFragment}")
        val bridge = com.redteam.snitunnel.net.XrayBridge(
            nativeLibDir, workDir, cfg.vServer, cfg.vPort, cfg.xrayOuts, cfg.backupAddresses,
            cfg.stream, socksPort, cfg.vMux, cfg.lite, multi = cfg.multiAddr, fragment = cfg.vFragment, sniMixed = cfg.vSniMixed,
            limited = speedLimited
        )
        try {
            bridge.start()
            val ms = bridge.verify()
            xray = bridge
            udpOverUdpgw = true
            dnsViaUdpgw = false
            activeSni = "${cfg.vProto.uppercase()} (${bridge.connectedIp})"
            // العنوان الأساسي بس — هو اللي الاتصال عدّى منه فعلاً (الاحتياطي مايتحسبش نجاح)
            lastAddresses = bridge.connectedIp?.split('+')?.firstOrNull { it.isNotBlank() }?.let { listOf(it) }.orEmpty()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح Xray — أول طلب عبر النفق خد ${ms}ms")
        } catch (e: Exception) {
            AppLog.e(TAG, "فشل Xray — ${bridge.diag()}", e)
            try { bridge.stop() } catch (_: Exception) {}
            val fb = cfg.sshFallback
            if (fb != null) {
                AppLog.w(TAG, "Auto: Xray فشل — تجربة SSH الاحتياطي")
                try { connect(fb); activeSni = "SSH fallback · ${activeSni ?: ""}"; return }
                catch (e2: Exception) {
                    throw IOException("Xray: ${e.describe()} | SSH fallback: ${e2.describe()}", e2)
                }
            }
            throw IOException("${e.describe()} | Xray[${bridge.diag()}]", e)
        }
    }

    private fun connectDnstt(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val tries = com.redteam.snitunnel.net.DnsttBridge.candidates(cfg.dnsttMode, cfg.dnsttResolver, networkDns(), cfg.dnsttScanned)
        require(tries.isNotEmpty()) { "No resolver available | لا يوجد Resolver متاح. أدخل واحداً في الحقل." }
        AppLog.i(TAG, "وضع DNSTT ns=${cfg.dnsttNameserver} — سأجرّب ${tries.size} resolver: " +
            tries.joinToString { "${it.first} ${it.second}" })

        var lastErr: Exception? = null
        for ((i, t) in tries.withIndex()) {
            val (mode, resolver) = t
            AppLog.i(TAG, "محاولة ${i + 1}/${tries.size}: $mode $resolver")
            val bridge = com.redteam.snitunnel.net.DnsttBridge(
                nativeLibDir, mode, resolver, cfg.dnsttNameserver, cfg.dnsttPubkey
            )
            val client = newSshClient()
            try {
                val localPort = bridge.start()
                // لو الـ resolver ده محجوب، مافيش رد خالص — 12 ثانية كفاية نعرف وننتقل للي بعده
                client.connectTimeout = 12000
                client.timeout = 12000
                client.addHostKeyVerifier(cfg.hostKeyFingerprint)
                client.connect("127.0.0.1", localPort)
                client.timeout = 30000
                client.authPassword(cfg.username, cfg.password)
                val tAuth = (System.nanoTime() - t0) / 1_000_000
                client.timeout = 0
                enableKeepAlive(client, intervalSec = 20, maxMissed = 3)

                val server = makeFrontend(client, cfg)
                server.start()
                ssh = client
                socks = server
                dnsttBridge = bridge
                activeSni = "DNSTT $mode $resolver"
                lastConnectMs = tAuth
                AppLog.i(TAG, "نجح DNSTT عبر $mode $resolver — مصادقة حتى ${tAuth}ms")
                return
            } catch (e: Exception) {
                AppLog.w(TAG, "DNSTT عبر $mode $resolver فشل — ${bridge.diag()}", e)
                lastErr = e
                try { client.disconnect() } catch (_: Exception) {}
                try { bridge.stop() } catch (_: Exception) {}
                // لو المشكلة في البيانات نفسها (باسورد/مفتاح) مالهاش لازمة نكمّل
                if (e is net.schmizz.sshj.userauth.UserAuthException ||
                    e is IllegalArgumentException) break
            }
        }
        throw IOException("DNSTT فشل مع كل الـ resolvers (${tries.size}) — آخر سبب: ${lastErr?.describe() ?: "?"}", lastErr)
    }

    /**
     * SSHClient بـ keep-alive حقيقي: لو السيرفر ماردّش على [maxMissed] نبضات ورا بعض،
     * الاتصال بيتقفل، والمراقب في الـ Service بيلاحظ ويعيد الاتصال لوحده
     * (من قبل النفق كان بيفضل "متصل" وهو ميت).
     */
    private fun newSshClient(): SSHClient {
        val conf = DefaultConfig()
        conf.keepAliveProvider = net.schmizz.keepalive.KeepAliveProvider.KEEP_ALIVE
        return SSHClient(conf)
    }

    private fun enableKeepAlive(client: SSHClient, intervalSec: Int = 15, maxMissed: Int = 2) {
        val ka = client.connection.keepAlive
        ka.keepAliveInterval = intervalSec
        (ka as? net.schmizz.keepalive.KeepAliveRunner)?.maxAliveCount = maxMissed
    }

    /** 2.93: وسيط Xray بيفشل في كل اتصال من قد إيه (0 = شغّال أو مش Xray) */
    fun relayStuckMs(): Long = xray?.relayStuckMs() ?: 0L

    fun isConnected(): Boolean {
        goose?.let { return it.isAlive() }
        hysteria?.let { return it.isAlive() }
        awg?.let { return it.isAlive() }
        xray?.let { return it.isAlive() }
        ssBridge?.let { return it.isAlive() }
        val c = ssh ?: return false
        return c.isConnected && c.isAuthenticated
    }

    /** وصف حالة الاتصال للتشخيص (بيتسجّل لما النفق يقع) */
    fun diag(): String {
        goose?.let { return "goose ${it.diag()}" }
        hysteria?.let { return "hysteria ${it.diag()}" }
        awg?.let { return "amneziawg ${it.diag()}" }
        xray?.let { return "vless ${it.diag()}" }
        ssBridge?.let { return "shadowsocks alive=${it.isAlive()} lastError=${it.lastError}" }
        val c = ssh ?: return "ssh=null"
        val ws = wsBridge?.let { " ws[${it.diag()}]" } ?: ""
        val pl = plBridge?.let { " payload[${it.diag()}]" } ?: ""
        return "connected=${c.isConnected} authenticated=${c.isAuthenticated}$ws$pl"
    }

    fun disconnect() {
        try { socks?.stop() } catch (_: Exception) {}
        try { ssh?.disconnect() } catch (_: Exception) {}
        try { wsBridge?.stop() } catch (_: Exception) {}
        try { ssBridge?.stop() } catch (_: Exception) {}
        try { plBridge?.stop() } catch (_: Exception) {}
        plBridge = null
        try { dnsttBridge?.stop() } catch (_: Exception) {}
        dnsttBridge = null
        try { xray?.stop() } catch (_: Exception) {}
        xray = null
        try { goose?.stop() } catch (_: Exception) {}
        try { hysteria?.stop() } catch (_: Exception) {}
        hysteria = null
        try { awg?.stop() } catch (_: Exception) {}
        awg = null
        goose = null
        socks = null
        ssh = null
        wsBridge = null
        ssBridge = null
    }
}
