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

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: Socks5Server? = null

    @Throws(Exception::class)
    fun connect(cfg: TunnelConfig) {
        require(cfg.hostKeyFingerprint.startsWith("SHA256:")) {
            "بصمة السيرفر (host key) مطلوبة"
        }

        val sslFactory = SniSSLSocketFactory(spoofedSni = cfg.spoofedSni, trustAll = true)

        val client = SSHClient(DefaultConfig())
        client.connectTimeout = 15000
        client.timeout = 0
        client.socketFactory = sslFactory

        // التحقق من هوية السيرفر الحقيقي — أي سيرفر تاني هيترفض
        client.addHostKeyVerifier(cfg.hostKeyFingerprint)

        try {
            // 1) اتصال TLS/443 بالـ SNI ثم مصافحة SSH
            client.connect(cfg.serverIp, cfg.port)

            // 2) protect للسوكيت عشان النفق ما يعملش loop
            sslFactory.lastSocket?.let { protector(it) }

            // 3) مصادقة
            client.authPassword(cfg.username, cfg.password)

            // keep-alive
            client.connection.keepAlive.keepAliveInterval = 30

            // 4) SOCKS5 المحلي
            val server = Socks5Server(client, socksPort)
            server.start()

            ssh = client
            socks = server
        } catch (e: Exception) {
            try { client.disconnect() } catch (_: Exception) {}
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
        socks = null
        ssh = null
    }
}
