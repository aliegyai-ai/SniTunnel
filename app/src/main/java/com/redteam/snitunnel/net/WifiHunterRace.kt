package com.redteam.snitunnel.net

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** اللي السباق محتاجه من الشبكة. الحقيقي [WifiHunterMeter]، والاختبارات ليها خط وهمي مليان ضوضاء */
interface WifiProbe {
    /** يجهّز الطرق دي للفتح (محرّك واحد للكل)، من غير ما يبعت حاجة على الشبكة */
    suspend fun prepare(ways: List<WifiWay>)
    /** سرعة الخط من غير نفق من كام موقع معروف: (الموقع، القياس) */
    suspend fun line(): List<Pair<String, WifiSample>>
    /** يفتح الطريق (لو مش مفتوح) ويرجّع زمن أول رد HTTPS منه، أو null لو مافتحش */
    suspend fun open(w: WifiWay): Double?
    /** [w].id = [WifiScore.LINE] ← من غير نفق. [ping] = قيس زمن الرد والتنزيل شغّال */
    suspend fun down(w: WifiWay, bytes: Long, maxMs: Long, conns: Int, ping: Boolean = false): WifiSample
    suspend fun up(w: WifiWay, bytes: Long, maxMs: Long): Double
    fun close(w: WifiWay)
    /** الدفعة دي خلصت ومش راجعين لها: المحرّك بتاعها يتقفل */
    fun retire(ways: List<WifiWay>)
    /** كل اللي اتنزّل واترفع من أول السباق */
    val used: Long
    fun now(): Long
}

/**
 * سباق الواي فاي: كل المواقع شغّالة، فالسؤال «مين الأسرع؟» مش «مين بيعدّي؟».
 *
 *  1. سرعة الخط نفسه من غير نفق
 *  2. تصفية: عيّنة صغيرة من كل طريق — الفتح بالتوازي، والتنزيل واحد واحد (اتنين مع بعض بيقسموا الخط فالفرق بيضيع)
 *  3. نصف نهائي: عيّنة أكبر لأحسن [semi]، وعليهم تركيبة «أحسن اسم × أحسن منفذ»
 *  4. النهائي: أحسن [finals] ومعاهم الخط المباشر، جولات ورا بعض (أ ب ج ج ب أ) عشان تغيّر الخط يقع على الكل بالتساوي، والوسيط هو الحكم
 *  5. 2.99.56 الاحتياطي ([deep]): [WifiHunterBrain] بيختار من مئات التركيبات، وكل واحد لازم يثبت إنه بيوصل [WifiHunterMath.GOOD]. لو لقى
 *     أسرع من الفايز بيعيد النهائي بينهم. 2.99.63 ([Deep.byAddr]): كل عنوان بيتعدّ مرة واحدة، ولما العناوين تخلص بيجيب غيرها ([Deep.refill])
 */
class WifiHunterRace(
    private val probe: WifiProbe,
    private val ways: List<WifiWay>,
    /** طرق كسبت قبل كده على الشبكة دي: بتتجرّب الأول وبتوصل نصف النهائي أكيد */
    private val known: Set<String> = emptySet(),
    private val cross: (List<WifiScore>) -> List<WifiWay> = { emptyList() },
    private val maxBytes: Long = MAX_BYTES,
    private val maxMs: Long = MAX_MS,
    private val deep: Deep? = null,
    /** المستخدم قال «كفاية»: اللي اتلقى يتحفظ */
    private val quit: () -> Boolean = { false },
    private val onStep: (Step) -> Unit = {}
) {
    enum class Phase { SWEEP, LINE, SCREEN, SEMI, FINAL, MORE, TEAM, DONE }

    /**
     * البحث عن الاحتياطي بعد السباق: لحد [goal] طريق مقبول، أو [maxBytes]/[maxMs] (من أول السباق كله)، أو [patience] محاولة من غير ولا
     * طريق مقبول. [pool] = كل اللي ممكن يتجرّب. [control] = طرق من نوع تاني بتتقاس بس لو مفيش ولا واحد عدّى — عشان نعرف العيب في مين
     */
    class Deep(val pool: List<WifiWay>, val goal: Int, val maxBytes: Long, val maxMs: Long, val patience: Int, val control: List<WifiWay> = emptyList(),
               /** من دفتر السرعة: (طريق، كان سريع؟) — تلميح ضعيف، القياس الجديد بيغلبه */
               val hints: List<Pair<WifiWay, Boolean>> = emptyList(),
               /** 2.99.63: [goal] = كام **عنوان مختلف** (false = كام طريق)، و[had] = عناوين محفوظة من قبل كده فمابتتعدّش تاني */
               val byAddr: Boolean = false, val had: Set<String> = emptySet(),
               /** عناوين جديدة وصلت للخادم، بالعدد المطلوب أو أقل (فاضي = مفيش تاني) */
               val refill: suspend (Int) -> List<WifiWay> = { emptyList() }) {
        internal fun unit(w: WifiWay) = if (byAddr) w.addr else w.id
    }

    data class Step(val phase: Phase, val done: Int, val of: Int, val sites: List<Pair<String, WifiSample>>, val line: WifiScore,
                    val scores: List<WifiScore>, val best: WifiScore?, /** الطريق الذي يُقاس الآن */ val now: WifiWay? = null, val tried: Int = 0)

    data class Outcome(val line: WifiScore, val sites: List<Pair<String, WifiSample>>, val scores: List<WifiScore>, val best: WifiScore?,
                       val verdict: WifiHunterMath.Verdict, val ms: Long, val bytes: Long,
                       /** كام طريق اتجرّب فعلاً، وأحسن طريق من النوع التاني لو اتقاس (null = ماكانش له داعي) */
                       val tried: Int = scores.size, val control: WifiScore? = null,
                       /** 2.99.57: سرعة أسرع 4 وهم شغّالين مع بعض (0 = مااتقاستش) */
                       val together: Double = 0.0)

    companion object {
        const val MAX_BYTES = 130_000_000L
        const val MAX_MS = 150_000L
        private const val OPEN_AT_ONCE = 6
        /** بيفضلوا مفتوحين بعد التصفية — الباقي بيتقفل (كل نفق عملية لوحده في الموبايل) */
        private const val HOLD = 4
        private const val SEMI = 10
        private const val FINALS = 4
        private const val ROUNDS = 3
        /** أقل عدد نجرّبه قبل ما نقول «كفاية» */
        private const val MIN_SCREEN = 12
        /** كل دول من كل البروتوكولات ومفيش واحد فتح = الشبكة بتحجب، مش بطيئة */
        private const val ALL_DEAD = 20
        private const val BATCH = 12
        /** الإثبات: 2 ميجا بايت أو 1.8 ثانية */
        private const val PROOF = 2_000_000L
        /** كام مرة ورا بعض الخط نفسه يطلع واقع قبل ما نوقف */
        private const val MAX_DIPS = 6
    }

    private val lineWay = WifiWay(WifiScore.LINE, WifiScore.LINE, "", 0, "الخط من غير نفق")
    private var line = WifiScore(lineWay)
    private var sites = emptyList<Pair<String, WifiSample>>()
    private val scores = LinkedHashMap<String, WifiScore>()
    private var same = false
    private var control: WifiScore? = null
    private var capBytes = maxBytes
    private var capMs = maxMs
    private val t0 = probe.now()

    private val ms get() = probe.now() - t0
    private fun left(share: Double) = ((capBytes - probe.used) * share).toLong().coerceAtLeast(40_000)
    private fun over(byteShare: Double, msShare: Double) = probe.used >= capBytes * byteShare || ms >= capMs * msShare || quit()
    private fun best() = scores.values.filter { it.ok }.maxWithOrNull(compareBy<WifiScore> { it.stage }.thenByDescending { it.pageMs })
    private fun step(p: Phase, done: Int, of: Int, now: WifiWay? = null) =
        onStep(Step(p, done, of, sites, line, scores.values.toList(), best(), now, scores.size))

    suspend fun run(): Outcome {
        step(Phase.LINE, 0, 1)
        probe.prepare(ways)
        sites = probe.line()
        sites.map { it.second }.filter { it.ok }.maxByOrNull { it.mbps }?.let { line = line.copy(mbps = it.mbps, respMs = it.respMs, loadMs = it.loadMs) }
        screen()
        semi()
        var best = finals(WifiHunterMath.keep(scores.values.filter { it.stage == 2 }, if (same) FINALS / 2 else FINALS, 1, slack = 1.6, always = known).map { it.way })
        if (deep != null) best = more(deep, best)
        val all = together()
        step(Phase.DONE, 1, 1)
        return Outcome(line, sites, scores.values.toList(), best, WifiHunterMath.verdict(best, line, maxOf(line.mbps, sites.maxOfOrNull { it.second.mbps } ?: 0.0, line.runs.maxOrNull() ?: 0.0)), ms, probe.used,
            scores.size, control, all)
    }

    /** المعروف الأول، وبعدين واحد من كل بروتوكول بالدور: أول إجابة مفيدة بتيجي بدري */
    private fun order(): List<WifiWay> {
        val (a, b) = ways.partition { it.id in known }
        // كل بروتوكول بيبدأ من اسم مختلف: لو الخنق بالاسم، كل الأسامي بتتشاف في أول تلت التصفية
        val fams = b.groupBy { it.family }.values.toList().mapIndexed { i, l -> (l.size * i / 3 % l.size).let { l.drop(it) + l.take(it) } }
        return a + (0 until (fams.maxOfOrNull { it.size } ?: 0)).flatMap { i -> fams.mapNotNull { it.getOrNull(i) } }
    }

    private suspend fun screen() = coroutineScope {
        val list = order()
        val ready = Channel<Pair<WifiWay, Double?>>(Channel.UNLIMITED)
        val slots = Semaphore(OPEN_AT_ONCE)
        val opener = launch {
            for (w in list) { slots.acquire(); launch { ready.send(w to if (w.solo) null else probe.open(w)) } }
        }
        var done = 0
        var soloFails = 0
        while (done < list.size) {
            val (w, early) = ready.receive()
            // اللي بيستنى دوره بيوقّف الكل لحد ما يفتح: فشل مرتين؟ إخواته مش هيتجرّبوا
            val up = if (w.solo) soloFails < 2 && probe.open(w) != null else early != null
            if (w.solo) soloFails = if (up) -99 else soloFails + 1
            done++
            scores[w.id] = if (!up) WifiScore(w) else {
                step(Phase.SCREEN, done, list.size, w)
                val s = probe.down(w, minOf(sample(0.45, 100_000, 700_000), left(0.05)), 700, 1)
                WifiScore(w, 1, s.mbps, s.respMs)
            }
            val hold = WifiHunterMath.keep(scores.values.toList(), HOLD, 1).map { it.way.id }.toSet()
            scores.values.filter { it.way.id !in hold || it.way.solo }.forEach { probe.close(it.way) }
            slots.release()
            step(Phase.SCREEN, done, list.size)
            if (done >= ALL_DEAD && scores.values.none { it.ok }) break
            // الخط نفسه هو البطيء: كلمة أخيرة على كام طريق وخلاص، بدل دقيقتين من غير فايدة
            if (WifiHunterMath.sameAsLine(scores.values.toList(), line.mbps, maxOf(24, list.size * 7 / 10)) || over(0.4, 0.42) || done >= MIN_SCREEN && scores.values.count { WifiHunterMath.enough(it.mbps, line.mbps) } >= 3) break
        }
        same = WifiHunterMath.sameAsLine(scores.values.toList(), line.mbps)
        opener.cancel()   // واللي كان بيفتحهم معاه
    }

    private fun sample(sec: Double, min: Long, max: Long) =
        WifiHunterMath.sampleBytes(maxOf(line.mbps, scores.values.maxOfOrNull { it.mbps } ?: 0.0, 1.0), sec, min, max)

    /** بيفتح الطرق اللي جاية وإحنا بنقيس اللي قبلها. [body] بترجّع false ← كفاية */
    private suspend fun each(list: List<WifiWay>, body: suspend (Int, WifiWay, Boolean) -> Boolean) = coroutineScope {
        val gate = Semaphore(OPEN_AT_ONCE)
        val opened = list.map { w -> if (w.solo) null else async { gate.withPermit { probe.open(w) != null } } }
        for ((i, w) in list.withIndex()) {
            val go = body(i, w, opened[i]?.await() ?: (probe.open(w) != null))
            if (w.solo) probe.close(w)
            if (!go) break
        }
        opened.forEach { it?.cancel() }
    }

    /**
     * نصف النهائي على دفعات. أول دفعة = الأوائل في التصفية؛ ولو كلهم طلعوا أبطأ من الخط بكتير (المشغّل بيسيب أول شوية يعدّوا
     * بسرعة وبعدين يخنق، فالتصفية اتخدعت) ناخد دفعة تانية من مواقع لسه ماظهرش إنها بطيئة.
     */
    private suspend fun semi() {
        val first = WifiHunterMath.keep(scores.values.toList(), if (same) SEMI / 2 else SEMI, if (same) 1 else 2, always = known)
        var list = first.map { it.way } + (if (same) emptyList() else cross(first).filter { it.id !in scores })
        while (list.isNotEmpty()) {
            var done = 0
            probe.prepare(list)
            each(list) { i, w, up ->
                step(Phase.SEMI, i, list.size, w)
                val s0 = if (!up) WifiSample(0.0) else probe.down(w, minOf(sample(0.8, 600_000, 2_000_000), left(0.12)), 1400, 3)
                // 2.99.91 (#171): قريب من الحد؟ قياس أطول. القياس ده بيتحسب «مقبول»، والشبكة اللي بتسيب أول ~150 كيلو سريعين وبعدين
                // تخنق لـ 0.6 كانت بتطلع فيه 1.01، فطريق بطيء كان بيتقبل
                val s = if (s0.mbps < WifiHunterMath.GOOD || s0.mbps >= WifiHunterMath.GOOD * 1.25) s0
                    else probe.down(w, PROOF, 4000, 3).takeIf { it.ok } ?: s0
                // ماشتغلش في المرحلة دي؟ القياس الأولاني مايكفيش يكسب بيه
                scores[w.id] = WifiScore(w, 2, s.mbps, s.respMs)
                val top = WifiHunterMath.keep(scores.values.filter { it.stage == 2 }, FINALS, 1).map { it.way.id }.toSet()
                scores.values.filter { it.stage == 2 && it.way.id !in top }.forEach { probe.close(it.way) }
                step(Phase.SEMI, i + 1, list.size)
                done++
                !over(0.65, 0.65)
            }
            val seen = scores.values.filter { it.stage == 2 }
            val top = seen.maxOfOrNull { it.mbps } ?: 0.0
            if (done < list.size || top >= line.mbps * (if (same) 0.85 else 0.7)) return
            same = false
            val slow = seen.map { it.way.site }.toSet()
            val rest = scores.values.filter { it.stage == 1 && it.ok }.sortedBy { it.pageMs }
            list = (rest.filter { it.way.site !in slow }.distinctBy { it.way.site } + rest).distinct().take(SEMI).map { it.way }
        }
    }

    private suspend fun finals(contenders: List<WifiWay>): WifiScore? {
        var run = contenders
        if (run.isEmpty()) return null
        val got = HashMap<String, MutableList<WifiSample>>()
        val rounds = if (same) ROUNDS - 1 else ROUNDS
        for (r in 0 until rounds) {
            val turn = (listOf(lineWay) + run).let { if (r % 2 == 1) it.reversed() else it }
            each(turn) { i, w, up ->
                step(Phase.FINAL, r * turn.size + i, rounds * turn.size, w)
                val s = if (!up) WifiSample(0.0) else probe.down(w, minOf(sample(1.4, 900_000, 3_500_000), left(0.2)), 2200, 4, ping = true)
                got.getOrPut(w.id) { mutableListOf() } += s
                true
            }
            for (w in listOf(lineWay) + run) {
                val l = got[w.id] ?: continue
                fun mid(f: (WifiSample) -> Double) = WifiHunterMath.median(l.map(f).filter { it > 0 })
                val s = WifiScore(w, 3, WifiHunterMath.median(l.map { it.mbps }), mid { it.respMs }, mid { it.loadMs }, runs = l.map { it.mbps })
                if (w === lineWay) line = s else scores[w.id] = s
            }
            val now = run.mapNotNull { scores[it.id] }.sortedBy { it.pageMs }
            val top = now.first()
            if (r > 0 && (now.size == 1 || WifiHunterMath.clear(top, now[1])) || over(0.92, 0.9)) break
            // اللي وقع بعيد عن الأول مايكمّلش: وقته وبياناته للمنافسة الحقيقية
            run = now.filter { it.ok && it.pageMs <= top.pageMs * (if (r == 0) 1.5 else 1.25) }.map { it.way }
            if (run.isEmpty()) break
        }
        val fin = scores.values.filter { it.stage == 3 && it.ok }.sortedBy { it.pageMs }
        var win = fin.firstOrNull() ?: return null
        // تعادل؟ خلّيك على اللي كان شغّال قبل كده
        fin.firstOrNull { it.way.id in known && it.pageMs <= win.pageMs * 1.06 }?.let { win = it }
        val ub = sample(0.5, 100_000, 1_500_000)
        win = win.copy(upMbps = probe.up(win.way, ub, 1500))
        line = line.copy(upMbps = probe.up(lineWay, ub, 1500))
        scores[win.way.id] = win
        return win
    }

    /**
     * 2.99.57: الأربعة اللي هيتوصّل بيهم، بينزّلوا في نفس اللحظة. جمع سرعاتهم كل واحد لوحده رقم مضلّل: لو الخط نفسه هو الحد
     * بيتقسم عليهم، ولو المشغّل بيبطّئ كل طريق لوحده بتتجمع فعلاً — القياس هو اللي بيقول.
     */
    private suspend fun together(): Double {
        val t = scores.values.toList().let { if (deep?.byAddr == true) WifiHunterMath.crew(it) else WifiHunterMath.team(it) }.map { it.way }
        val room = (maxOf(capBytes, maxBytes) - probe.used) * 9 / 10
        if (deep == null || t.size < 2 || room < 1_500_000L * t.size) return 0.0
        step(Phase.TEAM, 0, 1)
        probe.prepare(t)
        val sum = coroutineScope {
            val up = t.map { w -> async { w to probe.open(w) } }.map { it.await() }.filter { it.second != null }.map { it.first }
            if (up.size < 2) 0.0 else up.map { w -> async { probe.down(w, minOf(4_000_000L, room / up.size), 2500, 2).mbps } }.sumOf { it.await() }
        }
        t.forEach { probe.close(it) }
        return sum
    }

    // ---------- 2.99.56: الاحتياطي ----------

    private fun accepted() = scores.values.filter { it.accepted }
    /** كام واحد جديد لحد دلوقتي (بـ [Deep.byAddr] = عناوين مختلفة ماكانتش محفوظة) */
    private fun fresh(d: Deep) = scores.values.filter { it.accepted }.map { d.unit(it.way) }.filter { it !in d.had }.distinct().size

    /** سرعة كل نوع Cloudflare لحد دلوقتي قدّام أسرعهم (0.4..1): العنوان الجديد يتجرّب بالنوع الأسرع هنا الأول */
    private fun typeSpeed(): (WifiWay) -> Double {
        val m = scores.values.filter { it.ok && it.way.family == WifiHunterPlan.CF }.groupBy { WifiHunterPlan.kindOf(it.way) }.mapValues { (_, l) -> WifiHunterMath.median(l.map { it.mbps }) }
        val top = m.values.maxOrNull() ?: return { 1.0 }
        return { w -> (m[WifiHunterPlan.kindOf(w)] ?: top).let { it / top }.coerceIn(0.4, 1.0) }
    }

    /**
     * بيوصل للحد فعلاً؟ عيّنة صغيرة بترفض البطيء بأقل بيانات، وبعدها تنزيل كفاية عشان يعدّي «أول شوية سريعين» اللي بعض الشبكات
     * بتسيبهم قبل الخنق. قريب من الحد؟ قياس تاني والحكم على المتوسط.
     */
    private suspend fun prove(w: WifiWay): WifiSample {
        val good = WifiHunterMath.GOOD
        val a = probe.down(w, 300_000, 800, 1)
        if (a.mbps < good / 2) return a
        val b = probe.down(w, PROOF, 1800, 3)
        if (b.mbps < good * 0.75 || b.mbps > good * 1.25) return b
        return b.copy(mbps = (b.mbps + probe.down(w, PROOF, 1800, 3).mbps) / 2)
    }

    private suspend fun more(d: Deep, first: WifiScore?): WifiScore? {
        val brain = WifiHunterBrain(d.pool + ways.filter { it.id !in scores })
        for (s in scores.values) when {
            s.accepted -> brain.learn(s.way, true)
            s.stage >= 2 || !s.ok -> brain.learn(s.way, false)
            // عيّنة صغيرة: بتلمّح بس، واللي في النص مابيتحسبش
            s.mbps < WifiHunterMath.GOOD / 2 -> brain.learn(s.way, false, 0.5)
            s.mbps >= WifiHunterMath.GOOD * 1.5 -> brain.learn(s.way, true, 0.4)
        }
        // عيّنة صغيرة عدّت الحد ومادخلتش نصف النهائي: فرصتها عالية، فتستاهل الإثبات
        for (s in scores.values) if (s.stage == 1 && s.mbps >= WifiHunterMath.GOOD) brain.putBack(s.way)
        for ((w, ok) in d.hints) if (w.id !in scores) { brain.learn(w, ok, 0.3); brain.putBack(w) }
        capBytes = d.maxBytes; capMs = d.maxMs
        // اللي نقارن بيه لو طريق فرصته عالية وقع: الفايز نفسه، وإلا الخط المباشر
        val ref = accepted().filter { !it.way.solo }.minByOrNull { it.pageMs }?.way ?: lineWay.takeIf { line.mbps >= WifiHunterMath.GOOD * 1.3 }
        suspend fun lineIsUp(): Boolean = ref == null || probe.open(ref) != null && probe.down(ref, 700_000, 1100, 3).mbps >= WifiHunterMath.GOOD
        val again = HashSet<String>()
        var tries = 0; var dips = 0; var okAt = Long.MIN_VALUE / 2; var go = true
        val lost = HashMap<String, Int>(); var dry = false
        while (go) {
            if (over(0.88, 0.9) || fresh(d) >= d.goal || accepted().isEmpty() && tries >= d.patience) break
            // نفس العنوان مايتقاسش تاني: لو نجح خلاص، ولو وقع بنوعين يبقى العيب فيه هو
            fun pick() = if (!d.byAddr) brain.next(BATCH, accepted().map { it.way }) else
                brain.next(BATCH, accepted().map { it.way }, d::unit, d.had + accepted().map { d.unit(it.way) } + lost.filterValues { it >= 2 }.keys, typeSpeed())
            var batch = pick()
            if (batch.size < BATCH / 2 && !dry) {
                step(Phase.SWEEP, fresh(d), d.goal)
                val new = d.refill(d.goal - fresh(d)).filter { it.id !in scores }
                dry = new.isEmpty(); batch.forEach(brain::putBack); brain.add(new); batch = pick()
            }
            if (batch.isEmpty()) break
            probe.prepare(batch)
            each(batch) { _, w, up ->
                step(Phase.MORE, fresh(d), d.goal, w)
                val s = if (up) prove(w) else WifiSample(0.0)
                if (quit()) { go = false; return@each false }   // اتقطع في النص: مش حكم على الطريق
                val pass = s.mbps >= WifiHunterMath.GOOD
                // كان متوقع يعدّي ووقع: يمكن الخط نفسه هو اللي وقع في اللحظة دي
                if (!pass && brain.chance(w) >= 0.4 && probe.now() - okAt > 4000) {
                    if (!lineIsUp()) {
                        if (again.add(w.id)) brain.putBack(w)
                        go = ++dips < MAX_DIPS
                        return@each go
                    }
                    okAt = probe.now(); dips = 0
                }
                if (pass) { okAt = probe.now(); dips = 0 }
                tries++
                scores[w.id] = WifiScore(w, 2, s.mbps, s.respMs)
                brain.learn(w, pass)
                if (!pass) lost.merge(d.unit(w), 1, Int::plus)
                probe.close(w)
                step(Phase.MORE, fresh(d), d.goal)
                !over(0.88, 0.9) && fresh(d) < d.goal && (accepted().isNotEmpty() || tries < d.patience)
            }
            probe.retire(batch)
        }
        if (accepted().isEmpty() && !quit()) for (w in d.control) {
            step(Phase.MORE, 0, d.goal, w)
            probe.prepare(listOf(w))
            val s = if (probe.open(w) != null) prove(w) else WifiSample(0.0)
            if (control.let { it == null || it.mbps < s.mbps }) control = WifiScore(w, 2, s.mbps, s.respMs)
            probe.close(w)
            if (s.mbps >= WifiHunterMath.GOOD) break
        }
        // حد من الجداد أسرع من الفايز؟ النهائي بيتعاد بينهم (العيّنة لوحدها مابتحكمش)
        val new = scores.values.filter { it.stage == 2 && it.ok && it.way.id != first?.way?.id && it.pageMs < (first?.pageMs ?: Double.POSITIVE_INFINITY) * 0.9 }
            .sortedBy { it.pageMs }.take(FINALS - 1).map { it.way }
        if (new.isEmpty() || quit()) return first ?: scores.values.filter { it.stage == 2 && it.ok }.minByOrNull { it.pageMs }
        probe.prepare(new)
        return finals(listOfNotNull(first?.way) + new) ?: first
    }
}
