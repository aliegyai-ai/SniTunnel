package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.describe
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
    private val nativeLibDir: String = ""
) {
    companion object {
        private const val TAG = "Tunnel"

        init {
            com.redteam.snitunnel.net.CryptoInit.ensure()
        }
    }

    val socksPort = 1080

    /** مهلة كل محاولة SNI مباشر (مصافحة TLS + SSH): 8 ثواني */
    private val sniAttemptTimeoutMs = 8000

    /** مهلة وضع WebSocket: أطول لأن مصافحة Cloudflare + WS + SSH أبطأ: 20 ثانية */
    private val wsAttemptTimeoutMs = 20000

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: Socks5Server? = null
    @Volatile private var wsBridge: WsSshBridge? = null
    @Volatile private var ssBridge: ShadowsocksBridge? = null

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
        when (cfg.transport) {
            TransportMode.DIRECT_SNI, TransportMode.WEBSOCKET_CDN ->
                require(cfg.hostKeyFingerprint.startsWith("SHA256:")) {
                    "بصمة السيرفر (host key) مطلوبة"
                }
            TransportMode.SHADOWSOCKS -> {}
        }

                when (cfg.transport) {
            TransportMode.DIRECT_SNI -> connectDirectSni(cfg)
            TransportMode.WEBSOCKET_CDN -> connectWebSocketCdn(cfg)
            TransportMode.HTTP_PAYLOAD -> connectHttpPayload(cfg) // السطر الجديد اللي هتضيفه
        }
        }
    }

    /**
     * Shadowsocks + تمويه TLS (v2ray-plugin، SNI قابل للتغيير):
     * بنشغّل sslocal (+ v2ray-plugin كعملية فرعية منه) كمحرّك حقيقي، وبيفتح
     * SOCKS5 محلي على نفس بورت التطبيق — من غير SSH خالص في الوضع ده.
     */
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

            val client = SSHClient(DefaultConfig())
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
                client.connection.keepAlive.keepAliveInterval = 30

                // 4) SOCKS5 المحلي
                val server = Socks5Server(client, socksPort)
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
     *    ويفتح بورت محلي SSHJ هيتصل بيه كأي اتصال TCP عادي.
     * 2) SSHJ بيتصل بالبورت المحلي ده، ونفس تثبيت بصمة الـ host key بيحصل زي العادي.
     * 3) لو فشل، الاستثناء بيحمل سبب فشل الجسر الحقيقي (HTTP 525 مثلاً) مش بس "Read timed out".
     */
    private fun connectWebSocketCdn(cfg: TunnelConfig) {
        require(cfg.wsUrl.startsWith("wss://")) {
            "رابط WebSocket لازم يبدأ بـ wss://"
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

        val client = SSHClient(DefaultConfig())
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
            client.connection.keepAlive.keepAliveInterval = 30

            val server = Socks5Server(client, socksPort)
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

    fun isConnected(): Boolean {
        ssBridge?.let { return it.isAlive() }
        val c = ssh ?: return false
        return c.isConnected && c.isAuthenticated
    }

    /** وصف حالة الاتصال للتشخيص (بيتسجّل لما النفق يقع) */
    fun diag(): String {
        ssBridge?.let { return "shadowsocks alive=${it.isAlive()} lastError=${it.lastError}" }
        val c = ssh ?: return "ssh=null"
        val ws = wsBridge?.let { " ws[${it.diag()}]" } ?: ""
        return "connected=${c.isConnected} authenticated=${c.isAuthenticated}$ws"
    }

    fun disconnect() {
        try { socks?.stop() } catch (_: Exception) {}
        try { ssh?.disconnect() } catch (_: Exception) {}
        try { wsBridge?.stop() } catch (_: Exception) {}
        try { ssBridge?.stop() } catch (_: Exception) {}
        socks = null
        ssh = null
        wsBridge = null
        ssBridge = null
    }

        private fun connectHttpPayload(cfg: TunnelConfig) {
        try {
            // 1. فتح سوكيت عادي على بورت 80
            val rawSocket = java.net.Socket()
            rawSocket.connect(java.net.InetSocketAddress(cfg.serverIp, cfg.customPort), 15000)
            rawSocket.soTimeout = 15000

            // 2. تجهيز البايلود
            val payloadStr = cfg.httpPayload
                .replace("[host_port]", "${cfg.serverIp}:${cfg.customPort}")
                .replace("[custom_host]", cfg.customHost)
                .replace("[crlf]", "\r\n")

            // 3. إرسال البايلود
            val out = rawSocket.getOutputStream()
            out.write(payloadStr.toByteArray())
            out.flush()

            // 4. قراءة الرد (لازم يكون 200 OK)
            val reader = rawSocket.getInputStream().bufferedReader()
            val responseLine = reader.readLine()
            if (responseLine == null || !responseLine.contains("200")) {
                throw Exception("HTTP Proxy Error: $responseLine")
            }
            // قراءة باقي الهيدرز لحد ما نوصل لسطر فاضي
            while (true) {
                val line = reader.readLine()
                if (line == null || line.isEmpty()) break
            }

            // 5. تغليف السوكيت بـ TLS باستخدام الـ SNI المزيف
            val sslFactory = SniSSLSocketFactory(spoofedSni = cfg.customSni, trustAll = true)
            val sslSocket = sslFactory.createSocket(rawSocket, cfg.serverIp, cfg.customPort, true) as javax.net.ssl.SSLSocket
            sslSocket.startHandshake()
            sslFactory.lastSocket?.let { protector(it) }

            // 6. تمرير السوكيت المشفر لـ SSHJ
            val client = net.schmizz.sshj.SSHClient(net.schmizz.sshj.DefaultConfig())
            client.addHostKeyVerifier(cfg.hostKeyFingerprint)
            
            // هنا بنستخدم SocketFactory مخصصة بترجع السوكيت اللي إحنا فتحناه
            client.socketFactory = object : javax.net.SocketFactory() {
                override fun createSocket(): Socket = sslSocket
                override fun createSocket(host: String?, port: Int): Socket = sslSocket
                override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): Socket = sslSocket
                override fun createSocket(host: java.net.InetAddress?, port: Int): Socket = sslSocket
                override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): Socket = sslSocket
            }

            client.connect(cfg.serverIp, cfg.customPort)
            client.authPassword(cfg.username, cfg.password)
            client.timeout = 0
            client.connection.keepAlive.keepAliveInterval = 30

            val server = Socks5Server(client, socksPort)
            server.start()

            ssh = client
            socks = server
            activeSni = cfg.customSni
        } catch (e: Exception) {
            throw e
        }
    }
}
