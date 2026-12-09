package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.net.SniSSLSocketFactory
import com.redteam.snitunnel.net.Socks5Server
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.net.Socket
import java.security.Security

/**
 * بيدير اتصال SSH-over-TLS ويشغّل الـ SOCKS proxy المحلي.
 * protector: دالة من الـ VpnService عشان تعمل protect() للسوكيت بتاع النفق.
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

    /** مهلة صارمة لكل محاولة SNI (مصافحة TLS + SSH): 8 ثواني */
    private val attemptTimeoutMs = 8000

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: Socks5Server? = null

    /** آخر SNI نجح الاتصال من خلاله — للعرض في الواجهة */
    @Volatile
    var activeSni: String? = null
        private set

    /**
     * Auto-SNI Failover:
     * بنلفّ على كل SNI في cfg.sniList بالترتيب. كل محاولة ليها مهلة 8 ثواني.
     * لو المصافحة أو الاتصال فشل/اتقطع (الـ DPI بيعمل blackhole أو بيحجب الـ SNI)،
     * بنمسك الاستثناء بصمت وننتقل للـ SNI اللي بعده على طول.
     * لو كل الـ SNIs فشلت، بنرمي آخر استثناء.
     *
     * ملحوظة Domain Fronting: السيرفر (cfg.serverIp) والـ SNI منفصلين خالص،
     * فممكن serverIp يبقى IP بتاع Cloudflare Edge و الـ SNI دومين مخصص.
     * التحقق من الـ SSH host key ثابت في كل الحالات، فأي وسيط غلط هيترفض.
     */
    @Throws(Exception::class)
    fun connect(cfg: TunnelConfig) {
        require(cfg.hostKeyFingerprint.startsWith("SHA256:")) {
            "بصمة السيرفر (host key) مطلوبة"
        }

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

    fun isConnected(): Boolean {
        val c = ssh ?: return false
        return c.isConnected && c.isAuthenticated
    }

    fun disconnect() {
        try { socks?.stop() } catch (_: Exception) {}
        try { ssh?.disconnect() } catch (_: Exception) {}
        socks = null
        ssh = null
    }
}
