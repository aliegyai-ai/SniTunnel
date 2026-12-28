package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.HunterBrain.Arm
import com.redteam.snitunnel.net.HunterBrain.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * 2.99.31: اختبار عقل مستكشف المسارات — حسابات صافية + **محاكي شبكة محجوبة** بيقارن العقل بالطريقة القديمة (درجات مستقلة
 * لكل عنصر بنجاح جزئي — زي HuntOdds) وبالترتيب العشوائي. العناوين في المحاكي من نطاق خاص (10.x) ومش حقيقية.
 */
class HunterBrainTest {

    private val CF = listOf(Stage.REACH, Stage.TLS, Stage.TUNNEL, Stage.HOLD)
    private val UDP = listOf(Stage.TUNNEL, Stage.HOLD)

    private fun cf(host: String, port: Int, trick: String = "none") =
        Arm("cf|$host|$port|$trick", "cf", "cf-tls", host, port, trick, stages = CF)

    @Test fun phiIsAccurate() {
        assertEquals(0.5, HunterBrain.phi(0.0), 1e-7)
        assertEquals(0.841344746, HunterBrain.phi(1.0), 1e-6)
        assertEquals(0.022750132, HunterBrain.phi(-2.0), 1e-6)
        assertTrue(HunterBrain.phi(-40.0) >= 0.0)
    }

    @Test fun learnsBlockedPortAndDoesNotBlameLaterStages() {
        val b = HunterBrain { 1_000_000L }
        repeat(30) { i ->
            b.observe("cell-a", cf("10.1.$i.5", 8443, "frag"), passed = 0, failed = true)
            b.observe("cell-a", cf("10.1.$i.5", 443, "none"), passed = 2, failed = false)
        }
        val p8443 = b.predict("cell-a", cf("10.9.9.9", 8443), Stage.REACH)
        val p443 = b.predict("cell-a", cf("10.9.9.9", 443), Stage.REACH)
        assertTrue("8443 $p8443 / 443 $p443", p8443 < 0.45 && p443 > 0.85 && p443 - p8443 > 0.4)
        // التقنية اتجرّبت بس على منفذ مقفول ← العقل مالوش رأي فيها في مرحلة الاسم (مش صفر زي القديم)
        val trickTls = b.predict("cell-a", cf("10.9.9.9", 2053, "frag"), Stage.TLS)
        assertTrue("trick tls $trickTls", trickTls > 0.5)
    }

    @Test fun poolsAcrossNetworksButKeepsDifferences() {
        val b = HunterBrain { 5_000_000L }
        repeat(40) { i -> b.observe("wifi-home", cf("10.2.$i.1", 2053), passed = 4, failed = false) }
        // شبكة جديدة: اللي اتعلّم على الواي فاي بيرفع التوقع فوق النص
        assertTrue(b.predict("cell-new", cf("10.2.200.1", 2053), Stage.REACH) > 0.6)
    }

    @Test fun saveAndLoadRoundTrip() {
        val b = HunterBrain { 7_000_000L }
        repeat(10) { i -> b.observe("cell-a", cf("10.3.$i.2", 443, "frag"), passed = 1, failed = true) }
        b.cost(cf("10.3.1.2", 443), Stage.HOLD, 900.0, 90.0)
        val text = b.save()
        val c = HunterBrain { 7_000_000L }
        c.load(text)
        val arm = cf("10.3.77.2", 443, "frag")
        assertEquals(b.predict("cell-a", arm, Stage.TLS), c.predict("cell-a", arm, Stage.TLS), 1e-9)
        assertEquals(b.total, c.total)
        c.load("garbage\nE\tx")   // مايوقعش
    }

    @Test fun changeDetectorFiresWhenPolicyFlips() {
        var now = 10_000_000L
        val b = HunterBrain { now }
        // فترة طويلة المنفذ 443 شغّال
        repeat(150) { i -> b.observe("cell-a", cf("10.4.${i % 50}.${i / 50}", 443), passed = 2, failed = false); now += 60_000 }
        assertEquals(0L, b.shiftAt("cell-a"))
        // المشغّل قفل 443 فجأة
        repeat(60) { i -> b.observe("cell-a", cf("10.5.${i % 50}.${i / 50}", 443), passed = 0, failed = true); now += 60_000 }
        assertTrue("shift detected", b.shiftAt("cell-a") > 0)
    }

    @Test fun noFalseAlarmInAStableNetwork() {
        var now = 30_000_000L
        val b = HunterBrain { now }
        val rnd = Random(5)
        repeat(600) { i ->
            val port = listOf(443, 2053, 8443)[i % 3]
            val ok = rnd.nextDouble() < (if (port == 8443) 0.1 else 0.85)
            b.observe("cell-a", cf("10.7.${rnd.nextInt(60)}.${rnd.nextInt(9)}", port), passed = if (ok) 1 else 0, failed = !ok)
            now += 60_000
        }
        assertEquals(0L, b.shiftAt("cell-a"))
    }

    @Test fun stopsWhenEverythingIsKnownBlocked() {
        val b = HunterBrain { 20_000_000L }
        repeat(400) { i -> b.observe("cell-a", cf("10.6.${i % 200}.${i / 200}", 443), passed = 0, failed = true) }
        val r = b.rank(HunterBrain.Ctx("cell-a"), (0 until 20).map { cf("10.6.${it}.9", 443) }, Random(1), batch = 4)
        assertTrue("best index ${r.first().index}", r.first().index < 0)
    }

    // ------------------------------------------------------------------
    // المحاكي: شبكة بحجب مخفي، ونقيس تكلفة الوصول لطرق شغّالة (بنفس وحدات العقل: كيلوبايت + ثواني على الداتا)
    // ------------------------------------------------------------------

    /** شبكة قاسية زي داتا فودافون: 80% من نطاقات Cloudflare مقفولة، منفذين بس، فلتر أسماء ماتعدّيهوش غير تقنية واحدة، واسم UDP واحد */
    private class World(seed: Long) {
        val rnd = Random(seed)
        val blockedNets = (0 until 40).filter { rnd.nextDouble() < 0.8 }.toSet()
        var phase2 = false
        // زي اللي اتشاف على داتا فودافون: أسماء معيّنة بس بتعدّي لـ Hysteria2 (problems.md #3)
        val goodNames = (0 until 10).shuffled(rnd).take(1).map { "n$it.example" }.toSet()
        fun pass(a: Arm, st: Stage): Boolean {
            val p = when (st) {
                Stage.REACH -> {
                    val net = a.host.split('.')[2].toInt()
                    when {
                        net in blockedNets -> 0.02
                        a.port in setOf(8443, 2087, 2096, 2083) -> 0.03
                        phase2 && a.port == 443 -> 0.02
                        else -> 0.92
                    }
                }
                Stage.TLS -> when (a.trick) {
                    "none" -> 0.03
                    "frag" -> if (phase2) 0.03 else 0.15
                    "frag+mix" -> if (phase2) 0.05 else 0.75
                    else -> if (phase2) 0.75 else 0.05
                }
                Stage.TUNNEL -> when (a.family) {
                    "cf-tls" -> 0.8
                    "hy" -> if (a.name in goodNames) 0.7 else 0.03
                    else -> if (a.name in goodNames) 0.4 else 0.02
                }
                Stage.HOLD -> if (a.family == "cf-tls") 0.7 else 0.6
            }
            return rnd.nextDouble() < p
        }
        fun cost(st: Stage) = when (st) { Stage.REACH -> 1.9; Stage.TLS -> 9.5; Stage.TUNNEL -> 68.0; Stage.HOLD -> 1590.0 }
    }

    private fun pool(): List<Arm> {
        val out = ArrayList<Arm>()
        for (n in 0 until 40) for (h in listOf(3, 7)) for (p in listOf(443, 2053, 2083, 8443, 2087, 2096))
            for (t in listOf("none", "frag", "frag+mix", "fp")) out += cf("10.20.$n.$h", p, t)
        for (i in 0 until 10) out += Arm("hy|$i", "udp", "hy", name = "n$i.example", stages = UDP)
        for (i in 0 until 4) out += Arm("awg|$i", "udp", "awg", name = "n$i.example", stages = UDP)
        return out
    }

    /** طريقة اختيار: بتاخد قايمة الجولة وبتجرّب منها بنفسها عن طريق [tryIt] (بيرجّع عدد المراحل اللي عدّت، وهل وقعت) */
    private interface Policy { fun round(offer: List<Arm>, rnd: Random, tryIt: (Arm) -> Pair<Int, Boolean>) }

    private companion object {
        const val PER_ROUND = 60
        const val MIN_ROUND = 12
        const val BATCH = 4
    }

    /** العقل زي ما بيشتغل في مستكشف المسارات: ترتيب من جديد بعد كل دفعة، ووقوف الجولة لما أحسن مؤشّر يبقى سالب (بعد [MIN_ROUND]) */
    private class BrainPolicy : Policy {
        var now = 100_000_000L
        val b = HunterBrain { now }
        val ctx = HunterBrain.Ctx("cell-sim")
        override fun round(offer: List<Arm>, rnd: Random, tryIt: (Arm) -> Pair<Int, Boolean>) {
            val left = offer.toMutableList()
            var n = 0
            while (left.isNotEmpty() && n < PER_ROUND) {
                val r = b.rank(ctx, left, rnd, batch = BATCH)
                if (n >= MIN_ROUND && r.first().index < 0) return
                for (s in r.take(BATCH)) {
                    now += 20_000
                    val (p, f) = tryIt(s.arm)
                    b.observe(ctx.net, s.arm, p, f)
                    left.remove(s.arm); n++
                }
            }
        }
    }

    private class RandomPolicy : Policy {
        override fun round(offer: List<Arm>, rnd: Random, tryIt: (Arm) -> Pair<Int, Boolean>) {
            offer.shuffled(rnd).take(PER_ROUND).forEach { tryIt(it) }
        }
    }

    /**
     * الطريقة القديمة (HuntOdds قبل 2.99.31): Beta لكل عنصر (النطاق، المنفذ، التقنية، الاسم) ونجاح جزئي على حسب المرحلة،
     * والترتيب **مرة واحدة أول الجولة** بعيّنة لكل عنصر — والتعلّم بيبان في الجولة الجاية
     */
    private class OldPolicy : Policy {
        val ab = HashMap<String, DoubleArray>()
        fun keys(a: Arm) = if (a.host.isNotEmpty()) listOf("ip:" + a.host.substringBeforeLast('.'), "p:${a.port}", "t:${a.trick}")
            else listOf("n:${a.family}:${a.name}")
        fun sample(k: String, rnd: Random): Double {
            val e = ab[k] ?: doubleArrayOf(0.0, 0.0)
            val a = 1 + e[0]; val b = 1 + e[1]
            val m = a / (a + b)
            return (m + Math.sqrt(m * (1 - m) / (a + b + 1)) * rnd.nextGaussian()).coerceIn(0.001, 0.999)
        }
        override fun round(offer: List<Arm>, rnd: Random, tryIt: (Arm) -> Pair<Int, Boolean>) {
            val order = offer.map { a -> a to keys(a).fold(1.0) { acc, k -> acc * sample(k, rnd) } }.sortedByDescending { it.second }
            order.take(PER_ROUND).forEach { (a, _) ->
                val (passed, _) = tryIt(a)
                val r = if (a.stages.size == 4) when (passed) { 0 -> 0.0; 1 -> 0.35; 2 -> 0.6; 3 -> 0.9; else -> 1.0 }
                    else when (passed) { 0 -> 0.0; 1 -> 0.9; else -> 1.0 }
                keys(a).forEach { k -> ab.getOrPut(k) { doubleArrayOf(0.0, 0.0) }.let { it[0] += r; it[1] += 1 - r } }
            }
        }
    }

    /**
     * بيرجّع (تكلفة الاستكشاف لحد [wins1] طرق، وبعد تغيير سياسة الحجب لحد [wins2] كمان).
     * [drought] = شبكة مقفول فيها كل حاجة تقريباً: بيرجّع التكلفة في [droughtRounds] جولة.
     */
    private fun run(policy: Policy, seed: Long, wins1: Int = 15, wins2: Int = 10, drought: Boolean = false, droughtRounds: Int = 20): Pair<Double, Double> {
        val world = World(seed)
        val rnd = Random(seed * 31 + 7)
        val all = pool()
        var left = all.toMutableList()
        var cost = 0.0; var wins = 0
        var c1 = Double.NaN; var c2 = Double.NaN
        val tryIt: (Arm) -> Pair<Int, Boolean> = { a ->
            left.remove(a)
            var passed = 0
            var failed = false
            for (st in a.stages) {
                // تكلفة الاستكشاف بس: الثبات (90 ثانية) بيتدفع على أي نفق نجح مهما كانت الطريقة، فمابيفرّقش بينهم
                if (st != Stage.HOLD) cost += world.cost(st)
                val ok = if (drought) world.rnd.nextDouble() < 0.01 else world.pass(a, st)
                if (ok) passed++ else { failed = true; break }
            }
            if (!failed && !drought) {
                wins++
                if (wins == wins1) { c1 = cost; world.phase2 = true; left = all.toMutableList() }
                if (wins == wins1 + wins2) c2 = cost - c1
            }
            passed to failed
        }
        var rounds = 0
        while (rounds++ < 400) {
            if (drought && rounds > droughtRounds) return cost to cost
            if (!c2.isNaN()) return c1 to c2
            if (left.size < 150) left = all.toMutableList()
            // زي مستكشف المسارات: كل جولة قايمة محدودة (عيّنة من اللي ماتجرّبش) — نفس العيّنة لكل الطرق بنفس البذرة
            val offer = List(150) { left[rnd.nextInt(left.size)] }.distinct()
            policy.round(offer, rnd, tryIt)
        }
        return (if (c1.isNaN()) cost else c1) to (if (c2.isNaN()) cost else c2)
    }

    @Test fun brainBeatsOldMethodAndRandomInSimulatedCensorship() {
        val seeds = (1L..24L)
        fun avg(f: () -> Policy) = seeds.map { run(f(), it) }.let { r -> r.map { it.first }.average() to r.map { it.second }.average() }
        fun dry(f: () -> Policy) = seeds.map { run(f(), it, drought = true).first }.average()
        val brain = avg { BrainPolicy() }
        val old = avg { OldPolicy() }
        val rand = avg { RandomPolicy() }
        val dB = dry { BrainPolicy() }; val dO = dry { OldPolicy() }; val dR = dry { RandomPolicy() }
        println("محاكي — تكلفة الاستكشاف لأول 15 طريقاً / 10 بعد تغيّر الحجب / 20 جولة على شبكة مقفولة: " +
            "العقل ${brain.first.toInt()} / ${brain.second.toInt()} / ${dB.toInt()} · " +
            "القديم ${old.first.toInt()} / ${old.second.toInt()} / ${dO.toInt()} · " +
            "عشوائي ${rand.first.toInt()} / ${rand.second.toInt()} / ${dR.toInt()}")
        // الشبكة القاسية: الفرق في الاستكشاف مش كبير (حتى العرّاف اللي عارف الحقيقة أحسن بـ ~20% بس)، والكسب الكبير في
        // الشبكة المقفولة (العقل بيقف بدل ما يحرق الداتا)
        assertTrue("phase1 brain ${brain.first} vs old ${old.first}", brain.first < old.first)
        assertTrue("phase2 brain ${brain.second} vs old ${old.second}", brain.second < old.second)
        assertTrue("brain vs random", brain.first < rand.first * 0.9 && brain.second < rand.second * 0.9)
        assertTrue("drought brain $dB vs old $dO", dB < dO * 0.6)
    }
}
