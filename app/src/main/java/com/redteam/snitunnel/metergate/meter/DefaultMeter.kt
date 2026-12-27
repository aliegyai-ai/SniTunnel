package com.redteam.snitunnel.metergate.meter

// Meter v2 — interface + default impl (docs/redesign.md §3.2).
// metergate exception — observation tool, Stage 0.3, removed at Stage 1b.

import android.content.Context
import com.redteam.snitunnel.metergate.AndroidNetworkKind
import com.redteam.snitunnel.metergate.Features
import com.redteam.snitunnel.metergate.NetKind
import com.redteam.snitunnel.metergate.NetworkKindApi
import com.redteam.snitunnel.metergate.OkHttpDownloader
import com.redteam.snitunnel.metergate.TrafficCounters
import com.redteam.snitunnel.metergate.TrafficCountersApi
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** عقد Meter الكامل (Ali's Option B spec). */
interface Meter {
    // Config
    fun configure(cfg: MeterConfig)
    fun config(): MeterConfig
    fun resetConfig(): MeterConfig

    // References (shortcuts لـconfigure)
    fun setFreeRef(url: String)
    fun setMeteredRef(url: String)

    // Methodology
    fun setMethodology(m: Methodology)
    fun methodology(): Methodology
    fun availableMethodologies(): List<Methodology>

    // Measurement
    suspend fun measure(candidate: Candidate): Measurement
    suspend fun measureNow(candidate: Candidate, m: Methodology): Measurement

    // History
    fun measurements(filter: MeasurementFilter = MeasurementFilter()): List<Measurement>
    fun exportMeasurements(): String
    fun importMeasurements(json: String): Int

    // Override
    fun overrideVerdict(id: String, v: Verdict, reason: String, by: String): Measurement?
    fun clearOverride(id: String): Measurement?

    // Simulation
    fun simulate(candidate: Candidate, m: Methodology, synthetic: SyntheticInput): Measurement

    // Transparency
    fun state(): MeterState
    fun counters(): Map<String, Long>
}

/**
 * Default impl — بتجمع كل الحاجات.
 * الـdependencies قابلة للحقن للـtests.
 */
class DefaultMeter(
    private val history: History,
    private val configStore: MeterConfigStore,
    private val netKind: NetworkKindApi,
    private val counters: TrafficCountersApi,
    private val downloader: com.redteam.snitunnel.metergate.Downloader,
    private val billingManualEnabled: () -> Boolean,
    private val meterEnabled: () -> Boolean,
    private val clock: () -> String = JsonCodec::nowIso,
    private val idGen: () -> String = { UUID.randomUUID().toString() }
) : Meter {

    // Counters (transparency)
    private val cTotal = AtomicLong(0)
    private val cSimulations = AtomicLong(0)
    private val cOverrides = AtomicLong(0)
    private val cByMethodology = mutableMapOf<Methodology, AtomicLong>()
    private val cByVerdict = mutableMapOf<Verdict, AtomicLong>()

    init {
        Methodology.entries.forEach { cByMethodology[it] = AtomicLong(0) }
        Verdict.entries.forEach { cByVerdict[it] = AtomicLong(0) }
    }

    private val executors: Map<Methodology, MethodologyExecutor> = mapOf(
        Methodology.KERNEL_BYTES to KernelBytesMethodology(counters, downloader),
        Methodology.REACHABILITY_ONLY to ReachabilityOnlyMethodology(),
        Methodology.BILLING_MANUAL to BillingManualMethodology(billingManualEnabled)
    )

    // ---------- Config ----------
    override fun configure(cfg: MeterConfig) = configStore.save(cfg)
    override fun config(): MeterConfig = configStore.load()
    override fun resetConfig(): MeterConfig = configStore.reset()

    override fun setFreeRef(url: String) =
        configure(config().copy(freeRefUrl = url))
    override fun setMeteredRef(url: String) =
        configure(config().copy(meteredRefUrl = url))

    // ---------- Methodology ----------
    override fun setMethodology(m: Methodology) = configStore.setMethodology(m)
    override fun methodology(): Methodology = configStore.methodology()
    override fun availableMethodologies(): List<Methodology> = Methodology.entries

    // ---------- Measurement ----------
    override suspend fun measure(candidate: Candidate): Measurement =
        measureNow(candidate, methodology())

    override suspend fun measureNow(candidate: Candidate, m: Methodology): Measurement {
        val exec = executors[m] ?: error("Unknown methodology: $m")
        val cfg = config()
        val netK = netKind.kind()
        val result = exec.run(candidate, cfg, netK)
        val meas = Measurement(
            id = idGen(), timestamp = clock(),
            candidate = candidate, methodology = m, netKind = netK,
            raw = result.raw, verdict = result.algorithmVerdict,
            verdictSource = VerdictSource.Algorithm,
            confidence = result.confidence,
            notes = result.notes, userOverride = null
        )
        history.save(meas)
        bump(meas)
        return meas
    }

    // ---------- History ----------
    override fun measurements(filter: MeasurementFilter): List<Measurement> = history.list(filter)
    override fun exportMeasurements(): String = history.exportJson()
    override fun importMeasurements(json: String): Int = history.importJson(json)

    // ---------- Override ----------
    override fun overrideVerdict(id: String, v: Verdict, reason: String, by: String): Measurement? {
        val cur = history.get(id) ?: return null
        val newMeas = cur.copy(
            verdict = if (v == Verdict.UserVerified) v else v,   // نسمح بأي verdict بما فيه UserVerified
            verdictSource = VerdictSource.User,
            userOverride = UserOverride(reason = reason, by = by, at = clock())
        )
        history.update(newMeas)
        cOverrides.incrementAndGet()
        return newMeas
    }

    override fun clearOverride(id: String): Measurement? {
        val cur = history.get(id) ?: return null
        // نعيد الـverdict من الـmethodology algorithm على نفس الـraw
        val exec = executors[cur.methodology] ?: return cur
        val (v, c) = exec.classify(cur.raw, config())
        val restored = cur.copy(
            verdict = v, verdictSource = VerdictSource.Algorithm,
            confidence = c, userOverride = null
        )
        history.update(restored)
        return restored
    }

    // ---------- Simulate ----------
    override fun simulate(candidate: Candidate, m: Methodology, synthetic: SyntheticInput): Measurement {
        val exec = executors[m] ?: error("Unknown methodology: $m")
        val (v, c) = exec.classify(synthetic.raw, config())
        val meas = Measurement(
            id = idGen(), timestamp = clock(),
            candidate = candidate, methodology = m, netKind = synthetic.netKind,
            raw = synthetic.raw, verdict = v,
            verdictSource = VerdictSource.Algorithm,
            confidence = c,
            notes = "simulated", userOverride = null
        )
        history.save(meas)
        bump(meas)
        cSimulations.incrementAndGet()
        return meas
    }

    // ---------- Transparency ----------
    override fun state(): MeterState = MeterState(
        methodology = methodology(),
        config = config(),
        measurementCount = history.count(),
        lastMeasurementAt = history.lastAt(),
        enabled = meterEnabled(),
        billingManualEnabled = billingManualEnabled()
    )

    override fun counters(): Map<String, Long> = buildMap {
        put("measurements.total", cTotal.get())
        put("simulations.total", cSimulations.get())
        put("overrides.total", cOverrides.get())
        Methodology.entries.forEach { m ->
            put("measurements.by_methodology.${m.name}", cByMethodology[m]!!.get())
        }
        Verdict.entries.forEach { v ->
            put("measurements.by_verdict.${v.name}", cByVerdict[v]!!.get())
        }
    }

    private fun bump(m: Measurement) {
        cTotal.incrementAndGet()
        cByMethodology[m.methodology]?.incrementAndGet()
        cByVerdict[m.verdict]?.incrementAndGet()
    }

    companion object {
        /** factory للإنتاج — بيبني DefaultMeter بكل الـreal dependencies. */
        fun forProduction(ctx: Context): DefaultMeter = DefaultMeter(
            history = SqliteHistory(ctx),
            configStore = AndroidMeterConfigStore(ctx),
            netKind = AndroidNetworkKind(ctx),
            counters = TrafficCounters,
            downloader = OkHttpDownloader(),
            billingManualEnabled = { billingManualEnabled(ctx) },
            meterEnabled = { Features.meterEnabled(ctx) }
        )

        /** قراءة الـflag من features.json. */
        fun billingManualEnabled(ctx: Context): Boolean = runCatching {
            ctx.assets.open("config/features.json").bufferedReader().use {
                org.json.JSONObject(it.readText()).optBoolean("billing_manual.enabled", false)
            }
        }.getOrDefault(false)
    }
}
