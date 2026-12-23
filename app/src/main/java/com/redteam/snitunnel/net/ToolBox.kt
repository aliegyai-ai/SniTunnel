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
 *  - 2.78: محرك الفحص (libsnscan.so — Rust بتاعنا، native/snscan) بدل CloudflareSpeedTest وdnsx:
 *      «فحص Cloudflare» بيمسح عناوين Cloudflare ويرتّبها بالسرعة، و«فحص DNS» بيسأل سيرفرات DNS مختلفة ويكشف الإجابات المزيّفة.
 *  - iperf3 (libiperf3.so): بيقيس سرعة الطريق الشغّال (من جوه النفق لحد السيرفر).
 * التطبيق مستثنى من الـ VPN، فالأدوات دي بتطلع من الشبكة الحقيقية.
 * [Log] بيسجّل كل أداة اشتغلت ولا فشلت ولا مش موجودة — والصيّاد بيعرضه للمستخدم.
 */
object ToolBox {
    private const val TAG = "Tools"

    /** 2.78: محرك الفحص (Rust) — برنامج واحد بدل dnsx وCloudflareSpeedTest */
    const val ENGINE = "snscan"
    /** أسماء الأداتين في سجل الأدوات */
    const val CF_SCAN = "فحص Cloudflare"
    const val DNS_SCAN = "فحص DNS"
    /** 2.84 */
    const val TLS_SCAN = "فحص TLS"
    const val QUIC_SCAN = "فحص QUIC"

    // ---------- سجل الأدوات (اللي بيظهر في الصيّاد) ----------

    enum class St(val mark: String) { RUNNING("⏳"), OK("✓"), FAIL("✗"), MISSING("—"), SKIP("·") }
    data class Row(val name: String, val st: St, val note: String = "", val at: Long = System.currentTimeMillis())

    /** الترتيب اللي بيظهر بيه */
    val ORDER = listOf("Xray TLS ping", CF_SCAN, DNS_SCAN, TLS_SCAN, QUIC_SCAN, "طبيب الشبكة",
        "Lynis (الخادم)", "Nuclei (الخادم)", "tcpdump (الخادم)", "RealiTLScanner (الخادم)", "iperf3")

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
                set(name, St.SKIP, "توقّفت"); throw e
            } catch (e: Exception) { null }
            if (r == null) set(name, St.FAIL, "لم تصل نتيجة") else set(name, St.OK, okNote(r))
            return r
        }

        /** أول الجولة: كل أداة مش موجودة بتتعلّم «—»، والباقي «·» لحد ما تشتغل */
        fun reset(ctx: Context, serverHave: List<String>?) {
            val local = mapOf("Xray TLS ping" to "xray", CF_SCAN to ENGINE, DNS_SCAN to ENGINE,
                TLS_SCAN to ENGINE, QUIC_SCAN to ENGINE, "iperf3" to "iperf3")
            val server = mapOf("Lynis (الخادم)" to "lynis", "Nuclei (الخادم)" to "nuclei", "tcpdump (الخادم)" to "tcpdump",
                "RealiTLScanner (الخادم)" to "rts")
            val m = LinkedHashMap<String, Row>()
            for (n in ORDER) {
                val lib = local[n]; val srv = server[n]
                m[n] = when {
                    lib != null && !has(ctx, lib) -> Row(n, St.MISSING, "غير موجودة في هذه النسخة")
                    srv != null && serverHave != null && srv !in serverHave ->
                        Row(n, St.MISSING, if (srv == "lynis") "لا يوجد تقرير — شغّله من «أمان الخادم»" else "غير مثبّتة على الخادم — من بطاقة «أدوات الصيّاد على الخادم»")
                    n == "iperf3" && serverHave != null && "iperf3" !in serverHave -> Row(n, St.MISSING, "غير مثبّت على الخادم")
                    else -> Row(n, St.SKIP, "لم يحن دورها بعد")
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
    fun run(ctx: Context, lib: String, args: List<String>, timeoutSec: Long, dir: File? = null,
            /** 2.99.50: لأي سر — مايظهرش في سطر الأوامر */
            env: Map<String, String> = emptyMap()): Out? {
        if (!has(ctx, lib)) return null
        return try {
            val home = File(ctx.filesDir, "toolhome").apply { mkdirs() }
            val pb = ProcessBuilder(listOf(bin(ctx, lib).absolutePath) + args)
                .directory(dir ?: home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            pb.environment().putAll(env)
            val p = pb.start()
            runCatching { p.outputStream.close() }   // لا يوجد إدخال (CloudflareSpeedTest مثلاً بيستنى Enter لو لقى terminal)
            val sb = StringBuilder()
            val t = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { l -> if (sb.length < 400_000) sb.appendLine(l) } } }
                .apply { isDaemon = true; start() }
            val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            t.join(2000)
            Out(if (done) p.exitValue() else -1, sb.toString(), !done)
        } catch (e: Exception) {
            AppLog.w(TAG, "لم يعمل $lib", e); null
        }
    }

    /** 2.99.52: أداة بتتكلم وهي شغّالة (سطور داخلة وطالعة) — اللي بيشغّلها هو اللي بيقفلها. رسايل الخطأ بتتساب */
    fun start(ctx: Context, lib: String, args: List<String>, env: Map<String, String> = emptyMap()): Process? {
        if (!has(ctx, lib)) return null
        return try {
            ProcessBuilder(listOf(bin(ctx, lib).absolutePath) + args).directory(ctx.filesDir).redirectErrorStream(true)
                .apply { environment().putAll(env) }.start()
        } catch (e: Exception) { AppLog.w(TAG, "لم يعمل $lib", e); null }
    }

    // ---------- Xray TLS ping ----------

    /** OK: المصافحة نجحت · CERT: السيرفر رد بشهادة لاسم تاني (يعني الاسم عدّى الشبكة) · BLOCKED: اتقطعت · NOPORT: المنفذ مابيردّش */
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
            else -> Tls.BLOCKED   // علّق في المصافحة حتى المهلة
        }
    }

    // ---------- 2.78: محرك الفحص (Rust) ----------

    data class CfIp(val ip: String, val ms: Int, val loss: Double)

    private fun jsonLines(o: Out): List<JSONObject> =
        o.out.lineSequence().filter { it.startsWith("{") }.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.toList()

    /**
     * «فحص Cloudflare»: عنوان عشوائي من كل /24 في نطاقات Cloudflare (متلخبطة)، فتح اتصال TCP مرتين على [port]،
     * وبيقف لما يلاقي 64 عنوان كويس أو بعد 100 ثانية. بيرجّع الأسرع (30 بالكتير). null = المحرك مش موجود أو ماخلصش.
     */
    fun cfScan(ctx: Context, port: Int, maxMs: Int = 800, timeoutSec: Long = 130): List<CfIp>? {
        if (!has(ctx, ENGINE)) return null
        val args = mutableListOf("cf", "--port", port.toString(), "--pings", "2", "--threads", "64", "--timeout-ms", "1000",
            "--max-ms", maxMs.toString(), "--max-loss", "0.5", "--enough", "64", "--limit", "30", "--deadline-s", "100")
        AddressPool.CF_V4.forEach { args += listOf("--cidr", it) }
        val o = run(ctx, ENGINE, args, timeoutSec) ?: return null
        val lines = jsonLines(o)
        val done = lines.firstOrNull { it.optBoolean("done") }
        if (done == null) { AppLog.w(TAG, "فحص Cloudflare لم يكتمل (${if (o.timedOut) "انتهت المهلة" else "رمز ${o.code}"})"); return null }
        AppLog.i(TAG, "فحص Cloudflare: فُحص ${done.optInt("tested")} من ${done.optInt("total")} عنواناً، الصالح ${done.optInt("good")} (${done.optString("stopped")})")
        return lines.filter { it.has("ip") }.mapNotNull { j ->
            val ip = j.optString("ip")
            if (AddressPool.v4(ip) == null) null else CfIp(ip, j.optInt("ms", 9999), j.optDouble("loss", 1.0))
        }.sortedBy { it.ms }.take(30)
    }

    /** 2.84: نتيجة فحص عنوان من محرك الفحص (r: hello/alert/other/open/tls_reset/tls_timeout/timeout/refused/reset/unreach/dns — أو vn/data لـ QUIC) */
    data class Probe(val r: String, val ms: Int?)

    private fun probes(o: Out): Map<String, Probe> {
        val out = HashMap<String, Probe>()
        jsonLines(o).forEach { j ->
            val t = j.optString("target")
            if (t.isNotBlank()) out[t] = Probe(j.optString("r"), if (j.has("ms")) j.optInt("ms") else null)
        }
        return out
    }

    /**
     * 2.84 «فحص TLS»: ClientHello باسم [sni] على كل [targets] (host:port) مرة واحدة، وأول رد بس — بيقول الاسم بيعدّي ولا
     * بيتقطع ولا مفيش رد. [sni] فاضي = فتح اتصال بس. null = المحرك مش موجود أو وقع.
     */
    fun tlsScan(ctx: Context, targets: List<String>, sni: String, timeoutMs: Int = 2500, timeoutSec: Long = 90, threads: Int = 48): Map<String, Probe>? {
        if (!has(ctx, ENGINE) || targets.isEmpty()) return null
        val o = run(ctx, ENGINE, listOf("tls", "--sni", sni, "--timeout-ms", timeoutMs.toString(), "--threads", threads.toString()) + targets,
            timeoutSec) ?: return null
        return probes(o).takeIf { it.isNotEmpty() || !o.timedOut }
    }

    /** 2.84 «فحص QUIC»: هل منفذ UDP بيرد على QUIC (Version Negotiation)؟ — قبل ما نشغّل محرّك Hysteria2 الكامل */
    fun quicScan(ctx: Context, targets: List<String>, timeoutMs: Int = 2500, timeoutSec: Long = 40): Map<String, Probe>? {
        if (!has(ctx, ENGINE) || targets.isEmpty()) return null
        val o = run(ctx, ENGINE, listOf("quic", "--timeout-ms", timeoutMs.toString(), "--tries", "2") + targets, timeoutSec) ?: return null
        return probes(o).takeIf { it.isNotEmpty() || !o.timedOut }
    }

    val RESOLVERS = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")

    /** «فحص DNS»: إجابات [resolver] لكل اسم (A بس). null = المحرك مش موجود أو وقع؛ map فاضية = محدش ردّ */
    fun dnsQuery(ctx: Context, hosts: List<String>, resolver: String, timeoutSec: Long = 25): Map<String, List<String>>? {
        if (!has(ctx, ENGINE) || hosts.isEmpty()) return null
        val o = run(ctx, ENGINE, listOf("dns", "--resolver", resolver, "--timeout-ms", "2000", "--retry", "2", "--threads", "8") + hosts,
            timeoutSec) ?: return null
        val out = HashMap<String, List<String>>()
        jsonLines(o).forEach { j ->
            val a = j.optJSONArray("a") ?: return@forEach
            out[j.optString("host")] = (0 until a.length()).map { a.getString(it) }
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

    /** بيقيس سرعة التنزيل (Mbps) لحد 127.0.0.1:[port] (منفذ محلي محوّل لـ iperf3 على السيرفر). [bytes] حد الداتا */
    fun iperf(ctx: Context, port: Int, bytes: String = "3M", timeoutSec: Long = 40): Double? {
        val o = run(ctx, "iperf3", listOf("-c", "127.0.0.1", "-p", port.toString(), "-R", "-n", bytes, "-J", "--connect-timeout", "8000"), timeoutSec) ?: return null
        return runCatching {
            val j = JSONObject(o.out.substring(o.out.indexOf('{')))
            j.getJSONObject("end").getJSONObject("sum_received").getDouble("bits_per_second") / 1_000_000.0
        }.getOrNull()
    }
}
