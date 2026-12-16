package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.describe
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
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
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * جسر محلي: SSHJ بيتصل بـ 127.0.0.1:<localPort> كاتصال TCP عادي تماماً،
 * وإحنا بنحوّل كل بايت يمشي عليه لإطارات WebSocket binary جوه TLS حقيقي
 * (الشهادة والـ SNI الحقيقيين بتوع الدومين، عن طريق Cloudflare).
 *
 * التمويه هنا حقيقي مش مزيّف: مفيش trustAll ولا SNI مزوّر — الاتصال
 * الخارجي HTTPS/WebSocket شرعي بالكامل. الأمان الحقيقي لسه من تثبيت
 * بصمة SSH host key اللي بيحصل بعد كده في TunnelManager.
 *
 * v1.5: بيسجّل كل مرحلة في AppLog، وبيحتفظ بسبب الفشل الحقيقي (lastError)
 * عشان TunnelManager يعرضه بدل رسالة "Read timed out" العامة.
 */
class WsSshBridge(
    private val wsUrl: String,
    private val protector: Protector,
    /** IP واحد أو أكتر (مفصولين بفاصلة) يتصل بيهم مباشرة بدل ما يعمل DNS — بيتخطى حجب/تسميم DNS */
    private val ipOverride: String = "",
    /** سيرفر DNS يتسأل عليه مباشرة (زي 1.1.1.1) بدل DNS الشبكة الافتراضي */
    private val customDns: String = "",
    /** تجزئة أول حزمة TLS (ClientHello) — تجريبي، لمواجهة DPI لو الـ IP وصل لكن اتقطع */
    private val fragmentTls: Boolean = false
) {
    private companion object { const val TAG = "WS" }

    private var localServer: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    /** آخر سبب فشل حقيقي جه من OkHttp (أو null) */
    @Volatile var lastError: String? = null
        private set
    @Volatile var everOpened: Boolean = false
        private set
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()

    /** ملخص حالة الجسر للتشخيص */
    fun diag(): String {
        val cfg = buildList {
            if (ipOverride.isNotBlank()) add("ip=$ipOverride")
            if (customDns.isNotBlank()) add("dns=$customDns")
            if (fragmentTls) add("fragment=on")
        }.joinToString(" ")
        return "opened=$everOpened up=${bytesUp.get()}B down=${bytesDown.get()}B err=${lastError ?: "-"}${if (cfg.isNotEmpty()) " [$cfg]" else ""}"
    }

    private val protectingSocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket {
            val s = Socket()
            protector.protect(s)
            return s
        }
        override fun createSocket(host: String?, port: Int): Socket {
            val raw = createSocket()
            raw.connect(InetSocketAddress(host, port))
            return if (fragmentTls) FragmentingSocket(raw) else raw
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

    /** الحل: IP ثابت (override) > DNS مخصص > حل النظام الافتراضي */
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname
        val overrides = ipOverride.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (overrides.isNotEmpty()) {
            val ips = overrides.mapNotNull { ip ->
                try { InetAddress.getByName(ip) } catch (e: Exception) {
                    AppLog.w(TAG, "IP override غلط: $ip", e); null
                }
            }
            if (ips.isNotEmpty()) {
                AppLog.i(TAG, "استخدام IP محدد يدوياً بدل DNS: ${ips.joinToString { it.hostAddress ?: "?" }}")
                return ips
            }
        }
        if (customDns.isNotBlank()) {
            try {
                val ips = SimpleDns.resolveA(customDns.trim(), host, protector)
                if (ips.isNotEmpty()) return ips
                AppLog.w(TAG, "DNS المخصص ($customDns) أعاد نتيجة فارغة — نعود إلى النظام الافتراضي")
            } catch (e: Exception) {
                AppLog.w(TAG, "فشل DNS المخصص ($customDns) — نعود إلى النظام الافتراضي", e)
            }
        }
        return Dns.SYSTEM.lookup(host)
        }
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .socketFactory(protectingSocketFactory)
        .dns(dns)
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    /** بيبدأ السيرفر المحلي ويرجّع المنفذ اللي SSHJ هيتصل بيه */
    fun start(): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0) as SocketAddress)
        localServer = ss
        running.set(true)
        pool.execute { acceptLoop(ss) }
        AppLog.i(TAG, "الجسر المحلي شغال على 127.0.0.1:${ss.localPort}")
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

    /**
     * تشخيص يدوي للمصافحة: DNS ← TCP ← TLS على نفس الدومين (بنفس سوكيت الـ protect).
     * بيرجّع ملخص قصير بيتحط في رسالة الخطأ، وكل خطوة بتتسجّل في السجل.
     */
    private fun probeHandshake(): String {
        val out = StringBuilder()
        try {
            val url = wsUrl.replaceFirst("wss://", "https://").toHttpUrl()
            val host = url.host
            val port = url.port
            val t0 = System.nanoTime()
            fun ms() = (System.nanoTime() - t0) / 1_000_000

            val addrs = try { InetAddress.getAllByName(host).toList() } catch (e: Exception) {
                AppLog.e(TAG, "تشخيص: DNS لـ $host فشل", e)
                return "dns=FAIL ${e.javaClass.simpleName}"
            }
            AppLog.i(TAG, "تشخيص: DNS $host → ${addrs.joinToString { it.hostAddress ?: "?" }} (${ms()}ms)")
            out.append("dns=ok(${addrs.size})")

            // IPv4 الأول (الشبكات عندنا غالباً من غير IPv6)
            val ordered = addrs.sortedBy { if (it.address.size == 4) 0 else 1 }.take(2)
            for (a in ordered) {
                val label = a.hostAddress ?: "?"
                val sock = protectingSocketFactory.createSocket()
                try {
                    val t1 = System.nanoTime()
                    sock.connect(InetSocketAddress(a, port), 4000)
                    val tcpMs = (System.nanoTime() - t1) / 1_000_000
                    AppLog.i(TAG, "تشخيص: TCP $label:$port اتصل في ${tcpMs}ms")
                    out.append(" tcp=ok ${tcpMs}ms")

                    val t2 = System.nanoTime()
                    val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                        .createSocket(sock, host, port, true) as SSLSocket
                    ssl.soTimeout = 4000
                    ssl.startHandshake()
                    val tlsMs = (System.nanoTime() - t2) / 1_000_000
                    AppLog.i(TAG, "تشخيص: TLS مع $host سليم (${ssl.session.protocol}) في ${tlsMs}ms")
                    out.append(" tls=ok ${tlsMs}ms")
                    try { ssl.close() } catch (_: Exception) {}
                    return out.toString()
                } catch (e: Exception) {
                    val stage = if (sock.isConnected) "tls" else "tcp"
                    AppLog.w(TAG, "تشخيص: $stage مع $label فشل", e)
                    out.append(" $stage=FAIL(${e.javaClass.simpleName})")
                } finally {
                    try { sock.close() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            out.append(" probe-error=${e.javaClass.simpleName}")
        }
        return out.toString()
    }

    private fun bridgeOne(local: Socket) {
        local.tcpNoDelay = true
        val closeLatch = CountDownLatch(1)
        val opened = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000

        AppLog.i(TAG, "فتح WebSocket → $wsUrl")
        val request = Request.Builder().url(wsUrl).build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.set(true)
                everOpened = true
                AppLog.i(TAG, "فُتح WebSocket خلال ${ms()}ms (HTTP ${response.code}, ${response.protocol})")
                // اقرأ من السوكيت المحلي وابعته كإطارات WS
                pool.execute {
                    try {
                        val buf = ByteArray(16 * 1024)
                        val ins = local.getInputStream()
                        while (running.get()) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            if (!webSocket.send(ByteString.of(*buf.copyOfRange(0, n)))) {
                                AppLog.w(TAG, "رفض إرسال إطار (الـ WebSocket مغلق أو الطابور ممتلئ)")
                                break
                            }
                            bytesUp.addAndGet(n.toLong())
                        }
                    } catch (e: Exception) {
                        if (running.get()) AppLog.w(TAG, "قراءة من SSH المحلي وقفت", e)
                    } finally {
                        try { webSocket.close(1000, null) } catch (_: Exception) {}
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    local.getOutputStream().write(bytes.toByteArray())
                    local.getOutputStream().flush()
                    bytesDown.addAndGet(bytes.size.toLong())
                } catch (e: Exception) {
                    AppLog.w(TAG, "كتابة للـ SSH المحلي فشلت", e)
                    try { webSocket.close(1000, null) } catch (_: Exception) {}
                }
            }

            // دفاعي: لو السيرفر بعت إطار نصي (مش المتوقع) نعامله كبايتات برضه
            override fun onMessage(webSocket: WebSocket, text: String) {
                AppLog.w(TAG, "وصل إطار نصي (${text.length} حرفاً) — نعامله كبايتات")
                onMessage(webSocket, text.encodeUtf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                AppLog.w(TAG, "الخادم يغلق WebSocket: code=$code reason=${reason.ifEmpty { "-" }}")
                try { webSocket.close(1000, null) } catch (_: Exception) {}
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                AppLog.i(TAG, "أُغلق WebSocket: code=$code")
                closeLatch.countDown()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failed.set(true)
                val httpInfo = response?.let { " (HTTP ${it.code} ${it.message})" } ?: ""
                lastError = t.describe() + httpInfo
                if (opened.get()) {
                    AppLog.e(TAG, "انقطع WebSocket بعد فتحه (بعد ${ms()}ms): $lastError")
                } else {
                    AppLog.e(TAG, "فشل فتح WebSocket بعد ${ms()}ms: $lastError")
                }
                closeLatch.countDown()
            }
        }

        val ws = http.newWebSocket(request, listener)

        // مراقب: لو الـ WebSocket ما اتفتحش ولا فشل خلال 8 ثواني (معلّق)، بنشخّص
        // DNS/TCP/TLS يدوياً وبنسجّل النتيجة، وبعد 15 ثانية بنلغيه بسبب واضح.
        pool.execute {
            try {
                Thread.sleep(8000)
                if (!opened.get() && !failed.get() && running.get()) {
                    AppLog.w(TAG, "لم يُفتح WebSocket بعد 8s — جارٍ تشخيص الشبكة...")
                    val summary = probeHandshake()
                    val waited = 15000 - (System.nanoTime() - t0) / 1_000_000
                    if (waited > 0) Thread.sleep(waited)
                    if (!opened.get() && !failed.get() && running.get()) {
                        lastError = "لم يُفتح WebSocket خلال 15s (معلّق) | تشخيص: $summary"
                        AppLog.e(TAG, lastError!!)
                        failed.set(true)
                        ws.cancel()
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                AppLog.w(TAG, "المراقب فشل", e)
            }
        }

        try {
            // لو الاتصال نفسه فشل بدري، منستناش للأبد
            closeLatch.await(30, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        } finally {
            AppLog.i(TAG, "أُغلق الجسر بعد ${ms() / 1000}s — ↑${bytesUp.get()}B ↓${bytesDown.get()}B")
            try { ws.cancel() } catch (_: Exception) {}
            try { local.close() } catch (_: Exception) {}
        }
    }
}
