package com.redteam.snitunnel.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** بيفتح الطرق ويقفلها. الموبايل: [WifiHunterLanes]، والمعمل: منافذ جاهزة */
interface WifiLanes {
    suspend fun prepare(ways: List<WifiWay>)
    /** بروكسي SOCKS5 بتاع الطريق (بيرجّع نفسه لو مفتوح)، أو استثناء لو مافتحش */
    suspend fun open(w: WifiWay): Proxy
    fun close(w: WifiWay)
    fun retire(ways: List<WifiWay>) = Unit
}

/** موقع بننزّل منه للقياس. [path] بياخد عدد البايتات؛ [ranged] = ملف ثابت بناخد منه حتة، و[up] = مسار الرفع لو موجود */
class WifiSource(val label: String, val host: String, val port: Int = 443, val tls: Boolean = true, val ranged: Boolean = false,
                 val up: String? = null, val path: (Long) -> String) {
    companion object {
        /** اتنين معمولين لقياس السرعة وواحد من جوجل. اللي مايردّش بيتساب واللي بعده بياخد مكانه */
        val ALL = listOf(
            WifiSource("Cloudflare", "speed.cloudflare.com", up = "/__up") { "/__down?bytes=$it" },
            WifiSource("Google", "dl.google.com", ranged = true) { "/linux/direct/google-chrome-stable_current_amd64.deb" },
            WifiSource("CacheFly", "cachefly.cachefly.net", ranged = true) { "/10mb.test" })
    }
}

/** القياس الحقيقي: اتصالات HTTPS عادية، مباشرة أو من جوه الطريق */
class WifiHunterMeter(private val lanes: WifiLanes, private val sources: List<WifiSource> = WifiSource.ALL) : WifiProbe {

    private companion object { const val OPEN_MS = 5000 }

    private val bytes = AtomicLong()
    override val used get() = bytes.get()
    override fun now() = System.nanoTime() / 1_000_000

    /** مصدر قياس الطرق: واحد للكل عشان المقارنة تبقى عادلة، ومابيتغيّرش غير لو رفض (زي 429) */
    @Volatile private var src = 0
    /** أسرع موقع من غير نفق — هو اللي بيمثّل الخط في النهائي */
    @Volatile private var lineSrc = sources[0]
    private val warm = ConcurrentHashMap<String, Conn>()
    private val live = ConcurrentHashMap.newKeySet<Conn>()
    @Volatile private var dead = false

    private inner class Conn(proxy: Proxy, val s: WifiSource, timeoutMs: Int) {
        private val raw = Socket(proxy)
        private val sock: Socket
        private val inp: BufferedInputStream
        /** زمن فتح الاتصال (TCP وTLS) بالـ ms */
        val openMs: Double
        private var left = 0L

        init {
            if (dead) throw IOException("وقف")
            live += this
            try {
                val t = System.nanoTime()
                raw.soTimeout = timeoutMs
                raw.tcpNoDelay = true
                raw.connect(if (proxy == Proxy.NO_PROXY) InetSocketAddress(s.host, s.port) else InetSocketAddress.createUnresolved(s.host, s.port), timeoutMs)
                sock = if (!s.tls) raw else (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, s.host, s.port, true).also {
                    it as SSLSocket
                    it.sslParameters = it.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    it.soTimeout = timeoutMs
                    it.startHandshake()
                }
                inp = BufferedInputStream(sock.getInputStream(), 32 * 1024)
                openMs = (System.nanoTime() - t) / 1e6
            } catch (e: Throwable) { close(); throw e }
        }

        /** أقصى سكوت وإحنا بنقرا الجسم — بعده الطريق واقف */
        fun patience(ms: Int) { sock.soTimeout = ms }

        fun close() { live -= this; runCatching { raw.close() } }

        private fun line(): String {
            val sb = StringBuilder()
            while (true) { val c = inp.read(); if (c < 0) throw IOException("closed"); if (c == 10) return sb.toString().trimEnd('\r'); sb.append(c.toChar()) }
        }

        /** يبعت الطلب ويقرا الهيدر. بعده [read] بيقرا الجسم */
        fun get(n: Long) {
            head("GET ${s.path(n)} HTTP/1.1\r\nHost: ${s.host}\r\nUser-Agent: Mozilla/5.0\r\nAccept: */*\r\n" +
                (if (s.ranged) "Range: bytes=0-${maxOf(n, 1) - 1}\r\n" else "") + "Connection: keep-alive\r\n\r\n")
            answer()
        }

        private fun head(h: String) = sock.getOutputStream().run { write(h.toByteArray()); flush() }

        private fun answer() {
            val code = line().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("ردّ ليس HTTP")
            var len = -1L
            while (true) {
                val h = line(); if (h.isEmpty()) break
                if (h.startsWith("content-length:", true)) len = h.substringAfter(':').trim().toLongOrNull() ?: -1
            }
            if (code != 200 && code != 206) throw Refused(code)
            if (len < 0) throw IOException("no length")
            left = len
        }

        fun read(buf: ByteArray): Int {
            if (left <= 0) return -1
            val n = inp.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw IOException("cut")
            left -= n; bytes.addAndGet(n.toLong())
            return n
        }

        fun ping(): Double {
            val t = System.nanoTime(); val b = ByteArray(1024)
            get(0); while (read(b) >= 0) Unit
            return (System.nanoTime() - t) / 1e6
        }

        /** يرفع [n] بايت (أو لحد [endNs]) ويرجّع (بايتات وصلت للمقبس، زمنهم بالثواني) */
        fun post(n: Long, endNs: Long): Double {
            val o = sock.getOutputStream(); val b = ByteArray(16 * 1024); var sent = 0L
            head("POST ${s.up} HTTP/1.1\r\nHost: ${s.host}\r\nUser-Agent: Mozilla/5.0\r\nContent-Type: application/octet-stream\r\nContent-Length: $n\r\nConnection: close\r\n\r\n")
            val t = System.nanoTime()
            while (sent < n) {
                if (System.nanoTime() > endNs) return 0.0
                val k = minOf(n - sent, b.size.toLong()).toInt()
                o.write(b, 0, k); sent += k; bytes.addAndGet(k.toLong())
            }
            o.flush(); answer()   // الرد معناه إن كله وصل فعلاً
            return n * 8000.0 / (System.nanoTime() - t)
        }
    }

    private class Refused(val code: Int) : IOException("HTTP $code")

    /** زرار «إيقاف»: كل المقابس بتتقفل فالقراءات بتخلص فوراً */
    fun stop() { dead = true; live.toList().forEach { it.close() } }

    private fun direct(w: WifiWay) = w.id == WifiScore.LINE
    private suspend fun proxy(w: WifiWay) = if (direct(w)) Proxy.NO_PROXY else lanes.open(w)

    override suspend fun prepare(ways: List<WifiWay>) = lanes.prepare(ways)

    override suspend fun open(w: WifiWay): Double? = withContext(Dispatchers.IO) {
        try {
            if (direct(w)) return@withContext 0.0
            val p = proxy(w)
            val c = warm[w.id] ?: Conn(p, sources[src], OPEN_MS).also { warm[w.id] = it }
            c.ping()
        } catch (e: Refused) {
            // المصدر هو اللي رفض، مش الطريق
            drop(w); if (next(e)) open(w) else null
        } catch (_: IOException) { drop(w); null }
    }

    private fun drop(w: WifiWay) { warm.remove(w.id)?.close() }
    override fun close(w: WifiWay) { if (!direct(w)) { drop(w); lanes.close(w) } }
    override fun retire(ways: List<WifiWay>) { ways.forEach(::drop); lanes.retire(ways) }

    @Synchronized private fun next(e: Refused): Boolean = (src < sources.size - 1).also { if (it) src++ }

    override suspend fun line(): List<Pair<String, WifiSample>> {
        val w = WifiWay(WifiScore.LINE, WifiScore.LINE, "", 0, "")
        val all = sources.map { s -> s to run(w, s, 4_000_000, 1500, 4, true) }
        all.filter { it.second.ok }.maxByOrNull { it.second.mbps }?.let { lineSrc = it.first }
        return all.map { it.first.label to it.second }
    }

    override suspend fun down(w: WifiWay, bytes: Long, maxMs: Long, conns: Int, ping: Boolean): WifiSample {
        val i = src
        val s = run(w, if (direct(w)) lineSrc else sources[i], bytes, maxMs, conns, ping)
        return if (!s.ok && src != i && !direct(w)) run(w, sources[src], bytes, maxMs, conns, ping) else s
    }

    private suspend fun run(w: WifiWay, s: WifiSource, want: Long, maxMs: Long, conns: Int, ping: Boolean): WifiSample = withContext(Dispatchers.IO) {
        val p = try { proxy(w) } catch (_: IOException) { return@withContext WifiSample(0.0) }
        // العيّنة الصغيرة بتستخدم الاتصال المفتوح: مصافحة TLS كانت هتاكل نص وقتها
        val hot = if (conns == 1) warm.remove(w.id)?.takeIf { it.s === s } else null
        val points = ArrayList<Pair<Long, Long>>(); var total = 0L
        val resp = ArrayList<Double>(); val idle = ArrayList<Double>(); val busy = ArrayList<Double>()
        val over = AtomicBoolean()
        coroutineScope {
            val pinger = if (!ping) null else runCatching { Conn(p, s, 4000).also { c -> repeat(2) { idle += c.ping() } } }.getOrNull()
            if (pinger != null) async {
                runCatching { while (!over.get()) { Thread.sleep(120); if (!over.get()) busy += pinger.ping() } }
                pinger.close()
            }
            (1..conns).map {
                async {
                    var c: Conn? = null
                    try {
                        val t = System.nanoTime()
                        c = hot ?: Conn(p, s, 4000)
                        c.get(want / conns)
                        val ms = (System.nanoTime() - t) / 1e6
                        // على اتصال مفتوح دي رحلة واحدة، وفتح صفحة = حوالي 4 رحلات
                        synchronized(resp) { resp += if (hot != null) ms * 4 else ms }
                        c.patience(1200)
                        val end = System.nanoTime() + maxMs * 1_000_000
                        val buf = ByteArray(32 * 1024)
                        while (System.nanoTime() < end) {
                            val n = c.read(buf); if (n < 0) break
                            synchronized(points) { total += n; points += System.nanoTime() to total }
                        }
                    } catch (e: Refused) { if (!direct(w) && s === sources[src]) next(e)
                    } catch (_: IOException) {
                    } finally { c?.close() }
                }
            }.awaitAll()
            over.set(true); pinger?.close()
        }
        if (points.isEmpty() || resp.isEmpty()) return@withContext WifiSample(0.0)
        // وقف في النص؟ الوقت الضايع بيتحسب عليه
        val done = total >= want / conns * conns
        val endNs = if (done || s.ranged && total * 10 >= want * 9) points.last().first else System.nanoTime()
        val r = WifiHunterMath.median(resp)
        val extra = if (busy.isEmpty() || idle.isEmpty()) 0.0 else maxOf(0.0, WifiHunterMath.median(busy) - idle.min())
        WifiSample(WifiHunterMath.tailMbps(points, endNs), r, if (busy.isEmpty()) 0.0 else r + 3 * extra, total)
    }

    override suspend fun up(w: WifiWay, bytes: Long, maxMs: Long): Double = withContext(Dispatchers.IO) {
        val s = sources.firstOrNull { it.up != null } ?: return@withContext 0.0
        try {
            val c = Conn(proxy(w), s, 5000)
            try { c.post(bytes, System.nanoTime() + maxMs * 1_000_000) } finally { c.close() }
        } catch (_: IOException) { 0.0 }
    }
}
