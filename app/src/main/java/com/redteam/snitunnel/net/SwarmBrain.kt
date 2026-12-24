package com.redteam.snitunnel.net

import java.util.Locale

/** اللي الشاشة بتعرضه عن «السرب» */
data class SwarmView(
    /** شغّالين دلوقتي · بيتجرّبوا (0 = مفيش تجربة) · أقصى عدد ممكن بالعناوين الموجودة */
    val size: Int, val trying: Int, val have: Int, val steps: List<SwarmBrain.Step>, val say: SwarmBrain.Say, val from: Double = 0.0, val to: Double = 0.0,
    /** العدد اللي نرجعله أول ما يبدأ تنزيل (0 = لسه مانعرفش) · بيقيس بتنزيل تجريبي دلوقتي · برنامج الخادم أقدم من المطلوب (null = لسه ماردّش) */
    val best: Int = 0, val building: Boolean = false, val oldServer: Boolean? = false,
    /** اللي بيوصل للتطبيقات دلوقتي (من غير النسخ المكررة) */
    val mbps: Double = 0.0
) {
    /** آخر سرعة اتقاست بالعدد ده، للشاشة وهو ساكت (0 = لسه) */
    val held get() = steps.lastOrNull { it.ok && it.n == size }?.mbps ?: 0.0
    val warn get() = say == SwarmBrain.Say.SHRUNK || say == SwarmBrain.Say.FEW

    /** الجملة اللي تحت الرسمة */
    fun text(): String = when (say) {
        SwarmBrain.Say.FEW -> "لا توجد عناوين كافية بعد. ابحث عن عناوين أكثر ليكبر السرب."
        SwarmBrain.Say.READY -> "يبدأ من أسرع أربعة عناوين، ويضيف البقية مع أول تنزيل."
        SwarmBrain.Say.TRYING -> "يجرّب ${SwarmBrain.more(trying - size)}، ويقيس السرعة معها."
        SwarmBrain.Say.CHECKING -> "يقارن بالسرعة من دونها."
        SwarmBrain.Say.GREW -> "زادت السرعة من ${f(from)} إلى ${f(to)}، فبقيت في السرب."
        SwarmBrain.Say.FULL -> "زادت السرعة من ${f(from)} إلى ${f(to)}. السرب مكتمل."
        SwarmBrain.Say.SAME -> "لم يُحدث ذلك فرقاً، فعاد إلى ${SwarmBrain.word(size)}."
        SwarmBrain.Say.LINE -> "عاد إلى ${SwarmBrain.word(size)}، فالخط يعمل بأقصى سرعته."
        SwarmBrain.Say.SHRUNK -> "ضعف الخط، فعاد إلى ${SwarmBrain.word(size)}."
        SwarmBrain.Say.ASLEEP -> if (best > size) "يستريح الآن، ويعود إلى ${SwarmBrain.word(best)} مع أول تنزيل." else "يستريح الآن، ويجرّب من جديد مع أول تنزيل."
    }

    /** سطر التقرير الشامل: كل خطوة بسرعتها، والحكم بالكلام */
    fun report(): String = "$size من $have عنواناً يعمل · " + (if (steps.isEmpty()) "لم يُقَس بعد" else steps.joinToString(" ← ") { "${it.n}: ${"%.1f".format(Locale.US, it.mbps)}${if (it.ok) "" else " (لم تفد)"}" } + " Mbps") +
        " · ${text()} · برنامج الخادم ${when (oldServer) { null -> "لم يردّ بعد"; true -> "أقدم، ويحتاج تحديثاً"; else -> "محدّث" }}"

    companion object {
        private fun f(x: Double) = "\u2066${"%.1f".format(Locale.US, x)}\u2069"
    }
}

/**
 * 2.99.68 — عقل «السرب» (problems.md #132). الفكرة: عنوان بطيء لوحده مالوش لازمة، بس 24 عنوان بطيء مع بعض طريق سريع. «التنزيل المتوازي»
 * ([TeamBond]) بيقسّم كل اتصال على كل اللي شغّالين، وده بيقرر **كام واحد** يشتغلوا.
 *
 * منطق صافي (وبيتنادى من خيط المتابعة ومن الشاشة، فكل حاجة متزامنة): بياخد اللي وصل للتطبيقات فعلاً ([good]) وبيرجّع العدد المطلوب ([tick]). [TeamBridge] هو اللي بينفّذ.
 *
 *   4 ──جرّب──▶ 12 ──جرّب──▶ 24          كل خطوة: قِس، زوّد، قِس.
 *       ◀─ارجع واسأل تاني─                مازادتش؟ نرجع ونقيس **من جديد** قبل الحكم: الشبكة ممكن تكون هي اللي اتغيّرت في النص.
 *
 * ليه مش 24 على طول؟ في المعمل، خط ضعيف (2 ميجا) عليه 24 عنوان نزل من 1.9 لـ 0.6. فالزيادة لازم تثبت إنها بتفيد، ولو الخط ضعف بعدها
 * الحارس بيرجّعها. وقت السكوت بيرجع لأربعة (كل اتصال مفتوح بيصحّي الراديو)، وبيفتكر أحسن عدد فالتنزيل الجاي يبدأ منه.
 */
class SwarmBrain(
    /** سرعة الخط من غير نفق وقت البحث (0 = مش معروفة) */
    private val line: Double = 0.0,
    /** أحسن عدد من مرة فاتت على نفس الشبكة */
    best: Int = 0
) {

    enum class Say { FEW, READY, TRYING, CHECKING, GREW, FULL, SAME, LINE, SHRUNK, ASLEEP }
    enum class Phase { REST, TRY, CHECK, GUARD }
    /** خطوة في «كيف كبر السرب» */
    data class Step(val n: Int, val mbps: Double, val ok: Boolean)

    companion object {
        fun word(n: Int) = when { n == 1 -> "عنوان واحد"; n == 2 -> "عنوانين"; n in 3..10 -> "$n عناوين"; else -> "$n عنواناً" }
        fun more(n: Int) = when { n == 1 -> "عنواناً إضافياً"; n == 2 -> "عنوانين إضافيين"; n in 3..10 -> "$n عناوين إضافية"; else -> "$n عنواناً إضافياً" }

        const val BASE = TeamBrain.SIZE
        const val MAX = 24
        private val LADDER = listOf(12, MAX)
        /** بعد ما الطرق تدخل: كل واحد فيهم بيبدأ على الهادي */
        const val SETTLE = 3_000L
        /** بعد ما نرجع: اللي كان في السكة على اللي خرجوا بياخد وقته يعدّي. على خط 2 ميجا القياس بدري كان بيطلع 1.4 بدل 1.9، فـ 12 عنوان اتقبلوا غلط */
        const val DRAIN = 5_000L
        const val SPAN = 4_500L
        /** التنزيل لازم يبقى شغّال من كده قبل القياس الأول: أول ثواني أبطأ من السرعة الحقيقية */
        const val WARM = 7_500L
        /** مانستناش طريق مابيدخلش أكتر من كده */
        private const val JOIN = 6_000L
        /** زيادة أقل من كده مش زيادة (القياس نفسه بيتهز لحد 9% في المعمل) */
        const val GAIN = 1.15
        /** ومازادش عن القياس **الأول** بس زاد عن التاني؟ الشبكة بتتهز، فمحتاجين دليل أقوى */
        const val SURE = 1.3
        /**
         * والزيادة لازم تبقى حاجة تتحس كمان (Mbps). على خط ضعيف 15% = 0.3 ميجا، والقياس بيتهز كده لوحده: في المعمل 12 عنوان اتقبلوا على
         * خط 2 ميجا عشان «زادت من 1.5 لـ 1.9». السرب الحقيقي بيزوّد من 5 ميجا وطالع، فالشرط ده مابيلمسوش
         */
        const val LEAST = 0.6
        /** أقل من كده مش تنزيل: رسايل وصفحات صغيرة */
        const val DEMAND = 0.4
        const val AGAIN = 60_000L
        private const val AGAIN_MAX = 600_000L
        const val IDLE = 90_000L
        private const val GUARD_EACH = 60_000L
    }

    private class P(val t: Long, val b: Long)
    private val pts = ArrayDeque<P>()

    var size = BASE; private set
    /** العدد المطلوب دلوقتي (أكبر من [size] = تجربة) */
    var target = BASE; private set
    var best = best.coerceAtMost(MAX).takeIf { it > BASE } ?: 0; private set
    var phase = Phase.REST; private set
    var steps: List<Step> = emptyList(); private set
    /** كام طريق ينفع يشتغل دلوقتي (الواقع مابيتحسبش) */
    var have = BASE
    private var say = Say.READY; private var from = 0.0; private var to = 0.0
    private var base = 0.0; private var tried = 0.0; private var trial = 0; private var held = 0.0
    private var began = 0L; private var t0 = 0L
    private var nextAt = 0L; private var guardAt = 0L; private var usedAt = 0L; private var flowAt = 0L; private var fails = 0
    val busy get() = phase != Phase.REST

    /** [bytes] = كل اللي وصل للتطبيقات من أول الاتصال، عند [t] */
    @Synchronized fun good(t: Long, bytes: Long) {
        val l = pts.lastOrNull()
        if (l != null && t <= l.t) return
        if (l != null && bytes < l.b - 1_000_000) pts.clear()   // جلسة جديدة. نزول صغير = بيانات الجوال اتخصمت، مش رجوع
        pts.addLast(P(t, if (pts.isEmpty()) bytes else maxOf(bytes, l!!.b))); while (t - pts.first().t > 15_000) pts.removeFirst()
    }

    /** Mbps بين [a] و[b]، أو −1 لو البيانات مش مغطّية نص المدة (التنزيل خلص) */
    private fun rate(a: Long, b: Long): Double {
        val x = pts.firstOrNull { it.t >= a } ?: return -1.0; val y = pts.lastOrNull { it.t <= b } ?: return -1.0
        return if (y.t - x.t < (b - a) * 0.5) -1.0 else (y.b - x.b) * 8.0 / (y.t - x.t) / 1000
    }

    /** تنزيل بجد ومستمر، مش صفحة بتفتح ولا فيديو بياخد نفسه كل شوية */
    private fun steady(now: Long): Double? {
        val l = pts.filter { now - it.t <= 5_500 }
        if (l.size < 4 || now - l.last().t > 2_300) return null
        val v = (l.last().b - l.first().b) * 8.0 / (l.last().t - l.first().t) / 1000
        return v.takeIf { it >= DEMAND && l.zipWithNext { a, b -> (b.b - a.b) * 8.0 / (b.t - a.t) / 1000 }.count { s -> s < v * 0.35 } <= 1 }
    }

    /** السرعة دلوقتي للشاشة */
    @Synchronized fun speed(now: Long): Double = if (pts.isEmpty() || now - pts.last().t > 3_000) 0.0 else rate(now - 4_000, now).coerceAtLeast(0.0)

    /** الخطوة اللي بعد [n]، أو null لو مفيش عناوين تكفي */
    private fun after(n: Int): Int? = (if (n == BASE && best > BASE) best else LADDER.firstOrNull { it > n })?.coerceAtMost(have.coerceAtMost(MAX))?.takeIf { it >= n + 2 }

    /** المستخدم طلب يقيس دلوقتي */
    @Synchronized fun kick() { nextAt = 0; fails = 0; if (phase == Phase.REST && after(size) == null && size > BASE) { size = BASE; target = BASE; best = 0 } }

    /** الهاتف صحي أو الشبكة اتغيّرت: الأرقام القديمة مالهاش معنى */
    @Synchronized fun reset() { pts.clear(); if (busy) { phase = Phase.REST; target = size; nextAt = 0 } }

    private fun begin(now: Long, p: Phase, n: Int) { phase = p; target = n; began = now; t0 = 0 }

    /** [up] = كام طريق داخل في التنزيل المتوازي دلوقتي. بترجّع العدد المطلوب */
    @Synchronized fun tick(now: Long, up: Int): Int {
        val flow = steady(now)
        if (flow != null || usedAt == 0L) usedAt = now
        if (flow == null) flowAt = 0 else if (flowAt == 0L) flowAt = now - 4_500   // [steady] نفسها محتاجة كده
        when (phase) {
            Phase.REST -> rest(now, flow)
            else -> {
                if (t0 == 0L && (if (target > size || phase == Phase.TRY) up >= target else up <= target) || t0 == 0L && now - began > JOIN) t0 = now
                val from = t0 + if (phase == Phase.TRY) SETTLE else DRAIN
                if (t0 > 0 && now >= from + SPAN + 300) judge(now, rate(from, from + SPAN + 300))
            }
        }
        return target
    }

    private fun rest(now: Long, flow: Double?) {
        if (after(BASE) == null && size == BASE) { say = Say.FEW; return }
        if (say == Say.FEW) say = Say.READY
        if (size > BASE && now - usedAt > IDLE) { size = BASE; target = BASE; say = Say.ASLEEP; nextAt = 0; return }
        if (flow == null) return
        if (size > BASE && now >= guardAt && flow < held * 0.45) { base = flow; trial = size; begin(now, Phase.GUARD, BASE); return }
        if (now < nextAt || now - flowAt < WARM) return
        val n = after(size) ?: return
        if (size == BASE) steps = listOf(Step(BASE, flow, true))
        base = flow; trial = n; say = Say.TRYING; begin(now, Phase.TRY, n)
    }

    private fun gained(x: Double, than: Double, k: Double) = x >= than * k && x - than >= LEAST

    private fun judge(now: Long, x: Double) { when (phase) {
        Phase.TRY -> if (gained(x, base, GAIN)) accept(now, x) else { tried = x.coerceAtLeast(0.0); say = Say.CHECKING; begin(now, Phase.CHECK, size) }
        Phase.CHECK -> when {
            // التنزيل خلص في النص: مفيش حكم، ونجرّب مع اللي بعده
            x < 0 -> { phase = Phase.REST; steps = steps.filter { it.n <= size }; say = if (size > BASE) Say.GREW else Say.READY; nextAt = now + 15_000 }
            gained(tried, x, if (tried >= base) GAIN else SURE) -> { base = x; steps = steps.map { if (it.n == size) it.copy(mbps = x) else it }; accept(now, tried, back = true) }
            else -> reject(now, x)
        }
        Phase.GUARD -> {
            if (x >= base * 0.95) { size = BASE; held = x; best = 0; steps = listOf(Step(BASE, x, true)); say = Say.SHRUNK; nextAt = now + AGAIN } else if (x >= 0) held = base
            target = size; phase = Phase.REST; guardAt = now + GUARD_EACH
        }
        Phase.REST -> Unit
    } }

    private fun accept(now: Long, x: Double, back: Boolean = false) {
        steps = steps.filter { it.n < trial } + Step(trial, x, true)
        from = base; to = x; size = trial; held = x; best = trial; fails = 0; target = size
        phase = Phase.REST; guardAt = now + GUARD_EACH; nextAt = 0
        val n = after(size)
        say = if (n == null) Say.FULL else Say.GREW
        // لسه راجعين من تأكيد: نسيبهم يدخلوا ويثبتوا، والتجربة الجاية مع القياس الجاي
        if (n != null && !back) { base = x; trial = n; begin(now, Phase.TRY, n) }
    }

    private fun reject(now: Long, x: Double) {
        steps = steps.filter { it.n < trial }.map { if (it.n == size) it.copy(mbps = x) else it } + Step(trial, tried, false)
        if (best == trial) best = if (size > BASE) size else 0
        held = x; phase = Phase.REST; target = size
        nextAt = now + (AGAIN shl fails.coerceAtMost(4)).coerceAtMost(AGAIN_MAX); fails++; guardAt = now + GUARD_EACH
        say = if (line > 0 && x >= line * 0.75) Say.LINE else Say.SAME
    }

    @Synchronized fun view(building: Boolean = false, oldServer: Boolean? = false, now: Long = 0): SwarmView {
        val trying = if (phase == Phase.TRY) target else 0
        // «زادت السرعة» بتفضل مكتوبة أول ثانيتين من التجربة اللي بعدها، عشان تتقري
        val s = if (phase == Phase.TRY && !(say == Say.GREW && t0 == 0L)) Say.TRYING else say
        return SwarmView(size, trying, have.coerceAtMost(MAX), steps, s, from, to, best, building, oldServer, if (now > 0) speed(now) else 0.0)
    }
}
