package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import net.schmizz.sshj.SSHClient
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** أي سيرفر SOCKS محلي بيستقبل من hev-socks5-tunnel */
interface SocksFrontend {
    fun start()
    fun stop()
}

/**
 * سيرفر SOCKS5 محلي (127.0.0.1:1080) بيفهم الطلبات بنفسه، زي NPV / HTTP Custom:
 *
 * - CONNECT (TCP): قناة SSH direct-tcpip للهدف مباشرة — السيرفر هو اللي بيحل الدومين ويتصل.
 * - UDP ASSOCIATE (UDP): بنستقبل الـ datagrams على UDP relay محلي، ونبعتها جوه قناة SSH واحدة
 *   لـ badvpn-udpgw على السيرفر (127.0.0.1:<udpgwPort>) بصيغة udpgw، والردود بترجع بنفس الطريقة.
 *   ده اللي بيخلّي مكالمات واتساب/تليجرام والألعاب تشتغل.
 *
 * صيغة udpgw (badvpn): كل رسالة = [طول 2 بايت little-endian] + [flags 1] + [conid 2 little-endian]
 * + [عنوان IPv4 4 + منفذ 2، أو IPv6 16 + منفذ 2 — network order] + البيانات.
 */
class UdpgwSocks5Server(
    private val ssh: SSHClient,
    private val listenPort: Int,
    private val udpgwPort: Int,
    /** لو شغال: أي UDP رايح لمنفذ 53 بيتعلّم بـ DNS flag، والسيرفر يحله بالـ resolver بتاعه */
    private val transparentDns: Boolean,
    /** Lite: نرمي UDP 443 (QUIC) فالتطبيقات ترجع لـ TCP الأخف على الأنبوبة */
    private val blockQuic: Boolean = false,
    /** 2.94: «حد السرعة» ([SpeedLimit]) — الـ VPN بس (TCP؛ UDP عبر udpgw مش متحدّد) */
    private val limited: Boolean = false
) : SocksFrontend {

    private companion object {
        const val TAG = "UDPGW"
        const val FLAG_KEEPALIVE = 0x01
        const val FLAG_DNS = 0x04
        const val FLAG_IPV6 = 0x08
        const val KEEPALIVE_MS = 10_000L
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val nextConId = AtomicInteger(1)
    /** فشل فتح قنوات ورا بعض — لو وصل 5 يبقى النفق ميت فبنقفله عشان المراقب يعيد الاتصال */
    private val consecutiveFailures = AtomicInteger()

    private fun channelFailed() {
        if (!running.get()) return
        if (consecutiveFailures.incrementAndGet() >= 5) {
            AppLog.w(TAG, "فشلت 5 قنوات متتالية — النفق ميّت، يُغلق ليعيد الاتصال")
            try { ssh.disconnect() } catch (_: Exception) {}
        }
    }

    override fun start() {
        if (running.getAndSet(true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        SpeedLimit.smallRcvBuf(ss, limited)   // 2.99.4: الرفع مايتكوّمش في مخزن الاستقبال (problems.md #57)
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), listenPort))
        serverSocket = ss
        pool.execute { acceptLoop(ss) }
        AppLog.i(TAG, "SOCKS5 محلي على 127.0.0.1:$listenPort — UDP عبر udpgw على منفذ $udpgwPort" +
            if (transparentDns) " (DNS شفاف)" else "")
    }

    override fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            val c = try { ss.accept() } catch (_: Exception) { break }
            try { pool.execute { handle(c) } } catch (_: Exception) { try { c.close() } catch (_: Exception) {} }
        }
    }

    // ———————————————————— SOCKS5 ————————————————————

    private fun handle(client: Socket) {
        try {
            client.tcpNoDelay = true
            val ins = DataInputStream(client.getInputStream())
            val out = client.getOutputStream()

            // greeting
            if (ins.readUnsignedByte() != 5) { client.close(); return }
            val nMethods = ins.readUnsignedByte()
            ins.skipBytes(nMethods)
            out.write(byteArrayOf(5, 0)); out.flush()

            // request
            if (ins.readUnsignedByte() != 5) { client.close(); return }
            val cmd = ins.readUnsignedByte()
            ins.readUnsignedByte() // RSV
            val (host, port) = readAddr(ins)

            when (cmd) {
                1 -> handleConnect(client, ins, out, host, port)
                3 -> handleUdpAssociate(client, ins, out)
                else -> { reply(out, 7); client.close() }
            }
        } catch (_: Exception) {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun readAddr(ins: DataInputStream): Pair<String, Int> {
        val host = when (ins.readUnsignedByte()) {
            1 -> ByteArray(4).also { ins.readFully(it) }.let { InetAddress.getByAddress(it).hostAddress!! }
            3 -> ByteArray(ins.readUnsignedByte()).also { ins.readFully(it) }.let { String(it, Charsets.US_ASCII) }
            4 -> ByteArray(16).also { ins.readFully(it) }.let { InetAddress.getByAddress(it).hostAddress!! }
            else -> throw IllegalArgumentException("ATYP غير معروف")
        }
        val port = ins.readUnsignedShort()
        return host to port
    }

    /** رد SOCKS5 بعنوان BND (افتراضي 0.0.0.0:0) */
    private fun reply(out: OutputStream, rep: Int, bindPort: Int = 0) {
        val b = ByteBuffer.allocate(10)
        b.put(5).put(rep.toByte()).put(0).put(1)
        b.put(byteArrayOf(127, 0, 0, 1))
        b.putShort(bindPort.toShort())
        out.write(b.array()); out.flush()
    }

    private fun handleConnect(client: Socket, ins: InputStream, out: OutputStream, host: String, port: Int) {
        val ch = try {
            ssh.newDirectConnection(host, port)
        } catch (e: Exception) {
            channelFailed()
            reply(out, 5); client.close(); return
        }
        consecutiveFailures.set(0)
        reply(out, 0)
        pool.execute { pipe(ins, ch.outputStream, if (limited) SpeedLimit.Dir.UP else null) }
        pipe(ch.inputStream, out, if (limited) SpeedLimit.Dir.DOWN else null)
        try { ch.close() } catch (_: Exception) {}
        try { client.close() } catch (_: Exception) {}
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

    // ———————————————————— UDP ASSOCIATE ← udpgw ————————————————————

    private fun handleUdpAssociate(client: Socket, ins: InputStream, out: OutputStream) {
        val relay = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val ch = try {
            ssh.newDirectConnection("127.0.0.1", udpgwPort)
        } catch (e: Exception) {
            if (running.get()) {
                AppLog.w(TAG, "فتح قناة udpgw (127.0.0.1:$udpgwPort) فشل — هل badvpn-udpgw شغال على الخادم؟", e)
                channelFailed()
            }
            reply(out, 1); relay.close(); client.close(); return
        }
        reply(out, 0, relay.localPort)

        val conId = nextConId.getAndIncrement() and 0xFFFF
        val gwOut = ch.outputStream
        val gwIn = DataInputStream(ch.inputStream)
        val alive = AtomicBoolean(true)
        val clientAddr = java.util.concurrent.atomic.AtomicReference<InetSocketAddress?>(null)
        val writeLock = Any()

        fun sendGw(flags: Int, dst: InetAddress?, dstPort: Int, data: ByteArray, off: Int, len: Int) {
            val addrLen = when (dst) { null -> 0; is Inet6Address -> 18; else -> 6 }
            val bodyLen = 3 + addrLen + len
            val bb = ByteBuffer.allocate(2 + bodyLen)
            bb.order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(bodyLen.toShort())
            bb.put(flags.toByte())
            bb.putShort(conId.toShort())
            if (dst != null) {
                bb.order(ByteOrder.BIG_ENDIAN)
                bb.put(dst.address)
                bb.putShort(dstPort.toShort())
            }
            bb.put(data, off, len)
            synchronized(writeLock) {
                gwOut.write(bb.array())
                gwOut.flush()
            }
        }

        // hev → udpgw
        pool.execute {
            val buf = ByteArray(65535)
            val pkt = DatagramPacket(buf, buf.size)
            try {
                while (alive.get()) {
                    pkt.setLength(buf.size)
                    relay.receive(pkt)
                    clientAddr.set(InetSocketAddress(pkt.address, pkt.port))
                    val d = pkt.data; var p = pkt.offset; val end = pkt.offset + pkt.length
                    if (pkt.length < 4 || d[p + 2].toInt() != 0) continue // FRAG مش مدعوم
                    p += 3
                    val dst: InetAddress
                    when (d[p++].toInt() and 0xFF) {
                        1 -> { dst = InetAddress.getByAddress(d.copyOfRange(p, p + 4)); p += 4 }
                        4 -> { dst = InetAddress.getByAddress(d.copyOfRange(p, p + 16)); p += 16 }
                        3 -> {
                            val l = d[p++].toInt() and 0xFF
                            dst = InetAddress.getByName(String(d, p, l, Charsets.US_ASCII)); p += l
                        }
                        else -> continue
                    }
                    val dport = ((d[p].toInt() and 0xFF) shl 8) or (d[p + 1].toInt() and 0xFF); p += 2
                    if (blockQuic && dport == 443) continue
                    var flags = if (dst is Inet6Address) FLAG_IPV6 else 0
                    if (transparentDns && dport == 53) flags = flags or FLAG_DNS
                    sendGw(flags, dst, dport, d, p, end - p)
                }
            } catch (_: Exception) {
            } finally { alive.set(false) }
        }

        // keepalive
        pool.execute {
            try {
                while (alive.get()) {
                    Thread.sleep(KEEPALIVE_MS)
                    if (!alive.get()) break
                    sendGw(FLAG_KEEPALIVE, null, 0, ByteArray(0), 0, 0)
                }
            } catch (_: Exception) {}
        }

        // udpgw → hev
        pool.execute {
            try {
                while (alive.get()) {
                    val lenLo = gwIn.readUnsignedByte(); val lenHi = gwIn.readUnsignedByte()
                    val len = lenLo or (lenHi shl 8)
                    val body = ByteArray(len); gwIn.readFully(body)
                    if (len < 3) continue
                    val flags = body[0].toInt() and 0xFF
                    var p = 3
                    val v6 = flags and FLAG_IPV6 != 0
                    val alen = if (v6) 16 else 4
                    if (len < p + alen + 2) continue
                    val src = body.copyOfRange(p, p + alen); p += alen
                    val sport = ((body[p].toInt() and 0xFF) shl 8) or (body[p + 1].toInt() and 0xFF); p += 2
                    val to = clientAddr.get() ?: continue
                    // رأس SOCKS5 UDP: RSV(2) FRAG(1) ATYP(1) ADDR PORT
                    val hdr = ByteBuffer.allocate(4 + alen + 2)
                    hdr.put(0).put(0).put(0).put(if (v6) 4 else 1)
                    hdr.put(src).putShort(sport.toShort())
                    val outBuf = hdr.array() + body.copyOfRange(p, len)
                    relay.send(DatagramPacket(outBuf, outBuf.size, to))
                }
            } catch (_: Exception) {
            } finally { alive.set(false); try { relay.close() } catch (_: Exception) {} }
        }

        // الجمعية (association) عايشة طول ما اتصال الـ TCP بتاع SOCKS مفتوح
        try {
            val b = ByteArray(256)
            while (ins.read(b) >= 0) { /* تجاهل */ }
        } catch (_: Exception) {
        } finally {
            alive.set(false)
            try { relay.close() } catch (_: Exception) {}
            try { ch.close() } catch (_: Exception) {}
            try { client.close() } catch (_: Exception) {}
        }
    }
}
