package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * قايمة عناوين (دومين أو IP، ومعاه منفذ اختياري host:port): بنحل كل واحد لكل الـ IPs بتاعته،
 * ونجرّبهم كلهم في نفس الوقت، وأول واحد يفتح اتصال TCP هو الأسرع — بيرجع "ip:port".
 */
object AddressPool {
    private const val TAG = "Pool"

    fun parse(text: String): List<String> =
        text.split("\n", ",", " ").map { it.trim() }.filter { it.isNotBlank() }.distinct()

    private fun split(entry: String, defaultPort: Int): Pair<String, Int> {
        val e = entry.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
        val i = e.lastIndexOf(':')
        return if (i > 0 && e.indexOf(':') == i) e.substring(0, i) to (e.substring(i + 1).toIntOrNull() ?: defaultPort)
        else e to defaultPort
    }

    /**
     * فحص يتأكد أن العنوان يوصل فعلاً إلى السيرفر: يرسل طلب WebSocket (مع TLS عند الحاجة)
     * ويقبل العنوان فقط إذا جاء الرد 101.
     */
    fun wsProbe(wsHost: String, path: String, tls: Boolean, sni: String, timeoutMs: Int = 5000): (Socket) -> Boolean = { raw ->
        raw.soTimeout = timeoutMs
        val s: Socket = if (tls) {
            val f = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
            (f.createSocket(raw, sni.ifBlank { wsHost }, raw.port, true) as javax.net.ssl.SSLSocket).also {
                it.startHandshake()
                // لازم الشهادة تكون لنطاقنا — بعض عناوين Cloudflare بتخدم مواقع تانية بشهادات تانية
                if (!javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(sni.ifBlank { wsHost }, it.session))
                    throw javax.net.ssl.SSLPeerUnverifiedException("certificate is not for ${sni.ifBlank { wsHost }}")
                tlsDone.set(true)
            }
        } else raw
        val req = "GET ${path.ifBlank { "/" }} HTTP/1.1\r\nHost: $wsHost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
        s.getOutputStream().apply { write(req.toByteArray()); flush() }
        val line = StringBuilder()
        val inp = s.getInputStream()
        while (line.length < 200) {
            val b = inp.read(); if (b < 0 || b == '\n'.code) break
            line.append(b.toChar())
        }
        line.contains(" 101")
    }

    /** TLS فوق اتصال قائم، مع التأكد إن الشهادة لنطاقنا (عناوين Cloudflare بتخدم مواقع كتير) */
    fun tlsWrap(raw: Socket, host: String, sni: String): Socket {
        val name = sni.ifBlank { host }
        val f = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
        return (f.createSocket(raw, name, raw.port, true) as javax.net.ssl.SSLSocket).also {
            it.startHandshake()
            if (!javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(name, it.session))
                throw javax.net.ssl.SSLPeerUnverifiedException("certificate is not for $name")
            tlsDone.set(true)
        }
    }

    /** طلب HTTP عادي؛ ينجح لو كود الرد مقبول (XHTTP بيرد 400/404 على طلب من غير جلسة = وصل للسيرفر) */
    fun httpProbe(host: String, path: String, tls: Boolean, sni: String, timeoutMs: Int = 5000,
                  accept: (Int) -> Boolean): (Socket) -> Boolean = { raw ->
        raw.soTimeout = timeoutMs
        val s = if (tls) tlsWrap(raw, host, sni) else raw
        val req = "GET ${path.ifBlank { "/" }} HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply { write(req.toByteArray()); flush() }
        val line = StringBuilder()
        val inp = s.getInputStream()
        while (line.length < 200) {
            val b = inp.read(); if (b < 0 || b == '\n'.code) break
            line.append(b.toChar())
        }
        line.split(" ").getOrNull(1)?.toIntOrNull()?.let(accept) ?: false
    }

    /**
     * أنسب فحص لنوع النقل: ws/httpupgrade → 101، xhttp → رد من Xray، grpc/tcp+TLS → شهادة نطاقنا.
     * null = مفيش فحص ممكن (Reality أو TCP من غير TLS) → أسرع اتصال TCP.
     */
    fun probeFor(network: String, security: String, host: String, path: String, sni: String): ((Socket) -> Boolean)? {
        val tls = security == "tls"
        return when {
            security == "reality" -> null
            network == "ws" || network == "httpupgrade" -> wsProbe(host, path, tls, sni)
            network == "xhttp" -> httpProbe(host, path.trimEnd('/') + "/probe", tls, sni) { it in 200..299 || it == 400 || it == 404 }
            tls -> { raw -> raw.soTimeout = 5000; tlsWrap(raw, host, sni); true }
            else -> null
        }
    }

    /**
     * زي fastest لكن بيرجّع أكتر من عنوان ناجح مرتبين بالسرعة (لحد max):
     * بعد أول نجاح بنستنى grace ms زيادة عشان نلم الباقيين.
     */
    fun ranked(entries: List<String>, defaultPort: Int, max: Int, timeoutMs: Int = 6000,
               verify: ((Socket) -> Boolean)? = null, graceMs: Long = 1500): List<String> {
        val targets = LinkedHashSet<Pair<String, Int>>()
        for (en in entries) {
            val (h, p) = split(en, defaultPort)
            try { InetAddress.getAllByName(h).filter { it.address.size == 4 }.forEach { a -> a.hostAddress?.let { targets.add(it to p) } } }
            catch (_: Exception) {}
        }
        if (targets.isEmpty()) return emptyList()
        val found = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Long>>()
        val first = CountDownLatch(1)
        val threads = CfIps.alive(targets.toList()) { it.first }.map { (ip, p) ->
            Thread {
                val ms = check(ip, p, timeoutMs, verify)
                if (ms != null) { found.add("$ip:$p" to ms); first.countDown() }
            }.apply { isDaemon = true; start() }
        }
        if (first.await(timeoutMs + (if (verify != null) 6000L else 1000L), TimeUnit.MILLISECONDS)) Thread.sleep(graceMs)
        threads.forEach { runCatching { it.interrupt() } }
        return found.sortedBy { it.second }.map { it.first }.distinct().take(max)
    }

    // ---------- 2.79: بصمة الفشل — «إزاي فشل؟» مش بس «فشل» ----------

    /** المصافحة (TLS باسمنا) عدّت في الفحص الحالي — بيتحط من wsProbe وtlsWrap على نفس الـ thread */
    private val tlsDone = ThreadLocal<Boolean>()

    /**
     * OK · DNS: الاسم ماتحلّش · TIMEOUT: مفيش رد خالص (العنوان محجوب أو واقع) · REFUSED: رفض فوري ·
     * RESET: قطع فوري عند فتح الاتصال · TLS_RESET: الاتصال اتفتح واتقطع بعد ما بعتنا الاسم (فلتر بالاسم غالباً) ·
     * TLS_TIMEOUT: الاتصال اتفتح ومفيش رد على الاسم (تجاهل بعد الاسم) · TLS_CERT: شهادة مش بتاعتنا (وسيط في السكة) ·
     * NO_UPGRADE: المصافحة عدّت باسمنا لكن الخادم ماكمّلش (وصلنا — المشكلة بعد كده) · OTHER
     */
    enum class Why { OK, DNS, TIMEOUT, REFUSED, RESET, TLS_RESET, TLS_TIMEOUT, TLS_CERT, NO_UPGRADE, OTHER }
    data class Probe(val ms: Long?, val why: Why)

    fun probe(host: String, port: Int, timeoutMs: Int, verify: ((Socket) -> Boolean)? = null): Probe {
        val t = System.nanoTime()
        val addr = try { InetAddress.getByName(host) } catch (_: Exception) { return Probe(null, Why.DNS) }
        val sock = Socket()
        try {
            try {
                tcpConnect(sock, addr.hostAddress ?: host, port, timeoutMs)
            } catch (e: Exception) {
                return Probe(null, classify(e, connect = true))
            }
            if (verify == null) return Probe((System.nanoTime() - t) / 1_000_000, Why.OK)
            tlsDone.set(false)
            return try {
                if (verify(sock)) Probe((System.nanoTime() - t) / 1_000_000, Why.OK) else Probe(null, Why.NO_UPGRADE)
            } catch (e: Exception) {
                // المصافحة عدّت والفشل جه بعدها = وصلنا لـ Cloudflare/الخادم باسمنا
                if (tlsDone.get() == true) Probe(null, Why.NO_UPGRADE) else Probe(null, classify(e, connect = false))
            }
        } finally {
            tlsDone.remove()
            runCatching { sock.close() }
        }
    }

    private fun classify(e: Throwable, connect: Boolean): Why {
        val m = (e.message ?: "").lowercase()
        return when {
            e is java.net.SocketTimeoutException -> if (connect) Why.TIMEOUT else Why.TLS_TIMEOUT
            e is javax.net.ssl.SSLPeerUnverifiedException -> Why.TLS_CERT
            e is javax.net.ssl.SSLHandshakeException && ("cert" in m || "trust" in m || "verif" in m) -> Why.TLS_CERT
            "refused" in m -> Why.REFUSED
            "reset" in m || "broken pipe" in m || "closed" in m || "eof" in m || e is java.io.EOFException ->
                if (connect) Why.RESET else Why.TLS_RESET
            "timed out" in m || "timeout" in m -> if (connect) Why.TIMEOUT else Why.TLS_TIMEOUT
            "unreachable" in m || "no route" in m -> Why.TIMEOUT
            !connect && e is javax.net.ssl.SSLException -> Why.TLS_RESET
            else -> Why.OTHER
        }
    }

    /**
     * 2.99.10: اتصال TCP وبيسجّل النتيجة في ذاكرة عناوين Cloudflare ([CfIps]) — المهلة بس هي اللي بتعلّم العنوان ميت
     * ([record] = false للمحاولة السريعة بآخر عنوان نجح: مهلتها قصيرة، فمش دليل)
     */
    fun tcpConnect(sock: Socket, ip: String, port: Int, timeoutMs: Int, record: Boolean = true) {
        val t = System.nanoTime()
        try { sock.connect(InetSocketAddress(InetAddress.getByName(ip), port), timeoutMs) }
        catch (e: java.net.SocketTimeoutException) { if (record) CfIps.bad(ip); throw e }
        CfIps.ok(ip, (System.nanoTime() - t) / 1_000_000)
    }

    /** فحص عنوان واحد: يرجّع الزمن بالملّي ثانية لو نجح، أو null */
    fun check(host: String, port: Int, timeoutMs: Int = 6000, verify: ((Socket) -> Boolean)? = null): Long? = try {
        val t = System.nanoTime()
        val ok = Socket().use { sock ->
            tcpConnect(sock, InetAddress.getByName(host).hostAddress ?: host, port, timeoutMs)
            verify?.invoke(sock) ?: true
        }
        if (ok) (System.nanoTime() - t) / 1_000_000 else null
    } catch (_: Exception) { null }

    val CF_V4 = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18",
        "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17",
        "162.158.0.0/15", "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22"
    )

    fun v4(ip: String): Long? = ip.split('.').takeIf { it.size == 4 }
        ?.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
        ?.fold(0L) { acc, n -> (acc shl 8) or n.toLong() }

    /** عناوين عشوائية من نطاقات Cloudflare (بوزن حسب حجم كل نطاق) */
    fun randomCloudflare(n: Int, rnd: java.util.Random = java.util.Random()): List<String> {
        val ranges = CF_V4.map { c -> val (b, bits) = c.split('/'); v4(b)!! to (1L shl (32 - bits.toInt())) }
        val total = ranges.sumOf { it.second }
        val out = LinkedHashSet<String>()
        var guard = 0
        while (out.size < n && guard++ < n * 20) {
            var r = (rnd.nextDouble() * total).toLong()
            val (base, size) = ranges.first { (_, sz) -> (r < sz).also { if (!it) r -= sz } }
            val ip = base + 1 + (rnd.nextDouble() * (size - 2)).toLong()
            val last = (ip and 0xFF).toInt()
            if (last == 0 || last == 255) continue
            out += "${ip shr 24 and 0xFF}.${ip shr 16 and 0xFF}.${ip shr 8 and 0xFF}.$last"
        }
        return out.toList()
    }

    /** هل العنوان عنوان Cloudflare (IP في نطاقاتها أو من قايمة النطاقات المعروفة اللي ورا Cloudflare)؟ */
    fun isCloudflare(addr: String): Boolean {
        val a = addr.trim().substringBefore(':').lowercase()
        if (a in DEFAULT_HOSTS) return true
        val ip = v4(a) ?: return false
        return CF_V4.any { c ->
            val (base, bits) = c.split('/')
            val b = v4(base)!!; val mask = (-1L shl (32 - bits.toInt())) and 0xFFFFFFFFL
            (ip and mask) == (b and mask)
        }
    }

    fun fastest(entries: List<String>, defaultPort: Int, timeoutMs: Int = 6000,
                verify: ((Socket) -> Boolean)? = null): String? {
        val targets = LinkedHashSet<Pair<String, Int>>()
        for (en in entries) {
            val (h, p) = split(en, defaultPort)
            try {
                InetAddress.getAllByName(h).filter { it.address.size == 4 }
                    .forEach { a -> a.hostAddress?.let { targets.add(it to p) } }
            } catch (_: Exception) { AppLog.w(TAG, "تعذّر حلّ $h") }
        }
        if (targets.isEmpty()) return null
        // 2.99.10: الميت على الشبكة دي بيتشال، وآخر عنوان نجح بيتجرّب الأول لوحده (أسرع من انتظار الكل)
        val list = CfIps.alive(targets.toList()) { it.first }
        for (g in CfIps.recentGood(list.map { it.first }).take(2)) {
            val (ip, p) = list.first { it.first == g }
            val t = System.nanoTime()
            val ok = try {
                Socket().use { sock -> tcpConnect(sock, ip, p, 3000, record = false); verify?.invoke(sock) ?: true }
            } catch (_: Exception) { false }
            if (ok) {
                AppLog.i(TAG, "آخر عنوان نجح على هذه الشبكة: $ip:$p في ${(System.nanoTime() - t) / 1_000_000}ms")
                return "$ip:$p"
            }
        }
        AppLog.i(TAG, "جارٍ تجربة ${list.size} عنواناً بالتوازي")
        val winner = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val threads = list.map { (ip, p) ->
            Thread {
                try {
                    val t = System.nanoTime()
                    val ok = Socket().use { sock ->
                        tcpConnect(sock, ip, p, timeoutMs)
                        verify?.invoke(sock) ?: true
                    }
                    if (ok && winner.compareAndSet(null, "$ip:$p")) {
                        AppLog.i(TAG, "الأسرع: $ip:$p في ${(System.nanoTime() - t) / 1_000_000}ms")
                        latch.countDown()
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
        }
        latch.await(timeoutMs + (if (verify != null) 6000L else 1000L), TimeUnit.MILLISECONDS)
        threads.forEach { runCatching { it.interrupt() } }
        return winner.get()
    }

    /**
     * 2.99.92 (#172): كل عنوان في القايمة ← الـ IPv4 بتاعته، كلهم مع بعض (كان واحد ورا التاني — 40 اسم = 40 استعلام DNS متتالي).
     * الاسم اللي ماتحلّش خلال [timeoutMs] بيرجع فاضي.
     */
    fun resolveAll(entries: List<String>, timeoutMs: Long = 3000): Map<String, List<String>> {
        val out = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        val ts = entries.distinct().map { e ->
            Thread {
                val h = split(e, 0).first
                out[e] = runCatching { InetAddress.getAllByName(h).filter { it.address.size == 4 }.mapNotNull { it.hostAddress } }.getOrDefault(emptyList())
            }.apply { isDaemon = true; start() }
        }
        val end = System.currentTimeMillis() + timeoutMs
        ts.forEach { it.join(maxOf(1, end - System.currentTimeMillis())) }
        return entries.distinct().associateWith { out[it].orEmpty() }
    }

    /**
     * 2.99.92 (#172): الاتصال بالعناوين الاحتياطية على مراحل ([BackupPlan.stages]): آخر 3 نجحوا على الشبكة دي ← لحد 8 ← الكل.
     * [extra] = عناوين Cloudflare اللي اشتغلت على الشبكة دي (مش لازم تكون في القايمة — أي عنوان Cloudflare بيوصل لخادمك).
     * بيرجّع "ip:port" لأسرع عنوان بيوصل فعلاً (بفحص [verify])، أو null.
     */
    fun staged(entries: List<String>, defaultPort: Int, verify: ((Socket) -> Boolean)?, extra: List<String> = emptyList()): String? {
        val res = resolveAll(entries)
        val targets = LinkedHashSet<Pair<String, Int>>()
        for (e in entries) { val p = split(e, defaultPort).second; res[e].orEmpty().forEach { targets.add(it to p) } }
        extra.filter { v4(it) != null }.forEach { targets.add(it to defaultPort) }
        if (targets.isEmpty()) { AppLog.w(TAG, "لم يُحلّ أي عنوان"); return null }
        val now = System.currentTimeMillis()
        val stages = BackupPlan.stages(targets.toList(), { it.first }, CfIps.info(targets.map { it.first }), now)
        val waits = listOf(3000, 5000, 6000)
        for ((i, st) in stages.withIndex()) {
            AppLog.i(TAG, "العناوين الاحتياطية — المرحلة ${i + 1} من ${stages.size}: ${st.size} عنوان")
            race(st, waits[minOf(i, waits.size - 1)], verify)?.let { return it }
        }
        return null
    }

    /** كل [list] مع بعض، وأول واحد يوصل فعلاً بيكسب */
    private fun race(list: List<Pair<String, Int>>, timeoutMs: Int, verify: ((Socket) -> Boolean)?): String? {
        val winner = AtomicReference<String?>(null)
        val done = CountDownLatch(list.size)
        val won = CountDownLatch(1)
        val threads = list.map { (ip, p) ->
            Thread {
                try {
                    val t = System.nanoTime()
                    val ok = Socket().use { sock -> tcpConnect(sock, ip, p, timeoutMs); verify?.invoke(sock) ?: true }
                    if (ok && winner.compareAndSet(null, "$ip:$p")) {
                        AppLog.i(TAG, "الأسرع: $ip:$p في ${(System.nanoTime() - t) / 1_000_000}ms"); won.countDown()
                    }
                } catch (_: Exception) {} finally { done.countDown() }
            }.apply { isDaemon = true; start() }
        }
        val end = System.currentTimeMillis() + timeoutMs + (if (verify != null) 6000L else 1000L)
        while (winner.get() == null && done.count > 0 && System.currentTimeMillis() < end) won.await(100, TimeUnit.MILLISECONDS)
        threads.forEach { runCatching { it.interrupt() } }
        return winner.get()
    }

    /** القايمة الافتراضية اللي بعتها المستخدم — «فحص العناوين» بيجرّبها كلها */
    val DEFAULT_HOSTS = listOf(
        "www.payfort.com", "checkout.payfort.com", "notifications.payfort.com", "stgfort.payfort.com",
        "www.speedtest.net", "digital.gov.eg", "mcit.gov.eg", "traffic.moi.gov.eg", "moe.gov.eg", "ekb.eg",
        "nagwa.com", "v.whatsapp.net", "whatsapp.net", "c.whatsapp.net", "eservice.incometax.gov.eg",
        "mohesr.gov.eg", "www.nccm.gov.eg", "m.youtube.com", "viber.com", "spotify.com", "deezer.com",
        "napster.com", "soundcloud.com", "zoom.com", "wikipedia.org", "twitter.com", "wechat.com",
        "instagram.com", "google.com", "skype.com", "line.com", "snapchat.com", "linkedin.com", "tiktok.com",
        "viskit.com", "likee.com", "pinterest.com", "apple.com", "flickr.com", "netflix.com", "hulu.com",
        "iflix.com", "fast.com", "bein.com", "amazon.com", "admission.study-in-egypt.gov.eg", "google.com.eg",
        "www.eehc.gov.eg", "www.eta.gov.eg", "www.capmas.gov.eg", "mped.gov.eg", "www.egyptair.com",
        "eg.usembassy.gov", "www.nbe.com.eg", "www.britishcouncil.org.eg", "egypt.un.org", "mota.gov.eg",
        "www.mcsd.com.eg", "eui.edu.eg", "misrins.com.eg", "www.egx.com.eg", "www.egyptgas.com.eg",
        "www.hesas.eg", "nmisr.journals.ekb.eg", "www.gafi.gov.eg", "www.cabinet.gov.eg",
        "www.petroleum.gov.eg", "pfi.com.eg", "www.tamwin.com.eg", "signup.di.gov.eg"
    )
}
