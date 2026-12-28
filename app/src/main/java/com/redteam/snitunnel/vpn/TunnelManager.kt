package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.describe
import com.redteam.snitunnel.hint
import com.redteam.snitunnel.net.PayloadSshBridge
import com.redteam.snitunnel.net.Protector
import com.redteam.snitunnel.net.SniSSLSocketFactory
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
    /** 2.94: الـ VPN بس بيلتزم بـ «حد السرعة» — مستكشف المسارات والاختبارات وقياس المحرّكات لأ */
    private val speedLimited: Boolean = false,
    /** 2.99.38: تجربة (مستكشف المسارات والاختبارات) — فشلها متوقع، فبيتسجّل «تحذير» مش «خطأ» عشان عدّاد الأخطاء يبقى للأعطال الحقيقية */
    private val trial: Boolean = false
) {
    private fun failLog(msg: String, e: Throwable?) = if (closed) AppLog.i(TAG, "أُلغيت المحاولة") else if (trial) AppLog.w(TAG, "تجربة: $msg", e) else AppLog.e(TAG, msg, e)

    /** تحذير من آخر اتصال — بيتعرض لو الترافيك مامرّش */
    @Volatile var lastWarning: String? = null
        private set

    /** العناوين اللي آخر اتصال ناجح عدّى منها — بتتسجّل في دفتر العناوين */
    @Volatile var lastAddresses: List<String> = emptyList()
        private set

    companion object {
        private const val TAG = "Tunnel"
        /** 2.99.66 (#129): مين ماسك كل منفذ في التطبيق كله — الخدمة ممكن تتعمل من جديد والاتصال القديم لسه بيبدأ */
        private val holders = HashMap<Int, TunnelManager>()

        init {
            com.redteam.snitunnel.net.CryptoInit.ensure()
        }
    }


    /** مهلة كل محاولة SNI مباشر (مصافحة TLS + SSH): 8 ثواني */
    private val sniAttemptTimeoutMs = 8000

    /** مهلة وضع WebSocket: أطول لأن مصافحة Cloudflare + WS + SSH أبطأ: 20 ثانية */
    private val wsAttemptTimeoutMs = 20000

    /** 2.99.66 (#129): [disconnect] اتنادى. اللي لسه بيتفتح بيتقفل على طول، واللي يخلص بعدها بيتقفل برضه */
    @Volatile private var closed = false
    @Volatile private var opening: (() -> Unit)? = null

    /** الجزء ده لسه بيبدأ: [stop] بيقفله من أي خيط */
    private fun open(stop: () -> Unit) { opening = stop; ifClosed() }
    private fun ifClosed() { if (closed) throw InterruptedException("cancelled") }

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: com.redteam.snitunnel.net.SocksFrontend? = null

    /** UDP بيعدّي عبر badvpn-udpgw (hev لازم يشتغل بـ udp: 'udp') */
    @Volatile var udpOverUdpgw: Boolean = false
        private set
    /** DNS بيعدّي جوه udpgw بعلامة DNS ويتحل على السيرفر */
    @Volatile var dnsViaUdpgw: Boolean = false
        private set
    @Volatile private var wsBridge: WsSshBridge? = null
    @Volatile private var plBridge: PayloadSshBridge? = null
    @Volatile private var xray: com.redteam.snitunnel.net.XrayBridge? = null
    /** Hysteria2 — من 2.99 بمحرّك Xray بس (libhysteria.so اتشال) */
    @Volatile private var hysteriaX: com.redteam.snitunnel.net.XrayHyBridge? = null
    @Volatile private var awg: com.redteam.snitunnel.net.AwgBridge? = null
    /** DNSTT: dnstt-client بيفتح منفذ محلي والـ SSH بيعدّي جواه — بطيء، فحص الصحة محتاج مهلة أطول */
    @Volatile private var dnsttBridge: com.redteam.snitunnel.net.DnsttBridge? = null
    val usesDnstt: Boolean get() = dnsttBridge != null
    /** 2.99.75 (#145): Tor عبر Snowflake — SOCKS5 بتاعه TCP بس */
    @Volatile private var tor: com.redteam.snitunnel.net.TorBridge? = null
    val usesTor: Boolean get() = tor != null
    /** 2.99.3: «حد السرعة» شغّال على الاتصال ده؟ ← QUIC (UDP 443) من التطبيقات بيتمنع (Xray وSSH؛ Hysteria2 وAmneziaWG جوه الجسر) */
    private val limitOn: Boolean get() = speedLimited && com.redteam.snitunnel.net.SpeedLimit.isActive()
    /** AmneziaWG: SOCKS5 بتاعه بيدعم UDP، فالـ DNS المخصص بيعدّي جواه */
    val usesAwg: Boolean get() = awg != null
    /** Hysteria2: SOCKS5 بتاعه بيدعم UDP، فالـ DNS المخصص بيعدّي جواه زي Xray */
    val usesHysteria: Boolean get() = hysteriaX != null
    val usesXray: Boolean get() = xray != null
    /** 2.99.57 «أسرع 4 مع بعض»: كذا طريق في محرّك Xray واحد */
    @Volatile private var team: com.redteam.snitunnel.net.TeamBridge? = null
    val usesTeam: Boolean get() = team != null

    /** آخر SNI أو نقطة اتصال نجحت — للعرض في الواجهة */
    @Volatile
    var activeSni: String? = null
        private set

    /** المدة اللي أخدها آخر اتصال ناجح (مصافحة + مصادقة) بالملّي ثانية */
    @Volatile
    var lastConnectMs: Long = 0
        private set

    /** المنفذ ده بقى بتاعنا: أي اتصال تاني كان عليه (شغّال أو لسه بيبدأ) بيتقفل */
    private fun claim() {
        val old = synchronized(holders) { ifClosed(); holders.put(socksPort, this) } ?: return
        if (old === this) return
        AppLog.i(TAG, "يُغلق الاتصال السابق على المنفذ $socksPort")
        old.disconnect()
    }
    private fun leave() = synchronized(holders) { if (holders[socksPort] === this) holders.remove(socksPort) }

    @Throws(Exception::class)
    fun connect(cfg: TunnelConfig) {
        claim()
        try { route(cfg); ifClosed() } catch (e: Exception) {
            opening = null
            if (closed) { shut(); throw e as? InterruptedException ?: InterruptedException("cancelled") }
            leave(); throw e
        }
        opening = null
    }

    private fun route(cfg: TunnelConfig) {
        com.redteam.snitunnel.net.NativeReaper.killOrphans(nativeLibDir)
        if (cfg.team.isNotEmpty()) return connectTeam(cfg)
        when (cfg.transport) {
            TransportMode.DIRECT_SNI, TransportMode.WEBSOCKET_CDN, TransportMode.HTTP_PAYLOAD, TransportMode.DNSTT ->
                require(cfg.hostKeyFingerprint.startsWith("SHA256:")) {
                    "بصمة الخادم (host key) مطلوبة"
                }
            TransportMode.VLESS, TransportMode.TROJAN, TransportMode.SMART,
            TransportMode.XRAY, TransportMode.HYSTERIA, TransportMode.AMNEZIAWG, TransportMode.TOR -> {}
        }

        when (cfg.transport) {
            // 2.99.55 (#111): مفتاح التطبيق الأول، وكلمة المرور احتياطي
            TransportMode.DIRECT_SNI -> com.redteam.snitunnel.net.SshLogin.withFallback { connectDirectSni(cfg, it) }
            TransportMode.WEBSOCKET_CDN -> com.redteam.snitunnel.net.SshLogin.withFallback { connectWebSocketCdn(cfg, it) }
            TransportMode.HTTP_PAYLOAD -> com.redteam.snitunnel.net.SshLogin.withFallback { connectPayload(cfg, it) }
            TransportMode.DNSTT -> com.redteam.snitunnel.net.SshLogin.withFallback { connectDnstt(cfg, it) }
            TransportMode.VLESS, TransportMode.TROJAN -> connectVless(cfg)
            TransportMode.SMART -> connectSmart(cfg)
            TransportMode.XRAY -> connectXray(cfg)
            TransportMode.HYSTERIA -> connectHysteria(cfg)
            TransportMode.AMNEZIAWG -> connectAwg(cfg)
            TransportMode.TOR -> connectTor()
        }
    }

    /** Tor عبر Snowflake: UDP مش مدعوم ← الأسماء بـ mapdns وQUIC بيقع على TCP لوحده */
    private fun connectTor() {
        val t0 = System.nanoTime()
        val bridge = com.redteam.snitunnel.net.TorBridge(socksPort)
        udpOverUdpgw = false
        dnsViaUdpgw = false
        try {
            open { bridge.stop() }
            com.redteam.snitunnel.net.LocalPort.clear(socksPort)
            bridge.start { closed }
            tor = bridge
            activeSni = "Tor Snowflake"
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح Tor Snowflake في ${lastConnectMs}ms")
        } catch (e: Exception) {
            bridge.stop()
            failLog("فشل Tor Snowflake", e)
            throw e
        }
    }

    /**
     * Hysteria2 بمحرّك Xray ([com.redteam.snitunnel.net.XrayHyBridge]): بيفتح SOCKS5 (TCP+UDP) على socksPort.
     * 2.99 (علي: «موافق»): المحرّك الأصلي (libhysteria.so — 9 ميجا) اتشال بعد ما Xray طلع «مثل الأصلي أو أفضل ✓» في
     * قياس المحرّكات على موبايل علي، ونجح في اختبار الاتصال الحقيقي في CI.
     */
    private fun connectHysteria(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val sni = cfg.hySni.ifBlank { "www.youtube.com" }
        val bridge = com.redteam.snitunnel.net.XrayHyBridge(
            nativeLibDir = nativeLibDir, workDir = workDir, socksPort = socksPort,
            server = cfg.hyServer, port = cfg.hyPort, password = cfg.hyPassword,
            sni = sni, pin = cfg.hyPin, obfs = cfg.hyObfs, hop = cfg.hyHop,
            limitDownKbps = if (speedLimited) com.redteam.snitunnel.net.SpeedLimit.appliedDownKbps() else 0,
            limitUpKbps = if (speedLimited) com.redteam.snitunnel.net.SpeedLimit.appliedUpKbps() else 0,
            adBlock = true
        )
        udpOverUdpgw = true
        dnsViaUdpgw = false
        try {
            open { bridge.stop() }
            bridge.start()
            hysteriaX = bridge
            activeSni = "Hysteria2 ($sni)"
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح Hysteria2 خلال ${lastConnectMs}ms")
        } catch (e: Exception) {
            failLog("فشل Hysteria2 — ${bridge.diag()}", e)
            try { bridge.stop() } catch (_: Exception) {}
            throw e
        }
    }

    private fun connectTeam(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val ctx = com.redteam.snitunnel.net.ServerTester.appContext
        val net = ctx?.let { com.redteam.snitunnel.NetworkMemory.current(it).first }.orEmpty()
        fun make(parallel: Boolean) = com.redteam.snitunnel.net.TeamBridge(nativeLibDir, workDir, socksPort, cfg.team, parallel = parallel,
            cell = if (parallel && ctx != null) com.redteam.snitunnel.net.PhoneCell(ctx, com.redteam.snitunnel.net.WifiHunter.cellWays(ctx)) else null,
            // 2.99.68 «السرب» (problems.md #132)
            swarm = parallel && ctx != null && com.redteam.snitunnel.AppSettings(ctx).swarmOn,
            swarmBest = ctx?.let { com.redteam.snitunnel.net.WifiHunter.swarmBest(it, net) } ?: 0, line = ctx?.let { com.redteam.snitunnel.net.WifiHunter.lineMbps(it, net) } ?: 0.0,
            swarmSave = { n -> ctx?.let { com.redteam.snitunnel.net.WifiHunter.swarmBest(it, net, n) } }, spend = { n -> ctx?.let { com.redteam.snitunnel.net.HuntRings.spend(it, net, n) } })
        var b = make(ctx != null && com.redteam.snitunnel.AppSettings(ctx).parallelOn && com.redteam.snitunnel.net.TeamBond.usable())
        udpOverUdpgw = true
        dnsViaUdpgw = false
        try {
            open { b.stop() }
            try { b.start() } catch (e: com.redteam.snitunnel.net.TeamBond.Broken) {   // 2.99.58: البرنامج نفسه مااشتغلش ← زي 2.99.57
                ifClosed()
                AppLog.w(TAG, "التنزيل المتوازي لم يبدأ — يعمل الاتصال من دونه", e)
                com.redteam.snitunnel.net.TeamBond.skip(); b.stop(); b = make(false); open { b.stop() }; b.start()
            }
            team = b
            activeSni = b.label
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح ${b.label} خلال ${lastConnectMs}ms")
        } catch (e: Exception) {
            failLog("فشل الاتصال بأسرع الطرق معاً — ${b.diag()}", e)
            try { b.stop() } catch (_: Exception) {}
            throw e
        }
    }

    /** AmneziaWG: المحرّك بيعمل المصافحة على UDP ويفتح SOCKS5 (TCP+UDP) على socksPort */
    private fun connectAwg(cfg: TunnelConfig) {
        val t0 = System.nanoTime()
        val bridge = com.redteam.snitunnel.net.AwgBridge(
            nativeLibDir = nativeLibDir, workDir = workDir, socksPort = socksPort,
            conf = cfg.awgConf, endpoint = cfg.awgEndpoint,
            // 2.99.3: «حد السرعة» جوه المحرّك (كان مابيتطبّقش على AmneziaWG خالص)
            limitDownKbps = if (speedLimited) com.redteam.snitunnel.net.SpeedLimit.appliedDownKbps() else 0,
            limitUpKbps = if (speedLimited) com.redteam.snitunnel.net.SpeedLimit.appliedUpKbps() else 0
        )
        // UDP بيعدّي في SOCKS5 بتاع المحرّك نفسه (UDP ASSOCIATE) — مفيش udpgw
        udpOverUdpgw = true
        dnsViaUdpgw = false
        try {
            open { bridge.stop() }
            bridge.start()
            awg = bridge
            activeSni = "AmneziaWG (${cfg.awgEndpoint})"
            lastAddresses = emptyList()
            lastConnectMs = (System.nanoTime() - t0) / 1_000_000
            AppLog.i(TAG, "نجح AmneziaWG خلال ${lastConnectMs}ms (مصافحة ${bridge.handshakeMs}ms)")
        } catch (e: Exception) {
            failLog("فشل AmneziaWG — ${bridge.diag()}", e)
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
    private fun connectDirectSni(cfg: TunnelConfig, useKey: Boolean) {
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
                open { client.disconnect() }
                // 1) اتصال TLS/443 بالـ SNI ده ثم مصافحة SSH (خلال 8 ثواني)
                client.connect(cfg.serverIp, cfg.port)
                val tConn = (System.nanoTime() - t0) / 1_000_000

                // 2) protect للسوكيت عشان النفق ما يعملش loop
                sslFactory.lastSocket?.let { protector.protect(it) }

                // 3) مصادقة
                com.redteam.snitunnel.net.SshLogin.auth(client, cfg, useKey)
                val tAuth = (System.nanoTime() - t0) / 1_000_000

                // بعد نجاح الاتصال: نشيل المهلة الصارمة عشان القنوات طويلة العمر
                client.timeout = 0

                // keep-alive
                enableKeepAlive(client)

                // 4) SOCKS5 المحلي
                val server = Socks5Server(client, socksPort, limited = speedLimited)
                com.redteam.snitunnel.net.LocalPort.clear(socksPort)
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
                ifClosed()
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
    private fun connectWebSocketCdn(cfg: TunnelConfig, useKey: Boolean) {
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
            open { runCatching { client.disconnect() }; bridge.stop() }
            client.connect("127.0.0.1", localPort)
            val tConn = (System.nanoTime() - t0) / 1_000_000
            com.redteam.snitunnel.net.SshLogin.auth(client, cfg, useKey)
            val tAuth = (System.nanoTime() - t0) / 1_000_000

            client.timeout = 0
            enableKeepAlive(client)

            val server = Socks5Server(client, socksPort, limited = speedLimited)
            com.redteam.snitunnel.net.LocalPort.clear(socksPort)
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
            failLog("فشل وضع WebSocket بعد ${took}ms — الجسر: $diag", e)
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
    private fun connectPayload(cfg: TunnelConfig, useKey: Boolean) {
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
            open { runCatching { client.disconnect() }; bridge.stop() }
            client.connect("127.0.0.1", localPort)
            val tConn = (System.nanoTime() - t0) / 1_000_000
            com.redteam.snitunnel.net.SshLogin.auth(client, cfg, useKey)
            val tAuth = (System.nanoTime() - t0) / 1_000_000

            client.timeout = 0
            enableKeepAlive(client)

            val server: com.redteam.snitunnel.net.SocksFrontend = if (cfg.udpgwPort > 0) {
                udpOverUdpgw = true
                dnsViaUdpgw = cfg.udpgwDns
                com.redteam.snitunnel.net.UdpgwSocks5Server(client, socksPort, cfg.udpgwPort, cfg.udpgwDns && !cfg.lite, cfg.lite || limitOn, limited = speedLimited)
            } else Socks5Server(client, socksPort, limited = speedLimited)
            com.redteam.snitunnel.net.LocalPort.clear(socksPort)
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
            failLog("فشل وضع Payload بعد ${took}ms — الجسر: $diag", e)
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
            com.redteam.snitunnel.net.UdpgwSocks5Server(client, socksPort, cfg.udpgwPort, cfg.udpgwDns && !cfg.lite, cfg.lite || limitOn, limited = speedLimited)
        } else Socks5Server(client, socksPort, limited = speedLimited)

    /**
     * SSH-DNSTT: dnstt-client بيفتح منفذ محلي، والـ SSH بيعدّي جوه استعلامات DNS.
     * بطيء (عشرات الكيلوبايت/ث) لكنه بيعدّي من شبكات كتير مقفولة — الملاذ الأخير لما كل المنافذ تتقفل إلا 53.
     * 2.99.74: رجع بعد ما اتشال في 2.96.0. بيجرّب resolvers بالترتيب (المستخدم ← Google/Cloudflare ← DNS الشبكة ← DoH)،
     * والدخول بمفتاح التطبيق الأول وكلمة المرور احتياطي (زي باقي طرق SSH، #111).
     */
    private fun connectDnstt(cfg: TunnelConfig, useKey: Boolean) {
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
                open { runCatching { client.disconnect() }; bridge.stop() }
                val localPort = bridge.start()
                // لو الـ resolver ده محجوب، مافيش رد خالص — 12 ثانية كفاية نعرف وننتقل للي بعده
                client.connectTimeout = 12000
                client.timeout = 12000
                client.addHostKeyVerifier(cfg.hostKeyFingerprint)
                client.connect("127.0.0.1", localPort)
                client.timeout = 30000
                com.redteam.snitunnel.net.SshLogin.auth(client, cfg, useKey)
                val tAuth = (System.nanoTime() - t0) / 1_000_000
                client.timeout = 0
                enableKeepAlive(client, intervalSec = 20, maxMissed = 3)

                val server = makeFrontend(client, cfg)
                com.redteam.snitunnel.net.LocalPort.clear(socksPort)
                server.start()
                ssh = client
                socks = server
                dnsttBridge = bridge
                activeSni = "DNSTT $mode $resolver"
                lastAddresses = emptyList()
                lastConnectMs = tAuth
                AppLog.i(TAG, "نجح DNSTT عبر $mode $resolver — مصادقة حتى ${tAuth}ms")
                return
            } catch (e: Exception) {
                AppLog.w(TAG, "DNSTT عبر $mode $resolver فشل — ${bridge.diag()}", e)
                lastErr = e
                try { client.disconnect() } catch (_: Exception) {}
                try { bridge.stop() } catch (_: Exception) {}
                // المفتاح اترفض وحساب النفق مختلف ← withFallback بيعيد الدالة كلها بكلمة المرور (useKey=false)
                if (generateSequence<Throwable>(e) { it.cause }.take(5).any { it is com.redteam.snitunnel.net.SshLogin.KeyRefused }) throw e
                // بيانات غلط (مفتاح/هوست) أو فشل مصادقة — مالهاش لازمة نكمّل باقي الـ resolvers
                if (e is net.schmizz.sshj.userauth.UserAuthException ||
                    e is IllegalArgumentException) break
            }
        }
        throw IOException("DNSTT فشل مع كل الـ resolvers (${tries.size}) — آخر سبب: ${lastErr?.describe() ?: "?"}", lastErr)
    }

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
            cfg.sshFallback?.let { route(it); return }
            throw IOException("No credentials | لا توجد بيانات اتصال لأي بروتوكول. اختر Server Profile في إعداد الخادم.")
        }
        val t0 = System.nanoTime()
        AppLog.i(TAG, "وضع Xray ${cfg.vProto} → ${cfg.vServer}:${cfg.vPort} host=${cfg.vHost} net=${cfg.stream.network} sec=${cfg.stream.security} mux=${cfg.vMux} fragment=${cfg.vFragment}")
        val bridge = com.redteam.snitunnel.net.XrayBridge(
            nativeLibDir, workDir, cfg.vServer, cfg.vPort, cfg.xrayOuts, cfg.backupAddresses,
            cfg.stream, socksPort, cfg.vMux, cfg.lite || limitOn, multi = cfg.multiAddr, fragment = cfg.vFragment, sniMixed = cfg.vSniMixed, fragMode = cfg.vFragMode, ech = cfg.vEch,
            limited = speedLimited
        )
        try {
            open { bridge.stop() }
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
            failLog("فشل Xray — ${bridge.diag()}", e)
            try { bridge.stop() } catch (_: Exception) {}
            ifClosed()
            val fb = cfg.sshFallback
            if (fb != null) {
                AppLog.w(TAG, "Auto: Xray فشل — تجربة SSH الاحتياطي")
                try { route(fb); activeSni = "SSH fallback · ${activeSni ?: ""}"; return }
                catch (e2: Exception) {
                    throw IOException("Xray: ${e.describe()} | SSH fallback: ${e2.describe()}", e2)
                }
            }
            throw IOException("${e.describe()} | Xray[${bridge.diag()}]", e)
        }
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
        team?.let { return it.isAlive() }
        hysteriaX?.let { return it.isAlive() }
        awg?.let { return it.isAlive() }
        xray?.let { return it.isAlive() }
        tor?.let { return it.isAlive() }
        dnsttBridge?.let { if (!it.isAlive()) return false }   // لو الـ dnstt-client مات، النفق ميت حتى لو SSH لسه فاكر نفسه متصل
        val c = ssh ?: return false
        return c.isConnected && c.isAuthenticated
    }

    /** 2.99.58 «التنزيل المتوازي»: الواي فاي راح وبيانات الجوال شايلة اللي مفتوح ([com.redteam.snitunnel.net.TeamBridge.ride]) */
    val parallel: Boolean get() = team?.parallel == true
    fun ride(): Boolean = team?.ride() == true
    val riding: Boolean get() = team?.riding == true
    fun rideEnd() { team?.rideEnd() }
    /** 2.99.59 (#120): الهاتف صحي أو الشبكة رجعت ← الطرق تتجرّب حالاً بدل ما تستنى دورها */
    fun wake() { team?.wake() }

    /** وصف حالة الاتصال للتشخيص (بيتسجّل لما النفق يقع) */
    fun diag(): String {
        team?.let { return "team ${it.diag()}" }
        hysteriaX?.let { return "hysteria ${it.diag()}" }
        awg?.let { return "amneziawg ${it.diag()}" }
        xray?.let { return "vless ${it.diag()}" }
        val c = ssh ?: return "ssh=null"
        val ws = wsBridge?.let { " ws[${it.diag()}]" } ?: ""
        val pl = plBridge?.let { " payload[${it.diag()}]" } ?: ""
        val dn = dnsttBridge?.let { " dnstt[${it.diag()}]" } ?: ""
        return "connected=${c.isConnected} authenticated=${c.isAuthenticated}$ws$pl$dn"
    }

    /** نهائي: [connect] اللي لسه شغّال في خيط تاني بيخلص بـ InterruptedException، ومحرّكه بيتقفل */
    fun disconnect() {
        closed = true
        try { opening?.invoke() } catch (_: Exception) {}
        opening = null
        shut()
        leave()
    }

    private fun shut() {
        try { socks?.stop() } catch (_: Exception) {}
        try { ssh?.disconnect() } catch (_: Exception) {}
        try { wsBridge?.stop() } catch (_: Exception) {}
        try { plBridge?.stop() } catch (_: Exception) {}
        plBridge = null
        try { xray?.stop() } catch (_: Exception) {}
        xray = null
        try { hysteriaX?.stop() } catch (_: Exception) {}
        hysteriaX = null
        try { awg?.stop() } catch (_: Exception) {}
        awg = null
        try { dnsttBridge?.stop() } catch (_: Exception) {}
        dnsttBridge = null
        try { tor?.stop() } catch (_: Exception) {}
        tor = null
        try { team?.stop() } catch (_: Exception) {}
        team = null
        socks = null
        ssh = null
        wsBridge = null
    }
}
