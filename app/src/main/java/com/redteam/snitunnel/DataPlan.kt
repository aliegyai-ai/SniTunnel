package com.redteam.snitunnel

import android.content.Context
import java.util.Calendar
import java.util.concurrent.atomic.AtomicLong

/**
 * متابعة باقة الموبايل: بيعدّ البيانات اللي عدّت في النفق وإنت على داتا الموبايل بس
 * (الواي فاي مش بيتحسب)، وبيتوقع الباقة هتكفي لحد إمتى.
 * ملحوظة: التطبيقات المستثناة من النفق مش بتتحسب.
 */
object DataPlan {
    private const val PREF = "data_plan"
    private val pending = AtomicLong(0)
    private var lastFlush = 0L

    data class Status(
        val quotaBytes: Long, val usedBytes: Long, val periodStart: Long, val periodEnd: Long,
        val dailyAvg: Long, val runOutAt: Long?, val warn: Boolean
    ) {
        val percent get() = if (quotaBytes > 0) (usedBytes * 100 / quotaBytes).toInt() else 0
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var Context.quotaGb: Float
        get() = sp(this).getFloat("quota_gb", 0f)
        set(v) = sp(this).edit().putFloat("quota_gb", v).apply()

    var Context.renewDay: Int
        get() = sp(this).getInt("renew_day", 1)
        set(v) = sp(this).edit().putInt("renew_day", v.coerceIn(1, 28)).apply()

    /** بيتنادى من عيّنة السرعة كل ثانية بفرق البايتات */
    fun add(ctx: Context, delta: Long, onMobile: Boolean) {
        if (delta <= 0 || !onMobile) return
        pending.addAndGet(delta)
        val now = System.currentTimeMillis()
        if (now - lastFlush > 15_000) flush(ctx, now)
    }

    @Synchronized
    fun flush(ctx: Context, now: Long = System.currentTimeMillis()) {
        lastFlush = now
        val d = pending.getAndSet(0)
        if (d <= 0) return
        val key = dayKey(now)
        val p = sp(ctx)
        p.edit().putLong(key, p.getLong(key, 0) + d).apply()
    }

    private fun dayKey(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        return "d_%04d%02d%02d".format(java.util.Locale.US, c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /** بداية الفترة الحالية (آخر يوم تجديد) ونهايتها */
    private fun period(renewDay: Int, now: Long): Pair<Long, Long> {
        val c = Calendar.getInstance().apply {
            timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (c.get(Calendar.DAY_OF_MONTH) < renewDay) c.add(Calendar.MONTH, -1)
        c.set(Calendar.DAY_OF_MONTH, renewDay)
        val start = c.timeInMillis
        c.add(Calendar.MONTH, 1)
        return start to c.timeInMillis
    }

    /** 2.99.33: استهلاك النهارده عبر النفق على الداتا (لصفحة الأدوات) */
    fun today(ctx: Context, now: Long = System.currentTimeMillis()): Long = sp(ctx).getLong(dayKey(now), 0) + pending.get()

    fun status(ctx: Context, now: Long = System.currentTimeMillis()): Status? {
        val q = ctx.quotaGb
        if (q <= 0f) return null
        val quota = (q * 1024L * 1024 * 1024).toLong()
        val (start, end) = period(ctx.renewDay, now)
        val p = sp(ctx)
        var used = pending.get()
        val c = Calendar.getInstance().apply { timeInMillis = start }
        while (c.timeInMillis <= now) { used += p.getLong(dayKey(c.timeInMillis), 0); c.add(Calendar.DAY_OF_MONTH, 1) }
        val days = ((now - start) / 86_400_000.0).coerceAtLeast(1.0)
        val avg = (used / days).toLong()
        val runOut = if (avg > 0) start + ((quota / avg.toDouble()) * 86_400_000).toLong() else null
        val warn = used >= quota * 0.9 || (runOut != null && runOut < end)
        // تنظيف الأيام الأقدم من 70 يوم
        p.all.keys.filter { it.startsWith("d_") && it < dayKey(now - 70L * 86_400_000) }.forEach { p.edit().remove(it).apply() }
        return Status(quota, used, start, end, avg, runOut, warn)
    }
}
