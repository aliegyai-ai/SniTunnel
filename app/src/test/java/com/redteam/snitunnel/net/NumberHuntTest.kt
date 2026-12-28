package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.CfPicker.End
import com.redteam.snitunnel.net.NumberHunt.Ring
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

/** «مستكشف الأرقام»: عالم وهمي — سرعة كل عنوان من مجموعته، والمجموعات القريبة شبه بعض شوية */
class NumberHuntTest {
    private fun ip(s: String) = AddressPool.v4(s)!!
    private val center = "104.18.15.7"

    /** [warm] نسبة الـ /20 السريعة، وجواها نص الـ /24 سريعة. الباقي بطيء */
    private class World(val seed: Long, val warm: Double, val center: Long) {
        private fun u(k: Long) = Random(k * 7919 + seed).let { it.nextInt(); it.nextDouble() }
        fun fast24(ip: Long): Boolean { val n = ip shr 8; val b = ip shr 12; return n == center shr 8 || (b == center shr 12 || u(b) < warm) && u(n * 31 + 5) < .5 }
        fun mbps(ip: Long) = if (fast24(ip)) 14 + 10 * u(ip) else 0.3 + 2 * u(ip)
        fun ok(ip: Long) = u(ip * 3 + 1) < .8
    }

    /** بيرجّع كام عنوان فوق 10 ميجا من [n] قياس */
    private fun play(w: World, n: Int, h: NumberHunt): Int {
        var got = 0; var done = 0
        while (done < n) {
            val batch = ArrayList<Long>()
            var guard = 0
            while (batch.size < 12 && guard++ < 200) { val a = h.next(12) ?: break; h.report(a, if (w.ok(a.ip)) End.GOOD else End.DEAD); if (w.ok(a.ip)) batch += a.ip }
            if (batch.isEmpty()) break
            for (x in batch) { h.speed(x, w.mbps(x)); done++; if (w.mbps(x) > 10) got++ }
        }
        return got
    }

    @Test fun learnsFromSpeed() {
        var learned = 0; var blind = 0
        for (s in 1L..12L) {
            val w = World(s, .12, ip(center)); val h = NumberHunt(NumberHunt.ranges(), rnd = Random(s)); h.around(ip(center))
            learned += play(w, 60, h)
            val r = Random(s); blind += AddressPool.randomCloudflare(60, r).count { w.mbps(ip(it)) > 10 }
        }
        println("مستكشف الأرقام: ${learned / 12} من 60 · عشوائي: ${blind / 12} من 60")
        assertTrue("$learned / $blind", learned > blind * 5 && learned / 12 >= 30)
    }

    /** العنوان اللي بدأنا منه طلع بطيء: يسيب مكانه ويوصل للسريع لوحده */
    @Test fun leavesASlowCenter() {
        var got = 0
        for (s in 1L..8L) {
            val w = World(s, .15, ip("172.64.0.9")); val c = generateSequence(ip("104.20.0.9")) { it + 4096 }.first { !w.fast24(it) }
            val h = NumberHunt(NumberHunt.ranges(), rnd = Random(s)); h.around(c); got += play(w, 80, h)
        }
        println("بداية بطيئة: ${got / 8} سريع من 80"); assertTrue("$got", got / 8 >= 18)
    }

    @Test fun firstBatchIsAroundTheCenter() {
        val h = NumberHunt(NumberHunt.ranges(), rnd = Random(3)); h.around(ip(center))
        val l = List(12) { h.next()!!.ip }
        assertEquals(ip(center), l[0]); assertEquals(12, l.toSet().size)
        assertEquals(8, l.count { h.ring(it) == Ring.SAME }); assertEquals(4, l.count { h.ring(it) == Ring.NEAR })
        assertTrue(l.all { (it and 255) in 1..254 })
    }

    @Test fun neverRepeatsAndRemembers() {
        val w = World(5, .1, ip(center)); val a = NumberHunt(NumberHunt.ranges(), rnd = Random(1)); a.now = 1_000_000L; a.around(ip(center)); play(w, 60, a)
        val t = a.rows().sumOf { it.tried }
        val b = NumberHunt(NumberHunt.ranges(), rnd = Random(2)).load(a.json(), 2_000_000L)
        assertEquals(t, b.rows().sumOf { it.tried }); assertEquals(a.rows().first().best, b.rows().first().best, .06); assertEquals(a.fastest(), b.fastest())
        // اللي اتجرّب مايتعادش، غير المركز نفسه
        val used = HashSet<Long>(); val c = NumberHunt(NumberHunt.ranges(), rnd = Random(1)); c.around(ip(center))
        repeat(500) { val x = c.next() ?: return@repeat; assertTrue(used.add(x.ip)); c.report(x, if (w.ok(x.ip)) End.GOOD else End.DEAD); if (w.ok(x.ip)) c.speed(x.ip, w.mbps(x.ip)) }
        assertTrue(used.size > 450)
    }

    /** بعد 3 أيام العناوين تتفتح من جديد، والسرعة تلميح ضعيف */
    /** عنوان من بحث فات اتقاس تاني: يتعدّ مرة واحدة، وقياس النهارده هو اللي يكسب */
    @Test fun remeasuredCountsOnce() {
        val a = NumberHunt(NumberHunt.ranges()); val c = ip(center)
        a.speed(c, 20.0); a.speed(c + 1, 12.0); a.speed(c + 2, .4)
        val b = NumberHunt(NumberHunt.ranges()).load(a.json()); b.hint(c, 3.0); b.around(c); b.begin()
        assertEquals(20.0, b.rows().single().best, 0.0)
        val x = b.next()!!; assertEquals(c, x.ip); b.report(x, End.GOOD)
        b.speed(c, 9.0); b.speed(c, 4.0); b.speed(c + 1, 13.0)
        val r = b.rows().single()
        assertEquals(listOf(3, 3, 3, 2), listOf(r.tried, r.reached, r.measured, r.fast)); assertEquals(13.0, r.best, 0.0)
        assertEquals(CfPicker.str(c + 1), r.bestIp)
        b.forget(c + 1); b.rows().single().let { assertEquals(listOf(2, 2, 2, 1), listOf(it.tried, it.reached, it.measured, it.fast)); assertEquals(9.0, it.best, 0.0) }
    }

    @Test fun oldKnowledgeFades() {
        val a = NumberHunt(NumberHunt.ranges(), rnd = Random(1)); a.now = 0L; a.around(ip(center)); play(World(5, .1, ip(center)), 60, a)
        val b = NumberHunt(NumberHunt.ranges()).load(a.json(), 4 * 24 * 3600_000L)
        assertTrue(b.rows().all { it.tried <= 1 }); assertEquals(a.fastest(), b.fastest())
        assertTrue(NumberHunt(NumberHunt.ranges()).load(a.json(), 40 * 24 * 3600_000L).rows().isEmpty())
        assertTrue(NumberHunt(NumberHunt.ranges()).load("خربان").rows().isEmpty())
    }

    @Test fun busyLineIsForgiven() {
        val h = NumberHunt(NumberHunt.ranges(), rnd = Random(1)); h.around(ip(center)); h.begin()
        val l = List(12) { h.next()!! }; l.forEach { h.report(it, End.DEAD) }
        assertEquals(12, h.rows().sumOf { it.tried }); h.forgive(); assertTrue(h.rows().isEmpty())
        h.around(ip(center)); assertEquals(ip(center), h.next()!!.ip)
    }

    @Test fun unmeasuredComeBack() {
        val h = NumberHunt(NumberHunt.ranges(), rnd = Random(1)); h.around(ip(center))
        repeat(12) { h.report(h.next()!!, End.GOOD) }
        h.speed(ip(center), 20.0)
        assertEquals(1, NumberHunt(NumberHunt.ranges()).load(h.json()).rows().sumOf { it.tried })
    }

    @Test fun circlesAndNumbers() {
        val h = NumberHunt(NumberHunt.ranges(), rnd = Random(4)); h.around(ip(center)); play(World(1, .1, ip(center)), 60, h)
        val c = h.circles(); assertEquals(3, c.size); assertEquals(254, c[0].of); assertTrue(c[2].of > 1_000_000)
        assertEquals(h.rows().sumOf { it.tried }, c.sumOf { it.tried }); assertTrue(h.rows().first().net.endsWith(".x"))
        // تنويع: مش كل الشغل في مجموعة واحدة
        assertTrue(h.rows().count { it.fast > 0 } >= 3)
    }

    @Test fun parsesPasted() {
        assertEquals(center, NumberHunt.parse(" $center:443 ")); assertEquals("104.18.15.7", NumberHunt.parse("١٠٤.١٨.١٥.٧"))
        assertNull(NumberHunt.parse("8.8.8.8")); assertNull(NumberHunt.parse("www.google.com")); assertNull(NumberHunt.parse("104.18.15.999"))
    }

    @Test fun patienceFollowsTheLine() {
        assertEquals(950, CfDeep.patience(40)); assertEquals(1600, CfDeep.patience(400)); assertEquals(3000, CfDeep.patience(5000)); assertEquals(3000, CfDeep.patience(null))
    }
}
