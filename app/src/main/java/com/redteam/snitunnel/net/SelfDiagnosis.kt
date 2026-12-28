package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.InvestigatorRules.Verdict
import kotlin.math.sqrt

/**
 * 2.99.52 — «التشخيص الذاتي»: نوع الحجب من نتايج حارات [Race] نفسها، **من غير أي حاجة على الخادم** (المحقّق محتاج الشاهد، وده لأ).
 *
 * كل حارة سؤال: عدّت؟ ولو لأ ماتت إزاي ([How])؟ والإجابات بتتقارن بجدول «التوأم» (أنهي طريقة بتعدّي من أنهي حجب): كل نوع حجب
 * لوحده، وكل نوعين مع بعض، وكمان «مفيش إنترنت» و«الخادم واقف» و«شبكة ضعيفة بتوقّع نص المحاولات» و«شكل مانعرفوش».
 * الاحتمالات دي بتختار الحارة الجاية ([value]) وبتطلع الحكم للواجهة. Kotlin صافي من غير أندرويد، ومفيش أي اسم نوع مكتوب هنا إلا
 * للعرض — نوع أو طريقة جديدة في الجدول بيشتغلوا لوحدهم. ولا طريقة بتتلغي: مفيش احتمال بيوصل صفر.
 */
class SelfDiagnosis(private val t: Twin.Table, private val own: String, private val tcpPort: Int = 443, private val udpPort: Int = 443) {
    enum class To { SERVER, CLOUDFLARE, REFERENCE }
    enum class State { UNKNOWN, OPEN, BLOCKED, FLAKY, NO_INTERNET, SERVER_DOWN }

    /**
     * حارة زي ما التشخيص بيشوفها. [method] = مفتاح الجدول ([Twin.methodOf])، null = مش فيه. [sure] = احتمال إنها شغّالة أصلاً لو
     * الشبكة مفتوحة (منفذ بديل ممكن مايكونش متحوّل على الخادم، AmneziaWG ممكن مايكونش متركّب). [plain] = من غير TLS (الاسم مش ظاهر كـ SNI)
     */
    data class Probe(val to: To, val method: String? = null, val udp: Boolean = false, val sure: Double = 0.97, val plain: Boolean = false)

    private enum class Kind { WORLD, DEAD, DOWN, OUTSIDE }
    private class Hyp(val kind: Kind, val worlds: List<Twin.World>, val udpLive: Double, val tcpLive: Double, var w: Double)

    private val hyps = ArrayList<Hyp>()
    /** Cloudflare مستقل عن الطريق المباشر: كام حافة ردّت وكام لأ (بيبدأ «مانعرفش») */
    private var cfOk = 1.0; private var cfNo = 1.0
    private var seen = 0
    private val counted = HashMap<String, Int>()
    private val silent = intArrayOf(0, 0)   // [سكتت، اتقطعت بـ RST] بعد أول رسالة فيها الاسم

    init {
        // الاحتمال من الأول بيتقسم على «الأنواع» بالتساوي وبعدين على أشكال كل نوع — عشان نوع ليه 12 شكل مايبقاش 12 ضعف
        val groups = t.worlds.groupBy { group(it) }
        val single = t.worlds.associateWith { 1.0 / groups.size / groups.getValue(group(it)).size }
        fun add(ws: List<Twin.World>, p: Double) {
            hyps += Hyp(Kind.WORLD, ws, CALM, CALM, p * 0.8)
            hyps += Hyp(Kind.WORLD, ws, 0.3, CALM, p * 0.14)     // صباحيات UDP الضعيفة: 1–2 من 8 بس بيعدّوا
            hyps += Hyp(Kind.WORLD, ws, 0.4, 0.5, p * 0.06)
        }
        add(emptyList(), 0.12)
        for ((w, p) in single) add(listOf(w), 0.5 * p)
        val pairs = ArrayList<Triple<Twin.World, Twin.World, Double>>()
        t.worlds.forEachIndexed { i, a -> for (b in t.worlds.drop(i + 1)) if (group(a) != group(b) && news(a, b)) pairs += Triple(a, b, single.getValue(a) * single.getValue(b)) }
        val z = pairs.sumOf { it.third }
        for ((a, b, p) in pairs) add(listOf(a, b), 0.24 * p / z)
        hyps += Hyp(Kind.DEAD, emptyList(), 0.0, 0.0, 0.05)
        hyps += Hyp(Kind.DOWN, emptyList(), 0.0, 0.0, 0.05)
        hyps += Hyp(Kind.OUTSIDE, emptyList(), CALM, CALM, 0.04)
    }

    /** النوعين مع بعض بيحجبوا حاجة زيادة عن كل واحد لوحده؟ */
    private fun news(a: Twin.World, b: Twin.World) =
        t.methods.any { t.p(a, it) - t.p(a, it) * t.p(b, it) > 0.3 } && t.methods.any { t.p(b, it) - t.p(a, it) * t.p(b, it) > 0.3 }

    private fun path(h: Hyp, m: String) = h.worlds.fold(1.0) { a, w -> a * t.p(w, m) }

    /** احتمال الحارة تعدّي لو [h] هو الحاصل */
    private fun pass(h: Hyp, p: Probe): Double = when {
        h.kind == Kind.DEAD -> 0.003
        p.to == To.REFERENCE -> 0.85 * h.tcpLive
        h.kind == Kind.DOWN -> 0.005
        h.kind == Kind.OUTSIDE -> if (p.to == To.CLOUDFLARE) cf() * p.sure else 0.3 * p.sure
        // موقع Cloudflare بتاعنا اسمه مش من المسموح بيهم — فبيتقفل مع «أي اسم تاني»، من غير ما يتأثر بحجب عنوان الخادم
        p.to == To.CLOUDFLARE -> cf() * p.sure * (if (p.udp) h.udpLive else h.tcpLive) *
            (if (p.plain || p.udp) 1.0 else h.worlds.filter(::allowList).fold(1.0) { a, w -> a * (p.method?.takeIf { it in t } ?: OTHER).let { if (it in t) t.p(w, it) else 1.0 } })
        else -> p.sure * (if (p.udp) h.udpLive else h.tcpLive) * (p.method?.takeIf { it in t }?.let { path(h, it) } ?: 0.4)
    }.coerceIn(0.003, 0.985)

    private fun cf() = cfOk / (cfOk + cfNo)

    /** احتمال النهاية [how] لو [h] هو الحاصل */
    private fun like(h: Hyp, p: Probe, how: How): Double {
        val ok = pass(h, p)
        if (how == How.OK) return ok
        val i = KINDS.indexOf(how)
        if (h.kind == Kind.DEAD) return DEAD_LINE[i]
        if (h.kind == Kind.DOWN && p.to == To.SERVER) return SERVER_OFF[i]
        if (p.to == To.CLOUDFLARE) return if (h.kind == Kind.DOWN) cf() * EDGE_ONLY[i] + (1 - cf()) * NO_REPLY[i] else (1 - ok) * CF_SHUT[i]
        if (h.kind == Kind.OUTSIDE || p.to == To.REFERENCE || p.method == null) return (1 - ok) * NO_REPLY[i].coerceAtLeast(0.1)
        // الفشل جاي من واحد من تلاتة: الحارة نفسها مش مظبوطة، الشبكة وقّعتها، أو الحجب
        val live = if (p.udp) h.udpLive else h.tcpLive
        var left = p.sure * live
        var sum = (1 - p.sure) * NOT_SET[i] + p.sure * (1 - live) * NO_REPLY[i]
        for (w in h.worlds.sortedByDescending { r -> r.rules.any { it.startsWith("tcp_") } }) {
            val q = if (p.method in t) t.p(w, p.method) else 1.0
            sum += left * (1 - q) * shut(w, p.udp)[i]; left *= q
        }
        return maxOf(sum, 0.002)
    }

    /** نتيجة حارة. نفس الإجابة من نفس نوع الحارة بتتحسب مرتين بالكتير — الإعادة مش دليل جديد */
    @Synchronized
    fun see(p: Probe, how: How) {
        if (how == How.LOCAL) return
        if (counted.merge("${p.to}${p.method}${p.udp}${how == How.OK}", 1, Int::plus)!! > (if (p.to == To.CLOUDFLARE) 6 else 2)) return
        seen++
        if (p.to == To.SERVER && !p.udp) { if (how == How.SILENT) silent[0]++; if (how == How.RESET) silent[1]++ }
        for (h in hyps) h.w *= like(h, p, how)
        // حافة ردّت (حتى لو الخادم وراها واقف) = Cloudflare مفتوح
        if (p.to == To.CLOUDFLARE) { if (how == How.OK || how == How.CLOSED) cfOk += 1.5 else cfNo += 0.7 }
        val z = hyps.sumOf { it.w }
        for (h in hyps) h.w /= z
    }

    /** المحقّق (لو الشاهد متركّب) قال حكمه: التفسيرات اللي ماشية معاه بتقوى، والباقي بيفضل ممكن */
    @Synchronized
    fun hint(v: Verdict?) {
        if (v == null || !v.usable) return
        for (h in hyps) if (h.kind == Kind.WORLD) {
            val fits = v.sets.any { s -> (s - "none").let { r -> r.all { x -> h.worlds.any { x in it.rules } } && h.worlds.all { w -> w.rules.any { it in r } } } }
            if (!fits) h.w *= 0.1
        }
        val z = hyps.sumOf { it.w }; for (h in hyps) h.w /= z
    }

    @Synchronized fun chance(p: Probe): Double = hyps.sumOf { it.w * pass(it, p) }

    /**
     * قيمة كل حارة من [pool] لو بدأناها دلوقتي و[flying] لسه شغّالة: احتمال إنها **هي** اللي تعدّي في الحالات اللي الباقي هيفشل فيها.
     * كده أول دفعة بتغطّي كل أنواع الحجب مع بعض بدل ما تكون 8 نسخ من نفس الفكرة. وفوقها جزء صغير للي نتيجتها بتفرّق بين التفسيرات.
     */
    @Synchronized
    fun values(pool: List<Probe>, flying: List<Probe>): DoubleArray {
        val q = DoubleArray(hyps.size) { i -> flying.fold(hyps[i].w) { a, p -> a * (1 - pass(hyps[i], p)) } }
        val same = HashMap<Probe, Double>()   // حارات كتير بنفس الشكل (كل أسماء جوجل مثلاً) — حسبة واحدة
        return DoubleArray(pool.size) { k -> same.getOrPut(pool[k]) {
            var win = 0.0; var m = 0.0; var m2 = 0.0
            for (i in hyps.indices) { val x = pass(hyps[i], pool[k]); win += q[i] * x; m += hyps[i].w * x; m2 += hyps[i].w * x * x }
            win + 0.1 * sqrt((m2 - m * m).coerceAtLeast(0.0)) } }
    }

    // ---------- الحكم ----------

    private fun mass(f: (Hyp) -> Boolean) = hyps.sumOf { if (f(it)) it.w else 0.0 }

    /** الحجب ده بيفرق مع أي طريقة عندنا؟ («TLS بس» مثلاً مابيقفلش ولا طريقة منهم = بالنسبة لنا مفتوحة) */
    private fun matters(w: Twin.World) = t.methods.any { it != "hy.obfs" && t.p(w, it) < 0.5 }

    /** التفسيرات مجمّعة باللي نقدر نفرّقه: «tcp_up» و«tcp_down» مثلاً شكلهم واحد من الموبايل */
    private fun groups(): List<Pair<List<String>, Double>> = hyps.filter { it.kind == Kind.WORLD }
        .groupBy { h -> h.worlds.filter(::matters).map { group(it) }.sorted() }.map { (k, l) -> k to l.sumOf { it.w } }.sortedByDescending { it.second }

    val state: State @Synchronized get() = when {
        seen < 3 -> State.UNKNOWN
        mass { it.kind == Kind.DEAD } > 0.85 -> State.NO_INTERNET
        mass { it.kind == Kind.DOWN } > 0.8 -> State.SERVER_DOWN
        mass { it.kind == Kind.WORLD && it.udpLive < 0.5 } > 0.7 -> State.FLAKY
        else -> groups().first().let { (k, p) -> if (p < 0.6) State.UNKNOWN else if (k.isEmpty()) State.OPEN else State.BLOCKED }
    }

    /** نفس شكل حكم المحقّق — فالترتيب والتوأم والتقرير بيشتغلوا بيه زي ما هو. null = لسه مش متأكدين */
    @Synchronized
    fun verdict(): Verdict? {
        if (state !in setOf(State.OPEN, State.BLOCKED, State.FLAKY)) return null
        val g = groups(); var sum = 0.0; val sets = ArrayList<Set<String>>()
        for ((k, p) in g) { if (sum > 0.8 || sets.size == 3) break; sum += p; sets += k.map(::rule).toSet().ifEmpty { setOf("none") } }
        return if (sum < 0.6) null else Verdict("ok", sets.distinct(), own, tcpPort, udpPort)
    }

    private fun rule(g: String) = if (g == NAMES) (if (silent[1] > silent[0]) "sni_reset" else "sni_drop") else g

    /** سطر كارت مستكشف المسارات (فصحى) */
    fun line(): String = "التشخيص الذاتي: " + when (state) {
        State.UNKNOWN -> if (seen < 3) "يجمع النتائج" else "نوع الحجب غير واضح بعد"
        State.OPEN -> (if (groups().first().second < 0.85) "غالباً " else "") + "لا حجب على الطريق المباشر إلى خادمك"
        State.NO_INTERNET -> "لا إنترنت على هذه الشبكة الآن — لا يردّ أي عنوان"
        State.SERVER_DOWN -> "الشبكة تعمل، لكن خادمك لا يردّ — تحقق من أنه يعمل"
        State.FLAKY -> "الشبكة ضعيفة وتُسقط كثيراً من المحاولات"
        State.BLOCKED -> groups().first().let { (k, p) -> (if (p < 0.85) "غالباً: " else "") + k.joinToString("، و") { say(it) } }
    }

    /** تفاصيل ⓘ: أقوى التفسيرات بنسبها */
    @Synchronized
    fun text(): String {
        if (seen < 3) return ""
        val all = groups().map { (k, p) -> (if (k.isEmpty()) "لا حجب على الطريق المباشر" else k.joinToString("، و") { say(it) }) to p } +
            ("لا إنترنت" to mass { it.kind == Kind.DEAD }) + ("الخادم لا يعمل" to mass { it.kind == Kind.DOWN }) + ("شكل غير معروف" to mass { it.kind == Kind.OUTSIDE })
        return "التشخيص الذاتي (من نتائج $seen محاولة، دون أي إضافة على الخادم):\n" +
            all.filter { it.second >= 0.05 }.sortedByDescending { it.second }.take(4).joinToString("\n") { (s, p) -> "• ${(p * 100).toInt()}% — $s" }
    }

    private fun say(g: String) = when (g) {
        "tcp_up" -> "اتصالات TCP بخادمك لا يصل ردّها"
        "udp_up" -> "UDP محجوب إلى خادمك"
        NAMES -> "تحجب الشبكة الاسم \u2068$own\u2069"
        "sni_other" -> "تسمح الشبكة بأسماء مواقع محددة فقط"
        "tls_only" -> "تمنع الشبكة أي TCP لا يبدأ بـ TLS"
        "tcp_443" -> "المنفذ \u2068$tcpPort\u2069 مغلق على TCP"
        "quic_only" -> "تمنع الشبكة أي UDP ليس بشكل QUIC"
        "no_quic" -> "تمنع الشبكة QUIC، وباقي UDP يمرّ"
        "udp_big" -> "تمنع الشبكة حزم UDP الكبيرة"
        "udp_443" -> "المنفذ \u2068$udpPort\u2069 مغلق على UDP"
        else -> g
    }

    companion object {
        private const val CALM = 0.95
        private const val NAMES = "sni"
        private const val OTHER = "r.other"
        /** أحكام شكلها واحد من ناحية الموبايل (الفرق بينها بيبان على الخادم بس) */
        private val ALIKE = mapOf("tcp_down" to "tcp_up", "udp_down" to "udp_up", "udp_first" to "udp_up", "udp_first_ok" to "udp_up")

        internal fun group(w: Twin.World): String =
            if ("sni_drop" in w.rules || "sni_reset" in w.rules) NAMES else w.rules.map { ALIKE[it] ?: it }.distinct().sorted().joinToString("+")
        private fun allowList(w: Twin.World) = "sni_other" in w.rules

        // نسب النهايات لكل سبب، بترتيب KINDS
        private val KINDS = listOf(How.DEAD, How.REFUSED, How.RESET, How.SILENT, How.STALLED, How.CLOSED, How.NO_ROUTE)
        private val NO_REPLY = doubleArrayOf(.70, .02, .03, .12, .10, .02, .01)
        private val NOT_SET = doubleArrayOf(.40, .35, .05, .05, .02, .12, .01)
        private val DEAD_LINE = doubleArrayOf(.90, .02, .002, .01, .005, .002, .90)
        private val SERVER_OFF = doubleArrayOf(.55, .32, .03, .03, .01, .05, .01)
        private val EDGE_ONLY = doubleArrayOf(.05, .01, .02, .05, .07, .79, .01)
        private val CF_SHUT = doubleArrayOf(.60, .02, .08, .14, .06, .09, .01)
        private val TCP_SHUT = doubleArrayOf(.94, .01, .01, .02, .01, .005, .005)
        private val NAME_DROP = doubleArrayOf(.03, .01, .06, .82, .05, .02, .01)
        private val NAME_RST = doubleArrayOf(.02, .02, .88, .03, .02, .02, .01)
        private val NAME_ANY = DoubleArray(7) { (NAME_DROP[it] + NAME_RST[it]) / 2 }
        private val UDP_SHUT = doubleArrayOf(.93, .01, .01, .01, .03, .005, .005)
        private val UDP_HALF = doubleArrayOf(.15, .01, .01, .01, .80, .01, .01)

        /** الحجب ده بيموّت الحارة إزاي */
        private fun shut(w: Twin.World, udp: Boolean): DoubleArray = when {
            udp -> if ("udp_first_ok" in w.rules) UDP_HALF else UDP_SHUT
            w.rules.any { it.startsWith("tcp_") } -> TCP_SHUT
            "sni_reset" in w.rules -> if ("sni_drop" in w.rules) NAME_ANY else NAME_RST
            else -> NAME_DROP
        }
    }
}
