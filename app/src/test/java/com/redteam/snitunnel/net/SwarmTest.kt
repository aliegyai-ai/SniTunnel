package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.SwarmBrain.Say
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** 2.99.68 «السرب» (problems.md #132): كام عنوان يشتغل، وإمتى يرجع */
class SwarmTest {

    /** شبكة وهمية: [speed] = Mbps لما كام عنوان يشتغل، عند الثانية دي. الطرق بتدخل بعد ثانية، والسطور بتوصل كل ثانية تقريباً */
    private class Net(val brain: SwarmBrain, seed: Long = 1, val noise: Double = 0.06, val speed: (n: Int, sec: Int) -> Double) {
        var now = 1_000_000L; var bytes = 0L; var up = 4; var sec = 0; val sizes = ArrayList<Int>(); val says = LinkedHashSet<Say>()
        private val rnd = Random(seed); private var last = 0L; private var said = 0L
        init { brain.have = 24 }
        fun run(seconds: Int, use: Boolean = true) = apply { repeat(seconds) {
            sec++; val dt = 940 + rnd.nextInt(120); now += dt
            if (use) bytes += (speed(up, sec) * (1 + rnd.nextGaussian() * noise)).coerceAtLeast(0.0).let { (it * 125 * dt).toLong() }
            if (bytes != said) { brain.good(now, bytes); said = bytes }
            val to = brain.tick(now + 30, up); up = to
            if (sizes.lastOrNull() != to) sizes += to
            says += brain.view().say
        } }
    }
    private val slowAddresses = { n: Int, _: Int -> (0 until n).sumOf { 1.4 - it * 0.035 } }

    @Test fun manySlowAddressesBecomeOneFastWay() {
        val n = Net(SwarmBrain(), speed = slowAddresses).run(45)
        assertEquals(24, n.brain.size); assertEquals(24, n.up); assertEquals(24, n.brain.best)
        assertEquals(listOf(4, 12, 24), n.sizes)
        assertEquals(listOf(4, 12, 24), n.brain.steps.map { it.n }); assertTrue(n.brain.steps.all { it.ok })
        assertEquals(Say.FULL, n.brain.view().say); assertTrue(Say.GREW in n.says)
        // المقيس قريب من الحقيقي
        assertEquals(slowAddresses(24, 0), n.brain.steps.last().mbps, 3.0)
    }

    /** خط ضعيف: 24 عنوان بينزّلوه من 1.9 لـ 0.6 (قياس المعمل). لازم يرجع بسرعة، ومايعيدش كل شوية */
    @Test fun weakLineGoesBackAndWaits() {
        val n = Net(SwarmBrain()) { k, _ -> if (k <= 4) 1.9 else 0.6 }.run(32)
        assertEquals(4, n.up); assertEquals(Say.SAME, n.brain.view().say); assertEquals(0, n.brain.best)
        assertEquals(listOf(true, false), n.brain.steps.map { it.ok })
        val big = Net(SwarmBrain()) { k, _ -> if (k <= 4) 1.9 else 0.6 }; var bad = 0; repeat(600) { big.run(1); if (big.up > 4) bad++ }
        assertTrue("$bad ثانية من 600 على الفاضي", bad < 45)
    }

    @Test fun fullLineSaysSo() {
        val n = Net(SwarmBrain(line = 23.0)) { k, _ -> if (k <= 4) 21.4 else 21.7 }.run(32)
        assertEquals(4, n.up); assertEquals(Say.LINE, n.brain.view().say)
        assertEquals("عاد إلى 4 عناوين، فالخط يعمل بأقصى سرعته.", n.brain.view().text())
    }

    /** النت وقع للنص وإحنا بنجرّب: المقارنة بالأول بتظلم الـ 12، والقياس التاني بينصفهم */
    @Test fun askingTwiceSavesAGoodStep() {
        val n = Net(SwarmBrain(), noise = 0.02) { k, s -> slowAddresses(k, s) * if (s < 9) 1.0 else 0.38 }
        while (n.brain.size == 4 && n.sec < 60) n.run(1)
        assertTrue("${n.brain.steps}", n.brain.size >= 12); assertTrue(n.sizes.joinToString().startsWith("4, 12, 4, 12"))
        assertTrue(Say.CHECKING in n.says)
    }

    /** خط ضعيف، وأول ثواني بعد الرجوع لأربعة لسه مزحومة باللي كان في السكة (قياس المعمل: 1.4 بدل 1.9): مايتخدعش */
    @Test fun drainingLineDoesNotFoolIt() {
        for (seed in 1..40L) {
            var was = 4; var left = 0
            val n = Net(SwarmBrain(), seed) { k, _ -> if (k < was) left = 4; was = k; if (k <= 4) (if (left-- > 0) 1.2 else 1.9) else 1.8 }.run(34)
            assertEquals("$seed ${n.brain.steps}", 4, n.brain.size)
        }
    }

    /** خط 2 ميجا والقياس مهزوز: «زادت من 1.5 لـ 1.9» مش زيادة (حصلت في المعمل، و12 عنوان فضلوا شغّالين على الفاضي) */
    @Test fun smallGainOnAWeakLineIsNotAGain() {
        val n = Net(SwarmBrain(), noise = 0.0) { k, _ -> if (k <= 4) 1.5 else 1.95 }.run(60)
        assertEquals(4, n.brain.size); assertEquals(Say.SAME, n.brain.view().say)
        assertEquals(12, Net(SwarmBrain(), noise = 0.0) { k, _ -> if (k <= 4) 1.2 else if (k <= 12) 2.4 else 2.5 }.run(75).brain.size)   // دي زيادة بجد
    }

    /** زحمة مهزوزة (±35%): في أغلب المرات السرب بيكبر، وعمره ما بيثبت على 24 في خط بيتأذى منه */
    @Test fun noisyNetworks() {
        val jam = (1..60L).count { s -> Net(SwarmBrain(), s, 0.35) { k, _ -> when { k <= 4 -> 1.8; k <= 12 -> 4.7; else -> 6.9 } }.run(90).brain.size >= 12 }
        assertTrue("$jam من 60", jam >= 56)
        val hurt = (1..60L).count { s -> Net(SwarmBrain(), s, 0.35) { k, _ -> if (k <= 4) 1.9 else 0.6 }.run(90).brain.size > 4 }
        assertTrue("$hurt من 60", hurt <= 1)
    }

    /** التنزيل خلص في نص التجربة: مش فشل، والجاية قريبة */
    @Test fun downloadEndingIsNotAFailure() {
        val n = Net(SwarmBrain(), speed = slowAddresses).run(12); assertEquals(12, n.up)
        n.run(20, use = false); assertEquals(4, n.up); assertEquals(Say.READY, n.brain.view().say)
        assertFalse(n.brain.steps.any { !it.ok })
        n.run(45); assertEquals(24, n.up)
    }

    /** سكوت دقيقة ونص: يرجع لأربعة (البطارية)، والتنزيل الجاي يروح لـ 24 على طول */
    @Test fun restsAndRemembers() {
        val n = Net(SwarmBrain(), speed = slowAddresses).run(45); assertEquals(24, n.up)
        n.run(60, use = false); assertEquals(24, n.up)
        n.run(45, use = false); assertEquals(4, n.up); assertEquals(Say.ASLEEP, n.brain.view().say)
        assertEquals("يستريح الآن، ويعود إلى 24 عنواناً مع أول تنزيل.", n.brain.view().text())
        n.sizes.clear(); n.run(25); assertEquals(listOf(4, 24), n.sizes); assertEquals(24, n.brain.size)
        // ومن مرة فاتت على نفس الشبكة
        val m = Net(SwarmBrain(best = 24), speed = slowAddresses).run(25); assertEquals(listOf(4, 24), m.sizes)
    }

    /** الخط ضعف وإحنا 24: الحارس يلاحظ، ويقيس على أربعة، ويفضل عليها لو أحسن */
    @Test fun guardNoticesTheLineGotWeak() {
        val n = Net(SwarmBrain()) { k, s -> if (s < 60) slowAddresses(k, s) else if (k <= 4) 1.9 else 0.6 }.run(59); assertEquals(24, n.up)
        n.run(40); assertEquals(4, n.up); assertEquals(Say.SHRUNK, n.brain.view().say); assertEquals(0, n.brain.best)
        // ضعف على الكل بنفس النسبة: الـ 24 لسه أحسن، فيرجع لها
        val m = Net(SwarmBrain()) { k, s -> slowAddresses(k, s) * if (s < 60) 1.0 else 0.3 }.run(140); assertEquals(24, m.up)
    }

    /** صفحات وفيديو بيقف كل شوية: مش تنزيل، فمفيش تجارب */
    @Test fun browsingDoesNotWakeIt() {
        val n = Net(SwarmBrain(), noise = 0.0) { _, s -> if (s % 4 == 0) 6.0 else 0.02 }.run(200); assertEquals(listOf(4), n.sizes)
        val v = Net(SwarmBrain(), noise = 0.0) { _, _ -> 0.1 }.run(200); assertEquals(listOf(4), v.sizes)
    }

    @Test fun fewAddresses() {
        val n = Net(SwarmBrain(), speed = slowAddresses); n.brain.have = 5; n.run(30)
        assertEquals(4, n.up); assertEquals(Say.FEW, n.brain.view().say)
        n.brain.have = 9; n.run(30); assertEquals(9, n.up); assertEquals(Say.FULL, n.brain.view().say)
    }

    @Test fun rebuildAndWakeUp() {
        val n = Net(SwarmBrain(), speed = slowAddresses).run(45); n.brain.kick(); n.run(2); assertEquals(4, n.brain.size); n.run(45); assertEquals(24, n.up)
        val m = Net(SwarmBrain(), speed = slowAddresses).run(12); assertTrue(m.brain.busy); m.brain.reset(); assertFalse(m.brain.busy); m.run(45); assertEquals(24, m.up)
    }

    /** سطر التقرير بيقول الحقيقة عن الخادم: ماردّش مش معناها محدّث */
    @Test fun reportTellsTheServerState() {
        val b = SwarmBrain()
        assertTrue(b.view(oldServer = null).report().endsWith("لم يردّ بعد")); assertTrue(b.view(oldServer = true).report().contains("يحتاج تحديثاً")); assertTrue(b.view(oldServer = false).report().endsWith("محدّث"))
    }

    @Test fun words() {
        fun t(s: Say, size: Int = 4, trying: Int = 0) = SwarmView(size, trying, 24, emptyList(), s, 3.5, 10.53).text()
        assertEquals("يجرّب 8 عناوين إضافية، ويقيس السرعة معها.", t(Say.TRYING, 4, 12))
        assertEquals("يجرّب 12 عنواناً إضافياً، ويقيس السرعة معها.", t(Say.TRYING, 12, 24))
        assertEquals("زادت السرعة من \u20663.5\u2069 إلى \u206610.5\u2069، فبقيت في السرب.", t(Say.GREW, 12))
        assertEquals("لم يُحدث ذلك فرقاً، فعاد إلى 12 عنواناً.", t(Say.SAME, 12))
        assertEquals("12 من 24 عنواناً يعمل · 4: 1.7 ← 12: 12.4 ← 24: 10.7 (لم تفد) Mbps · لم يُحدث ذلك فرقاً، فعاد إلى 12 عنواناً. · برنامج الخادم محدّث",
            SwarmView(12, 0, 24, listOf(SwarmBrain.Step(4, 1.7, true), SwarmBrain.Step(12, 12.4, true), SwarmBrain.Step(24, 10.7, false)), Say.SAME).report())
    }

    // ---------- الفريق ----------

    private fun team() = TeamBrain((0 until 10).map { "w$it" to 10.0 - it } + (0 until 14).map { "g$it" to 0.9 - it * 0.03 }, guests = (0 until 14).map { "g$it" }.toSet())
        .apply { started(setOf("w0", "w1", "w2", "w3"), 1000) }

    @Test fun teamGrowsWithTheFastFirstAndComesBackToTheSameFour() {
        val b = team(); assertEquals(6, b.spares); assertEquals(24, b.able)
        val was = b.on
        val ask = b.grow(12); assertEquals(8, ask.size); assertEquals(listOf("w4", "w5", "w6", "w7", "w8", "w9", "g0", "g1"), ask)
        ask.forEach { b.join(it, it != "w5", 2000) }; assertEquals(11, b.on.size)
        // اللي ماردّش مكانه اللي بعده
        val more = b.grow(12); assertEquals(listOf("g2"), more); b.join("g2", true, 2000); assertEquals(12, b.on.size)
        b.shrink(4, was); assertEquals(was, b.on); assertNull(b.wanted())
        // واحد من الأربعة وقع وإحنا 12: الرجوع بيكمّل بالأسرع
        b.grow(12).forEach { b.join(it, true, 3000) }; b.alive(listOf("w1"), mapOf("w1" to false, "w0" to true), 4000)
        b.shrink(4, was); assertEquals(setOf("w0", "w2", "w3", "w4"), b.on.toSet())
    }

    /** البطيء ضيف: من غير السرب مابيدخلش حتى لو مكان فضي */
    @Test fun slowAddressesStayOutWithoutTheSwarm() {
        val b = team(); (4..9).forEach { b.join("w$it", false, 1500) }
        b.alive(listOf("w0"), mapOf("w0" to false, "w1" to true), 2000); assertEquals(3, b.on.size); assertNull(b.wanted())
    }

    /** في السرب مفيش «طريق ضعيف» يتطرد: كل واحد بيضيف */
    @Test fun nobodyIsTooSlowInASwarm() {
        val b = team(); b.grow(24).forEach { b.join(it, true, 1000) }; assertEquals(24, b.on.size)
        val c = b.on.associateWith { 1000L to 1000L }.toMutableMap(); var now = 1000L; val asks = ArrayList<TeamBrain.Ask>()
        repeat(90) { now += 1000; b.on.forEach { id -> val (u, d) = c.getValue(id); c[id] = (u + 2000) to d + if (id[0] == 'w') 1_000_000 else 20_000 }; asks += b.tick(now, c).map { it.second } }
        assertFalse(TeamBrain.Ask.SPEED in asks)
        // الشهود أربعة بالكتير، مش 24 فحص
        assertTrue(b.jury(listOf("g3")).size <= 5)
    }

    @Test fun onlyUsefulSlowAddressesAreKept() {
        fun w(site: String, mbps: Double, stage: Int = 1, fam: String = WifiHunterPlan.CF) = WifiScore(WifiWay("c|$site|443", fam, site, 443, site), stage, mbps)
        val now = 10_000_000_000L
        val l = WifiHunter.slowOnes(listOf(w("104.16.0.1", 0.7), w("104.16.0.2", 0.05), w("104.16.0.3", 9.0, 2), w("104.16.0.4", 1.8), w("104.16.0.4", 0.5)),
            listOf(w("104.16.0.9", 0.6).copy(at = now - 1000), w("104.16.0.8", 0.6).copy(at = now - 30L * 24 * 3600_000)), listOf(w("104.16.0.3", 9.0, 2)), setOf("c|104.16.0.1|443"), now)
        assertEquals(listOf("104.16.0.4", "104.16.0.1", "104.16.0.9"), l.map { it.way.site })
    }
}
