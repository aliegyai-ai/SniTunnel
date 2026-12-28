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
 * المفتاح: "wifi:<اسم الواي فاي>" (أو "wifi" لو الاسم مش متاح) أو "cell:<اسم الشركة>".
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

    /** 2.99.58: التطبيق طالب بيانات الجوال جنب الواي فاي («الداتا تساعد الواي فاي») — وجودها مايخلّيهاش هي الشبكة الأساسية */
    @Volatile var cellHeld = false

    /**
     * الشبكة الحقيقية تحت الـ VPN: (المفتاح، اسم للعرض).
     * - واي فاي: "wifi:<اسم الشبكة>" لو صلاحية الموقع متاحة، وإلا "wifi".
     * - داتا: "cell:<شركة شريحة الداتا>" — في الموبايل أبو شريحتين بناخد الشريحة اللي عليها الداتا.
     */
    fun current(ctx: Context): Pair<String, String> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val pick = pick(cm)
        val caps = pick?.second
        return when {
            caps == null -> "none" to "No network"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> wifi(ctx, cm, pick.first)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                val (op, gen) = cellInfo(ctx)
                "cell:${op.lowercase()}" to ("Mobile data" + (if (op.isNotBlank()) " · $op" else "") + (gen?.let { " · $it" } ?: ""))
            }
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth" to "Ethernet"
            else -> "other" to "Other"
        }
    }

    /** الشبكة الحقيقية تحت الـ VPN — null = مفيش */
    fun physical(ctx: Context): android.net.Network? = pick(ctx.getSystemService(ConnectivityManager::class.java))?.first

    private fun pick(cm: ConnectivityManager): Pair<android.net.Network, NetworkCapabilities>? {
        @Suppress("DEPRECATION")
        // ممكن الواي فاي والداتا يبقوا شغالين مع بعض — أندرويد بيفضّل الواي فاي، فإحنا كمان
        val nets = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }
            .filter { (_, c) -> !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        // 2.71: الشبكة اللي النت عليها فعلاً (VALIDATED) — واي فاي متوصّل من غير نت مايتحسبش هو الشبكة
        val mine = if (cellHeld) nets.filter { !it.second.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }.ifEmpty { nets } else nets
        val cands = mine.filter { it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }.ifEmpty { mine }
        return cands.firstOrNull { it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            ?: cands.firstOrNull { it.second.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
            ?: cands.firstOrNull()
    }

    /** مفتاح شبكة بيانات الجوال، حتى والواي فاي هو الشغّال */
    fun cellKey(ctx: Context): String = "cell:${cellInfo(ctx).first.lowercase()}"

    /** اسم شبكة الواي فاي (محتاج صلاحية الموقع والموقع شغّال) — null لو مش متاح */
    fun wifiSsid(ctx: Context): String? = try {
        @Suppress("DEPRECATION")
        val s = ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.connectionInfo?.ssid
        cleanSsid(s)
    } catch (_: Exception) { null }

    internal fun cleanSsid(raw: String?): String? {
        val s = raw?.trim()?.removeSurrounding("\"")?.trim() ?: return null
        if (s.isEmpty() || s.equals("<unknown ssid>", true) || s == "0x") return null
        // المفتاح بيتخزّن في JSON وأسماء prefs — نشيل أي رموز تحكّم
        return s.filter { it >= ' ' }.take(32).ifBlank { null }
    }

    /** هل الواي فاي الحالي اسمه معروف؟ (لو لأ، الواجهة بتطلب صلاحية الموقع) */
    fun wifiNamed(ctx: Context): Boolean = current(ctx).first.let { !it.startsWith("wifi") || it.startsWith("wifi:") }

    private fun wifi(ctx: Context, cm: ConnectivityManager, net: android.net.Network): Pair<String, String> {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val handle = net.networkHandle
        val ssid = wifiSsid(ctx)
        val last = sp.getString("wifi_key", null)
        val same = last != null && sp.getLong("wifi_handle", -1) == handle
        if (ssid != null) {
            val key = "wifi:$ssid"
            if (!same || key != last) sp.edit().putLong("wifi_handle", handle).putString("wifi_key", key).apply()
            rememberRouter(cm, net, sp, key)
            claimLegacyWifi(ctx, key)
            return key to "Wi-Fi · $ssid"
        }
        // الاسم مش متاح دلوقتي (الموقع اتقفل مثلاً) بس لسه على نفس الاتصال → نفس المفتاح
        if (same) return last!! to "Wi-Fi · ${last.removePrefix("wifi:")}"
        // 2.99.59 (problems.md #120): قطع ورجع والشاشة مقفولة ← أندرويد بيخبّي الاسم، والراوتر نفسه بيعرّفنا
        val r = router(cm, net)?.let { (v4, v6) -> com.redteam.snitunnel.net.Router.find(com.redteam.snitunnel.net.Router.parse(sp.getString(ROUTERS, null)), v4, v6) }
        if (r != null) {
            sp.edit().putLong("wifi_handle", handle).putString("wifi_key", r.key).apply()
            AppLog.i("NetMem", "رجع الواي فاي واسمه مخفي — الراوتر نفسه: ${r.key.removePrefix("wifi:")}")
            return r.key to "Wi-Fi · ${r.key.removePrefix("wifi:")}"
        }
        return "wifi" to "Wi-Fi"
    }

    private const val ROUTERS = "wifi_routers"

    /** (عنوان الراوتر + الـ DNS في IPv4، عنوانه الداخلي في IPv6) */
    private fun router(cm: ConnectivityManager, net: android.net.Network): Pair<String, String>? = try {
        val lp = cm.getLinkProperties(net)
        val gw = lp?.routes.orEmpty().filter { it.isDefaultRoute }.mapNotNull { it.gateway }.filter { !it.isAnyLocalAddress }
        val v4 = gw.firstOrNull { it.address.size == 4 }?.hostAddress
        val dns = lp?.dnsServers.orEmpty().filter { it.address.size == 4 }.mapNotNull { it.hostAddress }.sorted()
        val v6 = gw.firstOrNull { it.address.size == 16 && it.isLinkLocalAddress }?.hostAddress.orEmpty().substringBefore('%')
        if (v4 == null && v6.isEmpty()) null else (if (v4 == null) "" else "$v4 ${dns.joinToString(",")}") to v6
    } catch (_: Exception) { null }

    @Volatile private var routerSaved = ""
    private fun rememberRouter(cm: ConnectivityManager, net: android.net.Network, sp: android.content.SharedPreferences, key: String) {
        val (v4, v6) = router(cm, net) ?: return
        val sig = "$key|$v4|$v6"
        if (sig == routerSaved) return
        routerSaved = sig
        val l = com.redteam.snitunnel.net.Router.parse(sp.getString(ROUTERS, null))
        sp.edit().putString(ROUTERS, com.redteam.snitunnel.net.Router.text(com.redteam.snitunnel.net.Router.save(l,
            com.redteam.snitunnel.net.Router(key, v4, v6, System.currentTimeMillis())))).apply()
    }

    /**
     * أول مرة نعرف اسم واي فاي: إحصائيات "wifi" القديمة (من غير اسم) بتتنقل له،
     * لأنها غالباً كانت من نفس الشبكة (واي فاي البيت).
     */
    @Synchronized
    private fun claimLegacyWifi(ctx: Context, key: String) {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (sp.getBoolean("legacy_wifi_done", false)) return
        sp.edit().putBoolean("legacy_wifi_done", true).apply()
        try {
            val root = load(ctx)
            root.keys().asSequence().toList().filter { it == "wifi" || it.startsWith("wifi@") }.forEach { k ->
                val nk = key + k.removePrefix("wifi")
                if (!root.has(nk)) root.put(nk, root.getJSONObject(k))
                root.remove(k)
            }
            save(ctx, root)
            com.redteam.snitunnel.net.AddressBook.renameNet(ctx, "wifi", key)
            val ev = ctx.getSharedPreferences("evolve_memory", Context.MODE_PRIVATE)
            val e = ev.edit()
            listOf("tls", "http").forEach { m ->
                ev.getString("m_wifi_$m", null)?.let { v -> e.putString("m_${key}_$m", v).remove("m_wifi_$m") }
            }
            e.apply()
        } catch (ex: Exception) { AppLog.w("NetMem", "نقل إحصائيات الواي فاي القديمة فشل", ex) }
    }

    /** (اسم شركة شريحة الداتا، نوع الإشارة لو متاح) */
    private fun cellInfo(ctx: Context): Pair<String, String?> {
        val base = try { ctx.getSystemService(TelephonyManager::class.java) } catch (_: Exception) { null } ?: return "" to null
        val tm = try {
            val sub = android.telephony.SubscriptionManager.getDefaultDataSubscriptionId()
            if (sub != android.telephony.SubscriptionManager.INVALID_SUBSCRIPTION_ID) base.createForSubscriptionId(sub) else base
        } catch (_: Exception) { base }
        val op = try { tm.networkOperatorName.orEmpty().ifBlank { tm.simOperatorName.orEmpty() } } catch (_: Exception) { "" }
        val gen = try {
            @Suppress("DEPRECATION", "MissingPermission")
            when (tm.dataNetworkType) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G"
                TelephonyManager.NETWORK_TYPE_LTE -> "4G"
                TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSDPA,
                TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                else -> null
            }
        } catch (_: Exception) { null }   // من أندرويد 11 محتاج صلاحية الهاتف — لو مش متاحة مانعرضوش
        return op to gen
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

    /** 2.99.91 (#171): مجموع الطريقة على كل الشبكات (من غير فترات اليوم) — «نجحت ولو مرة؟» لتنضيف «طرقي» */
    fun totals(ctx: Context, profileId: String): Stat {
        val root = load(ctx)
        return root.keys().asSequence().filter { !it.contains('@') }.mapNotNull { root.optJSONObject(it)?.optJSONObject(profileId)?.let(Stat::from) }
            .fold(Stat()) { a, b -> Stat(a.ok + b.ok, a.fail + b.fail, a.drops + b.drops, maxOf(a.avgConnectMs, b.avgConnectMs), a.uptimeMs + b.uptimeMs,
                maxOf(a.lastOkAt, b.lastOkAt), maxOf(a.lastFailAt, b.lastFailAt)) }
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

    fun recordSuccess(ctx: Context, net: String, profileId: String, connectMs: Long) = run {
        NetDiary.record(ctx, net, profileId, true); com.redteam.snitunnel.net.CellNumber.record(ctx, net, true); UsageMeter.method(ctx, profileId, true); recordSuccess0(ctx, net, profileId, connectMs)
    }

    private fun recordSuccess0(ctx: Context, net: String, profileId: String, connectMs: Long) = update(ctx, net, profileId) {
        val avg = if (it.avgConnectMs <= 0) connectMs else (it.avgConnectMs * 3 + connectMs) / 4
        it.copy(ok = it.ok + 1, avgConnectMs = avg, lastOkAt = System.currentTimeMillis())
    }

    fun recordFailure(ctx: Context, net: String, profileId: String) = run {
        NetDiary.record(ctx, net, profileId, false); com.redteam.snitunnel.net.CellNumber.record(ctx, net, false); UsageMeter.method(ctx, profileId, false); recordFailure0(ctx, net, profileId)
    }

    private fun recordFailure0(ctx: Context, net: String, profileId: String) = update(ctx, net, profileId) {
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

    /**
     * 2.99.40 (problems.md #90): «لا تعمل هنا» — عمرها ما نجحت على الشبكة دي وفشلت مرتين على الأقل، وآخر فشل من أقل من
     * [com.redteam.snitunnel.net.RouteMath.DEAD_DAYS] أيام. البديل التلقائي بيتخطّاها، وبعد المدة بترجع تتجرّب لوحدها.
     * (من إحصائيات الشبكة كلها، مش فترة اليوم)
     */
    fun isDead(ctx: Context, profileId: String, net: String = current(ctx).first, now: Long = System.currentTimeMillis()): Boolean =
        stat(ctx, profileId, net).let { com.redteam.snitunnel.net.RouteMath.isDead(it.ok, it.fail, it.lastFailAt, now) }

    /** أحسن سيرفر نجح فعلاً على الشبكة دي (لو موجود) */
    fun best(ctx: Context, ids: List<String>, net: String = current(ctx).first): String? {
        val st = effective(ctx, net)
        return ids.filter { (st[it]?.ok ?: 0) > 0 }.maxByOrNull { st[it]!!.score }
    }

    fun clear(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
}
