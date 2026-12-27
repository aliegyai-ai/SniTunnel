package com.redteam.snitunnel.rde.probe

// RDE Phase 1b.2 — SnscanRunner abstraction
// بيفصل عملية تشغيل snscan (subprocess + Context) عن الـProbeEngine نفسها.
// الـruntime implementation بيعيش في rde/bridge/ (خارج scope ci_no_socket).

/** نتيجة تشغيل واحدة لـsnscan — سطور JSON على stdout. */
data class SnscanResult(
    val exitCode: Int,
    val lines: List<String>,          // JSON lines فقط (سطور تانية بتتجاهل)
    val timedOut: Boolean,
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut
}

interface SnscanRunner {
    /**
     * بيشغّل: `snscan <command> <args...>` بمهلة.
     * لازم لا يرمي exception على فشل عادي (returnrs SnscanResult(ok=false)).
     */
    suspend fun run(
        command: String,
        args: List<String>,
        timeoutMs: Int = ProbeLimits.TIMEOUT_MS_DEFAULT,
    ): SnscanResult
}

/** Stub — بيرجّع SnscanResult فاضي دايماً. للتجربة قبل Android binding. */
class NullSnscanRunner : SnscanRunner {
    override suspend fun run(command: String, args: List<String>, timeoutMs: Int): SnscanResult =
        SnscanResult(exitCode = -1, lines = emptyList(), timedOut = false)
}
