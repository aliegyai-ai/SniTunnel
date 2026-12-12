package com.redteam.snitunnel.net

import com.redteam.snitunnel.describe
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** متغيرات البايلود — مشتركة بين الجسر الحقيقي والمعمل */
object PayloadTokens {
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"

    /** الرمز ← شرحه (للأزرار والمدقق) */
    val KNOWN = linkedMapOf(
        "[crlf]" to "سطر جديد (\\r\\n)",
        "[host]" to "SSH Host",
        "[port]" to "SSH Port",
        "[host_port]" to "host:port",
        "[sni]" to "SNI",
        "[ua]" to "User-Agent متصفح",
        "[split]" to "تقسيم الإرسال لجزأين",
        "[cr]" to "\\r",
        "[lf]" to "\\n"
    )

    fun expand(payload: String, host: String, port: Int, sni: String): String = payload
        .replace("[host_port]", "$host:$port")
        .replace("[host]", host)
        .replace("[port]", port.toString())
        .replace("[sni]", sni)
        .replace("[crlf]", "\r\n")
        .replace("[cr]", "\r")
        .replace("[lf]", "\n")
        .replace("[ua]", UA)

    fun parts(expanded: String): List<String> = expanded.split("[split]").filter { it.isNotEmpty() }
}

/** نتيجة مرحلة واحدة في اختبار المعمل */
data class LabStep(val name: String, val ms: Long, val ok: Boolean, val detail: String)

data class LabResult(
    val ok: Boolean,
    val steps: List<LabStep>,
    val status: String?,
    val headers: String?,
    val sshBanner: String?,
    val error: String?,
    val totalMs: Long
) {
    val code: Int? get() = status?.split(" ")?.getOrNull(1)?.toIntOrNull()
}

/** إعداد اختبار واحد (نفس معنى خانات SSH + Payload في Server Profile) */
data class LabConfig(
    val host: String,
    val port: Int,
    /** host:port — يُستخدم فقط لو useProxy */
    val proxy: String,
    val useProxy: Boolean,
    val usePayload: Boolean,
    val useTls: Boolean,
    val sni: String,
    val tlsVersion: String,
    val payload: String,
    val proxyUser: String = "",
    val proxyPass: String = ""
) {
    val target: Pair<String, Int>
        get() {
            val p = proxy.trim()
            if (!useProxy || p.isEmpty()) return host to port
            val i = p.lastIndexOf(':')
            val pp = if (i > 0) p.substring(i + 1).toIntOrNull() else null
            return if (pp != null) p.substring(0, i) to pp else p to port
        }
}

/**
 * معمل البايلود: نفس خطوات PayloadSshBridge لكن بيسجّل كل مرحلة ووقتها،
 * وبيرجّع رد السيرفر كامل، وفي الآخر بيتأكد إن اللي بعد الرد هو SSH فعلاً (SSH-2.0-…).
 */
object PayloadLab {
    private const val CONNECT_TIMEOUT = 6000
    private const val READ_TIMEOUT = 10000
    private const val BANNER_TIMEOUT = 5000

    fun run(c: LabConfig, protector: Protector? = null): LabResult {
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        val steps = mutableListOf<LabStep>()
        var status: String? = null
        var headers: String? = null
        var sock: Socket? = null
        try {
            val (tHost, tPort) = c.target
            // 1) DNS + TCP
            val addrs = try {
                InetAddress.getAllByName(tHost).sortedBy { if (it.address.size == 4) 0 else 1 }.take(3)
            } catch (e: Exception) {
                steps += LabStep("DNS", ms(), false, "تعذّر حل العنوان $tHost")
                throw e
            }
            var raw: Socket? = null
            var lastErr: Exception? = null
            for (a in addrs) {
                val s = Socket()
                try {
                    protector?.protect(s)
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(a, tPort), CONNECT_TIMEOUT)
                    raw = s
                    steps += LabStep("TCP", ms(), true, "${a.hostAddress}:$tPort")
                    break
                } catch (e: Exception) {
                    lastErr = e
                    try { s.close() } catch (_: Exception) {}
                }
            }
            if (raw == null) {
                steps += LabStep("TCP", ms(), false, "لا يستجيب $tHost:$tPort (${lastErr?.javaClass?.simpleName ?: "timeout"})")
                throw IOException("TCP connect failed", lastErr)
            }
            raw.soTimeout = READ_TIMEOUT
            sock = raw
            var extra = ByteArray(0)

            val expanded = PayloadTokens.expand(c.payload, c.host, c.port, c.sni)
            val viaProxy = c.useProxy && c.proxy.isNotBlank()

            // 2) مرحلة البروكسي (قبل TLS)
            if (viaProxy) {
                val parts = if (c.usePayload) PayloadTokens.parts(withAuth(expanded, c))
                    else listOf(withAuth("CONNECT ${c.host}:${c.port} HTTP/1.1\r\nHost: ${c.host}:${c.port}\r\n\r\n", c))
                val r = exchange(sock, parts, steps, ::ms, "Proxy") { l, h -> status = l; headers = h }
                status = r.first; headers = r.second; extra = r.third
            }

            // 3) TLS
            if (c.useTls) {
                val f = SniSSLSocketFactory(spoofedSni = c.sni.ifBlank { c.host }, trustAll = true)
                val ssl = f.createSocket(sock, tHost, tPort, true) as javax.net.ssl.SSLSocket
                if (c.tlsVersion == "TLSv1.2" || c.tlsVersion == "TLSv1.3")
                    try { ssl.enabledProtocols = arrayOf(c.tlsVersion) } catch (_: Exception) {}
                ssl.soTimeout = READ_TIMEOUT
                try {
                    ssl.startHandshake()
                } catch (e: Exception) {
                    steps += LabStep("TLS", ms(), false, "فشل المصافحة بـ SNI ${c.sni}: ${e.javaClass.simpleName}")
                    throw e
                }
                steps += LabStep("TLS", ms(), true, "${ssl.session.protocol} · SNI ${c.sni.ifBlank { c.host }}")
                sock = ssl
            }

            // 4) البايلود (بعد TLS لو مفيش بروكسي)
            if (c.usePayload && !viaProxy) {
                val r = exchange(sock, PayloadTokens.parts(expanded), steps, ::ms, "Payload") { l, h -> status = l; headers = h }
                status = r.first; headers = r.second; extra = r.third
            }

            // 5) بانر SSH = الطريق مفتوح لحد السيرفر فعلاً
            val banner = readBanner(sock, extra)
            return if (banner != null && banner.startsWith("SSH-")) {
                steps += LabStep("SSH", ms(), true, banner)
                LabResult(true, steps, status, headers, banner, null, ms())
            } else {
                steps += LabStep("SSH", ms(), false,
                    if (banner.isNullOrEmpty()) "لم يصل بانر SSH — الطلب لم يُوجَّه إلى خادم SSH"
                    else "وصل رد غير SSH: ${banner.take(60)}")
                LabResult(false, steps, status, headers, null, "No SSH banner", ms())
            }
        } catch (e: Exception) {
            return LabResult(false, steps, status, headers, null, e.describe(), ms())
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    private fun withAuth(req: String, c: LabConfig): String {
        if (c.proxyUser.isEmpty()) return req
        val token = android.util.Base64.encodeToString("${c.proxyUser}:${c.proxyPass}".toByteArray(), android.util.Base64.NO_WRAP)
        val eol = req.indexOf("\r\n")
        return if (eol > 0) req.substring(0, eol + 2) + "Proxy-Authorization: Basic $token\r\n" + req.substring(eol + 2) else req
    }

    /** يبعت الأجزاء ويقرا الرد/الردود. يرجّع (السطر الأول، الهيدرز، البايتات الزيادة) */
    private fun exchange(
        sock: Socket, parts: List<String>, steps: MutableList<LabStep>, ms: () -> Long, label: String,
        record: (String, String) -> Unit
    ): Triple<String, String, ByteArray> {
        val out = sock.getOutputStream()
        parts.forEachIndexed { i, p ->
            out.write(p.toByteArray(Charsets.ISO_8859_1)); out.flush()
            if (i < parts.size - 1) Thread.sleep(200)
        }
        steps += LabStep("$label sent", ms(), true, "${parts.sumOf { it.length }} bytes" +
            if (parts.size > 1) " · ${parts.size} parts" else "")
        val ins = sock.getInputStream()
        var pending = ByteArray(0)
        var allHeaders = StringBuilder()
        var n = 0
        while (true) {
            val (h, rest) = try { readHeaders(ins, pending) } catch (e: Exception) {
                steps += LabStep("$label response", ms(), false, when (e) {
                    is SocketTimeoutException -> "لم يرد السيرفر خلال ${READ_TIMEOUT / 1000} ثوانٍ"
                    else -> e.message ?: e.javaClass.simpleName
                })
                throw e
            }
            n++
            val line = h.substringBefore("\r\n").trim()
            if (allHeaders.isNotEmpty()) allHeaders.append("\n\n")
            allHeaders.append(h)
            val code = line.split(" ").getOrNull(1)?.toIntOrNull()
            val good = code != null && (code == 101 || code in 200..299)
            record(line, allHeaders.toString())
            steps += LabStep(if (n > 1) "$label response #$n" else "$label response", ms(), good, line.ifEmpty { "(رد فارغ)" })
            if (!good) throw IOException("Rejected: $line")
            if (rest.size >= 5 && String(rest, 0, 5, Charsets.ISO_8859_1) == "HTTP/") { pending = rest; continue }
            return Triple(line, allHeaders.toString(), rest)
        }
    }

    private fun readHeaders(ins: InputStream, initial: ByteArray): Pair<String, ByteArray> {
        val buf = ByteArrayOutputStream(); buf.write(initial)
        val tmp = ByteArray(4096)
        while (true) {
            val d = buf.toByteArray()
            val end = indexOf(d)
            if (end >= 0) return String(d, 0, end, Charsets.ISO_8859_1) to d.copyOfRange(end + 4, d.size)
            if (d.size > 32 * 1024) throw IOException("Response headers too long | رد طويل بدون نهاية")
            val r = ins.read(tmp)
            if (r < 0) throw IOException(if (d.isEmpty()) "Server closed without response | أغلق السيرفر الاتصال دون رد"
                else "Closed mid-response: ${String(d, Charsets.ISO_8859_1).take(60)}")
            buf.write(tmp, 0, r)
        }
    }

    private fun indexOf(d: ByteArray): Int {
        for (i in 0..d.size - 4) if (d[i] == 13.toByte() && d[i + 1] == 10.toByte() && d[i + 2] == 13.toByte() && d[i + 3] == 10.toByte()) return i
        return -1
    }

    private fun readBanner(sock: Socket, extra: ByteArray): String? {
        val buf = ByteArrayOutputStream(); buf.write(extra)
        sock.soTimeout = BANNER_TIMEOUT
        val tmp = ByteArray(512)
        try {
            while (buf.size() < 255 && !buf.toString("ISO-8859-1").contains("\n")) {
                val r = sock.getInputStream().read(tmp)
                if (r < 0) break
                buf.write(tmp, 0, r)
            }
        } catch (_: Exception) {}
        return buf.toString("ISO-8859-1").lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    // ───────────────────────── المدقق ─────────────────────────

    enum class Level { ERROR, WARN, INFO }
    data class Issue(val level: Level, val text: String)

    fun validate(c: LabConfig): List<Issue> {
        val out = mutableListOf<Issue>()
        val p = c.payload
        if (!c.usePayload) return out
        if (p.isBlank()) return listOf(Issue(Level.ERROR, "البايلود فارغ."))
        Regex("\\[[a-z_]+]").findAll(p).map { it.value }.distinct()
            .filter { it !in PayloadTokens.KNOWN }
            .forEach { out += Issue(Level.ERROR, "رمز غير معروف: $it") }
        val exp = PayloadTokens.expand(p, c.host, c.port, c.sni)
        val parts = PayloadTokens.parts(exp)
        parts.forEachIndexed { i, part ->
            val label = if (parts.size > 1) "الجزء ${i + 1}: " else ""
            val first = part.substringBefore("\r\n")
            if (!Regex("^[A-Z-]+ \\S+ HTTP/1\\.[01]$").matches(first))
                out += Issue(Level.WARN, "${label}السطر الأول ليس بصيغة «METHOD /path HTTP/1.1».")
            if (!part.endsWith("\r\n\r\n"))
                out += Issue(Level.ERROR, "${label}يجب أن ينتهي الطلب بـ [crlf][crlf]، وإلا ينتظر السيرفر بقية الطلب.")
            if (!Regex("(?im)^host:").containsMatchIn(part))
                out += Issue(Level.WARN, "${label}لا يوجد سطر Host.")
        }
        val last = parts.lastOrNull().orEmpty()
        val method = last.substringBefore(' ')
        if (method != "CONNECT" && !Regex("(?im)^upgrade:\\s*websocket").containsMatchIn(last))
            out += Issue(Level.WARN, "الطلب الأخير بدون «Upgrade: websocket» — خوادم WebSocket وCloudflare تحتاجه.")
        if (method == "CONNECT" && !c.useProxy)
            out += Issue(Level.WARN, "CONNECT يُستخدم عادةً مع HTTP Proxy فقط.")
        if (c.useTls && !c.useProxy) {
            val hostHdr = Regex("(?im)^host:\\s*([^\\r\\n:]+)").findAll(last).lastOrNull()?.groupValues?.get(1)?.trim()
            if (hostHdr != null && c.sni.isNotBlank() && !hostHdr.equals(c.sni, true))
                out += Issue(Level.WARN, "Host ($hostHdr) مختلف عن SNI (${c.sni}) — Cloudflare غالباً يرفض ذلك (403/421).")
        }
        if (parts.size > 1) out += Issue(Level.INFO, "سيُرسل البايلود على ${parts.size} أجزاء بفاصل 200ms.")
        return out
    }

    // ───────────────────────── القوالب ─────────────────────────

    data class Template(val name: String, val body: String, val desc: String)

    val TEMPLATES = listOf(
        Template("WebSocket", "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
            "الأبسط. يعمل مع Cloudflare على 80 و443."),
        Template("WebSocket Full", "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]",
            "مثل السابق مع هيدرز متصفح كاملة — أقرب لحركة المرور العادية."),
        Template("Speedtest Split", "GET /cdn-cgi/trace HTTP/1.1[crlf]Host: Www.speedtest.net[crlf]Connection: Keep-Alive[crlf][crlf]GET-RAY / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
            "يبدأ بطلب لموقع آخر ثم طلب WebSocket في نفس الإرسال."),
        Template("CONNECT", "CONNECT [host_port] HTTP/1.1[crlf]Host: [host_port][crlf][crlf]",
            "لوضع HTTP Proxy: يطلب من البروكسي فتح نفق إلى السيرفر.")
    )

    /** بورتات Cloudflare المدعومة */
    val CF_HTTP_PORTS = listOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
    /** 8443 في الآخر: على سيرفرنا Caddy ماسكها (vpn.)، فغالباً مش هتشتغل مع الدومين الأساسي */
    val CF_TLS_PORTS = listOf(443, 2053, 2083, 2087, 2096, 8443)
}
