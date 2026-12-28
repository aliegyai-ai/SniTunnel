package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.BackupPlan.Info
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.99.92 (#172): مراحل العناوين الاحتياطية وتنظيف القائمة (عناوين وثائقية من 192.0.2.0/24 بس) */
class BackupPlanTest {
    private val h = 3600_000L
    private val now = 1000 * h
    private fun ip(i: Int) = "192.0.2.$i"

    @Test fun stagesPutRecentWorkingFirstThenUntriedThenOld() {
        val t = (1..12).map(::ip)
        val info = mapOf(ip(9) to Info(lastOk = now - h), ip(10) to Info(lastOk = now - 2 * h),
            ip(3) to Info(lastOk = now - 48 * h), ip(5) to Info(deadUntil = now + h))
        val s = BackupPlan.stages(t, { it }, info, now)
        assertEquals(listOf(ip(9), ip(10), ip(1)), s[0])
        assertEquals(5, s[1].size)
        assertEquals(ip(3), s.last().last())                 // نجح زمان: آخر واحد
        assertEquals(false, s.flatten().contains(ip(5)))     // مستبعد هنا
        assertEquals(11, s.flatten().distinct().size)        // مفيش تكرار بين المراحل
    }

    @Test fun allDeadMeansTryThemAnyway() {
        val t = listOf(ip(1), ip(2))
        val info = t.associateWith { Info(deadUntil = now + h) }
        assertEquals(listOf(t), BackupPlan.stages(t, { it }, info, now))
    }

    @Test fun tidyDropsDuplicatesAndDeadKeepsUnresolvedAndSortsWorking() {
        val list = listOf("a.example", "www.a.example", "dead.example", "new.example", "ok.example", "a.example")
        val res = mapOf("a.example" to listOf(ip(1)), "www.a.example" to listOf(ip(1)), "dead.example" to listOf(ip(2)),
            "new.example" to emptyList(), "ok.example" to listOf(ip(3)))
        val info = mapOf(ip(2) to Info(deadUntil = now + h), ip(3) to Info(lastOk = now - h))
        assertEquals(listOf("ok.example", "a.example", "new.example"), BackupPlan.tidy(list, res, info, now))
    }

    @Test fun tidyCapsAtFifteen() {
        val list = (1..30).map { "n$it.example" }
        assertEquals(BackupPlan.MAX_LIST, BackupPlan.tidy(list, list.associateWith { emptyList() }, emptyMap(), now).size)
    }
}
