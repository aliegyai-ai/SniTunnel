package com.redteam.snitunnel.metergate.meter

// Meter v2 (docs/redesign.md §3) — data types.
// observation tool: Measurement + Verdict مفصولين + History + Override + Simulate.
// metergate exception — observation tool, Stage 0.3, removed at Stage 1b.

import com.redteam.snitunnel.metergate.NetKind

/** 3 منهجيات للقياس. BILLING_MANUAL ground truth؛ KERNEL_BYTES observation بس؛
 *  REACHABILITY_ONLY heuristic خفيف. */
enum class Methodology { KERNEL_BYTES, BILLING_MANUAL, REACHABILITY_ONLY }

/** تفسير القياس. UserVerified لما User overrides. */
enum class Verdict { Unmetered, Metered, Unknown, UserVerified }

/** جهة التفسير. UserVerified له الأولوية دايماً. */
enum class VerdictSource { Algorithm, User }

/**
 * المُرشّح — الـURL اللي نقيسه. v2 minimal — توسعة أكبر تيجي مع AddressStore.
 * - [url] الرابط الكامل (https://host/path).
 * - [label] اسم ودّي للعرض (اختياري، افتراضياً host).
 */
data class Candidate(
    val label: String,
    val url: String
) {
    companion object {
        fun fromUrl(url: String): Candidate {
            val host = runCatching { java.net.URL(url).host }.getOrDefault(url)
            return Candidate(label = host, url = url)
        }
    }
}

/** إعادة توجيه بواسطة المستخدم — يعلو على Algorithm verdict. */
data class UserOverride(
    val reason: String,
    val by: String,
    val at: String   // ISO-8601
)

/** قياس واحد — raw data + verdict + metadata. */
data class Measurement(
    val id: String,                    // UUID
    val timestamp: String,             // ISO-8601
    val candidate: Candidate,
    val methodology: Methodology,
    val netKind: NetKind,
    val raw: Map<String, Long>,        // methodology-specific values
    val verdict: Verdict,
    val verdictSource: VerdictSource,
    val confidence: Double,            // 0.0 .. 1.0
    val notes: String?,
    val userOverride: UserOverride?
)

/** إعدادات Meter — كلها قابلة للتعديل، تُحفظ في SharedPreferences. */
data class MeterConfig(
    val flushSeconds: Int = 8,
    val noiseWindowSeconds: Int = 30,
    val noiseThresholdBytes: Long = 30_000L,
    val unmeteredHighConfidenceBytes: Long = 20_000L,
    val unmeteredLowConfidenceBytes: Long = 50_000L,
    val meteredThresholdBytes: Long = 100_000L,
    val retryOnceAfterSeconds: Int = 20,
    val downloadTargetBytes: Long = 1_100_000L,
    val cacheDisabled: Boolean = true,
    val freeRefUrl: String? = null,
    val meteredRefUrl: String? = null
) {
    companion object {
        val DEFAULT = MeterConfig()
    }
}

/** فلتر للاستعلام عن الـhistory. null = لا تصفية. */
data class MeasurementFilter(
    val methodology: Methodology? = null,
    val verdict: Verdict? = null,
    val sinceIso: String? = null,
    val netKind: NetKind? = null,
    val candidateUrl: String? = null,
    val limit: Int = 100
)

/** مدخل للـsimulate — raw values + netKind بدون شبكة. */
data class SyntheticInput(
    val raw: Map<String, Long>,
    val netKind: NetKind
)

/** حالة Meter الحالية (shown في transparency panel). */
data class MeterState(
    val methodology: Methodology,
    val config: MeterConfig,
    val measurementCount: Int,
    val lastMeasurementAt: String?,
    val enabled: Boolean,
    val billingManualEnabled: Boolean
)
