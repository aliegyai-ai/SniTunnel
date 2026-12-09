package com.redteam.snitunnel.net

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

/**
 * SOCKS5 proxy محلي (بدون مصادقة) بيفتح direct-tcpip channel لكل اتصال عبر SSHClient.
 * TCP فقط.
 */
class Socks5Server(
    private val ssh: SSHClient,
    private val listenPort: Int = 1080
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    fun start() {
        if (running.getAndSet(true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), listenPort))
        serverSocket = ss
        pool.execute { acceptLoop(ss) }
    }

    fun stop() {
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
            val cin = client.getInputStream()
            val cout = client.getOutputStream()

            // greeting
            if (cin.read() != 0x05) { client.close(); return }
            val nMethods = cin.read()
            if (nMethods < 0) { client.close(); return }
            readFully(cin, ByteArray(nMethods))
            cout.write(byteArrayOf(0x05, 0x00)); cout.flush()

            // request
            val reqVer = cin.read()
            val cmd = cin.read()
            cin.read() // RSV
            val atyp = cin.read()
            if (reqVer != 0x05 || cmd != 0x01) {
                reply(cout, 0x07); client.close(); return
            }

            val targetHost: String = when (atyp) {
                0x01 -> { val b = ByteArray(4); readFully(cin, b); InetAddress.getByAddress(b).hostAddress!! }
                0x03 -> { val len = cin.read(); val b = ByteArray(len); readFully(cin, b); String(b, Charsets.US_ASCII) }
                0x04 -> { val b = ByteArray(16); readFully(cin, b); InetAddress.getByAddress(b).hostAddress!! }
                else -> { reply(cout, 0x08); client.close(); return }
            }
            val pb = ByteArray(2); readFully(cin, pb)
            val targetPort = ((pb[0].toInt() and 0xFF) shl 8) or (pb[1].toInt() and 0xFF)

            val channel = try {
                ssh.newDirectConnection(targetHost, targetPort)
            } catch (e: Exception) {
                reply(cout, 0x05); client.close(); return
            }

            reply(cout, 0x00)

            val sin: InputStream = channel.inputStream
            val sout: OutputStream = channel.outputStream

            pool.execute { pipe(cin, sout) }
            pipe(sin, cout)

            try { channel.close() } catch (_: Exception) {}
            try { client.close() } catch (_: Exception) {}
        } catch (e: Exception) {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun reply(out: OutputStream, rep: Int) {
        out.write(byteArrayOf(0x05, rep.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        out.flush()
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
    }

    private fun pipe(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: Exception) {
        } finally {
            try { output.close() } catch (_: Exception) {}
        }
    }
}
