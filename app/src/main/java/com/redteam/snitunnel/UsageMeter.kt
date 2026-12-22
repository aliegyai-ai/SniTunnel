package com.redteam.snitunnel

import android.content.Context

/**
 * 2.99.48 (علي: «ابدأ 2.99.48 التطبيق يقولك إيه اللي يتشال»): عدّاد استخدام محلي بس — مابيتبعتش لأي حد.
 * بيعدّ مرات فتح كل أداة، ومحاولات ونجاحات كل طريقة اتصال، من أول يوم اشتغل فيه. بعد [DAYS] يوم شاشة «التقليم»
 * بتقترح: أدوات ماتفتحتش (إخفاء — بيرجع بزرار) وطرق ماانجحتش ولا مرة (حذف بتأكيد).
 * الإخفاء مابيشيلش الكود: القايمة بتطلع في التقرير الشامل عشان تتشال من التطبيق في النسخة الجاية.
 */
object UsageMeter {
    const val DAYS = 14
    private const val PREF = "usage_meter"
    private const val DAY = 86_400_000L

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** أول مرة العدّاد اشتغل (بيتسجّل عند أول نداء) */
    fun since(ctx: Context): Long {
        val p = sp(ctx)
        val s = p.getLong("since", 0L)
        if (s > 0) return s
        val now = System.currentTimeMillis()
        p.edit().putLong("since", now).apply()
        return now
    }

    fun days(ctx: Context): Int = ((System.currentTimeMillis() - since(ctx)) / DAY).toInt()
    fun ready(ctx: Context): Boolean = days(ctx) >= DAYS

    fun tool(ctx: Context, route: String) {
        since(ctx)
        val p = sp(ctx)
        p.edit().putInt("t_$route", p.getInt("t_$route", 0) + 1).putLong("tl_$route", System.currentTimeMillis()).apply()
    }

    fun toolOpens(ctx: Context, route: String): Int = sp(ctx).getInt("t_$route", 0)

    fun method(ctx: Context, profileId: String, ok: Boolean) {
        since(ctx)
        val p = sp(ctx)
        val e = p.edit().putInt("m_$profileId", p.getInt("m_$profileId", 0) + 1)
        if (ok) e.putInt("mo_$profileId", p.getInt("mo_$profileId", 0) + 1).putLong("ml_$profileId", System.currentTimeMillis())
        e.apply()
    }

    /** (محاولات، نجاحات) */
    fun methodStat(ctx: Context, profileId: String): Pair<Int, Int> =
        sp(ctx).let { it.getInt("m_$profileId", 0) to it.getInt("mo_$profileId", 0) }

    fun hiddenTools(ctx: Context): Set<String> = sp(ctx).getStringSet("hidden", emptySet()).orEmpty()
    fun setHidden(ctx: Context, route: String, hidden: Boolean) {
        val s = hiddenTools(ctx).toMutableSet()
        if (hidden) s += route else s -= route
        sp(ctx).edit().putStringSet("hidden", s).apply()
    }

    /** أسماء الطرق اللي اتحذفت من «التقليم» (للتقرير بس) */
    fun noteDeleted(ctx: Context, name: String) {
        val s = sp(ctx).getStringSet("deleted", emptySet()).orEmpty() + name
        sp(ctx).edit().putStringSet("deleted", s).apply()
    }

    fun reportLines(ctx: Context, toolTitles: Map<String, String>, methods: List<Pair<String, String>>): List<String> {
        val out = ArrayList<String>()
        out += "يجمع منذ ${days(ctx)} يوماً (من $DAYS)"
        val unused = toolTitles.filter { toolOpens(ctx, it.key) == 0 }.values
        if (unused.isNotEmpty()) out += "أدوات لم تُفتح: " + unused.joinToString("، ")
        hiddenTools(ctx).mapNotNull { toolTitles[it] }.takeIf { it.isNotEmpty() }?.let { out += "أدوات أخفاها المستخدم: " + it.joinToString("، ") }
        val never = methods.filter { (id, _) -> methodStat(ctx, id).let { it.first > 0 && it.second == 0 } }.map { it.second }
        if (never.isNotEmpty()) out += "طرق لم تنجح ولا مرة: " + never.joinToString("، ")
        sp(ctx).getStringSet("deleted", emptySet())?.takeIf { it.isNotEmpty() }?.let { out += "طرق حذفها المستخدم: " + it.joinToString("، ") }
        return out
    }
}
