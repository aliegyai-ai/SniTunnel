package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 2.98 — المرحلة 2 من تصغير الحجم (علي وافق على التعديل): **Hysteria2 بمحرّك Xray** بدل libhysteria.so.
 * Xray (من v25.x، ومثبّت على v26.11.9 في build.yml) فيه عميل Hysteria2 جوّاه: `proxy/hysteria` (البروتوكول) +
 * `transport/internet/hysteria` (QUIC/HTTP3 + المصادقة + Brutal/BBR) + `finalmask` للتمويه (salamander) وتنقّل
 * المنافذ (udphop). لو اشتغل زي المحرّك الأصلي أو أحسن (قياس المحرّكات بيقارنهم) نشيل libhysteria.so (~9 ميجا).
 *
 * لحد ما علي يقرر: ده **محرّك تجريبي اختياري** ([HyEngine] — الإعدادات ← الاتصال ← «محرّك Hysteria2»)،
 * والأصلي هو الافتراضي.
 *
 * نفس شكل [HysteriaBridge] من برّه: بيفتح SOCKS5 (TCP + UDP) على [socksPort] وhev-socks5-tunnel بيتوصل بيه.
 * الفرق: Xray بيفتح SOCKS على طول قبل ما يتصل بالسيرفر — فبعد ما يفتح بنتأكد بطلب حقيقي عبره ([verify]).
 */
class XrayHyBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val socksPort: Int,
    private val server: String,
    private val port: Int,
    private val password: String,
    private val sni: String,
    /** بصمة SHA256 لشهادة السيرفر (self-signed) — Xray مابقاش فيه allowInsecure، فالبصمة لازمة */
    private val pin: String,
    private val obfs: String = "",
    /** «20000-40000» — تنقّل المنافذ زي المحرّك الأصلي (المنفذ الأساسي + المدى، كل 20–60 ثانية) */
    private val hop: String = "",
    private val limitDownKbps: Int = 0,
    private val limitUpKbps: Int = 0
) {
    companion object {
        private const val TAG = "HY2X"
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    private val tail = java.util.ArrayDeque<String>()
    private fun remember(line: String) = synchronized(tail) { tail.addLast(line.take(200)); while (tail.size > 10) tail.removeFirst() }
    private fun tailText(): String = synchronized(tail) { tail.joinToString(" | ") }

    fun diag(): String = "alive=${isAlive()} lastError=${lastError ?: "-"}"

    /** إعداد Xray (JSON) — نفس الإعداد بيتختبر في CI بـ `xray run -test` (.github/xray-tests) */
    fun configJson(): String {
        val pinHex = HysteriaBridge.normalizePin(pin)
        val tls = JSONObject().put("serverName", sni).put("alpn", JSONArray().put("h3"))
        if (pinHex.length == 64) tls.put("pinnedPeerCertSha256", pinHex)
        val stream = JSONObject()
            .put("network", "hysteria")
            .put("security", "tls")
            .put("tlsSettings", tls)
            .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", password))
        // ترتيب الأقنعة مهم: **آخر واحد هو الأقرب للشبكة** (Xray بيعكس القايمة — finalmask.NewFinalMask) — udphop
        // بيفتح السوكيتات وبيغيّر المنفذ فلازم يبقى الأخير، وsalamander قبله. 2.98.2: كانوا بالعكس، فـ salamander + تنقّل
        // كان بيفشل فوراً بـ «incorrect index: 1 *udphop.Config» (اختبار CI الحقيقي كشفه — `xray run -test` مابيكشفوش)
        val udp = JSONArray()
        if (obfs.isNotBlank()) udp.put(JSONObject().put("type", "salamander").put("settings", JSONObject().put("password", obfs)))
        if (hop.isNotBlank()) udp.put(JSONObject().put("type", "udphop").put("settings", JSONObject()
            .put("mode", "intervalLocal,intervalRemote")
            .put("interval", "20-60")
            .put("remotePorts", "$port," + hop.replace(" ", ""))))
        val fm = JSONObject()
        if (udp.length() > 0) fm.put("udp", udp)
        // «حد السرعة» (2.94): Brutal بالسرعة دي — زي bandwidth في المحرّك الأصلي (أقل حد 65536 بايت/ث ← 530 كيلوبت)
        if (limitDownKbps > 0 || limitUpKbps > 0) fm.put("quicParams", JSONObject().put("congestion", "brutal").apply {
            if (limitUpKbps > 0) put("brutalUp", "${maxOf(limitUpKbps, 530)} kbps")
            if (limitDownKbps > 0) put("brutalDown", "${maxOf(limitDownKbps, 530)} kbps")
        })
        if (fm.length() > 0) stream.put("finalmask", fm)
        val outbound = JSONObject().put("tag", "proxy").put("protocol", "hysteria")
            .put("settings", JSONObject().put("version", 2).put("address", server).put("port", port))
            .put("streamSettings", stream)
        val inbound = JSONObject().put("tag", "socks-in").put("listen", "127.0.0.1").put("port", socksPort)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
        return JSONObject()
            // 2.98.3: info مش warning — Xray بيكتب سبب فشل الاتصال بالسيرفر («failed to process outbound traffic > …»)
            // بمستوى Info، فبـ warning السبب ماكانش بيظهر أبداً (الرسالة كانت «Connection reset» بس).
            // access: none = من غير سطر لكل اتصال، وسطور Info العادية مابتدخلش السجل (الفلتر في start)
            .put("log", JSONObject().put("loglevel", "info").put("access", "none"))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(outbound))
            .toString(2)
    }

    private fun portFree(): Boolean = try {
        java.net.ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", socksPort)) }; true
    } catch (_: Exception) { false }

    fun start(readyTimeoutMs: Int = 8000, verifyTimeoutMs: Int = 15000) {
        val bin = File(nativeLibDir, "libxray.so")
        require(bin.exists()) { "libxray.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        HysteriaBridge.validate(server, password, pin, hop)?.let { throw IllegalArgumentException(it) }
        require(HysteriaBridge.normalizePin(pin).length == 64) {
            "محرّك Xray لـ Hysteria2 يحتاج بصمة شهادة الخادم (SHA256). أدخلها في إعداد الطريقة، أو اختر المحرّك الأصلي من الإعدادات."
        }
        val dir = File(workDir.ifBlank { nativeLibDir }, "hysteria-x").apply { mkdirs() }
        val cfgFile = File(dir, "xray-hy-$socksPort.json")
        cfgFile.writeText(configJson())

        val freeBy = System.currentTimeMillis() + 3000
        while (!portFree() && System.currentTimeMillis() < freeBy) Thread.sleep(150)
        if (!portFree()) throw IOException("المنفذ $socksPort ما زال مشغولاً بنسخة قديمة")
        synchronized(tail) { tail.clear() }
        lastError = null

        AppLog.i(TAG, "تشغيل Hysteria2 بمحرّك Xray → $server:$port (SNI $sni" + (if (hop.isNotBlank()) ", تنقّل $hop" else "") +
            (if (obfs.isNotBlank()) ", salamander" else "") + ") على 127.0.0.1:$socksPort")
        val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfgFile.absolutePath)
        pb.redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
        pb.environment()["HOME"] = dir.absolutePath
        val proc = pb.start()
        process = proc

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        // سطور [Info] العادية (طلب جديد، فحص المنفذ…) كتير — بتدخل السجل بس لو فيها فشل أو خطأ
                        val routine = line.contains("[Info]") && !line.contains("fail", true) && !line.contains("error", true)
                        if (line.isNotBlank() && !routine) {
                            AppLog.i(TAG, "xray: $line")
                            remember(line)
                            if ((line.contains("failed", true) || line.contains("[Error]")) && !line.contains("deprecated", true))
                                lastError = errText(line)
                        }
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        var up = false
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) break
            try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 300) }; up = true; break }
            catch (_: Exception) { Thread.sleep(150) }
        }
        if (!up) {
            val why = awaitError() ?: tailText().ifBlank { "بدون رسالة" }
            stop()
            throw IOException(if (!proc.isAlive) "Xray (Hysteria2) توقف — $why" else "Xray (Hysteria2) لم يستجب — $why")
        }
        // Xray بيفتح SOCKS قبل ما يكلّم السيرفر — طلب حقيقي هو اللي بيقول إن Hysteria2 اتصل فعلاً
        try {
            val ms = verify(verifyTimeoutMs)
            AppLog.i(TAG, "Hysteria2 (Xray) جاهز — أول طلب عبره ${ms}ms")
        } catch (e: Exception) {
            // Xray بيكتب سبب الفشل بعد ما يقفل الطلب بلحظة — نستنى السطر بدل ما نكتفي بـ «Connection reset»
            val why = awaitError()?.let { x -> if (e.message.isNullOrBlank()) x else "$x (${e.message})" } ?: e.message ?: "?"
            AppLog.w(TAG, "فشل أول طلب عبر Xray: ${e.javaClass.simpleName}: ${e.message} — آخر سطور Xray: ${tailText().ifBlank { "لا شيء" }}")
            stop()
            throw IOException("Hysteria2 (Xray) لم يصل للخادم — $why", e)
        }
    }

    /** 2.98.1: من غير التاريخ ورقم الطلب، والآخر هو المهم (السبب الحقيقي في آخر السلسلة «… > … > السبب») */
    private fun errText(line: String): String {
        val t = line.replace(Regex("^\\d{4}/\\d{2}/\\d{2} [\\d:.]+ "), "").replace(Regex("^\\[(Warning|Error|Info)] (\\[\\d+] )?"), "")
        return if (t.length <= 300) t else "…" + t.takeLast(300)
    }

    /** 2.98.1: سطر الخطأ بتاع Xray بيوصل متأخر شوية عن قفل الطلب — نستنى لحد [ms] */
    private fun awaitError(ms: Long = 2000): String? {
        val until = System.currentTimeMillis() + ms
        while (lastError == null && System.currentTimeMillis() < until) Thread.sleep(100)
        return lastError
    }

    /** طلب HTTP صغير عبر SOCKS — بيرجّع الوقت بالملّي */
    fun verify(timeoutMs: Int = 15000): Long {
        val t0 = System.nanoTime()
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        Socket(proxy).use { s ->
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 80), timeoutMs)
            s.getOutputStream().apply {
                write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray()); flush()
            }
            val line = BufferedReader(InputStreamReader(s.getInputStream())).readLine() ?: throw IOException("لا رد عبر النفق")
            if (!line.contains(" 204") && !line.contains(" 200")) throw IOException("رد غير متوقع: $line")
        }
        return (System.nanoTime() - t0) / 1_000_000
    }

    fun stop() {
        val p = process ?: return
        process = null
        try {
            p.destroy()
            val until = System.currentTimeMillis() + 3000
            while (p.isAlive && System.currentTimeMillis() < until) Thread.sleep(100)
            if (p.isAlive) p.destroyForcibly()
        } catch (_: Exception) {}
    }
}

/**
 * 2.98: أنهي محرّك بيشغّل طرق Hysteria2 — "" = الأصلي (libhysteria.so، الافتراضي)، "xray" = Xray (تجريبي).
 * إعداد واحد للتطبيق كله (الاتصال والصيّاد والاختبارات) — [com.redteam.snitunnel.vpn.ConfigBuilder] بيقراه.
 * قياس المحرّكات بيجرّب الاتنين دايماً بغض النظر عن الإعداد.
 */
object HyEngine {
    const val ORIGINAL = ""
    const val XRAY = "xray"
    @Volatile var mode: String = ORIGINAL
        private set

    private fun sp(ctx: Context) = ctx.getSharedPreferences("hy_engine", Context.MODE_PRIVATE)
    fun load(ctx: Context) { mode = sp(ctx).getString("mode", ORIGINAL) ?: ORIGINAL }
    fun set(ctx: Context, v: String) { mode = v; sp(ctx).edit().putString("mode", v).apply(); AppLog.i("HY2X", "محرّك Hysteria2: ${label(v)}") }
    fun label(v: String) = if (v == XRAY) "Xray (تجريبي)" else "الأصلي"
}
