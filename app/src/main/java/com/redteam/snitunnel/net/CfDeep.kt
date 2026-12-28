package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.net.CfPicker.Addr
import com.redteam.snitunnel.net.CfPicker.End
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/**
 * 2.99.52 — «البحث العميق»: عناوين Cloudflare شغّالة **لحد الخادم** على الشبكة دي، بأقل وقت وبيانات.
 *
 * قبل كده: فحص TCP لحد 64 عنوان (لحد دقيقتين)، وبعدين كل عنوان بيتجرّب من الأول في مصافحة وقناة واختبار، ومعظمه بيقع هناك.
 * هنا كل عنوان بياخد اتصال واحد لحد ما القناة تفتح وتفضل مفتوحة (`snscan cfdeep`، راجع native/snscan/src/deep.rs)، و[CfPicker]
 * بيختار الجاي بعد كل نتيجة. العنوان الميت حوالي 60 بايت، والشغّال حوالي 4–5 كيلو.
 *
 * الذاكرة لكل شبكة: اللي نجح (بيتجرّب الأول، ومنه [spares])، واللي اتقفل (بيرتاح [REST_MS] — القفل على فودافون حوالي 2–3 ساعات)،
 * ونتيجة كل /24 (بتقدم وبتضعف بنص عمر [HALF_MS]).
 */
object CfDeep {
    private const val TAG = "CfDeep"
    private const val PREF = "cf_deep"
    private const val REST_MS = 150 * 60_000L
    private const val HALF_MS = 6 * 3600_000L
    private const val GOOD_MS = 24 * 3600_000L
    /**
     * داتا الموبايل: [WAVE] عنوان، ونستنى أول رد [WAVE_NS]، وبعد أول ناجح [CALM] في الثانية بس — على شبكة مفتوحة 16 كفاية، والـ 30 اللي كانوا
     * بيطلعوا قبل أول رد كانوا بيوصّلوا الاستكشاف لـ 41 اتصال في 10 ثواني (معمل: قفل Cloudflare كله دقيقتين)
     */
    private const val WAVE = 16
    private const val WAVE_NS = 600_000_000L
    private const val CALM = 8

    /** [ms] = من فتح الاتصال لحد رد الخادم، [rtt] = رايح جاي جوه القناة، [colo] = مركز بيانات Cloudflare */
    data class Good(val ip: String, val port: Int, val ms: Int, val rtt: Int = 0, val colo: String = "", val at: Long = System.currentTimeMillis())

    /**
     * OPEN لقينا · NAME العناوين بتفتح والاسم بيتقطع عندها كلها (جرّب التقسيم) · ORIGIN وصلنا لـ Cloudflare وهي مش واصلة للخادم ·
     * CLOSED ولا عنوان فتح · OFFLINE النت نفسه · UNKNOWN خلص الوقت أو البيانات قبل الحكم
     */
    enum class State { OPEN, NAME, ORIGIN, CLOSED, OFFLINE, UNKNOWN }

    data class Found(val good: List<Good>, val state: State, val tried: Int, val tcp: Int, val bytes: Long, val ms: Long) {
        /** سطر للسجل والواجهة */
        fun line(): String = "فُحص $tried عنواناً في ${"%.1f".format(java.util.Locale.US, ms / 1000.0)} ثانية (${bytes / 1024} كيلوبايت) — " + when (state) {
            State.OPEN -> "${good.size} يصل إلى خادمك، الأسرع ${good.minOf { it.ms }} ms"
            State.NAME -> "$tcp يفتح والاسم يُقطع عندها كلها"
            State.ORIGIN -> "Cloudflare تردّ لكنها لا تصل إلى خادمك"
            State.CLOSED -> "لم يردّ أي عنوان"
            State.OFFLINE -> "الإنترنت متوقف"
            State.UNKNOWN -> "$tcp يفتح ولا شيء يصل إلى خادمك"
        }
    }

    /** اللي بنطلبه من كل عنوان. [kind]: ws · up (HTTPUpgrade) · http (XHTTP) · edge (شهادة ورد Cloudflare بس) */
    data class Ask(val host: String, val path: String = "/", val sni: String = host, val kind: String = "ws", val tls: Boolean = true) {
        companion object {
            /** من طريقة عبر Cloudflare — نفس فحص [AddressPool.probeFor]. null = الطريقة مش عبر Cloudflare، أو على UDP (HTTP/3) — الفحص ده TCP */
            fun of(p: ServerProfile): Ask? {
                if (!p.protocol.isXray || p.vSecurity.equals("reality", true) || p.vHost.isBlank() || p.vNetwork == "xhttp" && p.vAlpn.trim() == "h3") return null
                val path = p.vPath.ifBlank { when (p.protocol) { ProtocolType.TROJAN -> "/trojan"; ProtocolType.VMESS -> "/"; else -> "/vless" } }
                val tls = p.vSecurity.equals("tls", true)
                val (kind, pa) = when (p.vNetwork) {
                    "ws" -> "ws" to path
                    "httpupgrade" -> "up" to path
                    "xhttp" -> "http" to path.trimEnd('/') + "/probe"
                    else -> if (tls) "edge" to "/" else return null
                }
                return Ask(p.vHost.trim(), pa, p.vSni.trim().ifBlank { p.vHost.trim() }, kind, tls)
            }
        }
    }

    /** حدود البحث. [tries] = بعد كام عنوان من غير ولا TCP واحد نقول «مقفول» */
    data class Limits(val want: Int, val gentle: Boolean, val maxBytes: Long, val maxMs: Long, val tries: Int = 400, val tcpMs: Int = 950,
                      val holdMs: Int = 2000, val frag: Int = 0) {
        /** الهادي (داتا الموبايل): 30 اتصال جديد في الثانية — نص اللي فحص TCP القديم كان بيعمله على شبكة مقفولة */
        val rate get() = if (gentle) 30 else 150
        val conc get() = if (gentle) 40 else 160
    }

    // ---------- اللي التطبيق بينادي عليه ----------

    /**
     * [want] عنوان شغّال لحد الخادم. اللي نجح قبل كده الأول، وبعده [seeds] (IP أو IP:منفذ)، وبعده البحث. بيقف أول ما يكفّي أو
     * توصل [maxBytes]/[maxMs]. [skip] = عناوين مش عاوزينها. [onPass]: أول ما عنوان يعدّي كل المراحل، قبل ما نتأكد إنه بيفضل مفتوح (حوالي ثانيتين) — عشان
     * الاختبار الكامل يبدأ بدري.
     */
    suspend fun find(ctx: Context, ask: Ask, want: Int, netKey: String, gentle: Boolean, maxBytes: Long = 400_000, maxMs: Long = 30_000,
                     seeds: List<String> = emptyList(), frag: Int = 0, skip: Collection<String> = emptyList(), onPass: (Good) -> Unit = {}): Found =
        go(ctx, ask, netKey, seeds, Limits(want, gentle, maxBytes, maxMs, frag = frag), skip, onPass)

    /**
     * Cloudflare مفتوح على الشبكة دي؟ (بدل انتظار الدقيقتين في فحص المنافذ.) بيقف مع أول عنوان يوصل، أو بعد [tries] عنوان من
     * نطاقات مختلفة من غير ولا رد — لو عُشر العناوين مفتوح، فرصة إن 64 عنوان يغلطوا حوالي 1 في 1000.
     */
    suspend fun alive(ctx: Context, ask: Ask, netKey: String, gentle: Boolean, tries: Int = 64, seeds: List<String> = emptyList()): Found =
        go(ctx, ask, netKey, seeds, Limits(1, gentle, 60_000, 10_000, tries, tcpMs = 1500, holdMs = 0), emptyList()) {}

    /** عناوين جاهزة من الذاكرة من غير أي شبكة: الأحدث، ومن بلوكات مختلفة، ومن غير اللي اتقفل. [not] = اللي شغّالين دلوقتي، [tls] = false للطرق من غير TLS */
    fun spares(ctx: Context, netKey: String, n: Int = 4, not: Collection<String> = emptyList(), port: Int? = null, tls: Boolean = true): List<Good> =
        load(ctx, netKey, tls).ready(System.currentTimeMillis()).filter { it.ip !in not && !CfIps.isDead(it.ip) && (port == null || it.port == port) }.let(::spread).take(n)

    /** عنوان وقف وإحنا بنستعمله ← يرتاح */
    fun closed(ctx: Context, netKey: String, ip: String) = listOf(true, false).forEach { tls -> edit(ctx, netKey, tls) { it.close(ip, System.currentTimeMillis()) } }

    /**
     * 2.99.64 «مستكشف الأرقام» (#127): [hunt] هو اللي بيختار العناوين. الصبر على قد الخط: مشوار 300 مللي ثانية مايتعاملش زي 30. والخط اتزحم وإحنا
     * بنفحص؟ اللي ماردّش مايتحسبش عليه ([NumberHunt.forgive]).
     */
    suspend fun around(ctx: Context, ask: Ask, netKey: String, hunt: NumberHunt, want: Int, maxMs: Long = 25_000, onPass: (Good) -> Unit = {}): Found = withContext(Dispatchers.IO) {
        fun rtt() = (1..3).mapNotNull { AddressPool.check("1.1.1.1", 443, 4000) }.minOrNull()
        val r = rtt(); val lim = Limits(want, false, want * 9_000L + 200_000, maxMs, tcpMs = patience(r))
        hunt.begin()
        val f = search({ a, e -> ToolBox.start(ctx, ToolBox.ENGINE, a, e) }, ask, lim, hunt, onPass)
        val after = rtt()
        if (after == null || after > lim.tcpMs * .6 || r != null && after > r * 4 + 200) { hunt.forgive(); AppLog.i(TAG, "الخط مزدحم الآن (زمن الرد ${after ?: "—"} مللي ثانية) — ما لم يردّ يُعاد فحصه لاحقاً") }
        if (f.good.isNotEmpty()) edit(ctx, netKey, ask.tls) { it.add(f.good, System.currentTimeMillis()) }
        f.good.forEach { CfIps.ok(it.ip, it.ms.toLong()) }
        AppLog.i(TAG, "مستكشف الأرقام: ${f.line()}")
        f
    }
    /** مهلة فتح الاتصال من زمن رد الخط نفسه */
    internal fun patience(rtt: Long?): Int = ((rtt ?: 1000) * 3 + 400).toInt().coerceIn(950, 3000)

    private suspend fun go(ctx: Context, ask: Ask, netKey: String, seeds: List<String>, lim: Limits, skip: Collection<String>, onPass: (Good) -> Unit): Found = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val mem = load(ctx, netKey, ask.tls)
        val pick = CfPicker(HuntPlanner.ranges.map { CfPicker.Block(it.base, it.bits) }, tls = ask.tls)
        val dead = (mem.good.map { it.ip } + seeds.map { it.substringBefore(':') }).filter { CfIps.isDead(it) }
        mem.prime(pick, now, dead + skip, seeds)
        val f = search({ a, e -> ToolBox.start(ctx, ToolBox.ENGINE, a, e) }, ask, lim, pick, onPass).let {
            if (it.state == State.CLOSED && AddressPool.check("8.8.8.8", 443, 2500) == null) it.copy(state = State.OFFLINE) else it
        }
        // النت واقع ← الفشل ده مش دليل على العناوين
        if (f.state != State.OFFLINE && f.tried > 0) edit(ctx, netKey, ask.tls) { it.learn(pick, f.good, mem.ready(now), now) }
        f.good.forEach { CfIps.ok(it.ip, it.ms.toLong()) }
        AppLog.i(TAG, "البحث العميق في Cloudflare: ${f.line()}")
        f
    }

    // ---------- التشغيل ----------

    private class Run { var tried = 0; var tcp = 0; var tls = 0; var edge = 0; var bytes = 0L; var unreach = 0 }

    /** البحث نفسه من غير Android: [launch] بيشغّل المحرك (الأوامر، والمتغيرات). [ca] = جذور المعمل */
    internal suspend fun search(launch: (List<String>, Map<String, String>) -> Process?, ask: Ask, lim: Limits, pick: AddrPicker,
                                onPass: (Good) -> Unit = {}, ca: String? = null): Found = coroutineScope {
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        val r = Run(); val good = ArrayList<Good>()
        fun found() = Found(good.sortedBy { it.ms }, when {
            good.isNotEmpty() -> State.OPEN
            r.edge > 0 -> State.ORIGIN
            r.tcp == 0 && r.tried >= minOf(lim.tries, 24) -> State.CLOSED
            r.tls == 0 && r.tcp >= 4 -> State.NAME
            else -> State.UNKNOWN
        }, r.tried, r.tcp, r.bytes, ms())
        val args = mutableListOf("cfdeep", "--stdin", "1", "--host", ask.host, "--sni", ask.sni, "--kind", ask.kind, "--plain", if (ask.tls) "0" else "1",
            "--rate", "1000", "--conc", "256", "--want", "1000", "--max-kb", (lim.maxBytes / 500 + 200).toString(), "--max-ms", (lim.maxMs + 5000).toString(),
            "--tcp-ms", lim.tcpMs.toString(), "--hold-ms", lim.holdMs.toString(), "--frag", lim.frag.toString())
        if (ca != null) args += listOf("--ca", ca)
        val p = launch(args, mapOf("SNSCAN_PATH" to ask.path)) ?: return@coroutineScope found()
        val q = LinkedBlockingQueue<String>()
        Thread({ runCatching { p.inputStream.bufferedReader().forEachLine(q::put) }; q.put("") }, "cfdeep-out").apply { isDaemon = true }.start()
        val to = p.outputStream.bufferedWriter()
        try {
            val open = HashMap<String, Addr>(); val held = HashMap<String, Long>()
            var slot = System.nanoTime(); var more = true; var sent = 0
            while (true) {
                ensureActive()
                if (good.size >= lim.want || ms() >= lim.maxMs || r.bytes >= lim.maxBytes) break
                // حكم بدري: مقفول كله، أو الاسم بيتقطع في كل حتة، أو الخادم نفسه واقع، أو مفيش شبكة أصلاً
                if (r.tcp == 0 && r.tried >= lim.tries || r.tls == 0 && r.tcp >= 16 || good.isEmpty() && held.isEmpty() && r.edge >= 5 || r.unreach >= 8) more = false
                // فيه كفاية تحت الملاحظة ← مانفتحش جديد إلا لو حد منهم وقع
                val can = more && good.size + held.size < lim.want && open.size < lim.conc
                val now = System.nanoTime(); val gap = 1_000_000_000L / if (lim.gentle && good.size + held.size > 0) CALM else lim.rate
                if (can && now >= slot) {
                    val a = pick.next(lim.want - good.size - held.size)
                    if (a == null) more = false
                    else {
                        open["$a"] = a; slot = maxOf(slot + gap, now - gap)
                        if (++sent == WAVE && lim.gentle && r.tried == 0) slot = now + WAVE_NS
                        if (runCatching { to.write("$a\n"); to.flush() }.isFailure) break
                    }
                    continue
                }
                if (!can && open.isEmpty()) break
                val l = q.poll((if (can) slot - now else 100_000_000L).coerceIn(500_000L, 100_000_000L), TimeUnit.NANOSECONDS) ?: continue
                if (l.isEmpty()) break   // المحرك وقف
                val j = runCatching { JSONObject(l) }.getOrNull() ?: continue
                val a = open[j.optString("t")] ?: continue
                val stage = j.optString("s"); val why = j.optString("r")
                fun g() = Good(CfPicker.str(a.ip), a.port, j.optInt("tcp") + j.optInt("tls") + j.optInt("http"), j.optInt("rtt"), j.optString("colo"))
                if (stage == "pass") { held["$a"] = j.optLong("b"); onPass(g()); continue }
                open.remove("$a"); held.remove("$a")
                r.tried++; r.bytes += j.optLong("b")
                if (stage != "tcp") r.tcp++
                if (stage != "tcp" && (stage != "tls" || why == "tls12")) r.tls++
                r.unreach = if (why == "unreach") r.unreach + 1 else 0
                val end = endOf(stage, why)
                if (end == End.EDGE) r.edge++
                if (end == End.GOOD) { good += g(); if (lim.holdMs == 0) onPass(good.last()) }
                pick.report(a, end)
            }
            r.bytes += held.values.sum() + (open.size - held.size) * 60L   // اللي قفلنا وهو لسه شغّال
        } finally { runCatching { p.destroyForcibly() } }
        found()
    }

    /** المرحلة والسبب ← نهاية العنوان. 5xx = Cloudflare وصلت لنا والخادم مارِدّش عليها (أو منفذه مقفول) — مش ذنب العنوان */
    internal fun endOf(stage: String, why: String): End = when {
        stage == "ok" -> End.GOOD
        stage == "tcp" -> End.DEAD
        stage == "http" && why.length == 3 && why[0] == '5' -> End.EDGE
        else -> End.CUT
    }

    /** عنوان من كل بلوك /24 الأول، وبعدين الباقي — قفل بلوك مايوقعش الاحتياطي كله */
    internal fun spread(l: List<Good>): List<Good> {
        val seen = HashSet<String>()
        val (a, b) = l.partition { seen.add(HuntPlanner.key24(it.ip)) }
        return a + b
    }

    // ---------- الذاكرة ----------

    /** ذاكرة شبكة واحدة (كلام صافي، والحفظ JSON) */
    class Memory(val good: MutableList<Good> = ArrayList(), val rest: MutableMap<String, Long> = HashMap(), val nets: MutableMap<Long, DoubleArray> = HashMap()) {
        fun ready(now: Long) = good.filter { now - it.at < GOOD_MS && (rest[it.ip] ?: 0) <= now }.sortedByDescending { it.at }

        fun close(ip: String, now: Long) { rest[ip] = now + REST_MS }

        private fun age(at: Double, now: Long) = .5.pow((now - at).coerceAtLeast(.0) / HALF_MS)

        fun prime(p: CfPicker, now: Long, dead: List<String>, seeds: List<String>) {
            p.rest((rest.filterValues { it > now }.keys + dead).mapNotNull { AddressPool.v4(it) })
            nets.forEach { (n, v) -> age(v[4], now).let { w -> if (w > .05) p.learn(n, v[0] * w, v[1] * w, v[2] * w, v[3] * w) } }
            p.first(ready(now).take(8).map { Addr(AddressPool.v4(it.ip)!!, it.port) })
            p.first(seeds.mapNotNull { s -> AddressPool.v4(s.substringBefore(':'))?.let { Addr(it, s.substringAfter(':', "").toIntOrNull() ?: p.main) } })
        }

        /** [known] = اللي كنا فاكرينه شغّال قبل البحث: اللي اتجرّب ومارجعش يرتاح */
        fun learn(p: CfPicker, found: List<Good>, known: List<Good>, now: Long) {
            p.nets().forEach { (n, s) -> nets[n] = doubleArrayOf(s.tcp, s.dead, s.good, s.cut, now.toDouble()) }
            if (nets.size > 1500) nets.entries.sortedByDescending { it.value[4] }.drop(1500).forEach { nets.remove(it.key) }
            known.filter { p.end(it.ip, it.port).let { e -> e == End.DEAD || e == End.CUT } }.forEach { close(it.ip, now) }
            add(found, now)
            rest.entries.removeAll { it.value <= now }
        }

        fun add(found: List<Good>, now: Long) {
            good.removeAll { g -> found.any { it.ip == g.ip && it.port == g.port } || now - g.at > GOOD_MS }
            good.addAll(0, found)
            while (good.size > 40) good.removeAt(good.size - 1)
        }

        fun json(): String = JSONObject()
            .put("good", JSONArray(good.map { JSONArray(listOf(it.ip, it.port, it.ms, it.rtt, it.colo, it.at)) }))
            .put("rest", JSONObject(rest as Map<*, *>))
            .put("nets", JSONObject().apply { nets.forEach { (k, v) -> put("$k", JSONArray(v.map { x -> Math.round(x * 100) / 100.0 })) } }).toString()

        companion object {
            fun of(s: String?): Memory = runCatching {
                val o = JSONObject(s ?: "{}"); val m = Memory()
                o.optJSONArray("good")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { m.good += Good(it.getString(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getString(4), it.getLong(5)) } }
                o.optJSONObject("rest")?.let { r -> r.keys().forEach { m.rest[it] = r.getLong(it) } }
                o.optJSONObject("nets")?.let { n -> n.keys().forEach { k -> n.getJSONArray(k).let { a -> m.nets[k.toLong()] = DoubleArray(5) { a.getDouble(it) } } } }
                m
            }.getOrDefault(Memory())
        }
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    /** الطرق من غير TLS ذاكرتها لوحدها: منفذ 80 مفتوح مش معناه إن 443 مفتوح */
    private fun slot(netKey: String, tls: Boolean) = if (tls) netKey else "$netKey·80"
    /** 2.99.64 (#126): أحكام «ماردّش» على الواي فاي اتاخدت والخط مزحوم — اللي نجح بيفضل، والباقي يتجرّب من جديد */
    @Synchronized fun forgetWifi(ctx: Context) = sp(ctx).all.keys.filter { WifiHunter.handles(it.removeSuffix("·80")) }.forEach { k ->
        val m = Memory.of(sp(ctx).getString(k, null)); sp(ctx).edit().putString(k, Memory(m.good).json()).apply()
    }

    private fun load(ctx: Context, netKey: String, tls: Boolean) = Memory.of(sp(ctx).getString(slot(netKey, tls), null))

    @Synchronized
    private fun edit(ctx: Context, netKey: String, tls: Boolean, f: (Memory) -> Unit) {
        val m = load(ctx, netKey, tls); f(m); sp(ctx).edit().putString(slot(netKey, tls), m.json()).apply()
    }
}
