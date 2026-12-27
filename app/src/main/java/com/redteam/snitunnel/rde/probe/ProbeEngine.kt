package com.redteam.snitunnel.rde.probe

// RDE Phase 1b — ProbeEngine interface (العقد الرسمي)
// جدولة وتجميع وحدود زمنية فقط. ممنوع فتح سوكيت هنا. snscan هو المالك
// الوحيد للسوكيت والبصمة والتصنيف (redesign.md §2.1). أي كلاس في الـpackage ده
// بيفتح سوكيت/HTTP = failure في tools/ci_no_socket.sh.
//
// الحدود الموحّدة (redesign.md §2.2):
//   maxConcurrent = 50 ، timeout = 4s ، overridable عبر cfg فقط.

interface ProbeEngine {

    suspend fun dns(
        names: List<String>,
        resolver: Resolver,
    ): Map<String, List<IP>>

    suspend fun cf(
        targets: List<IP>,
        port: Int,
    ): List<Edge>

    suspend fun tls(
        targets: List<IP>,
        sni: String,
        opts: TlsOpts,
    ): Map<IP, TlsResult>

    suspend fun quic(
        targets: List<IP>,
    ): Map<IP, Reach>

    suspend fun speed(
        target: IP,
        cfg: SpeedCfg,
    ): Mbps
}

// ---- types ----

@JvmInline value class IP(val v: String)
@JvmInline value class Mbps(val v: Double)

enum class Resolver { System, DoH, DoT, DoH3 }

data class Edge(val ip: IP, val ms: Int, val loss: Double)

data class TlsOpts(
    val fragment: Boolean = false,
    val ech: Boolean = false,
    val clientHelloShape: Shape = Shape.Chrome,
)

enum class Shape { Chrome, Firefox, Safari, Raw }

sealed class TlsResult {
    abstract val ms: Int
    abstract val fp: Fingerprint?

    data class Ok(override val ms: Int, override val fp: Fingerprint?) : TlsResult()
    data class SniRefused(override val ms: Int, override val fp: Fingerprint? = null) : TlsResult()
    data class Timeout(override val ms: Int, override val fp: Fingerprint? = null) : TlsResult()
    data class Reset(override val ms: Int, override val fp: Fingerprint? = null) : TlsResult()
}

data class Fingerprint(val ja4: String?, val ja4h: String? = null)

enum class Reach { Open, Closed, Blocked, Unknown }

data class SpeedCfg(
    val durationMs: Int = 4000,
    val streams: Int = 2,
    val targetBytes: Long = 8_000_000,
)

// ---- defaults ----

object ProbeLimits {
    const val MAX_CONCURRENT_DEFAULT = 50
    const val TIMEOUT_MS_DEFAULT = 4_000
}

// ---- stub ----
//
// الـImplementation الفعلي = `SnscanProbeEngine` اللي بينادي native/snscan عبر JNI
// (أو subprocess لحد ما JNI binding يدخل). بيتضاف في commit لاحق من Phase 1b.
// stub الحالي بيرمي NotImplementedError عشان أي استخدام خاطئ قبل الـimpl يفشل بوضوح.
class NotYetWiredProbeEngine : ProbeEngine {
    override suspend fun dns(names: List<String>, resolver: Resolver): Map<String, List<IP>> =
        throw NotImplementedError("ProbeEngine.dns: SnscanProbeEngine لسه مش موصّل (Phase 1b)")
    override suspend fun cf(targets: List<IP>, port: Int): List<Edge> =
        throw NotImplementedError("ProbeEngine.cf: SnscanProbeEngine لسه مش موصّل (Phase 1b)")
    override suspend fun tls(targets: List<IP>, sni: String, opts: TlsOpts): Map<IP, TlsResult> =
        throw NotImplementedError("ProbeEngine.tls: SnscanProbeEngine لسه مش موصّل (Phase 1b)")
    override suspend fun quic(targets: List<IP>): Map<IP, Reach> =
        throw NotImplementedError("ProbeEngine.quic: SnscanProbeEngine لسه مش موصّل (Phase 1b)")
    override suspend fun speed(target: IP, cfg: SpeedCfg): Mbps =
        throw NotImplementedError("ProbeEngine.speed: SnscanProbeEngine لسه مش موصّل (Phase 1b)")
}
