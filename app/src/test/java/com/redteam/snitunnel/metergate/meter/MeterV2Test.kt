package com.redteam.snitunnel.metergate.meter

// Meter v2 unit tests (Ali's Option B spec §4).
// بتختبر: KERNEL_BYTES delta>0 verdict=Unknown، REACHABILITY classify مع بدايل،
// simulate، override + clearOverride، export/import round-trip، counters.

import com.redteam.snitunnel.metergate.DownloadOutcome
import com.redteam.snitunnel.metergate.Downloader
import com.redteam.snitunnel.metergate.NetKind
import com.redteam.snitunnel.metergate.NetworkKindApi
import com.redteam.snitunnel.metergate.TrafficCountersApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeterV2Test {

    // ---- fakes ----

    private class FakeCounters(
        private val mobile: MutableList<Long>,
        private val total: MutableList<Long>
    ) : TrafficCountersApi {
        override fun mobileRx(): Long = step(mobile)
        override fun totalRx(): Long = step(total)
        private fun step(l: MutableList<Long>) = if (l.size == 1) l[0] else l.removeAt(0)
    }
    private class FakeNet(var k: NetKind = NetKind.Cellular) : NetworkKindApi {
        override fun kind(): NetKind = k
    }
    private class FakeDownloader(var bytes: Long = 1_100_000L, var fail: Boolean = false) : Downloader {
        override suspend fun download(url: String, targetBytes: Long, timeoutMsTotal: Long, onProgress: (Long) -> Unit): DownloadOutcome {
            return if (fail) DownloadOutcome.Failed("fake", 0, 0) else {
                onProgress(bytes); DownloadOutcome.Ok(bytes, 1)
            }
        }
    }
    private class FakeConfigStore(initial: MeterConfig = MeterConfig(noiseWindowSeconds = 0, flushSeconds = 0)) {
        var cfg = initial
        var methodology = Methodology.REACHABILITY_ONLY
    }

    private fun meter(
        counters: TrafficCountersApi = FakeCounters(mutableListOf(0), mutableListOf(0)),
        net: NetworkKindApi = FakeNet(),
        downloader: Downloader = FakeDownloader(),
        history: History = InMemoryHistory(),
        billingEnabled: Boolean = false,
        enabled: Boolean = true,
        cfg: MeterConfig = MeterConfig(noiseWindowSeconds = 0, flushSeconds = 0)
    ): Pair<DefaultMeter, History> {
        var i = 0
        val m = DefaultMeter(
            history = history,
            configStore = InMemoryConfigStore(cfg),
            netKind = net,
            counters = counters,
            downloader = downloader,
            billingManualEnabled = { billingEnabled },
            meterEnabled = { enabled },
            clock = { "2026-12-27T00:00:00Z" },
            idGen = { i++; "id-$i" }
        )
        return m to history
    }

    /** In-memory MeterConfigStore للـtests (JVM بدون Context). */
    private class InMemoryConfigStore(initial: MeterConfig) : MeterConfigStore {
        private var cfg = initial
        private var m = Methodology.REACHABILITY_ONLY
        override fun load(): MeterConfig = cfg
        override fun save(c: MeterConfig) { cfg = c }
        override fun reset(): MeterConfig { cfg = MeterConfig.DEFAULT; return cfg }
        override fun methodology(): Methodology = m
        override fun setMethodology(mm: Methodology) { m = mm }
    }

    // ---- KERNEL_BYTES ----

    @Test fun kernelBytes_withRealDelta_verdictIsUnknown_rawContainsDelta() = runBlocking {
        // mobileRx reads: isAvailable(1), noise m0(2), noise m1(3), f0(4), f1(5)
        // noise=100, delta=50000 — بس verdict=Unknown بـأى حال
        val c = FakeCounters(
            mutableListOf(0L, 100L, 200L, 300L, 50_300L),
            mutableListOf(0L, 100L, 200L)
        )
        val (m, _) = meter(counters = c, downloader = FakeDownloader(bytes = 1_100_000L))
        val meas = m.measureNow(Candidate.fromUrl("https://web.vodafone.com.eg/en/home"), Methodology.KERNEL_BYTES)
        assertEquals(Verdict.Unknown, meas.verdict)
        assertEquals(VerdictSource.Algorithm, meas.verdictSource)
        assertEquals(0.0, meas.confidence, 0.0001)
        assertEquals(50_000L, meas.raw["delta.mobile"])
        assertEquals(1_100_000L, meas.raw["download.bytes"])
        assertEquals(100L, meas.raw["noise.mobile"])
    }

    @Test fun kernelBytes_counterUnavailable_rawFlagsAndStillUnknown() = runBlocking {
        val c = FakeCounters(mutableListOf(-1L), mutableListOf(-1L))
        val (m, _) = meter(counters = c)
        val meas = m.measureNow(Candidate.fromUrl("https://x/"), Methodology.KERNEL_BYTES)
        assertEquals(Verdict.Unknown, meas.verdict)
        assertEquals(0L, meas.raw["counter.available"])
    }

    // ---- REACHABILITY_ONLY classification ----

    @Test fun reachability_classify_200_isUnmetered() {
        val r = ReachabilityOnlyMethodology()
        val (v, c) = r.classify(mapOf("http.code" to 200L, "response.ms" to 50L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Unmetered, v); assertTrue(c > 0)
    }

    @Test fun reachability_classify_302_isUnmetered() {
        val r = ReachabilityOnlyMethodology()
        val (v, _) = r.classify(mapOf("http.code" to 302L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Unmetered, v)
    }

    @Test fun reachability_classify_timeout_isMetered() {
        val r = ReachabilityOnlyMethodology()
        val (v, c) = r.classify(mapOf("error.timeout" to 1L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Metered, v); assertTrue(c > 0)
    }

    @Test fun reachability_classify_connectRefused_isMetered() {
        val r = ReachabilityOnlyMethodology()
        val (v, _) = r.classify(mapOf("error.connect_refused" to 1L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Metered, v)
    }

    @Test fun reachability_classify_ssl_isUnknown() {
        val r = ReachabilityOnlyMethodology()
        val (v, c) = r.classify(mapOf("error.ssl" to 1L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Unknown, v); assertEquals(0.0, c, 0.0001)
    }

    @Test fun reachability_classify_unknownHost_isUnknown() {
        val r = ReachabilityOnlyMethodology()
        val (v, _) = r.classify(mapOf("error.unknown_host" to 1L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Unknown, v)
    }

    @Test fun reachability_classify_4xx_isUnknown() {
        val r = ReachabilityOnlyMethodology()
        val (v, _) = r.classify(mapOf("http.code" to 404L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Unknown, v)
    }

    // ---- BILLING_MANUAL ----

    @Test fun billingManual_flagOff_returnsUnknownWithNote() = runBlocking {
        val (m, _) = meter(billingEnabled = false)
        val meas = m.measureNow(Candidate.fromUrl("https://x/"), Methodology.BILLING_MANUAL)
        assertEquals(Verdict.Unknown, meas.verdict)
        assertEquals(0L, meas.raw["flag.enabled"])
        assertNotNull(meas.notes)
        assertTrue(meas.notes!!.contains("disabled"))
    }

    @Test fun billingManual_classify_deltaZero_isUnmetered() {
        val b = BillingManualMethodology { true }
        val (v, c) = b.classify(mapOf("billing.delta" to 0L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Unmetered, v); assertTrue(c > 0.9)
    }

    @Test fun billingManual_classify_deltaPositive_isMetered() {
        val b = BillingManualMethodology { true }
        val (v, _) = b.classify(mapOf("billing.delta" to 50L), MeterConfig.DEFAULT)
        assertEquals(Verdict.Metered, v)
    }

    // ---- simulate ----

    @Test fun simulate_reachability200_givesUnmetered_noNetwork() {
        val (m, h) = meter()
        val meas = m.simulate(
            Candidate.fromUrl("https://sim/"),
            Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular)
        )
        assertEquals(Verdict.Unmetered, meas.verdict)
        assertEquals("simulated", meas.notes)
        assertEquals(1, h.count())
    }

    @Test fun simulate_kernelBytes_alwaysUnknownRegardlessOfInputs() {
        val (m, _) = meter()
        val meas = m.simulate(
            Candidate.fromUrl("https://sim/"),
            Methodology.KERNEL_BYTES,
            SyntheticInput(mapOf("delta.mobile" to 10L), NetKind.Cellular)
        )
        assertEquals(Verdict.Unknown, meas.verdict)
    }

    @Test fun simulate_bumpsSimulationsCounter() {
        val (m, _) = meter()
        m.simulate(Candidate.fromUrl("https://sim/"), Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular))
        assertEquals(1L, m.counters()["simulations.total"])
        assertEquals(1L, m.counters()["measurements.total"])
    }

    // ---- override / clearOverride ----

    @Test fun override_marksVerdictSourceUser_savesInHistory() = runBlocking {
        val (m, h) = meter()
        val meas = m.simulate(Candidate.fromUrl("https://sim/"), Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular))
        val over = m.overrideVerdict(meas.id, Verdict.Metered, "verified manually from quota page", "ali")
        assertNotNull(over)
        assertEquals(Verdict.Metered, over!!.verdict)
        assertEquals(VerdictSource.User, over.verdictSource)
        assertNotNull(over.userOverride)
        assertEquals("ali", over.userOverride!!.by)
        val stored = h.get(meas.id)!!
        assertEquals(VerdictSource.User, stored.verdictSource)
        assertEquals(Verdict.Metered, stored.verdict)
    }

    @Test fun clearOverride_restoresAlgorithmVerdict() = runBlocking {
        val (m, h) = meter()
        val meas = m.simulate(Candidate.fromUrl("https://sim/"), Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular))
        m.overrideVerdict(meas.id, Verdict.Metered, "test", "ali")
        val restored = m.clearOverride(meas.id)!!
        assertEquals(Verdict.Unmetered, restored.verdict)
        assertEquals(VerdictSource.Algorithm, restored.verdictSource)
        assertNull(restored.userOverride)
        assertEquals(Verdict.Unmetered, h.get(meas.id)!!.verdict)
    }

    @Test fun override_bumpsOverridesCounter() {
        val (m, _) = meter()
        val meas = m.simulate(Candidate.fromUrl("https://sim/"), Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular))
        m.overrideVerdict(meas.id, Verdict.UserVerified, "r", "ali")
        assertEquals(1L, m.counters()["overrides.total"])
    }

    // ---- export / import round-trip ----

    @Test fun exportImport_roundTrip_preservesAllFields() {
        val (m1, _) = meter()
        val meas = m1.simulate(Candidate.fromUrl("https://sim/"), Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular))
        m1.overrideVerdict(meas.id, Verdict.UserVerified, "test", "ali")
        val exported = m1.exportMeasurements()

        val (m2, h2) = meter(history = InMemoryHistory())
        val n = m2.importMeasurements(exported)
        assertEquals(1, n)
        val imported = h2.get(meas.id)
        assertNotNull(imported)
        assertEquals(Verdict.UserVerified, imported!!.verdict)
        assertEquals(VerdictSource.User, imported.verdictSource)
        val userOverride = checkNotNull(imported.userOverride)
        assertEquals("ali", userOverride.by)
        assertEquals("test", userOverride.reason)
        assertEquals(mapOf("http.code" to 200L), imported.raw)
    }

    // ---- state / counters ----

    @Test fun state_reportsCurrentConfigAndMethodology() {
        val (m, _) = meter()
        m.setMethodology(Methodology.KERNEL_BYTES)
        val s = m.state()
        assertEquals(Methodology.KERNEL_BYTES, s.methodology)
        assertEquals(0, s.measurementCount)
        assertNull(s.lastMeasurementAt)
        assertFalse(s.billingManualEnabled)
    }

    @Test fun measurementFilter_byMethodology() {
        val (m, _) = meter()
        m.simulate(Candidate.fromUrl("https://a/"), Methodology.REACHABILITY_ONLY,
            SyntheticInput(mapOf("http.code" to 200L), NetKind.Cellular))
        m.simulate(Candidate.fromUrl("https://b/"), Methodology.KERNEL_BYTES,
            SyntheticInput(mapOf("delta.mobile" to 5L), NetKind.Cellular))
        val kernels = m.measurements(MeasurementFilter(methodology = Methodology.KERNEL_BYTES))
        assertEquals(1, kernels.size)
        assertEquals("https://b/", kernels[0].candidate.url)
    }
}
