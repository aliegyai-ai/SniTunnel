package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.RouteMath.HourCell
import com.redteam.snitunnel.net.RouteMath.Line
import com.redteam.snitunnel.net.RouteMath.NameSt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.40 (problems.md #90) */
class RouteMathTest {
    private val now = 10_000_000_000L

    @Test fun realityOrderPrefersSuccessRateOverLastResult() {
        // من تقرير علي: yt3 (4/18، آخر مرة نجحت) كان أول، وs.ytimg (12/3، آخر مرة فشلت) سابع
        val st = mapOf(
            "yt3.ggpht.com" to NameSt(4, 18, 0, 1752, now - 3_600_000),
            "i.ytimg.com" to NameSt(6, 16, 1, 1087, now - 60_000),
            "s.ytimg.com" to NameSt(12, 3, 1, 853, now - 60_000),
            "www.google.com" to NameSt(0, 4, 4, 0, now - 7_200_000),
        )
        val order = RouteMath.sniOrder(listOf("yt3.ggpht.com", "i.ytimg.com", "s.ytimg.com", "www.google.com", "new.example"), st, now)
        assertEquals("s.ytimg.com", order.first())
        assertEquals("new.example", order[1])           // مااتجرّبش (0.5) قبل اللي نسبته وحشة
        assertEquals("www.google.com", order.last())
    }

    @Test fun realityBlockedNameGoesLast() {
        val st = mapOf("a" to NameSt(20, 1, 2, 500, now - 60_000), "b" to NameSt(1, 3, 0, 900, now - 3_600_000))
        assertEquals(listOf("b", "a"), RouteMath.sniOrder(listOf("a", "b"), st, now))
        // بعد 30 دقيقة الحظر بيخلص
        assertEquals(listOf("a", "b"), RouteMath.sniOrder(listOf("a", "b"), st, now + 31 * 60_000))
    }

    @Test fun deadMethods() {
        assertTrue(RouteMath.isDead(0, 5, now - 3_600_000, now))      // Hysteria2 على 53: 0/5
        assertFalse(RouteMath.isDead(0, 1, now - 3_600_000, now))     // محاولة واحدة مش كفاية
        assertFalse(RouteMath.isDead(1, 9, now - 3_600_000, now))     // نجحت مرة = مش ميتة
        assertFalse(RouteMath.isDead(0, 5, now - RouteMath.DEAD_MS - 1, now))  // بعد 3 أيام ترجع
    }

    @Test fun hourPlan() {
        val morning = listOf(
            HourCell("hy", true, 0, 4), HourCell("awg", true, 1, 3),
            HourCell("reality", false, 5, 2), HourCell("cf", false, 2, 0), HourCell("xhttp", false, 1, 3),
        )
        assertTrue(RouteMath.udpBadAtHour(morning))
        assertEquals("cf", RouteMath.bestTcpAtHour(morning))   // 100% قبل 71%
        val evening = listOf(HourCell("hy", true, 9, 1), HourCell("reality", false, 3, 1))
        assertFalse(RouteMath.udpBadAtHour(evening))
        assertFalse(RouteMath.udpBadAtHour(listOf(HourCell("hy", true, 0, 2))))   // فشلين بس = بيانات قليلة
        assertNull(RouteMath.bestTcpAtHour(listOf(HourCell("x", false, 1, 3))))
    }

    @Test fun connectOrderFollowsTheInvestigator() {
        fun t(id: String, expect: Int = 1, dead: Boolean = false) = RouteMath.Try(id, expect, dead)
        val others = listOf(t("reality", 2), t("hy", 0), t("awg"), t("cf"))
        // من تقرير علي 2026-12-23: المختارة Hysteria2 على 53 (0 من 8)، وTCP للخادم مقفول، وHysteria2 على 443 شغّال
        assertEquals(listOf("hy", "awg", "cf", "reality", "hy53"), RouteMath.connectOrder(t("hy53", 0, dead = true), others))
        // المختارة سليمة أو مانعرفش عنها ← اختيار المستخدم الأول دايماً
        assertEquals("cf2", RouteMath.connectOrder(t("cf2"), others).first())
        // المختارة متوقّع حجبها ← بعد اللي ممكن يعدّي، وقبل زمايلها المحجوبين
        assertEquals(listOf("hy", "awg", "cf", "mine", "reality"), RouteMath.connectOrder(t("mine", 2), others))
        // مفيش بديل أحسن ← زي ما هي
        assertEquals(listOf("mine", "reality"), RouteMath.connectOrder(t("mine", 2), listOf(t("reality", 2))))
        assertEquals(listOf("mine"), RouteMath.connectOrder(t("mine", dead = true), emptyList()))
        // من غير حكم: نفس الترتيب القديم بالظبط
        assertEquals(listOf("mine", "reality", "hy", "awg", "cf"),
            RouteMath.connectOrder(t("mine"), listOf(t("reality"), t("hy"), t("awg"), t("cf"))))
    }

    @Test fun errorGroups() {
        val l = listOf(
            Line(now - 100, true, "Hunter", "تجربة: مهلة 3000ms على المنفذ 443"),
            Line(now - 50, true, "Hunter", "تجربة: مهلة 5000ms على المنفذ 2053"),
            Line(now - 40, false, "Keeper", "انقطع الحامل"),
            Line(now - 30, true, "Panel", "قراءة القياسات فشل\nstack"),
            Line(now - 90_000_000, true, "Old", "قديم"),
        )
        val g = RouteMath.groups(l, now - 86_400_000)
        assertEquals(3, g.size)
        assertEquals("Hunter", g[0].tag); assertEquals(2, g[0].count); assertEquals(now - 50, g[0].lastAt)
        assertTrue(g[0].example.contains("5000ms"))
        assertEquals("Panel", g[1].tag); assertEquals("قراءة القياسات فشل", g[1].example)
        assertFalse(g[2].error)
    }
}
