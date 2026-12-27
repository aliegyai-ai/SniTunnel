package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §2.3, §9) — feature flags from assets/config/features.json
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import android.content.Context
import org.json.JSONObject

/** قارئ خفيف للـflags من `assets/config/features.json`. مفيش نداء شبكي. */
object Features {
    private const val PATH = "config/features.json"

    private fun load(ctx: Context): JSONObject = runCatching {
        ctx.assets.open(PATH).bufferedReader().use { JSONObject(it.readText()) }
    }.getOrElse { JSONObject() }

    /** افتراضي false — meter.enabled=true بيتفتح من المرحلة 1a فقط. */
    fun meterEnabled(ctx: Context): Boolean = load(ctx).optBoolean("meter.enabled", false)

    /** افتراضي true — شاشة بوابة المعايرة ظاهرة في قسم الأدوات (التجارب). */
    fun meterGateVisible(ctx: Context): Boolean = load(ctx).optBoolean("meter_gate.visible", true)
}
