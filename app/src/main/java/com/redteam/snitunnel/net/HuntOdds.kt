package com.redteam.snitunnel.net

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Random
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 2.79 «مفيش ميت للأبد» (فكرة علي: نمسك في أي حاجة ممكن تنجح):
 * لكل عنصر (نطاق عناوين /24 أو اسم موقع، منفذ، اسم تمويه، حيلة TLS) على كل شبكة درجة احتمال نجاح.
 *
 * - كل محاولة بتدّي **نجاح جزئي** على حسب هي وصلت لحد فين (المنفذ = 0، المصافحة اتقطعت ≈ 0.35، المصافحة عدّت والخادم
 *   ماكمّلش ≈ 0.6، اتصال كامل ≈ 0.9، تأكيد = 1). فاللي «قرّب» مابيتساويش باللي ماردّش خالص.
 * - **النسيان:** الدرجات بتقل نصها كل 6 ساعات، فاللي فشل امبارح بيرجع له أمل النهارده.
 * - **خريطة الساعة:** 6 فترات في اليوم (كل 4 ساعات) — العنصر اللي بينجح بالليل بس بيترفع بالليل بس. بتنسى أبطأ (3 أيام).
 * - **الاختيار:** عيّنة عشوائية من توزيع الدرجة (Thompson) — اللي قرّب ينجح بيتجرّب أكتر، واللي فشل بياخد فرصة كل شوية.
 */
object HuntOdds {
    const val IP = "ip"
    const val PORT = "port"
    const val NAME = "name"
    const val TRICK = "trick"

    private const val PREF = "hunt_odds"
    private const val HALF_LIFE_MS = 6 * 3600_000.0
    private const val HOUR_HALF_LIFE_MS = 3 * 24 * 3600_000.0
    private const val MAX_KEYS = 600
    private const val BUCKETS = 6

    // [a, b, at, a0, b0, a1, b1, … a5, b5] لكل مفتاح
    private val cache = HashMap<String, JSONObject>()
    private val dirty = HashMap<String, Int>()

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    @Synchronized
    private fun book(ctx: Context, netKey: String): JSONObject = cache.getOrPut(netKey) {
        runCatching { JSONObject(sp(ctx).getString(netKey, "{}") ?: "{}") }.getOrDefault(JSONObject())
    }

    private fun bucket(now: Long = System.currentTimeMillis()): Int =
        Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) / (24 / BUCKETS)

    private fun decay(x: Double, dtMs: Long, half: Double) = if (dtMs <= 0) x else x * 0.5.pow(dtMs / half)

    /** (a, b) بعد النسيان + (a, b) لفترة الساعة الحالية */
    private fun read(e: JSONArray?, now: Long): DoubleArray {
        if (e == null) return doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        val dt = now - e.optLong(2)
        val b = bucket(now)
        return doubleArrayOf(
            decay(e.optDouble(0, 0.0), dt, HALF_LIFE_MS), decay(e.optDouble(1, 0.0), dt, HALF_LIFE_MS),
            decay(e.optDouble(3 + 2 * b, 0.0), dt, HOUR_HALF_LIFE_MS), decay(e.optDouble(4 + 2 * b, 0.0), dt, HOUR_HALF_LIFE_MS))
    }

    /** [reward] من 0 (ماوصلش لحاجة) لـ 1 (اشتغل واتأكد) */
    @Synchronized
    fun record(ctx: Context, netKey: String, kind: String, value: String, reward: Double) {
        if (value.isBlank()) return
        val r = reward.coerceIn(0.0, 1.0)
        val now = System.currentTimeMillis()
        val bk = book(ctx, netKey)
        val k = "$kind|$value"
        val old = bk.optJSONArray(k)
        val dt = if (old == null) 0L else now - old.optLong(2)
        val e = JSONArray()
        e.put(decay(old?.optDouble(0, 0.0) ?: 0.0, dt, HALF_LIFE_MS) + r)
        e.put(decay(old?.optDouble(1, 0.0) ?: 0.0, dt, HALF_LIFE_MS) + (1 - r))
        e.put(now)
        val b = bucket(now)
        for (i in 0 until BUCKETS) {
            val ha = decay(old?.optDouble(3 + 2 * i, 0.0) ?: 0.0, dt, HOUR_HALF_LIFE_MS)
            val hb = decay(old?.optDouble(4 + 2 * i, 0.0) ?: 0.0, dt, HOUR_HALF_LIFE_MS)
            e.put(if (i == b) ha + r else ha)
            e.put(if (i == b) hb + (1 - r) else hb)
        }
        bk.put(k, e)
        val n = (dirty[netKey] ?: 0) + 1
        dirty[netKey] = n
        if (n >= 25) flush(ctx, netKey)
    }

    /** المتوسط (للعرض والسجل) — [prior] للعنصر اللي مالوش سجل */
    @Synchronized
    fun mean(ctx: Context, netKey: String, kind: String, value: String, prior: Double = 0.5): Double {
        val s = read(book(ctx, netKey).optJSONArray("$kind|$value"), System.currentTimeMillis())
        val a = s[0] + s[2]; val b = s[1] + s[3]
        return (prior * 2 + a) / (2 + a + b)
    }

    /**
     * عيّنة من توزيع الدرجة (تقريب طبيعي لتوزيع Beta): عنصر جديد ≈ [prior] بعشوائية كبيرة،
     * وعنصر ليه سجل كبير بيقرب من متوسطه. اللي فشل كتير لسه بياخد فرصة صغيرة.
     */
    @Synchronized
    fun sample(ctx: Context, netKey: String, kind: String, value: String, rnd: Random, prior: Double = 0.5): Double {
        val s = read(book(ctx, netKey).optJSONArray("$kind|$value"), System.currentTimeMillis())
        val a = prior * 2 + s[0] + s[2]
        val b = (1 - prior) * 2 + s[1] + s[3]
        val m = a / (a + b)
        val sd = sqrt(m * (1 - m) / (a + b + 1))
        return (m + sd * rnd.nextGaussian()).coerceIn(0.001, 0.999)
    }

    @Synchronized
    fun flush(ctx: Context, netKey: String) {
        val bk = cache[netKey] ?: return
        // حد للحجم: لو المفاتيح كترت نشيل الأقدم
        if (bk.length() > MAX_KEYS) {
            val keys = bk.keys().asSequence().toList().sortedBy { bk.optJSONArray(it)?.optLong(2) ?: 0L }
            keys.take(bk.length() - MAX_KEYS).forEach { bk.remove(it) }
        }
        sp(ctx).edit().putString(netKey, bk.toString()).apply()
        dirty[netKey] = 0
    }

    /** مفتاح العنوان: نطاق /24 للـ IP، أو الاسم نفسه للدومين */
    fun ipKey(host: String): String = host.trim().lowercase().let { h -> if (AddressPool.v4(h) != null) HuntPlanner.key24(h) else "h:$h" }

    /** مفتاح حيلة TLS من الإعداد نفسه */
    fun trickKey(fragment: Boolean, mixed: Boolean, fp: String): String =
        listOfNotNull("frag".takeIf { fragment }, "mix".takeIf { mixed }, "fp".takeIf { fp.equals("randomized", true) })
            .joinToString("+").ifBlank { "none" }
}
