package com.redteam.snitunnel.net

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * سجل فحوصات أمان السيرفر: الدرجة وعدد المشاكل لكل فحص (آخر 30)، عشان تشوف الدرجة بتتحسن ولا لأ.
 * وكمان آخر ملخص نصي — بيدخل في التقرير الشامل (والإخفاء بيتعمل هناك).
 */
object SecurityHistory {
    private const val PREF = "server_security"

    data class Entry(val date: String, val score: Int?, val high: Int, val medium: Int, val low: Int)

    fun all(ctx: Context): List<Entry> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("history", null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Entry(o.optString("date"), if (o.has("score")) o.optInt("score") else null, o.optInt("high"), o.optInt("medium"), o.optInt("low"))
            }
        }.getOrDefault(emptyList())
    }

    /** بيضيف الفحص لو تاريخه جديد (فتح الشاشة تاني مايكرّرش نفس الفحص) + بيحفظ الملخص للتقرير الشامل */
    fun record(ctx: Context, r: LynisAudit.Report) {
        val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val list = all(ctx).toMutableList()
        if (r.date.isNotBlank() && list.none { it.date == r.date }) {
            list += Entry(r.date, r.score, r.count(LynisAudit.Severity.HIGH), r.count(LynisAudit.Severity.MEDIUM), r.count(LynisAudit.Severity.LOW))
        }
        val a = JSONArray()
        list.sortedBy { it.date }.takeLast(30).forEach { e ->
            a.put(JSONObject().put("date", e.date).apply { e.score?.let { put("score", it) } }
                .put("high", e.high).put("medium", e.medium).put("low", e.low))
        }
        prefs.edit().putString("history", a.toString()).putString("last", r.summaryText()).apply()
    }

    /** آخر ملخص (للتقرير الشامل) */
    fun lastSummary(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("last", null)
}
