package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.Comeback.Act
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/** 2.99.59 «الاتصال ما يموتش» (problems.md #120) */
class StayAliveTest {

    /** الهاتف صحي، والشبكة رجعت عند [netAt]، والمحرّك بيرد من [okAt]، والإنترنت نفسه من [lineAt]. بيرجّع (وقت الرد أو الإعادة، النتيجة، عدد الأسئلة) */
    private fun wake(patience: Long, netAt: Long, okAt: Long, lineAt: Long = netAt, till: Long = 600_000, askMs: Long = 3_000): Triple<Long, Act, Int> {
        val c = Comeback(patience); var now = 0L; var asks = 0
        while (now < till) {
            when (c.step(now, now >= netAt)) {
                Act.RESTART -> return Triple(now, Act.RESTART, asks)
                Act.ASK -> {
                    asks++
                    if (now >= okAt) return Triple(now, Act.WAIT, asks)
                    now += askMs
                    c.silent(now, now >= lineAt)
                }
                Act.WAIT -> now += 1_000
            }
        }
        return Triple(now, Act.WAIT, asks)
    }

    @Test fun theNetworkComesBackLateAndNothingIsRestarted() {
        // المعمل: الشبكة رجعت بعد 8 ثواني من الصحيان والمحرّك احتاج 2.4 ثانية كمان — القديم كان بيقطع من أول فحص
        val (at, act, _) = wake(Comeback.PARALLEL_MS, netAt = 8_000, okAt = 10_400)
        assertEquals(Act.WAIT, act); assertTrue("$at", at in 10_400..13_000)
    }

    @Test fun noNetworkMeansNoQuestionsAtAll() {
        val (_, act, asks) = wake(Comeback.SINGLE_MS, netAt = Long.MAX_VALUE, okAt = Long.MAX_VALUE, till = 3_600_000)
        assertEquals(Act.WAIT, act); assertEquals(0, asks)
    }

    @Test fun aDeadWayOnAWorkingLineIsRestartedInTime() {
        val one = wake(Comeback.SINGLE_MS, netAt = 0, okAt = Long.MAX_VALUE)
        assertEquals(Act.RESTART, one.second); assertTrue("${one.first}", one.first <= 9_000); assertTrue(one.third >= 2)
        val par = wake(Comeback.PARALLEL_MS, netAt = 0, okAt = Long.MAX_VALUE)
        assertEquals(Act.RESTART, par.second); assertTrue("${par.first}", par.first in 20_000..25_000)
    }

    @Test fun theRouterWithoutInternetIsWaitedForNotBlamed() {
        // الراوتر شغّال والإنترنت مقطوع 3 دقايق
        val (at, act, asks) = wake(Comeback.SINGLE_MS, netAt = 0, okAt = 181_000, lineAt = 180_000)
        assertEquals(Act.WAIT, act); assertTrue("$at", at <= 181_000 + 18_000); assertTrue("مايسألش كل ثانية: $asks", asks < 20)
        // الإنترنت رجع والطريق نفسه مات ← الصبر من الأول وبعدها إعادة
        assertEquals(Act.RESTART, wake(Comeback.SINGLE_MS, 0, Long.MAX_VALUE, lineAt = 60_000).second)
    }

    @Test fun theNetworkDroppingAgainStartsThePatienceOver() {
        val c = Comeback(5_000)
        assertEquals(Act.ASK, c.step(0, true)); c.silent(3_000, true)
        assertEquals(Act.WAIT, c.step(3_500, false)); assertTrue(c.noNet)
        assertEquals(Act.ASK, c.step(10_000, true)); c.silent(13_000, true); assertFalse(c.noNet)
        assertEquals("سؤال واحد مايكفيش بعد الرجوع", Act.ASK, c.step(14_500, true))
    }

    @Test fun backToTheFourGrowsApartAndForgetsAfterASteadyTeam() {
        val r = TeamReturn(); val at = ArrayList<Long>(); var t = 0L
        while (t < 4 * 3_600_000L) { if (r.due(t, true)) at += t; t += 1_000 }
        assertEquals(60_000L, at[0]); assertEquals(120_000L, at[1] - at[0]); assertEquals(240_000L, at[2] - at[1])
        assertEquals(TeamReturn.MAX, at[at.size - 1] - at[at.size - 2]); assertTrue("${at.size}", at.size < 15)
        // رجعوا دقيقة بس ووقعوا ← لسه بعيد. ثبتوا ربع ساعة ← من الأول
        repeat(60) { r.due(t, false); t += 1_000 }
        assertEquals(TeamReturn.MAX, first(r, t).also { t += it })
        repeat(900) { r.due(t, false); t += 1_000 }
        assertEquals(TeamReturn.FIRST, first(r, t))
    }
    private fun first(r: TeamReturn, from: Long): Long { var t = from; while (!r.due(t, true)) t += 1_000; return t - from }

    @Test fun theSameRouterIsFoundWhenItsNameIsHidden() {
        var l = emptyList<Router>()
        l = Router.save(l, Router("wifi:home", "192.0.2.1 192.0.2.1", "fe80::1", 10))
        l = Router.save(l, Router("wifi:cafe", "192.0.2.1 192.0.2.1", "fe80::2", 20))
        assertEquals("نفس عنوان الراوتر، والـ IPv6 بيفرّق", "wifi:home", Router.find(l, "192.0.2.1 192.0.2.1", "fe80::1")!!.key)
        assertNull(Router.find(l, "192.0.2.1 192.0.2.1", "fe80::9"))
        assertEquals("من غير IPv6: الأحدث", "wifi:cafe", Router.find(l, "192.0.2.1 192.0.2.1", "")!!.key)
        assertNull(Router.find(l, "198.51.100.1 ", "")); assertNull(Router.find(l, "", ""))
        assertEquals(l, Router.parse(Router.text(l))); assertEquals(emptyList<Router>(), Router.parse(null)); assertEquals(emptyList<Router>(), Router.parse("x\ty\n"))
        repeat(20) { l = Router.save(l, Router("wifi:$it", "a$it", "", it.toLong())) }; assertEquals(8, l.size)
        assertEquals(8, Router.save(l, Router("wifi:19", "b", "", 99)).size)
    }

    @Test fun lineIsUpOnlyWhenSomeoneAnswers() {
        val lo = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 5, lo).use { assertTrue(Line.up(1_000, listOf("127.0.0.1"), it.localPort)) }
        val shut = ServerSocket(0, 5, lo).use { it.localPort }
        assertFalse(Line.up(1_000, listOf("127.0.0.1", "127.0.0.2"), shut))
    }
}
