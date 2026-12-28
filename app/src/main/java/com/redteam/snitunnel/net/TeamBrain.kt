package com.redteam.snitunnel.net

/**
 * 2.99.57 — عقل «أسرع 4 مع بعض» (problems.md #114). منطق صافي: بياخد عدّاد البايتات بتاع كل طريق ونتايج الفحص، وبيقول مين يشتغل
 * دلوقتي ومين يستنى. [TeamBridge] هو اللي بينفّذ.
 *
 * طريق مات = بعتنا عليه ومفيش ولا بايت رجع ([Ask.ALIVE])، وطريق ضعف = بينزّل أبطأ من إخواته بكتير والخط شغّال ([Ask.SPEED]).
 * الاتنين لازم يتأكدوا بفحص حقيقي، والحكم دايماً **قدّام طريق تاني**: لو كلهم مابيردّوش يبقى الشبكة هي الواقعة، ومفيش تبديل.
 * التبديل نفسه مابيقطعش حاجة (الاتصالات القديمة بتكمّل على طريقها)، فالشك الغلط رخيص.
 */
class TeamBrain(
    ways: List<Pair<String, Double>>, n: Int = SIZE,
    /** 2.99.68: أبطأ من الحد، بيشتغلوا في «السرب» بس */
    private val guests: Set<String> = emptySet()
) {

    /** كام طريق يشتغلوا مع بعض. أكبر من [SIZE] = «السرب» ([SwarmBrain]): البطيء فيه مكسب مش عيب */
    var n = n; private set

    enum class St { ON, SPARE, DEAD, SLOW }
    enum class Ask { ALIVE, SPEED }

    class Lane(val id: String, /** سرعته عند مستكشف المسارات */ val mbps: Double) {
        var st = St.SPARE; internal set
        /** السرعة دلوقتي (بت/ثانية) */
        var bps = 0.0; internal set
        internal var up = 0L; internal var down = 0L; internal var downAt = 0L
        /** أول مرة بعتنا فيها من غير رد (0 = مفيش حاجة مستنية) */
        internal var silentAt = 0L
        internal var nextAlive = 0L; internal var backAt = 0L; internal var backGap = BACK_MS
        internal val peaks = ArrayDeque<Pair<Long, Double>>()
        internal val peak get() = peaks.maxOfOrNull { it.second } ?: 0.0
        /** بينزّل على طول (مش رسالة كل شوية): ده اللي بيفرّق طريق مخنوق عن طريق فاضي */
        internal val steady get() = peaks.size >= 4 && peaks.count { it.second > 8_000 } >= peaks.size * 0.6
    }

    companion object {
        const val SIZE = 4
        /** ردّ متأخر كده بعد ما بعتنا = نسأل الطريق */
        const val SILENT_MS = 1_500L
        /** طريق مااستخدمناهوش من كده (والخط شغّال على غيره) = نتأكد إنه لسه عايش قبل ما نحتاجه */
        const val IDLE_MS = 30_000L
        private const val WINDOW_MS = 5_000L
        private const val BACK_MS = 20_000L
        private const val BACK_MAX = 600_000L
        private const val SPEED_GAP = 60_000L
        private const val SPEED_GAP_MAX = 300_000L
        /** أقل من كده = الفحص بتاعنا أو رسايل، مش استخدام */
        private const val USED_BPS = 50_000.0
        /** أقل من ربع سرعة إخواته = مشكوك فيه، وأقل من نصهم في قياس مع بعض = ضعيف فعلاً */
        private const val SUSPECT = 0.25
        private const val WEAK = 0.5
        private const val BUSY_BPS = 2_000_000.0
        /** فوق السرعة دي (Mbps) الطريق مش ضعيف مهما كان إخواته أسرع */
        private const val FAST = 5.0
    }

    val lanes = ways.map { Lane(it.first, it.second) }
    private val by = lanes.associateBy { it.id }
    private var last = 0L; private var usedAt = 0L
    private var nextSpeed = 0L; private var speedGap = SPEED_GAP
    private var speedAsked: String? = null

    init { lanes.filter { it.id !in guests }.take(n).forEach { it.st = St.ON } }

    val on get() = lanes.filter { it.st == St.ON }.map { it.id }
    val spares get() = lanes.count { it.st == St.SPARE && it.id !in guests }
    /** كل اللي ينفع يشتغل: الواقع بس هو اللي برّه */
    val able get() = lanes.count { it.st != St.DEAD }
    operator fun get(id: String) = by[id]

    /** قراءة العدّادات: (رفع، تنزيل) لكل طريق من أول الاتصال. بترجّع اللي محتاج فحص */
    fun tick(now: Long, count: Map<String, Pair<Long, Long>>): List<Pair<String, Ask>> {
        val dt = (now - last).coerceAtLeast(1); val first = last == 0L; last = now
        for (l in lanes) {
            val (u, d) = count[l.id] ?: continue
            val du = u - l.up; val dd = d - l.down; l.up = u; l.down = d
            if (first) { l.downAt = now; continue }
            l.bps = dd.coerceAtLeast(0) * 8000.0 / dt
            l.peaks.addLast(now to l.bps); while (l.peaks.isNotEmpty() && now - l.peaks.first().first > WINDOW_MS) l.peaks.removeFirst()
            if (dd > 0) { l.downAt = now; l.silentAt = 0 } else if (du > 0 && l.silentAt == 0L) l.silentAt = now
        }
        val live = lanes.filter { it.st == St.ON }
        val ask = ArrayList<Pair<String, Ask>>()
        if (live.sumOf { it.bps } > USED_BPS) usedAt = now
        val busy = usedAt > 0 && now - usedAt < 60_000
        for (l in live) {
            if (now < l.nextAlive) continue
            if (l.silentAt > 0 && now - l.silentAt >= SILENT_MS || busy && now - l.downAt >= IDLE_MS) { ask += l.id to Ask.ALIVE; l.nextAlive = now + 10_000 }
        }
        lanes.filter { (it.st == St.DEAD) && now >= it.backAt }.take(1).forEach { ask += it.id to Ask.ALIVE; it.backAt = now + it.backGap }
        lanes.filter { it.st == St.SLOW && now >= it.backAt }.forEach { it.st = St.SPARE }
        if (n <= SIZE && ask.isEmpty() && speedAsked == null && now >= nextSpeed && live.size > 1) {
            val slow = live.filter { it.steady }.minByOrNull { it.peak }
            val ref = live.filter { it !== slow }.maxOf { it.peak }
            if (slow != null && ref >= BUSY_BPS && slow.peak < ref * SUSPECT) { ask += slow.id to Ask.SPEED; speedAsked = slow.id; nextSpeed = now + speedGap }
        }
        return ask
    }

    /** الطريق اللي نقيس جنبه المشكوك فيه: أسرع واحد شغّال غيره */
    fun rival(id: String): String? = lanes.filter { it.st == St.ON && it.id != id }.maxByOrNull { it.peak }?.id

    /**
     * مين يتفحص مع المشكوك فيهم [ids] **في نفس اللحظة**: كل الشغّالين. بايتات وصلت من ثانية مش دليل إن الشبكة شغّالة دلوقتي
     * (في المعمل طريق نزّل آخر بايتاته بعد ما الشبكة كلها وقعت، فالباقي اتظلم). راجع من الموت بس؟ يتفحص لوحده.
     */
    fun jury(ids: List<String>): List<String> = if (ids.any { by[it]?.st == St.ON }) (ids + on.filter { it !in ids }.take(SIZE)).distinct() else ids

    /** 2.99.68: العدد اتغيّر. بترجّع اللي يتفحصوا مع بعض عشان يدخلوا: الأسرع الأول، والبطيء ([guests]) في الآخر */
    fun grow(to: Int): List<String> {
        n = to; speedAsked = null
        return lanes.filter { it.st == St.SPARE || it.st == St.SLOW }.sortedWith(compareBy<Lane> { it.id in guests }.thenByDescending { it.mbps }).take(to - on.size).map { it.id }
            .onEach { by.getValue(it).st = St.SPARE }
    }

    /** يرجع لـ [to]: اللي كانوا شغّالين قبلها ([keep]) الأول، ولو حد منهم وقع يكمّل الأسرع. اللي بيخرج بيبقى احتياطي (الاتصالات المفتوحة بتكمّل) */
    fun shrink(to: Int, keep: List<String>) {
        n = to; speedAsked = null
        val stay = lanes.filter { it.st == St.ON }.sortedWith(compareBy<Lane> { it.id !in keep }.thenBy { it.id in guests }.thenByDescending { it.mbps }).take(to).map { it.id }.toSet()
        lanes.filter { it.st == St.ON && it.id !in stay }.forEach { it.st = St.SPARE; it.bps = 0.0; it.silentAt = 0; it.peaks.clear() }
    }

    /** نتيجة الفحص [all] ← المشكوك فيهم [ids] اللي خرجوا من الفريق (فاضي = الشبكة كلها واقعة، أو كلهم سليمين). الشهود مابيخرجوش بفحص واحد */
    fun alive(ids: List<String>, all: Map<String, Boolean>, now: Long): List<String> {
        val sure = all.values.any { it }
        val res = all.filter { (id, ok) -> ok || id in ids }
        val out = ArrayList<String>()
        for ((id, ok) in res) {
            val l = by[id] ?: continue
            l.silentAt = 0
            if (ok) {
                l.backGap = BACK_MS
                if (l.st == St.DEAD) l.st = St.SPARE
                l.downAt = now
            } else if (l.st == St.DEAD) { l.backGap = (l.backGap * 2).coerceAtMost(BACK_MAX); l.backAt = now + l.backGap
            } else if (sure) { l.st = St.DEAD; l.bps = 0.0; l.backGap = BACK_MS; l.backAt = now + BACK_MS; out += id
            } else l.nextAlive = now + 5_000
        }
        return out
    }

    /** نتيجة قياس المشكوك فيه جنب [rival] في نفس الوقت. true = ضعيف فعلاً وخرج من الفريق */
    fun speed(id: String, mbps: Double, ref: Double, now: Long): Boolean {
        speedAsked = null
        val l = by[id] ?: return false
        // 2.99.63: عناوين كتير احتياطي وبعضها 1–2 Mbps: مانبدّلش البطيء بأبطأ منه
        val weak = l.st == St.ON && ref > 0 && mbps < FAST && mbps < ref * WEAK && (mbps < WifiHunterMath.GOOD || lanes.any { it.st == St.SPARE && it.mbps > mbps * 1.3 })
        if (!weak || on.size <= 2 && spares == 0) { speedGap = (speedGap * 2).coerceAtMost(SPEED_GAP_MAX); return false }
        speedGap = SPEED_GAP
        l.st = St.SLOW; l.bps = 0.0; l.backAt = now + BACK_MAX
        return true
    }

    /** 2.99.58: عايش بس مابيوصلش لخدمة «التنزيل المتوازي» (مثلاً جدار الخادم قافلها على AmneziaWG) ← احتياطي ينفع بداله، لو فيه */
    fun unfit(id: String, now: Long): Boolean {
        val l = by[id] ?: return false
        if (l.st != St.ON || spares == 0) return false
        l.st = St.SLOW; l.bps = 0.0; l.backAt = now + BACK_MAX
        return true
    }

    /** الفريق ناقص؟ أسرع احتياطي نفحصه عشان يدخل */
    fun wanted(): String? = if (on.size >= n) null else lanes.filter { it.st == St.SPARE && (n > SIZE || it.id !in guests) }.sortedWith(compareBy<Lane> { it.id in guests }.thenByDescending { it.mbps }).firstOrNull()?.id

    /** نتيجة فحص الاحتياطي [id] */
    fun join(id: String, ok: Boolean, now: Long): Boolean {
        val l = by[id] ?: return false
        if (l.st != St.SPARE) return false
        if (ok && on.size < n) { l.st = St.ON; l.downAt = now; l.silentAt = 0; l.peaks.clear(); return true }
        if (!ok) { l.st = St.DEAD; l.backAt = now + l.backGap; l.backGap = (l.backGap * 2).coerceAtMost(BACK_MAX) }
        return false
    }

    /**
     * 2.99.59 (#120): الهاتف صحي أو الشبكة رجعت. أول طريق يرد مش معناه إن الباقي مات — كل واحد ياخد [ms] قبل ما يتحكم عليه،
     * واللي كان واقع يتجرّب قريب بدل ما يستنى دوره (لحد 10 دقايق).
     */
    fun calm(now: Long, ms: Long) = lanes.forEach { l ->
        l.silentAt = 0; l.downAt = now; l.nextAlive = maxOf(l.nextAlive, now + ms)
        if (l.st == St.DEAD) { l.backGap = BACK_MS; l.backAt = minOf(l.backAt, now + 2_000) }
    }

    /** أول الاتصال: مين من الفريق رد. اللي مارَدّش بيخرج من غير ضجة */
    fun started(ok: Set<String>, now: Long) { lanes.filter { it.st == St.ON && it.id !in ok }.forEach { it.st = St.DEAD; it.backAt = now + 20_000 } }
}
