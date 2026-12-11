package com.redteam.snitunnel

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import org.json.JSONObject

/**
 * ذاكرة لكل شبكة: أنهي سيرفر نجح/فشل على الواي فاي وعلى داتا كل شركة،
 * ومدة ثباته وعدد مرات انقطاعه — عشان نرتّب السيرفرات ونختار البديل الصح.
 *
 * المفتاح: "wifi" أو "cell:<اسم الشبكة>" (من غير SSID لأنه محتاج صلاحية الموقع).
 */
object NetworkMemory {
    private const val PREF = "network_memory"

    data class Stat(
        val ok: Int = 0,
        val fail: Int = 0,
        val drops: Int = 0,
        /** متوسط زمن الاتصال (ms) */
        val avgConnectMs: Long = 0,
        /** إجمالي مدة الاتصال الناجح (ms) */
        val uptimeMs: Long = 0,
        val lastOkAt: Long = 0,
        val lastFailAt: Long = 0
    ) {
        /** نسبة النجاح بتنعيم لابلاس — سيرفر جديد بيبدأ عند 50٪ */
        val successRate: Double get() = (ok + 1.0) / (ok + fail + 2.0)
        val dropsPerHour: Double get() = if (uptimeMs < 60_000) 0.0 else drops / (uptimeMs / 3_600_000.0)

        /** تقييم من 0 لـ 100: النجاح أهم حاجة، بعده الثبات، بعده السرعة */
        val score: Int
            get() {
                val s = successRate * 70 +
                    (1.0 / (1.0 + dropsPerHour)) * 20 +
                    (if (avgConnectMs <= 0) 5.0 else (10.0 * 1500.0 / (1500.0 + avgConnectMs)))
                return s.toInt().coerceIn(0, 100)
            }
        val tried get() = ok + fail > 0

        fun toJson() = JSONObject().put("ok", ok).put("fail", fail).put("drops", drops)
            .put("avg", avgConnectMs).put("up", uptimeMs).put("lok", lastOkAt).put("lfail", lastFailAt)

        companion object {
            fun from(o: JSONObject) = Stat(o.optInt("ok"), o.optInt("fail"), o.optInt("drops"),
                o.optLong("avg"), o.optLong("up"), o.optLong("lok"), o.optLong("lfail"))
        }
    }

    /** الشبكة الحقيقية تحت الـ VPN: (المفتاح، اسم للعرض) */
    fun current(ctx: Context): Pair<String, String> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        // ممكن الواي فاي والداتا يبقوا شغالين مع بعض — أندرويد بيفضّل الواي فاي، فإحنا كمان
        val all = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
            .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        val caps = all.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            ?: all.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
            ?: all.firstOrNull()
        val op = try { ctx.getSystemService(TelephonyManager::class.java).networkOperatorName.orEmpty() } catch (_: Exception) { "" }
        return when {
            caps == null -> "none" to "No network"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi" to "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell:${op.lowercase()}" to "Mobile data${if (op.isNotBlank()) " · $op" else ""}"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth" to "Ethernet"
            else -> "other" to "Other"
        }
    }

    @Synchronized
    private fun load(ctx: Context): JSONObject = try {
        JSONObject(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("data", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    @Synchronized
    private fun save(ctx: Context, o: JSONObject) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("data", o.toString()).apply()
    }

    fun stats(ctx: Context, net: String = current(ctx).first): Map<String, Stat> {
        val n = load(ctx).optJSONObject(net) ?: return emptyMap()
        return n.keys().asSequence().associateWith { Stat.from(n.getJSONObject(it)) }
    }

    fun stat(ctx: Context, profileId: String, net: String = current(ctx).first): Stat =
        stats(ctx, net)[profileId] ?: Stat()

    /** فترة اليوم: أداء فودافون بيختلف بالليل عن الصبح */
    fun bucket(hour: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)): String = when (hour) {
        in 0..5 -> "night"; in 6..11 -> "morning"; in 12..17 -> "afternoon"; else -> "evening"
    }

    /** إحصائيات الفترة الحالية لو فيها تجارب كفاية، وإلا إحصائيات الشبكة كلها */
    private fun effective(ctx: Context, net: String): Map<String, Stat> {
        val all = stats(ctx, net)
        val b = stats(ctx, "$net@${bucket()}")
        return all.mapValues { (id, s) -> b[id]?.takeIf { it.ok + it.fail >= 2 } ?: s }
    }

    @Synchronized
    private fun update(ctx: Context, net: String, profileId: String, f: (Stat) -> Stat) {
        update1(ctx, net, profileId, f)
        if (!net.contains('@')) update1(ctx, "$net@${bucket()}", profileId, f)
    }

    private fun update1(ctx: Context, net: String, profileId: String, f: (Stat) -> Stat) {
        if (profileId.isBlank() || net == "none") return
        val root = load(ctx)
        val n = root.optJSONObject(net) ?: JSONObject().also { root.put(net, it) }
        val cur = n.optJSONObject(profileId)?.let { Stat.from(it) } ?: Stat()
        n.put(profileId, f(cur).toJson())
        save(ctx, root)
    }

    fun recordSuccess(ctx: Context, net: String, profileId: String, connectMs: Long) = update(ctx, net, profileId) {
        val avg = if (it.avgConnectMs <= 0) connectMs else (it.avgConnectMs * 3 + connectMs) / 4
        it.copy(ok = it.ok + 1, avgConnectMs = avg, lastOkAt = System.currentTimeMillis())
    }

    fun recordFailure(ctx: Context, net: String, profileId: String) = update(ctx, net, profileId) {
        it.copy(fail = it.fail + 1, lastFailAt = System.currentTimeMillis())
    }

    fun recordDrop(ctx: Context, net: String, profileId: String) = update(ctx, net, profileId) { it.copy(drops = it.drops + 1) }

    fun addUptime(ctx: Context, net: String, profileId: String, ms: Long) {
        if (ms > 0) update(ctx, net, profileId) { it.copy(uptimeMs = it.uptimeMs + ms) }
    }

    /** ترتيب السيرفرات للشبكة الحالية: المجرّب الناجح أولاً بالتقييم، وبعده اللي متجربش */
    fun rank(ctx: Context, ids: List<String>, net: String = current(ctx).first): List<String> {
        val st = effective(ctx, net)
        return ids.sortedWith(compareByDescending<String> { st[it]?.let { s -> if (s.ok > 0) 2 else if (!s.tried) 1 else 0 } ?: 1 }
            .thenByDescending { st[it]?.score ?: 50 })
    }

    /** أحسن سيرفر نجح فعلاً على الشبكة دي (لو موجود) */
    fun best(ctx: Context, ids: List<String>, net: String = current(ctx).first): String? {
        val st = effective(ctx, net)
        return ids.filter { (st[it]?.ok ?: 0) > 0 }.maxByOrNull { st[it]!!.score }
    }

    fun clear(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
}
