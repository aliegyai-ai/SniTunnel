package com.redteam.snitunnel.metergate.meter

// Meter v2 — config & methodology persistence.
// Interface للـinjection + تنفيذ Android SharedPreferences للإنتاج.
// metergate exception — observation tool, Stage 0.3, removed at Stage 1b.

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** العقد العام — قابل للـinject في الـtests (In-memory). */
interface MeterConfigStore {
    fun load(): MeterConfig
    fun save(c: MeterConfig)
    fun reset(): MeterConfig
    fun methodology(): Methodology
    fun setMethodology(m: Methodology)
}

/** SharedPreferences impl — للإنتاج. */
class AndroidMeterConfigStore(ctx: Context) : MeterConfigStore {
    private val prefs: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("meter_v2", Context.MODE_PRIVATE)

    override fun load(): MeterConfig {
        val json = prefs.getString("config", null) ?: return MeterConfig.DEFAULT
        return runCatching { parse(json) }.getOrDefault(MeterConfig.DEFAULT)
    }

    override fun save(c: MeterConfig) {
        prefs.edit().putString("config", serialize(c)).apply()
    }

    override fun reset(): MeterConfig {
        prefs.edit().remove("config").apply()
        return MeterConfig.DEFAULT
    }

    override fun methodology(): Methodology =
        prefs.getString("methodology", null)?.let { runCatching { Methodology.valueOf(it) }.getOrNull() }
            ?: Methodology.REACHABILITY_ONLY

    override fun setMethodology(m: Methodology) {
        prefs.edit().putString("methodology", m.name).apply()
    }

    private fun serialize(c: MeterConfig): String = JSONObject()
        .put("flushSeconds", c.flushSeconds)
        .put("noiseWindowSeconds", c.noiseWindowSeconds)
        .put("noiseThresholdBytes", c.noiseThresholdBytes)
        .put("unmeteredHighConfidenceBytes", c.unmeteredHighConfidenceBytes)
        .put("unmeteredLowConfidenceBytes", c.unmeteredLowConfidenceBytes)
        .put("meteredThresholdBytes", c.meteredThresholdBytes)
        .put("retryOnceAfterSeconds", c.retryOnceAfterSeconds)
        .put("downloadTargetBytes", c.downloadTargetBytes)
        .put("cacheDisabled", c.cacheDisabled)
        .put("freeRefUrl", c.freeRefUrl ?: JSONObject.NULL)
        .put("meteredRefUrl", c.meteredRefUrl ?: JSONObject.NULL)
        .toString()

    private fun parse(json: String): MeterConfig {
        val o = JSONObject(json); val d = MeterConfig.DEFAULT
        return MeterConfig(
            flushSeconds = o.optInt("flushSeconds", d.flushSeconds),
            noiseWindowSeconds = o.optInt("noiseWindowSeconds", d.noiseWindowSeconds),
            noiseThresholdBytes = o.optLong("noiseThresholdBytes", d.noiseThresholdBytes),
            unmeteredHighConfidenceBytes = o.optLong("unmeteredHighConfidenceBytes", d.unmeteredHighConfidenceBytes),
            unmeteredLowConfidenceBytes = o.optLong("unmeteredLowConfidenceBytes", d.unmeteredLowConfidenceBytes),
            meteredThresholdBytes = o.optLong("meteredThresholdBytes", d.meteredThresholdBytes),
            retryOnceAfterSeconds = o.optInt("retryOnceAfterSeconds", d.retryOnceAfterSeconds),
            downloadTargetBytes = o.optLong("downloadTargetBytes", d.downloadTargetBytes),
            cacheDisabled = o.optBoolean("cacheDisabled", d.cacheDisabled),
            freeRefUrl = if (o.isNull("freeRefUrl")) null else o.optString("freeRefUrl", null),
            meteredRefUrl = if (o.isNull("meteredRefUrl")) null else o.optString("meteredRefUrl", null)
        )
    }
}
