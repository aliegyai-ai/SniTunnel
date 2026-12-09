package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.net.SniSSLSocketFactory
import com.redteam.snitunnel.net.Socks5Server
import com.redteam.snitunnel.net.WsSshBridge
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.net.Socket
import java.security.Security

/**
 * بيدير اتصال SSH-over-TLS ويشغّل الـ SOCKS proxy المحلي.
 * protector: دالة من الـ VpnService عشان تعمل protect() للسوكيت بتاع النفق.
 *
 * فيه وضعين للنقل (TransportMode):
 * - DIRECT_SNI: الاتصال المباشر بالسيرفر، بتمويه SNI مزيّف (زي قبل كده).
 * - WEBSOCKET_CDN: النقل بيعدّي جوه WebSocket حقيقي ورا CDN (Cloudflare)،
 *   عن طريق WsSshBridge. التمويه هنا حقيقي (شهادة ودومين حقيقيين)، مش مزيّف.
 */
class TunnelManager(
    private val protector: (Socket) -> Boolean
) {
    companion object {
        init {
            // أندرويد فيه نسخة BouncyCastle ناقصة باسم "BC" — بنستبدلها بالكاملة عشان SSHJ يشتغل
            Security.removeProvider("BC")
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
    }

    val socksPort = 1080

    /** مهلة صارمة لكل محاولة (مصافحة TLS/WS + SSH): 8 ثواني */
    private val attemptTimeoutMs = 8000

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: Socks5Server? = null
    @Volatile private var wsBridge: WsSshBridge? = null

    /** آخر SNI أو نقطة اتصال نجحت — للعرض في الواجهة */
    @Volatile
    var activeSni: String? = null
        private set

    @Throws(Exception::class)
    fun connect(cfg: TunnelConfig) {
        require(cfg.hostKeyFingerprint.startsWith("SHA256:")) {
            "بصمة السيرفر (host key) مطلوبة"
        }

        when (cfg.transport) {
            TransportMode.DIRECT_SNI -> connectDirectSni(cfg)
            TransportMode.WEBSOCKET_CDN -> connectWebSocketCdn(cfg)
        }
    }

    /**
     * Auto-SNI Failover:
     * بنلفّ على كل SNI في cfg.sniList بالترتيب. كل محاولة ليها مهلة 8 ثواني.
     * لو المصافحة أو الاتصال فشل/اتقطع (الـ DPI بيعمل blackhole أو بيحجب الـ SNI)،
     * بنمسك الاستثناء بصمت وننتقل للـ SNI اللي بعده على طول.
     * لو كل الـ SNIs فشلت، بنرمي آخر استثناء.
     */
    private fun connectDirectSni(cfg: TunnelConfig) {
        val snis = cfg.sniList
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("www.microsoft.com") }

        var lastError: Exception? = null

        for (sni in snis) {
            val sslFactory = SniSSLSocketFactory(spoofedSni = sni, trustAll = true)

            val client = SSHClient(DefaultConfig())
            client.connectTimeout = attemptTimeoutMs          // مهلة اتصال السوكيت
            client.timeout = attemptTimeoutMs                 // مهلة المصافحة/المصادقة
            client.socketFactory = sslFactory

            // التحقق من هوية السيرفر الحقيقي — أي سيرفر/وسيط تاني هيترفض
            client.addHostKeyVerifier(cfg.hostKeyFingerprint)

            try {
                // 1) اتصال TLS/443 بالـ SNI ده ثم مصافحة SSH (خلال 8 ثواني)
                client.connect(cfg.serverIp, cfg.port)

                // 2) protect للسوكيت عشان النفق ما يعملش loop
                sslFactory.lastSocket?.let { protector(it) }

                // 3) مصادقة
                client.authPassword(cfg.username, cfg.password)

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
                return  // نجح — بنوقف اللفّة
            } catch (e: Exception) {
                // فشل الـ SNI ده — بنقفل ونجرّب اللي بعده بصمت
                lastError = e
                try { client.disconnect() } catch (_: Exception) {}
            }
        }

        // كل الـ SNIs فشلت
        throw lastError ?: IllegalStateException("فشل الاتصال بكل الـ SNIs")
    }

    /**
     * نقل WebSocket ورا CDN:
     * 1) WsSshBridge بيفتح WebSocket حقيقي (TLS + شهادة حقيقية) على cfg.wsUrl،
     *    ويفتح بورت محلي SSHJ هيتصل بيه كأي اتصال TCP عادي.
     * 2) SSHJ بيتصل بالبورت المحلي ده، ونفس تثبيت بصمة الـ host key بيحصل زي العادي.
     */
    private fun connectWebSocketCdn(cfg: TunnelConfig) {
        require(cfg.wsUrl.startsWith("wss://")) {
            "رابط WebSocket لازم يبدأ بـ wss://"
        }

        val bridge = WsSshBridge(cfg.wsUrl, protector)
        val localPort = bridge.start()

        val client = SSHClient(DefaultConfig())
        client.connectTimeout = attemptTimeoutMs
        client.timeout = attemptTimeoutMs
        // ملحوظة: من غير socketFactory مخصص — اتصال TCP عادي بـ 127.0.0.1،
        // لأن التمويه (TLS الحقيقي) بيحصل جوه WsSshBridge نفسه.

        client.addHostKeyVerifier(cfg.hostKeyFingerprint)

        try {
            client.connect("127.0.0.1", localPort)
            client.authPassword(cfg.username, cfg.password)

            client.timeout = 0
            client.connection.keepAlive.keepAliveInterval = 30

            val server = Socks5Server(client, socksPort)
            server.start()

            ssh = client
            socks = server
            wsBridge = bridge
            activeSni = cfg.wsUrl
        } catch (e: Exception) {
            try { client.disconnect() } catch (_: Exception) {}
            try { bridge.stop() } catch (_: Exception) {}
            throw e
        }
    }

    fun isConnected(): Boolean {
        val c = ssh ?: return false
        return c.isConnected && c.isAuthenticated
    }

    fun disconnect() {
        try { socks?.stop() } catch (_: Exception) {}
        try { ssh?.disconnect() } catch (_: Exception) {}
        try { wsBridge?.stop() } catch (_: Exception) {}
        socks = null
        ssh = null
        wsBridge = null
    }
}
