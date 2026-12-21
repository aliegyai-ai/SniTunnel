package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.CfPolicy.Block
import com.redteam.snitunnel.net.CfPolicy.Cool
import com.redteam.snitunnel.net.CfPolicy.HOUR
import com.redteam.snitunnel.net.CfPolicy.Lane
import com.redteam.snitunnel.net.CfPolicy.MB
import com.redteam.snitunnel.net.CfPolicy.MIN
import com.redteam.snitunnel.net.CfPolicy.Move
import com.redteam.snitunnel.net.CfPolicy.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.12: حسابات وضع التوفير (problems.md #64) — بتشتغل في CI قبل بناء الـ APK */
class CfPolicyTest {
    private fun b(mb: Long, min: Long) = Block(mb * MB, min * MIN, 0)

    @Test fun quotaDefaultsWithoutData() {
        assertEquals(CfPolicy.DEFAULT_QUOTA, CfPolicy.quota(emptyList()))
    }

    @Test fun quotaIgnoresTinyBlocks() {
        // قفلة بعد نص ميجا = حجب عادي مش حصة
        assertEquals(CfPolicy.DEFAULT_QUOTA, CfPolicy.quota(listOf(Block(MB / 2, MIN, 0))))
    }

    @Test fun quotaUsesMinimumForFewSamples() {
        assertEquals((30 * MB * 0.7).toLong(), CfPolicy.quota(listOf(b(50, 10), b(30, 10), b(40, 10))))
    }

    @Test fun quotaRobustToOneFluke() {
        // قفلة واحدة صدفة (4 ميجا) وسط 9 قفلات حوالي 50 — التقدير مايقعش للـ 4
        val xs = listOf(b(4, 5)) + (1..9).map { b(48L + it, 10) }
        val q = CfPolicy.quota(xs)
        assertTrue("q=${q / MB}", q > 20 * MB)
    }

    @Test fun quotaHasFloor() {
        assertEquals(CfPolicy.MIN_QUOTA, CfPolicy.quota(listOf(b(2, 1))))
    }

    @Test fun triggerDetectsBytes() {
        // الحجم ثابت والوقت متغيّر
        assertEquals(Trigger.BYTES, CfPolicy.trigger(listOf(b(50, 5), b(52, 40), b(49, 90), b(51, 20))))
    }

    @Test fun triggerDetectsTime() {
        assertEquals(Trigger.TIME, CfPolicy.trigger(listOf(b(10, 30), b(80, 31), b(40, 29), b(25, 30))))
    }

    @Test fun triggerNeedsThreeBlocks() {
        assertEquals(Trigger.UNKNOWN, CfPolicy.trigger(listOf(b(50, 5), b(50, 6))))
    }

    @Test fun timeQuotaOnlyWhenTimeTrigger() {
        assertNull(CfPolicy.timeQuotaMs(listOf(b(50, 5), b(52, 40), b(49, 90))))
        assertNotNull(CfPolicy.timeQuotaMs(listOf(b(10, 30), b(80, 31), b(40, 29))))
    }

    @Test fun cooldownDefaultAndLearned() {
        assertEquals(CfPolicy.DEFAULT_COOL_MS, CfPolicy.cooldown(emptyList()))
        // رجع بين 60 و75 دقيقة ← المنتصف 67.5
        assertEquals((67.5 * MIN).toLong(), CfPolicy.cooldown(listOf(Cool(60 * MIN, 75 * MIN))))
        // حدود
        assertEquals(CfPolicy.MIN_COOL_MS, CfPolicy.cooldown(listOf(Cool(0, MIN))))
        assertEquals(CfPolicy.MAX_COOL_MS, CfPolicy.cooldown(listOf(Cool(40 * HOUR, 50 * HOUR))))
    }

    @Test fun probeScheduleBacksOff() {
        assertEquals(15 * MIN, CfPolicy.probeDelay(0))
        assertEquals(30 * MIN, CfPolicy.probeDelay(1))
        assertEquals(60 * MIN, CfPolicy.probeDelay(5))
    }

    // ── 2.99.19 (problems.md #69) ──
    /** سلسلة مواعيد الفحص (بالدقايق من القفل) لو كل الفحوص فشلت لحد [untilMin] */
    private fun schedule(mids: List<Long>, untilMin: Long): List<Long> {
        val out = mutableListOf<Long>()
        var t = CfPolicy.nextProbe(0, 2 * MIN, 0, mids)   // بعد فحص التأكيد (دقيقتين)
        var attempt = 0
        while (t <= untilMin * MIN) { out += t / MIN; attempt++; t = CfPolicy.nextProbe(0, t, attempt, mids) }
        return out
    }

    @Test fun probeWithoutLearningEvery20AfterNinety() {
        // نفس الأول (15، 45)، وبعد 90 دقيقة كل 20 بدل كل ساعة
        assertEquals(listOf(15L, 45L, 90L, 110L, 130L, 150L, 170L), schedule(emptyList(), 180))
    }

    @Test fun probeDenseAroundLearnedCooldown() {
        // اتقاس قبل كده 150 و170 دقيقة ← كل 10 دقايق من 120 لحد 200، وبعدها كل ساعة
        val s = schedule(listOf(150 * MIN, 170 * MIN), 270)
        assertEquals(listOf(15L, 45L, 105L, 120L, 130L, 140L, 150L, 160L, 170L, 180L, 190L, 200L, 260L), s)
    }

    @Test fun probeShortCooldownAndFiveMinuteFloor() {
        // مدة قصيرة اتقاست (20 دقيقة) ← الفترة بتبدأ قبل القفل نفسه: كل 10 دقايق من أول فحص
        val first = CfPolicy.nextProbe(0, 2 * MIN, 0, listOf(20 * MIN))
        assertEquals(12 * MIN, first)
        assertEquals(22 * MIN, CfPolicy.nextProbe(0, first, 1, listOf(20 * MIN)))
        // أول الفترة (30) أقرب من 5 دقايق ← 5 دقايق بالظبط
        assertEquals(32 * MIN, CfPolicy.nextProbe(0, 27 * MIN, 1, listOf(60 * MIN)))
    }

    @Test fun blockKinds() {
        assertEquals(CfPolicy.BlockKind.PRE, CfPolicy.blockKind(0, null))
        assertEquals(CfPolicy.BlockKind.PRE, CfPolicy.blockKind(0, MIN))           // حتى لو فيه حدث قريب
        assertEquals(CfPolicy.BlockKind.QUIET, CfPolicy.blockKind(MB / 3, null))
        assertEquals(CfPolicy.BlockKind.QUIET, CfPolicy.blockKind(MB / 3, 10 * MIN))
        assertEquals(CfPolicy.BlockKind.JOIN, CfPolicy.blockKind(MB / 3, 2 * MIN))  // موقع تاني اتقفل معاه
        assertEquals(CfPolicy.BlockKind.JOIN, CfPolicy.blockKind(13 * MB, 5_000))
        assertEquals(CfPolicy.BlockKind.EVENT, CfPolicy.blockKind(13 * MB, null))
        assertEquals(CfPolicy.BlockKind.EVENT, CfPolicy.blockKind(13 * MB, 4 * MIN))
    }

    @Test fun fracTakesWorseOfBytesAndTime() {
        assertEquals(0.5, CfPolicy.frac(10 * MB, 0, 20 * MB, null), 1e-9)
        assertEquals(0.9, CfPolicy.frac(10 * MB, 27 * MIN, 20 * MB, 30 * MIN), 1e-9)
    }

    @Test fun moveRules() {
        assertEquals(Move.HARD, CfPolicy.move(0.85, 0.1, 0))
        // مفيش مسار تاني فيه حصة ← مفيش نقل (الوضع بيعتبره «خلص»)
        assertEquals(Move.NONE, CfPolicy.move(0.85, null, 0))
        assertEquals(Move.NONE, CfPolicy.move(0.85, 0.82, 0))
        // توزيع بالتساوي بس بعد 15 دقيقة
        assertEquals(Move.NONE, CfPolicy.move(0.4, 0.1, 10 * MIN))
        assertEquals(Move.LEVEL, CfPolicy.move(0.4, 0.1, 16 * MIN))
        assertEquals(Move.NONE, CfPolicy.move(0.3, 0.1, 16 * MIN))
    }

    @Test fun adaptiveRateBounds() {
        val q = 20 * MB
        // مسار واحد على وشك الخلاص ← الأرضية
        assertEquals(CfPolicy.FLOOR_KBPS, CfPolicy.adaptiveKbps(listOf(Lane(0.79)), q, 2 * HOUR))
        // مسارات كتير فاضية ومدة قفل قصيرة ← السقف
        assertEquals(CfPolicy.CEIL_KBPS, CfPolicy.adaptiveKbps(List(30) { Lane(0.0) }, q, 30 * MIN))
        // وسط: 10 مسارات فاضية، حصة 100 ميجا، قفل ساعتين ← 10×80 ميجا ÷ 7200ث ≈ 932 كيلوبت
        val k = CfPolicy.adaptiveKbps(List(10) { Lane(0.0) }, 100 * MB, 2 * HOUR)
        assertTrue("k=$k", k in 900..960)
    }

    @Test fun adaptiveNoThrottleOnGuesses() {
        // قبل أول حد مُلاحَظ: الحصة تخمين ← السقف
        assertEquals(CfPolicy.CEIL_KBPS, CfPolicy.adaptiveKbps(listOf(Lane(0.79)), 20 * MB, 2 * HOUR, learned = false))
    }

    @Test fun adaptiveCountsRecoveringLanes() {
        val q = 500 * MB
        val noRegen = CfPolicy.adaptiveKbps(listOf(Lane(0.0), Lane(0.8, coolingFor = 5 * HOUR)), q, 2 * HOUR)
        val regen = CfPolicy.adaptiveKbps(listOf(Lane(0.0), Lane(0.8, coolingFor = 30 * MIN)), q, 2 * HOUR)
        assertTrue("$regen > $noRegen", regen > noRegen)
    }

    @Test fun etaNullWhenSustainable() {
        val lanes = List(6) { Lane(0.0) }
        val sustain = CfPolicy.sustainableKbps(6, 20 * MB, 2 * HOUR)
        assertNull(CfPolicy.etaMs(lanes, 20 * MB, 2 * HOUR, sustain - 1.0))
        val eta = CfPolicy.etaMs(lanes, 20 * MB, 2 * HOUR, sustain + 500.0)
        assertNotNull(eta)
        assertTrue(eta!! > 0)
    }

    @Test fun bulkRate() {
        assertEquals(500, CfPolicy.bulkKbps(1000))
        assertEquals(CfPolicy.BULK_MIN_KBPS, CfPolicy.bulkKbps(200))
    }

    @Test fun quantileInterpolates() {
        assertEquals(15L, CfPolicy.quantile(listOf(10, 20), 0.5))
        assertEquals(0L, CfPolicy.quantile(emptyList(), 0.5))
    }

    @Test fun groupSitesBySameName() {
        // عنوانين لنفس الاسم = مسار واحد
        val g = CfPolicy.groupSites(mapOf("a1" to setOf("www.speedtest.net"), "a2" to setOf("www.speedtest.net"), "b1" to setOf("nagwa.com")))
        assertEquals(g["a1"], g["a2"])
        assertEquals("www.speedtest.net", g["a1"])
        assertEquals("nagwa.com", g["b1"])
    }

    @Test fun groupSitesBySharedIp() {
        // اسمين بيشتركوا في عنوان = مسار واحد، والمفتاح أصغر اسم أبجدياً
        val g = CfPolicy.groupSites(mapOf("x" to setOf("m.presidency.eg", "media.nagwa.com"), "y" to setOf("media.nagwa.com"), "z" to setOf("m.presidency.eg")))
        assertEquals(setOf("m.presidency.eg"), g.values.toSet())
    }

    @Test fun groupSitesUnnamedIpIsItsOwnSite() {
        assertEquals("1.2.3.4", CfPolicy.groupSites(mapOf("1.2.3.4" to emptySet()))["1.2.3.4"])
    }

    @Test fun mergeSimultaneousBlocks() {
        // تجربة 18/12: 63 و31 ميجا في نفس اللحظة ← قفلة واحدة 94
        val m = CfPolicy.mergeBlocks(listOf(Block(63 * MB, 19 * MIN, 1000), Block(31 * MB, 19 * MIN, 1500), Block(40 * MB, 5 * MIN, 1000 + 60 * MIN)))
        assertEquals(2, m.size)
        assertEquals(94 * MB, m[0].bytes)
        assertEquals((94 * MB * 0.7).toLong().coerceAtMost((40 * MB * 0.7).toLong()), CfPolicy.quota(m))
    }

    @Test fun factorsRankMostStableFirst() {
        // مدة النفق ثابتة (~20 دقيقة) والحجم متغيّر جداً ← مدة النفق الأول
        val ev = listOf(
            CfPolicy.Event(0, 1, 95 * MB, 20 * MIN, 40), CfPolicy.Event(0, 2, 18 * MB, 21 * MIN, 300), CfPolicy.Event(0, 1, 4 * MB, 19 * MIN, 120))
        assertEquals(CfPolicy.Factor.SESSION, CfPolicy.factors(ev).first().first)
    }

    @Test fun factorsIgnoreUnknownValues() {
        // أحداث قبل 2.99.17 (سياق مجهول = سالب) مابتدخلش
        val ev = listOf(CfPolicy.Event(0, -1, 95 * MB, -1, -1), CfPolicy.Event(0, 2, 18 * MB, 21 * MIN, 300), CfPolicy.Event(0, 1, 4 * MB, 19 * MIN, 120))
        val f = CfPolicy.factors(ev).map { it.first }
        assertEquals(listOf(CfPolicy.Factor.BYTES), f)
    }

    @Test fun modelClearOnlyForStableTrigger() {
        assertTrue(CfPolicy.modelClear(Trigger.BYTES))
        assertTrue(!CfPolicy.modelClear(Trigger.MIXED))
        assertTrue(!CfPolicy.modelClear(Trigger.UNKNOWN))
    }

    @Test fun realDataIsNotClear() {
        // بيانات 19/12 الحقيقية بعد دمج الأحداث: مش واضح ← مفيش تقييد
        val bl = CfPolicy.mergeBlocks(listOf(Block(95 * MB, 19 * MIN, 0), Block(4400 * 1024, 28 * MIN, 10 * HOUR), Block(13 * MB, 9 * MIN, 20 * HOUR), Block(5700 * 1024, 11 * MIN, 20 * HOUR + 5000)))
        assertEquals(3, bl.size)
        assertTrue(!CfPolicy.modelClear(CfPolicy.trigger(bl)))
    }

    @Test fun durFormat() {
        assertEquals("40 دقيقة", CfPolicy.dur(40 * MIN))
        assertEquals("2.5 ساعة", CfPolicy.dur((2.5 * HOUR).toLong()))
    }

    // 2.99.43 (problems.md #93): أكبر/أطول اتصال واحد وقت القفل
    @Test fun connStatsOnlyLiveOrJustEnded() {
        val now = 100 * MIN
        val c = listOf(
            CfPolicy.Conn(now - 26 * MIN, 0, 70 * MB),             // مفتوح: 26 دقيقة و70 ميجا
            CfPolicy.Conn(now - 40 * MIN, now - 2 * MIN, 5 * MB),  // اتقفل من دقيقتين (القفل موّته): 38 دقيقة
            CfPolicy.Conn(now - 60 * MIN, now - 20 * MIN, 300 * MB), // خلص من 20 دقيقة — مالوش دعوة
        )
        val (b, ms) = CfPolicy.connStats(c, now)
        assertEquals(70 * MB, b)
        assertEquals(38 * MIN, ms)
        assertEquals(-1L to -1L, CfPolicy.connStats(emptyList(), now))
    }

    @Test fun factorsIncludeSingleConnection() {
        // نفس أكبر اتصال تقريباً (30 ميجا) والحجم الكلي متغيّر ← «حجم أكبر اتصال واحد» الأثبت
        val ev = listOf(
            CfPolicy.Event(0, 1, 95 * MB, 20 * MIN, 40, 31 * MB, 9 * MIN), CfPolicy.Event(0, 2, 40 * MB, 50 * MIN, 300, 29 * MB, 30 * MIN),
            CfPolicy.Event(0, 1, 34 * MB, 5 * MIN, 120, 30 * MB, 2 * MIN))
        assertEquals(CfPolicy.Factor.CONN_BYTES, CfPolicy.factors(ev).first().first)
        // أحداث قديمة (من غير القياس) مابتدخلش في العامل الجديد
        val old = ev.map { it.copy(maxConnBytes = -1, maxConnMs = -1) }
        assertTrue(CfPolicy.factors(old).none { it.first == CfPolicy.Factor.CONN_BYTES || it.first == CfPolicy.Factor.CONN_TIME })
    }
}
