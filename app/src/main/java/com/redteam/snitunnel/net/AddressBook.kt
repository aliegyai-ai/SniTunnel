package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.profile.CredentialsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * دفتر العناوين الذكي — المصدر الوحيد لعناوين Cloudflare والدومينات.
 * لكل عنوان إحصائيات منفصلة لكل شبكة (واي فاي / داتا فودافون / …):
 * نجاح وفشل وفشل متتالي وزمن الاستجابة والسرعة وآخر فحص.
 *
 * - القايمة بتترتّب حسب الشبكة الحالية (الأحسن فوق، والمثبّت الأول).
 * - العنوان اللي فشل 3 مرات متتالية على شبكة بيختفي منها (إلا لو مثبّت).
 * - التنظيف بيمسح اللي مانجحش في أي شبكة من أسبوعين (إلا المثبّت).
 * - القيمة "auto" في خانة العنوان = أحسن عناوين الدفتر وقت الاتصال.
 */
object AddressBook {
    private const val TAG = "AddrBook"
    private const val PREF = "address_book"
    const val AUTO = "auto"
    private const val DAY = 24 * 3600_000L
    private const val MAX_UNPINNED = 60

    data class NetStat(
        val ok: Int = 0, val fail: Int = 0, val streak: Int = 0,
        val ms: Long = -1, val mbps: Double = -1.0, val at: Long = 0, val okAt: Long = 0
    ) {
        fun toJson(): JSONObject = JSONObject().put("ok", ok).put("f", fail).put("st", streak)
            .put("ms", ms).put("mb", mbps).put("at", at).put("okAt", okAt)
        companion object {
            fun from(o: JSONObject) = NetStat(o.optInt("ok"), o.optInt("f"), o.optInt("st"),
                o.optLong("ms", -1), o.optDouble("mb", -1.0), o.optLong("at"), o.optLong("okAt"))
        }
    }

    data class Entry(
        val host: String,
        val pinned: Boolean = false,
        val added: Long = System.currentTimeMillis(),
        val source: String = "scan",
        val nets: Map<String, NetStat> = emptyMap()
    ) {
        val isIp get() = AddressPool.v4(host) != null
        fun on(net: String): NetStat? = nets[net]
        fun hiddenOn(net: String) = !pinned && (nets[net]?.streak ?: 0) >= 3
        /** أعلى = أحسن. null = ماتفحصش على الشبكة دي */
        fun score(net: String): Double? {
            val s = nets[net] ?: return null
            val tries = s.ok + s.fail
            if (tries == 0) return null
            val ratio = s.ok.toDouble() / tries
            val age = System.currentTimeMillis() - s.okAt
            return ratio * 100 +
                (if (s.mbps > 0) minOf(s.mbps, 50.0) * 4 else 0.0) -
                (if (s.ms > 0) s.ms / 10.0 else 30.0) -
                s.streak * 40 +
                (if (s.okAt > 0 && age < 3600_000) 10.0 else if (s.okAt > 0 && age < DAY) 5.0 else 0.0)
        }
        fun bestAnywhere(): Double = nets.keys.mapNotNull { score(it) }.maxOrNull() ?: -1000.0
        fun toJson(): JSONObject = JSONObject().put("h", host).put("p", pinned).put("a", added).put("s", source)
            .put("n", JSONObject().apply { nets.forEach { (k, v) -> put(k, v.toJson()) } })
        companion object {
            fun from(o: JSONObject): Entry {
                val n = o.optJSONObject("n") ?: JSONObject()
                return Entry(o.getString("h"), o.optBoolean("p"), o.optLong("a"), o.optString("s", "scan"),
                    n.keys().asSequence().associateWith { NetStat.from(n.getJSONObject(it)) })
            }
        }
    }

    private val _items = MutableStateFlow<List<Entry>>(emptyList())
    val items: StateFlow<List<Entry>> = _items
    @Volatile private var loaded = false

    fun net(ctx: Context) = NetworkMemory.current(ctx)

    // ───────────────────────── تخزين ─────────────────────────

    @Synchronized
    fun ensure(ctx: Context) {
        if (loaded) return
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = sp.getString("items", null)
        _items.value = if (raw != null) try {
            val a = JSONArray(raw); (0 until a.length()).map { Entry.from(a.getJSONObject(it)) }
        } catch (e: Exception) { AppLog.w(TAG, "دفتر تالف — هيتعمل من جديد", e); emptyList() } else emptyList()
        loaded = true
        if (raw == null) migrate(ctx)
    }

    @Synchronized
    private fun commit(ctx: Context, list: List<Entry>) {
        _items.value = list
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("items", a.toString()).apply()
    }

    @Synchronized
    private fun edit(ctx: Context, f: (MutableList<Entry>) -> Unit) {
        ensure(ctx)
        val l = _items.value.toMutableList(); f(l); commit(ctx, l)
    }

    /** أول تشغيل: نجيب العناوين القديمة (working_addrs) ونتايج الصيد المحفوظة لكل شبكة */
    private fun migrate(ctx: Context) {
        val old = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("working_addrs", "").orEmpty()
            .split("\n").filter { it.isNotBlank() }
        val lab = ctx.getSharedPreferences("lab", Context.MODE_PRIVATE)
        val hunted = lab.all.filterKeys { it.startsWith("hunted_") }
        val list = mutableListOf<Entry>()
        fun upsert(host: String, source: String): Int {
            val i = list.indexOfFirst { it.host == host }
            if (i >= 0) return i
            list += Entry(host, source = source); return list.lastIndex
        }
        old.mapNotNull { normalize(it) }.forEach { upsert(it, "scan") }
        hunted.forEach { (k, v) ->
            val netKey = k.removePrefix("hunted_")
            try {
                val a = JSONArray(v as String)
                for (j in 0 until a.length()) {
                    val o = a.getJSONObject(j); val h = normalize(o.getString("ip")) ?: continue
                    val i = upsert(h, "hunter")
                    val mb = o.optDouble("mbps", -1.0)
                    list[i] = list[i].copy(nets = list[i].nets + (netKey to NetStat(ok = 1, ms = o.optLong("ms", -1),
                        mbps = mb, at = System.currentTimeMillis(), okAt = System.currentTimeMillis())))
                }
            } catch (_: Exception) {}
        }
        commit(ctx, list)
        AppLog.i(TAG, "نقل ${list.size} عنوان للدفتر")
    }

    /** يشيل البروتوكول والمسار والبورت ويتأكد إن ده IP أو دومين سليم */
    fun normalize(raw: String): String? {
        var h = raw.trim().lowercase().removePrefix("http://").removePrefix("https://").substringBefore('/').trim()
        if (h.count { it == ':' } == 1) h = h.substringBefore(':')
        if (h.isEmpty() || h == AUTO) return null
        if (AddressPool.v4(h) != null) return h
        return h.takeIf { Regex("^(?=.{3,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$").matches(it) }
    }

    fun parse(text: String): List<String> = AddressPool.parse(text).mapNotNull { normalize(it) }.distinct()

    // ───────────────────────── تعديل ─────────────────────────

    /** يضيف عناوين جديدة (من غير تكرار) — بيرجّع عدد الجديد */
    fun add(ctx: Context, hosts: List<String>, source: String = "user"): Int {
        var n = 0
        edit(ctx) { l ->
            hosts.mapNotNull { normalize(it) }.distinct().forEach { h ->
                if (l.none { it.host == h }) { l += Entry(h, source = source); n++ }
            }
        }
        return n
    }

    /** يسجّل نتيجة فحص/اتصال — ok=true يصفّر الفشل المتتالي */
    fun record(ctx: Context, host: String, ok: Boolean, ms: Long? = null, mbps: Double? = null,
               netKey: String = net(ctx).first, addIfMissing: Boolean = ok) {
        val h = normalize(host) ?: return
        edit(ctx) { l ->
            var i = l.indexOfFirst { it.host == h }
            if (i < 0) { if (!addIfMissing) return@edit; l += Entry(h); i = l.lastIndex }
            val e = l[i]; val s = e.nets[netKey] ?: NetStat(); val now = System.currentTimeMillis()
            val ns = if (ok) s.copy(ok = s.ok + 1, streak = 0, ms = ms ?: s.ms,
                    mbps = if (mbps != null && mbps > 0) mbps else s.mbps, at = now, okAt = now)
                else s.copy(fail = s.fail + 1, streak = s.streak + 1, at = now)
            l[i] = e.copy(nets = e.nets + (netKey to ns))
        }
    }

    fun remove(ctx: Context, host: String) = edit(ctx) { l -> l.removeAll { it.host == host } }

    fun togglePin(ctx: Context, host: String) = edit(ctx) { l ->
        val i = l.indexOfFirst { it.host == host }; if (i >= 0) l[i] = l[i].copy(pinned = !l[i].pinned)
    }

    /** يمسح اللي مانجحش في أي شبكة من أسبوعين، ويحدّد العدد — بيرجّع عدد المحذوف */
    fun cleanup(ctx: Context): Int {
        var removed = 0
        edit(ctx) { l ->
            val now = System.currentTimeMillis()
            val before = l.size
            l.removeAll { e ->
                !e.pinned && now - e.added > 14 * DAY && (e.nets.values.maxOfOrNull { it.okAt } ?: 0L) < now - 14 * DAY
            }
            val unpinned = l.filter { !it.pinned }.sortedByDescending { it.bestAnywhere() }
            if (unpinned.size > MAX_UNPINNED) l.removeAll(unpinned.drop(MAX_UNPINNED).toSet())
            removed = before - l.size
        }
        return removed
    }

    // ───────────────────────── ترتيب ─────────────────────────

    /** مرتّبة للشبكة الحالية: المثبّت، وبعده المجرّب (الأحسن فوق)، وبعده اللي ماتجربش هنا */
    fun ranked(ctx: Context, netKey: String = net(ctx).first, includeHidden: Boolean = false): List<Entry> {
        ensure(ctx)
        return _items.value.filter { includeHidden || !it.hiddenOn(netKey) }
            .sortedWith(compareByDescending<Entry> { it.pinned }
                .thenByDescending { it.score(netKey) != null }
                .thenByDescending { it.score(netKey) ?: it.bestAnywhere() })
    }

    fun hosts(ctx: Context, n: Int = 40, netKey: String = net(ctx).first) = ranked(ctx, netKey).take(n).map { it.host }

    /** يرجّع عنوان اتحذف (تراجع) */
    fun restore(ctx: Context, e: Entry) = edit(ctx) { l -> if (l.none { it.host == e.host }) l += e }

    // ───────────────────────── نصوص العرض ─────────────────────────

    fun ago(t: Long): String {
        if (t <= 0) return ""
        val m = (System.currentTimeMillis() - t) / 60_000
        return when {
            m < 1 -> "دلوقتي"; m < 60 -> "من $m دقيقة"; m < 24 * 60 -> "من ${m / 60} ساعة"; else -> "من ${m / 1440} يوم"
        }
    }

    fun netLabel(key: String): String = when {
        key == "wifi" -> "واي فاي"
        key.startsWith("cell:") -> "داتا ${key.removePrefix("cell:").ifBlank { "الموبايل" }}"
        key == "eth" -> "إيثرنت"
        else -> key
    }

    /** سطر وصف العنوان على شبكة معيّنة */
    fun summary(e: Entry, netKey: String): String {
        val s = e.on(netKey)
        if (s == null || s.ok + s.fail == 0) {
            val other = e.nets.filter { it.value.ok > 0 }.keys.firstOrNull()
            return if (other != null) "ماتفحصش هنا · شغّال على ${netLabel(other)}" else "ماتفحصش لسه"
        }
        if (s.streak > 0 && s.ok == 0) return "فشل ${s.streak} مرة · ${ago(s.at)}"
        return listOfNotNull(
            s.ms.takeIf { it > 0 }?.let { "${it}ms" },
            s.mbps.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.1f ميجا", it) },
            if (s.streak > 0) "فشل آخر ${s.streak}" else null,
            ago(s.okAt.takeIf { it > 0 } ?: s.at)
        ).joinToString(" · ")
    }

    /** حالة اللون: 1 شغّال، 0 مش معروف، -1 بيفشل */
    fun health(e: Entry, netKey: String): Int {
        val s = e.on(netKey) ?: return 0
        return when { s.streak >= 2 -> -1; s.ok > 0 && s.streak == 0 -> 1; s.ok + s.fail == 0 -> 0; else -> -1 }
    }

    // ───────────────────────── فحص ─────────────────────────

    private fun domain(ctx: Context) =
        CredentialsRepository(ctx).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim() ?: "snitunnel.site"

    /**
     * يفحص عنوان: TLS على 443 بـ SNI دومينك مع التحقق من الشهادة (= بيوصل لسيرفرك فعلاً)،
     * ولو فشل يجرّب HTTP على 80. السرعة اختيارية (بتستهلك شوية داتا).
     */
    suspend fun test(ctx: Context, host: String, withSpeed: Boolean = false): Pair<Long?, Double?> {
        val r = probe(ctx, host, withSpeed)
        record(ctx, host, r.first != null, r.first, r.second, addIfMissing = false)
        return r
    }

    private suspend fun probe(ctx: Context, host: String, withSpeed: Boolean): Pair<Long?, Double?> = withContext(Dispatchers.IO) {
        val sni = domain(ctx)
        val ms = CloudflareHunter.probe(host, sni, 5000) ?: http80(host, sni)
        val mb = if (ms != null && withSpeed) CloudflareHunter.speed(host) else null
        ms to mb
    }

    private fun http80(host: String, domain: String): Long? = try {
        val t = System.nanoTime()
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress(java.net.InetAddress.getByName(host), 80), 5000)
            s.soTimeout = 5000
            s.getOutputStream().write("HEAD / HTTP/1.1\r\nHost: $domain\r\nConnection: close\r\n\r\n".toByteArray())
            val b = ByteArray(16); val n = s.getInputStream().read(b)
            if (n > 0 && String(b, 0, n).startsWith("HTTP/1.")) (System.nanoTime() - t) / 1_000_000 else null
        }
    } catch (_: Exception) { null }

    /** يفحص قايمة بالتوازي (8 مع بعض) — onEach(تم، الكل) */
    /** بيرجّع عدد اللي نجح. لو كله فشل (النت واقع) مابيسجّلش فشل على العناوين */
    suspend fun testAll(ctx: Context, hosts: List<String>, onEach: (Int, Int) -> Unit = { _, _ -> }): Int = coroutineScope {
        val sem = Semaphore(8); var done = 0
        val res = hosts.map { h -> async(Dispatchers.IO) { sem.withPermit {
            val r = probe(ctx, h, false); synchronized(this@AddressBook) { done++; onEach(done, hosts.size) }; h to r
        } } }.awaitAll()
        val okCount = res.count { it.second.first != null }
        res.forEach { (h, r) -> if (r.first != null || okCount > 0) record(ctx, h, r.first != null, r.first, null, addIfMissing = false) }
        okCount
    }

    // ───────────────────────── "تلقائي" وقت الاتصال ─────────────────────────

    /**
     * لو خانة العنوان "auto": أحسن عنوان للشبكة الحالية بيبقى الأساسي، واللي بعده احتياطي —
     * والاتصال نفسه بيختار أسرع واحد شغّال منهم ويتنقل لو وقع.
     */
    /** عناوين احتياطية لو الدفتر فاضي */
    private val BUILTIN = listOf("www.speedtest.net", "www.payfort.com")

    fun isAuto(v: String) = v.trim().substringBefore(':').equals(AUTO, true)

    fun applyAuto(ctx: Context, cfg: TunnelConfig): TunnelConfig {
        val vAuto = isAuto(cfg.vServer)
        val pxAuto = isAuto(cfg.plProxy)
        val hAuto = isAuto(cfg.plHost)
        if (!vAuto && !pxAuto && !hAuto) return cfg
        val best = (hosts(ctx, 8) + BUILTIN).distinct()
        AppLog.i(TAG, "تلقائي على ${net(ctx).second}: ${best.take(4).joinToString()}")
        var c = cfg
        if (vAuto) c = c.copy(vServer = best.first(), backupAddresses = (best.drop(1) + cfg.backupAddresses).distinct())
        if (pxAuto) {
            val port = cfg.plProxy.substringAfter(':', "").toIntOrNull() ?: cfg.plPort
            c = c.copy(plProxy = "${best.first()}:$port",
                backupAddresses = (best.drop(1).map { "$it:$port" } + cfg.backupAddresses).distinct())
        }
        if (hAuto) {
            val pick = AddressPool.fastest(best.take(6), cfg.plPort)?.substringBeforeLast(':') ?: best.first()
            c = c.copy(plHost = pick)
        }
        return c
    }
}
