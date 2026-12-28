package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.HyNames.St
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.99.92 (#172): ترتيب أسماء Hysteria2 الاحتياطية على شبكة واحدة */
class HyNamesTest {
    private val h = 3600_000L
    private val now = 1000 * h

    @Test fun ownFirstThenNamesThatWorkedHereNewestFirst() {
        val st = mapOf("www.youtube.com" to St(ok = 371, lastOk = now - h), "m.youtube.com" to St(ok = 3, lastOk = now - 2 * h))
        val got = HyNames.order("www.youtube.com", mapOf("i.ytimg.com" to now - 30 * 60_000L, "facebook.egfwd.com" to 0L), st, now)
        assertEquals(listOf("www.youtube.com", "i.ytimg.com", "m.youtube.com"), got)
    }

    @Test fun neverWorkedHereIsNotABackup() {
        val st = mapOf("facebook.egfwd.com" to St(fail = 11, streak = 11, failAt = now - h))
        assertEquals(listOf("www.youtube.com"), HyNames.order("www.youtube.com", mapOf("facebook.egfwd.com" to 0L), st, now))
    }

    @Test fun threeFailsInARowStopsANameForADayThenItComesBack() {
        val off = St(ok = 50, lastOk = now - 5 * h, streak = 3, failAt = now - h)
        val st = mapOf("www.youtube.com" to off, "m.youtube.com" to St(ok = 2, lastOk = now - 3 * h))
        // اسمها هي اتوقف: الاحتياطي الأول، وهي آخر حاجة (مش ممنوعة)
        assertEquals(listOf("m.youtube.com", "www.youtube.com"), HyNames.order("www.youtube.com", emptyMap(), st, now))
        // backup مقفول بيتشال من الاحتياطي
        val st2 = mapOf("www.youtube.com" to St(ok = 9, lastOk = now - h), "m.youtube.com" to off)
        assertEquals(listOf("www.youtube.com"), HyNames.order("www.youtube.com", emptyMap(), st2, now))
        // بعد يوم بيرجع
        assertEquals(listOf("www.youtube.com", "m.youtube.com"), HyNames.order("www.youtube.com", emptyMap(), st2, now + 24 * h))
    }

    @Test fun twoFailsAreNotEnough() {
        val st = mapOf("www.youtube.com" to St(ok = 9, lastOk = now - 2 * h, streak = 2, failAt = now - h))
        assertEquals("www.youtube.com", HyNames.order("www.youtube.com", emptyMap(), st, now).first())
    }
}
