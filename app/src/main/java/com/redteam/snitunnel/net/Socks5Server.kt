package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.describe
import net.schmizz.sshj.SSHClient
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * ممر محلي على 127.0.0.1:1080.
 * كل اتصال جاي من hev-socks5-tunnel بيتوصّل زي ما هو (من غير ما نفهمه)
 * لـ hev-socks5-server اللي شغّال على السيرفر على 127.0.0.1:1080،
 * عن طريق قناة direct-tcpip جوه الـ SSH.
 * كده مصافحة SOCKS5 بتحصل بين hev والسيرفر مباشرة، فبيشتغل TCP و UDP (UDP-in-TCP) الاتنين.
 */
class Socks5Server(
    private val ssh: SSHClient,
    private val listenPort: Int = 1080,
    private val remoteHost: String = "127.0.0.1",
    private val remotePort: Int = 1080,
    /** 2.94: «حد السرعة» ([SpeedLimit]) — الـ VPN بس */
    private val limited: Boolean = false
) : SocksFrontend {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val channelFailures = AtomicLong()
    /** فشل ورا بعض من غير ولا نجاح — علامة إن النفق مات */
    private val consecutiveFailures = java.util.concurrent.atomic.AtomicInteger()

    override fun start() {
        if (running.getAndSet(true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        SpeedLimit.smallRcvBuf(ss, limited)   // 2.99.4: الرفع مايتكوّمش في مخزن الاستقبال (problems.md #57)
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), listenPort))
        serverSocket = ss
        pool.execute { acceptLoop(ss) }
    }

    override fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            val client = try { ss.accept() } catch (e: Exception) { break }
            try { pool.execute { handle(client) } } catch (_: Exception) { client.close() }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.tcpNoDelay = true

            val channel = try {
                ssh.newDirectConnection(remoteHost, remotePort)
            } catch (e: Exception) {
                // بنسجّل أول فشل وكل 20 فشل بس عشان السجل ما يغرقش
                if (!running.get()) { client.close(); return }
                if (consecutiveFailures.incrementAndGet() >= 5) {
                    AppLog.w("SOCKS", "فشلت 5 قنوات متتالية — النفق ميّت، يُغلق ليعيد الاتصال")
                    try { ssh.disconnect() } catch (_: Exception) {}
                }
                val n = channelFailures.incrementAndGet()
                if (n == 1L || n % 20 == 0L) {
                    AppLog.w("SOCKS", "فتح قناة SSH فشل (المرة $n)", e)
                }
                client.close(); return
            }

            consecutiveFailures.set(0)
            val cin: InputStream = client.getInputStream()
            val cout: OutputStream = client.getOutputStream()
            val sin: InputStream = channel.inputStream
            val sout: OutputStream = channel.outputStream

            pool.execute { pipe(cin, sout, if (limited) SpeedLimit.Dir.UP else null) }
            pipe(sin, cout, if (limited) SpeedLimit.Dir.DOWN else null)

            try { channel.close() } catch (_: Exception) {}
            try { client.close() } catch (_: Exception) {}
        } catch (e: Exception) {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun pipe(input: InputStream, output: OutputStream, dir: SpeedLimit.Dir? = null) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = input.read(buf, 0, SpeedLimit.chunk(dir, buf.size))
                if (n < 0) break
                SpeedLimit.take(dir, n)
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: Exception) {
        } finally {
            try { output.close() } catch (_: Exception) {}
        }
    }
}
