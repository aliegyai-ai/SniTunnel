package com.redteam.snitunnel.net.payload

import com.redteam.snitunnel.net.Protector
import com.redteam.snitunnel.net.SniSSLSocketFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket

/** مرحلة واحدة في الخط الزمني: الاسم، الوقت من البداية (ms)، نجح؟، تفاصيل */
data class Phase(val name: String, val atMs: Long, val ok: Boolean, val detail: String = "")

/** تصنيف إزاي انتهى الاتصال — ده اللي بيقول مين قطع */
enum class Outcome {
    REACHED_SSH,     // وصل بانر SSH — الطريق كامل يعمل ✓
    HTTP_OK,         // رد HTTP 1xx/2xx بس لا يوجد بانر (مثلاً بروكسي من غير SSH ورا)
    REJECTED,        // الخادم/Cloudflare رد برفض (4xx/5xx)
    CF_ERROR,        // Cloudflare رد 52x — مش واصل لخادمك
    CARRIER_PAGE,    // صفحة المشغّل (فودافون) — الطلب اتخطف
    RESET,           // أُغلق الاتصال فجأة — غالباً المشغّل قطعه
    TIMEOUT,         // محدش رد — الطلب ضاع
    TLS_FAIL,        // فشلت مصافحة TLS
    TCP_FAIL,        // لا يوجد اتصال من الأساس
    DNS_FAIL,        // تعذّر حل الاسم
    ERROR            // سبب تاني
}

data class EngineResult(
    val outcome: Outcome,
    val phases: List<Phase>,
    val status: String?,       // أول سطر في آخر رد HTTP
    val headers: String?,      // كل الترويسات
    val sshBanner: String?,
    val body: String?,         // أول جزء من جسم الرد (لو لا يوجد بانر SSH)
    val connectedAddr: String?,
    val totalMs: Long,
    val error: String?
) {
    val ok get() = outcome == Outcome.REACHED_SSH
    val code: Int? get() = status?.split(" ")?.getOrNull(1)?.toIntOrNull()
    /** سطر عربي قصير بيلخّص النتيجة */
    val verdict: String get() = when (outcome) {
        Outcome.REACHED_SSH -> "وصل لخادمك ✓ (بانر SSH)"
        Outcome.HTTP_OK -> "رد HTTP ${code ?: ""} لكن بلا لافتة SSH"
        Outcome.REJECTED -> "رفض الطلب (${code ?: status ?: "?"})"
        Outcome.CF_ERROR -> "Cloudflare رد ${code ?: "52x"} — غير واصل إلى خادمك"
        Outcome.CARRIER_PAGE -> "صفحة المشغّل — اختُطف الطلب"
        Outcome.RESET -> "أُغلق الاتصال فجأة — غالباً المشغّل قطعه"
        Outcome.TIMEOUT -> "لا يوجد رد — الطلب ضاع (timeout)"
        Outcome.TLS_FAIL -> "فشلت مصافحة TLS"
        Outcome.TCP_FAIL -> "لا يوجد اتصال TCP"
        Outcome.DNS_FAIL -> "تعذّر حل الاسم"
        Outcome.ERROR -> "خطأ: ${error ?: "غير معروف"}"
    }
}

/**
 * طلب واحد عند الورشة: نفس خطوات الجسر الحقيقي (TCP → بروكسي → TLS → بايلود → بانر SSH)
 * بس بيسجّل وقت كل مرحلة ويصنّف إزاي انتهى. بيستخدمه Repeater وIntruder.
 */
class PayloadEngine(
    private val protector: Protector? = null,
    private val connectTimeoutMs: Int = 6000,
    private val readTimeoutMs: Int = 10000,
    private val bannerTimeoutMs: Int = 5000
) {
    data class Request(
        val tcpHost: String, val tcpPort: Int,   // العنوان الذي بنتصل بيه فعلاً (Cloudflare أو البروكسي)
        val sshHost: String, val sshPort: Int,    // خادمك (قيمة [host]/[port])
        val payload: String,
        val useProxy: Boolean,
        val useTls: Boolean,
        val sni: String,
        val tlsVersion: String = "",
        val proxyUser: String = "",
        val proxyPass: String = "",
        val rotateIndex: Int? = null
    )

    fun run(req: Request): EngineResult {
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        val phases = ArrayList<Phase>()
        var status: String? = null
        var headers: String? = null
        var connectedAddr: String? = null
        var sock: Socket? = null

        try {
            // 1) DNS
            val addrs = try {
                InetAddress.getAllByName(req.tcpHost).sortedBy { if (it.address.size == 4) 0 else 1 }.take(3)
            } catch (e: Exception) {
                phases += Phase("DNS", ms(), false, "تعذّر حل ${req.tcpHost}")
                return EngineResult(Outcome.DNS_FAIL, phases, null, null, null, null, null, ms(), e.message)
            }
            phases += Phase("DNS", ms(), true, "${addrs.size} عنوان")

            // 2) TCP
            var raw: Socket? = null; var tcpErr: Exception? = null
            for (a in addrs) {
                val s = Socket()
                try {
                    protector?.protect(s); s.tcpNoDelay = true
                    s.connect(InetSocketAddress(a, req.tcpPort), connectTimeoutMs)
                    raw = s; connectedAddr = "${a.hostAddress}:${req.tcpPort}"
                    break
                } catch (e: Exception) { tcpErr = e; try { s.close() } catch (_: Exception) {} }
            }
            if (raw == null) {
                phases += Phase("TCP", ms(), false, "لا يستجيب ${req.tcpHost}:${req.tcpPort}")
                val oc = if (tcpErr is SocketTimeoutException) Outcome.TIMEOUT else Outcome.TCP_FAIL
                return EngineResult(oc, phases, null, null, null, null, connectedAddr, ms(), tcpErr?.message)
            }
            raw.soTimeout = readTimeoutMs
            sock = raw
            phases += Phase("TCP", ms(), true, connectedAddr ?: "")
            var extra = ByteArray(0)

            val env = PayloadScript.Env(req.sshHost, req.sshPort, req.sni.ifBlank { req.sshHost })
            val proxyAuth: (String) -> String = { s -> addProxyAuth(s, req) }

            // 3) البايلود/CONNECT قبل TLS (وضع البروكسي)
            if (req.useProxy) {
                val compiled = if (req.payload.isNotBlank())
                    PayloadScript.compile(req.payload, env, proxyAuth, req.rotateIndex)
                else PayloadScript.compile(
                    "CONNECT [host_port] [protocol][crlf][crlf]", env, proxyAuth, req.rotateIndex)
                val r = exchange(sock, compiled, phases, ::ms, "Proxy") { l, h -> status = l; headers = h }
                    ?: return classifyNoReply(phases, status, headers, connectedAddr, ms())
                status = r.first; headers = r.second; extra = r.third
            }

            // 4) TLS
            if (req.useTls) {
                try {
                    val f = SniSSLSocketFactory(spoofedSni = req.sni.ifBlank { req.sshHost }, trustAll = true)
                    val ssl = f.createSocket(sock, req.tcpHost, req.tcpPort, true) as SSLSocket
                    if (req.tlsVersion == "TLSv1.2" || req.tlsVersion == "TLSv1.3")
                        try { ssl.enabledProtocols = arrayOf(req.tlsVersion) } catch (_: Exception) {}
                    ssl.soTimeout = readTimeoutMs
                    ssl.startHandshake()
                    phases += Phase("TLS", ms(), true, "${ssl.session.protocol} · SNI ${req.sni.ifBlank { req.sshHost }}")
                    sock = ssl
                } catch (e: Exception) {
                    phases += Phase("TLS", ms(), false, "SNI ${req.sni}: ${e.javaClass.simpleName}")
                    return EngineResult(Outcome.TLS_FAIL, phases, status, headers, null, null, connectedAddr, ms(), e.message)
                }
            }

            // 5) البايلود بعد TLS (من غير بروكسي)
            if (!req.useProxy && req.payload.isNotBlank()) {
                val compiled = PayloadScript.compile(req.payload, env, { it }, req.rotateIndex)
                val r = exchange(sock, compiled, phases, ::ms, "Payload") { l, h -> status = l; headers = h }
                    ?: return classifyNoReply(phases, status, headers, connectedAddr, ms())
                status = r.first; headers = r.second; extra = r.third
            }

            // 6) بانر SSH
            val banner = readBanner(sock, extra)
            if (banner != null && banner.startsWith("SSH-")) {
                phases += Phase("SSH", ms(), true, banner)
                return EngineResult(Outcome.REACHED_SSH, phases, status, headers, banner, null, connectedAddr, ms(), null)
            }
            // مفيش بانر: نصنّف حسب آخر رد HTTP
            phases += Phase("SSH", ms(), false,
                if (banner.isNullOrEmpty()) "لا يوجد بانر SSH" else "ردّ ليس SSH: ${banner.take(50)}")
            // لو وصلنا هنا يبقى آخر رد HTTP كان 1xx/2xx (وإلا كان رمى)، بس مفيش بانر SSH وراه
            return EngineResult(Outcome.HTTP_OK, phases, status, headers, null, banner, connectedAddr, ms(), null)

        } catch (e: Exception) {
            return classifyException(e, phases, status, headers, connectedAddr, ms())
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    private fun addProxyAuth(req: String, r: Request): String {
        if (r.proxyUser.isEmpty()) return req
        val token = base64("${r.proxyUser}:${r.proxyPass}".toByteArray(Charsets.UTF_8))
        val eol = req.indexOf("\r\n")
        return if (eol > 0) req.substring(0, eol + 2) + "Proxy-Authorization: Basic $token\r\n" + req.substring(eol + 2) else req
    }

    /** Base64 بسيط (java.util.Base64 محتاج أندرويد 8، والتطبيق بيدعم من 7) */
    private fun base64(b: ByteArray): String {
        val t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder()
        var i = 0
        while (i < b.size) {
            val n = (b[i].toInt() and 0xff shl 16) or
                ((if (i + 1 < b.size) b[i + 1].toInt() and 0xff else 0) shl 8) or
                (if (i + 2 < b.size) b[i + 2].toInt() and 0xff else 0)
            sb.append(t[n shr 18 and 63]).append(t[n shr 12 and 63])
            sb.append(if (i + 1 < b.size) t[n shr 6 and 63] else '=')
            sb.append(if (i + 2 < b.size) t[n and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    /** بيبعت الحتت (بانتظارها) ويقرا الرد/الردود. null = اتقفل من غير رد (نصنّفه برّه) */
    private fun exchange(
        sock: Socket, compiled: PayloadScript.Compiled, phases: MutableList<Phase>, ms: () -> Long, label: String,
        record: (String, String) -> Unit
    ): Triple<String, String, ByteArray>? {
        val out = sock.getOutputStream()
        for (seg in compiled.segments) {
            if (seg.delayBeforeMs > 0) Thread.sleep(seg.delayBeforeMs)
            out.write(seg.bytes); out.flush()
        }
        val parts = compiled.segments.size
        phases += Phase("$label →", ms(), true, "${compiled.totalBytes}B" + if (parts > 1) " · $parts جزء" else "")

        val expected = PayloadScript.countRequests(compiled.text)
        var n = 0
        val r = try {
            HttpReader.readResponses(sock.getInputStream(), expected,
                setTimeout = { ms -> val old = sock.soTimeout; sock.soTimeout = ms; old }) { line, h, good ->
                n++
                record(line, h)
                phases += Phase(if (n > 1) "$label ←#$n" else "$label ←", ms(), good, line.ifEmpty { "(فارغ)" })
            }
        } catch (e: HttpReader.Rejected) {
            throw HttpRejected(e.line, e.header, e.rest)
        } catch (e: Exception) {
            phases += Phase("$label ←", ms(), false, when (e) {
                is SocketTimeoutException -> "لا يوجد رد خلال ${readTimeoutMs / 1000}ث"
                else -> e.message ?: e.javaClass.simpleName
            })
            throw e
        }
        return Triple(r.lastLine, r.allHeaders, r.rest)
    }

    private class HttpRejected(val line: String, val header: String, val rest: ByteArray) : IOException(line)

    private fun classifyException(e: Exception, phases: List<Phase>, status: String?, headers: String?, addr: String?, ms: Long): EngineResult {
        if (e is HttpRejected) {
            val code = e.line.split(" ").getOrNull(1)?.toIntOrNull()
            val body = String(e.rest, Charsets.ISO_8859_1).take(300)
            val oc = when {
                code != null && code in 520..530 -> Outcome.CF_ERROR
                isCarrierPage(e.header + body) -> Outcome.CARRIER_PAGE
                else -> Outcome.REJECTED
            }
            return EngineResult(oc, phases, e.line, e.header.ifEmpty { headers ?: "" }, null, body, addr, ms, e.line)
        }
        val oc = when (e) {
            is SocketTimeoutException -> Outcome.TIMEOUT
            else -> if (isReset(e)) Outcome.RESET else Outcome.ERROR
        }
        return EngineResult(oc, phases, status, headers, null, null, addr, ms, e.message ?: e.javaClass.simpleName)
    }

    private fun classifyNoReply(phases: List<Phase>, status: String?, headers: String?, addr: String?, ms: Long) =
        EngineResult(Outcome.TIMEOUT, phases, status, headers, null, null, addr, ms, "no reply")

    private fun isReset(e: Throwable): Boolean {
        val m = (e.message ?: "").lowercase()
        return "reset" in m || "broken pipe" in m || "epipe" in m || "econnreset" in m || "closed" in m
    }

    private fun isCarrierPage(text: String): Boolean {
        val t = text.lowercase()
        return listOf("vodafone", "etisalat", "orange", "we ", "tedata", "quota", "الباقة", "استنفد", "رصيد",
            "out of bundle", "fair usage", "recharge", "اشحن", "login.", "captiveportal").any { it in t }
    }

    private fun readBanner(sock: Socket, extra: ByteArray): String? {
        val buf = ByteArrayOutputStream(); buf.write(extra)
        sock.soTimeout = bannerTimeoutMs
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
}
