package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.net.SniSSLSocketFactory
import com.redteam.snitunnel.net.Socks5Server
import com.redteam.snitunnel.net.WsSshBridge
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.SocketTransport
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Security
import javax.net.ssl.SSLSocket

class TunnelManager(
    private val protector: (Socket) -> Boolean
) {
    companion object {
        init {
            Security.removeProvider("BC")
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
    }

    val socksPort = 1080
    private val attemptTimeoutMs = 8000

    @Volatile private var ssh: SSHClient? = null
    @Volatile private var socks: Socks5Server? = null
    @Volatile private var wsBridge: WsSshBridge? = null

    @Volatile
    var activeSni: String? = null
        private set

    @Throws(Exception::class)
    fun connect(cfg: TunnelConfig) {
        require(cfg.hostKeyFingerprint.startsWith("SHA256:")) { "بصمة السيرفر مطلوبة" }

        when (cfg.transport) {
            TransportMode.DIRECT_SNI -> connectDirectSni(cfg)
            TransportMode.WEBSOCKET_CDN -> connectWebSocketCdn(cfg)
            TransportMode.HTTP_PAYLOAD -> connectHttpPayload(cfg)
        }
    }

    private fun connectDirectSni(cfg: TunnelConfig) {
        val snis = cfg.sniList.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("www.microsoft.com") }
        var lastError: Exception? = null

        for (sni in snis) {
            val sslFactory = SniSSLSocketFactory(spoofedSni = sni, trustAll = true)
            val client = SSHClient(DefaultConfig())
            client.connectTimeout = attemptTimeoutMs
            client.timeout = attemptTimeoutMs
            client.socketFactory = sslFactory
            client.addHostKeyVerifier(cfg.hostKeyFingerprint)

            try {
                client.connect(cfg.serverIp, cfg.port)
                sslFactory.lastSocket?.let { protector(it) }
                client.authPassword(cfg.username, cfg.password)
                client.timeout = 0
                client.connection.keepAlive.keepAliveInterval = 30

                val server = Socks5Server(client, socksPort)
                server.start()

                ssh = client
                socks = server
                activeSni = sni
                return
            } catch (e: Exception) {
                lastError = e
                try { client.disconnect() } catch (_: Exception) {}
            }
        }
        throw lastError ?: IllegalStateException("فشل الاتصال بكل الـ SNIs")
    }

    private fun connectWebSocketCdn(cfg: TunnelConfig) {
        require(cfg.wsUrl.startsWith("wss://")) { "رابط WebSocket لازم يبدأ بـ wss://" }
        val bridge = WsSshBridge(cfg.wsUrl, protector)
        val localPort = bridge.start()

        val client = SSHClient(DefaultConfig())
        client.connectTimeout = attemptTimeoutMs
        client.timeout = attemptTimeoutMs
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

    private fun connectHttpPayload(cfg: TunnelConfig) {
        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(cfg.serverIp, cfg.customPort), 15000)
        rawSocket.soTimeout = 15000

        val payloadStr = cfg.httpPayload
            .replace("[host_port]", "${cfg.serverIp}:${cfg.customPort}")
            .replace("[custom_host]", cfg.customHost)
            .replace("[crlf]", "\r\n")

        val out = rawSocket.getOutputStream()
        out.write(payloadStr.toByteArray())
        out.flush()

        val reader = rawSocket.getInputStream().bufferedReader()
        val responseLine = reader.readLine()
        if (responseLine == null || !responseLine.contains("200")) {
            throw Exception("HTTP Proxy Error: $responseLine")
        }
        while (true) {
            val line = reader.readLine()
            if (line == null || line.isEmpty()) break
        }

        val sslFactory = SniSSLSocketFactory(spoofedSni = cfg.customSni, trustAll = true)
        val sslSocket = sslFactory.createSocket(rawSocket, cfg.serverIp, cfg.customPort, true) as SSLSocket
        sslSocket.startHandshake()
        sslFactory.lastSocket?.let { protector(it) }

        val client = SSHClient(DefaultConfig())
        client.addHostKeyVerifier(cfg.hostKeyFingerprint)
        
        val transport = SocketTransport(sslSocket)
        client.connect(transport)
        
        client.authPassword(cfg.username, cfg.password)
        client.timeout = 0
        client.connection.keepAlive.keepAliveInterval = 30

        val server = Socks5Server(client, socksPort)
        server.start()

        ssh = client
        socks = server
        activeSni = cfg.customSni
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
