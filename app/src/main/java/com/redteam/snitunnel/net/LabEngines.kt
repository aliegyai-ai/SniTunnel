package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

// ───────────────────────── Cloudflare Hunter ─────────────────────────

object CloudflareHunter {
    private fun domain(ctx: Context) = CredentialsRepository(ctx).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim() ?: "snitunnel.site"

    /** TLS لعنوان بـ SNI دومينك + التأكد من الشهادة = العنوان ده بيوصل لسيرفرك عبر Cloudflare */
    internal fun probe(ip: String, sni: String, timeout: Int): Long? = try {
        val t = System.nanoTime()
        Socket().use { raw ->
            raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeout)
            raw.soTimeout = timeout
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, sni, 443, true) as SSLSocket
            s.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(sni, s.session)) null
            else (System.nanoTime() - t) / 1_000_000
        }
    } catch (_: Exception) { null }

    /** سرعة تحميل حقيقية من عنوان معيّن (speed.cloudflare.com متاح على أي عنوان Cloudflare) */
    internal fun speed(ip: String, seconds: Int = 4, bytes: Long = 20_000_000): Double? = try {
        Socket().use { raw ->
            raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), 5000)
            raw.soTimeout = 8000
            val host = "speed.cloudflare.com"
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
            s.startHandshake()
            s.outputStream.write("GET /__down?bytes=$bytes HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            val inp = s.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = System.nanoTime()
            while (System.nanoTime() - t0 < seconds * 1_000_000_000L) {
                val n = inp.read(buf); if (n < 0) break
                total += n
            }
            val sec = (System.nanoTime() - t0) / 1e9
            if (total < 50_000) null else total * 8 / 1e6 / sec
        }
    } catch (_: Exception) { null }

    enum class Mode(val title: String, val desc: String) {
        QUICK("سريع", "يوسّع من العناوين التي نجحت على هذه الشبكة (~30 ثانية)"),
        NORMAL("عادي", "ما نجح + خريطة متوازنة من كل نطاقات Cloudflare"),
        DEEP("عميق", "كل النطاقات بعيّنة كبيرة — يستغرق وقتاً")
    }

    /**
     * verdict: SERVER = سيرفرك رد (أخضر)، CF_ONLY = Cloudflare بس (أصفر)، null = عدّى المصافحة بس (ماتأكّدش).
     * stable = كام مرة من 3 وصل لسيرفرك.
     */
    data class Hit(
        val ip: String, val ms: Long, val mbps: Double? = null,
        val verdict: AddressProbe.Verdict? = null, val why: String = "", val colo: String = "",
        val stable: Int = 0, val reason: String = ""
    )

    data class Progress(val done: Int, val total: Int, val stage: String)
    /** ملخّص نطاق: كام اتجرّب، كام رد، كام وصل لسيرفرك */
    data class RangeStat(val label: String, val tried: Int, val answered: Int, val server: Int) {
        val line: String get() = when {
            tried >= 4 && answered == 0 -> "$label: مغلق غالباً (جُرِّب $tried ولم يردّ أي منها)"
            server > 0 -> "$label: يعمل ✓ ($server وصلوا لخادمك من $tried)"
            answered > 0 -> "$label: Cloudflare يردّ ($answered من $tried) لكن لم يتأكد أي منها"
            else -> "$label: جُرِّب $tried دون ردّ"
        }
    }
    data class Report(val hits: List<Hit>, val ranges: List<RangeStat>, val mode: Mode,
                      val tried: Int, val newNetwork: Boolean, val net: String)

    /**
     * الهنتر الذكي — على الشبكة الحالية بس:
     * ١) مرشحين: جيران العناوين اللي نجحت هنا (من الدفتر وذاكرة الهنتر)، وبعدها خريطة متوازنة لكل النطاقات
     *    (من غير الشبكات اللي اتقفلت قريب). العشوائي آخر حل لو الشبكة جديدة خالص.
     * ٢) فلتر سريع بالمصافحة (10 مع بعض).
     * ٣) أحسن 15 → فحص حقيقي (بانر SSH من سيرفرك).
     * ٤) أحسن 5 ناجحين → يتفحصوا 3 مرات (ثبات).
     * ٥) أحسن 3 ثابتين → سرعة.
     * النتايج بتتسجّل في الدفتر: الأخضر اللي اتأكّد بس، والأصفر بسببه.
     */
    suspend fun hunt(ctx: Context, mode: Mode = Mode.NORMAL, onProgress: (Progress) -> Unit = {}): Report = withContext(Dispatchers.IO) {
        val sni = domain(ctx)
        val (netKey, netName) = AddressBook.net(ctx)
        val mem = HunterMemory(ctx)
        val rnd = java.util.Random()
        val avoid = mem.dead(netKey)

        // البذور: عناوين IP شغّالة على الشبكة دي من الدفتر، وبعدها شبكات نجحت في ذاكرة الهنتر
        val bookSeeds = AddressBook.ranked(ctx, netKey).filter { it.isIp && AddressBook.usable(it, netKey) }.map { it.host }
        val memSeeds = mem.good(netKey).take(8).map { "$it.${1 + rnd.nextInt(254)}" }
        val seeds = (bookSeeds.take(8) + memSeeds).distinct().take(10)
        val newNetwork = seeds.isEmpty()

        val cand = LinkedHashMap<String, String>()   // عنوان ← سبب ترشيحه
        fun addAll(l: List<Pair<String, String>>, cap: Int) { for ((ip, why) in l) { if (cand.size >= cap) break; cand.putIfAbsent(ip, why) } }
        val (nearCap, total) = when (mode) {
            Mode.QUICK -> 60 to 60
            Mode.NORMAL -> 60 to 220
            Mode.DEEP -> 90 to 650
        }
        seeds.forEach { cand.putIfAbsent(it, "نجح هنا من قبل") }
        seeds.forEach { s -> addAll(HuntPlanner.neighbors(s, n24 = 4, n20 = 3, n16 = 1, avoid = avoid, rnd = rnd), nearCap) }
        val randomCount = when {
            mode == Mode.QUICK && !newNetwork -> 0
            mode == Mode.QUICK -> 80             // شبكة جديدة: عينة متوازنة صغيرة
            else -> total - cand.size
        }
        if (randomCount > 0) addAll(HuntPlanner.balanced(randomCount, avoid + cand.keys.map { HuntPlanner.key24(it) }.toSet(), rnd)
            .map { it to "عينة متوازنة" }, cand.size + randomCount)
        val ips = cand.keys.toList()

        // ٢) فلتر سريع
        val done = java.util.concurrent.atomic.AtomicInteger()
        val sem = Semaphore(10)
        val first = coroutineScope {
            ips.map { ip -> async { sem.withPermit {
                val ms = probe(ip, sni, 4000)
                onProgress(Progress(done.incrementAndGet(), ips.size, "مرشّح سريع"))
                ip to ms
            } } }.awaitAll()
        }
        val answered = first.filter { it.second != null }.map { it.first to it.second!! }.sortedBy { it.second }
        // لو ولا عنوان رد: النت غالباً واقع — مانسجّلش فشل في الذاكرة
        if (answered.isNotEmpty()) mem.update(netKey, first.map { it.first to (it.second != null) })

        // ٣) فحص حقيقي لأحسن 15 (البذور وجيرانها ليهم أولوية لو قريبين في الزمن)
        val top = answered.sortedWith(compareBy<Pair<String, Long>> { if (cand[it.first] == "عينة متوازنة") 1 else 0 }
            .thenBy { it.second / 150 }.thenBy { it.second }).take(15)
        val preferPort = AddressBook.preferredPort(netKey)
        val done2 = java.util.concurrent.atomic.AtomicInteger()
        val sem2 = Semaphore(5)
        val real = coroutineScope {
            top.map { (ip, ms) -> async { sem2.withPermit {
                val r = AddressProbe.real(ip, sni, preferPort)
                onProgress(Progress(done2.incrementAndGet(), top.size, "تأكيد حقيقي"))
                Triple(ip, ms, r)
            } } }.awaitAll()
        }
        mem.update(netKey, emptyList(), real.filter { it.third.ok }.map { it.first })

        // ٤) ثبات: أحسن 5 ناجحين يتفحصوا مرتين كمان
        val winners = real.filter { it.third.ok }.sortedBy { it.third.ms ?: Long.MAX_VALUE }.take(5)
        val done3 = java.util.concurrent.atomic.AtomicInteger()
        val stab = coroutineScope {
            winners.map { (ip, _, r0) -> async { sem2.withPermit {
                val more = (1..2).map { AddressProbe.real(ip, sni, r0.port ?: 443) }
                onProgress(Progress(done3.incrementAndGet(), winners.size, "اختبار ثبات"))
                val all = listOf(r0) + more
                val oks = all.filter { it.ok }
                ip to (oks.size to (oks.mapNotNull { it.ms }.sorted().let { l -> l.getOrNull(l.size / 2) } ?: r0.ms ?: 0L))
            } } }.awaitAll().toMap()
        }

        // ٥) سرعة لأحسن 3 ثابتين (سرعة Cloudflare من العنوان ده — مؤشر)
        val ranked = winners.sortedWith(compareByDescending<Triple<String, Long, AddressProbe.Result>> { stab[it.first]?.first ?: 1 }
            .thenBy { stab[it.first]?.second ?: Long.MAX_VALUE })
        val speeds = HashMap<String, Double?>()
        ranked.take(3).forEachIndexed { i, (ip, _, _) ->
            onProgress(Progress(i, 3.coerceAtMost(ranked.size), "سرعة"))
            speeds[ip] = speed(ip)
        }

        // النتيجة
        val hits = ArrayList<Hit>()
        ranked.forEach { (ip, _, r) ->
            val (st, med) = stab[ip] ?: (1 to (r.ms ?: 0L))
            hits += Hit(ip, med, speeds[ip], AddressProbe.Verdict.SERVER, cand[ip].orEmpty(), r.colo, st, r.reason)
        }
        real.filter { it.first !in stab.keys }.forEach { (ip, ms, r) ->
            hits += Hit(ip, r.ms ?: ms, null, r.verdict, cand[ip].orEmpty(), r.colo, if (r.ok) 1 else 0, r.reason)
        }
        answered.filter { a -> top.none { it.first == a.first } }.take(10).forEach { (ip, ms) ->
            hits += Hit(ip, ms, null, null, cand[ip].orEmpty(), "", 0, "اجتاز المصافحة فقط — لم يُفحص فحصاً حقيقياً بعد")
        }
        save(ctx, netKey, hits)

        val byRange = ips.groupBy { HuntPlanner.rangeOf(it)?.label ?: "غير Cloudflare" }.map { (label, l) ->
            val set = l.toSet()
            RangeStat(label, l.size, answered.count { it.first in set }, real.count { it.first in set && it.third.ok })
        }.sortedWith(compareByDescending<RangeStat> { it.server }.thenByDescending { it.answered }.thenByDescending { it.tried })

        Report(hits, byRange, mode, ips.size, newNetwork, netName)
    }

    private fun save(ctx: Context, netKey: String, hits: List<Hit>) {
        // الأخضر: اللي اتأكّد إنه بيوصل لسيرفرك. الأصفر: أول 5 Cloudflare بس (بسببهم). اللي ماتأكّدش مايتضافش
        hits.filter { it.verdict == AddressProbe.Verdict.SERVER }.forEach { h ->
            AddressBook.add(ctx, listOf(h.ip), "hunter", h.why)
            AddressBook.record(ctx, h.ip, true, h.ms, h.mbps, netKey, colo = h.colo,
                why = if (h.stable >= 3) "ثابت 3/3" else "نجح ${h.stable}/3")
        }
        hits.filter { it.verdict == AddressProbe.Verdict.CF_ONLY }.take(5).forEach { h ->
            AddressBook.add(ctx, listOf(h.ip), "hunter", h.why)
            AddressBook.recordCf(ctx, h.ip, h.reason, h.ms, netKey, colo = h.colo)
        }
    }

    /** أحسن عناوين IP شغّالة على الشبكة الحالية — من دفتر العناوين (المصدر الوحيد) */
    fun saved(ctx: Context): List<Hit> {
        val net = AddressBook.net(ctx).first
        return AddressBook.ranked(ctx, net).filter { it.isIp && AddressBook.usable(it, net) }.take(10).map { e ->
            val st = e.on(net)!!
            Hit(e.host, st.ms.coerceAtLeast(0), st.mbps.takeIf { it > 0 }, AddressProbe.Verdict.SERVER, e.why, st.colo,
                reason = AddressBook.summary(e, net))
        }
    }
}

// ───────────────────────── Speed Test ─────────────────────────

object SpeedLab {
    data class Result(
        val at: Long, val net: String, val server: String,
        val directPing: Long?, val directJitter: Long?, val directMbps: Double?, val directFails: Int,
        val tunnelPing: Long?, val tunnelMbps: Double?
    ) {
        fun toJson() = JSONObject().put("at", at).put("net", net).put("server", server)
            .put("dp", directPing ?: -1).put("dj", directJitter ?: -1).put("dm", directMbps ?: -1.0).put("df", directFails)
            .put("tp", tunnelPing ?: -1).put("tm", tunnelMbps ?: -1.0)
        companion object {
            fun from(o: JSONObject) = Result(o.getLong("at"), o.optString("net"), o.optString("server"),
                o.optLong("dp", -1).takeIf { it >= 0 }, o.optLong("dj", -1).takeIf { it >= 0 },
                o.optDouble("dm", -1.0).takeIf { it >= 0 }, o.optInt("df"),
                o.optLong("tp", -1).takeIf { it >= 0 }, o.optDouble("tm", -1.0).takeIf { it >= 0 })
        }
    }

    /** 8 طلبات صغيرة: الوسيط = زمن الاستجابة، ومتوسط الفروق = التذبذب، وعدد الفاشل */
    private fun pings(proxy: Proxy, n: Int = 8): Triple<Long?, Long?, Int> {
        val times = mutableListOf<Long>(); var fails = 0
        repeat(n) {
            try {
                val t = System.nanoTime()
                Socket(proxy).use { s ->
                    s.soTimeout = 5000
                    val addr = if (proxy == Proxy.NO_PROXY) InetSocketAddress("cp.cloudflare.com", 80)
                        else InetSocketAddress.createUnresolved("cp.cloudflare.com", 80)
                    s.connect(addr, 5000)
                    s.getOutputStream().write("GET /generate_204 HTTP/1.1\r\nHost: cp.cloudflare.com\r\nConnection: close\r\n\r\n".toByteArray())
                    s.getInputStream().bufferedReader().readLine() ?: throw java.io.IOException()
                }
                times += (System.nanoTime() - t) / 1_000_000
            } catch (_: Exception) { fails++ }
        }
        if (times.isEmpty()) return Triple(null, null, fails)
        val med = times.sorted()[times.size / 2]
        val jitter = if (times.size > 1) times.zipWithNext { a, b -> kotlin.math.abs(a - b) }.average().toLong() else 0
        return Triple(med, jitter, fails)
    }

    suspend fun run(ctx: Context, active: ServerProfile?, onStage: (String) -> Unit): Result = withContext(Dispatchers.IO) {
        val net = NetworkMemory.current(ctx).second
        onStage("Direct latency")
        val (dp, dj, df) = pings(Proxy.NO_PROXY)
        onStage("Direct download")
        val dm = runCatching { ServerTester.downloadMbpsVia(Proxy.NO_PROXY, 6) }.getOrNull()
        var tp: Long? = null; var tm: Double? = null
        val connected = VpnStateHolder.status.value == VpnStatus.CONNECTED
        if (connected) {
            onStage("Tunnel latency")
            val proxy = ServerTester.socksProxy(1080)
            tp = pings(proxy, 4).first
            onStage("Tunnel download")
            tm = runCatching { ServerTester.downloadMbpsVia(proxy, 6) }.getOrNull()
        } else if (active != null) {
            onStage("Tunnel test (${active.name})")
            ServerTester.appContext = ctx.applicationContext
            ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
            val r = ServerTester.test(active, measureSpeed = true)
            if (r.ok) { tp = r.latencyMs; tm = r.mbps }
        }
        val res = Result(System.currentTimeMillis(), net, active?.name ?: "", dp, dj, dm, df, tp, tm)
        val sp = ctx.getSharedPreferences("lab", Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString("speed_history", "[]")) } catch (_: Exception) { JSONArray() }
        val list = (0 until arr.length()).map { arr.getJSONObject(it) } + res.toJson()
        sp.edit().putString("speed_history", JSONArray(list.takeLast(40)).toString()).apply()
        res
    }

    fun history(ctx: Context): List<Result> = try {
        val a = JSONArray(ctx.getSharedPreferences("lab", Context.MODE_PRIVATE).getString("speed_history", "[]"))
        (0 until a.length()).map { Result.from(a.getJSONObject(it)) }.reversed()
    } catch (_: Exception) { emptyList() }

    fun clear(ctx: Context) = ctx.getSharedPreferences("lab", Context.MODE_PRIVATE).edit().remove("speed_history").apply()
}

// ───────────────────────── Tournament ─────────────────────────

object Tournament {
    data class Entry(val profile: ServerProfile, val result: TestResult?) {
        /** ترتيب: الشغال أولاً، بالأسرع تحميلاً، وبعدين الأقل استجابة */
        val sortKey get() = Triple(if (result?.ok == true) 0 else 1, -(result?.mbps ?: 0.0), result?.latencyMs ?: Long.MAX_VALUE)
    }

    /** كل سيرفر لوحده بالدور عشان القياسات ماتأثرش على بعض */
    suspend fun run(ctx: Context, servers: List<ServerProfile>, onEach: (ServerProfile, TestResult?) -> Unit): List<Entry> {
        ServerTester.appContext = ctx.applicationContext
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        val net = NetworkMemory.current(ctx).first
        val out = mutableListOf<Entry>()
        for (p in servers) {
            onEach(p, null)
            val r = ServerTester.test(p, measureSpeed = true)
            if (r.ok) NetworkMemory.recordSuccess(ctx, net, p.id, r.latencyMs) else NetworkMemory.recordFailure(ctx, net, p.id)
            out += Entry(p, r)
            onEach(p, r)
        }
        return out.sortedWith(compareBy({ it.sortKey.first }, { it.sortKey.second }, { it.sortKey.third }))
    }
}
