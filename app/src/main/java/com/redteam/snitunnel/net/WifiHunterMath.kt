package com.redteam.snitunnel.net

/**
 * طريق واحد داخل سباق الواي فاي: [family] = البروتوكول، [site] = اسم الموقع أو عنوان Cloudflare، [port] = المنفذ.
 * [solo] = مايشتغلش مع إخواته في نفس الوقت (AmneziaWG: الخادم بيعرف الموبايل بمفتاح واحد) ← بيتفتح في دوره وبيتقفل بعده
 */
data class WifiWay(val id: String, val family: String, val site: String, val port: Int, val label: String, val solo: Boolean = false) {
    /** 2.99.63: العنوان اللي بندخل منه. في Cloudflare = [site]، والباقي كله عنوان الخادم نفسه: الاسم والمنفذ بيتغيّروا والعنوان واحد */
    val addr get() = if (family == WifiHunterPlan.CF) site else SERVER

    companion object { const val SERVER = "server" }
}

/** قياس واحد. [respMs] = فتح اتصال HTTPS كامل لحد أول رد، [loadMs] = زمن الرد والخط مشغول (0 = ماتقاسش) */
data class WifiSample(val mbps: Double, val respMs: Double = 0.0, val loadMs: Double = 0.0, val bytes: Long = 0) {
    val ok get() = mbps > 0
}

/** كل اللي عرفناه عن طريق واحد (id = [LINE] ← الخط من غير نفق) */
data class WifiScore(
    val way: WifiWay, val stage: Int = 0, val mbps: Double = 0.0, val respMs: Double = 0.0, val loadMs: Double = 0.0,
    val upMbps: Double = 0.0, val runs: List<Double> = emptyList(),
    /** وقت القياس (0 = دلوقتي، لسه ماتحفظش)، وكام مرة وقع وقت الاتصال من بعده */
    val at: Long = 0, val fails: Int = 0
) {
    val ok get() = mbps > 0
    val pageMs get() = WifiHunterMath.pageMs(respMs, loadMs, mbps)
    /** بيوصل [WifiHunterMath.GOOD] — من قياس كفاية، مش من أول عيّنة صغيرة */
    val accepted get() = stage >= 2 && mbps >= WifiHunterMath.GOOD

    companion object { const val LINE = "line" }
}

/** حسابات «مستكشف الواي فاي»: منطق صافي من غير Android، فبيتجرّب في الاختبارات والمعمل */
object WifiHunterMath {

    /** الصفحة العادية: 2.5 ميجا على 3 دفعات ورا بعض (HTML ← ملفات ← صور) */
    private const val PAGE_MBIT = 20.0
    private const val PAGE_TRIPS = 3
    /** فوق السرعة دي الفرق مابيتحسّش — زمن الرد هو اللي بيفرق */
    const val PLENTY = 60.0
    /** الطريق وصل للسرعة الكاملة لو جاب النسبة دي من الخط */
    const val FULL = 0.9
    private const val MIN_TAIL_NS = 30_000_000L
    /** أقل سرعة لطريق مقبول (Mbps). 2.99.63 (طلب علي، problems.md #125): 1 بدل 5 — العناوين الكتير المختلفة أهم من سرعة كل واحد */
    const val GOOD = 1.0

    fun median(x: List<Double>): Double {
        if (x.isEmpty()) return 0.0
        val s = x.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** زمن فتح صفحة عادية (ms): الأقل أحسن. الطريق اللي ماشتغلش = مالانهاية */
    fun pageMs(respMs: Double, loadMs: Double, mbps: Double): Double {
        if (mbps <= 0) return Double.POSITIVE_INFINITY
        // الخط بيبقى مشغول نص الوقت تقريباً: نص التأخير الزيادة بيتحسب
        val wait = respMs + maxOf(0.0, loadMs - respMs) / 2
        return PAGE_TRIPS * wait + PAGE_MBIT * 1000 / mbps
    }

    /**
     * سرعة آخر تلتين من التنزيل: أوله بطيء لأن TCP بيبدأ على مهله (بيظلم السريع)، أو سريع لأن المشغّل بيسيب أول شوية
     * يعدّوا وبعدين يخنق (بيجامل البطيء). [points] = (الوقت ns، مجموع البايتات)، و[endNs] = آخر بايت أو نهاية المهلة لو وقف.
     */
    fun tailMbps(points: List<Pair<Long, Long>>, endNs: Long): Double {
        val total = points.lastOrNull()?.second ?: return 0.0
        val cut = points.first { it.second * 3 >= total }
        val from = if (cut.second < total) cut else (points.first().first to 0L)
        return (total - from.second) * 8000.0 / maxOf(endNs - from.first, MIN_TAIL_NS)
    }

    /** حجم العيّنة: اللي الخط ينزّله في [sec] ثانية، في الحدود */
    fun sampleBytes(mbps: Double, sec: Double, min: Long, max: Long): Long = (mbps * 1e6 / 8 * sec).toLong().coerceIn(min, max)

    /**
     * اللي يكمّلوا للمرحلة الجاية: أحسن [perFamily] من كل بروتوكول الأول (العيّنة الصغيرة مابتعرفش تقارن بروتوكولين —
     * كل واحد له بداية مختلفة)، بشرط يكون مش أبطأ من أحسن طريق بأكتر من [slack] مرة، وبعدين نكمّل بالأحسن عموماً.
     */
    fun keep(all: List<WifiScore>, n: Int, perFamily: Int, slack: Double = 3.0, always: Set<String> = emptySet()): List<WifiScore> {
        val good = all.filter { it.ok }.sortedBy { it.pageMs }
        val best = good.firstOrNull()?.pageMs ?: return emptyList()
        val fam = good.groupBy { it.way.family }.values.flatMap { it.take(perFamily) }.filter { it.pageMs <= best * slack }.sortedBy { it.pageMs }
        val known = good.filter { it.way.id in always }
        return (good.take(1) + known + fam + good).distinctBy { it.way.id }.take(n).sortedBy { it.pageMs }
    }

    /** الطريق ده كفاية ومفيش داعي نكمّل بحث: سرعة الفرق بعدها مابيتحسّش، أو جاب الخط كله — بشرط الخط نفسه سريع:
     *  لو المباشر بطيء يبقى يمكن هو كمان مخنوق، وفيه اسم بيعدّي أسرع منه */
    fun enough(best: Double, line: Double) = best >= PLENTY || line >= 20 && best >= line * FULL

    /** اتشاف أغلب المواقع ببروتوكولين على الأقل، ومفيش ولا واحد أسرع من الخط بفرق يتحس: البطء من الخط نفسه */
    fun sameAsLine(all: List<WifiScore>, line: Double, atLeast: Int = 24): Boolean {
        val ok = all.filter { it.ok }
        return line > 0 && ok.size >= atLeast && ok.map { it.way.family }.distinct().size >= 2 && ok.map { it.way.site }.distinct().size >= 12 &&
            ok.maxOf { it.mbps } <= line * 1.7 && median(ok.map { it.mbps }) >= line * 0.6
    }

    /** النهائي: الأول كسب التاني بفرق واضح في كل الجولات؟ */
    fun clear(a: WifiScore, b: WifiScore, margin: Double = 1.12): Boolean =
        a.runs.size >= 2 && a.runs.size == b.runs.size && a.pageMs < b.pageMs && a.runs.zip(b.runs).all { (x, y) -> x > y * margin }

    /** [OFFLINE] ولا طريق ولا الخط نفسه · [ONLY] طريق شغّال، والخط المباشر ماعرفناش نقيسه فمفيش مقارنة */
    enum class Verdict { NONE, OFFLINE, LINE_SLOW, DIRECT, FASTER, FULL_SPEED, PARTIAL, ONLY }

    /** الحكم بصراحة: الطريق الفايز قدّام الخط من غير نفق (الاتنين متقاسين ورا بعض في نفس الدقيقة) */
    fun verdict(best: WifiScore?, line: WifiScore, linePeak: Double = line.mbps): Verdict {
        if (best == null || !best.ok) return if (line.ok) Verdict.NONE else Verdict.OFFLINE
        if (!line.ok) return Verdict.ONLY
        val r = best.mbps / line.mbps
        return when {
            // «أسرع من المباشر» كلمة كبيرة: لازم يعدّي أحسن قياس للخط كمان، مش الوسيط بس (الخط البطيء قياسه بيتهز)
            r >= 1.25 && best.mbps >= linePeak * 1.25 && best.pageMs < line.pageMs -> Verdict.FASTER
            line.mbps < 4 && r >= 0.75 -> Verdict.LINE_SLOW
            r >= FULL -> Verdict.FULL_SPEED
            // زمن الرد جوه النفق أطول دايماً (المشوار للخادم)، فالحكم هنا على السرعة
            r >= 0.6 -> Verdict.PARTIAL
            else -> Verdict.DIRECT
        }
    }

    /**
     * ترتيب الاحتياطي وقت الاتصال: [first] الأول، وبعده في كل مرة الطريق اللي **أقل شبه** باللي قبله (بروتوكول أو منفذ أو اسم مختلف)،
     * والأسرع بين المتساويين. لو الأول وقع لأن الشبكة قفلت منفذه، اللي بعده مش على نفس المنفذ.
     */
    fun backups(rows: List<WifiScore>, n: Int, first: WifiScore? = rows.firstOrNull()): List<WifiScore> {
        val out = ArrayList<WifiScore>()
        if (first != null) out += first
        val rest = rows.filter { it.accepted && it.way.id != first?.way?.id }.sortedBy { it.pageMs }.toMutableList()
        while (out.size < n && rest.isNotEmpty()) {
            val used = out.flatMap { WifiHunterBrain.causesOf(it.way) }.groupingBy { it }.eachCount()
            out += rest.minByOrNull { r -> WifiHunterBrain.causesOf(r.way).sumOf { used[it] ?: 0 } }!!.also { rest -= it }
        }
        return out.take(n)
    }

    /** كام عنوان **مختلف** وصل للحد. نفس العنوان بمنفذ أو نوع تاني = نفس العنوان */
    fun addresses(rows: List<WifiScore>): Int = rows.filter { it.accepted }.distinctBy { it.way.addr }.size

    /** سطر واحد لكل عنوان: أسرع طريق مقبول عليه، والأسرع الأول */
    fun onePer(rows: List<WifiScore>): List<WifiScore> = rows.filter { it.accepted }.groupBy { it.way.addr }.values.map { l -> l.maxBy { it.mbps } }.sortedByDescending { it.mbps }

    /**
     * 2.99.63: أربع **عناوين مختلفة** يشتغلوا مع بعض، الأسرع الأول. وطول ما فيه حد قريب في السرعة بناخد من مجموعة عناوين (24 بت) تانية:
     * قفل مجموعة مايوقعش اتنين. العناوين أقل من [n]؟ نكمّل بطرق تانية على نفس العناوين ([team]) — أحسن من مكان فاضي.
     */
    fun crew(rows: List<WifiScore>, n: Int = TeamBrain.SIZE, first: String? = null): List<WifiScore> {
        val out = ArrayList<WifiScore>()
        rows.firstOrNull { it.way.id == first }?.let { out += it }
        val rest = onePer(rows).filter { r -> out.none { it.way.addr == r.way.addr } }.toMutableList()
        while (out.size < n && rest.isNotEmpty()) {
            val top = rest.first()
            val pick = rest.firstOrNull { r -> r.mbps >= top.mbps * 0.6 && out.none { HuntPlanner.key24(it.way.addr) == HuntPlanner.key24(r.way.addr) } } ?: top
            out += pick; rest -= pick
        }
        val awg = out.any { it.way.family == WifiHunterPlan.AWG }
        return out + team(rows.filter { r -> out.none { it.way.id == r.way.id } && !(awg && r.way.family == WifiHunterPlan.AWG) }, n - out.size)
    }

    /**
     * 2.99.57 «أسرع 4 مع بعض»: الأسرع الأول، ومايزيدوش عن اتنين على نفس المنفذ طول ما فيه غيرهم قريب منهم في السرعة (المشغّل ممكن
     * يبطّئ منفذ كله)، وAmneziaWG واحد بس (الخادم بيعرف الموبايل بمفتاح واحد). [first] = المستخدم عاوز يبدأ بيه.
     */
    fun team(rows: List<WifiScore>, n: Int = TeamBrain.SIZE, first: String? = null): List<WifiScore> {
        val rest = rows.filter { it.accepted }.distinctBy { it.way.id }.sortedByDescending { it.mbps }.toMutableList()
        val out = ArrayList<WifiScore>()
        rows.firstOrNull { it.way.id == first }?.let { f -> out += f; rest.removeAll { it.way.id == f.way.id } }
        while (out.size < n) {
            if (out.any { it.way.family == WifiHunterPlan.AWG }) rest.removeAll { it.way.family == WifiHunterPlan.AWG }
            val top = rest.firstOrNull() ?: break
            val pick = rest.firstOrNull { r -> r.mbps >= top.mbps * 0.6 && out.count { it.way.family == r.way.family && it.way.port == r.way.port } < 2 } ?: top
            out += pick; rest -= pick
        }
        return out
    }

    /** سرعة كل موقع: أحسن قياس في أعلى مرحلة لكل اسم — عشان نقول «المواقع السريعة» */
    fun bySite(all: List<WifiScore>): List<WifiScore> = all.filter { it.ok && it.way.site.isNotBlank() }
        .groupBy { it.way.site }.values.map { l -> l.maxWith(compareBy({ it.stage }, { it.mbps })) }.sortedByDescending { it.mbps }
}
