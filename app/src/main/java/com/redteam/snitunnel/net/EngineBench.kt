package com.redteam.snitunnel.net

import android.content.Context
import android.os.BatteryManager
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.describe
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.DatagramSocket
import java.net.Socket
import java.util.Locale

/**
 * 2.85 — «المرحلة 0» من خطة Rust: قياس المحرّكات (AmneziaWG وHysteria2، وأي طريقة تانية للمقارنة) على نفس الشبكة.
 *
 * لكل طريقة، كل جولة: فتح النفق على منفذ SOCKS حر (نفس كود الاتصال الحقيقي — زي ServerTester) ←
 * زمن فتح النفق ← زمن الاستجابة (HTTPS حقيقي) ← تحميل [mb] ميجا (أو 10 ثواني) ← وأثناء التحميل:
 *   - **المعالج:** وقت المعالج اللي صرفته عملية المحرّك نفسها (من /proc/<pid>/stat — المحرّكات عمليات فرعية، والملف
 *     بتاعها اسمه فيه رقم المنفذ) ← «ملّي ثانية معالج لكل ميجا» (الأهم للمقارنة) و«% معالج».
 *   - **الذاكرة:** VmRSS وأقصى VmHWM لعملية المحرّك.
 *   - **البطارية (تقريبي):** متوسط سحب التيار أثناء التحميل ناقص متوسطه والنفق فاضي قبله (BatteryManager) — بيتلغي لو الشاحن متصل.
 * والتحميل المباشر من غير نفق مرة في الأول (مرجع لسرعة الخط). الترتيب بيتعكس في الجولة التانية عشان الشبكة مايبقاش ليها
 * أفضلية لطريقة على التانية. التطبيق مستثنى من الـ VPN، فالقياس بيطلع على الشبكة الحقيقية.
 */
object EngineBench {
    private const val TAG = "Bench"
    private const val SP = "engine_bench"

    data class Sample(val connectMs: Long, val latencyMs: Long, val mbps: Double, val mb: Double, val cpuMsPerMb: Double?,
                      val cpuPct: Double?, val rssMb: Double?, val peakMb: Double?, val extraMa: Double?)

    data class Row(val id: String, val name: String, val proto: String, val ok: Int, val tries: Int, val note: String,
                   val connectMs: Long?, val latencyMs: Long?, val mbps: Double?, val mb: Double,
                   val cpuMsPerMb: Double?, val cpuPct: Double?, val rssMb: Double?, val peakMb: Double?, val extraMa: Double?)

    data class Report(val at: Long, val net: String, val directMbps: Double?, val charging: Boolean, val rows: List<Row>, val verdict: String)

    private val noProtect = object : Protector {
        override fun protect(socket: Socket) = true
        override fun protect(socket: DatagramSocket) = true
    }

    /** الاستهلاك التقريبي بالميجا: [mb] لكل طريقة في كل جولة + مرجع مباشر */
    fun estimateMb(count: Int, rounds: Int, mb: Int) = mb * (count * rounds + 1)

    suspend fun run(ctx: Context, profiles: List<ServerProfile>, rounds: Int, mb: Int, step: (String) -> Unit): Report? =
        withContext(Dispatchers.IO) {
            val net = NetworkMemory.current(ctx).second
            val charging = runCatching { ctx.getSystemService(BatteryManager::class.java).isCharging }.getOrDefault(false)
            step("تحميل مباشر من غير نفق (مرجع لسرعة الخط)…")
            val direct = runCatching { download(java.net.Proxy.NO_PROXY, mb).let { it.first * 8 / 1e6 / it.second } }.getOrNull()
            val samples = LinkedHashMap<String, MutableList<Sample?>>()
            val notes = HashMap<String, String>()
            // 2.98: كل طريقة Hysteria2 بتتقاس مرتين: بالمحرّك الأصلي وبمحرّك Xray (للمقارنة — قبل ما نشيل الأصلي)
            val items = profiles.flatMap { p ->
                if (p.protocol.isHysteria) listOf(Item(p.id, p, "Hysteria2 (الأصلي)", HyEngine.ORIGINAL), Item(p.id + "#x", p, "Hysteria2 (Xray)", HyEngine.XRAY))
                else listOf(Item(p.id, p, p.protocol.label, null))
            }
            items.forEach { samples[it.key] = ArrayList() }
            for (r in 0 until rounds) {
                val order = if (r % 2 == 0) items else items.reversed()
                for (it0 in order) {
                    if (!currentCoroutineContext().isActive) return@withContext null
                    step("الجولة ${r + 1} من $rounds · ${it0.p.name} · ${it0.proto}")
                    val s = runCatching { one(ctx, it0.p, mb, charging, it0.engine) }.getOrElse { e -> notes[it0.key] = e.describe(); null }
                    samples.getValue(it0.key).add(s)
                }
            }
            val rows = items.map { item ->
                val p = item.p
                val ok = samples.getValue(item.key).filterNotNull()
                fun med(f: (Sample) -> Double?): Double? = ok.mapNotNull(f).sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
                Row(item.key, p.name, item.proto, ok.size, samples.getValue(item.key).size, notes[item.key].orEmpty(),
                    med { it.connectMs.toDouble() }?.toLong(), med { it.latencyMs.toDouble() }?.toLong(), med { it.mbps },
                    ok.sumOf { it.mb }, med { it.cpuMsPerMb }, med { it.cpuPct }, med { it.rssMb },
                    ok.mapNotNull { it.peakMb }.maxOrNull(), med { it.extraMa })
            }
            val rep = Report(System.currentTimeMillis(), net, direct, charging, rows,
                verdict(rows, direct) + hyCompare(rows).let { if (it.isBlank()) "" else "\n$it" })
            save(ctx, rep)
            AppLog.i(TAG, text(rep))
            rep
        }

    /** طريقة واحدة في القياس — [engine] لطرق Hysteria2 بس (null = زي ما هي) */
    private data class Item(val key: String, val p: ServerProfile, val proto: String, val engine: String?)

    /** تجربة واحدة: يفتح النفق، يقيس، يقفل */
    private fun one(ctx: Context, p: ServerProfile, mb: Int, charging: Boolean, engine: String? = null): Sample {
        val store = ProfileStore.get(ctx)
        val cfg = AddressBook.applyAuto(ctx, com.redteam.snitunnel.vpn.ConfigBuilder.build(p) { store.get(it) })
            .let { c -> if (engine != null) c.copy(hyEngine = engine) else c }
        val port = java.net.ServerSocket(0).use { it.localPort }
        // 2.98.1: مكان المكوّنات من التطبيق نفسه — ServerTester.nativeLibDir بيبقى فاضي لو القياس اشتغل أول حاجة بعد فتح التطبيق
        // (كل الطرق كانت بتفشل بـ «libX.so missing» لحد ما تتصل مرة)
        val libDir = ctx.applicationInfo.nativeLibraryDir
        ServerTester.nativeLibDir = libDir
        val mgr = com.redteam.snitunnel.vpn.TunnelManager(protector = noProtect, nativeLibDir = libDir,
            workDir = ctx.cacheDir.absolutePath, socksPort = port)
        val before = children(port).keys
        val t0 = System.nanoTime()
        try {
            mgr.connect(cfg)
            val connectMs = (System.nanoTime() - t0) / 1_000_000
            val latency = ServerTester.httpsLatency(port)
            val pids = children(port).keys - before
            // النفق فاضي 3 ثواني: متوسط التيار قبل التحميل
            val idleMa = if (charging) null else currentMa(ctx, 3_000) { }
            val cpu0 = cpuMs(pids)
            val w0 = System.nanoTime()
            val samplesMa = ArrayList<Double>()
            var lastSample = 0L
            val (bytes, sec) = download(ServerTester.socksProxy(port), mb) {
                val now = System.nanoTime()
                if (!charging && now - lastSample > 500_000_000L) { lastSample = now; readMa(ctx)?.let { samplesMa += it } }
            }
            val wallMs = (System.nanoTime() - w0) / 1e6
            val cpu = cpuMs(pids) - cpu0
            val mem = mem(pids)
            val got = bytes / 1e6
            val extra = if (idleMa != null && samplesMa.size >= 3) samplesMa.average() - idleMa else null
            return Sample(connectMs, latency, bytes * 8 / 1e6 / sec, got,
                if (pids.isEmpty() || got < 0.5) null else cpu / got, if (pids.isEmpty()) null else cpu / wallMs * 100,
                mem?.first, mem?.second, extra)
        } finally {
            try { mgr.disconnect() } catch (_: Exception) {}
        }
    }

    /** تحميل لحد [mb] ميجا أو 10 ثواني — (بايتات، ثواني) */
    private fun download(proxy: java.net.Proxy, mb: Int, tick: () -> Unit = {}): Pair<Long, Double> {
        val c = java.net.URL("https://speed.cloudflare.com/__down?bytes=${mb * 1_000_000L}").openConnection(proxy) as java.net.HttpURLConnection
        c.connectTimeout = 12_000; c.readTimeout = 12_000
        try {
            val inp = c.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = System.nanoTime()
            while (System.nanoTime() - t0 < 10_000_000_000L) {
                val n = inp.read(buf); if (n < 0) break
                total += n; tick()
            }
            val sec = (System.nanoTime() - t0) / 1e9
            if (total < 50_000) throw java.io.IOException("التحميل لم يكتمل ($total بايت)")
            return total to sec
        } finally { c.disconnect() }
    }

    // ---------- عمليات المحرّك ----------

    private val clkTck: Long by lazy { runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK) }.getOrDefault(100L).coerceAtLeast(1) }

    /** العمليات الفرعية للتطبيق اللي سطر تشغيلها فيه رقم المنفذ (ملف الإعداد باسم المنفذ) — pid ← سطر التشغيل */
    private fun children(port: Int): Map<Int, String> {
        val me = android.os.Process.myPid()
        val out = HashMap<Int, String>()
        File("/proc").listFiles()?.forEach { d ->
            val pid = d.name.toIntOrNull() ?: return@forEach
            if (pid == me) return@forEach
            val st = runCatching { File(d, "stat").readText() }.getOrNull() ?: return@forEach
            val f = st.substringAfterLast(')').trim().split(' ')
            if (f.getOrNull(1)?.toIntOrNull() != me) return@forEach
            val cmd = runCatching { File(d, "cmdline").readText().replace('\u0000', ' ') }.getOrNull() ?: return@forEach
            if (cmd.contains(port.toString())) out[pid] = cmd
        }
        return out
    }

    /** وقت المعالج (مستخدم + نظام) للعمليات دي بالملّي ثانية */
    private fun cpuMs(pids: Set<Int>): Double = pids.sumOf { pid ->
        runCatching {
            val f = File("/proc/$pid/stat").readText().substringAfterLast(')').trim().split(' ')
            // بعد ')': الحقل 0 = الحالة، utime = 11، stime = 12
            (f[11].toLong() + f[12].toLong()) * 1000.0 / clkTck
        }.getOrDefault(0.0)
    }

    /** (VmRSS، VmHWM) بالميجا — مجموع العمليات */
    private fun mem(pids: Set<Int>): Pair<Double, Double>? {
        if (pids.isEmpty()) return null
        var rss = 0.0; var hwm = 0.0
        pids.forEach { pid ->
            runCatching { File("/proc/$pid/status").readLines() }.getOrNull()?.forEach { l ->
                fun kb() = l.filter { it.isDigit() }.toDoubleOrNull() ?: 0.0
                if (l.startsWith("VmRSS:")) rss += kb() / 1024
                if (l.startsWith("VmHWM:")) hwm += kb() / 1024
            }
        }
        return rss to hwm
    }

    // ---------- البطارية ----------

    /** التيار الحالي بالملّي أمبير (موجب = سحب) — بعض الأجهزة بتكتبه ميكرو وبعضها ملّي، وبعضها بالسالب */
    private fun readMa(ctx: Context): Double? {
        val v = runCatching { ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }
            .getOrNull() ?: return null
        if (v == 0 || v == Int.MIN_VALUE) return null
        val a = kotlin.math.abs(v.toDouble())
        return if (a > 20_000) a / 1000 else a
    }

    private fun currentMa(ctx: Context, ms: Long, between: () -> Unit): Double? {
        val xs = ArrayList<Double>()
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { readMa(ctx)?.let { xs += it }; between(); Thread.sleep(250) }
        return if (xs.size >= 3) xs.average() else null
    }

    // ---------- الخلاصة ----------

    /**
     * معيار «الهدر» (الخطوة 3 من الخطة): AmneziaWG بيصرف معالج لكل ميجا أكتر من 1.5 مرة من Hysteria2، أو سرعته أقل من 70%
     * منه على نفس الشبكة ← Rust ممكن يفيد. غير كده ← يفضل Go. القرار النهائي لعلي.
     */
    fun verdict(rows: List<Row>, direct: Double?): String {
        val awg = rows.filter { it.proto.contains("Amnezia", true) && it.ok > 0 }.minByOrNull { it.cpuMsPerMb ?: Double.MAX_VALUE }
        val hy = rows.filter { it.proto.contains("Hysteria", true) && it.ok > 0 }.minByOrNull { it.cpuMsPerMb ?: Double.MAX_VALUE }
        if (awg == null || hy == null) return "تحتاج المقارنة طريقة AmneziaWG وطريقة Hysteria2 تعملان على هذه الشبكة."
        val cpuRatio = if (awg.cpuMsPerMb != null && hy.cpuMsPerMb != null && hy.cpuMsPerMb > 0) awg.cpuMsPerMb / hy.cpuMsPerMb else null
        val speedRatio = if (awg.mbps != null && hy.mbps != null && hy.mbps > 0) awg.mbps / hy.mbps else null
        val line = buildString {
            cpuRatio?.let { append("معالج AmneziaWG لكل ميغابايت = ${f2(it)}× Hysteria2") }
            speedRatio?.let { if (isNotEmpty()) append(" · "); append("سرعته = ${(it * 100).toInt()}% من Hysteria2") }
            direct?.let { d -> awg.mbps?.let { if (isNotEmpty()) append(" · "); append("و${(it / d * 100).toInt()}% من سرعة الخط") } }
        }
        val waste = (cpuRatio != null && cpuRatio > 1.5) || (speedRatio != null && speedRatio < 0.7)
        return if (waste) "يوجد هدر في AmneziaWG ($line) — محرّك Rust قد يفيد (الخطوة 3)."
        else "لا يوجد هدر واضح في AmneziaWG ($line) — يبقى بـ Go."
    }

    /**
     * 2.98: Hysteria2 بمحرّك Xray قصاد الأصلي على نفس الطريقة — المعيار: سرعته 90% أو أكتر من الأصلي ومعالجه لكل ميجا
     * مش أكتر من 1.3 مرة ← «زيه أو أحسن» (نشيل الأصلي بموافقة علي). فاضي لو مفيش الاتنين.
     */
    fun hyCompare(rows: List<Row>): String {
        val pairs = rows.filter { it.id.endsWith("#x") && it.ok > 0 }.mapNotNull { x ->
            rows.firstOrNull { it.id == x.id.removeSuffix("#x") && it.ok > 0 }?.let { o -> o to x }
        }
        if (pairs.isEmpty()) {
            val xFail = rows.firstOrNull { it.id.endsWith("#x") && it.ok == 0 }
            return if (xFail != null) "Hysteria2 بمحرّك Xray: فشل — ${xFail.note.ifBlank { "بدون رسالة" }}" else ""
        }
        val (o, x) = pairs.first()
        val speed = if (o.mbps != null && x.mbps != null && o.mbps > 0) x.mbps / o.mbps else null
        val cpu = if (o.cpuMsPerMb != null && x.cpuMsPerMb != null && o.cpuMsPerMb > 0) x.cpuMsPerMb / o.cpuMsPerMb else null
        val line = buildString {
            speed?.let { append("سرعته ${(it * 100).toInt()}% من الأصلي") }
            cpu?.let { if (isNotEmpty()) append(" · "); append("معالجه لكل ميغابايت ${f2(it)}×") }
            if (o.rssMb != null && x.rssMb != null) { if (isNotEmpty()) append(" · "); append("ذاكرة ${f1(x.rssMb)} مقابل ${f1(o.rssMb)} ميغابايت") }
        }
        val good = (speed == null || speed >= 0.9) && (cpu == null || cpu <= 1.3)
        return "Hysteria2 بمحرّك Xray: $line — " + if (good) "مثل الأصلي أو أفضل ✓" else "أقل من الأصلي ✗"
    }

    private fun f1(v: Double?) = v?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)

    fun rowLine(r: Row): String = if (r.ok == 0) "${r.name} (${r.proto}): فشل ${r.tries} من ${r.tries}" + (if (r.note.isNotBlank()) " — ${r.note}" else "")
        else "${r.name} (${r.proto}): فتح النفق ${r.connectMs} ms · استجابة ${r.latencyMs} ms · ${f1(r.mbps)} Mbps · " +
            "معالج ${f1(r.cpuMsPerMb)} ms لكل ميغابايت (${f1(r.cpuPct)}%) · ذاكرة ${f1(r.rssMb)} ميغابايت (أقصى ${f1(r.peakMb)})" +
            (r.extraMa?.let { " · بطارية +${f1(it)} mA أثناء التحميل" } ?: "") + (if (r.ok < r.tries) " · نجح ${r.ok} من ${r.tries}" else "")

    fun text(r: Report): String = buildString {
        append("قياس المحرّكات — ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(r.at))} — ${r.net}\n")
        append("التحميل المباشر من غير نفق: ${f1(r.directMbps)} Mbps")
        if (r.charging) append(" · الشاحن متصل (قياس البطارية متوقف)")
        append('\n')
        r.rows.forEach { append("• ").append(rowLine(it)).append('\n') }
        append("الخلاصة: ").append(r.verdict)
    }

    // ---------- الحفظ (آخر 5) ----------

    private fun save(ctx: Context, r: Report) {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(sp.getString("all", "[]")) }.getOrDefault(JSONArray())
        val o = JSONObject().put("at", r.at).put("net", r.net).put("direct", r.directMbps ?: -1.0).put("charging", r.charging)
            .put("verdict", r.verdict).put("rows", JSONArray().apply {
                r.rows.forEach { w ->
                    put(JSONObject().put("id", w.id).put("name", w.name).put("proto", w.proto).put("ok", w.ok).put("tries", w.tries)
                        .put("note", w.note).put("connect", w.connectMs ?: -1L).put("lat", w.latencyMs ?: -1L).put("mbps", w.mbps ?: -1.0)
                        .put("mb", w.mb).put("cpu", w.cpuMsPerMb ?: -1.0).put("pct", w.cpuPct ?: -1.0).put("rss", w.rssMb ?: -1.0)
                        .put("peak", w.peakMb ?: -1.0).put("ma", w.extraMa ?: -9999.0))
                }
            })
        val list = (0 until arr.length()).map { arr.getJSONObject(it) } + o
        sp.edit().putString("all", JSONArray(list.takeLast(5)).toString()).apply()
    }

    fun history(ctx: Context): List<Report> {
        val arr = runCatching { JSONArray(ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("all", "[]")) }.getOrNull() ?: return emptyList()
        fun JSONObject.d(k: String) = optDouble(k, -1.0).takeIf { it >= 0 }
        fun JSONObject.l(k: String) = optLong(k, -1).takeIf { it >= 0 }
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                val rs = o.getJSONArray("rows")
                Report(o.getLong("at"), o.optString("net"), o.d("direct"), o.optBoolean("charging"), (0 until rs.length()).map { j ->
                    val w = rs.getJSONObject(j)
                    Row(w.optString("id"), w.optString("name"), w.optString("proto"), w.optInt("ok"), w.optInt("tries"), w.optString("note"),
                        w.l("connect"), w.l("lat"), w.d("mbps"), w.optDouble("mb", 0.0), w.d("cpu"), w.d("pct"), w.d("rss"), w.d("peak"),
                        w.optDouble("ma", -9999.0).takeIf { it > -9000 })
                }, o.optString("verdict"))
            }.getOrNull()
        }.reversed()
    }
}
