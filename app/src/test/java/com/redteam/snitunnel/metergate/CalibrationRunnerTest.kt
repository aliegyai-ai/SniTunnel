package com.redteam.snitunnel.metergate

// Stage 0.0 tests (docs/redesign.md §10, Ali's reply §4-§5).
// 6 حالات إلزامية + حالات حدود إضافية. الـTrafficCounters و Downloader fakes.

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationRunnerTest {

    /** عدّاد قابل للبرمجة: بيرجّع قيم في قايمة بالتسلسل، وبعدين آخر قيمة بتتكرر. */
    private class FakeCounters(
        private val mobile: MutableList<Long> = mutableListOf(0L),
        private val total: MutableList<Long> = mutableListOf(0L)
    ) : TrafficCountersApi {
        override fun mobileRx(): Long = step(mobile)
        override fun totalRx(): Long = step(total)
        private fun step(list: MutableList<Long>) = if (list.size == 1) list[0] else list.removeAt(0)
    }

    private class FakeNet(var k: NetKind = NetKind.Cellular) : NetworkKindApi {
        override fun kind(): NetKind = k
    }

    private class FakeDownloader(
        var bytes: Long = 1_100_000L,
        var fail: Boolean = false
    ) : Downloader {
        override suspend fun download(url: String, targetBytes: Long, timeoutMsTotal: Long, onProgress: (Long) -> Unit): DownloadOutcome {
            if (fail) return DownloadOutcome.Failed("fake", 0, 0)
            onProgress(bytes); return DownloadOutcome.Ok(bytes, 1)
        }
    }

    private fun runner(
        counters: FakeCounters,
        net: FakeNet = FakeNet(),
        free: FakeDownloader = FakeDownloader(),
        meteredPrimary: FakeDownloader = FakeDownloader(bytes = 200_000L),
        meteredFallback: FakeDownloader = FakeDownloader(bytes = 200_000L)
    ) = CalibrationRunner(
        counters = counters, netKind = net,
        freeDownloader = free, meteredPrimary = meteredPrimary, meteredFallback = meteredFallback,
        noiseDurationMs = 20L, settleMs = 10L,
        nowIso = { "2026-12-27T00:00:00Z" }
    )

    // ---- §10: الحالات الستة الإلزامية ----

    @Test fun case1_wifi_returnsNotCellular() = runBlocking {
        val r = runner(FakeCounters(), net = FakeNet(NetKind.Wifi)).run()
        assertEquals(Verdict.ERROR, r.verdict)
        assertEquals(CalibrationError.NotCellular, r.error)
    }

    @Test fun case2_counterUnsupported_returnsCounterUnavailable() = runBlocking {
        val c = FakeCounters(mobile = mutableListOf(-1L), total = mutableListOf(-1L))
        val r = runner(c).run()
        assertEquals(Verdict.ERROR, r.verdict)
        assertEquals(CalibrationError.CounterUnavailable, r.error)
    }

    @Test fun case3_noise40KB_returnsDeviceBusy() = runBlocking {
        // mobile reads: availability-check (0), noise m0(0), noise m1(40KB), post-noise counters won't be reached
        val c = FakeCounters(
            mobile = mutableListOf(0L, 0L, 40_000L),
            total = mutableListOf(0L, 0L, 40_000L)
        )
        val r = runner(c).run()
        assertEquals(Verdict.ERROR, r.verdict)
        assertEquals(CalibrationError.DeviceBusy, r.error)
        assertEquals(40_000L, r.noiseBytes)
    }

    @Test fun case4_freeSmall_meteredLarge_returnsPASS() = runBlocking {
        // mobileRx reads order:
        //   isAvailable(1), noise m0(2), noise m1(3), free f0(4), free f1(5), metered mm0(6), metered mm1(7)
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 200L, 300L, 10_300L, 10_400L, 210_400L),
            total  = mutableListOf(0L, 100L, 200L)
        )
        val r = runner(c).run()
        assertEquals(Verdict.PASS, r.verdict)
        assertNull(r.error)
        assertEquals(true, r.freeRefUnmetered)
        assertEquals(true, r.meteredRefMetered)
        assertEquals(10_000L, r.freeDeltaBytes)
        assertEquals(200_000L, r.meteredDeltaBytes)
    }

    @Test fun case5_freeLarge_returnsFAIL_stopsBeforeMetered() = runBlocking {
        // free delta = 100_000 → FAIL
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 200L, 300L, 100_300L),
            total  = mutableListOf(0L, 100L, 200L)
        )
        val mpr = FakeDownloader(fail = true)  // لو الـtest كمل غلط هيفشل هنا
        val r = runner(c, meteredPrimary = mpr).run()
        assertEquals(Verdict.FAIL, r.verdict)
        assertEquals(false, r.freeRefUnmetered)
        // metered ما اتشغّلش (Ali §5)
        assertTrue(r.meteredRefSkipped)
        assertNull(r.meteredDeltaBytes)
        assertNull(r.error)
    }

    @Test fun case6_freeSmall_meteredSmall_returnsINCONCLUSIVE() = runBlocking {
        // free delta 10KB (pass)، metered delta 30KB (تحت الـthreshold 50KB) — Ali §4
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 200L, 300L, 10_300L, 10_400L, 40_400L),
            total  = mutableListOf(0L, 100L, 200L)
        )
        val r = runner(c).run()
        assertEquals(Verdict.INCONCLUSIVE_FREE_PASS, r.verdict)
        assertEquals(true, r.freeRefUnmetered)
        assertEquals(false, r.meteredRefMetered)
        assertEquals(30_000L, r.meteredDeltaBytes)
        assertTrue(r.okForGate)   // بنكمل لـ1a
    }

    // ---- حدود إضافية ----

    @Test fun meteredFails_fallsBackToSecondDownloader() = runBlocking {
        // primary بيفشل، fallback ناجح → الحكم على fallback
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 200L, 300L, 10_300L, 10_400L, 210_400L),
            total  = mutableListOf(0L, 100L, 200L)
        )
        val r = runner(
            c,
            meteredPrimary = FakeDownloader(fail = true),
            meteredFallback = FakeDownloader(bytes = 200_000L)
        ).run()
        assertEquals(Verdict.PASS, r.verdict)
        assertEquals(true, r.meteredRefMetered)
    }

    @Test fun meteredBothFail_marksSkipped_proceedsAsINCONCLUSIVE() = runBlocking {
        // free pass لكن primary + fallback الاتنين فشلوا → metered skipped → INCONCLUSIVE_FREE_PASS
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 200L, 300L, 10_300L, 10_400L, 10_400L),
            total  = mutableListOf(0L, 100L, 200L)
        )
        val r = runner(
            c,
            meteredPrimary = FakeDownloader(fail = true),
            meteredFallback = FakeDownloader(fail = true)
        ).run()
        assertEquals(Verdict.INCONCLUSIVE_FREE_PASS, r.verdict)
        assertTrue(r.meteredRefSkipped)
        assertNull(r.meteredDeltaBytes)
        assertNull(r.error)
        assertTrue(r.okForGate)
    }

    @Test fun counterReset_duringNoise_returnsCounterReset() = runBlocking {
        val c = FakeCounters(
            mobile = mutableListOf(0L, 1000L, 500L),  // noise delta = -500
            total  = mutableListOf(0L, 1000L, 500L)
        )
        val r = runner(c).run()
        assertEquals(Verdict.ERROR, r.verdict)
        assertEquals(CalibrationError.CounterReset, r.error)
    }

    @Test fun totalMovesButMobileDoesnt_returnsNotOnMobile() = runBlocking {
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 100L),   // mobile نايم
            total  = mutableListOf(0L, 100L, 1100L)   // total تحرك 1000
        )
        val r = runner(c).run()
        assertEquals(Verdict.ERROR, r.verdict)
        assertEquals(CalibrationError.NotOnMobile, r.error)
    }

    @Test fun freeDownloadFails_returnsDownloadFailed() = runBlocking {
        val c = FakeCounters(
            mobile = mutableListOf(0L, 100L, 200L),
            total  = mutableListOf(0L, 100L, 200L)
        )
        val r = runner(c, free = FakeDownloader(fail = true)).run()
        assertEquals(Verdict.ERROR, r.verdict)
        assertEquals(CalibrationError.DownloadFailed, r.error)
    }

    // ---- planprofile JSON ----

    @Test fun planProfile_passVerdict_containsExpectedFields() {
        val r = CalibrationResult(
            verdict = Verdict.PASS,
            freeRefUnmetered = true, meteredRefMetered = true, meteredRefSkipped = false,
            noiseBytes = 2_000L, freeDeltaBytes = 10_000L, meteredDeltaBytes = 200_000L,
            thresholdBytes = 50_000L, error = null, timestampIso = "2026-12-27T08:00:00Z"
        )
        val json = PlanProfileWriter.build(r)
        assertTrue(json.contains("\"mcc\": \"602\""))
        assertTrue(json.contains("\"mnc\": \"02\""))
        assertTrue(json.contains("\"web.vodafone.com.eg\""))
        assertTrue(json.contains("verdict=PASS"))
        assertTrue(json.contains("freeDelta=9KB") || json.contains("freeDelta=10KB"))
        assertNotNull(json)
    }
}
