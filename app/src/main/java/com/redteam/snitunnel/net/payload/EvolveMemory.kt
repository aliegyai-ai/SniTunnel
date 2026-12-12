package com.redteam.snitunnel.net.payload

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * ذاكرة المطوّر الجيني لكل شبكة: أحسن البايلودات اللي نجحت على الشبكة دي (لكل وضع TLS/HTTP)،
 * عشان المرة الجاية يبدأ منها بدل ما يبدأ من الصفر.
 */
class EvolveMemory(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("evolve_memory", Context.MODE_PRIVATE)

    data class Saved(val payload: String, val okRate: Double, val ms: Long, val at: Long)

    private fun key(net: String, tls: Boolean) = "m_${net}_${if (tls) "tls" else "http"}"

    fun load(net: String, tls: Boolean): List<Saved> = runCatching {
        val a = JSONArray(prefs.getString(key(net, tls), "[]"))
        (0 until a.length()).map { val o = a.getJSONObject(it)
            Saved(o.getString("p"), o.optDouble("ok"), o.optLong("ms"), o.optLong("at")) }
    }.getOrDefault(emptyList())

    /** يحفظ أحسن 6 ناجحين (بيدمج مع القديم — الجديد يكسب لو نفس البايلود) */
    fun save(net: String, tls: Boolean, results: List<Evolver.Scored>) {
        val now = System.currentTimeMillis()
        val fresh = results.filter { it.okRate > 0 }.map { Saved(it.payload, it.okRate, it.avgMs, now) }
        if (fresh.isEmpty()) return
        val merged = (fresh + load(net, tls)).distinctBy { it.payload }
            .sortedWith(compareByDescending<Saved> { it.okRate }.thenBy { it.ms }).take(6)
        val a = JSONArray()
        merged.forEach { a.put(JSONObject().put("p", it.payload).put("ok", it.okRate).put("ms", it.ms).put("at", it.at)) }
        prefs.edit().putString(key(net, tls), a.toString()).apply()
    }

    fun clear(net: String) { prefs.edit().remove(key(net, true)).remove(key(net, false)).apply() }
}
