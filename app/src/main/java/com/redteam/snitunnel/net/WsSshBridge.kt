package com.redteam.snitunnel.net

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/**
 * جسر محلي: SSHJ بيتصل بـ 127.0.0.1:<localPort> كاتصال TCP عادي تماماً،
 * وإحنا بنحوّل كل بايت يمشي عليه لإطارات WebSocket binary جوه TLS حقيقي
 * (الشهادة والـ SNI الحقيقيين بتوع الدومين، عن طريق Cloudflare).
 *
 * التمويه هنا حقيقي مش مزيّف: مفيش trustAll ولا SNI مزوّر — الاتصال
 * الخارجي HTTPS/WebSocket شرعي بالكامل. الأمان الحقيقي لسه من تثبيت
 * بصمة SSH host key اللي بيحصل بعد كده في TunnelManager.
 */
class WsSshBridge(
    private val wsUrl: String,
    private val protector: (Socket) -> Boolean
) {
    private var localServer: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    private val protectingSocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket {
            val s = Socket()
            protector(s)
            return s
        }
        override fun createSocket(host: String?, port: Int): Socket = createSocket().apply {
            connect(InetSocketAddress(host, port))
        }
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localHost, localPort))
                connect(InetSocketAddress(host, port))
            }
        override fun createSocket(host: InetAddress?, port: Int): Socket = createSocket().apply {
            connect(InetSocketAddress(host, port))
        }
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localAddress, localPort))
                connect(InetSocketAddress(address, port))
            }
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .socketFactory(protectingSocketFactory)
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    /** بيبدأ السيرفر المحلي ويرجّع البورت اللي SSHJ هيتصل بيه */
    fun start(): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0) as SocketAddress)
        localServer = ss
        running.set(true)
        pool.execute { acceptLoop(ss) }
        return ss.localPort
    }

    fun stop() {
        running.set(false)
        try { localServer?.close() } catch (_: Exception) {}
        pool.shutdownNow()
        try { http.dispatcher.executorService.shutdownNow() } catch (_: Exception) {}
        try { http.connectionPool.evictAll() } catch (_: Exception) {}
    }

    private fun acceptLoop(ss: ServerSocket) {
        // اتصال واحد بس متوقّع (SSHJ نفسه)
        while (running.get()) {
            val local = try { ss.accept() } catch (e: Exception) { break }
            pool.execute { bridgeOne(local) }
        }
    }

    private fun bridgeOne(local: Socket) {
        local.tcpNoDelay = true
        val closeLatch = CountDownLatch(1)
        var opened = false

        val request = Request.Builder().url(wsUrl).build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                // اقرأ من السوكيت المحلي وابعته كإطارات WS
                pool.execute {
                    try {
                        val buf = ByteArray(16 * 1024)
                        val ins = local.getInputStream()
                        while (running.get()) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            webSocket.send(ByteString.of(*buf.copyOfRange(0, n)))
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { webSocket.close(1000, null) } catch (_: Exception) {}
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    local.getOutputStream().write(bytes.toByteArray())
                    local.getOutputStream().flush()
                } catch (_: Exception) {
                    try { webSocket.close(1000, null) } catch (_: Exception) {}
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closeLatch.countDown()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closeLatch.countDown()
            }
        }

        val ws = http.newWebSocket(request, listener)
        try {
            // لو الاتصال نفسه فشل بدري، منستناش للأبد
            closeLatch.await(30, TimeUnit.SECONDS)
            if (!opened) {
                // ما اتفتحش أصلاً — سيب الاتصال المحلي يتقفل، TunnelManager هيلاقي
                // المصافحة فوق فشلت ويرجع يحاول تاني
            }
        } catch (_: InterruptedException) {
        } finally {
            try { ws.cancel() } catch (_: Exception) {}
            try { local.close() } catch (_: Exception) {}
        }
    }
}
