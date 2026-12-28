package com.redteam.snitunnel.net

import kotlin.math.sqrt

/**
 * 2.99.12–2.99.14 — حسابات وضع التوفير على طرق Cloudflare (problems.md #63، #64).
 * **كود صافي** (من غير أندرويد) عشان يتختبر في CI (`app/src/test/.../CfPolicyTest.kt`) — [CfSaver] هو اللي بيربطه بالتطبيق.
 *
 * النموذج: كل عنوان Cloudflare («مسار») على داتا فودافون ليه حد مجهول؛ لما يخلص بيتقفل (مهلة TCP) مدة ما وبعدين يرجع.
 * يعني الاحتياطي **بيتجدّد** زي بطارية بتشحن. الكود ده بيتعلّم الحد ومدة القفل من اللي حصل فعلاً، وبيوزّع الاستهلاك.
 */
object CfPolicy {
    const val MB = 1024L * 1024
    const val MIN = 60_000L
    const val HOUR = 3_600_000L

    const val DEFAULT_QUOTA = 20 * MB
    const val MIN_QUOTA = 3 * MB
    /** أقل استهلاك على عنوان عشان قفلته تتحسب «حد» (أقل من كده غالباً حجب عادي مش حصة) */
    const val LEARN_MIN_BYTES = 1 * MB
    /** مدة القفل الافتراضية لحد ما نتعلّم — اللي اتلاحظ يوم 2026-12-18: اتقفل قبل 08:23 ورجع قبل 10:38 */
    const val DEFAULT_COOL_MS = 2 * HOUR
    const val MIN_COOL_MS = 15 * MIN
    const val MAX_COOL_MS = 24 * HOUR
    /** الحصة الآمنة = 70% من التقدير الحذر للحد */
    const val SAFETY = 0.7
    /** التنقّل الإجباري (قبل الحد) */
    const val HARD_FRAC = 0.8
    /** توزيع الاستهلاك بالتساوي: ننقل لو الحالي سابق أقل مسار بـ 25% وقعدنا عليه 15 دقيقة على الأقل */
    const val LEVEL_STEP = 0.25
    const val MIN_DWELL_MS = 15 * MIN
    /** تجهيز المسار الجاي بدري */
    const val PREWARM_FRAC = 0.6
    /** حد السرعة التلقائي (كيلوبت) */
    const val FLOOR_KBPS = 400
    const val CEIL_KBPS = 1000
    const val LAST_KBPS = 500
    const val UP_KBPS = 500
    /** أولوية التفاعلي: أي اتصال يعدّي 2 ميجا بياخد نص الحد بس */
    const val BULK_AFTER = 2 * MB
    const val BULK_MIN_KBPS = 150

    /** قفلة اتلاحظت: الاستهلاك والوقت الفعلي اللي العنوان شال فيه بيانات لحد ما اتقفل */
    data class Block(val bytes: Long, val activeMs: Long, val at: Long)
    /** قفلة ورجوع: بين آخر فحص فشل [lowMs] وأول فحص نجح [highMs] (من وقت القفل) */
    data class Cool(val lowMs: Long, val highMs: Long) { val mid get() = (lowMs + highMs) / 2 }

    enum class Trigger(val ar: String) { UNKNOWN("غير معروف بعد"), BYTES("بالحجم"), TIME("بالوقت"), MIXED("غير واضح") }

    /** كمية بالاستيفاء الخطي (q من 0 لـ 1) */
    fun quantile(xs: List<Long>, q: Double): Long {
        if (xs.isEmpty()) return 0
        val s = xs.sorted()
        val pos = q.coerceIn(0.0, 1.0) * (s.size - 1)
        val lo = pos.toInt(); val hi = minOf(lo + 1, s.size - 1)
        return (s[lo] + (s[hi] - s[lo]) * (pos - lo)).toLong()
    }

    /** معامل الاختلاف (الانحراف ÷ المتوسط) — الصغير = ثابت */
    fun cv(xs: List<Long>): Double {
        if (xs.size < 2) return Double.NaN
        val m = xs.average(); if (m <= 0) return Double.NaN
        val v = xs.sumOf { (it - m) * (it - m) } / (xs.size - 1)
        return sqrt(v) / m
    }

    /** تقدير حذر: أقل قيمة لحد 4 ملاحظات، وبعد كده أقل 20% (عشان قفلة صدفة ماتبوّظش الحساب) */
    private fun cautious(xs: List<Long>) = if (xs.size < 5) xs.min() else quantile(xs, 0.2)

    /** الحد بالحجم: إيه اللي بيتكرّر — الحجم ولا الوقت؟ (محتاج 3 قفلات) */
    fun trigger(blocks: List<Block>): Trigger {
        if (blocks.size < 3) return Trigger.UNKNOWN
        val cb = cv(blocks.map { it.bytes }); val ct = cv(blocks.map { it.activeMs })
        if (cb.isNaN() || ct.isNaN()) return Trigger.UNKNOWN
        // 2.99.17: «ثابت» = معامل اختلاف ≤ 30% — بيانات 19/12 (وقت 11–28 دقيقة، 43%) مش ثابتة، فمش «بالوقت»
        if (minOf(cb, ct) > 0.3) return Trigger.MIXED
        return when {
            cb <= ct * 0.7 -> Trigger.BYTES
            ct <= cb * 0.7 -> Trigger.TIME
            else -> Trigger.MIXED
        }
    }

    fun quota(blocks: List<Block>): Long {
        val xs = blocks.map { it.bytes }.filter { it >= LEARN_MIN_BYTES }
        if (xs.isEmpty()) return DEFAULT_QUOTA
        return maxOf(MIN_QUOTA, (cautious(xs) * SAFETY).toLong())
    }

    /** الحد بالوقت (لو الحد طلع بالوقت بس) — null غير كده */
    fun timeQuotaMs(blocks: List<Block>): Long? {
        if (trigger(blocks) != Trigger.TIME) return null
        return maxOf(5 * MIN, (cautious(blocks.map { it.activeMs }) * SAFETY).toLong())
    }

    /** مدة القفل: أعلى 80% من منتصف فترات الرجوع (حذرة من الناحية التانية: ماننتظرش أقل من اللازم في التخطيط) */
    fun cooldown(cools: List<Cool>): Long {
        if (cools.isEmpty()) return DEFAULT_COOL_MS
        val mids = cools.map { it.mid }
        val v = if (mids.size < 3) mids.max() else quantile(mids, 0.8)
        return v.coerceIn(MIN_COOL_MS, MAX_COOL_MS)
    }

    /** فحص الرجوع (المواعيد الأساسية): بعد 15 دقيقة، وبعدين 30، وبعدين كل ساعة */
    fun probeDelay(attempt: Int): Long = when (attempt) { 0 -> 15 * MIN; 1 -> 30 * MIN; else -> 60 * MIN }

    /**
     * 2.99.19 — ميعاد فحص الرجوع الجاي (problems.md #69). المواعيد الأساسية ([probeDelay]) كانت بتقيس مدة القفل بغلط لحد
     * ساعة (عشان كده «2–3 ساعات»). [attempt] = عدد الفحوص اللي فشلت بعد التأكيد (0 = أول فحص بعد التأكيد، من [blockedAt]).
     * [mids] = منتصف مدد القفل اللي اتقاست قبل كده (من وقت القفل).
     * - **من غير قياس:** نفس المواعيد لحد 90 دقيقة من القفل، وبعدها كل 20 دقيقة (بدل كل ساعة).
     * - **بعد قياس:** كل 10 دقايق من نص ساعة قبل أقصر مدة اتقاست لحد نص ساعة بعد أطول مدة، وبرّه كده المواعيد الأساسية
     *   (قبل الفترة: بنقفز لأولها لو أقرب) وكل ساعة بعدها.
     * أقل فاصل 5 دقايق. كل فحص = محاولة TCP واحدة (من غير بيانات).
     */
    fun nextProbe(blockedAt: Long, now: Long, attempt: Int, mids: List<Long>): Long {
        val base = if (attempt == 0) blockedAt + probeDelay(0) else now + probeDelay(attempt)
        val next = if (mids.isEmpty()) {
            if (now - blockedAt >= 90 * MIN) now + 20 * MIN else minOf(base, blockedAt + 90 * MIN)
        } else {
            val lo = blockedAt + mids.min() - 30 * MIN
            val hi = blockedAt + mids.max() + 30 * MIN
            when {
                now < lo -> minOf(base, lo)
                now < hi -> now + 10 * MIN
                else -> now + 60 * MIN
            }
        }
        return next.coerceAtLeast(now + 5 * MIN)
    }

    /**
     * 2.99.19 — نوع القفلة (problems.md #69):
     * - [PRE]: اتقفل وإحنا مستهلكين عليه صفر — غالباً كان مقفول من قبل (مستكشف المسارات أو جلسة قبلها): مش حدث، ومش بنتعلّم منه مدة القفل.
     * - [JOIN]: فيه حدث في آخر 3 دقايق ← نفس الحدث (موقع تاني اتقفل معاه).
     * - [QUIET]: «قفل بلا استهلاك» — أقل من [LEARN_MIN_BYTES] ولوحده: دليل إن السبب مش الحجم، بيتسجّل منفصل عن الأحداث.
     * - [EVENT]: حدث قفل جديد.
     */
    enum class BlockKind { PRE, JOIN, QUIET, EVENT }

    fun blockKind(used: Long, sinceLastEventMs: Long?): BlockKind = when {
        used <= 0 -> BlockKind.PRE
        sinceLastEventMs != null && sinceLastEventMs in 0..(3 * MIN) -> BlockKind.JOIN
        used < LEARN_MIN_BYTES -> BlockKind.QUIET
        else -> BlockKind.EVENT
    }

    /** نسبة استهلاك المسار من حصته — بالحجم، أو بالوقت لو الحد طلع بالوقت (الأعلى فيهم) */
    fun frac(bytes: Long, activeMs: Long, quota: Long, timeQuota: Long?): Double {
        val b = bytes.toDouble() / quota.coerceAtLeast(1)
        val t = timeQuota?.let { activeMs.toDouble() / it.coerceAtLeast(1) } ?: 0.0
        return maxOf(b, t)
    }

    enum class Move { NONE, LEVEL, HARD }

    /**
     * محتاجين ننقل؟ HARD عند 80% (قبل الحد). LEVEL (توزيع بالتساوي) لو فيه مسار تاني أقل بـ 25% وقعدنا 15 دقيقة —
     * عشان كل المسارات تستهلك بنفس المعدل، ولو الحد بنافذة زمنية ممكن ماحدش فيهم يتقفل أصلاً.
     */
    fun move(curFrac: Double, bestOtherFrac: Double?, dwellMs: Long): Move = when {
        curFrac >= HARD_FRAC && bestOtherFrac != null && bestOtherFrac < HARD_FRAC -> Move.HARD
        bestOtherFrac != null && dwellMs >= MIN_DWELL_MS && curFrac >= bestOtherFrac + LEVEL_STEP -> Move.LEVEL
        else -> Move.NONE
    }

    /** حالة مسار للتخطيط */
    data class Lane(val frac: Double, val coolingFor: Long? = null)

    /**
     * حد التنزيل التلقائي (كيلوبت): الباقي في المسارات الجاهزة + اللي هيرجع خلال مدة قفل واحدة، موزّع على مدة القفل دي.
     * كده الاحتياطي **مايخلصش** طول ما الاستهلاك تحت الحد. بين [FLOOR_KBPS] و[CEIL_KBPS].
     * [learned] = اتلاحظ حد واحد على الأقل — قبل كده الحصة تخمين، فمفيش تقييد على تخمين (السقف).
     */
    fun adaptiveKbps(lanes: List<Lane>, quota: Long, coolMs: Long, learned: Boolean = true): Int {
        if (lanes.isEmpty() || !learned) return CEIL_KBPS
        val usable = quota * HARD_FRAC
        val ready = lanes.filter { it.coolingFor == null }.sumOf { ((1 - it.frac / HARD_FRAC).coerceIn(0.0, 1.0)) * usable }
        val regen = lanes.filter { it.coolingFor != null && it.coolingFor <= coolMs }.size * usable
        val bytesPerSec = (ready + regen) / (coolMs / 1000.0)
        return (bytesPerSec * 8 / 1000).toInt().coerceIn(FLOOR_KBPS, CEIL_KBPS)
    }

    /** السرعة المستدامة (كيلوبت) = كل الحصص ÷ مدة القفل — لو الاستهلاك تحتها، الاحتياطي مابيخلصش */
    fun sustainableKbps(lanes: Int, quota: Long, coolMs: Long): Int =
        (lanes * quota * HARD_FRAC * 8 / 1000.0 / (coolMs / 1000.0)).toInt()

    /**
     * الاحتياطي يكفي قد إيه بمعدل الاستهلاك الفعلي [useKbps] (مش الحد) — null = مستدام (مابيخلصش).
     * الباقي ÷ (الاستهلاك − التجدّد).
     */
    fun etaMs(lanes: List<Lane>, quota: Long, coolMs: Long, useKbps: Double): Long? {
        val sustain = sustainableKbps(lanes.size, quota, coolMs)
        if (useKbps <= sustain || useKbps <= 0) return null
        val usable = quota * HARD_FRAC
        val ready = lanes.filter { it.coolingFor == null }.sumOf { ((1 - it.frac / HARD_FRAC).coerceIn(0.0, 1.0)) * usable }
        val netBytesPerSec = (useKbps - sustain) * 1000 / 8
        return (ready / netBytesPerSec * 1000).toLong()
    }

    /** سرعة الاتصال «التقيل» (فيديو/تحميل) بعد [BULK_AFTER] */
    fun bulkKbps(capKbps: Int) = maxOf(BULK_MIN_KBPS, capKbps / 2)

    /**
     * 2.99.16 — «المسار» = الموقع مش العنوان (problems.md #65): تجربة 18/12 قفلت عنوانين speedtest **في نفس اللحظة**
     * بعد 63 و31 ميجا (الوسيط كان بيوزّع عليهم مع بعض) — فودافون بيعدّ المجموع.
     * التجميع: العناوين اللي جاية من نفس الاسم مسار واحد، والأسماء اللي بتشترك في عنوان مسار واحد (اتحاد مجموعات).
     * [ipNames] = عنوان ← الأسماء اللي بيجي منها. بيرجّع عنوان ← مفتاح المسار (أصغر اسم في المجموعة أبجدياً).
     */
    fun groupSites(ipNames: Map<String, Set<String>>): Map<String, String> {
        val parent = HashMap<String, String>()
        fun find(x: String): String { var r = x; while (parent[r] != null && parent[r] != r) r = parent[r]!!; parent[x] = r; return r }
        fun union(a: String, b: String) { val ra = find(a); val rb = find(b); if (ra != rb) { if (ra < rb) parent[rb] = ra else parent[ra] = rb } }
        ipNames.forEach { (ip, ns) ->
            val keys = ns.filter { it.isNotBlank() }.ifEmpty { setOf(ip) }.map { "n:$it" }
            keys.forEach { parent.putIfAbsent(it, it) }
            keys.zipWithNext().forEach { (a, b) -> union(a, b) }
        }
        val members = HashMap<String, MutableSet<String>>()
        parent.keys.forEach { members.getOrPut(find(it)) { sortedSetOf() } += it.removePrefix("n:") }
        val key = members.mapValues { (_, v) -> v.min() }
        return ipNames.mapValues { (ip, ns) -> key.getValue(find("n:" + (ns.firstOrNull { it.isNotBlank() } ?: ip))) }
    }

    /** دمج القفلات اللي حصلت مع بعض (خلال [windowMs]) — قفلة واحدة لموقع واحد: مجموع الحجم وأطول وقت */
    fun mergeBlocks(blocks: List<Block>, windowMs: Long = 3 * MIN): List<Block> {
        val out = mutableListOf<Block>()
        blocks.sortedBy { it.at }.forEach { b ->
            val last = out.lastOrNull()
            if (last != null && b.at - last.at <= windowMs) out[out.size - 1] = Block(last.bytes + b.bytes, maxOf(last.activeMs, b.activeMs), last.at)
            else out += b
        }
        return out
    }

    /**
     * 2.99.17 — «حدث قفل» (problems.md #66): 19/12 04:53 موقعين مختلفين (nagwa وpresidency) اتقفلوا في 5 ثواني بعد
     * 13 و5.7 ميجا — يعني القفل مش بالضرورة «حصة موقع». كل القفلات اللي بتحصل في 3 دقايق = حدث واحد، ومعاه السياق اللي
     * يفرّق بين الفرضيات. القيم السالبة = مش معروفة (أحداث قبل 2.99.17).
     */
    data class Event(val at: Long, val sites: Int, val bytes: Long, val sessionMs: Long, val conns10m: Int,
                     /** 2.99.43 (problems.md #93): أكبر اتصال واحد (بايت) وأطوله (ms) على المواقع المقفولة وقت القفل — -1 = مش معروف */
                     val maxConnBytes: Long = -1, val maxConnMs: Long = -1)

    enum class Factor(val ar: String) {
        BYTES("الحجم الكلي"), SESSION("مدة النفق"), CONNS("الاتصالات الجديدة في 10 دقائق"),
        CONN_BYTES("حجم أكبر اتصال واحد"), CONN_TIME("مدة أطول اتصال واحد")
    }

    /** 2.99.43: اتصال واحد عبر الوسيط — [end] = 0 لو لسه مفتوح */
    data class Conn(val start: Long, val end: Long, val bytes: Long)

    /**
     * 2.99.43 (#93): أكبر اتصال واحد وأطوله من الاتصالات اللي كانت شغّالة وقت القفل (مفتوحة، أو اتقفلت في آخر [windowMs] —
     * القفل نفسه بيموّتها قبل ما نعرف). (-1, -1) لو مفيش.
     */
    fun connStats(conns: List<Conn>, now: Long, windowMs: Long = 3 * MIN): Pair<Long, Long> {
        val live = conns.filter { it.end == 0L || now - it.end <= windowMs }
        if (live.isEmpty()) return -1L to -1L
        return live.maxOf { it.bytes } to live.maxOf { (if (it.end == 0L) now else it.end) - it.start }
    }

    /** كل عامل ومعامل اختلافه عبر الأحداث (الأصغر = الأثبت = الأرجح إنه السبب) — محتاج 3 أحداث معروفة القيمة */
    fun factors(events: List<Event>): List<Pair<Factor, Double>> {
        val vals = mapOf(
            Factor.BYTES to events.map { it.bytes }.filter { it > 0 },
            Factor.SESSION to events.map { it.sessionMs }.filter { it > 0 },
            Factor.CONNS to events.map { it.conns10m.toLong() }.filter { it > 0 },
            Factor.CONN_BYTES to events.map { it.maxConnBytes }.filter { it > 0 },
            Factor.CONN_TIME to events.map { it.maxConnMs }.filter { it > 0 },
        )
        return vals.mapNotNull { (f, xs) -> if (xs.size < 3) null else cv(xs).takeIf { !it.isNaN() }?.let { f to it } }.sortedBy { it.second }
    }

    /** النموذج واضح كفاية إننا نقيّد على أساسه؟ (الحد بالحجم أو بالوقت بثبات) — غير كده: مفيش تقييد على نموذج مش واضح */
    fun modelClear(t: Trigger) = t == Trigger.BYTES || t == Trigger.TIME

    /** «2.5 ساعة» / «40 دقيقة» */
    fun dur(ms: Long): String = when {
        ms >= HOUR -> { val h = ms / HOUR.toDouble(); if (h >= 10) "${h.toInt()} ساعة" else String.format(java.util.Locale.US, "%.1f ساعة", h) }
        else -> "${(ms / MIN).coerceAtLeast(1)} دقيقة"
    }
}
