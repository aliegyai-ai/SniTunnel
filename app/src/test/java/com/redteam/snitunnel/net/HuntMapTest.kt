package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.HuntLog.Res
import com.redteam.snitunnel.net.HuntMap.St
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 2.99.61 (problems.md #122): خريطة مستكشف المسارات — المحطات من السجل، من غير أندرويد */
class HuntMapTest {
    private val now = Calendar.getInstance().apply { set(2026, 11, 24, 15, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private val h = 3600_000L
    private fun ring(id: String, vararg hosts: String) = HuntRings.Ring(id, "مجموعة $id", hosts.toList())
    private val rings = listOf(HuntRings.Ring(HuntRings.MINE, "عناويني", emptyList()), ring("vf", "a.eg", "b.eg"), ring("gov", "c.eg", "d.eg", "e.eg"), ring("glob", "f.com"), HuntRings.Ring(HuntRings.WIDE, "واسع", emptyList()))
    private fun seen(at: Long, vararg r: Pair<String, Res>) = HuntLog.Seen(at, linkedMapOf(*r))

    @Test fun everyStationSaysWhereTheSearchIs() {
        val log = mapOf("vf" to seen(now - 2 * h, "a.eg" to Res.NO, "b.eg" to Res.OK, "sub.b.eg" to Res.OK), "gov" to seen(now - h, "c.eg" to Res.NO, "d.eg" to Res.OUT))
        val l = HuntMap.cell(rings, setOf("glob"), mapOf("vf" to now - h), log, "gov", now)
        assertEquals(listOf(St.EMPTY, St.DONE, St.HERE, St.OFF, St.LATER), l.map { it.st })
        assertEquals("انتهت اليوم · وُجد 2", l[1].say)
        assertEquals("2 من 3", l[2].say); assertEquals(2f / 3, l[2].share, 0.01f)
        assertEquals("متوقفة، لا يبحث فيها", l[3].say); assertEquals("عناوين جديدة في كل مرة", l[4].say)
        assertEquals("اللي اشتغل فوق", listOf(Res.OK, Res.OK, Res.NO), l[1].hosts.map { it.res })
        assertEquals("العنوان اللي لسه دوره", null, l[2].hosts.first { it.name == "e.eg" }.res)
    }

    /** خلصت امبارح (أقل من 24 ساعة) ← لسه خلصانة؛ وبعد يوم كامل بترجع بنتايج فاضية */
    @Test fun finishedStationsComeBackAfterADay() {
        val log = mapOf("vf" to seen(now - 21 * h, "a.eg" to Res.NO, "b.eg" to Res.NO))
        val old = HuntMap.cell(rings, emptySet(), mapOf("vf" to now - 20 * h), log, "gov", now)[1]
        assertEquals(St.DONE, old.st); assertEquals("انتهت أمس", old.say)
        val back = HuntMap.cell(rings, emptySet(), mapOf("vf" to now - 25 * h), mapOf("vf" to seen(now - 26 * h, "a.eg" to Res.NO)), "vf", now)[1]
        assertEquals(St.HERE, back.st); assertEquals("الآن · عنوانان", back.say); assertTrue(back.hosts.all { it.res == null })
    }

    /** وقف في النص: اللفة لسه بتاعتها. خلصت أو عدّى يوم: لفة جديدة */
    @Test fun aStoppedSearchContinuesTheSamePass() {
        assertTrue(!HuntLog.stale(now - h, 0, now)); assertTrue(!HuntLog.stale(now - h, now - 30 * h, now))
        assertTrue(HuntLog.stale(now - 2 * h, now - h, now)); assertTrue(HuntLog.stale(now - 25 * h, 0, now))
    }

    @Test fun oneSuccessWinsAndRealTriesBeatNotOnCloudflare() {
        val m = LinkedHashMap<String, Res>()
        HuntLog.put(m, " A.eg ", Res.OUT); assertEquals(Res.OUT, m["a.eg"])
        HuntLog.put(m, "a.eg", Res.NO); HuntLog.put(m, "a.eg", Res.OUT); assertEquals(Res.NO, m["a.eg"])
        HuntLog.put(m, "a.eg", Res.OK); HuntLog.put(m, "a.eg", Res.NO); assertEquals(Res.OK, m["a.eg"])
        HuntLog.put(m, "", Res.OK); assertEquals(1, m.size)
        for (i in 1..5) HuntLog.put(m, "x$i", Res.NO, max = 3)
        assertEquals(setOf("x3", "x4", "x5"), m.keys)
    }

    @Test fun bigEgyptianListCountsByDay() {
        val r = listOf(HuntRings.Ring(HuntRings.DB, "القاعدة المصرية", emptyList()))
        fun say(db: HuntMap.Db) = HuntMap.cell(r, emptySet(), emptyMap(), emptyMap(), null, now, db)[0].let { it.say to it.share }
        assertEquals("120 من 600 اليوم" to 0.2f, say(HuntMap.Db(120, 600, 4320, 45000)))
        assertEquals("600 اسم في اليوم" to 0f, say(HuntMap.Db(0, 600, 4320, 45000)))
        assertEquals("4,320 من 45,000", say(HuntMap.Db(120, Int.MAX_VALUE, 4320, 45000)).first)
    }

    private fun way(f: String, site: String, port: Int) = WifiWay("$f|$site|$port", f, site, port, "")
    private fun entry(w: WifiWay, m: Double, ago: Long = h, sure: Boolean = true, fair: Boolean = true) = SpeedBook.Entry(w, m, now - ago, sure, fair)

    @Test fun wifiStationsFillTogether() {
        val g = HuntMap.groups(listOf("mine.eg"), listOf("www.youtube.com"), listOf(53, 0), listOf("104.16.0.1"), udpOnly = false)
        assertEquals(listOf("mine", "pop", "cf", "more", "own", "port"), g.map { it.id })
        val wa = way(WifiHunterPlan.HY, "www.whatsapp.com", 53)
        val l = HuntMap.wifi(g, listOf(entry(wa, 8.2), entry(way(WifiHunterPlan.HY, "fast.com", 443), 0.4), entry(way(WifiHunterPlan.HY, "www.google.com", 443), 9.0, ago = 80 * h),
            entry(way(WifiHunterPlan.CF, "104.16.0.9", 443), 12.0)), wa, now).associateBy { it.id }
        assertEquals("قيس 1 من ${WifiHunterPlan.MORE.size} · واحد ناجح", l.getValue("more").say); assertEquals(St.HERE, l.getValue("more").st)
        assertEquals("قيس 1 من 12 · لا ناجح بعد", l.getValue("pop").say)
        assertNull("قياس من أكتر من 3 أيام = يتقاس تاني", l.getValue("pop").hosts.first { it.name == "www.google.com" }.res)
        assertEquals("نفس القياس بيعدّ للمنفذ كمان", Res.OK, l.getValue("port").hosts.first { it.name == ":53" }.res)
        assertEquals(listOf("104.16.0.9", "104.16.0.1"), l.getValue("cf").hosts.map { it.name })
        val udp = HuntMap.wifi(HuntMap.groups(emptyList(), listOf("x.com"), listOf(53), emptyList(), udpOnly = true), emptyList(), null, now).associateBy { it.id }
        assertEquals(St.OFF, udp.getValue("cf").st); assertEquals(St.EMPTY, udp.getValue("mine").st); assertEquals(St.LATER, udp.getValue("pop").st)
    }

    /** البحث الجاي بيسيب البطيء اللي اتقاس قريب — بس لو الخط كان سليم ساعتها */
    @Test fun nextSearchSkipsOnlyWhatWasReallySlow() {
        val a = way("Hysteria2", "a", 443)
        assertEquals(setOf(a.id), SpeedBook.slow(listOf(entry(a, 0.4)), now).keys)
        assertTrue("سريع", SpeedBook.slow(listOf(entry(a, 9.0)), now).isEmpty())
        assertTrue("عيّنة صغيرة", SpeedBook.slow(listOf(entry(a, 0.4, sure = false)), now).isEmpty())
        assertTrue("الخط كله كان واقع", SpeedBook.slow(listOf(entry(a, 0.4, fair = false)), now).isEmpty())
        assertTrue("من 4 أيام", SpeedBook.slow(listOf(entry(a, 0.4, ago = 96 * h)), now).isEmpty())
        val s = listOf(WifiScore(a, 2, 0.4), WifiScore(way("Hysteria2", "b", 443), 2, 7.0))
        assertTrue(SpeedBook.of(s, now).all { it.fair }); assertTrue(SpeedBook.of(s.take(1), now).none { it.fair }); assertTrue(SpeedBook.of(s.take(1), now, line = 30.0).all { it.fair })
    }

    /** 2.99.73 (#143): الحالية واللي بعدها بس، والمفتوحة دايماً ظاهرة */
    @Test fun firstStopsShowWhereTheSearchIs() {
        fun l(here: Int, n: Int = 11) = List(n) { HuntMap.Stop("s$it", "م$it", if (it < here) HuntMap.St.DONE else if (it == here) HuntMap.St.HERE else HuntMap.St.LATER, 0, 1, 0, "") }
        assertEquals(listOf(0, 1, 2), HuntMap.first(l(0), ""))
        assertEquals(listOf(4, 5, 6), HuntMap.first(l(4), ""))
        assertEquals(listOf(8, 9, 10), HuntMap.first(l(10), ""))
        assertEquals(listOf(1, 4, 5, 6), HuntMap.first(l(4), "s1"))
        assertEquals((0..4).toList(), HuntMap.first(l(3, 5), ""))
        assertEquals(listOf(0, 1, 2), HuntMap.first(l(11), ""))   // خلصت كلها
    }
}
