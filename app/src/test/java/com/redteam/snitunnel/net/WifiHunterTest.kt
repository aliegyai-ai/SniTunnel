package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.WifiHunterMath.Verdict
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.exp
import kotlin.math.min

/** «صيّاد الواي فاي» على خطوط وهمية مليانة ضوضاء (الوقت وهمي، فالاختبار بيخلص في ثانيتين) */
class WifiHunterTest {

    /** الحقيقة عن طريق واحد: [cap] حد المشغّل للنوع ده (Mbps)، [eff] كفاءة البروتوكول، [free] ميجا بتعدّي قبل الخنق */
    private class Truth(val cap: Double, val rtt: Double, val eff: Double = 0.95, val free: Double = 0.0, val dead: Boolean = false)

    /** خط سرعته بتتهز: ضوضاء مترابطة زمنياً + وقعات مفاجئة لربع السرعة */
    private class Sim(val line: Double, val directCap: Double, val ways: Map<String, Truth>, seed: Long, val noise: Double = 0.25) : WifiProbe {
        val rnd = Random(seed)
        var t = 0.0; var spent = 0L; var x = 0.0; var dipUntil = -1.0; var next = 0.0
        val opened = HashSet<String>()
        private fun cap(): Double {
            while (next <= t) { x = 0.9 * x + 0.44 * noise * rnd.nextGaussian(); next += 100
                if (t > dipUntil && rnd.nextDouble() < 0.004) dipUntil = t + 600 }
            return line * exp(x) * if (t < dipUntil) 0.25 else 1.0
        }
        private fun truth(w: WifiWay) = if (w.id == WifiScore.LINE) Truth(directCap, 45.0, 1.0) else ways.getValue(w.id)
        override val used get() = spent
        override fun now() = t.toLong()
        override suspend fun prepare(ways: List<WifiWay>) = Unit
        override suspend fun line(): List<Pair<String, WifiSample>> =
            listOf("أ" to down(WifiWay(WifiScore.LINE, "", "", 0, ""), 4_000_000, 1500, 4))
        override suspend fun open(w: WifiWay): Double? {
            val k = truth(w)
            if (opened.add(w.id)) t += (if (k.dead) 6000.0 else 900.0) / 6
            return if (k.dead) null else k.rtt * 1.1
        }
        override suspend fun down(w: WifiWay, bytes: Long, maxMs: Long, conns: Int, ping: Boolean): WifiSample {
            val k = truth(w); val rtt = k.rtt * (1 + 0.15 * rnd.nextDouble())
            t += rtt * if (conns == 1) 1 else 4
            var win = conns * 14480.0 * 8 / 1000 / rtt   // Mbps في أول رحلة
            val t0 = t; var got = 0.0; val pts = ArrayList<Pair<Long, Long>>()
            while (got < bytes && t - t0 < maxMs) {
                val lim = min(cap() * k.eff, if (got < k.free * 1e6) 1e9 else k.cap)
                got += min(win, lim) * 1000 / 8 * 5; t += 5.0
                win = min(win * Math.pow(2.0, 5 / rtt), 4000.0)
                pts += (t * 1e6).toLong() to min(got, bytes.toDouble()).toLong()
            }
            spent += got.toLong()
            return WifiSample(WifiHunterMath.tailMbps(pts, (t * 1e6).toLong()), rtt * 4, rtt * 4.5, got.toLong())
        }
        override suspend fun up(w: WifiWay, bytes: Long, maxMs: Long) = 1.0
        override fun close(w: WifiWay) { opened -= w.id }
        /** زمن الصفحة الحقيقي على متوسط الخط */
        fun page(id: String): Double { val k = ways.getValue(id); return if (k.dead) Double.POSITIVE_INFINITY else WifiHunterMath.pageMs(k.rtt * 4, k.rtt * 4.5, min(line * k.eff, k.cap)) }
    }

    private val names = (1..14).map { "site$it.com" }
    private val ways = names.map { WifiWay("r:$it", "Reality", it, 443, it) } + names.map { WifiWay("h:$it", "Hysteria2", it, 443, it) } +
        names.take(5).map { WifiWay("a:$it", "AmneziaWG", it, 0, it, solo = true) } + (1..12).map { WifiWay("c:$it", "Cloudflare", "104.16.0.$it", 443, "$it") }

    private fun world(kind: String, line: Double, r: Random): Map<String, Truth> {
        val lucky = names.shuffled(r).take(2).toSet(); val slow = 1.5 + r.nextDouble() * 2.5
        return ways.associate { w ->
            val udp = w.family == "Hysteria2" || w.family == "AmneziaWG"
            val rtt = 80 + 40 * r.nextDouble() + if (w.family == "Cloudflare") 60 else 0
            val cfCap = if (w.family == "Cloudflare") line * (0.1 + 0.8 * r.nextDouble()) else 1e9
            w.id to when (kind) {
                "names" -> Truth(if (w.site in lucky) 1e9 else slow, rtt, if (udp) 0.93 else 0.88)
                "udp" -> Truth(if (udp) slow else cfCap, rtt, 0.9)
                "loss" -> Truth(cfCap, rtt, if (udp) 0.9 else 0.35 + 0.15 * r.nextDouble())
                "burst" -> Truth(if (w.site in lucky) 1e9 else slow, rtt, 0.9, free = if (w.site in lucky) 0.0 else 0.4)
                "cf" -> Truth(if (w.family == "Cloudflare" && w.id == "c:${1 + (slow * 4).toInt() % 12}") 1e9 else slow, rtt, 0.9)
                else -> Truth(cfCap, rtt, if (udp) 0.93 else 0.9)
            }.let { if (r.nextInt(12) == 0 && w.site !in lucky) Truth(0.0, it.rtt, dead = true) else it }
        }
    }

    @Test fun findsFastWayOnNoisyLines() {
        val out = StringBuilder()
        for (kind in listOf("names", "udp", "loss", "burst", "cf", "same")) for (line in listOf(4.0, 12.0, 40.0)) {
            val n = 60; var good = 0; var ms = 0L; var mb = 0.0; val regret = ArrayList<Double>(); val old = ArrayList<Double>()
            for (i in 0 until n) {
                val r = Random(1000L * i + line.toLong() + kind.hashCode()); val w = world(kind, line, r)
                val sim = Sim(line, line, w, i * 7L + 3)
                val o = runBlocking { WifiHunterRace(sim, ways).run() }
                val best = ways.minOf { sim.page(it.id) }
                val x = o.best?.let { sim.page(it.way.id) / best } ?: 99.0
                regret += x; if (x <= 1.15) good++
                if (x > 1.5 && System.getProperty("wf") == "why") { val b = ways.minBy { sim.page(it.id) }
                    println("$kind $line #$i x=$x pick=${o.best?.way?.id} ${o.best?.runs} best=${b.id} -> ${o.scores.firstOrNull { it.way.id == b.id }} n=${o.scores.size} line=${o.line.mbps} ms=${o.ms}") }
                ms += o.ms; mb += o.bytes / 1e6
                // الصيّاد القديم: أول طريق شغّال بأقل زمن رد، من غير قياس سرعة
                old += sim.page(ways.filter { !w.getValue(it.id).dead }.take(8).minBy { w.getValue(it.id).rtt }.id) / best
            }
            out.append(String.format(java.util.Locale.US, "%-6s line %4.0f: right %3d%%  page/best p50 %.2f p90 %.2f max %.2f | %3ds %4.0f MB | old p50 %.2f\n",
                kind, line, good * 100 / n, WifiHunterMath.median(regret), regret.sorted()[n * 9 / 10], regret.max(), ms / n / 1000, mb / n, WifiHunterMath.median(old)))
            assertTrue("$kind $line: $good/$n\n$out", good >= n * 0.8)
        }
        println(out)
    }

    // ---------- الحسابات ----------

    @Test fun tailIgnoresBothSlowStartAndBurst() {
        fun pts(vararg rate: Double) = ArrayList<Pair<Long, Long>>().also { l -> var b = 0.0; rate.forEachIndexed { i, r -> b += r * 1e6 / 8 * 0.01; l += (i + 1) * 10_000_000L to b.toLong() } }
        // بداية TCP البطيئة: 20 ميجا فعلاً، وأول 200 ملي أبطأ بكتير
        val slowStart = pts(*DoubleArray(80) { if (it < 20) 1.0 + it / 2 else 20.0 })
        assertEquals(20.0, WifiHunterMath.tailMbps(slowStart, slowStart.last().first), 1.5)
        // المشغّل بيسيب أول 150 كيلو بسرعة 40 وبعدين 2: المتوسط بيجامله، والآخر لأ
        val burst = pts(*DoubleArray(100) { if (it < 3) 40.0 else 2.0 })
        assertEquals(2.0, WifiHunterMath.tailMbps(burst, burst.last().first), 0.3)
        // وقف في النص: الوقت الضايع محسوب عليه
        assertTrue(WifiHunterMath.tailMbps(slowStart, slowStart.last().first + 2_000_000_000L) < 6)
        assertEquals(0.0, WifiHunterMath.tailMbps(emptyList(), 5), 0.0)
    }

    private fun sc(f: String, id: String, mbps: Double, resp: Double = 300.0, stage: Int = 3) = WifiScore(WifiWay(id, f, id, 443, id), stage, mbps, resp)

    /** زر الاتصال على الواي فاي: يستنى 3 طرق يفتحوا ويتصل بالأسرع فتحاً — ومش AmneziaWG (لسه هيتقاس بنفس المفتاح) */
    @Test fun buttonConnectsWithTheFirstGoodWay() {
        val awg = WifiScore(WifiWay("W", "awg", "W", 443, "W", solo = true), 3, 20.0, 50.0)
        val two = listOf(sc("A", "a", 5.0, 300.0), sc("B", "b", 5.0, 200.0))
        assertNull(WifiHunter.firstWay(two)); assertNull(WifiHunter.firstWay(two + awg))
        assertNull(WifiHunter.firstWay(two + sc("C", "c", 0.0, 100.0)))
        assertNull("الخط نفسه مش طريق نتصل بيه", WifiHunter.firstWay(two + sc(WifiScore.LINE, "line", 30.0, 20.0)))
        assertEquals("b", WifiHunter.firstWay(two + awg + sc("C", "c", 4.0, 250.0))?.way?.id)
    }

    @Test fun honestVerdicts() {
        fun v(way: Double, line: Double) = WifiHunterMath.verdict(sc("A", "a", way), sc("L", "line", line, 100.0))
        assertEquals(Verdict.FASTER, v(18.0, 4.0))
        assertEquals(Verdict.LINE_SLOW, v(2.0, 2.1))
        assertEquals("قياس واحد للخط طلع قليل بالصدفة", Verdict.LINE_SLOW, WifiHunterMath.verdict(sc("A", "a", 2.1), sc("L", "line", 1.5, 900.0), 1.9))
        assertEquals(Verdict.FULL_SPEED, v(23.0, 24.0))
        assertEquals(Verdict.PARTIAL, v(18.0, 24.0))
        assertEquals(Verdict.DIRECT, v(5.0, 24.0))
        assertEquals(Verdict.NONE, WifiHunterMath.verdict(null, sc("L", "line", 20.0)))
        assertEquals("ولا طريق ولا خط = مفيش إنترنت، مش حجب", Verdict.OFFLINE, WifiHunterMath.verdict(null, sc("L", "line", 0.0)))
        assertEquals("الخط مااتقاسش = مانقولش «أسرع من المباشر»", Verdict.ONLY, WifiHunterMath.verdict(sc("A", "a", 9.0), sc("L", "line", 0.0)))
        assertTrue("خط بطيء مايوقّفش البحث: يمكن فيه اسم مش مخنوق", !WifiHunterMath.enough(3.0, 3.0))
        assertTrue(WifiHunterMath.enough(23.0, 25.0))
    }

    @Test fun slowLineIsRecognisedOnlyWhenNothingStandsOut() {
        val l = (1..30).map { sc(if (it % 2 == 0) "A" else "B", "s$it", 1.8 + it % 5 / 10.0, stage = 1) }
        assertTrue(WifiHunterMath.sameAsLine(l, 2.0))
        assertTrue("واحد أسرع بوضوح = نكمّل بحث", !WifiHunterMath.sameAsLine(l + sc("A", "fast", 6.0, stage = 1), 2.0))
        assertTrue("الطرق كلها أبطأ من الخط = مش الخط", !WifiHunterMath.sameAsLine(l, 20.0))
        assertTrue(!WifiHunterMath.sameAsLine(l.take(10), 2.0))
    }

    @Test fun keepsEveryFamilyAndKnownWays() {
        val l = (1..9).map { sc("A", "a$it", 20.0 - it / 10.0, stage = 1) } + sc("B", "b", 12.0, stage = 1) + sc("C", "c", 1.0, stage = 1) + sc("A", "old", 3.0, stage = 1) + sc("D", "dead", 0.0)
        val k = WifiHunterMath.keep(l, 5, 2, always = setOf("old")).map { it.way.id }
        assertEquals("a1", k.first())
        assertTrue("$k", "b" in k && "old" in k && "dead" !in k && k.size == 5)
    }

    // ---------- الخطة ----------

    private val bases = listOf(
        ServerProfile(id = "1", name = "r", protocol = ProtocolType.VLESS, vServer = "198.18.0.9", vPort = 443, vSecurity = "reality", vSni = "www.youtube.com", vNetwork = "tcp"),
        ServerProfile(id = "2", name = "h", protocol = ProtocolType.HYSTERIA2, hyServer = "198.18.0.9", hyPassword = "x", hyHop = "20000-30000"),
        ServerProfile(id = "3", name = "a", protocol = ProtocolType.AMNEZIAWG, awgEndpoint = "198.18.0.9:51820"),
        ServerProfile(id = "4", name = "w", protocol = ProtocolType.TROJAN, vServer = "auto", vPort = 443, vSecurity = "tls", vNetwork = "ws"),
        ServerProfile(id = "5", name = "x", protocol = ProtocolType.VLESS, vServer = "auto", vPort = 443, vSecurity = "tls", vNetwork = "xhttp"))

    @Test fun planCoversEverythingAndSurvivesSaving() {
        val items = WifiHunterPlan.build(bases, listOf("104.16.0.1", "172.67.0.1"), listOf("my.example.com"))
        assertEquals(setOf("Reality", "Hysteria2", "AmneziaWG", "Cloudflare"), items.map { it.way.family }.toSet())
        assertTrue("${items.size}", items.size in 35..60)
        assertTrue(items.any { it.profile.hySni == "my.example.com" })
        assertTrue("Reality بأسماء الخادم بس", items.filter { it.way.family == "Reality" }.all { it.way.site in YtNames.ALL })
        assertTrue("تنقّل المنافذ موجود مرة واحدة", items.count { it.profile.protocol.isHysteria && it.profile.hyHop.isNotBlank() } == 1)
        // الاسم المحفوظ لوحده كفاية يرجّع نفس الإعداد بالظبط
        for (i in items) { val b = WifiHunterPlan.of(i.way.id, bases)!!; assertEquals(i.profile, b.profile); assertEquals(i.way, b.way) }
        assertEquals(null, WifiHunterPlan.of("a|x.com", bases.filter { !it.protocol.isAwg }))
    }

    @Test fun crossJoinsBestNameWithBestPort() {
        val items = WifiHunterPlan.build(bases, listOf("104.16.0.1", "172.67.0.1"))
        fun s(id: String, m: Double) = WifiScore(items.first { it.way.id == id }.way, 1, m, 300.0)
        val x = WifiHunterPlan.cross(listOf(s("h|fast.com|443", 20.0), s("h|www.youtube.com|53", 18.0), s("r|www.google.com|443", 9.0), s("c|VLESS XHTTP|172.67.0.1|443", 5.0)), items)
        assertTrue("${x.map { it.way.id }}", x.any { it.way.id == "h|fast.com|53" && it.profile.hyPort == 53 && it.profile.hySni == "fast.com" })
        assertTrue(x.none { n -> items.any { it.way.id == n.way.id } })
    }

    @Test fun quickCheckIsCheap() {
        val w = ways.associate { it.id to Truth(1e9, 90.0) }
        val sim = Sim(15.0, 15.0, w, 5)
        val some = ways.take(4)
        val o = runBlocking { WifiHunterRace(sim, some, some.map { it.id }.toSet(), maxBytes = 40_000_000).run() }
        assertTrue("${o.ms} ${o.bytes}", o.best != null && o.ms < 35_000 && o.bytes < 40_000_000)
    }
}
