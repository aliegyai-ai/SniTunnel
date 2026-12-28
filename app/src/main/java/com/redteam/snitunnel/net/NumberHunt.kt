package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.CfPicker.Addr
import com.redteam.snitunnel.net.CfPicker.Block
import com.redteam.snitunnel.net.CfPicker.End
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.Random
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 2.99.64 «مستكشف الأرقام» (طلب علي، problems.md #127): عناوين رقمية شبه عنوان سريع، من غير أي أسماء مواقع. حسابات صافية من غير شبكة.
 *
 * **الدواير** حول [center]: نفس المجموعة (/24، حوالي 250) ← المجموعات القريبة (/20، حوالي 4,000) ← باقي Cloudflare. أول دفعة كلها من الدايرتين
 * الأولانيين، وبعدها **السرعة المقيسة** هي اللي بتوزّع المحاولات: كل مجموعة ليها فرصة من سرعة اللي اتقاس فيها، والمجموعة اللي ماعندهاش قياس
 * بتاخد فرصة اللي حواليها (/20 ثم /16 ثم الكل). فالمجموعة السريعة بتاخد محاولات أكتر، والبطيئة بتتساب.
 *
 * العنوان بيعدّي مرحلتين: بيوصل للخادم؟ ([report]، حوالي 5 كيلو) وبعدين سرعته كام؟ ([speed]). اللي وصل ومستني قياس بيتحسب «معلّق»، ومابنفتحش من
 * نفس المجموعة كتير قبل ما أول واحد فيها يتقاس.
 */
class NumberHunt(private val ranges: List<Block>, private val port: Int = 443, private val rnd: Random = Random()) : AddrPicker {

    enum class Ring { SAME, NEAR, FAR }

    /** مجموعة /24 */
    class Group {
        /** اتفحص كام، ووصل للخادم كام، واتقاس كام، ومجموع سرعاتهم */
        var tried = 0; var reached = 0; var n = 0; var sum = 0.0; var fast = 0
        var best = 0.0; var bestIp = 0L; var at = 0L
        internal val bits = LongArray(4)
        internal fun has(ip: Long) = (ip and 255).toInt().let { bits[it shr 6] ushr (it and 63) and 1L == 1L }
        internal fun mark(ip: Long, on: Boolean) { val i = (ip and 255).toInt(); bits[i shr 6] = if (on) bits[i shr 6] or (1L shl (i and 63)) else bits[i shr 6] and (1L shl (i and 63)).inv() }
        internal val left get() = 254 - bits.sumOf { java.lang.Long.bitCount(it) }
    }

    /** سطر للشاشة */
    data class Row(val net: String, val ring: Ring, val tried: Int, val reached: Int, val measured: Int, val fast: Int, val best: Double, val bestIp: String)
    data class Circle(val ring: Ring, val tried: Int, val of: Int, val fast: Int, val best: Double)

    private val groups = HashMap<Long, Group>()
    private val speeds = HashMap<Long, Double>()
    private val today = HashSet<Long>()     // اتقاسوا في البحث ده (الباقي من الذاكرة أو الدفتر)
    private val first = ArrayDeque<Long>()
    private val open = HashSet<Long>()      // بيتفحصوا دلوقتي
    private val waiting = HashSet<Long>()   // وصلوا ومستنيين قياس
    private var dead = ArrayList<Long>()    // اللي ماردّش في آخر فحص
    var center = 0L
        private set
    private var counted = false             // نقطة البداية متحسبة من بحث فات

    val top get() = maxOf(groups.values.maxOfOrNull { it.best } ?: 0.0, FAST)

    private fun net(ip: Long) = ip and 0xFFFFFF00
    private fun g(ip: Long) = groups.getOrPut(net(ip)) { Group() }
    private fun inside(ip: Long) = ranges.any { ip in it }
    private fun cut(ip: Long, b: Int) = ip and (0xFFFFFFFFL shl (32 - b))
    private fun taken(ip: Long) = groups[net(ip)]?.has(ip) == true || ip in open || ip in waiting

    /** نبدأ من هنا. العنوان نفسه الأول، وبعده 7 من مجموعته و4 من مجموعات قريبة */
    fun around(ip: Long) {
        if (!inside(ip)) return
        center = ip; first.clear()
        counted = groups[net(ip)]?.has(ip) == true
        groups[net(ip)]?.mark(ip, false)   // حتى لو اتجرّب قبل كده: هو المقياس
        first += ip
        val r = ranges.first { ip in it }
        first += hosts(net(ip), 7)
        val near = Block(cut(ip, maxOf(20, r.bits)), maxOf(20, r.bits)).kids(24).map { it.base }.filter { it != net(ip) }.shuffled(rnd)
        first += near.sortedBy { groups[it]?.tried ?: 0 }.take(4).flatMap { hosts(it, 1) }
    }

    /** مفيش عنوان نبدأ منه: دول الأول */
    fun seed(ips: Collection<Long>) { ips.filter { inside(it) && !taken(it) && it !in first }.forEach { first += it } }

    /** أسرع عنوان عرفناه على الشبكة دي (0 = مفيش) */
    fun fastest(): Long = groups.values.filter { it.best >= WifiHunterMath.GOOD }.maxByOrNull { it.best }?.bestIp ?: 0L

    private fun hosts(n: Long, k: Int): List<Long> {
        val out = LinkedHashSet<Long>(); var guard = 0
        while (out.size < k && guard++ < k * 60) (n + 1 + rnd.nextInt(254)).let { if (!taken(it) && it !in first) out += it }
        return out.toList()
    }

    // ───────────── الفرصة ─────────────

    /** [n] اتقاس كام (بالوزن)، و[r] مجموع الجودة (0..1 لكل واحد)، و[ok]/[no] وصل ولا لأ */
    private class St { var n = 0.0; var r = 0.0; var ok = 0.0; var no = 0.0; var busy = 0 }
    private fun quality(mbps: Double) = (mbps / top).coerceIn(0.0, 1.0)

    /** مجاميع كل المستويات من جديد (كام مية مجموعة بس) */
    private fun stats(): HashMap<Block, St> {
        val m = HashMap<Block, St>()
        fun add(ip: Long, f: (St) -> Unit) { for (b in LEVELS) f(m.getOrPut(Block(if (b == 0) 0 else cut(ip, b), b)) { St() }) }
        val t = top
        for ((n, x) in groups) add(n) { it.n += x.n; it.r += minOf(x.n.toDouble(), x.sum / t); it.ok += x.reached; it.no += x.tried - x.reached }
        for (ip in open) add(ip) { it.busy++ }
        for (ip in waiting) add(ip) { it.busy++ }
        // العنوان اللي بدأنا منه «سريع» لحد ما قياسه يقول غير كده
        if (center != 0L && center !in speeds) add(center) { it.n += .5; it.r += .5 }
        return m
    }

    /** متوسط الجودة المتوقع في [ip] عند المستوى [bits]، وكل مستوى بيبدأ من رأي اللي فوقه */
    private fun mean(m: Map<Block, St>, ip: Long, bits: Int): Double {
        var x = ROOT
        for (b in LEVELS) { if (b > bits) break; m[Block(if (b == 0) 0 else cut(ip, b), b)]?.let { x = (x * K + it.r) / (K + it.n) } }
        return x
    }
    private fun reach(m: Map<Block, St>, ip: Long, bits: Int): Double {
        var x = .8
        for (b in LEVELS) { if (b > bits) break; m[Block(if (b == 0) 0 else cut(ip, b), b)]?.let { x = (x * 4 + it.ok) / (4 + it.ok + it.no) } }
        return x
    }

    override fun next(need: Int): Addr? {
        while (first.isNotEmpty()) first.removeFirst().let { if (!taken(it)) return start(it) }
        val m = stats()
        var best = -1.0; var pick: () -> Long? = { null }
        fun arm(v: Double, f: () -> Long?) { if (v > best) { best = v; pick = f } }
        // جوه مجموعة عرفناها
        for ((n, x) in groups) {
            if (x.left <= 0 || x.n == 0 && n != net(center)) continue
            val s = m.getValue(Block(n, 24))
            if (s.busy >= (if (x.n >= 2 && s.r / s.n > .5) 6 else 3)) continue
            val p = mean(m, n, 20)
            // مجموعة جابت كتير: الأفضل نوسّع، عشان لو اتقفلت مايقعوش كلهم
            val full = if (x.fast >= 12) .25 else if (x.fast >= 6) .6 else 1.0
            arm(beta(K * p + s.r, K * (1 - p) + (s.n - s.r) + s.busy * .3) * reach(m, n, 24) * full) { hosts(n, 1).firstOrNull() }
        }
        // مجموعة جديدة جنب اللي عرفناهم: في نفس الـ /20، أو نفس الـ /16
        for ((b, s) in m) if (b.bits == 20 || b.bits == 16) {
            if (s.n == 0.0) continue
            val p = mean(m, b.base, b.bits)
            arm(beta(K * p, K * (1 - p) + s.busy * .3) * reach(m, b.base, b.bits)) { fresh(b) }
        }
        // أي حتة في Cloudflare
        val p = mean(m, 0, 0)
        arm(beta(K * p, K * (1 - p)) * reach(m, 0, 0)) { fresh(null) }
        repeat(30) { (pick() ?: fresh(null))?.let { if (!taken(it)) return start(it) } }
        return null
    }

    /** عنوان من مجموعة لسه ماتجرّبتش جوه [b] (null = كل Cloudflare، كل نطاق على قد جذر حجمه) */
    private fun fresh(b: Block?): Long? {
        repeat(24) {
            val r = if (b == null) wide() else b
            val ip = r.base + (rnd.nextDouble() * r.size).toLong()
            if (inside(ip) && (groups[net(ip)]?.tried ?: 0) == 0 && open.none { net(it) == net(ip) }) return hosts(net(ip), 1).firstOrNull()
        }
        return null
    }
    private fun wide(): Block { var t = rnd.nextDouble() * ranges.sumOf { sqrt(it.size.toDouble()) }; for (r in ranges) { t -= sqrt(r.size.toDouble()); if (t <= 0) return r }; return ranges.last() }

    private fun start(ip: Long): Addr { open += ip; return Addr(ip, port) }

    override fun report(a: Addr, end: End) {
        if (!open.remove(a.ip)) return
        // Cloudflare وصلت والمشكلة عند الخادم: مش ذنب العنوان، ويتجرّب تاني
        if (end == End.EDGE) return
        val x = g(a.ip); x.mark(a.ip, true); x.at = now
        val again = counted && a.ip == center; if (again) counted = false else x.tried++
        if (end == End.GOOD) { if (!again || a.ip !in speeds) x.reached++; waiting += a.ip } else if (!again) dead += a.ip
    }

    /** وقت القياس (المللي ثانية) — الاختبارات بتحطّه بإيدها */
    var now = System.currentTimeMillis()

    /** سرعة العنوان اتقاست. أكتر من مرة في نفس البحث (نوع تاني)؟ الأسرع هي اللي بتتحسب. وقياس النهارده بيشيل اللي في الذاكرة */
    fun speed(ip: Long, mbps: Double) {
        if (!inside(ip)) return
        waiting -= ip
        val new = today.add(ip)
        if (!new && speeds.getOrDefault(ip, -1.0) >= mbps) return
        put(ip, mbps, now)
    }

    /** سرعة من الدفتر: بتتاخد لو مانعرفش عن العنوان حاجة أحدث */
    fun hint(ip: Long, mbps: Double) { if (inside(ip) && ip !in speeds) put(ip, mbps, now) }

    private fun put(ip: Long, mbps: Double, t: Long) {
        val x = g(ip); speeds[ip] = mbps; x.at = t
        if (!x.has(ip) && !(counted && ip == center)) { x.tried++; x.reached++ }
        x.mark(ip, true); sums(net(ip))
    }

    /** أرقام المجموعة من سرعات عناوينها، فكل عنوان بيتعدّ مرة واحدة مهما اتقاس */
    private fun sums(n: Long) {
        val x = groups[n] ?: return; val l = speeds.filterKeys { net(it) == n }; val b = l.maxByOrNull { it.value }
        x.n = l.size; x.sum = l.values.sum(); x.fast = l.values.count { it >= WifiHunterMath.GOOD }; x.best = b?.value ?: 0.0; x.bestIp = b?.key ?: 0L
        x.tried = maxOf(x.tried, x.n); x.reached = maxOf(x.reached, x.n)
    }

    /** دفعة جديدة. اللي الدفعة اللي فاتت وقفت وهو لسه بيتفحص مايفضلش محجوز */
    fun begin() { dead = ArrayList(); open.clear() }

    /** القياس اتاخد والخط مزحوم برفع الهاتف: كأنه ماحصلش، ويتقاس تاني */
    fun forget(ip: Long) {
        speeds.remove(ip) ?: return; val x = groups[net(ip)] ?: return
        today -= ip; x.tried--; x.reached--; x.mark(ip, false); sums(net(ip))
    }

    /** الخط نفسه كان مزحوم وقت آخر فحص: اللي ماردّش مش مذنب، ويرجع يتجرّب */
    fun forgive() { dead.forEach { ip -> groups[net(ip)]?.let { it.mark(ip, false); it.tried-- } }; dead = ArrayList() }

    // ───────────── الشاشة ─────────────

    fun ring(n: Long): Ring = if (center == 0L) Ring.FAR else if (net(n) == net(center)) Ring.SAME else if (cut(n, 20) == cut(center, 20)) Ring.NEAR else Ring.FAR

    /** المجموعات: الأسرع الأول، وبعدها اللي اتجرّب أكتر */
    fun rows(): List<Row> = groups.filter { it.value.tried > 0 }.map { (n, x) ->
        Row("${CfPicker.str(n).substringBeforeLast('.')}.x", ring(n), x.tried, x.reached, x.n, x.fast, x.best, if (x.best > 0) CfPicker.str(x.bestIp) else "")
    }.sortedWith(compareByDescending<Row> { it.best }.thenByDescending { it.tried })

    fun circles(): List<Circle> = Ring.entries.map { r ->
        val l = groups.filter { ring(it.key) == r }.values
        val of = when (r) { Ring.SAME -> 254; Ring.NEAR -> 15 * 254; Ring.FAR -> (ranges.sumOf { it.size } / 256 * 254).toInt() }
        Circle(r, l.sumOf { it.tried }, of, l.sumOf { it.fast }, l.maxOfOrNull { it.best } ?: 0.0)
    }

    // ───────────── الذاكرة ─────────────

    fun json(): String = JSONObject().put("c", center).put("g", JSONObject().apply {
        groups.filter { it.value.tried > 0 }.entries.sortedWith(compareByDescending<Map.Entry<Long, Group>> { it.value.best >= WifiHunterMath.GOOD }.thenByDescending { it.value.at }).take(MAX).forEach { (n, x) ->
            // وصل ولسه ماتقاسش؟ يتجرّب المرة الجاية من الأول
            val w = waiting.filter { net(it) == n && it !in speeds }
            val b = LongArray(4) { x.bits[it] }; w.forEach { ip -> (ip and 255).toInt().let { b[it shr 6] = b[it shr 6] and (1L shl (it and 63)).inv() } }
            val raw = java.nio.ByteBuffer.allocate(32).also { bb -> b.forEach(bb::putLong) }.array()
            // سرعات عناوينها: آخر خانة في العنوان، وبعدها السرعة × 10
            val v = speeds.filterKeys { net(it) == n }.flatMap { (ip, m) -> listOf((ip and 255).toInt(), Math.round(m * 10).toInt()) }
            put("$n", JSONArray(listOf(x.tried - w.size, x.reached - w.size, x.at, Base64.getEncoder().withoutPadding().encodeToString(raw), JSONArray(v))))
        }
    }).toString()

    /** [t] = دلوقتي. المجموعة اللي عدّى عليها [FORGET] عناوينها بتتفتح من جديد (الشبكة بتتغيّر)، وسرعتها بتفضل تلميح ضعيف */
    fun load(s: String?, t: Long = now): NumberHunt {
        now = t
        runCatching {
            val o = JSONObject(s ?: return this); center = o.optLong("c")
            val m = o.getJSONObject("g")
            for (k in m.keys()) {
                val a = m.getJSONArray(k); val x = Group(); val n = k.toLong(); x.at = a.getLong(2)
                if (t - x.at > KEEP) continue
                val v = a.getJSONArray(4).let { l -> (0 until l.length() / 2).associate { (n + l.getInt(2 * it)) to l.getInt(2 * it + 1) / 10.0 } }
                if (t - x.at > FORGET) v.maxByOrNull { it.value }?.let { b -> x.tried = 1; x.reached = 1; x.n = 1; x.sum = v.values.average(); x.best = b.value; x.bestIp = b.key; x.fast = if (b.value >= WifiHunterMath.GOOD) 1 else 0 }
                else {
                    x.tried = a.getInt(0); x.reached = a.getInt(1); groups[n] = x; speeds += v; sums(n)
                    java.nio.ByteBuffer.wrap(Base64.getDecoder().decode(a.getString(3))).let { b -> for (i in 0..3) x.bits[i] = b.long }
                }
                if (x.tried > 0) groups[n] = x else groups.remove(n)
            }
        }
        return this
    }

    private fun beta(a: Double, b: Double): Double { val x = gamma(a); val y = gamma(b); return if (x + y <= 0) 0.0 else x / (x + y) }
    private fun gamma(a: Double): Double {
        if (a < 1) return gamma(a + 1) * rnd.nextDouble().coerceAtLeast(1e-300).pow(1 / a.coerceAtLeast(1e-3))
        val d = a - 1.0 / 3; val c = 1 / sqrt(9 * d)
        while (true) { val x = rnd.nextGaussian(); val v = (1 + c * x).pow(3); if (v > 0 && ln(rnd.nextDouble().coerceAtLeast(1e-300)) < .5 * x * x + d - d * v + d * ln(v)) return d * v }
    }

    companion object {
        private val LEVELS = listOf(0, 16, 20, 24)
        /** جودة عنوان من مكان مانعرفش عنه حاجة، ووزن رأي المستوى الأعلى */
        private const val ROOT = .25
        private const val K = 2.0
        /** سرعة بنقيس عليها الجودة لحد ما نشوف أسرع منها (Mbps) */
        private const val FAST = 8.0
        private const val MAX = 600
        private const val FORGET = 3 * 24 * 3600_000L
        private const val KEEP = 21 * 24 * 3600_000L

        fun ranges() = HuntPlanner.ranges.map { Block(it.base, it.bits) }

        /** اللي المستخدم لصقه ← العنوان نظيف، أو null لو مش رقم من Cloudflare */
        fun parse(s: String): String? {
            val ip = Regex("\\d{1,3}(?:\\.\\d{1,3}){3}").find(s.map { c -> if (c.isDigit()) Character.digit(c, 10).digitToChar() else c }.joinToString(""))?.value ?: return null
            return ip.takeIf { AddressPool.v4(it) != null && AddressPool.isCloudflare(it) }
        }
    }
}
