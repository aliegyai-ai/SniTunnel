package com.redteam.snitunnel.net

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * سجل فحوصات أمان السيرفر (Lynis والبورتات): الدرجة وعدد المشاكل لكل فحص (آخر 40)، عشان تشوف الدرجة بتتحسن ولا لأ.
 * وكمان آخر ملخص نصي — بيدخل في التقرير الشامل (والإخفاء بيتعمل هناك).
 */
object SecurityHistory {
    private const val PREF = "server_security"

    /** [kind] = "lynis" أو "ports" (فحص البورتات مالوش درجة) */
    data class Entry(val date: String, val score: Int?, val high: Int, val medium: Int, val low: Int, val kind: String = LYNIS)

    const val LYNIS = "lynis"
    const val PORTS = "ports"

    fun all(ctx: Context): List<Entry> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("history", null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Entry(o.optString("date"), if (o.has("score")) o.optInt("score") else null, o.optInt("high"), o.optInt("medium"), o.optInt("low"),
                    o.optString("kind", LYNIS))
            }
        }.getOrDefault(emptyList())
    }

    /** بيضيف الفحص لو تاريخه جديد (فتح الشاشة تاني مايكرّرش نفس الفحص) + بيحفظ الملخص للتقرير الشامل */
    fun record(ctx: Context, r: LynisAudit.Report) {
        add(ctx, Entry(r.date, r.score, r.count(LynisAudit.Severity.HIGH), r.count(LynisAudit.Severity.MEDIUM), r.count(LynisAudit.Severity.LOW)))
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("last", r.summaryText()).apply()
    }

    /** فحص البورتات: بيدخل السجل، وآخر نتيجة بتتحفظ عشان تظهر لما الشاشة تتفتح تاني (من غير IP) */
    fun recordPorts(ctx: Context, r: PortAudit.Report) {
        add(ctx, Entry(r.date, null, r.count(LynisAudit.Severity.HIGH), r.count(LynisAudit.Severity.MEDIUM), r.count(LynisAudit.Severity.LOW), PORTS))
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("ports_last", r.toJson().toString()).apply()
    }

    fun lastPorts(ctx: Context): PortAudit.Report? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("ports_last", null)
            ?.let { runCatching { PortAudit.Report.fromJson(JSONObject(it)) }.getOrNull() }

    /** آخر فحص Lynis (للكارت اللي في لوحة السيرفر) */
    fun lastLynis(ctx: Context): Entry? = all(ctx).lastOrNull { it.kind == LYNIS }

    @Synchronized
    private fun add(ctx: Context, e: Entry) {
        val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val list = all(ctx).toMutableList()
        if (e.date.isNotBlank() && list.none { it.date == e.date && it.kind == e.kind }) list += e
        val a = JSONArray()
        list.sortedBy { it.date }.takeLast(40).forEach { x ->
            a.put(JSONObject().put("date", x.date).apply { x.score?.let { put("score", it) } }
                .put("high", x.high).put("medium", x.medium).put("low", x.low).put("kind", x.kind))
        }
        prefs.edit().putString("history", a.toString()).apply()
    }

    /** آخر ملخص (للتقرير الشامل) */
    fun lastSummary(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("last", null)

    /** آخر فحص بورتات كنص (للتقرير الشامل) */
    fun lastPortsSummary(ctx: Context): String? = lastPorts(ctx)?.summaryText()
}
