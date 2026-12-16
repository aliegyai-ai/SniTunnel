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

    /** الرمز ← شرحه (للأزرار) — القايمة الكاملة في PayloadScript.KNOWN */
    val KNOWN_OLD = linkedMapOf(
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

    val KNOWN: Map<String, String> get() = com.redteam.snitunnel.net.payload.PayloadScript.KNOWN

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
    /**
     * تجربة واحدة — بتنادي PayloadEngine (نفس محرّك الورشة)، وبترجّع النتيجة بالشكل القديم
     * عشان Auto Setup والمولّد يفضلوا شغّالين زي ما هما.
     */
    fun run(c: LabConfig, protector: Protector? = null): LabResult {
        val (tHost, tPort) = c.target
        val r = com.redteam.snitunnel.net.payload.PayloadEngine(protector).run(toRequest(c, tHost, tPort))
        return LabResult(
            ok = r.ok,
            steps = r.phases.map { LabStep(it.name, it.atMs, it.ok, it.detail) },
            status = r.status, headers = r.headers, sshBanner = r.sshBanner,
            error = if (r.ok) null else r.verdict, totalMs = r.totalMs
        )
    }

    /** نفس التجربة بس بالنتيجة الكاملة (الخط الزمني + التصنيف) — للورشة */
    fun trace(c: LabConfig, protector: Protector? = null, rotateIndex: Int? = null): com.redteam.snitunnel.net.payload.EngineResult {
        val (tHost, tPort) = c.target
        return com.redteam.snitunnel.net.payload.PayloadEngine(protector).run(toRequest(c, tHost, tPort, rotateIndex))
    }

    private fun toRequest(c: LabConfig, tHost: String, tPort: Int, rotateIndex: Int? = null) =
        com.redteam.snitunnel.net.payload.PayloadEngine.Request(
            tcpHost = tHost, tcpPort = tPort, sshHost = c.host, sshPort = c.port,
            payload = if (c.usePayload) c.payload else "",
            useProxy = c.useProxy && c.proxy.isNotBlank(), useTls = c.useTls,
            sni = c.sni, tlsVersion = c.tlsVersion, proxyUser = c.proxyUser, proxyPass = c.proxyPass,
            rotateIndex = rotateIndex
        )

    // ───────────────────────── المدقق ─────────────────────────

    enum class Level { ERROR, WARN, INFO }
    data class Issue(val level: Level, val text: String)

    fun validate(c: LabConfig): List<Issue> {
        val out = mutableListOf<Issue>()
        val p = c.payload
        if (!c.usePayload) return out
        if (p.isBlank()) return listOf(Issue(Level.ERROR, "الحمولة فارغ."))
        com.redteam.snitunnel.net.payload.PayloadScript.unknownTokens(p)
            .forEach { out += Issue(Level.ERROR, "رمز غير معروف: $it") }
        val compiled = com.redteam.snitunnel.net.payload.PayloadScript.compile(
            p, com.redteam.snitunnel.net.payload.PayloadScript.Env(c.host, c.port, c.sni), rotateIndex = 0)
        // كل حتة بنقيّمها كطلب لوحدها لو التقسيم بين طلبات (الحالة الشائعة)
        val parts = compiled.segments.map { it.text }
        parts.forEachIndexed { i, part ->
            val label = if (parts.size > 1) "الجزء ${i + 1}: " else ""
            val first = part.substringBefore("\r\n")
            if (!Regex("^[A-Z-]+ \\S+ HTTP/1\\.[01]$").matches(first))
                out += Issue(Level.WARN, "${label}السطر الأول ليس بصيغة «METHOD /path HTTP/1.1».")
            if (!part.endsWith("\r\n\r\n"))
                out += Issue(Level.ERROR, "${label}يجب أن ينتهي الطلب بـ [crlf][crlf]، وإلا ينتظر الخادم بقية الطلب.")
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
        if (parts.size > 1) out += Issue(Level.INFO, "سيُرسَل على ${parts.size} أجزاء: " +
            compiled.segments.drop(1).joinToString(" · ") { "انتظار ${it.delayBeforeMs}ms" })
        return out
    }

    // ───────────────────────── القوالب ─────────────────────────

    data class Template(val name: String, val body: String, val desc: String)

    val TEMPLATES = listOf(
        Template("WebSocket", "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
            "الأبسط. يعمل مع Cloudflare على 80 و443."),
        Template("WebSocket Full", "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf][crlf]",
            "مثل السابق مع ترويسات متصفح كاملة — أقرب إلى حركة المرور العادية."),
        Template("Speedtest Split", "GET /cdn-cgi/trace HTTP/1.1[crlf]Host: Www.speedtest.net[crlf]Connection: Keep-Alive[crlf][crlf]GET-RAY / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
            "يبدأ بطلب لموقع آخر ثم طلب WebSocket في نفس الإرسال."),
        Template("Front + Delay", "GET /cdn-cgi/trace HTTP/1.1[crlf]Host: [host][crlf][crlf][delay=300]GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]",
            "طلب عادي أولاً، وبعد 300ms طلب WebSocket — يربك المرشّحات التي تقرأ أول طلب فقط."),
        Template("WebSocket Key", "GET /?ed=2048 HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]Sec-WebSocket-Version: 13[crlf]Sec-WebSocket-Key: [rand=22]==[crlf]User-Agent: [ua][crlf][crlf]",
            "طلب WebSocket كامل مثل المتصفح تماماً، بمفتاح عشوائي كل مرة."),
        Template("CONNECT", "CONNECT [host_port] HTTP/1.1[crlf]Host: [host_port][crlf][crlf]",
            "لوضع HTTP Proxy: يطلب من البروكسي فتح نفق إلى الخادم.")
    )

    /** منافذ Cloudflare المدعومة */
    val CF_HTTP_PORTS = listOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
    /** 8443 في الآخر: على سيرفرنا Caddy ماسكها (vpn.)، فغالباً مش هتشتغل مع الدومين الأساسي */
    val CF_TLS_PORTS = listOf(443, 2053, 2083, 2087, 2096, 8443)
}
