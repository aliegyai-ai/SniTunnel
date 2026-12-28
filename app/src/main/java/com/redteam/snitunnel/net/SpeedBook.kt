package com.redteam.snitunnel.net

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.99.57 — «دفتر السرعة» (طلب علي: «تحسين دفتر العناوين ليشمل السرعة»، problems.md #114): كل اسم موقع سرعته كام على الشبكة دي، ومن
 * أنهي منفذ. مستكشف الواي فاي بيملاه لوحده وهو بيبحث، والبحث الجاي بيبدأ من أسرع اللي فيه. أسماء وأرقام بس — مفيش مفاتيح ولا عنوان خادم.
 */
object SpeedBook {
    /** قياس واحد. [sure] = من تنزيل كفاية، مش عيّنة صغيرة. [mbps] = 0 ← مافتحش */
    data class Entry(val way: WifiWay, val mbps: Double, val at: Long, val sure: Boolean,
                     /** 2.99.61: الخط نفسه كان سليم ساعتها (طريق تاني أو الخط المباشر وصل للحد) ← البطء ذنب الطريق ده */
                     val fair: Boolean = false) {
        val fast get() = sure && mbps >= WifiHunterMath.GOOD
        val slow get() = mbps < WifiHunterMath.GOOD
    }

    enum class Kind { FAST, SLOW, NEW }

    /** صف في الدفتر = موقع. [best] = أحسن قياس له (null = لسه ماتقاسش هنا) */
    data class Site(val name: String, val best: Entry?, val kind: Kind)

    private const val MAX = 400
    private const val NETS = 15
    private const val KEEP_MS = 30L * 24 * 3600_000

    // ---------- المنطق (صافي) ----------

    /** الجديد بيمسح القديم لنفس الطريق، إلا لو الجديد عيّنة صغيرة والقديم قياس كامل من أقل من أسبوع */
    fun merge(old: List<Entry>, new: List<Entry>, now: Long): List<Entry> {
        val m = LinkedHashMap<String, Entry>()
        old.filter { now - it.at in 0..KEEP_MS }.forEach { m[it.way.id] = it }
        for (e in new) { val o = m[e.way.id]; if (o == null || e.sure || !o.sure || now - o.at > 7L * 24 * 3600_000) m[e.way.id] = e }
        return m.values.sortedByDescending { it.at }.take(MAX)
    }

    /**
     * المواقع بأسرعها، وبعدهم [names] اللي ماتقاسوش. الموقع سريع لو **أي** منفذ له وصل للحد. عيّنة صغيرة سريعة = لسه ماتأكدتش، فمكانها
     * مع اللي لم يُقَس.
     */
    fun sites(book: List<Entry>, names: List<String> = emptyList()): List<Site> {
        val seen = book.filter { it.way.site.isNotBlank() }.groupBy { it.way.site }.map { (n, l) ->
            val b = l.maxWith(compareBy<Entry> { it.fast }.thenBy { it.mbps }.thenBy { it.at })
            Site(n, b, if (b.fast) Kind.FAST else if (b.slow) Kind.SLOW else Kind.NEW)
        }.sortedByDescending { it.best!!.mbps }
        val have = seen.map { it.name }.toSet()
        return seen + names.filter { it !in have }.distinct().map { Site(it, null, Kind.NEW) }
    }

    /** المنفذ اللي نجرّب عليه موقع جديد: أكتر منفذ طلع سريع هنا، وإلا 443 */
    fun likelyPort(book: List<Entry>): Int = book.filter { it.fast && it.way.family == WifiHunterPlan.HY && it.way.port > 0 }
        .groupingBy { it.way.port }.eachCount().maxByOrNull { it.value }?.key ?: 443

    fun of(scores: List<WifiScore>, at: Long, line: Double = 0.0): List<Entry> {
        val fair = line >= WifiHunterMath.GOOD || scores.any { it.accepted }
        return scores.filter { it.way.id != WifiScore.LINE && (it.stage > 0 || !it.ok) }.map { Entry(it.way, it.mbps, at, it.stage >= 2 || !it.ok, fair) }
    }

    /** المدة اللي القياس بيفضل صالح فيها للبحث الجاي (الشبكة بتتغيّر) */
    const val RECENT_MS = 3 * 24 * 3600_000L

    /** 2.99.61 (طلب علي: البحث الجاي مايعيدش من نفس المكان): اللي طلع بطيء فعلاً قريب ← امتى. خط واقع ساعتها مابيتحسبش على حد */
    fun slow(book: List<Entry>, now: Long): Map<String, Long> =
        book.filter { it.sure && it.slow && it.fair && now - it.at in 0 until RECENT_MS }.associate { it.way.id to it.at }

    /** المواقع اللي اتقاست قريب، سريعة أو بطيئة — الجديد بيتجرّب قبلها */
    fun seen(book: List<Entry>, now: Long): Set<String> = book.filter { it.sure && it.fair && now - it.at in 0 until RECENT_MS }.map { it.way.site }.toSet()

    // ---------- الحفظ: كل شبكة لوحدها ----------

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("speed_book", Context.MODE_PRIVATE)

    fun load(ctx: Context, netKey: String): List<Entry> = runCatching {
        val a = JSONArray(sp(ctx).getString("n_$netKey", null) ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Entry(WifiWay(o.getString("id"), o.getString("f"), o.optString("s"), o.optInt("p"), o.optString("l"), solo = o.getString("f") == WifiHunterPlan.AWG),
                o.optDouble("m", 0.0), o.optLong("t"), o.optBoolean("c"), o.optBoolean("g"))
        }
    }.getOrDefault(emptyList())

    /** 2.99.64 (#126): اللي اتسجّل بطيء قبل «منظّم الرفع» ممكن يكون الخط هو اللي كان مزحوم — يتقاس من جديد */
    @Synchronized fun dropSlow(ctx: Context) = sp(ctx).all.keys.filter { it.startsWith("n_") }.forEach { k ->
        runCatching { val a = JSONArray(sp(ctx).getString(k, "[]")); val b = JSONArray()
            for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.optDouble("m", 0.0) >= WifiHunterMath.GOOD) b.put(it) }
            sp(ctx).edit().putString(k, b.toString()).apply() }
    }

    @Synchronized fun add(ctx: Context, netKey: String, new: List<Entry>) {
        if (new.isEmpty() || !WifiHunter.handles(netKey)) return
        val l = merge(load(ctx, netKey), new, System.currentTimeMillis())
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("id", it.way.id).put("f", it.way.family).put("s", it.way.site).put("p", it.way.port).put("l", it.way.label)
            .put("m", Math.round(it.mbps * 100) / 100.0).put("t", it.at).put("c", it.sure).put("g", it.fair)) }
        val p = sp(ctx); val order = (listOf(netKey) + (p.getString("order", "") ?: "").split('\n').filter { it.isNotBlank() && it != netKey })
        p.edit().putString("n_$netKey", a.toString()).putString("order", order.take(NETS).joinToString("\n"))
            .apply { order.drop(NETS).forEach { remove("n_$it") } }.apply()
    }
}
