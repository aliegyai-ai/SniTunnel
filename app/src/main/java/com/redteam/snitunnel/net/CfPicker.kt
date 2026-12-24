package com.redteam.snitunnel.net

import java.util.Random
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** بيختار العنوان الجاي وبيسمع نتيجته: [CfPicker] (يفتح ولا لأ)، و[NumberHunt] (سرعته كام) */
interface AddrPicker {
    fun next(need: Int = Int.MAX_VALUE): CfPicker.Addr?
    fun report(a: CfPicker.Addr, end: CfPicker.End)
}

/**
 * 2.99.52 — مين العنوان الجاي في «البحث العميق عن عناوين Cloudflare» ([CfDeep])؟ حسابات صافية من غير شبكة ولا Android.
 *
 * الترتيب: عناوين معروفة نجحت هنا واقتراحات اللي بينادي ← وبعدين كل مرة بنسحب عيّنة (Thompson) من فرصة كل اختيار وناخد الأعلى:
 *  - **نحفر** جوه بلوك (/24 أو /20 أو /16) فيه عنوان نجح. فرصته بتتعلّم من الشبكة نفسها ([near]): لو الجيران مابينجحوش هنا
 *    (الشبكة قافلة عناوين متفرقة)، بنبطّل نحفر بعد كام محاولة.
 *  - **منفذ بديل** على عنوان منفذه الأساسي ميت.
 *  - **نستكشف**: نطاق ← /16 ← /20 ← /24، كل فرع بفرصة على قد درجته وحجمه، فالبلوك اللي وقع كتير بيتساب.
 *
 * كل عنوان ليه مرحلتين: بيفتح TCP؟ وبعد ما فتح بيكمّل لحد الخادم؟ — بلوك كله بيفتح ومابيكمّلش مايخدعناش.
 */
class CfPicker(private val ranges: List<Block>, private val rnd: Random = Random(), tls: Boolean = true) : AddrPicker {
    /** المنفذ الأساسي، والبديلة لما يبقى ميت: Cloudflare بيسمع TLS على مجموعة ومن غيره على مجموعة تانية */
    val main = if (tls) 443 else 80
    val alt = if (tls) TLS_ALT else PLAIN_ALT
    /** كتلة عناوين: أول عنوان وعدد البتات */
    data class Block(val base: Long, val bits: Int) {
        val size get() = 1L shl (32 - bits)
        operator fun contains(ip: Long) = ip >= base && ip < base + size
        fun kids(b: Int): List<Block> = if (b <= bits) listOf(this) else List(1 shl (b - bits)) { Block(base + (it.toLong() shl (32 - b)), b) }
    }

    data class Addr(val ip: Long, val port: Int) {
        override fun toString() = "${str(ip)}:$port"
    }

    /** إزاي خلص العنوان: DEAD مفيش TCP · CUT فتح وما كمّلش · EDGE وصلنا لـ Cloudflare والمشكلة بعدها (52x) · GOOD */
    enum class End { DEAD, CUT, EDGE, GOOD }

    class St { var tcp = 0.0; var dead = 0.0; var good = 0.0; var cut = 0.0; var wait = 0; val bad get() = dead + cut }

    private val stats = HashMap<Block, St>()
    private val tried = HashSet<Addr>()
    private val first = ArrayDeque<Addr>()
    /** اللي مستنيين نتيجته ← اختارناه ليه (مستوى الحفر، أو 0) */
    private val open = HashMap<Addr, Int>()
    private val rest = HashSet<Long>()
    /** الحفر حوالين ناجح في كل مستوى: نجح كام ووقع كام */
    private val ended = HashMap<Addr, End>()
    /** نجح كام في كل /24 في التشغيلة دي */
    private val found = HashMap<Long, Int>()
    private val near = DIG.keys.associateWith { St() }
    private val ports = alt.associateWith { St() }
    private val dead = ArrayDeque<Long>()
    /** كام عنوان ورا بعض مافتحش على المنفذ الأساسي في التشغيلة دي */
    private var cold = 0

    /** عناوين موقوفة (اتقفلت من قريب) */
    fun rest(ips: Collection<Long>) { rest += ips }

    /** عناوين تتجرّب الأول (بالترتيب) */
    fun first(t: Collection<Addr>) { t.forEach { if ((it.port == main || it.port in alt) && it.ip !in rest && it !in tried && it !in first) first += it } }

    /** نتايج قديمة من نفس الشبكة لبلوك /24 (بعد ما وزنها قلّ مع الوقت) */
    fun learn(net24: Long, tcp: Double, dead: Double, good: Double, cut: Double) =
        path(net24).forEach { b -> st(b).let { it.tcp += tcp; it.dead += dead; it.good += good; it.cut += cut } }

    private fun st(b: Block) = stats.getOrPut(b) { St() }

    private fun path(ip: Long): List<Block> {
        val r = ranges.firstOrNull { ip in it } ?: return listOf(ROOT)
        return listOf(ROOT, r) + LEVELS.filter { it > r.bits }.map { b -> Block(ip and (0xFFFFFFFFL shl (32 - b)), b) }
    }

    /** [need] = كام عنوان لسه ناقص: الحفر مابيسبقش اللي محتاجينه (كل نجاح زيادة حوالي 4 كيلو ضايعة) */
    override fun next(need: Int): Addr? {
        while (first.isNotEmpty()) first.removeFirst().let { if (tried.add(it)) return start(it, 0) }
        repeat(40) {
            val root = st(ROOT)
            var best = beta(.5 + root.good, 2 + root.bad); var dig: Block? = null; var port = 0
            // نحفر حوالين ناجح: أول نجاح هو اللي جابنا، فمابيتحسبش دليل. وحوالي عنوانين من نفس الـ /24 كفاية (باللي لسه في الجو): لو البلوك اتقفل مايروحوش كلهم
            if (open.values.count { it != 0 } < need) for ((b, s) in stats) {
                if (s.good < .5 || b.bits !in DIG || s.tcp + s.dead + s.wait >= b.size / 2) continue
                if (full(b)) continue
                val q = luck(b.bits)
                val v = beta(4 * q + (s.good - 1).coerceAtLeast(0.0), 4 * (1 - q) + s.bad + s.wait * .5)
                if (v > best) { best = v; dig = b }
            }
            // المنفذ الأساسي ميت في كل حتة ← نص المحاولات للبديلة بالدور، لحد ما واحد فيهم يفتح ويبان
            if (cold >= COLD && ports.values.none { it.tcp > 0 }) {
                if (dead.isNotEmpty() && rnd.nextBoolean()) { port = ports.minBy { (_, s) -> s.dead + s.wait + rnd.nextDouble() }.key; dig = null }
            } else if (dead.size >= 5) {
                val all = ports.values; val m = (.1 + all.sumOf { it.good }) / (4 + all.sumOf { it.good + it.bad + it.wait })
                for ((p, s) in ports) { val v = beta(2 * m + s.good, 2 * (1 - m) + s.bad + s.wait); if (v > best) { best = v; dig = null; port = p } }
            }
            val a = if (port != 0) Addr(dead.removeLast(), port) else Addr(descend(dig), main)
            if (a.ip !in rest && tried.add(a)) return start(a, dig?.bits ?: 0)
        }
        return null
    }

    /** فرصة جار الناجح في المستوى ده، من اللي شفناه لحد دلوقتي */
    private fun luck(bits: Int): Double { val n = near.getValue(bits); return (DIG.getValue(bits) * 2 + n.good) / (2 + n.good + n.bad) }

    /**
     * الـ /24 ده جابلنا كفايته (اتنين، باللي متوقع من اللي لسه في الجو)؟ — من أول لحظة وبفرصته هو: بلوك جاي من الذاكرة وكله ناجح
     * كان بياخد كل المحاولات قبل ما أول رد يوصل، فالاحتياطي كله بيبقى منه وبيقع معاه لو اتقفل
     */
    private fun full(b: Block): Boolean {
        if (b.bits != 24) return false
        val s = stats[b] ?: return false; val n = open.keys.count { it.ip in b }
        val p = (4 * luck(24) + (s.good - 1).coerceAtLeast(0.0)) / (4 + (s.good - 1).coerceAtLeast(0.0) + s.bad)
        return found.getOrDefault(b.base, 0) + p * n >= 1.52
    }

    private fun start(a: Addr, why: Int): Addr {
        open[a] = why
        if (a.port == main) path(a.ip).forEach { st(it).wait++ } else ports[a.port]?.let { it.wait++ }
        return a
    }

    override fun report(a: Addr, end: End) {
        val why = open.remove(a) ?: return
        ended[a] = end
        if (end == End.GOOD) found.merge(a.ip and 0xFFFFFF00, 1, Int::plus)
        val ok = end == End.GOOD || end == End.EDGE
        fun add(s: St) { if (end == End.DEAD) s.dead++ else s.tcp++; if (ok) s.good++ else if (end == End.CUT) s.cut++ }
        near[why]?.let(::add)
        if (a.port == main) {
            path(a.ip).forEach { st(it).let { s -> s.wait--; add(s) } }
            if (end == End.DEAD) cold++ else cold = 0
            if (end == End.DEAD) { dead += a.ip; if (dead.size > 64) dead.removeFirst() }
        } else ports[a.port]?.let { it.wait--; add(it) }
    }

    /** عنوان من جوه [from] (null = كل النطاقات): كل فرع باحتمال على قد فرصته × جذر حجمه */
    private fun descend(from: Block?): Long {
        var kids = if (from == null) ranges else listOf(from)
        val r = st(ROOT)
        var m1 = (1 + r.tcp) / (2 + r.tcp + r.dead); var m2 = (3 + r.good) / (4 + r.good + r.cut)
        while (true) {
            val w = kids.map { b ->
                val s = stats[b] ?: NONE
                val x = (3 * m1 + s.tcp) / (3 + s.tcp + s.dead + s.wait * .5); val y = (3 * m2 + s.good) / (3 + s.good + s.cut)
                Triple(x * y * sqrt(b.size.toDouble()) * if (full(b)) .02 else 1.0, x, y)
            }
            var t = rnd.nextDouble() * w.sumOf { it.first }
            var i = 0
            while (i < w.size - 1 && t >= w[i].first) { t -= w[i].first; i++ }
            val b = kids[i]; m1 = w[i].second; m2 = w[i].third
            val lv = LEVELS.firstOrNull { it > b.bits } ?: return b.base + (if (b.size > 2) 1 + rnd.nextInt((b.size - 2).toInt()) else 0)
            kids = b.kids(lv)
        }
    }

    /** نتيجة العنوان في التشغيلة دي — null = ماخلصش أو مااتجرّبش */
    fun end(ip: String, port: Int): End? = AddressPool.v4(ip)?.let { ended[Addr(it, port)] }

    /** نتايج التشغيلة دي وقديمها لكل /24 — للحفظ */
    fun nets(): Map<Long, St> = stats.filterKeys { it.bits >= 24 }.mapKeys { it.key.base }

    private fun beta(a: Double, b: Double): Double { val x = gamma(a); val y = gamma(b); return if (x + y <= 0) 0.0 else x / (x + y) }

    /** Marsaglia–Tsang */
    private fun gamma(a: Double): Double {
        if (a < 1) return gamma(a + 1) * rnd.nextDouble().coerceAtLeast(1e-300).pow(1 / a.coerceAtLeast(1e-3))
        val d = a - 1.0 / 3; val c = 1 / sqrt(9 * d)
        while (true) {
            val x = rnd.nextGaussian(); val v = (1 + c * x).pow(3)
            if (v > 0 && ln(rnd.nextDouble().coerceAtLeast(1e-300)) < .5 * x * x + d - d * v + d * ln(v)) return d * v
        }
    }

    companion object {
        private val TLS_ALT = listOf(8443, 2053, 2083, 2087, 2096)
        private val PLAIN_ALT = listOf(8080, 8880, 2052, 2082, 2086, 2095)
        private val ROOT = Block(0, 0)
        private const val COLD = 60
        private val LEVELS = listOf(16, 20, 24)
        private val NONE = St()
        /** فرصة جار الناجح قبل ما نعرف الشبكة: في نفس الـ /24، والـ /20، والـ /16 */
        private val DIG = mapOf(24 to .5, 20 to .25, 16 to .12)
        fun str(ip: Long) = "${ip shr 24 and 255}.${ip shr 16 and 255}.${ip shr 8 and 255}.${ip and 255}"
    }
}
