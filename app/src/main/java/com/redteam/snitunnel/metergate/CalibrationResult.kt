package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §5-§7, Ali's reply §4-§5) — data types.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

/** أسباب فشل البوابة قبل ما يبقى فيه حكم (gate couldn't run). */
enum class CalibrationError {
    NotCellular,          // wifi / ethernet / none / VPN
    CounterUnavailable,   // TrafficStats.getMobileRxBytes() == -1
    CounterReset,         // delta سالب — meter reset أو rollover
    NotOnMobile,          // total تحرك والـmobile لأ
    DeviceBusy,           // noise > 30KB في 30s
    DownloadFailed,       // فشل تنزيل المرجع (المجاني بس — المحتسب بيروح لـSKIPPED)
    Inconclusive          // لـspec compatibility — غير مستخدمة مع الـverdict الجديد
}

/**
 * الحكم النهائي للبوابة (Ali's reply §4):
 *  - [PASS]                    free pass + metered pass (كلاهما كما توقعنا)
 *  - [INCONCLUSIVE_FREE_PASS]  free pass + metered skipped أو تحت الحد
 *                              → نكمل لـ1a مع ملاحظة في HANDOFF
 *  - [FAIL]                    free NOT pass → بيبطّل Meter design، problems.md #148
 *  - [ERROR]                   البوابة ما قدرتش تجري (شوف [CalibrationError])
 */
enum class Verdict { PASS, INCONCLUSIVE_FREE_PASS, FAIL, ERROR }

/** نتيجة تشغيل واحد للبوابة. كل الحقول الخام محفوظة عشان problems.md. */
data class CalibrationResult(
    val verdict: Verdict,
    val freeRefUnmetered: Boolean?,
    val meteredRefMetered: Boolean?,
    val meteredRefSkipped: Boolean = false,
    val noiseBytes: Long,
    val freeDeltaBytes: Long?,
    val meteredDeltaBytes: Long?,
    val thresholdBytes: Long,
    val error: CalibrationError?,
    val timestampIso: String,
    /** الـURL اللي نجح في تنزيل المرجع المجاني (null لو كله فشل). */
    val freeUrlUsed: String? = null,
    /** تفاصيل آخر فشل تنزيل للمرجع المجاني (http_404 / io_UnknownHostException …). */
    val freeDownloadError: String? = null,
    /** تفاصيل آخر فشل تنزيل للمرجع المحتسب (لو فشل). */
    val meteredDownloadError: String? = null
) {
    /** PASS أو INCONCLUSIVE_FREE_PASS = planprofile يتكتب و1a تتفتح. */
    val okForGate: Boolean
        get() = verdict == Verdict.PASS || verdict == Verdict.INCONCLUSIVE_FREE_PASS
}
