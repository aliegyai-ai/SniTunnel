package com.redteam.snitunnel.metergate.meter

// Meter v2 — 3 methodology implementations (docs/redesign.md §3.3).
// metergate exception — observation tool, Stage 0.3, removed at Stage 1b.

import com.redteam.snitunnel.metergate.NetKind
import com.redteam.snitunnel.metergate.NetworkKindApi
import com.redteam.snitunnel.metergate.TrafficCountersApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** نتيجة تنفيذ methodology: raw + algorithm verdict + confidence. */
data class MethodologyResult(
    val raw: Map<String, Long>,
    val algorithmVerdict: Verdict,
    val confidence: Double,
    val notes: String?
)

/** العقد العام لكل methodology. */
interface MethodologyExecutor {
    val id: Methodology
    suspend fun run(candidate: Candidate, cfg: MeterConfig, netKind: NetKind): MethodologyResult
    fun classify(raw: Map<String, Long>, cfg: MeterConfig): Pair<Verdict, Double>
}

// ======================================================================
// KERNEL_BYTES — v1's approach. دايماً Unknown — raw delta فقط.
// ======================================================================

class KernelBytesMethodology(
    private val counters: TrafficCountersApi,
    private val downloader: com.redteam.snitunnel.metergate.Downloader
) : MethodologyExecutor {

    override val id: Methodology = Methodology.KERNEL_BYTES

    override suspend fun run(candidate: Candidate, cfg: MeterConfig, netKind: NetKind): MethodologyResult {
        val raw = mutableMapOf<String, Long>()

        // الشرط: عدّاد متاح + شبكة خلوية — وإلا Unknown فوري
        if (!counters.isAvailable()) {
            raw["counter.available"] = 0L
            val (v, c) = classify(raw, cfg)
            return MethodologyResult(raw, v, c, "counter unavailable")
        }
        raw["counter.available"] = 1L
        raw["net.kind.cellular"] = if (netKind == NetKind.Cellular) 1L else 0L

        // noise window (configurable)
        val noiseMs = cfg.noiseWindowSeconds * 1000L
        val m0 = counters.mobileRx(); val t0 = counters.totalRx()
        delay(noiseMs)
        val m1 = counters.mobileRx(); val t1 = counters.totalRx()
        val noise = m1 - m0
        val totalMoved = t1 - t0
        raw["noise.mobile"] = noise
        raw["noise.total"] = totalMoved

        // التنزيل
        val f0 = counters.mobileRx()
        var downloaded = 0L
        var downloadFailed = false
        var downloadError: String? = null
        val attempt = downloader.download(candidate.url, cfg.downloadTargetBytes, 60_000L) {
            downloaded = it
        }
        when (attempt) {
            is com.redteam.snitunnel.metergate.DownloadOutcome.Ok -> {
                raw["download.bytes"] = attempt.bytes
                raw["download.requests"] = attempt.requests.toLong()
            }
            is com.redteam.snitunnel.metergate.DownloadOutcome.Failed -> {
                downloadFailed = true
                downloadError = attempt.reason
                raw["download.bytes"] = attempt.bytesSoFar
                raw["download.failed"] = 1L
            }
        }
        delay(cfg.flushSeconds * 1000L)
        val f1 = counters.mobileRx()
        val delta = f1 - f0
        raw["delta.mobile"] = delta

        val notes = buildString {
            if (downloadFailed) append("download failed: $downloadError; ")
            append("downloaded=${raw["download.bytes"] ?: 0L}B, delta=${delta}B, noise=${noise}B")
        }
        // KERNEL_BYTES دائماً Unknown — لا نلفّق verdict من raw delta
        val (v, c) = classify(raw, cfg)
        return MethodologyResult(raw, v, c, notes)
    }

    /** KERNEL_BYTES دايماً Unknown. (Ali spec Option B §6) */
    override fun classify(raw: Map<String, Long>, cfg: MeterConfig): Pair<Verdict, Double> {
        // الـraw بيحوي الـdelta للعرض، لكن verdict دايماً Unknown و confidence 0
        return Verdict.Unknown to 0.0
    }
}

// ======================================================================
// REACHABILITY_ONLY — GET الـURL. verdict حسب الـstatus.
// ======================================================================

class ReachabilityOnlyMethodology : MethodologyExecutor {

    override val id: Methodology = Methodology.REACHABILITY_ONLY

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .cache(null)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun run(candidate: Candidate, cfg: MeterConfig, netKind: NetKind): MethodologyResult {
        val raw = mutableMapOf<String, Long>()
        raw["net.kind.cellular"] = if (netKind == NetKind.Cellular) 1L else 0L
        val started = System.currentTimeMillis()
        var notes: String? = null
        val req = Request.Builder()
            .url(candidate.url)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Cache-Control", "no-store")
            .get()
            .build()
        try {
            withContext(Dispatchers.IO) {
                client.newCall(req).execute().use { resp ->
                    raw["http.code"] = resp.code.toLong()
                    raw["response.ms"] = (System.currentTimeMillis() - started)
                    // نقرأ byte واحد عشان نتأكد الاتصال فعلاً اكتمل
                    val body = resp.body
                    val sample = body?.byteStream()?.read() ?: -1
                    raw["body.first.byte"] = sample.toLong()
                }
            }
        } catch (e: javax.net.ssl.SSLException) {
            raw["error.ssl"] = 1L
            raw["response.ms"] = (System.currentTimeMillis() - started)
            notes = "SSL: ${e.javaClass.simpleName}: ${e.message?.take(80)}"
        } catch (e: java.net.SocketTimeoutException) {
            raw["error.timeout"] = 1L
            raw["response.ms"] = (System.currentTimeMillis() - started)
            notes = "timeout"
        } catch (e: java.net.ConnectException) {
            raw["error.connect_refused"] = 1L
            raw["response.ms"] = (System.currentTimeMillis() - started)
            notes = "connection refused"
        } catch (e: java.net.UnknownHostException) {
            raw["error.unknown_host"] = 1L
            raw["response.ms"] = (System.currentTimeMillis() - started)
            notes = "unknown host"
        } catch (e: Exception) {
            raw["error.io"] = 1L
            raw["response.ms"] = (System.currentTimeMillis() - started)
            notes = "${e.javaClass.simpleName}: ${e.message?.take(80)}"
        }
        val (v, c) = classify(raw, cfg)
        return MethodologyResult(raw, v, c, notes)
    }

    /**
     * التصنيف (Ali spec Option B §5):
     *   200 OK  → Unmetered (confidence 0.4 — إشارة ضعيفة، ممكن عادي)
     *   3xx     → Unmetered (confidence 0.4)
     *   timeout / connection refused → Metered (confidence 0.6 — إشارة أقوى، blocked)
     *   SSLError → Unknown
     *   أي حاجة تانية (4xx/5xx/unknown host/io) → Unknown
     */
    override fun classify(raw: Map<String, Long>, cfg: MeterConfig): Pair<Verdict, Double> {
        if ((raw["error.ssl"] ?: 0L) > 0L) return Verdict.Unknown to 0.0
        if ((raw["error.timeout"] ?: 0L) > 0L) return Verdict.Metered to 0.6
        if ((raw["error.connect_refused"] ?: 0L) > 0L) return Verdict.Metered to 0.6
        if ((raw["error.unknown_host"] ?: 0L) > 0L) return Verdict.Unknown to 0.0
        if ((raw["error.io"] ?: 0L) > 0L) return Verdict.Unknown to 0.0
        val code = raw["http.code"] ?: return Verdict.Unknown to 0.0
        return when (code) {
            in 200..299L -> Verdict.Unmetered to 0.4
            in 300..399L -> Verdict.Unmetered to 0.4
            in 400..599L -> Verdict.Unknown to 0.0
            else -> Verdict.Unknown to 0.0
        }
    }
}

// ======================================================================
// BILLING_MANUAL — flag-gated. ground truth لما User رصيد موجود.
// ======================================================================

class BillingManualMethodology(
    private val isEnabled: () -> Boolean
) : MethodologyExecutor {

    override val id: Methodology = Methodology.BILLING_MANUAL

    override suspend fun run(candidate: Candidate, cfg: MeterConfig, netKind: NetKind): MethodologyResult {
        if (!isEnabled()) {
            return MethodologyResult(
                raw = mapOf("flag.enabled" to 0L),
                algorithmVerdict = Verdict.Unknown,
                confidence = 0.0,
                notes = "BILLING_MANUAL disabled (billing_manual.enabled=false). " +
                    "تحتاج تفعيل الـflag في features.json ثم إدخال رصيد قبل/بعد القياس."
            )
        }
        // لو الـflag اتفعّل في المستقبل، الـmeasurement يحتاج inputs من UI
        // (قبل/بعد) اللي الـMeter بتحقنها قبل الـclassify. دلوقتي بس stub.
        return MethodologyResult(
            raw = mapOf("flag.enabled" to 1L),
            algorithmVerdict = Verdict.Unknown,
            confidence = 0.0,
            notes = "BILLING_MANUAL implementation pending. Enable in features.json then provide balance inputs."
        )
    }

    /**
     * BILLING_MANUAL يتوقّع في الـraw map:
     *   "billing.before" و "billing.after" (بالـMB أو أي unit متفق عليها)
     *   "billing.delta" = after - before
     */
    override fun classify(raw: Map<String, Long>, cfg: MeterConfig): Pair<Verdict, Double> {
        val delta = raw["billing.delta"] ?: return Verdict.Unknown to 0.0
        return when {
            delta == 0L -> Verdict.Unmetered to 0.95
            delta < 0L -> Verdict.Unknown to 0.0    // خطأ في الإدخال
            else -> Verdict.Metered to 0.95
        }
    }
}
