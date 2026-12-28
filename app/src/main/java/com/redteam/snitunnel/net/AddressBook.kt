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
 * - العنوان اللي فشل 3 مرات متتالية على شبكة بيتستبعد منها (إلا لو مثبّت).
 * - الفحص حقيقي (راجع [AddressProbe]): أخضر = سيرفرك رد، أصفر = Cloudflare بس، أحمر = مقطوع،
 *   والأخضر بيبقى "محتاج فحص" بعد 6 ساعات.
 * - التنظيف بيمسح اللي مانجحش في أي شبكة من أسبوعين (إلا المثبّت).
 * - القيمة "auto" في خانة العنوان = أحسن عناوين الدفتر وقت الاتصال.
 */
object AddressBook {
    private const val TAG = "AddrBook"
    private const val PREF = "address_book"
    const val AUTO = "auto"
    private const val DAY = 24 * 3600_000L
    private const val MAX_UNPINNED = 150
    /** الأخضر بيقدم بعد 6 ساعات ويبقى "محتاج فحص" */
    const val STALE_MS = 6 * 3600_000L

    /**
     * last: آخر نتيجة على الشبكة — "ok" سيرفرك رد، "cf" Cloudflare بس، "fail" مقطوع،
     * "" = بيانات قديمة من قبل الفحص الحقيقي (بتتعامل "محتاج فحص").
     */
    data class NetStat(
        val ok: Int = 0, val fail: Int = 0, val streak: Int = 0,
        val ms: Long = -1, val mbps: Double = -1.0, val at: Long = 0, val okAt: Long = 0,
        val cf: Int = 0, val last: String = "", val why: String = "", val colo: String = "", val port: Int = 0,
        /** كـ SNI (للدومينات): "ok" | "blocked" | "fail" | "ipdown" | "" */
        val sl: String = "", val sms: Long = -1, val sat: Long = 0, val sw: String = "",
        /** الموقع نفسه بيفتح؟ "up" | "down" | "" */
        val site: String = "", val siteAt: Long = 0
    ) {
        val tries get() = ok + fail + cf
        fun toJson(): JSONObject = JSONObject().put("ok", ok).put("f", fail).put("st", streak)
            .put("ms", ms).put("mb", mbps).put("at", at).put("okAt", okAt)
            .put("cf", cf).put("l", last).put("w", why).put("c", colo).put("pt", port)
            .put("sl", sl).put("sms", sms).put("sat", sat).put("sw", sw).put("su", site).put("suAt", siteAt)
        companion object {
            fun from(o: JSONObject) = NetStat(o.optInt("ok"), o.optInt("f"), o.optInt("st"),
                o.optLong("ms", -1), o.optDouble("mb", -1.0), o.optLong("at"), o.optLong("okAt"),
                o.optInt("cf"), o.optString("l"), o.optString("w"), o.optString("c"), o.optInt("pt"),
                o.optString("sl"), o.optLong("sms", -1), o.optLong("sat"), o.optString("sw"), o.optString("su"), o.optLong("suAt"))
        }
    }

    /** لون العنوان على الشبكة الحالية */
    enum class Health(val rank: Int) {
        GREEN(6),      // خادمك رد في آخر 6 ساعات
        STALE(5),      // نجح من قبل بس من زمان (أو فحص قديم) — محتاج فحص
        UNKNOWN(4),    // ماتجرّبش خالص
        OTHER_NET(3),  // اشتغل على شبكة تانية، لسه ماتجرّبش هنا
        YELLOW(2),     // Cloudflare يردّ فقط مش واصل لخادمك
        RED(1)         // مقطوع
    }

    data class Entry(
        val host: String,
        val pinned: Boolean = false,
        val added: Long = System.currentTimeMillis(),
        val source: String = "scan",
        val nets: Map<String, NetStat> = emptyMap(),
        /** ليه اتضاف (مثلاً "جار 104.18.5.20" أو "فرعي من x.com") */
        val why: String = ""
    ) {
        val isIp get() = AddressPool.v4(host) != null
        fun on(net: String): NetStat? = nets[net]
        /** مستبعد على الشبكة دي: فشل 3 مرات متتالية (المثبّت عمره ما يستبعد) */
        fun hiddenOn(net: String) = !pinned && (nets[net]?.streak ?: 0) >= 3 && nets[net]?.sl != "ok"
        /** أعلى = أحسن. null = ماتفحصش على الشبكة دي */
        fun score(net: String): Double? {
            val s = nets[net] ?: return null
            val tries = s.tries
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
        fun toJson(): JSONObject = JSONObject().put("h", host).put("p", pinned).put("a", added).put("s", source).put("y", why)
            .put("n", JSONObject().apply { nets.forEach { (k, v) -> put(k, v.toJson()) } })
        companion object {
            fun from(o: JSONObject): Entry {
                val n = o.optJSONObject("n") ?: JSONObject()
                return Entry(o.getString("h"), o.optBoolean("p"), o.optLong("a"), o.optString("s", "scan"),
                    n.keys().asSequence().associateWith { NetStat.from(n.getJSONObject(it)) }, o.optString("y"))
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
        } catch (e: Exception) { AppLog.w(TAG, "الدفتر تالف — سيُنشأ من جديد", e); emptyList() } else emptyList()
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

    /** أول تشغيل: نجيب العناوين القديمة (working_addrs) ونتايج الاستكشاف المحفوظة لكل شبكة */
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

    /** يشيل البروتوكول والمسار والمنفذ ويتأكد إن ده IP أو دومين سليم */
    fun normalize(raw: String): String? {
        var h = raw.trim().lowercase().removePrefix("http://").removePrefix("https://").substringBefore('/').trim()
        if (h.count { it == ':' } == 1) h = h.substringBefore(':')
        if (h.isEmpty() || h == AUTO) return null
        if (AddressPool.v4(h) != null) return h
        return h.takeIf { Regex("^(?=.{3,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$").matches(it) }
    }

    fun parse(text: String): List<String> = AddressPool.parse(text).mapNotNull { normalize(it) }.distinct()

    // ───────────────────────── تعديل ─────────────────────────

    /** يضيف عناوين جديدة (من غير تكرار) — بيرجّع عدد الجديد. [why] = سبب الإضافة (يظهر جنب العنوان) */
    fun add(ctx: Context, hosts: List<String>, source: String = "user", why: String = ""): Int {
        var n = 0
        edit(ctx) { l ->
            hosts.mapNotNull { normalize(it) }.distinct().forEach { h ->
                if (l.none { it.host == h }) { l += Entry(h, source = source, why = why); n++ }
            }
        }
        return n
    }

    /**
     * يسجّل نتيجة: ok=true معناها سيرفرك رد فعلاً (فحص حقيقي أو اتصال نجح) — بيصفّر الفشل المتتالي.
     * ok=false = مقطوع.
     */
    fun record(ctx: Context, host: String, ok: Boolean, ms: Long? = null, mbps: Double? = null,
               netKey: String = net(ctx).first, addIfMissing: Boolean = ok,
               colo: String = "", port: Int = 0, why: String = "") {
        val h = normalize(host) ?: return
        edit(ctx) { l ->
            var i = l.indexOfFirst { it.host == h }
            if (i < 0) { if (!addIfMissing) return@edit; l += Entry(h); i = l.lastIndex }
            val e = l[i]; val s = e.nets[netKey] ?: NetStat(); val now = System.currentTimeMillis()
            val ns = if (ok) s.copy(ok = s.ok + 1, streak = 0, ms = ms ?: s.ms,
                    mbps = if (mbps != null && mbps > 0) mbps else s.mbps, at = now, okAt = now, last = "ok",
                    why = why, colo = colo.ifBlank { s.colo }, port = if (port > 0) port else s.port)
                else s.copy(fail = s.fail + 1, streak = s.streak + 1, at = now, last = "fail", why = why)
            l[i] = e.copy(nets = e.nets + (netKey to ns))
        }
    }

    /** Cloudflare (أو المشغّل) بيرد بس مش واصل لسيرفرك — أصفر. مش مقطوع، فبيصفّر الفشل المتتالي (ويرجع من المستبعدين) */
    fun recordCf(ctx: Context, host: String, why: String, ms: Long? = null,
                 netKey: String = net(ctx).first, addIfMissing: Boolean = false, colo: String = "") {
        val h = normalize(host) ?: return
        edit(ctx) { l ->
            var i = l.indexOfFirst { it.host == h }
            if (i < 0) { if (!addIfMissing) return@edit; l += Entry(h); i = l.lastIndex }
            val e = l[i]; val s = e.nets[netKey] ?: NetStat()
            l[i] = e.copy(nets = e.nets + (netKey to s.copy(cf = s.cf + 1, streak = 0, ms = ms ?: s.ms,
                at = System.currentTimeMillis(), last = "cf", why = why, colo = colo.ifBlank { s.colo })))
        }
    }

    /** يسجّل نتيجة فحص حقيقي */
    fun recordResult(ctx: Context, host: String, r: AddressProbe.Result, mbps: Double? = null,
                     netKey: String = net(ctx).first, addIfMissing: Boolean = false) = when (r.verdict) {
        AddressProbe.Verdict.SERVER -> record(ctx, host, true, r.ms, mbps, netKey, addIfMissing, r.colo, r.port ?: 0, r.reason)
        AddressProbe.Verdict.CF_ONLY -> recordCf(ctx, host, r.reason, r.ms, netKey, addIfMissing, r.colo)
        AddressProbe.Verdict.DEAD -> record(ctx, host, false, netKey = netKey, addIfMissing = addIfMissing, why = r.reason)
    }

    /** نتيجة اختبار الاسم كـ SNI ("ipdown" مابيتسجّلش — مالوش دعوة بالاسم) */
    fun recordSni(ctx: Context, host: String, r: AddressProbe.SniResult, netKey: String = net(ctx).first) {
        if (r.state == "ipdown") return
        val h = normalize(host) ?: return
        edit(ctx) { l ->
            val i = l.indexOfFirst { it.host == h }; if (i < 0) return@edit
            val e = l[i]; val st = e.nets[netKey] ?: NetStat()
            l[i] = e.copy(nets = e.nets + (netKey to st.copy(sl = r.state, sms = r.ms ?: st.sms,
                sat = System.currentTimeMillis(), sw = r.reason)))
        }
    }

    /** الموقع نفسه بيفتح؟ */
    fun recordSite(ctx: Context, host: String, up: Boolean, netKey: String = net(ctx).first) {
        val h = normalize(host) ?: return
        edit(ctx) { l ->
            val i = l.indexOfFirst { it.host == h }; if (i < 0) return@edit
            val e = l[i]; val st = e.nets[netKey] ?: NetStat()
            l[i] = e.copy(nets = e.nets + (netKey to st.copy(site = if (up) "up" else "down", siteAt = System.currentTimeMillis())))
        }
    }

    /** نقل إحصائيات شبكة لاسم جديد (الواي فاي القديم "wifi" ← "wifi:اسم الشبكة") */
    fun renameNet(ctx: Context, from: String, to: String) = edit(ctx) { l ->
        for (i in l.indices) {
            val e = l[i]; val s = e.nets[from] ?: continue
            if (e.nets.containsKey(to)) continue
            l[i] = e.copy(nets = e.nets - from + (to to s))
        }
    }

    /**
     * يمسح المستبعدين على الشبكة دي — إلا المثبّت واللي شغّال على شبكة تانية.
     * بيرجّع (اتمسح، اتساب لأنه شغّال على شبكة تانية)
     */
    fun removeExcluded(ctx: Context, netKey: String = net(ctx).first): Pair<Int, Int> {
        var removed = 0; var kept = 0
        edit(ctx) { l ->
            val ex = l.filter { it.hiddenOn(netKey) }
            val keep = ex.filter { e -> e.nets.any { (k, s) -> k != netKey && s.ok > 0 } }
            kept = keep.size
            val drop = (ex - keep.toSet()).toSet()
            removed = drop.size
            l.removeAll(drop)
        }
        return removed to kept
    }

    /** مقطوع في كل حتة: مش مثبّت، ومانجحش ولا مرة على أي شبكة، وفشل 3 مرات متتالية على كل شبكة اتجرّب عليها */
    fun deadEverywhere(e: Entry): Boolean = !e.pinned && e.nets.isNotEmpty() &&
        e.nets.values.all { it.ok == 0 && it.sl != "ok" && it.streak >= 3 }

    fun countDeadEverywhere(): Int = _items.value.count { deadEverywhere(it) }

    /** يمسح المقطوع في كل حتة — بيرجّع العدد */
    fun removeDeadEverywhere(ctx: Context): Int {
        var n = 0
        edit(ctx) { l -> val d = l.filter { deadEverywhere(it) }.toSet(); n = d.size; l.removeAll(d) }
        return n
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

    /** مرتّبة للشبكة الحالية: المثبّت، وبعده حسب اللون (أخضر ← محتاج فحص ← جديد ← أصفر ← أحمر)، وبعده التقييم */
    fun ranked(ctx: Context, netKey: String = net(ctx).first, includeHidden: Boolean = false): List<Entry> {
        ensure(ctx)
        return _items.value.filter { includeHidden || !it.hiddenOn(netKey) }
            .sortedWith(compareByDescending<Entry> { it.pinned }
                .thenByDescending { health(it, netKey).rank }
                .thenByDescending { it.score(netKey) ?: it.bestAnywhere() })
    }

    fun hosts(ctx: Context, n: Int = 40, netKey: String = net(ctx).first) = ranked(ctx, netKey).take(n).map { it.host }

    /** يرجّع عنوان اتحذف (تراجع) */
    fun restore(ctx: Context, e: Entry) = edit(ctx) { l -> if (l.none { it.host == e.host }) l += e }

    /** 2.73: حذف كذا عنوان مرة واحدة — بيرجّع المحذوف (عشان «تراجع») */
    fun removeMany(ctx: Context, hosts: Collection<String>): List<Entry> {
        val set = hosts.toSet(); var out: List<Entry> = emptyList()
        edit(ctx) { l -> out = l.filter { it.host in set }; l.removeAll { it.host in set } }
        AppLog.i("AddressBook", "حُذف ${out.size} عنوان")
        return out
    }

    /** 2.73: ترجيع اللي اتمسح (بنفس ترتيبه وبياناته) */
    fun restoreMany(ctx: Context, list: List<Entry>) = edit(ctx) { l ->
        val have = l.map { it.host }.toHashSet()
        list.forEach { if (have.add(it.host)) l += it }
    }

    // ───────────────────────── نصوص العرض ─────────────────────────

    fun ago(t: Long): String {
        if (t <= 0) return ""
        val m = (System.currentTimeMillis() - t) / 60_000
        return when {
            m < 1 -> "الآن"; m < 60 -> "من $m دقيقة"; m < 24 * 60 -> "من ${m / 60} ساعة"; else -> "من ${m / 1440} يوم"
        }
    }

    fun netLabel(key: String): String = when {
        key == "wifi" -> "واي فاي"
        key.startsWith("wifi:") -> "واي فاي ${key.removePrefix("wifi:")}"
        key.startsWith("cell:") -> "بيانات ${key.removePrefix("cell:").ifBlank { "الجوال" }}"
        key == "eth" -> "إيثرنت"
        else -> key
    }

    /** سطر وصف العنوان على شبكة معيّنة */
    fun summary(e: Entry, netKey: String): String {
        val s = e.on(netKey)
        val h = health(e, netKey)
        val extra = listOfNotNull(e.why.takeIf { it.isNotBlank() })
        if (s == null || s.tries == 0) {
            val other = e.nets.filter { it.value.ok > 0 }.keys.firstOrNull()
            return (listOf(if (other != null) "عمل على ${netLabel(other)}، ولم يُجرَّب هنا بعد" else "لم يُفحص بعد") + extra)
                .joinToString(" · ")
        }
        val head = when (h) {
            // Cloudflare بيبان من cf-ray (colo)؛ غير كده الرد جاي من الموقع نفسه
            Health.YELLOW -> (if (s.colo.isNotBlank()) "Cloudflare يردّ لكن: " else "ردّ الموقع لكنه لن يوصلك إلى خادمك: ") +
                s.why.ifBlank { "لا يصل إلى خادمك" }
            Health.RED -> (s.why.ifBlank { "لا يصل إلى خادمك" }) + if (s.streak > 1) " · ${s.streak} مرات متتالية" else ""
            Health.STALE -> if (s.last.isEmpty()) "محتاج فحص (فحص قديم)" else "محتاج فحص · آخر نجاح ${ago(s.okAt)}"
            else -> null
        }
        return (listOfNotNull(
            head,
            s.ms.takeIf { it > 0 && h != Health.RED }?.let { "${it}ms" },
            s.mbps.takeIf { it > 0 && h == Health.GREEN }?.let { String.format(java.util.Locale.US, "%.1f Mbps", it) },
            s.colo.takeIf { it.isNotBlank() },
            if (h == Health.GREEN) ago(s.okAt) else if (h != Health.STALE) ago(s.at) else null
        ) + extra).filter { it.isNotBlank() }.joinToString(" · ")
    }

    /** لون العنوان على الشبكة دي */
    fun health(e: Entry, netKey: String, now: Long = System.currentTimeMillis()): Health {
        val s = e.on(netKey)
        if (s == null || s.tries == 0)
            return if (e.nets.any { it.key != netKey && it.value.ok > 0 }) Health.OTHER_NET else Health.UNKNOWN
        return when (s.last) {
            "ok" -> if (now - s.okAt > STALE_MS) Health.STALE else Health.GREEN
            "cf" -> Health.YELLOW
            "fail" -> Health.RED
            // بيانات قديمة (قبل الفحص الحقيقي): اللي كان ناجح بقى "محتاج فحص"
            else -> if (s.streak == 0 && s.ok > 0) Health.STALE else Health.RED
        }
    }

    /** لون الاسم كـ SNI (للدومينات بس — null للـ IP) */
    fun sniHealth(e: Entry, netKey: String, now: Long = System.currentTimeMillis()): Health? {
        if (e.isIp) return null
        val s = e.on(netKey) ?: return Health.UNKNOWN
        return when (s.sl) {
            "ok" -> if (now - s.sat > STALE_MS) Health.STALE else Health.GREEN
            "blocked", "fail" -> Health.RED
            else -> Health.UNKNOWN
        }
    }

    /** لون النقطة جنب العنوان: أحسن الاتنين (كعنوان أو كـ SNI) */
    fun displayHealth(e: Entry, netKey: String): Health {
        val a = health(e, netKey); val b = sniHealth(e, netKey) ?: return a
        // الـ SNI بيرفع اللون بس لو اتأكد إنه شغّال — "ماتجرّبش" مايخفيش الأصفر
        return if ((b == Health.GREEN || b == Health.STALE) && b.rank > a.rank) b else a
    }

    /** سطر "كـ SNI" */
    fun sniSummary(e: Entry, netKey: String): String? {
        if (e.isIp) return null
        val s = e.on(netKey)
        return when (s?.sl.orEmpty()) {
            "ok" -> "كـ SNI: ✓ عدّى ووصل لخادمك" + (s!!.sms.takeIf { it > 0 }?.let { " · ${it}ms" } ?: "") +
                (if (System.currentTimeMillis() - s.sat > STALE_MS) " · محتاج فحص" else " · ${ago(s.sat)}")
            "blocked" -> "كـ SNI: ✗ ${s!!.sw.ifBlank { "انقطع" }}"
            "fail" -> "كـ SNI: ✗ ${s!!.sw}"
            else -> "كـ SNI: لم يُجرَّب هنا بعد"
        }
    }

    /** سطر "الموقع نفسه" */
    fun siteSummary(e: Entry, netKey: String): String? {
        if (e.isIp) return null
        return when (e.on(netKey)?.site.orEmpty()) {
            "up" -> "الموقع نفسه يعمل ✓"
            "down" -> "الموقع نفسه لا يُفتح من هذه الشبكة ✗"
            else -> null
        }
    }

    /** شغّال فعلاً (أخضر أو محتاج فحص) — للاقتراحات */
    fun usable(e: Entry, netKey: String) = health(e, netKey).let { it == Health.GREEN || it == Health.STALE }

    // ───────────────────────── فحص ─────────────────────────

    private fun domain(ctx: Context) =
        CredentialsRepository(ctx).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim() ?: "snitunnel.site"

    /**
     * يفحص عنوان فحص حقيقي (بانر SSH من سيرفرك — راجع [AddressProbe]) ويسجّل النتيجة.
     * السرعة اختيارية (بتستهلك شوية داتا) وبتتقاس بس لو العنوان وصل لسيرفرك.
     */
    data class TestOutcome(val addr: AddressProbe.Result, val mbps: Double?, val sni: AddressProbe.SniResult?)

    suspend fun test(ctx: Context, host: String, withSpeed: Boolean = false): TestOutcome {
        val netKey = net(ctx).first
        val r = probe(ctx, host, netKey)
        val mb = if (r.ok && withSpeed) withContext(Dispatchers.IO) { CloudflareHunter.speed(host, bytes = 5_000_000) } else null
        recordResult(ctx, host, r, mb, netKey)
        val sn = if (AddressPool.v4(host) == null) sniAndSite(ctx, host, netKey, null) else null
        return TestOutcome(r, mb, sn)
    }

    /** IP السيرفر من ملف السيرفر (لاختبار الأسماء كـ SNI) — فاضي لو مش متسجّل */
    fun serverIp(ctx: Context): String =
        CredentialsRepository(ctx).loadAll().firstOrNull { it.serverIp.isNotBlank() }?.serverIp?.trim().orEmpty()

    /**
     * للدومينات: الموقع نفسه بيفتح؟ + الاسم كـ SNI لسيرفرك. [ipUp] = نتيجة فحص IP السيرفر لو اتعمل من قبل
     * (في "افحص الكل" بيتعمل مرة واحدة). بيرجّع نتيجة SNI أو null لو ماتجرّبش.
     */
    /** إعداد Hysteria2 لاختبار الأسماء كـ SNI: من أول سيرفر Hysteria2 محفوظ، وإلا من Server Profile */
    data class HyCfg(val server: String, val port: Int, val password: String, val pin: String, val obfs: String)

    fun hyConfig(ctx: Context): HyCfg? {
        com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.value
            .firstOrNull { it.protocol.isHysteria && it.hyServer.isNotBlank() && it.hyPassword.isNotBlank() }
            ?.let { return HyCfg(it.hyServer.trim(), it.hyPort, it.hyPassword.trim(), it.hyPin.trim(), it.hyObfs.trim()) }
        val c = CredentialsRepository(ctx).loadAll().firstOrNull { it.serverIp.isNotBlank() && it.hyPassword.isNotBlank() } ?: return null
        return HyCfg(c.serverIp.trim(), 443, c.hyPassword.trim(), c.hyPin.trim(), "")
    }

    /**
     * الاسم كـ SNI على Hysteria2 (QUIC/UDP): بنشغّل العميل بالاسم ده ونشوف بيتصل بسيرفرك ولا لأ.
     * ده الاختبار الصح لما TCP للسيرفر محجوب (اختبار TLS العادي مش هيوصل أصلاً).
     */
    fun hySni(ctx: Context, cfg: HyCfg, name: String): AddressProbe.SniResult {
        val port = try { java.net.ServerSocket(0).use { it.localPort } } catch (_: Exception) { 18500 + (name.hashCode() and 0xff) }
        // 2.99: بمحرّك Xray (الأصلي اتشال) — start بيعمل طلب حقيقي عبر النفق، فالنجاح هنا معناه إن الاسم عدّى فعلاً
        val b = XrayHyBridge(ctx.applicationInfo.nativeLibraryDir, ctx.cacheDir.absolutePath, port,
            cfg.server, cfg.port, cfg.password, name, cfg.pin, cfg.obfs)
        val t0 = System.currentTimeMillis()
        return try {
            b.start(readyTimeoutMs = 8000, verifyTimeoutMs = 12000)
            AddressProbe.SniResult("ok", System.currentTimeMillis() - t0, "عدّى على Hysteria2 (UDP) ووصل لخادمك")
        } catch (e: Exception) {
            val msg = (b.lastError ?: e.message ?: "").lowercase()
            when {
                "udp" in msg || "timeout" in msg || "network activity" in msg ->
                    AddressProbe.SniResult("blocked", null, "Hysteria2 بهذا الاسم لم يردّ (UDP)")
                else -> AddressProbe.SniResult("fail", null, (b.lastError ?: e.message ?: "فشل").take(120))
            }
        } finally { b.stop() }
    }

    /** الطريق اللي اختبار SNI هيمشي فيه دلوقتي: Hysteria2 (لو متسجّل) أو TLS على 443 */
    private fun sniTester(ctx: Context): Pair<String, (String) -> AddressProbe.SniResult>? {
        hyConfig(ctx)?.let { hy -> return "hy2" to { n: String -> hySni(ctx, hy, n) } }
        val ip = serverIp(ctx).ifBlank { return null }
        return "tls" to { n: String -> AddressProbe.sni(n, ip) }
    }

    /** السيرفر واصل على الطريق ده؟ (Hysteria2: اتصال باسم يوتيوب المعروف إنه شغّال؛ TLS: TCP على 443) */
    private fun baselineUp(ctx: Context, kind: String): Boolean =
        if (kind == "hy2") hyConfig(ctx)?.let { hySni(ctx, it, "www.youtube.com").ok } ?: false
        else AddressProbe.ipReachable(serverIp(ctx))

    private suspend fun sniAndSite(ctx: Context, host: String, netKey: String, ipUp: Boolean?,
                                   sniGate: (suspend (suspend () -> AddressProbe.SniResult) -> AddressProbe.SniResult?)? = null): AddressProbe.SniResult? =
        withContext(Dispatchers.IO) {
            recordSite(ctx, host, CloudflareHunter.probe(host, host, 4000) != null, netKey)
            val (kind, test) = sniTester(ctx) ?: return@withContext null
            val down = AddressProbe.SniResult("ipdown", null,
                if (kind == "hy2") "خادمك لا يردّ على Hysteria2 (UDP) الآن" else "عنوان IP الخادم نفسه غير واصل الآن")
            if (sniGate != null) {
                // "افحص الكل": الاتصالات بسيرفرك بتعدّي من بوابة (2 مع بعض وبينهم فاصل) عشان مانلفتش النظر
                val r = sniGate { if (ipUp == false) down else test(host) } ?: return@withContext null
                recordSni(ctx, host, r, netKey)
                return@withContext r
            }
            // فحص عنوان واحد: نجرّب الاسم؛ لو فشل نتأكد إن السيرفر نفسه واصل قبل ما نحكم على الاسم
            var r = test(host)
            if (!r.ok && host != "www.youtube.com" && !baselineUp(ctx, kind)) r = down
            recordSni(ctx, host, r, netKey)
            r
        }

    private suspend fun probe(ctx: Context, host: String, netKey: String): AddressProbe.Result = withContext(Dispatchers.IO) {
        val own = _items.value.firstOrNull { it.host == host }?.on(netKey)?.port?.takeIf { it == 80 || it == 443 }
        AddressProbe.real(host, domain(ctx), own ?: preferredPort(netKey))
    }

    /** المنفذ اللي أغلب العناوين الشغّالة على الشبكة دي نجحت عليه (80 لو مفيش تاريخ — زي إعداد البايلود الافتراضي) */
    fun preferredPort(netKey: String): Int {
        val ports = _items.value.mapNotNull { e -> e.on(netKey)?.takeIf { it.last == "ok" }?.port?.takeIf { it == 80 || it == 443 } }
        if (ports.isEmpty()) return 80
        return if (ports.count { it == 443 } > ports.count { it == 80 }) 443 else 80
    }

    /** sniOk/sniBad = نتايج الأسماء كـ SNI. ipDown = IP السيرفر كان مش واصل فماتجرّبتش الأسماء كـ SNI */
    data class Bulk(val server: Int, val cf: Int, val dead: Int, val total: Int, val recordedDead: Boolean,
                    val sniOk: Int = 0, val sniBad: Int = 0, val ipDown: Boolean = false, val noServerIp: Boolean = false,
                    val viaHysteria: Boolean = false)

    /**
     * يفحص قايمة بالتوازي (8 مع بعض). كل عنوان بيتلوّن أول ما يخلص (أخضر/أصفر)؛
     * المقطوع بيتسجّل في الآخر — ولو كله مقطوع (النت واقع) مابيسجّلش فشل.
     * الدومينات كمان بتتجرّب كـ SNI (بعد ما نتأكد مرة واحدة إن IP السيرفر واصل) وبنشوف الموقع نفسه بيفتح.
     * لو اتلغى في النص: اللي خلص بيفضل متسجّل.
     */
    suspend fun testAll(ctx: Context, hosts: List<String>, onEach: (Int, Int) -> Unit = { _, _ -> }): Bulk {
        val netKey = net(ctx).first
        val tester = sniTester(ctx)
        val hasDomains = hosts.any { AddressPool.v4(it) == null }
        val ipUp = if (tester != null && hasDomains) withContext(Dispatchers.IO) { baselineUp(ctx, tester.first) } else false
        val sem = Semaphore(8)
        val sniSem = Semaphore(2)
        val sniStop = java.util.concurrent.atomic.AtomicBoolean(!ipUp)
        val done = java.util.concurrent.atomic.AtomicInteger()
        val alive = java.util.concurrent.atomic.AtomicInteger()
        val cf = java.util.concurrent.atomic.AtomicInteger()
        val sniOk = java.util.concurrent.atomic.AtomicInteger()
        val sniBad = java.util.concurrent.atomic.AtomicInteger()
        val dead = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, String>>()
        var recorded = false
        try {
            coroutineScope {
                hosts.map { h -> async(Dispatchers.IO) { sem.withPermit {
                    val r = probe(ctx, h, netKey)
                    when (r.verdict) {
                        AddressProbe.Verdict.DEAD -> dead += h to r.reason
                        AddressProbe.Verdict.CF_ONLY -> { cf.incrementAndGet(); recordResult(ctx, h, r, null, netKey) }
                        AddressProbe.Verdict.SERVER -> { alive.incrementAndGet(); recordResult(ctx, h, r, null, netKey) }
                    }
                    if (AddressPool.v4(h) == null) {
                        val sr = sniAndSite(ctx, h, netKey, ipUp) { test ->
                            // بوابة SNI: اتنين بس مع بعض، فاصل 0.4 ثانية، ونقف لو IP السيرفر اتقفل في النص
                            if (sniStop.get()) null else sniSem.withPermit {
                                if (sniStop.get()) null else test().also {
                                    if (it.state == "ipdown") sniStop.set(true)
                                    kotlinx.coroutines.delay(400)
                                }
                            }
                        }
                        if (sr?.ok == true) sniOk.incrementAndGet() else if (sr != null && sr.state != "ipdown") sniBad.incrementAndGet()
                    }
                    onEach(done.incrementAndGet(), hosts.size)
                } } }.awaitAll()
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                if (alive.get() + cf.get() + sniOk.get() > 0) {
                    dead.forEach { (h, why) -> record(ctx, h, false, netKey = netKey, addIfMissing = false, why = why) }
                    recorded = true
                }
            }
        }
        return Bulk(alive.get(), cf.get(), dead.size, hosts.size, recorded, sniOk.get(), sniBad.get(),
            ipDown = hasDomains && tester != null && (!ipUp || sniStop.get() && sniOk.get() + sniBad.get() == 0),
            noServerIp = hasDomains && tester == null, viaHysteria = tester?.first == "hy2")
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
        val netKey = net(ctx).first
        // الأخضر والمحتاج فحص الأول، وبعدهم الجديد — الأصفر والأحمر مايتحطوش في "تلقائي" إلا لو مفيش غيرهم
        val book = ranked(ctx, netKey)
        val good = book.filter { health(it, netKey).rank >= Health.OTHER_NET.rank }.map { it.host }.take(8)
        val best = (good.ifEmpty { book.map { it.host }.take(4) } + BUILTIN).distinct()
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
