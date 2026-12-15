package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * أدوات الصيّاد الجديدة (2.71) — كل أداة برنامج منفصل جوه jniLibs (arm64 بس)، مبني من مصدره الرسمي في GitHub Actions:
 *  - Xray TLS ping: جوه libxray.so أصلاً — بيجرّب مصافحة TLS باسم معيّن على عنوان معيّن.
 *  - CloudflareSpeedTest (libcfst.so): بيمسح عناوين Cloudflare ويرتّبها بالسرعة.
 *  - dnsx (libdnsx.so): بيسأل سيرفرات DNS مختلفة ويكشف الإجابات المزيّفة.
 *  - iperf3 (libiperf3.so): بيقيس سرعة الطريق الشغّال (من جوه النفق لحد السيرفر).
 * التطبيق مستثنى من الـ VPN، فالأدوات دي بتطلع من الشبكة الحقيقية.
 * [Log] بيسجّل كل أداة اشتغلت ولا فشلت ولا مش موجودة — والصيّاد بيعرضه للمستخدم.
 */
object ToolBox {
    private const val TAG = "Tools"

    // ---------- سجل الأدوات (اللي بيظهر في الصيّاد) ----------

    enum class St(val mark: String) { RUNNING("⏳"), OK("✓"), FAIL("✗"), MISSING("—"), SKIP("·") }
    data class Row(val name: String, val st: St, val note: String = "", val at: Long = System.currentTimeMillis())

    /** الترتيب اللي بيظهر بيه */
    val ORDER = listOf("Nmap", "Xray TLS ping", "CloudflareSpeedTest", "dnsx", "طبيب الشبكة",
        "Lynis (السيرفر)", "Nuclei (السيرفر)", "tcpdump (السيرفر)", "RealiTLScanner (السيرفر)", "iperf3")

    object Log {
        private val _rows = MutableStateFlow<Map<String, Row>>(emptyMap())
        val rows: StateFlow<Map<String, Row>> = _rows
        /** الأداة اللي شغّالة دلوقتي (أو null) */
        val current: String? get() = _rows.value.values.filter { it.st == St.RUNNING }.maxByOrNull { it.at }?.name

        fun set(name: String, st: St, note: String = "") {
            synchronized(this) { _rows.value = _rows.value + (name to Row(name, st, note)) }
            if (st != St.RUNNING) AppLog.i(TAG, "$name ${st.mark} $note".trim())
        }

        /** يشغّل [block] ويسجّل الأداة شغّالة، وبعدين ✓ لو رجّع نتيجة و✗ لو رجّع null أو وقع */
        inline fun <T> track(name: String, running: String = "", okNote: (T) -> String = { "" }, block: () -> T?): T? {
            set(name, St.RUNNING, running)
            val r = try { block() } catch (e: kotlinx.coroutines.CancellationException) {
                set(name, St.SKIP, "اتوقفت"); throw e
            } catch (e: Exception) { null }
            if (r == null) set(name, St.FAIL, "ماجابش نتيجة") else set(name, St.OK, okNote(r))
            return r
        }

        /** أول الجولة: كل أداة مش موجودة بتتعلّم «—»، والباقي «·» لحد ما تشتغل */
        fun reset(ctx: Context, serverHave: List<String>?) {
            val local = mapOf("Nmap" to "nmap", "Xray TLS ping" to "xray", "CloudflareSpeedTest" to "cfst", "dnsx" to "dnsx", "iperf3" to "iperf3")
            val server = mapOf("Lynis (السيرفر)" to "lynis", "Nuclei (السيرفر)" to "nuclei", "tcpdump (السيرفر)" to "tcpdump",
                "RealiTLScanner (السيرفر)" to "rts")
            val m = LinkedHashMap<String, Row>()
            for (n in ORDER) {
                val lib = local[n]; val srv = server[n]
                m[n] = when {
                    lib != null && !has(ctx, lib) -> Row(n, St.MISSING, "مش موجودة في النسخة دي")
                    srv != null && serverHave != null && srv !in serverHave ->
                        Row(n, St.MISSING, if (srv == "lynis") "مافيش تقرير — شغّله من «أمان السيرفر»" else "مش متثبّتة على السيرفر — من كارت «أدوات الصيّاد على السيرفر»")
                    n == "iperf3" && serverHave != null && "iperf3" !in serverHave -> Row(n, St.MISSING, "مش متثبّت على السيرفر")
                    else -> Row(n, St.SKIP, "لسه ماجاش دورها")
                }
            }
            synchronized(this) { _rows.value = m }
        }

        fun lines(): List<String> {
            val m = _rows.value
            return ORDER.mapNotNull { n -> m[n]?.let { "${it.st.mark} $n" + (if (it.note.isNotBlank()) " — ${it.note}" else "") } }
        }
    }

    // ---------- تشغيل برنامج ----------

    data class Out(val code: Int, val out: String, val timedOut: Boolean)

    fun bin(ctx: Context, lib: String) = File(ctx.applicationInfo.nativeLibraryDir, "lib$lib.so")
    fun has(ctx: Context, lib: String) = bin(ctx, lib).canExecute()

    /** بيشغّل الأداة بمهلة حقيقية (القراية في thread لوحدها عشان المهلة تشتغل حتى لو البرنامج علّق) */
    fun run(ctx: Context, lib: String, args: List<String>, timeoutSec: Long, dir: File? = null): Out? {
        if (!has(ctx, lib)) return null
        return try {
            val home = File(ctx.filesDir, "toolhome").apply { mkdirs() }
            val pb = ProcessBuilder(listOf(bin(ctx, lib).absolutePath) + args)
                .directory(dir ?: home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val p = pb.start()
            runCatching { p.outputStream.close() }   // مفيش إدخال (CloudflareSpeedTest مثلاً بيستنى Enter لو لقى terminal)
            val sb = StringBuilder()
            val t = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { l -> if (sb.length < 400_000) sb.appendLine(l) } } }
                .apply { isDaemon = true; start() }
            val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            t.join(2000)
            Out(if (done) p.exitValue() else -1, sb.toString(), !done)
        } catch (e: Exception) {
            AppLog.w(TAG, "$lib ماشتغلش", e); null
        }
    }

    // ---------- Xray TLS ping ----------

    /** OK: المصافحة نجحت · CERT: السيرفر رد بشهادة لاسم تاني (يعني الاسم عدّى الشبكة) · BLOCKED: اتقطعت · NOPORT: البورت مابيردّش */
    enum class Tls { OK, CERT, BLOCKED, NOPORT }
    val Tls.passed get() = this == Tls.OK || this == Tls.CERT

    fun tlsPing(ctx: Context, ip: String, sni: String, port: Int = 443, timeoutSec: Long = 10): Tls? {
        val o = run(ctx, "xray", listOf("tls", "ping", "-ip", ip, "$sni:$port"), timeoutSec) ?: return null
        val s = o.out
        if (s.contains("Failed to dial tcp")) return Tls.NOPORT
        val withSni = s.substringAfter("Pinging with SNI", "")
        return when {
            withSni.contains("Handshake succeeded") -> Tls.OK
            Regex("Handshake failure:.*(x509|certificate)", RegexOption.IGNORE_CASE).containsMatchIn(withSni) -> Tls.CERT
            withSni.contains("Handshake failure") -> Tls.BLOCKED
            !s.contains("Using IP") -> if (o.timedOut) Tls.NOPORT else null   // مااشتغلش أصلاً
            else -> Tls.BLOCKED   // علّق في المصافحة لحد المهلة
        }
    }

    // ---------- CloudflareSpeedTest ----------

    data class CfIp(val ip: String, val ms: Int, val loss: Double)

    /** بيمسح نطاقات Cloudflare على [port] (TCP) ويرجّع الأسرع. حوالي 3 ميجا داتا ودقيقتين بالكتير */
    fun cfScan(ctx: Context, port: Int, maxMs: Int = 800, timeoutSec: Long = 200): List<CfIp>? {
        if (!has(ctx, "cfst")) return null
        val dir = File(ctx.cacheDir, "cfst").apply { mkdirs() }
        val ipFile = File(dir, "ip.txt")
        runCatching { ctx.assets.open("cfst/ip.txt").use { i -> ipFile.outputStream().use { i.copyTo(it) } } }.getOrElse { return null }
        val csv = File(dir, "result.csv").apply { delete() }
        val o = run(ctx, "cfst", listOf("-f", ipFile.absolutePath, "-n", "64", "-t", "2", "-tp", port.toString(),
            "-tl", maxMs.toString(), "-tlr", "0.5", "-dd", "-p", "0", "-o", csv.absolutePath), timeoutSec, dir) ?: return null
        if (!csv.exists()) { AppLog.w(TAG, "CloudflareSpeedTest مالقاش حاجة (${if (o.timedOut) "المهلة خلصت" else "كود ${o.code}"})"); return if (o.timedOut) null else emptyList() }
        return csv.readLines().drop(1).mapNotNull { l ->
            val c = l.split(',')
            val ip = c.getOrNull(0)?.trim() ?: return@mapNotNull null
            if (AddressPool.v4(ip) == null) return@mapNotNull null
            CfIp(ip, c.getOrNull(4)?.trim()?.toDoubleOrNull()?.toInt() ?: 9999, c.getOrNull(3)?.trim()?.toDoubleOrNull() ?: 1.0)
        }.sortedBy { it.ms }.take(30)
    }

    // ---------- dnsx ----------

    val RESOLVERS = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")

    /** إجابات [resolver] لكل اسم (A بس). null = dnsx مش موجود أو وقع؛ map فاضية = محدش رد */
    fun dnsx(ctx: Context, hosts: List<String>, resolver: String, timeoutSec: Long = 25): Map<String, List<String>>? {
        if (!has(ctx, "dnsx") || hosts.isEmpty()) return null
        val dir = File(ctx.cacheDir, "dnsx").apply { mkdirs() }
        val list = File(dir, "hosts.txt").apply { writeText(hosts.joinToString("\n")) }
        val o = run(ctx, "dnsx", listOf("-l", list.absolutePath, "-r", resolver, "-a", "-resp", "-json", "-or",
            "-silent", "-duc", "-nc", "-retry", "2", "-t", "8"), timeoutSec, dir) ?: return null
        val out = HashMap<String, List<String>>()
        o.out.lineSequence().filter { it.startsWith("{") }.forEach { l ->
            runCatching {
                val j = JSONObject(l)
                val a = j.optJSONArray("a") ?: return@runCatching
                out[j.optString("host")] = (0 until a.length()).map { a.getString(it) }
            }
        }
        return out
    }

    /** عناوين مستحيل تكون حقيقية لموقع عام (إجابة DNS مزيّفة غالباً) */
    fun bogon(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 0 || p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 100 && p[1] in 64..127) || (p[0] == 169 && p[1] == 254) || p[0] >= 224
    }

    // ---------- iperf3 ----------

    /** بيقيس سرعة التنزيل (Mbps) لحد 127.0.0.1:[port] (بورت محلي محوّل لـ iperf3 على السيرفر). [bytes] حد الداتا */
    fun iperf(ctx: Context, port: Int, bytes: String = "3M", timeoutSec: Long = 40): Double? {
        val o = run(ctx, "iperf3", listOf("-c", "127.0.0.1", "-p", port.toString(), "-R", "-n", bytes, "-J", "--connect-timeout", "8000"), timeoutSec) ?: return null
        return runCatching {
            val j = JSONObject(o.out.substring(o.out.indexOf('{')))
            j.getJSONObject("end").getJSONObject("sum_received").getDouble("bits_per_second") / 1_000_000.0
        }.getOrNull()
    }
}
