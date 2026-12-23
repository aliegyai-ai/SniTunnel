package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.redteam.snitunnel.AppLog
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * 2.99.62 — «رقمك في فودافون» (problems.md #123). الشبكة بتدّي الهاتف عنوان جديد مع كل اتصال بالبيانات، والأرقام دي بتخرج من بوابات
 * مختلفة ممكن حجبها يختلف. فبنسجّل أول رقمين من العنوان مع كل نجاح وفشل، وبعد كام رقم بنقول: بيفرق ولا لأ. الأرقام على الهاتف بس.
 */
object CellNumber {
    /** أقل محاولات عشان الرقم يدخل في الحكم */
    const val ENOUGH = 5
    /** نفس النتيجة على نفس الرقم في الوقت ده = محاولة واحدة (إعادة الاتصال بتجرّب كل كام ثانية) */
    private const val SAME_MS = 2 * 60_000L
    private const val MAX = 40

    data class Num(val head: String, val ok: Int, val fail: Int, val at: Long, val okAt: Long = 0, val failAt: Long = 0) {
        val total get() = ok + fail
        val rate get() = if (total == 0) 0.0 else ok.toDouble() / total
    }

    enum class Say { MORE, SAME, MATTERS }
    /** [best]/[worst] مع MATTERS بس. [ready] = كام رقم اتجرّب كفاية */
    data class Verdict(val say: Say, val ready: Int, val best: Num? = null, val worst: Num? = null)

    // ---------- الحساب ----------

    /** "10.45.12.7" ← "10.45" و"2a02:8780:…" ← "2a02:8780". عنوان الترجمة 192.0.0.x مش رقم من الشبكة */
    internal fun head(addr: String): String? = when {
        addr.startsWith("192.0.0.") || addr.isBlank() -> null
        '.' in addr -> addr.split('.').takeIf { it.size == 4 }?.take(2)?.joinToString(".")
        ':' in addr -> addr.substringBefore('%').split(':').takeIf { it.size > 2 && it[0].isNotEmpty() && it[1].isNotEmpty() }?.take(2)?.joinToString(":")
        else -> null
    }

    internal fun add(l: List<Num>, head: String, ok: Boolean, now: Long): List<Num> {
        val o = l.firstOrNull { it.head == head } ?: Num(head, 0, 0, now)
        if (now - (if (ok) o.okAt else o.failAt) in 0 until SAME_MS) return l
        val n = if (ok) o.copy(ok = o.ok + 1, at = now, okAt = now) else o.copy(fail = o.fail + 1, at = now, failAt = now)
        return (l.filter { it.head != head } + n).sortedByDescending { it.at }.take(MAX)
    }

    /** بيفرق؟ أحسن رقم قصاد أسوأ رقم. الاحتمال إن الفرق صدفة (اختبار فيشر) لازم يبقى قليل، ومقسوم على عدد المقارنات */
    fun verdict(l: List<Num>): Verdict {
        val r = l.filter { it.total >= ENOUGH }
        if (r.size < 2) return Verdict(Say.MORE, r.size)
        val best = r.maxWith(compareBy<Num> { it.rate }.thenBy { it.total }); val worst = r.minWith(compareBy<Num> { it.rate }.thenBy { -it.total })
        val pairs = r.size * (r.size - 1) / 2
        return if (best.rate - worst.rate >= 0.25 && fisher(best.ok, best.fail, worst.ok, worst.fail) * pairs < 0.05) Verdict(Say.MATTERS, r.size, best, worst) else Verdict(Say.SAME, r.size)
    }

    /** احتمال نشوف فرق بالحجم ده أو أكبر لو الرقمين زي بعض (اتجاهين) */
    internal fun fisher(a: Int, b: Int, c: Int, d: Int): Double {
        val lf = DoubleArray(a + b + c + d + 1); for (i in 1 until lf.size) lf[i] = lf[i - 1] + Math.log(i.toDouble())
        fun p(x: Int): Double { val y = a + b - x; val z = a + c - x; val w = d - a + x
            return if (y < 0 || z < 0 || w < 0) 0.0 else Math.exp(lf[a + b] + lf[c + d] + lf[a + c] + lf[b + d] - lf[a + b + c + d] - lf[x] - lf[y] - lf[z] - lf[w]) }
        val me = p(a)
        return (0..minOf(a + b, a + c)).sumOf { x -> p(x).let { if (it <= me * (1 + 1e-9)) it else 0.0 } }.coerceAtMost(1.0)
    }

    // ---------- الحفظ ----------

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("cell_number", Context.MODE_PRIVATE)

    /** أول رقمين من عنوان الهاتف على بيانات الجوال دلوقتي. null = مش عليها */
    fun now(ctx: Context): String? = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val all = cm.allNetworks.filter { n -> cm.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true }.flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }.map { it.address }
        all.filterIsInstance<Inet4Address>().firstNotNullOfOrNull { head(it.hostAddress.orEmpty()) } ?: all.filterIsInstance<Inet6Address>().filter { !it.isLinkLocalAddress }.firstNotNullOfOrNull { head(it.hostAddress.orEmpty()) }
    }.getOrNull()

    @Synchronized
    fun load(ctx: Context, netKey: String): List<Num> = runCatching {
        val o = JSONObject(sp(ctx).getString(netKey, "{}") ?: "{}")
        o.keys().asSequence().map { h -> o.getJSONArray(h).let { Num(h, it.optInt(0), it.optInt(1), it.optLong(2), it.optLong(3), it.optLong(4)) } }.sortedByDescending { it.at }.toList()
    }.getOrDefault(emptyList())

    /** من [com.redteam.snitunnel.NetworkMemory] مع كل نجاح أو فشل اتصال */
    @Synchronized
    fun record(ctx: Context, netKey: String, ok: Boolean) {
        if (!netKey.startsWith("cell") || '@' in netKey) return
        val h = now(ctx) ?: return
        val old = load(ctx, netKey); val new = add(old, h, ok, System.currentTimeMillis())
        if (new === old) return
        val o = JSONObject(); new.forEach { n -> o.put(n.head, org.json.JSONArray(listOf(n.ok, n.fail, n.at, n.okAt, n.failAt))) }
        sp(ctx).edit().putString(netKey, o.toString()).apply()
        if (old.none { it.head == h }) AppLog.i("CellNumber", "رقم جديد من الشبكة يبدأ بـ $h")
    }

    fun clear(ctx: Context, netKey: String) = sp(ctx).edit().remove(netKey).apply()

    fun line(v: Verdict): String = when (v.say) {
        Say.MORE -> "لا يكفي بعد: يلزم رقمان على الأقل، وكل منهما $ENOUGH محاولات"
        Say.SAME -> "لا فرق واضح بين الأرقام"
        Say.MATTERS -> "الرقم يفرق: ${v.best!!.head} نجح ${v.best.ok} من ${v.best.total}، و${v.worst!!.head} نجح ${v.worst.ok} من ${v.worst.total}"
    }

    fun report(ctx: Context, netKey: String): String = load(ctx, netKey).takeIf { it.isNotEmpty() }?.let { l ->
        "رقمك في الشبكة: ${line(verdict(l))}\n" + l.take(8).joinToString("\n") { "  ${it.head}: نجح ${it.ok}، فشل ${it.fail}" }
    }.orEmpty()
}
