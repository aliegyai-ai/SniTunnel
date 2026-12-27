package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §8) — كتابة planprofiles/602-02.json بعد النجاح.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Vodafone EG ثابت للمرحلة دي (Ali's spec). المرحلة 1a هتعمّم لباقي المشغلين. */
object PlanProfileWriter {
    const val MCC = "602"
    const val MNC = "02"
    const val NAME = "Vodafone EG"
    const val SUBDIR = "planprofiles"

    private fun dir(ctx: Context): File =
        ctx.getExternalFilesDir(SUBDIR) ?: File(ctx.filesDir, SUBDIR).also { it.mkdirs() }

    fun file(ctx: Context): File = File(dir(ctx), "$MCC-$MNC.json")

    /** يبني الـJSON من نتيجة البوابة بدون كتابة. مفيد للـ«Copy JSON» ولـproblems.md. */
    fun build(r: CalibrationResult): String {
        val notes = buildString {
            append("freeDelta=").append(fmtBytes(r.freeDeltaBytes)).append(", ")
            append("meteredDelta=").append(
                when {
                    r.meteredRefSkipped -> "skipped"
                    r.meteredDeltaBytes == null -> "fail"
                    else -> fmtBytes(r.meteredDeltaBytes)
                }
            ).append(", ")
            append("noise=").append(fmtBytes(r.noiseBytes)).append(", ")
            append("threshold=").append(fmtBytes(r.thresholdBytes)).append(", ")
            append("verdict=").append(r.verdict.name)
            r.error?.let { append(", error=").append(it.name) }
            r.freeUrlUsed?.let { append(", freeUrlUsed=").append(it) }
            r.freeDownloadError?.let { append(", freeDownloadError=").append(it) }
            r.meteredDownloadError?.let { append(", meteredDownloadError=").append(it) }
        }
        // الدومينات غير المحتسبة: الرابط اللي نجح لو فيه، وإلا قايمة الـURLs اللي اتجرّبت
        val domains = r.freeUrlUsed?.let { listOf(domainFromUrl(it)) }
            ?: CalibrationRunner.DEFAULT_FREE_URLS.map { domainFromUrl(it) }.distinct()
        val obj = JSONObject()
            .put("mcc", MCC)
            .put("mnc", MNC)
            .put("name", NAME)
            .put("unmeteredDomains", JSONArray(domains))
            .put("freeServices", JSONArray())
            .put("verifiedAt", r.timestampIso)
            .put("notes", notes)
        return obj.toString(2)
    }

    /** يكتب الـJSON لـexternal files dir. بيرجّع الملف اللي اتكتب فيه. */
    fun write(ctx: Context, r: CalibrationResult): File {
        val f = file(ctx)
        f.parentFile?.mkdirs()
        f.writeText(build(r))
        return f
    }

    private fun domainFromUrl(url: String): String = runCatching {
        java.net.URL(url).host
    }.getOrDefault(url)

    private fun fmtBytes(n: Long?): String = when {
        n == null -> "null"
        n < 1024 -> "${n}B"
        n < 1024 * 1024 -> "${n / 1024}KB"
        else -> "${"%.1f".format(n / 1024.0 / 1024.0)}MB"
    }
}
