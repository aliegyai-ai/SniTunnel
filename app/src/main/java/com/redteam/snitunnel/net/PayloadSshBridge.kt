package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.describe
import java.io.ByteArrayOutputStream
import java.io.IOException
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
 * جسر "SSH + Payload" (زي تطبيقات HTTP Custom / NPV Tunnel):
 *
 * 1) اتصال TCP بالسيرفر (أو الـ CDN) على host:port — والسوكيت بيتعمله protect قبل الاتصال.
 * 2) لو TLS شغال: مصافحة TLS بالـ SNI المطلوب (من غير ALPN، فـ Cloudflare بيتكلم HTTP/1.1).
 * 3) بنبعت الـ Payload، وبنقرا رد السيرفر لحد نهاية الـ headers.
 *    بنقبل 101 أو 200 (ولو السيرفر بعت أكتر من رد ورا بعض — split — بنقراهم كلهم).
 * 4) بعد كده البايتات بتعدّي خام في الاتجاهين، وSSHJ بيتصل بـ 127.0.0.1:<localPort>.
 *
 * الأمان الحقيقي من تثبيت بصمة SSH host key في TunnelManager، مش من الـ TLS الخارجي.
 */
class PayloadSshBridge(
    /** SSH Host / Port — بيتحطوا في متغيرات الـ payload ([host] [port]) */
    private val host: String,
    private val port: Int,
    /** HTTP Proxy بصيغة host:port — لو فاضي بنتصل بـ host:port مباشرة (زي NPV) */
    private val proxy: String,
    private val useTls: Boolean,
    private val sni: String,
    /** DEFAULT أو TLSv1.2 أو TLSv1.3 */
    private val tlsVersion: String,
    private val payload: String,
    private val proxyUser: String,
    private val proxyPass: String,
    private val protector: Protector) {
    private companion object {
        const val TAG = "Payload"
        const val MAX_HEADER = 32 * 1024
        const val HANDSHAKE_TIMEOUT_MS = 15000
        /** مهلة الاتصال لكل IP — لو عنوان مقفول على الشبكة ننتقل للي بعده بسرعة */
        const val CONNECT_TIMEOUT_PER_IP_MS = 6000
    }

    private var localServer: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    @Volatile var lastError: String? = null
        private set
    @Volatile var lastStatus: String? = null
        private set
    /** للاختبار: العنوان اللي اتصل فعلاً وتوقيت كل مرحلة (ملّي ثانية من بداية المحاولة) */
    @Volatile var connectedAddr: String? = null
        private set
    @Volatile var tcpMs: Long = -1
        private set
    @Volatile var tlsMs: Long = -1
        private set
    @Volatile var respMs: Long = -1
        private set
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()

    /** العنوان اللي هنتصل بيه فعلاً: البروكسي لو موجود، وإلا SSH Host:Port */
    private val target: Pair<String, Int> = parseTarget()

    private fun parseTarget(): Pair<String, Int> {
        val p = proxy.trim()
        if (p.isEmpty()) return host to port
        val idx = p.lastIndexOf(':')
        if (idx > 0) {
            val pPort = p.substring(idx + 1).toIntOrNull()
            if (pPort != null) return p.substring(0, idx) to pPort
        }
        return p to port
    }

    fun diag(): String =
        "target=${target.first}:${target.second}${if (proxy.isNotBlank()) " (proxy)" else ""} " +
            "tls=$useTls${if (useTls) " sni=$sni" else ""} status=${lastStatus ?: "-"} " +
            "up=${bytesUp.get()}B down=${bytesDown.get()}B err=${lastError ?: "-"}"

    fun start(): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        localServer = ss
        running.set(true)
        pool.execute { acceptLoop(ss) }
        AppLog.i(TAG, "الجسر المحلي شغال على 127.0.0.1:${ss.localPort}")
        return ss.localPort
    }

    /**
     * للاختبار السريع: بيعمل مرحلة الوصول + TLS + Payload بس ويقفل، من غير SSH.
     * النتيجة في connectedAddr / tcpMs / tlsMs / lastStatus / lastError.
     */
    fun probe(): Boolean = try {
        val (sock, _) = openRemote()
        try { sock.close() } catch (_: Exception) {}
        true
    } catch (e: Exception) {
        lastError = e.describe()
        false
    }

    fun stop() {
        running.set(false)
        try { localServer?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            val local = try { ss.accept() } catch (_: Exception) { break }
            pool.execute { bridgeOne(local) }
        }
    }

    /** بيستبدل المتغيرات المعروفة في الـ payload، وبيقسّمه عند [split] لو موجودة */
    private fun buildPayloadParts(): List<ByteArray> {
        var s = payload
            .replace("[host_port]", "$host:$port")
            .replace("[host]", host)
            .replace("[port]", port.toString())
            .replace("[sni]", sni)
            .replace("[crlf]", "\r\n")
            .replace("[cr]", "\r")
            .replace("[lf]", "\n")
            .replace("[ua]", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
        if (proxyUser.isNotEmpty()) {
            // Authenticate Proxy: بنضيف Proxy-Authorization بعد أول سطر في الطلب
            val token = android.util.Base64.encodeToString(
                "$proxyUser:$proxyPass".toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
            val firstEol = s.indexOf("\r\n")
            if (firstEol > 0) {
                s = s.substring(0, firstEol + 2) + "Proxy-Authorization: Basic $token\r\n" + s.substring(firstEol + 2)
            }
        }
        return s.split("[split]").filter { it.isNotEmpty() }.map { it.toByteArray(Charsets.ISO_8859_1) }
    }

    /** بيجرّب كل عناوين الهوست (IPv4 الأول) لحد ما واحد يتصل */
    private fun connectAny(h: String, p: Int): Socket {
        val addrs = InetAddress.getAllByName(h).sortedBy { if (it.address.size == 4) 0 else 1 }
        AppLog.i(TAG, "عناوين $h: ${addrs.joinToString { it.hostAddress ?: "?" }}")
        var last: Exception? = null
        for (a in addrs) {
            val raw = Socket()
            try {
                protector.protect(raw)
                raw.tcpNoDelay = true
                val t = System.nanoTime()
                raw.connect(InetSocketAddress(a, p), CONNECT_TIMEOUT_PER_IP_MS)
                AppLog.i(TAG, "TCP اتصل بـ ${a.hostAddress}:$p في ${(System.nanoTime() - t) / 1_000_000}ms")
                connectedAddr = "${a.hostAddress}:$p"
                return raw
            } catch (e: Exception) {
                AppLog.w(TAG, "TCP مع ${a.hostAddress}:$p فشل — بجرّب اللي بعده", e)
                last = e
                try { raw.close() } catch (_: Exception) {}
            }
        }
        throw IOException("مفيش ولا عنوان من عناوين $h اتصل على بورت $p — جرّب IP تاني في خانة HTTP Proxy", last)
    }

    /** بيفتح الاتصال ويخلّص مرحلة الـ payload، وبيرجّع السوكيت + أي بايتات زيادة جت بعد الـ headers */
    private fun openRemote(): Pair<Socket, ByteArray> {
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000

        val (tHost, tPort) = target
        AppLog.i(TAG, "اتصال → $tHost:$tPort${if (proxy.isNotBlank()) " (HTTP Proxy)" else ""} " +
            if (useTls) "TLS sni=$sni ver=$tlsVersion" else "بدون TLS")

        val raw = connectAny(tHost, tPort)
        tcpMs = ms()
        raw.soTimeout = HANDSHAKE_TIMEOUT_MS

        val sock: Socket = if (useTls) {
            val f = SniSSLSocketFactory(spoofedSni = sni.ifBlank { host }, trustAll = true)
            val ssl = f.createSocket(raw, tHost, tPort, true) as javax.net.ssl.SSLSocket
            when (tlsVersion) {
                "TLSv1.2", "TLSv1.3" -> try { ssl.enabledProtocols = arrayOf(tlsVersion) } catch (e: Exception) {
                    AppLog.w(TAG, "نسخة TLS $tlsVersion مش مدعومة — بنستخدم الافتراضي", e)
                }
            }
            ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
            ssl.startHandshake()
            tlsMs = ms()
            AppLog.i(TAG, "TLS تمام (${ssl.session.protocol}) في ${tlsMs}ms")
            ssl
        } else raw

        val out = sock.getOutputStream()
        val parts = buildPayloadParts()
        parts.forEachIndexed { i, part ->
            out.write(part)
            out.flush()
            if (i < parts.size - 1) Thread.sleep(200)
        }

        val ins = sock.getInputStream()
        var extra = ByteArray(0)
        // ممكن السيرفر يرد بأكتر من رد ورا بعض (مثلاً 200 ثم 101) — بنقرا كل رد HTTP لحد ما ييجي غيره
        var accepted = false
        var pending = ByteArray(0)
        while (true) {
            val (headers, rest) = readHeaders(ins, pending)
            val statusLine = headers.substringBefore("\r\n").trim()
            lastStatus = statusLine
            if (respMs < 0) respMs = ms()
            AppLog.i(TAG, "رد السيرفر بعد ${ms()}ms: $statusLine")
            val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull()
            if (code == 101 || code == 200) accepted = true
            else throw IOException("السيرفر رفض الـ payload: ${statusLine.ifEmpty { "(رد فاضي)" }}")

            // لو اللي بعده رد HTTP تاني، نقراه هو كمان
            if (rest.size >= 5 && String(rest, 0, 5, Charsets.ISO_8859_1) == "HTTP/") {
                pending = rest
                continue
            }
            extra = rest
            break
        }
        if (!accepted) throw IOException("ما وصلش رد مقبول")
        sock.soTimeout = 0
        return sock to extra
    }

    /** بيقرا لحد \r\n\r\n — بيرجّع نص الـ headers والبايتات اللي جت بعدها */
    private fun readHeaders(ins: InputStream, initial: ByteArray): Pair<String, ByteArray> {
        val buf = ByteArrayOutputStream()
        buf.write(initial)
        val tmp = ByteArray(4096)
        while (true) {
            val data = buf.toByteArray()
            val end = indexOfCrlfCrlf(data)
            if (end >= 0) {
                val headers = String(data, 0, end, Charsets.ISO_8859_1)
                val rest = data.copyOfRange(end + 4, data.size)
                return headers to rest
            }
            if (data.size > MAX_HEADER) throw IOException("رد السيرفر طويل جداً من غير نهاية headers")
            val n = ins.read(tmp)
            if (n < 0) {
                throw IOException(
                    if (data.isEmpty()) "السيرفر قفل الاتصال من غير ما يرد"
                    else "السيرفر قفل الاتصال في نص الرد: ${String(data, Charsets.ISO_8859_1).take(80)}"
                )
            }
            buf.write(tmp, 0, n)
        }
    }

    private fun indexOfCrlfCrlf(d: ByteArray): Int {
        for (i in 0..d.size - 4) {
            if (d[i] == '\r'.code.toByte() && d[i + 1] == '\n'.code.toByte() &&
                d[i + 2] == '\r'.code.toByte() && d[i + 3] == '\n'.code.toByte()) return i
        }
        return -1
    }

    private fun bridgeOne(local: Socket) {
        local.tcpNoDelay = true
        val remote: Socket
        val extra: ByteArray
        try {
            val r = openRemote()
            remote = r.first
            extra = r.second
        } catch (e: Exception) {
            lastError = e.describe()
            AppLog.e(TAG, "فشل مرحلة الـ payload: $lastError", e)
            try { local.close() } catch (_: Exception) {}
            return
        }
        lastError = null

        try {
            if (extra.isNotEmpty()) {
                local.getOutputStream().write(extra)
                local.getOutputStream().flush()
                bytesDown.addAndGet(extra.size.toLong())
            }
        } catch (e: Exception) {
            closeBoth(local, remote); return
        }

        pool.execute { pipe(local.getInputStream(), remote.getOutputStream(), bytesUp, local, remote, "↑") }
        pipe(remote.getInputStream(), local.getOutputStream(), bytesDown, local, remote, "↓")
        AppLog.i(TAG, "الجسر اتقفل — ↑${bytesUp.get()}B ↓${bytesDown.get()}B")
    }

    private fun pipe(ins: InputStream, out: OutputStream, counter: AtomicLong, a: Socket, b: Socket, dir: String) {
        val buf = ByteArray(32 * 1024)
        try {
            while (running.get()) {
                val n = ins.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                out.flush()
                counter.addAndGet(n.toLong())
            }
        } catch (e: Exception) {
            if (running.get()) AppLog.w(TAG, "النقل $dir وقف", e)
        } finally {
            closeBoth(a, b)
        }
    }

    private fun closeBoth(a: Socket, b: Socket) {
        try { a.close() } catch (_: Exception) {}
        try { b.close() } catch (_: Exception) {}
    }
}
