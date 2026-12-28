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

/** «مستكشف الواي فاي» على خطوط وهمية مليانة ضوضاء (الوقت وهمي، فالاختبار بيخلص في ثانيتين) */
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
        override fun retire(ways: List<WifiWay>) { ways.forEach { opened -= it.id } }
        /** السرعة الحقيقية على متوسط الخط، بعد أي «أول شوية سريعين» */
        fun real(id: String): Double { val k = ways.getValue(id); return if (k.dead) 0.0 else min(line * k.eff, k.cap) }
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
                // مستكشف المسارات القديم: أول طريق شغّال بأقل زمن رد، من غير قياس سرعة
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

    // ---------- 2.99.56: البحث العميق ----------

    /** عالم فيه سبب واحد أو اتنين للبطء: الاسم، أو المنفذ، أو Hysteria2 كله. [free] = كام ميجا بتعدّي قبل الخنق */
    private fun deepWorld(kind: String, line: Double, pool: List<WifiWay>, r: Random): Map<String, Truth> {
        val sites = pool.map { it.site }.distinct(); val ports = pool.filter { it.family == "Hysteria2" }.map { it.port }.distinct()
        val fastSites = sites.shuffled(r).take(maxOf(2, sites.size / 6)).toSet(); val fastPorts = ports.shuffled(r).take(3).toSet()
        val slow = 0.15 + 0.45 * r.nextDouble()
        return pool.associate { w ->
            val udp = w.family == "Hysteria2" || w.family == "AmneziaWG"
            val good = when (kind) {
                "names" -> w.site in fastSites
                "ports" -> w.port in fastPorts || !udp && r.nextBoolean()
                "both" -> w.site in fastSites && (w.port in fastPorts || w.family == "AmneziaWG")
                "udp" -> !udp
                else -> true
            }
            w.id to Truth(if (good) 1e9 else slow, 75 + 40 * r.nextDouble(), 0.9, free = if (good) 0.0 else 0.15, dead = r.nextInt(15) == 0)
        }
    }

    private val rich = bases.map { if (it.protocol.isHysteria) it.copy(hyHop = "20000-40000") else it }
    private val udpOnly = rich.filter { it.protocol.isHysteria || it.protocol.isAwg }

    private fun deep(line: Double, kind: String, seed: Long, onlyUdp: Boolean, goal: Int, mb: Long, min: Int, quit: () -> Boolean = { false }): Triple<WifiHunterRace.Outcome, Sim, List<WifiWay>> {
        val ips = (1..20).map { "104.16.0.$it" }
        val pool = WifiHunterPlan.pool(if (onlyUdp) udpOnly else rich, ips).map { it.way }
        val first = (if (onlyUdp) WifiHunterPlan.buildUdp(udpOnly) else WifiHunterPlan.build(rich, ips)).map { it.way }
        val control = if (onlyUdp) WifiHunterPlan.build(rich, ips).map { it.way }.filter { it.family == "Reality" || it.family == "Cloudflare" }.distinctBy { it.family } else emptyList()
        val all = (pool + first + control).distinctBy { it.id }
        val sim = Sim(line, line, deepWorld(kind, line, all, Random(seed * 31 + kind.hashCode())), seed)
        val o = runBlocking { WifiHunterRace(sim, first, deep = WifiHunterRace.Deep(pool, goal, mb * 1_000_000, min * 60_000L, 60, control), quit = quit).run() }
        return Triple(o, sim, all)
    }

    @Test fun deepSearchCollectsOnlyWaysThatReachTheLimit() {
        val out = StringBuilder(); val fail = ArrayList<String>()
        for (only in listOf(false, true)) for (kind in listOf("names", "ports", "both", "same")) for (line in listOf(12.0, 40.0)) {
            var ok = 0; var bad = 0; var ms = 0L; var mb = 0.0; var tried = 0; val n = 20; var few = 0; var share = 0.0; var top = 0
            for (i in 0 until n) {
                val (o, sim, all) = deep(line, kind, i * 13L + 5, only, 20, 300, WifiHunter.Depth.DEEP.min)
                val got = o.scores.filter { it.accepted }
                val b = got.count { sim.real(it.way.id) < 0.8 }; bad += b; ok += got.size - b; ms += o.ms; mb += o.bytes / 1e6; tried += o.tried
                if (got.size < 15) few++
                share += all.count { sim.real(it.id) >= 1 } * 1.0 / all.size
                if (sim.real(o.best!!.way.id) >= 1) top++
                assertTrue("$kind $line: ${o.bytes}", o.bytes <= 310_000_000)
            }
            out.append(String.format(java.util.Locale.US, "%-4s %-6s line %4.0f: accepted %.1f (wrong %.2f) of %.0f tried, %2.0f%% of all are fast | %3ds %4.0f MB | <15: %d | best fast %d/%d\n",
                if (only) "udp" else "all", kind, line, ok * 1.0 / n, bad * 1.0 / n, tried * 1.0 / n, share * 100 / n, ms / n / 1000, mb / n, few, top, n))
            // «both»: 4% بس من الطرق كويسة، فالوقت ممكن يخلص قبل العدد
            val hard = kind == "both"
            if (!(bad <= n * 0.6 && ok >= n * (if (hard) 12 else 14) && few <= n / (if (hard) 2 else 5))) fail += "$only $kind $line"
        }
        println(out); assertTrue("$fail\n$out", fail.isEmpty())
    }

    /** الشبكة بتهدّي Hysteria2 وAmneziaWG بكل اسم ومنفذ: ولا طريق مقبول، والطريق التاني بيوضّح إن العيب في UDP مش في الخادم */
    @Test fun saysWhenTheNetworkSlowsAllUdp() {
        for (i in 1L..8L) {
            val (o, _, _) = deep(30.0, "udp", i, true, 20, 300, 8)
            assertTrue("${o.scores.filter { it.accepted }}", o.scores.count { it.accepted } == 0)
            assertTrue("${o.control}", o.control!!.mbps >= 5)
            assertTrue("صبر محدود: ${o.tried} ${o.bytes}", o.tried in 60..140 && o.bytes < 200_000_000)
        }
        // الخط نفسه 0.6 ميجا: ولا طريق يقدر يوصل 1
        val (slow, _, _) = deep(0.6, "same", 4, false, 20, 300, 8)
        assertEquals(0, slow.scores.count { it.accepted }); assertTrue(slow.best != null)
    }

    @Test fun stoppingKeepsWhatWasFound() {
        var asked = 0
        val (o, _, _) = deep(40.0, "names", 3, false, 60, 1000, 30) { ++asked > 260 }
        val n = o.scores.count { it.accepted }
        assertTrue("$n", n in 1..59); assertTrue(o.best != null)
        assertTrue("سرعتهم مع بعض: ${o.together}", o.together > 0)
    }

    @Test fun brainBlamesTheRightCause() {
        val pool = WifiHunterPlan.pool(udpOnly, emptyList()).map { it.way }.filter { it.family == "Hysteria2" }
        fun w(n: String, p: Int) = pool.first { it.site == n && it.port == p }
        val b = WifiHunterBrain(pool)
        b.learn(w("fast.com", 53), true)
        // fast.com بريء، فالذنب على 443
        listOf("fast.com", "www.google.com", "www.apple.com").forEach { b.learn(w(it, 443), false) }
        assertTrue(b.chance(w("www.tiktok.com", 53)) > 2 * b.chance(w("www.tiktok.com", 443)))
        assertTrue(b.chance(w("fast.com", 80)) > b.chance(w("fast.com", 443)))
        val next = b.next(8, listOf(w("fast.com", 53)))
        assertTrue("$next", next.none { it.port == 443 } && next.map { it.port }.distinct().size >= 5 && next.map { it.site }.distinct().size >= 5)
        assertEquals(8, next.distinctBy { it.id }.size); assertTrue(b.next(5000, emptyList()).none { it in next })
    }

    @Test fun backupsAreDifferentFromEachOther() {
        fun h(site: String, port: Int, m: Double, st: Int = 2) = WifiScore(WifiWay("h|$site|$port", "Hysteria2", site, port, ""), st, m, 300.0)
        val best = h("a.com", 443, 30.0, 3)
        val rows = listOf(best, h("b.com", 443, 28.0), h("a.com", 53, 26.0), h("c.com", 27015, 9.0), h("d.com", 443, 0.8), h("e.com", 53, 40.0, 1),
            WifiScore(WifiWay("a|x.com", "AmneziaWG", "x.com", 0, "", solo = true), 2, 7.0, 300.0))
        val l = WifiHunterMath.backups(rows, 4).map { it.way.id }
        assertEquals(best.way.id, l[0]); assertEquals("a|x.com", l[1]); assertEquals("h|c.com|27015", l[2])
        assertTrue("أقل من الحد أو عيّنة صغيرة بس = مش مقبول", WifiHunterMath.backups(rows, 9).none { it.way.site == "d.com" || it.way.site == "e.com" })
    }

    /** 2.99.61 (علي: «هل كل مرة بيعيد من نفس المكان؟»): 4 بحثات ورا بعض على نفس الشبكة — كل واحد طرق جديدة، ومن غير البطيء اللي اتعرف */
    @Test fun everySearchBringsNewWays() {
        val out = StringBuilder()
        for (kind in listOf("names", "ports", "both")) {
            val more = (1..60).map { "site$it.example.com" }
            val all = WifiHunterPlan.pool(udpOnly, emptyList(), spare = more)
            val world = deepWorld(kind, 30.0, all.map { it.way }, Random(kind.hashCode() * 7L))
            var book = emptyList<SpeedBook.Entry>(); val have = LinkedHashSet<String>(); var again = 0; var tried = 0; val news = ArrayList<Int>()
            for (n in 0 until 4) {
                val t = n * 3600_000L + 1
                val slow = SpeedBook.slow(book, t); val seen = SpeedBook.seen(book, t)
                val spare = WifiHunterPlan.spare(udpOnly, emptyList(), seen, more)
                assertEquals("أول بحث بالأسماء المختارة بس", n > 0, spare.isNotEmpty())
                val first = WifiHunterPlan.fresh(WifiHunterPlan.buildUdp(udpOnly, seen = seen, spare = spare), slow, 16).map { it.way }
                val pool = WifiHunterPlan.fresh(WifiHunterPlan.pool(udpOnly, emptyList(), spare = spare).filter { it.way.id !in have }, slow, 60).map { it.way }
                if (n == 1) assertTrue("أسماء جديدة في أول السباق", first.count { it.site !in seen } >= 10)
                val o = runBlocking { WifiHunterRace(Sim(30.0, 30.0, world, n + 3L), first, deep = WifiHunterRace.Deep(pool, 20, 300_000_000, 8 * 60_000L, 60)).run() }
                val got = o.scores.filter { it.accepted }.map { it.way.id }
                again += o.scores.count { it.way.id in slow }; tried += o.tried; news += got.count { it !in have }
                have += got
                book = SpeedBook.merge(book, SpeedBook.of(o.scores, t, 30.0), t)
            }
            out.append("$kind: new each time $news, slow repeated $again of $tried\n")
            assertTrue("$out", news.all { it >= 5 }); assertTrue("$out", again <= tried / 20)
        }
        println(out)
    }

    @Test fun skippedWaysComeBackWhenNothingElseIsLeft() {
        val l = WifiHunterPlan.buildUdp(udpOnly); val slow = l.withIndex().associate { (i, x) -> x.way.id to 1000L - i }
        assertEquals(16, WifiHunterPlan.fresh(l, slow, 16).size)
        assertEquals("الأقدم قياساً الأول", l.last().way.id, WifiHunterPlan.fresh(l, slow, 1).single().way.id)
        assertEquals(l.map { it.way.id }, WifiHunterPlan.fresh(l, emptyMap(), 16).map { it.way.id })
    }

    @Test fun udpPlanSeesEveryPortAndNameEarly() {
        val l = WifiHunterPlan.buildUdp(udpOnly, listOf("my.example.com"))
        assertEquals(setOf("Hysteria2", "AmneziaWG"), l.map { it.way.family }.toSet())
        val hy = l.filter { it.way.family == "Hysteria2" }
        assertEquals("كل طريق باسم مختلف", hy.size, hy.map { it.way.site }.distinct().size)
        assertTrue("${hy.map { it.way.port }}", hy.map { it.way.port }.distinct().size >= 9 && hy.map { it.way.port }.containsAll(listOf(443, 53, 80, 8080, 0)))
        assertTrue("الاسم المكتوب في الطريقة وأسماء علي الأول", hy.take(2).any { it.way.site == "my.example.com" })
        val pool = WifiHunterPlan.pool(rich, listOf("104.16.0.1", "172.67.0.1"), listOf("my.example.com"))
        assertTrue("${pool.size}", pool.size > 500); assertTrue(pool.map { it.way.id }.containsAll(l.map { it.way.id }))
        for (i in l + pool.filterIndexed { k, _ -> k % 17 == 0 }) { val b = WifiHunterPlan.of(i.way.id, rich)!!; assertEquals(i.profile, b.profile); assertEquals(i.way, b.way) }
        // من غير تنقّل منافذ على الخادم: ولا منفذ من المدى
        val bare = WifiHunterPlan.pool(bases.map { it.copy(hyHop = "") }, emptyList()).map { it.way.port }.toSet()
        assertTrue("$bare", bare.none { it >= 20000 })
        assertTrue(WifiHunterPlan.rangePorts("30000-30100").let { r -> r.size == 8 && r.all { it in 30000..30100 } })
    }

    private fun ok(id: String, m: Double = 20.0, at: Long = 0, stage: Int = 2, fails: Int = 0) =
        WifiScore(WifiWay("h|$id|443", "Hysteria2", id, 443, id), stage, m, 300.0, at = at, fails = fails)

    @Test fun backupListGrowsAndForgetsWhatFailed() {
        val day = 24 * 3600_000L; val now = 100 * day
        val before = listOf(ok("a", at = now - day), ok("b", at = now - 2 * day), ok("old", at = now - 9 * day), ok("slow", 0.6, at = now - day), ok("c", at = now - day, fails = 1))
        // الجولة دي: x كسب، a اتقاس تاني، وb اتجرّب ووقع
        val r = WifiHunter.merge(listOf(ok("x", 30.0, stage = 3), ok("a", 15.0), ok("y", 0.7)), before, setOf("h|x|443", "h|a|443", "h|y|443", "h|b|443"), now)
        assertEquals(listOf("x", "a", "c", "y"), r.map { it.way.site })
        assertEquals("القديم بوقته، والجديد بوقت دلوقتي", listOf(now, now, now - day, now), r.map { it.at })
        // ولا طريق وصل 5: الأسرع بيفضل الأول برضه
        assertEquals(listOf("z", "a"), WifiHunter.merge(listOf(ok("z", 0.9, stage = 3)), before.take(1), setOf("h|z|443"), now).map { it.way.site })
    }

    @Test fun failedWayGoesLastThenDisappears() {
        val rows = listOf(ok("a", 30.0), ok("b"), ok("c"))
        fun ids(l: List<WifiScore>) = l.map { it.way.site }
        val one = WifiHunter.demote(rows, setOf("h|a|443"), "h|c|443")
        assertEquals("اللي فتح بقى الأول، واللي وقع بقى الأخير", listOf("c", "b", "a"), ids(one))
        assertEquals(listOf("c", "b"), ids(WifiHunter.demote(one, setOf("h|a|443"), null)))
        assertEquals("ولا طريق محفوظ تاني نافع = قياس جديد", emptyList<String>(), ids(WifiHunter.demote(listOf(ok("a")), setOf("h|a|443"), null)))
        assertEquals("التاني كان في النهائي وقريب منه", listOf("n"), ids(WifiHunter.demote(listOf(ok("m", 0.9, stage = 3), ok("n", 0.8, stage = 3)), setOf("h|m|443"), null)))
        assertEquals(emptyList<String>(), ids(WifiHunter.demote(listOf(ok("m", 0.9, stage = 3), ok("n", 0.1, stage = 3)), setOf("h|m|443"), null)))
    }

    @Test fun noteIsHonestWhenNothingReachesTheLimit() {
        fun st(line: Double, udp: Boolean, c: WifiScore?, rows: List<WifiScore> = listOf(ok("a", 0.5, stage = 3))) = WifiHunter.State(at = 1, verdict = Verdict.DIRECT, line = sc("L", "line", line),
            rows = rows, best = rows.firstOrNull(), udpOnly = udp, control = c, tried = 64)
        val r = WifiScore(WifiWay("r|x|443", "Reality", "x", 443, "Reality · x"), 2, 22.0, 300.0)
        assertTrue(WifiHunter.note(st(0.7, true, r)).contains("سرعة الخط المباشر نفسه الآن 0.7"))
        assertTrue(WifiHunter.note(st(30.0, true, r)).contains("Reality إلى 22.0 Mbps"))
        assertTrue(WifiHunter.note(st(30.0, true, r.copy(mbps = 0.4))).contains("بين الشبكة والخادم"))
        assertTrue(WifiHunter.note(st(30.0, false, null)).contains("30.0 Mbps"))
        assertEquals("", WifiHunter.note(st(30.0, true, null, listOf(ok("a")))))
        assertTrue(WifiHunter.headline(st(30.0, true, null, emptyList()).copy(verdict = Verdict.NONE)).startsWith("لم يفتح Hysteria2"))
    }

    // ---------- 2.99.63: «مستكشف العناوين» (problems.md #125) ----------

    /** عناوين Cloudflare وهمية: تلتهم بطيء، والباقي من 1.5 لحد سرعة الخط. وكل نوع له كفاءته */
    private class Cloud(val r: Random) {
        val cap = HashMap<String, Double>(); private var n = 0
        fun sweep(k: Int, skip: Set<String>): List<Pair<String, Int>> = List(k) {
            var ip: String; do { ip = "104.${16 + r.nextInt(8)}.${n / 2 % 250}.${10 + r.nextInt(200)}"; n++ } while (ip in cap || ip in skip)
            cap[ip] = if (r.nextInt(3) == 0) 0.2 + 0.3 * r.nextDouble() else 1.6 + 14 * r.nextDouble() * r.nextDouble()
            ip to 443
        }
    }

    /** بحثات ورا بعض على نفس الشبكة: كل واحد لازم يجيب عدد **عناوين** جديدة، ومايعدّش نفس العنوان مرتين */
    @Test fun addressHunterFindsManyDifferentAddresses() {
        val out = StringBuilder()
        for (line in listOf(6.0, 20.0, 60.0)) for (d in WifiHunter.Depth.entries) {
            val n = 8; var min = 999; var bad = 0; var ms = 0L; var mb = 0.0; var twice = 0; var four = 0
            for (i in 0 until n) {
                val cloud = Cloud(Random(i * 77L + d.ordinal)); val had = HashSet<String>(); var rows = emptyList<WifiScore>()
                for (turn in 0..1) {
                    val hit = cloud.sweep(d.goal + 8, had)
                    val first = WifiHunterPlan.buildAddr(rich, hit).map { it.way }
                    val world = HashMap<String, Truth>()
                    fun know(l: List<WifiWay>) = l.forEach { w -> world.getOrPut(w.id) {
                        if (w.family == "Cloudflare") Truth(cloud.cap.getValue(w.site) * (if ("WS" in w.id) 0.8 else 1.0), 150.0, 0.9, free = 0.1) else Truth(1e9, 90.0, 0.6) } }
                    val pool = WifiHunterPlan.poolAddr(rich, hit).map { it.way }; know(first); know(pool)
                    val sim = Sim(line, line, world, i * 3L + turn)
                    val o = runBlocking { WifiHunterRace(sim, first, deep = WifiHunterRace.Deep(pool, d.goal, d.bytes, d.min * 60_000L, d.patience, byAddr = true, had = had.toSet(),
                        refill = { k -> WifiHunterPlan.poolAddr(rich, cloud.sweep(k + 8, had)).map { it.way }.also(::know) })).run() }
                    val got = WifiHunterMath.onePer(o.scores)
                    bad += got.count { sim.real(it.way.id) < 0.8 }
                    val new = got.map { it.way.addr }.filter { it !in had }
                    min = min(min, new.size); had += new
                    // العنوان الناجح مايتقاسش تاني في نفس البحث (غير الأول اللي بنقارن عليه الأنواع)
                    twice += o.scores.filter { it.accepted && it.way.family == "Cloudflare" && it.way.site != hit[0].first }.groupBy { it.way.site }.values.count { it.size > 1 }
                    rows = WifiHunter.merge(got, rows, o.scores.map { it.way.id }.toSet(), 1000L + turn)
                    ms += o.ms; mb += o.bytes / 1e6
                    assertTrue("${o.bytes}", o.bytes <= d.bytes * 1.05)
                }
                if (WifiHunterMath.crew(rows).map { it.way.addr }.distinct().size == 4) four++
                assertEquals("البحثين متجمّعين من غير تكرار", had.size, WifiHunterMath.addresses(rows))
            }
            out.append(String.format(java.util.Locale.US, "line %2.0f goal %2d: least %2d new addresses, wrong %.2f, twice %d | %4ds %4.0f MB\n", line, d.goal, min, bad / 2.0 / n, twice, ms / 2 / n / 1000, mb / 2 / n))
            assertTrue("$out", min >= d.goal * 0.8 && bad <= n && twice == 0 && four == n)
        }
        println(out)
    }

    @Test fun oneAddressIsCountedOnce() {
        fun c(ip: String, m: Double, port: Int = 443, t: String = "VLESS XHTTP", st: Int = 2) = WifiScore(WifiWay("c|$t|$ip|$port", "Cloudflare", ip, port, ""), st, m, 300.0)
        val h = listOf(ok("a.com", 12.0), ok("b.com", 11.0))
        // نفس اللي ظهر عند علي: 4 طرق على عنوان واحد
        val same = listOf(c("104.16.1.1", 18.0), c("104.16.1.1", 17.0, 2053), c("104.16.1.1", 16.0, 8443), c("104.16.1.1", 15.0, t = "Trojan WS"))
        assertEquals(1, WifiHunterMath.addresses(same)); assertEquals(18.0, WifiHunterMath.onePer(same).single().mbps, 0.0)
        assertEquals("مفيش غيره: الأربعة عليه أحسن من مكان فاضي", 4, WifiHunterMath.crew(same).size)
        val rows = same + h + listOf(c("172.67.0.5", 3.0), c("104.17.9.9", 2.0), c("104.16.1.7", 2.9), c("104.18.0.1", 0.7), c("104.18.0.2", 30.0, st = 1))
        assertEquals("العنوان اللي على الخادم مباشرة واحد مهما كانت أسماؤه", 5, WifiHunterMath.addresses(rows))
        // 104.16.1.7 من نفس مجموعة أول عنوان، و104.17.9.9 قريب منه في السرعة ← التاني أحسن للأمان
        assertEquals(listOf("104.16.1.1", WifiWay.SERVER, "172.67.0.5", "104.17.9.9"), WifiHunterMath.crew(rows).map { it.way.addr })
        assertEquals("b.com", WifiHunterMath.crew(rows, first = "h|b.com|443").first().way.site)
        assertEquals(4, WifiHunterMath.crew(rows, first = "h|b.com|443").map { it.way.addr }.distinct().size)
        val b = WifiHunterBrain(rows.map { it.way })
        val next = b.next(12, emptyList(), WifiWay::addr, setOf("172.67.0.5"))
        assertEquals("كل عنوان مرة في الدفعة", next.size, next.map { it.addr }.distinct().size); assertTrue(next.none { it.addr == "172.67.0.5" })
        val l = WifiHunterPlan.buildAddr(rich, listOf("104.16.1.1" to 443, "104.17.1.1" to 2053))
        assertTrue(l.any { it.way.site == "104.17.1.1" && it.profile.vPort == 2053 })
        for (i in l + WifiHunterPlan.poolAddr(rich, listOf("104.17.1.1" to 2053))) assertEquals(i.profile, WifiHunterPlan.of(i.way.id, rich)!!.profile)
    }
}
