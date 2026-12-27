package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §5-§7, Ali's reply §1-§5, §7) — بوابة المعايرة.
// الحكم الوحيد = free ref delta. metered ref إضافي بس.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** مراحل التشغيل — بتبعتها الـUI لأظهار شريط التقدم. */
sealed class CalibrationPhase {
    object Idle : CalibrationPhase()
    object ValidatingNet : CalibrationPhase()
    data class MeasuringNoise(val remainingSec: Int) : CalibrationPhase()
    data class FreeRef(val bytes: Long) : CalibrationPhase()
    data class MeteredRef(val bytes: Long, val fallbackActive: Boolean) : CalibrationPhase()
    object Settling : CalibrationPhase()
    data class Done(val result: CalibrationResult) : CalibrationPhase()
}

/**
 * منفّذ البوابة. كل الـdependencies بتتحقن عشان الاختبار.
 *
 * عقود:
 *  - free ref = الحكم الوحيد. لو free pass + metered pass → PASS.
 *                              لو free pass + metered skipped/تحت الحد → INCONCLUSIVE_FREE_PASS.
 *                              لو free NOT pass → FAIL (ما تشغّلش metered — Ali §5).
 *  - threshold = max(50_000 bytes, 2 * noise).
 *  - الـdelta السالب → CounterReset. total > 0 + mobile == 0 → NotOnMobile.
 */
class CalibrationRunner(
    private val counters: TrafficCountersApi,
    private val netKind: NetworkKindApi,
    private val freeDownloader: Downloader,
    private val meteredPrimary: Downloader,
    private val meteredFallback: Downloader,
    /** قايمة URLs للمرجع المجاني — بيتجرّبوا بالترتيب، أول واحد يرجع bytes = المعتمد. */
    private val freeUrls: List<String> = DEFAULT_FREE_URLS,
    private val meteredUrl: String = DEFAULT_METERED_URL,
    private val noiseDurationMs: Long = 30_000L,
    private val settleMs: Long = 8_000L,
    private val freeTargetBytes: Long = 1_100_000L,
    private val meteredTargetBytes: Long = 120_000L,
    private val freeTimeoutMs: Long = 60_000L,
    private val meteredTimeoutMs: Long = 120_000L,
    private val deviceBusyLimitBytes: Long = 30_000L,
    private val minThresholdBytes: Long = 50_000L,
    private val nowIso: () -> String = ::defaultIso,
    private val onPhase: (CalibrationPhase) -> Unit = {}
) {

    companion object {
        /** القيم الافتراضية لـUI (نص متعدد الأسطر). المستخدم يقدر يعدّل. */
        val DEFAULT_FREE_URLS = listOf(
            "https://web.vodafone.com.eg/en/home",
            "https://web.vodafone.com.eg/",
            "https://www.vodafone.com.eg/",
            "http://web.vodafone.com.eg/en/home"
        )
        const val DEFAULT_METERED_URL = "https://example.com/"
        /** speedtest IP — نعدّي عليه بـSNI = example.com (dnsMap في Downloader). */
        const val METERED_REF_FALLBACK_IP = "104.17.148.22"

        private fun defaultIso(): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date())
        }
    }

    suspend fun run(): CalibrationResult {
        onPhase(CalibrationPhase.ValidatingNet)

        // Step 1 — net_kind gate
        val kind = netKind.kind()
        if (kind != NetKind.Cellular) {
            return finish(CalibrationError.NotCellular, noise = 0L, threshold = 0L)
        }

        // Step 2 — counter availability
        if (!counters.isAvailable()) {
            return finish(CalibrationError.CounterUnavailable, noise = 0L, threshold = 0L)
        }

        // Step 3 — noise measurement
        val noiseSec = (noiseDurationMs / 1000L).toInt().coerceAtLeast(1)
        onPhase(CalibrationPhase.MeasuringNoise(noiseSec))
        val m0 = counters.mobileRx()
        val t0 = counters.totalRx()
        // نحدّث الـUI كل ثانية
        val step = 1_000L
        var elapsed = 0L
        while (elapsed < noiseDurationMs) {
            val slice = minOf(step, noiseDurationMs - elapsed)
            delay(slice)
            elapsed += slice
            onPhase(CalibrationPhase.MeasuringNoise(((noiseDurationMs - elapsed) / 1000L).toInt()))
        }
        val m1 = counters.mobileRx()
        val t1 = counters.totalRx()
        val noise = m1 - m0
        val totalMoved = t1 - t0

        if (noise < 0 || totalMoved < 0) {
            return finish(CalibrationError.CounterReset, noise = noise, threshold = 0L)
        }
        if (totalMoved > 0 && noise == 0L) {
            // الـtotal اتحرك والـmobile لأ = مش على خلية فعلاً
            return finish(CalibrationError.NotOnMobile, noise = noise, threshold = 0L)
        }
        if (noise > deviceBusyLimitBytes) {
            return finish(CalibrationError.DeviceBusy, noise = noise, threshold = 0L)
        }

        val threshold = maxOf(minThresholdBytes, 2 * noise)

        // Step 4 — free reference test — نجرّب كل URLs بالترتيب، أول واحد ناجح يبقى المعتمد
        onPhase(CalibrationPhase.FreeRef(0L))
        val f0 = counters.mobileRx()
        var freeUrlUsed: String? = null
        var lastFreeError: String = "no_url_configured"
        for (url in freeUrls) {
            val cleaned = url.trim()
            if (cleaned.isEmpty()) continue
            val attempt = freeDownloader.download(cleaned, freeTargetBytes, freeTimeoutMs) {
                onPhase(CalibrationPhase.FreeRef(it))
            }
            if (attempt is DownloadOutcome.Ok) {
                freeUrlUsed = cleaned
                break
            }
            if (attempt is DownloadOutcome.Failed) {
                lastFreeError = "${attempt.reason} @ ${shortUrl(cleaned)}"
            }
        }
        if (freeUrlUsed == null) {
            return finish(
                CalibrationError.DownloadFailed,
                noise = noise,
                threshold = threshold,
                freeDownloadError = lastFreeError
            )
        }
        onPhase(CalibrationPhase.Settling)
        delay(settleMs)
        val f1 = counters.mobileRx()
        if (f1 < f0) {
            return finish(
                CalibrationError.CounterReset,
                noise = noise,
                threshold = threshold,
                freeUrlUsed = freeUrlUsed
            )
        }
        val freeDelta = f1 - f0
        val freeUnmetered = freeDelta < threshold

        // Ali §5: لو free فشل، متشغّلش metered. السبب: TrafficStats بيعدّ zero-rated كمان.
        if (!freeUnmetered) {
            val r = CalibrationResult(
                verdict = Verdict.FAIL,
                freeRefUnmetered = false,
                meteredRefMetered = null,
                meteredRefSkipped = true,
                noiseBytes = noise,
                freeDeltaBytes = freeDelta,
                meteredDeltaBytes = null,
                thresholdBytes = threshold,
                error = null,
                timestampIso = nowIso(),
                freeUrlUsed = freeUrlUsed
            )
            onPhase(CalibrationPhase.Done(r))
            return r
        }

        // Step 5 — metered reference (بدأ بالأساسي، لو فشل جرّب الـfallback IP)
        onPhase(CalibrationPhase.MeteredRef(0L, fallbackActive = false))
        val mm0 = counters.mobileRx()
        var meteredError: String? = null

        val primary = meteredPrimary.download(meteredUrl, meteredTargetBytes, meteredTimeoutMs) {
            onPhase(CalibrationPhase.MeteredRef(it, fallbackActive = false))
        }
        val meteredDl: DownloadOutcome = if (primary is DownloadOutcome.Ok) {
            primary
        } else {
            if (primary is DownloadOutcome.Failed) meteredError = "primary:${primary.reason}"
            onPhase(CalibrationPhase.MeteredRef(0L, fallbackActive = true))
            val fb = meteredFallback.download(meteredUrl, meteredTargetBytes, meteredTimeoutMs) {
                onPhase(CalibrationPhase.MeteredRef(it, fallbackActive = true))
            }
            if (fb is DownloadOutcome.Failed) meteredError = "${meteredError ?: ""} fallback:${fb.reason}"
            fb
        }

        onPhase(CalibrationPhase.Settling)
        delay(settleMs)
        val mm1 = counters.mobileRx()

        val meteredSkipped: Boolean
        val meteredDelta: Long?
        val meteredMetered: Boolean?

        if (meteredDl !is DownloadOutcome.Ok) {
            meteredSkipped = true
            meteredDelta = null
            meteredMetered = null
        } else if (mm1 < mm0) {
            // counter reset أثناء metered ref — نعتبرها skipped
            meteredSkipped = true
            meteredDelta = null
            meteredMetered = null
        } else {
            meteredSkipped = false
            meteredDelta = mm1 - mm0
            meteredMetered = meteredDelta >= threshold
        }

        // الحكم النهائي
        val verdict = when {
            meteredMetered == true -> Verdict.PASS
            else -> Verdict.INCONCLUSIVE_FREE_PASS   // metered skipped أو تحت الحد — Ali §4
        }

        val r = CalibrationResult(
            verdict = verdict,
            freeRefUnmetered = true,
            meteredRefMetered = meteredMetered,
            meteredRefSkipped = meteredSkipped,
            noiseBytes = noise,
            freeDeltaBytes = freeDelta,
            meteredDeltaBytes = meteredDelta,
            thresholdBytes = threshold,
            error = null,
            timestampIso = nowIso(),
            freeUrlUsed = freeUrlUsed,
            meteredDownloadError = meteredError
        )
        onPhase(CalibrationPhase.Done(r))
        return r
    }

    private fun finish(
        err: CalibrationError,
        noise: Long,
        threshold: Long,
        freeUrlUsed: String? = null,
        freeDownloadError: String? = null
    ): CalibrationResult {
        val r = CalibrationResult(
            verdict = Verdict.ERROR,
            freeRefUnmetered = null,
            meteredRefMetered = null,
            meteredRefSkipped = false,
            noiseBytes = noise,
            freeDeltaBytes = null,
            meteredDeltaBytes = null,
            thresholdBytes = threshold,
            error = err,
            timestampIso = nowIso(),
            freeUrlUsed = freeUrlUsed,
            freeDownloadError = freeDownloadError
        )
        onPhase(CalibrationPhase.Done(r))
        return r
    }

    private fun shortUrl(url: String): String = runCatching {
        val u = java.net.URL(url)
        "${u.protocol}://${u.host}${if (u.path.length > 20) u.path.take(20) + "…" else u.path}"
    }.getOrDefault(url.take(40))
}
