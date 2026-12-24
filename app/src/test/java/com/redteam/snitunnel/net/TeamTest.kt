package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.TeamBrain.Ask
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.57 «أسرع 4 مع بعض» ودفتر السرعة (problems.md #114) */
class TeamTest {

    /** فريق وهمي: كل ثانية كل طريق بينزّل بسرعته، و[dead] بنبعت عليه ومابيردّش */
    private class Sim(n: Int = 7) {
        val ids = (0 until n).map { "w$it" }
        val brain = TeamBrain(ids.map { it to 10.0 - it.drop(1).toInt() })
        val count = ids.associateWith { 1000L to 1000L }.toMutableMap()
        var now = 1000L
        val rate = ids.associateWith { 4.0 }.toMutableMap()
        val dead = HashSet<String>()
        var idle = false
        val asked = ArrayList<Pair<String, Ask>>()
        fun step(ms: Long = 1000): List<Pair<String, Ask>> {
            now += ms
            for (id in brain.on) {
                val (u, d) = count.getValue(id)
                if (!idle) count[id] = (u + 2000) to (if (id in dead) d else d + (rate.getValue(id) * 125_000 * ms / 1000).toLong())
            }
            return brain.tick(now, count).also { asked += it }
        }
        /** زي [TeamBridge]: يفحص اللي اتطلب، ولو كله وقع يسأل الباقي */
        fun handle(ask: List<Pair<String, Ask>>): List<String> {
            val a = ask.filter { it.second == Ask.ALIVE }.map { it.first }
            var out = emptyList<String>()
            if (a.isNotEmpty()) out = brain.alive(a, brain.jury(a).associateWith { it !in dead }, now)
            ask.firstOrNull { it.second == Ask.SPEED }?.first?.let { id -> val r = brain.rival(id)!!; if (brain.speed(id, rate.getValue(id), rate.getValue(r), now)) out = out + id }
            brain.wanted()?.let { brain.join(it, it !in dead, now) }
            return out
        }
    }

    @Test fun deadWayIsReplacedInSeconds() {
        val s = Sim(); repeat(10) { s.handle(s.step()) }
        assertEquals(listOf("w0", "w1", "w2", "w3"), s.brain.on)
        s.dead += "w1"; val t = s.now
        while ("w1" in s.brain.on && s.now - t < 60_000) s.handle(s.step())
        assertTrue("${s.now - t}", s.now - t <= 5_000)
        assertEquals(setOf("w0", "w2", "w3", "w4"), s.brain.on.toSet())
        // رجع يشتغل: احتياطي من جديد، ومايطردش اللي شغّال
        s.dead.clear(); repeat(120) { s.handle(s.step()) }
        assertEquals(setOf("w0", "w2", "w3", "w4"), s.brain.on.toSet()); assertEquals(3, s.brain.spares)
    }

    /** 2.99.59 (#120): الهاتف صحي — طريق رد الأول والباقي لسه بيرجعوا: مايتطردوش، واللي كان واقع يتجرّب قريب */
    @Test fun wakingUpGivesEveryWayTimeToComeBack() {
        val s = Sim(); repeat(10) { s.handle(s.step()) }
        s.dead += "w6"; s.brain.alive(listOf("w3"), mapOf("w3" to false, "w0" to true), s.now); s.handle(s.step())
        assertEquals(TeamBrain.St.DEAD, s.brain["w3"]!!.st)
        val before = s.brain.on.toSet()
        s.now += 90_000; s.brain.calm(s.now, 8_000)
        val late = before - "w0"; s.dead += late; s.dead += "w3"; val t = s.now; val asked = s.asked.size
        while (s.now - t < 6_000) assertEquals(emptyList<String>(), s.handle(s.step()))
        s.dead.clear(); repeat(6) { s.handle(s.step()) }
        assertEquals("محدش خرج", before, s.brain.on.toSet())
        assertTrue("الواقع اتجرّب قريب", s.asked.drop(asked).any { it.first == "w3" })
        // اللي مات فعلاً بيخرج بعد المهلة عادي
        s.dead += "w0"; repeat(16) { s.handle(s.step()) }; assertFalse("w0" in s.brain.on)
    }

    @Test fun wholeNetworkDownBlamesNobody() {
        val s = Sim(); repeat(10) { s.handle(s.step()) }
        s.dead += s.ids
        repeat(40) { assertEquals(emptyList<String>(), s.handle(s.step())) }
        assertEquals(4, s.brain.on.size)
        s.dead.clear(); repeat(20) { s.handle(s.step()) }
        assertEquals(listOf("w0", "w1", "w2", "w3"), s.brain.on)
    }

    /** الشبكة وقعت، وطريق منهم نزّل آخر بايتاته متأخر: ده مش دليل إنه شغّال */
    @Test fun lateBytesAreNotProof() {
        val s = Sim(); repeat(10) { s.handle(s.step()) }
        s.dead += s.ids - "w3"; s.step(); s.step(); s.dead += "w3"
        repeat(10) { assertEquals(emptyList<String>(), s.handle(s.step())) }
        assertEquals(4, s.brain.on.size)
    }

    @Test fun throttledWayIsReplacedAndTriedLater() {
        val s = Sim(); repeat(15) { s.handle(s.step()) }
        s.rate["w2"] = 0.4; val t = s.now
        while ("w2" in s.brain.on && s.now - t < 120_000) s.handle(s.step())
        assertTrue("${s.now - t}", s.now - t <= 75_000)
        assertTrue("w4" in s.brain.on)
        // مابيتشالش من الاحتياطي للأبد
        repeat(700) { s.handle(s.step()) }
        assertEquals(TeamBrain.St.SPARE, s.brain["w2"]!!.st)
    }

    @Test fun equalWaysAndIdleTeamAreLeftAlone() {
        val s = Sim(); s.rate["w1"] = 2.5; s.rate["w3"] = 5.0
        repeat(120) { assertEquals(emptyList<String>(), s.handle(s.step())) }
        s.idle = true; s.asked.clear()
        repeat(60) { s.step(4_000) }
        // الموبايل ساكت: فحوصات أول دقيقة بس، وبعدها ولا واحد (بطارية)
        val n = s.asked.size; repeat(200) { s.step(4_000) }
        assertEquals(n, s.asked.size)
    }

    @Test fun lastTwoWaysStayEvenWhenSlow() {
        val b = TeamBrain(listOf("a" to 9.0, "b" to 8.0)); b.tick(1000, emptyMap())
        assertFalse(b.speed("b", 0.5, 8.0, 2000)); assertEquals(listOf("a", "b"), b.on)
    }

    private fun row(site: String, port: Int, mbps: Double, fam: String = WifiHunterPlan.HY, stage: Int = 2) =
        WifiScore(WifiWay("$fam|$site|$port", fam, site, port, "$site $port"), stage, mbps, 100.0)

    @Test fun teamIsFastButNotAllOnOnePort() {
        val l = listOf(row("a", 53, 20.0), row("b", 53, 19.0), row("c", 53, 18.0), row("d", 443, 15.0), row("e", 80, 13.0), row("f", 443, 2.0))
        assertEquals(listOf("a", "b", "d", "e"), WifiHunterMath.team(l).map { it.way.site })
        // الباقي بعيد في السرعة؟ السرعة الأول
        val far = listOf(row("a", 53, 20.0), row("b", 53, 19.0), row("c", 53, 18.0), row("d", 443, 6.0))
        assertEquals(listOf("a", "b", "c", "d"), WifiHunterMath.team(far).map { it.way.site })
        // AmneziaWG واحد بس، والأبطأ من الحد مايدخلش
        val awg = listOf(row("a", 0, 20.0, WifiHunterPlan.AWG), row("b", 0, 19.0, WifiHunterPlan.AWG), row("c", 53, 7.0), row("d", 53, 0.9), row("e", 80, 30.0, stage = 1))
        assertEquals(listOf("a", "c"), WifiHunterMath.team(awg).map { it.way.site })
        assertEquals("d", WifiHunterMath.team(l, first = "${WifiHunterPlan.HY}|d|443").first().way.site)
        assertEquals(4, WifiHunterMath.team(l, first = "${WifiHunterPlan.HY}|d|443").distinct().size)
    }

    @Test fun routingSendsTheMainPortToTheTeamOnly() {
        val r = TeamBridge.routing(listOf("w00", "w01", "w02"), listOf("w00", "w02"), JSONObject().put("ruleTag", "ads"))
        val rules = r.getJSONArray("rules"); val tags = (0 until rules.length()).map { rules.getJSONObject(it).getString("ruleTag") }
        assertEquals(listOf("one.w00", "one.w01", "one.w02", "ads", "team"), tags)
        assertEquals("[\"w00\",\"w02\"]", r.getJSONArray("balancers").getJSONObject(0).getJSONArray("selector").toString())
    }

    @Test fun speedBookSortsAndRemembers() {
        val now = 100L * 24 * 3600_000
        fun e(site: String, port: Int, mbps: Double, ago: Long = 0, sure: Boolean = true) = SpeedBook.Entry(row(site, port, mbps).way, mbps, now - ago, sure)
        val b = SpeedBook.merge(listOf(e("a", 443, 0.2, 3600_000), e("a", 53, 9.0, 3600_000), e("old", 53, 9.0, 40L * 24 * 3600_000)),
            listOf(e("a", 443, 0.3), e("b", 53, 12.0), e("c", 53, 0.4), e("a", 53, 1.0, sure = false), e("d", 80, 8.0, sure = false)), now)
        // عيّنة صغيرة مابتمسحش قياس كامل، والقديم من شهر بيتشال
        assertEquals(9.0, b.first { it.way.site == "a" && it.way.port == 53 }.mbps, 0.0); assertTrue(b.none { it.way.site == "old" })
        val s = SpeedBook.sites(b, listOf("a", "z"))
        assertEquals(listOf("b", "a", "d", "c", "z"), s.map { it.name })
        assertEquals(listOf(SpeedBook.Kind.FAST, SpeedBook.Kind.FAST, SpeedBook.Kind.NEW, SpeedBook.Kind.SLOW, SpeedBook.Kind.NEW), s.map { it.kind })
        assertEquals(53, SpeedBook.likelyPort(b)); assertEquals(443, SpeedBook.likelyPort(emptyList()))
    }
}
