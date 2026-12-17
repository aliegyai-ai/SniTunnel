package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.util.concurrent.TimeUnit

/**
 * Nmap جوه التطبيق (2.70) — مبني من المصدر الرسمي في GitHub Actions (arm64 بس) وملفاته في assets/nmap.
 *
 * من غير روت Nmap بيعمل «فحص اتصال TCP» عادي (-sT)، لكن مايقدرش يفحص UDP ولا traceroute (محتاجين raw sockets).
 * 2.96 (تصغير الحجم): Nmap اتبنى من غير Lua ولا OpenSSL (مفيش سكربتات NSE ولا -sV) — كان بيستخدم سكربت واحد
 * (ssl-cert) ومكانه [certIssuer] بقت بـ TLS بتاع أندرويد نفسه. الـ assets بقت nmap-services وnmap-protocols بس.
 * التطبيق مستثنى من الـ VPN، فـ Nmap بيطلع من الشبكة الحقيقية حتى والنفق شغّال.
 * لو Nmap مش موجود (موبايل 32 بت أو البناء فشل) أو وقع، كل اللي بيستخدمه بيرجع للفحص الداخلي.
 */
object NmapRunner {
    private const val TAG = "Nmap"

    data class Port(val port: Int, val state: String, val service: String = "", val product: String = "",
                    val scripts: Map<String, String> = emptyMap()) {
        val open get() = state == "open"
    }
    data class Host(val addr: String, val ports: List<Port>)

    @Volatile private var dataReady: String? = null

    private fun bin(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libnmap.so")

    fun available(ctx: Context): Boolean = bin(ctx).canExecute() && runCatching { ctx.assets.list("nmap")?.isNotEmpty() == true }.getOrDefault(false)

    /** ملفات Nmap (الخدمات والسكربتات) بتتنسخ من assets لمجلد التطبيق مرة لكل إصدار */
    @Synchronized
    private fun dataDir(ctx: Context): File {
        val dir = File(ctx.filesDir, "nmap")
        val ver = runCatching { ctx.assets.open("nmap/VERSION").bufferedReader().readText().trim() }.getOrDefault("?")
        if (dataReady == ver && dir.isDirectory) return dir
        val stamp = File(dir, ".stamp")
        if (!(dir.isDirectory && stamp.exists() && stamp.readText() == ver)) {
            dir.deleteRecursively()
            fun copy(path: String, to: File) {
                val kids = ctx.assets.list(path).orEmpty()
                if (kids.isEmpty()) {
                    to.parentFile?.mkdirs()
                    ctx.assets.open(path).use { i -> to.outputStream().use { i.copyTo(it) } }
                } else kids.forEach { copy("$path/$it", File(to, it)) }
            }
            copy("nmap", dir)
            stamp.writeText(ver)
        }
        dataReady = ver
        return dir
    }

    /**
     * يشغّل Nmap ويرجّع النتيجة من XML. [args] من غير الهدف. الفحص دايماً من غير DNS (-n) ومن غير ping (-Pn).
     * null = Nmap مش موجود أو فشل.
     */
    fun run(ctx: Context, args: List<String>, targets: List<String>, timeoutSec: Long = 60): List<Host>? {
        if (!available(ctx) || targets.isEmpty()) return null
        return try {
            val d = dataDir(ctx)
            val cmd = listOf(bin(ctx).absolutePath, "--datadir", d.absolutePath, "--unprivileged", "-n", "-Pn",
                "--host-timeout", "${timeoutSec}s", "-oX", "-") + args + targets
            val p = ProcessBuilder(cmd).directory(d).redirectErrorStream(false).start()
            val err = Thread { runCatching { p.errorStream.bufferedReader().readText() } }.apply { start() }
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(timeoutSec + 15, TimeUnit.SECONDS)) { p.destroyForcibly(); return null }
            err.join(1000)
            parse(out).also { AppLog.i(TAG, "Nmap: ${targets.size} هدف · ${it.sumOf { h -> h.ports.count { p -> p.open } }} منفذ مفتوح") }
        } catch (e: Exception) {
            AppLog.w(TAG, "لم يعمل Nmap — سنعود إلى الفحص الداخلي", e)
            null
        }
    }

    /** أنهي منافذ مفتوحة على كل عنوان (TCP connect) */
    fun openPorts(ctx: Context, hosts: List<String>, ports: List<Int>, timeoutSec: Long = 40): Map<String, Map<Int, Boolean>>? {
        val r = run(ctx, listOf("-sT", "-T4", "--max-retries", "1", "-p", ports.joinToString(",")), hosts, timeoutSec) ?: return null
        return r.associate { h -> h.addr to ports.associateWith { p -> h.ports.any { it.port == p && it.open } } }
    }

    /**
     * مين مصدر شهادة TLS على host:443 باسم [sni] — null لو مافيش رد. 2.96: بـ TLS بتاع أندرويد (من غير Nmap):
     * بنقبل أي شهادة عشان نقراها بس (مفيش بيانات بتتبعت)، والناتج زي «CN=R3,O=Let's Encrypt,C=US».
     */
    @Suppress("UNUSED_PARAMETER")
    fun certIssuer(ctx: Context, host: String, sni: String): String? = runCatching {
        val trustAll = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
        val sc = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
        java.net.Socket().use { raw ->
            raw.connect(java.net.InetSocketAddress(host, 443), 8000)
            raw.soTimeout = 8000
            (sc.socketFactory.createSocket(raw, sni, 443, false) as javax.net.ssl.SSLSocket).use { s ->
                s.sslParameters = s.sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName(sni)) }
                s.startHandshake()
                (s.session.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate)?.issuerX500Principal?.name
            }
        }
    }.onFailure { AppLog.i(TAG, "لم تُقرأ شهادة $host باسم $sni: ${it.javaClass.simpleName}") }.getOrNull()

    internal fun parse(xml: String): List<Host> {
        if (xml.isBlank()) return emptyList()
        val hosts = ArrayList<Host>()
        val pp = XmlPullParserFactory.newInstance().newPullParser().apply { setInput(StringReader(xml)) }
        var addr = ""; var ports = ArrayList<Port>()
        var port = 0; var state = ""; var svc = ""; var prod = ""; var scripts = HashMap<String, String>()
        var ev = pp.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (pp.name) {
                    "host" -> { addr = ""; ports = ArrayList() }
                    "address" -> if (pp.getAttributeValue(null, "addrtype")?.startsWith("ipv") == true) addr = pp.getAttributeValue(null, "addr").orEmpty()
                    "port" -> { port = pp.getAttributeValue(null, "portid")?.toIntOrNull() ?: 0; state = ""; svc = ""; prod = ""; scripts = HashMap() }
                    "state" -> state = pp.getAttributeValue(null, "state").orEmpty()
                    "service" -> { svc = pp.getAttributeValue(null, "name").orEmpty(); prod = pp.getAttributeValue(null, "product").orEmpty() }
                    "script" -> scripts[pp.getAttributeValue(null, "id").orEmpty()] = pp.getAttributeValue(null, "output").orEmpty()
                }
                XmlPullParser.END_TAG -> when (pp.name) {
                    "port" -> ports += Port(port, state, svc, prod, scripts)
                    "host" -> hosts += Host(addr, ports)
                }
            }
            ev = pp.next()
        }
        return hosts
    }
}
