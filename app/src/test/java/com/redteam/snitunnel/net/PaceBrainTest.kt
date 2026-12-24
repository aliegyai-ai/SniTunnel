package com.redteam.snitunnel.net

import org.junit.Assert.*
import org.junit.Test

/** «منظّم الرفع» على خط بسيط: رفع بياخد كل اللي يتاح، وراوتر بيكوّم لحد [buf] مللي ثانية */
class PaceBrainTest {
    /** [cap] سعة الرفع بايت/ث، [down] تنزيل شغّال، [downQueue] تأخير سببه التنزيل نفسه */
    private inner class Line(var cap: Double, val rtt: Int = 60, val buf: Double = 1500.0, var down: Double = 0.0, var downQueue: Int = 0, val blind: Boolean = false) {
        var t = 1000L; var wire = 0.0; var up = 0.0; var waits = 0L; var dl = 0.0; var q = 0.0
        var want = Double.MAX_VALUE
        fun run(b: PaceBrain, ms: Long, each: (Int, Double) -> Unit = { _, _ -> }) {
            val end = t + ms
            var r = b.rate
            while (t < end) {
                val dt = PaceLoop.STEP / 1000.0
                // من غير حد: TCP بيملا الراوتر لحد آخره وبعدها يمشي بسرعة الخط
                val room = cap * buf / 1000 - q + cap * dt
                val limit = if (r > 0) r * dt else Double.MAX_VALUE
                val sent = minOf(limit, room, want * dt)
                if (r > 0 && want * dt > limit) waits += 3
                q = (q + sent - cap * dt).coerceAtLeast(0.0); up += sent; wire += sent * 1.05; dl += down * dt; t += PaceLoop.STEP
                val delay = rtt + (q / cap * 1000).toInt() + downQueue
                each(delay, r)
                r = b.tick(PaceBrain.In(t, wire.toLong(), up.toLong(), waits, dl.toLong(), if (blind) -1 else delay))
            }
        }
    }

    @Test fun findsEveryLine() {
        for (mbps in listOf(0.5, 1.0, 2.0, 8.0, 40.0)) {
            val l = Line(mbps * 125_000); val b = PaceBrain()
            l.want = 0.0; l.run(b, 1500); l.want = Double.MAX_VALUE
            l.run(b, 15_000)
            val d = ArrayList<Int>(); val u0 = l.up; val t0 = l.t
            l.run(b, 30_000) { x, _ -> d += x }
            val got = (l.up - u0) * 8000 / (l.t - t0) / 1e6
            d.sort()
            assertTrue("$mbps: زمن الرد ${d[d.size * 9 / 10]}", d[d.size * 9 / 10] < 60 + 260)
            assertTrue("$mbps: نص الوقت ${d[d.size / 2]}", d[d.size / 2] < 60 + 110)
            assertTrue("$mbps: الرفع خد $got", got > mbps * .6)
        }
    }

    @Test fun withoutItTheLineIsFull() {
        val l = Line(250_000.0); val d = ArrayList<Int>()
        val b = PaceBrain(); l.run(b, 0); repeat(80) { val room = l.cap * 1.5 - l.q + l.cap * .25; l.q = (l.q + room - l.cap * .25); d += 60 + (l.q / l.cap * 1000).toInt() }
        assertTrue(d.last() > 1400)
    }

    @Test fun rememberedRateStartsRight() {
        val l = Line(250_000.0); val b = PaceBrain(190_000.0, 60); var worst = 0
        l.run(b, 10_000) { d, _ -> worst = maxOf(worst, d) }
        assertTrue("$worst", worst < 60 + 150)
        assertTrue(b.steady > 150_000)
    }

    @Test fun lineGetsSlowerThenFaster() {
        val l = Line(1_000_000.0); val b = PaceBrain()
        l.run(b, 15_000); l.cap = 200_000.0; l.run(b, 20_000)
        assertTrue("${b.rate}", b.rate < 230_000)
        val d = ArrayList<Int>(); l.run(b, 10_000) { x, _ -> d += x }; d.sort(); assertTrue("${d[d.size / 2]}", d[d.size / 2] < 180)
        l.cap = 1_000_000.0; l.run(b, 60_000); assertTrue("${b.rate}", b.rate > 500_000)
    }

    /** التنزيل هو اللي زاحم: الرفع مايتخنقش بسببه */
    @Test fun uploadIsNotBlamedForDownload() {
        val l = Line(1_000_000.0); val b = PaceBrain(); l.want = 300_000.0
        l.run(b, 10_000); l.down = 2_500_000.0; l.downQueue = 400
        l.run(b, 15_000); val u0 = l.up; val t0 = l.t; l.run(b, 60_000)
        assertTrue("${(l.up - u0) * 1000 / (l.t - t0)}", (l.up - u0) * 1000 / (l.t - t0) > 200_000)
    }

    /** زمن الرد مش بيتقاس ← من غير أي حد */
    @Test fun blindMeansOff() {
        val l = Line(250_000.0, blind = true); val b = PaceBrain(); l.run(b, 8_000)
        assertEquals(PaceBrain.St.OFF, b.state); assertEquals(0.0, b.tick(PaceBrain.In(l.t + 250, l.wire.toLong(), l.up.toLong(), 0, 0, -1)), 0.0)
    }

    @Test fun neverBelowFloor() {
        val l = Line(4_000.0); val b = PaceBrain(); l.run(b, 60_000) { _, r -> assertTrue("$r", r == 0.0 || r >= PaceBrain.FLOOR * .7) }
    }
}
