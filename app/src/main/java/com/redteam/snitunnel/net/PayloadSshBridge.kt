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
    /** وضع Proxy: نتصل بالبروكسي ونعمل CONNECT (أو نبعت الـ payload للبروكسي) */
    private val useProxy: Boolean = true,
    /** وضع Payload: نبعت الـ payload ونستنى 101/200 */
    private val usePayload: Boolean = true,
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
        if (!useProxy || p.isEmpty()) return host to port
        val idx = p.lastIndexOf(':')
        if (idx > 0) {
            val pPort = p.substring(idx + 1).toIntOrNull()
            if (pPort != null) return p.substring(0, idx) to pPort
        }
        return p to port
    }

    fun diag(): String =
        "target=${target.first}:${target.second}${if (proxy.isNotBlank()) " (proxy)" else ""} " +
            "proxy=$useProxy payload=$usePayload tls=$useTls${if (useTls) " sni=$sni" else ""} status=${lastStatus ?: "-"} " +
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

    /** بيترجم البايلود بنفس مترجم الورشة (كل الرموز + التقسيم بالانتظار) — عشان اللي ينجح في الورشة يشتغل هنا */
    private fun buildPayloadSegments(): List<com.redteam.snitunnel.net.payload.PayloadScript.Segment> {
        val env = com.redteam.snitunnel.net.payload.PayloadScript.Env(host, port, sni.ifBlank { host })
        val tf: (String) -> String = if (useProxy && proxy.isNotBlank()) ::withProxyAuth else { s -> s }
        return com.redteam.snitunnel.net.payload.PayloadScript.compile(payload, env, tf).segments
    }

    /** Authenticate Proxy: بنضيف Proxy-Authorization بعد أول سطر في الطلب */
    private fun withProxyAuth(req: String): String {
        if (proxyUser.isEmpty()) return req
        val token = android.util.Base64.encodeToString(
            "$proxyUser:$proxyPass".toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val firstEol = req.indexOf("\r\n")
        return if (firstEol > 0) req.substring(0, firstEol + 2) + "Proxy-Authorization: Basic $token\r\n" + req.substring(firstEol + 2)
        else req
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
                AppLog.w(TAG, "فشل TCP مع ${a.hostAddress}:$p — جارٍ تجربة الذي يليه", e)
                last = e
                try { raw.close() } catch (_: Exception) {}
            }
        }
        throw IOException("No address of $h connected on port $p | تعذّر الاتصال بأي عنوان لـ $h على المنفذ $p. جرّب عنواناً آخر في حقل HTTP Proxy.", last)
    }

    /** بيفتح الاتصال ويخلّص مرحلة الـ payload، وبيرجّع السوكيت + أي بايتات زيادة جت بعد الـ headers */
    private fun openRemote(): Pair<Socket, ByteArray> {
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000

        val viaProxy = useProxy && proxy.isNotBlank()
        val (tHost, tPort) = target
        AppLog.i(TAG, "اتصال → $tHost:$tPort${if (viaProxy) " (HTTP Proxy)" else ""} " +
            (if (useTls) "TLS sni=$sni ver=$tlsVersion" else "بدون TLS") +
            (if (usePayload) " + Payload" else ""))

        val raw = connectAny(tHost, tPort)
        tcpMs = ms()
        raw.soTimeout = HANDSHAKE_TIMEOUT_MS
        var sock: Socket = raw
        var extra = ByteArray(0)

        // 1) مرحلة البروكسي (نص عادي): الـ payload لو موجود، وإلا CONNECT عادي للـ SSH Host
        if (viaProxy) {
            val segs = if (usePayload) buildPayloadSegments()
                else listOf(com.redteam.snitunnel.net.payload.PayloadScript.Segment(
                    withProxyAuth("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n\r\n").toByteArray(Charsets.ISO_8859_1), 0))
            extra = sendAndAwait(sock, segs, ::ms)
        }

        // 2) TLS بالـ SNI (فوق البروكسي لو موجود)
        if (useTls) {
            val f = SniSSLSocketFactory(spoofedSni = sni.ifBlank { host }, trustAll = true)
            val ssl = f.createSocket(sock, tHost, tPort, true) as javax.net.ssl.SSLSocket
            when (tlsVersion) {
                "TLSv1.2", "TLSv1.3" -> try { ssl.enabledProtocols = arrayOf(tlsVersion) } catch (e: Exception) {
                    AppLog.w(TAG, "نسخة TLS $tlsVersion غير مدعومة — سنستخدم الافتراضية", e)
                }
            }
            ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
            ssl.startHandshake()
            tlsMs = ms()
            AppLog.i(TAG, "TLS سليم (${ssl.session.protocol}) في ${tlsMs}ms")
            sock = ssl
        }

        // 3) الـ payload مباشرة (من غير بروكسي) — جوه الـ TLS لو شغال
        if (usePayload && !viaProxy) {
            extra = sendAndAwait(sock, buildPayloadSegments(), ::ms)
        }

        sock.soTimeout = 0
        return sock to extra
    }

    /** بيبعت الأجزاء ويقرا رد/ردود HTTP — بيقبل 101 أو 200 (أو أي 2xx) — وبيرجّع البايتات الزيادة */
    private fun sendAndAwait(sock: Socket, segs: List<com.redteam.snitunnel.net.payload.PayloadScript.Segment>, ms: () -> Long): ByteArray {
        val out = sock.getOutputStream()
        for (seg in segs) {
            if (seg.delayBeforeMs > 0) Thread.sleep(seg.delayBeforeMs)
            out.write(seg.bytes)
            out.flush()
        }
        val text = segs.joinToString("") { it.text }
        val expected = com.redteam.snitunnel.net.payload.PayloadScript.countRequests(text)
        try {
            val r = com.redteam.snitunnel.net.payload.HttpReader.readResponses(sock.getInputStream(), expected,
                setTimeout = { ms -> val old = sock.soTimeout; sock.soTimeout = ms; old }) { line, _, _ ->
                lastStatus = line
                if (respMs < 0) respMs = ms()
                AppLog.i(TAG, "رد الخادم بعد ${ms()}ms: $line")
            }
            return r.rest
        } catch (e: com.redteam.snitunnel.net.payload.HttpReader.Rejected) {
            val shown = e.line.ifEmpty { "(رد فارغ)" }
            throw IOException("Server rejected the request | رفض الخادم الطلب: " + shown)
        }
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
        AppLog.i(TAG, "أُغلق الجسر — ↑${bytesUp.get()}B ↓${bytesDown.get()}B")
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
