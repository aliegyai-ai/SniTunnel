package com.redteam.snitunnel.net

import java.io.Closeable
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * 2.99.52: عدّاد حارة واحدة في [Race] — الوسيط بيشوف كل بايت رايح للخادم، فبنعرف **الحارة ماتت إزاي** (مش بس إنها ماتت)
 * وصرفت كام بايت بالظبط (بدل التقدير). الأوقات بـ [now] (ملّي).
 */
class LaneStats {
    val dials = AtomicInteger(); val refused = AtomicInteger(); val resets = AtomicInteger(); val noRoute = AtomicInteger()
    /** بايتات محتوى رايحة وجاية، و[wire] = بالعناوين (IP وTCP أو UDP) زي ما الباقة بتتحسب */
    val up = AtomicLong(); val down = AtomicLong(); val wire = AtomicLong()
    @Volatile var openedAt = 0L; @Volatile var connectMs = -1L
    @Volatile var firstUpAt = 0L; @Volatile var lastUpAt = 0L
    @Volatile var firstDownAt = 0L; @Volatile var lastDownAt = 0L
    @Volatile var tcp = true

    fun sent(n: Int, w: Long) { val t = now(); if (firstUpAt == 0L) firstUpAt = t; lastUpAt = t; up.addAndGet(n.toLong()); wire.addAndGet(w) }
    fun got(n: Int, w: Long) { val t = now(); if (firstDownAt == 0L) firstDownAt = t; lastDownAt = t; down.addAndGet(n.toLong()); wire.addAndGet(w) }

    /** محاولة تانية على نفس الحارة: العدّاد بيكمّل والحكم من الأول */
    fun again() {
        listOf(dials, refused, resets, noRoute).forEach { it.set(0) }; up.set(0); down.set(0); connectMs = -1
        openedAt = 0; firstUpAt = 0; lastUpAt = 0; firstDownAt = 0; lastDownAt = 0
    }

    /** سبب واضح إن الحارة مش هتكمّل، أو null لسه ممكن. [wait] = أقصى سكوت مقبول */
    fun hopeless(wait: Long, t: Long = now()): How? = when {
        openedAt == 0L -> null
        noRoute.get() > 0 && connectMs < 0 && down.get() == 0L -> How.NO_ROUTE
        // Xray بيعيد لحد 5 مرات (~3 ثواني) — مرتين زي بعض كفاية
        refused.get() > 1 && connectMs < 0 -> How.REFUSED
        resets.get() > 1 && down.get() < 200 -> How.RESET
        tcp && connectMs < 0 && up.get() == 0L -> if (t - openedAt > wait) How.DEAD else null
        firstUpAt == 0L -> null
        // QUIC وWireGuard بيعيدوا الإرسال لوحدهم، فالعدّ من أول حزمة (مفيش رد) أو من آخر رد — وTCP من آخر حاجة اتبعتت
        t - (if (tcp) maxOf(lastUpAt, lastDownAt) else if (firstDownAt == 0L) firstUpAt else lastDownAt) <= wait -> null
        firstDownAt == 0L -> if (tcp) How.SILENT else How.DEAD
        else -> How.STALLED
    }

    /** ماتت إزاي — بعد ما الطلب فشل لأي سبب */
    fun how(): How = when {
        noRoute.get() > 0 && connectMs < 0 && down.get() == 0L -> How.NO_ROUTE
        refused.get() > 0 && connectMs < 0 -> How.REFUSED
        tcp && connectMs < 0 -> How.DEAD
        resets.get() > 0 && down.get() < 200 -> How.RESET
        down.get() == 0L -> if (tcp) How.SILENT else How.DEAD
        else -> How.STALLED
    }

    companion object { fun now() = System.nanoTime() / 1_000_000 }
}

/**
 * نهاية الحارة: [DEAD] ولا رد (مفيش SYN-ACK أو ولا حزمة UDP رجعت) · [REFUSED] المنفذ اترفض · [RESET] اتقطعت بـ RST ·
 * [SILENT] الاتصال فتح وسكت بعد أول رسالة · [STALLED] وصل رد وبعدين وقفت · [CLOSED] الطرف التاني قفل أو ردّ غلط ·
 * [NO_ROUTE] الموبايل نفسه مالوش شبكة · [LOCAL] المحرّك نفسه مااشتغلش
 */
enum class How { OK, DEAD, REFUSED, RESET, SILENT, STALLED, CLOSED, NO_ROUTE, LOCAL }

/** وسيط حارة: 127.0.0.1:[port] → العنوان الحقيقي */
interface LaneLink : Closeable { val port: Int; fun start() }

/** عنوان الحارة — الاسم بيتحل وقت أول استخدام (الحارة اللي ماجاش دورها مابتسألش DNS) */
private fun resolve(host: String): InetAddress = InetAddress.getAllByName(host).let { a -> a.firstOrNull { it.address.size == 4 } ?: a.first() }

private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

/** نفس وسيط [XrayBridge] بالظبط على الشبكة (من غير تأخير Nagle، وكل قطعة بتطلع لوحدها فالتقسيم بيفضل زي ما هو) + عدّاد */
class TcpLink(private val host: String, private val to: Int, private val st: LaneStats) : LaneLink {
    private val ss = ServerSocket(0, 16, loopback)
    private val open: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private var started = false
    override val port get() = ss.localPort

    @Synchronized override fun start() {
        if (started) return
        started = true
        thread(name = "race-tcp", isDaemon = true) {
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (_: Exception) { break }
                thread(name = "race-tcp1", isDaemon = true) { one(c) }
            }
        }
    }

    private fun one(c: Socket) {
        val r = Socket()
        open += c; open += r
        try {
            c.tcpNoDelay = true; r.tcpNoDelay = true
            st.dials.incrementAndGet()
            val t0 = LaneStats.now()
            if (st.openedAt == 0L) st.openedAt = t0
            st.wire.addAndGet(60)
            try {
                r.connect(InetSocketAddress(resolve(host), to), 8000)
                if (st.connectMs < 0) st.connectMs = LaneStats.now() - t0
                st.wire.addAndGet(2 * 60)
            } catch (e: Exception) {
                when (e) {
                    is SocketTimeoutException -> Unit
                    is ConnectException -> if (timedOut(e)) Unit else if (unreachable(e)) st.noRoute.incrementAndGet() else st.refused.incrementAndGet()
                    else -> if (!ss.isClosed) st.noRoute.incrementAndGet()
                }
                return
            }
            val t = thread(name = "race-tcp-dn", isDaemon = true) { pipe(r, c) { n -> st.got(n, tcpWire(n)) }; runCatching { c.shutdownOutput() } }
            pipe(c, r) { n -> st.sent(n, tcpWire(n)) }; runCatching { r.shutdownOutput() }
            t.join()
        } catch (_: Exception) {
        } finally { listOf(c, r).forEach { runCatching { it.close() }; open -= it } }
    }

    private fun pipe(a: Socket, b: Socket, count: (Int) -> Unit) {
        val buf = ByteArray(32 * 1024); val i = a.getInputStream(); val o = b.getOutputStream()
        try { while (true) { val n = i.read(buf); if (n < 0) break; count(n); o.write(buf, 0, n); o.flush() } }
        catch (e: Exception) { if (!ss.isClosed && e.message?.contains("reset", true) == true) st.resets.incrementAndGet() }
    }

    override fun close() { runCatching { ss.close() }; open.toList().forEach { runCatching { it.close() } } }

    companion object {
        /** 52 = عناوين IP وTCP لكل قطعة 1390 بايت، ونص تأكيد معاها */
        fun tcpWire(n: Int) = n + 78L * ((n + 1389) / 1390)
        private fun timedOut(e: Exception) = e.message?.contains("timed out", true) == true || e.message?.contains("ETIMEDOUT") == true
        private fun unreachable(e: Exception) = e.message?.let { it.contains("unreachable", true) || it.contains("EHOSTUNREACH") || it.contains("ENETUNREACH") } == true
    }
}

/** نفس الفكرة لـ UDP (Hysteria2 وAmneziaWG وHTTP/3): كل حزمة بتعدّي زي ما هي. كل منفذ مصدر = سوكيت لوحده ناحية الخادم */
class UdpLink(private val host: String, private val to: Int, private val st: LaneStats) : LaneLink {
    private val local = DatagramSocket(0, loopback).apply { runCatching { receiveBufferSize = BUF; sendBufferSize = BUF } }
    private val outs = ConcurrentHashMap<InetSocketAddress, DatagramSocket>()
    private var started = false
    override val port get() = local.localPort

    @Synchronized override fun start() {
        if (started) return
        started = true
        thread(name = "race-udp", isDaemon = true) {
            val buf = ByteArray(65535)
            var target: InetAddress? = null
            while (!local.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                try { local.receive(p) } catch (_: Exception) { if (local.isClosed) break else continue }
                if (st.openedAt == 0L) st.openedAt = LaneStats.now()
                val dst = target ?: try { resolve(host).also { target = it } } catch (_: Exception) { st.noRoute.incrementAndGet(); continue }
                val from = InetSocketAddress(p.address, p.port)
                val s = outs.getOrPut(from) { DatagramSocket().also { o -> st.dials.incrementAndGet(); back(o, from) } }
                st.sent(p.length, p.length + 28L)
                try { s.send(DatagramPacket(buf, p.length, dst, to)) }
                catch (e: Exception) { if (!local.isClosed && e.message?.contains("unreachable", true) == true) st.noRoute.incrementAndGet() }
            }
        }
    }

    private fun back(o: DatagramSocket, to: InetSocketAddress) = thread(name = "race-udp-dn", isDaemon = true) {
        runCatching { o.receiveBufferSize = BUF }
        val buf = ByteArray(65535)
        while (!o.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try { o.receive(p) } catch (_: Exception) { if (o.isClosed) break else continue }
            st.got(p.length, p.length + 28L)
            runCatching { local.send(DatagramPacket(buf, p.length, to)) }
        }
    }

    override fun close() { runCatching { local.close() }; outs.values.forEach { runCatching { it.close() } } }

    private companion object { const val BUF = 1 shl 20 }
}
