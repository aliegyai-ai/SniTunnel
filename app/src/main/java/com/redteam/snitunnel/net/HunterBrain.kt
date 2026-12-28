package com.redteam.snitunnel.net

import java.util.Calendar
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 2.99.31 «عقل مستكشف المسارات» — حساب صافي (Kotlin بس، من غير Android) عشان يتختبر في CI بمحاكي شبكة محجوبة.
 * التصميم كامل في docs/hunter-brain.md. الفكرة باختصار:
 *
 * 1. **سلسلة المراحل (Cascade):** كل محاولة بتعدّي مراحل: الوصول (TCP) ← الاسم (TLS/SNI) ← النفق ← الثبات (90 ثانية).
 *    كل مرحلة ليها نموذج احتمال لوحدها، لأن كل مرحلة بيحجبها جهاز مختلف عند المشغّل (حجب عناوين، فلتر أسماء، فحص بروتوكول،
 *    قطع الاتصالات الطويلة). المحاولة اللي وقعت في الوصول **مابتعلّمش** حاجة عن الاسم (البيانات ناقصة مش سلبية) —
 *    القديم (HuntOdds) كان بيدّي التقنية صفر لما المنفذ مايردّش.
 * 2. **انحدار Probit بايزي على الإنترنت (ADF — زي AdPredictor بتاع Bing، Graepel وآخرون 2010):** كل خاصية (المنفذ، نطاق /24
 *    و/16، التقنية، الاسم، النوع، المصدر، الساعة، وتقاطعاتها) ليها وزن بتوزيع طبيعي (متوسط + شك). نفس الخاصية بتتسجّل
 *    3 مرات: عامة، لنوع الشبكة (داتا/واي فاي)، وللشبكة نفسها — ده «تجميع جزئي» هرمي (اللي اتعلّم على الواي فاي بيفيد
 *    الداتا من غير ما يغطّي على الفرق بينهم).
 * 3. **عيّنة Thompson لكل اختيار (Batch Thompson، Kandasamy وآخرون 2018):** كل تركيبة في الدفعة بتتختار بعيّنة جديدة من
 *    الأوزان — فالدفعة بتتنوّع لوحدها من غير قواعد يدوية.
 * 4. **مؤشّر صندوق باندورا (Weitzman 1979):** الترتيب بـ «قيمة الطريق − التكلفة المتوقعة ÷ احتمال النجاح». التكلفة بالكيلوبايت
 *    والثواني (الداتا: البايت أغلى؛ الواي فاي: الوقت أغلى)، والقيمة أعلى لنوع طريق جديد مش شغّال هنا. ولما أحسن مؤشّر يبقى
 *    سالب، الجولة **بتقف** (مش بتحرق داتا على تركيبات العقل متأكد إنها مقفولة).
 * 5. **كاشف التغيّر (Page–Hinkley على نسبة النجاح):** لو نسبة النجاح على الشبكة اتغيّرت فجأة وباستمرار (المشغّل غيّر سياسة الحجب)
 *    العقل بينسى معلومات الشبكة دي بسرعة بدل ما يفضل متمسّك بالقديم. والنسيان العادي تدريجي (نصف عمر بالأيام).
 */
class HunterBrain(private val clock: () -> Long = System::currentTimeMillis) {

    enum class Stage { REACH, TLS, TUNNEL, HOLD }

    /**
     * تركيبة من وجهة نظر العقل. [group] = نوع الطريق لقيمة «الجديد» (cf / direct / udp / goose)،
     * [family] = النوع الدقيق للخصائص (cf-tls / cf-ws / cf-h3 / hy / awg / reality / ssh / goose).
     */
    data class Arm(
        val id: String,
        val group: String,
        val family: String,
        val host: String = "",
        val port: Int = 0,
        val trick: String = "none",
        val name: String = "",
        val source: String = "",
        val ring: String = "",
        val stages: List<Stage>
    )

    /** سياق الاختيار: الشبكة، الأنواع الشغّالة عليها دلوقتي، وهل هي داتا (البايت أغلى) */
    data class Ctx(val net: String, val liveGroups: Set<String> = emptySet(), val cellular: Boolean = net.startsWith("cell"))

    data class Scored(val arm: Arm, val pWin: Double, val cost: Double, val index: Double)

    private class Entry(var mu: Double, var v: Double, var t: Long, var epoch: Int)

    private class Net(var epoch: Int = 0, var shiftAt: Long = 0L, var obs: Int = 0,
                      var n: Int = 0, var mean: Double = 0.0,
                      var up: Double = 0.0, var upMin: Double = 0.0, var down: Double = 0.0, var downMax: Double = 0.0)

    private val w = Array(Stage.values().size) { HashMap<String, Entry>() }
    private val nets = HashMap<String, Net>()
    /** التكلفة المتعلّمة لكل نوع ومرحلة: [kb, sec] (متوسط متحرك) */
    private val costs = HashMap<String, DoubleArray>()
    var total = 0
        private set

    // ---------------- الخصائص ----------------

    private fun hourBucket(now: Long): Int = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) / 4

    /**
     * الخصائص (المفتاح، شك البداية) **لكل مرحلة**: كل جهاز حجب بيبص على حاجات معيّنة — الوصول على العنوان والمنفذ،
     * الاسم على التقنية والمنفذ (والعنوان)، النفق على النوع والاسم، والثبات على النوع والاسم بس. ده بيقلّل الشك (والتشويش
     * في العيّنة) في المراحل اللي العنوان مالوش دخل فيها. المفاتيح الخاصة بالشبكة بتبدأ بـ "N|" عشان كاشف التغيّر.
     */
    private class F(val key: String, val v0: Double, val m0: Double = 0.0)

    private fun features(arm: Arm, net: String, now: Long, stage: Stage): List<F> {
        val out = ArrayList<F>(32)
        val type = if (net.startsWith("cell")) "cell" else "wifi"
        val h = arm.host.trim().lowercase()
        val v4 = v4(h)
        val h24 = when { v4 != null -> "${v4[0]}.${v4[1]}.${v4[2]}"; h.isNotEmpty() -> h; else -> "" }
        val h16 = if (v4 != null) "${v4[0]}.${v4[1]}" else ""
        val hr = hourBucket(now)
        val port = arm.port > 0
        val name = arm.name.lowercase()
        val useHost = stage == Stage.REACH || stage == Stage.TLS
        val usePort = stage != Stage.HOLD
        val useTrick = stage != Stage.REACH
        val useSrc = stage == Stage.REACH || stage == Stage.TLS || stage == Stage.TUNNEL
        val n = "N|$net|"
        val t = "T|$type|"
        // مستويات: عام (g)، نوع الشبكة (T)، الشبكة نفسها (N) — تجميع جزئي هرمي
        fun add(k: String, v: Double, m: Double = 0.0) { out.add(F(k, v * PRIOR_SCALE, m)) }
        fun three(k: String, g: Double, tv: Double, nv: Double) { add(k, g); if (tv > 0) add(t + k, tv); add(n + k, nv) }
        // البداية (قبل أي تجربة): الوصول غالباً بيعدّي، والنفق بعد ما الاسم عدّى غالباً بيشتغل، والنفق من غير فحص قبله (UDP/مباشر)
        // احتماله أقل — عشان التركيبات أم 4 مراحل ماتتظلمش قدام أم مرحلتين
        add("b", 0.6, PRIOR_MEAN[stage.ordinal]); add(t + "b", 0.3); add(n + "b", 0.4)
        if (stage == Stage.TUNNEL) add("pc:${if (Stage.TLS in arm.stages) 1 else 0}", 0.3, if (Stage.TLS in arm.stages) 0.5 else -1.3)
        three("f:${arm.family}", 0.5, 0.2, 0.3)
        if (useHost && h24.isNotEmpty()) { add("h:$h24", H24_V); add(n + "h:$h24", H24_V) }
        if (useHost && h16.isNotEmpty()) { add("h16:$h16", 0.15); add(n + "h16:$h16", 0.15) }
        if (usePort && port) {
            three("p:${arm.port}", PORT_V, 0.15, PORT_V)
            add("fp:${arm.family}|${arm.port}", 0.1); add(n + "fp:${arm.family}|${arm.port}", 0.1)
            if (useHost && h24.isNotEmpty()) add(n + "hp:$h24|${arm.port}", 0.1)
        }
        if (useTrick) {
            three("t:${arm.trick}", 0.3, 0.15, 0.25)
            if (port && stage == Stage.TLS) add(n + "tp:${arm.trick}|${arm.port}", 0.1)
        }
        if (name.isNotEmpty() && stage != Stage.REACH) three("n:$name", 0.3, 0.15, 0.25)
        if (useSrc && arm.source.isNotEmpty()) { add("s:${arm.source}", 0.15); add(n + "s:${arm.source}", 0.1) }
        if (stage == Stage.REACH && arm.ring.isNotEmpty()) { add("r:${arm.ring}", 0.15); add(n + "r:${arm.ring}", 0.1) }
        add(n + "fh:${arm.family}|$hr", 0.1)
        return out
    }

    // ---------------- الأوزان + النسيان ----------------

    /** وزن الخاصية بعد النسيان (تدريجي بنصف عمر المرحلة، وصدمة لو كاشف التغيّر شاف تغيّر على الشبكة) */
    private fun get(stage: Stage, f: F, now: Long): Entry = get(stage, f.key, f.v0, f.m0, now)

    private fun get(stage: Stage, key: String, prior: Double, m0: Double, now: Long): Entry {
        val e = w[stage.ordinal][key] ?: return Entry(m0, prior, now, epochOf(key))
        var keep = 0.5.pow(max(0L, now - e.t) / HALF_LIFE[stage.ordinal])
        val ep = epochOf(key)
        if (e.epoch < ep) keep *= (1 - SHOCK)
        if (keep < 0.999999) {
            // استيفاء في المعاملات الطبيعية بين الحالي والبداية (متوسط m0، شك prior)
            val prec = keep / e.v + (1 - keep) / prior
            val mu = (keep * e.mu / e.v + (1 - keep) * m0 / prior) / prec
            return Entry(mu, 1 / prec, now, ep)
        }
        return Entry(e.mu, e.v, now, ep)
    }

    private fun epochOf(key: String): Int {
        if (!key.startsWith("N|")) return 0
        val net = key.substring(2).substringBefore('|')
        return nets[net]?.epoch ?: 0
    }

    // ---------------- التوقع والتعلّم ----------------

    /** احتمال عبور المرحلة (المتوسط، للعرض والبواقي) */
    @Synchronized
    fun predict(net: String, arm: Arm, stage: Stage): Double {
        val now = clock()
        var m = 0.0; var s2 = BETA2
        for (f in features(arm, net, now, stage)) { val e = get(stage, f, now); m += e.mu; s2 += e.v }
        return phi(m / sqrt(s2))
    }

    /**
     * تعلّم مرحلة واحدة. ok=true عدّت، false وقعت عندها. (المراحل اللي بعد الوقوع مابتتعلّمش — مجهولة)
     */
    @Synchronized
    fun learn(net: String, arm: Arm, stage: Stage, ok: Boolean) {
        val now = clock()
        val fs = features(arm, net, now, stage)
        val es = fs.map { get(stage, it, now) }
        var m = 0.0; var s2 = BETA2
        es.forEach { m += it.mu; s2 += it.v }
        val s = sqrt(s2)
        val y = if (ok) 1.0 else -1.0
        val t = y * m / s
        val vt = vFun(t)
        val wt = vt * (vt + t)
        val map = w[stage.ordinal]
        fs.forEachIndexed { i, f ->
            val k = f.key
            val e = es[i]
            e.mu += y * (e.v / s) * vt
            e.v = max(MIN_VAR, e.v * (1 - (e.v / s2) * wt))
            e.t = now
            map[k] = e
        }
        if (map.size > MAX_KEYS) trim(map)
        total++
        val nt = nets.getOrPut(net) { Net() }
        nt.obs++
        // كاشف التغيّر على مرحلتي الوصول والاسم بس (دول اللي المشغّل بيغيّرهم)
        if (stage == Stage.REACH || stage == Stage.TLS) pageHinkley(nt, if (ok) 1.0 else 0.0, now)
    }

    /** سلسلة: [passed] مرحلة عدّت بالترتيب، و[failed] = اللي بعدها وقعت */
    fun observe(net: String, arm: Arm, passed: Int, failed: Boolean) {
        arm.stages.take(passed).forEach { learn(net, arm, it, true) }
        if (failed && passed < arm.stages.size) learn(net, arm, arm.stages[passed], false)
    }

    private fun trim(map: HashMap<String, Entry>) {
        val drop = map.entries.sortedBy { it.value.t }.take(map.size - MAX_KEYS * 9 / 10).map { it.key }
        drop.forEach { map.remove(it) }
    }

    // ---------------- كاشف التغيّر ----------------

    /**
     * Page–Hinkley (Page 1954؛ زي كواشف «انجراف المفهوم» في MOA) على نسبة نجاح مرحلتي الوصول والاسم على الشبكة:
     * لو النسبة نزلت أو طلعت فجأة بشكل مستمر (المشغّل غيّر سياسة الحجب) ← صدمة نسيان على معلومات الشبكة دي.
     * (البواقي مش مناسبة هنا: النموذج بيتكيّف بسرعة فالمفاجأة بتختفي بعد كام محاولة)
     */
    private fun pageHinkley(nt: Net, x: Double, now: Long) {
        nt.n++
        nt.mean += (x - nt.mean) / nt.n
        nt.up += x - nt.mean - PH_DELTA; nt.upMin = min(nt.upMin, nt.up)
        nt.down += x - nt.mean + PH_DELTA; nt.downMax = max(nt.downMax, nt.down)
        if (nt.n >= PH_MIN && (nt.up - nt.upMin > PH_LAMBDA || nt.downMax - nt.down > PH_LAMBDA)) {
            nt.epoch++
            nt.shiftAt = now
            nt.n = 0; nt.mean = 0.0; nt.up = 0.0; nt.upMin = 0.0; nt.down = 0.0; nt.downMax = 0.0
        }
    }

    /** آخر مرة كاشف التغيّر شاف تغيّر في سياسة الحجب على الشبكة (0 = مفيش) */
    @Synchronized
    fun shiftAt(net: String): Long = nets[net]?.shiftAt ?: 0L

    @Synchronized
    fun observations(net: String): Int = nets[net]?.obs ?: 0

    // ---------------- التكلفة ----------------

    /** تكلفة فعلية اتقاست (كيلوبايت وثواني) — متوسط متحرك لكل نوع ومرحلة */
    @Synchronized
    fun cost(arm: Arm, stage: Stage, kb: Double, sec: Double) {
        val k = "${arm.family}|${stage.name}"
        val c = costs.getOrPut(k) { defaultCost(stage).copyOf() }
        c[0] += 0.2 * (kb - c[0]); c[1] += 0.2 * (sec - c[1])
    }

    private fun stageCost(arm: Arm, stage: Stage, ctx: Ctx): Double {
        val c = costs["${arm.family}|${stage.name}"] ?: defaultCost(stage)
        return if (ctx.cellular) c[0] * 1.0 + c[1] * 1.0 else c[0] * 0.1 + c[1] * 3.0
    }

    private fun value(arm: Arm, ctx: Ctx): Double {
        val base = if (ctx.cellular) 8000.0 else 4000.0
        return if (arm.group in ctx.liveGroups) base * 0.3 else base
    }

    // ---------------- الاختيار ----------------

    /**
     * ترتيب [arms]: أول [batch] بعيّنة جديدة لكل واحد (تنوّع)، والباقي بآخر عيّنة.
     * [Scored.index] > 0 = تستاهل التجربة (قيمة الطريق أكبر من تكلفته المتوقعة ÷ احتماله).
     */
    @Synchronized
    fun rank(ctx: Ctx, arms: List<Arm>, rnd: Random, batch: Int = 1): List<Scored> {
        if (arms.isEmpty()) return emptyList()
        val now = clock()
        // الخصائص والأوزان مرة واحدة لكل تركيبة
        val pre = arms.map { a ->
            val fs = a.stages.map { st -> features(a, ctx.net, now, st) }
            Pre(a, fs.map { f -> f.map { it.key } }, a.stages.mapIndexed { i, st -> fs[i].map { get(st, it, now) } })
        }
        val left = pre.toMutableList()
        val out = ArrayList<Scored>(arms.size)
        val picks = min(batch.coerceAtLeast(1), arms.size)
        repeat(picks) { i ->
            val draw = Array(Stage.values().size) { HashMap<String, Double>() }
            val last = i == picks - 1
            val scored = left.map { score(it, ctx, rnd, draw) }
            if (last) {
                out += scored.sortedByDescending { it.index }
            } else {
                val best = scored.indices.maxByOrNull { scored[it].index } ?: 0
                out += scored[best]
                left.removeAt(best)
            }
        }
        return out
    }

    private class Pre(val arm: Arm, val keys: List<List<String>>, val es: List<List<Entry>>)

    private fun score(pr: Pre, ctx: Ctx, rnd: Random, draw: Array<HashMap<String, Double>>): Scored {
        val a = pr.arm
        var pAll = 1.0
        var cost = 0.0
        a.stages.forEachIndexed { si, st ->
            var wsum = 0.0
            val d = draw[st.ordinal]
            pr.es[si].forEachIndexed { j, e ->
                wsum += d.getOrPut(pr.keys[si][j]) { e.mu + EXPLORE * sqrt(e.v) * rnd.nextGaussian() }
            }
            val p = phi(wsum / sqrt(BETA2))
            cost += pAll * stageCost(a, st, ctx)
            pAll *= p
        }
        val pw = pAll.coerceAtLeast(1e-9)
        return Scored(a, pAll, cost, value(a, ctx) - cost / pw)
    }

    // ---------------- الشرح ----------------

    /** سطر للعرض: أوضح إشارة إيجابية وأوضح سلبية اتعلّمها العقل على الشبكة دي (من غير عناوين IP) */
    @Synchronized
    fun insight(net: String): String {
        val now = clock()
        val pre = "N|$net|"
        data class Sig(val label: String, val z: Double)
        val sigs = ArrayList<Sig>()
        for (st in listOf(Stage.REACH, Stage.TLS, Stage.TUNNEL)) {
            for ((k, _) in w[st.ordinal]) {
                if (!k.startsWith(pre)) continue
                val f = k.removePrefix(pre)
                val label = labelOf(f) ?: continue
                val e = get(st, k, 0.3, 0.0, now)
                val z = e.mu / sqrt(e.v)
                if (abs(z) >= 1.5) sigs += Sig(label, z)
            }
        }
        val good = sigs.filter { it.z > 0 }.maxByOrNull { it.z }?.label
        val bad = sigs.filter { it.z < 0 }.minByOrNull { it.z }?.label?.takeIf { it != good }
        return listOfNotNull(good?.let { "يعمل هنا: $it" }, bad?.let { "مغلق هنا: $it" }).joinToString(" · ")
    }

    private fun labelOf(f: String): String? {
        val v = f.substringAfter(':')
        return when {
            f.startsWith("p:") -> "المنفذ $v"
            f.startsWith("t:") -> when (v) {
                "none" -> null; "frag" -> "تقنية Fragment"; "frag+mix" -> "Fragment مع SNI مختلط"; "fp" -> "البصمة العشوائية"
                else -> "تقنية $v"
            }
            f.startsWith("f:") -> FAMILY_LABEL[v]
            f.startsWith("n:") -> "الاسم $v"
            f.startsWith("fp:") -> FAMILY_LABEL[v.substringBefore('|')]?.let { "$it على المنفذ ${v.substringAfter('|')}" }
            else -> null
        }
    }

    // ---------------- الحفظ ----------------

    @Synchronized
    fun save(): String {
        val sb = StringBuilder("HB1\n")
        sb.append("G\t").append(total).append('\n')
        Stage.values().forEach { st ->
            w[st.ordinal].forEach { (k, e) ->
                sb.append("E\t").append(st.ordinal).append('\t').append(clean(k)).append('\t').append(e.mu).append('\t')
                    .append(e.v).append('\t').append(e.t).append('\t').append(e.epoch).append('\n')
            }
        }
        nets.forEach { (k, n) ->
            sb.append("N\t").append(clean(k)).append('\t').append(n.epoch).append('\t').append(n.shiftAt).append('\t').append(n.obs)
                .append('\t').append(n.n).append('\t').append(n.mean).append('\t').append(n.up).append('\t').append(n.upMin)
                .append('\t').append(n.down).append('\t').append(n.downMax).append('\n')
        }
        costs.forEach { (k, c) -> sb.append("C\t").append(clean(k)).append('\t').append(c[0]).append('\t').append(c[1]).append('\n') }
        return sb.toString()
    }

    @Synchronized
    fun load(text: String) {
        if (!text.startsWith("HB1")) return
        text.lineSequence().forEach { line ->
            val p = line.split('\t')
            runCatching {
                when (p[0]) {
                    "G" -> total = p[1].toInt()
                    "E" -> w[p[1].toInt()][p[2]] = Entry(p[3].toDouble(), p[4].toDouble(), p[5].toLong(), p[6].toInt())
                    "N" -> nets[p[1]] = Net(p[2].toInt(), p[3].toLong(), p[4].toInt(), p[5].toInt(), p[6].toDouble(),
                        p[7].toDouble(), p[8].toDouble(), p[9].toDouble(), p[10].toDouble())
                    "C" -> costs[p[1]] = doubleArrayOf(p[2].toDouble(), p[3].toDouble())
                }
            }
        }
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    companion object {
        /** شك الضوضاء في Probit (β²) */
        private const val BETA2 = 1.0
        private const val MIN_VAR = 1e-4
        private const val MAX_KEYS = 6000
        private const val DAY = 24 * 3600_000.0
        /** نصف عمر النسيان لكل مرحلة: الوصول والاسم بيتغيّروا أسرع من النفق والثبات */
        private val HALF_LIFE = doubleArrayOf(2 * DAY, 2 * DAY, 4 * DAY, 7 * DAY)
        /** صدمة النسيان لما كاشف التغيّر يشوف تغيّر (جزء اللي بيتنسي من معلومات الشبكة) */
        private const val SHOCK = 0.4
        /** متوسط البداية لوزن «b» لكل مرحلة (وحدات Probit): الوصول ≈ 0.7، الاسم ≈ 0.5، النفق ≈ 0.6، الثبات ≈ 0.65 */
        private val PRIOR_MEAN = doubleArrayOf(0.5, 0.0, 0.25, 0.4)
        /** تصغير شك البداية لكل الخصائص (مجموعها في المرحلة الواحدة ≈ 3 بدل 6 — العيّنة ماتبقاش رمية عملة) */
        private const val PRIOR_SCALE = 0.5
        /** تصغير عشوائية العيّنة (Chapelle و Li 2011 لقوا إن أقل من 1 أحسن في الواقع؛ 0.4 كانت الأحسن في المحاكي): استكشاف أقل تهوّراً */
        private const val EXPLORE = 0.4
        private const val H24_V = 0.3
        private const val PORT_V = 0.3
        private const val PH_DELTA = 0.1
        private const val PH_LAMBDA = 8.0
        private const val PH_MIN = 30
        private const val CUSUM_MIN = 20

        private val FAMILY_LABEL = mapOf("cf-tls" to "Cloudflare TLS", "cf-ws" to "Cloudflare بدون TLS", "cf-h3" to "XHTTP على HTTP/3",
            "hy" to "Hysteria2", "awg" to "AmneziaWG", "reality" to "Reality", "ssh" to "SSH-TLS", "goose" to "GooseRelay")

        /** التكلفة الافتراضية [كيلوبايت، ثواني] لكل مرحلة (زي تقديرات ConnectionHunter) */
        private fun defaultCost(st: Stage): DoubleArray = when (st) {
            Stage.REACH -> doubleArrayOf(0.4, 1.5)
            Stage.TLS -> doubleArrayOf(6.0, 3.5)
            Stage.TUNNEL -> doubleArrayOf(60.0, 8.0)
            Stage.HOLD -> doubleArrayOf(1500.0, 90.0)
        }

        fun v4(h: String): IntArray? {
            val p = h.split('.')
            if (p.size != 4) return null
            val out = IntArray(4)
            for (i in 0..3) { out[i] = p[i].toIntOrNull()?.takeIf { it in 0..255 } ?: return null }
            return out
        }

        /** دالة التوزيع الطبيعي التراكمية Φ */
        fun phi(x: Double): Double = 0.5 * erfc(-x / sqrt(2.0))

        private fun pdf(x: Double) = exp(-x * x / 2) / sqrt(2 * Math.PI)

        /** v(t) = φ(t)/Φ(t) بثبات عددي للقيم السالبة الكبيرة */
        private fun vFun(t: Double): Double {
            if (t < -8) return -t - 1 / t + 2 / (t * t * t)
            val c = phi(t)
            return if (c < 1e-300) -t else pdf(t) / c
        }

        /** erfc بدقة ~1e-7 (Numerical Recipes erfcc) */
        private fun erfc(x: Double): Double {
            val z = abs(x)
            val t = 1 / (1 + 0.5 * z)
            val r = t * exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806 +
                t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))))
            return if (x >= 0) r else 2 - r
        }

    }
}
