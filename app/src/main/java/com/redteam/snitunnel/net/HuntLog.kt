package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.99.61 — سجل مستكشف المسارات (طلب علي: «مبقتش عارف أشوف العناوين اللي بيدور عليها مستكشف المسارات من أنهي مجموعة، ومش عارف هل كل مرة بيعيد من نفس
 * المكان»، problems.md #122): لكل شبكة ولكل مجموعة، كل عنوان اتجرّب ونتيجته. منه [HuntMap] بترسم المحطات، ومنه البحث اللي وقف في نص
 * مجموعة بيكمّل من بعد اللي اتجرّب ([resume]) بدل ما يبدأها من الأول. أسماء ونتايج بس، مفيش مفاتيح.
 */
object HuntLog {
    /** [OUT] = الموقع مش على Cloudflare، فماينفعش يبقى عنوان دخول (الاسم نفسه ممكن يتجرّب كتمويه) */
    enum class Res(val code: String) { OK("1"), NO("0"), OUT("x") }

    /** اللي اتعرف عن مجموعة في لفّتها الحالية. [at] = اللفة بدأت امتى */
    data class Seen(val at: Long, val hosts: Map<String, Res>)

    /** البحث الشغّال دلوقتي: المجموعة والعنوان اللي في الإيد، وآخر طريق اتلقى */
    data class Live(val net: String = "", val ring: String = "", val name: String = "", val host: String = "", val tick: Int = 0,
                    val win: ServerProfile? = null, val winRing: String = "")

    /** السباق الافتتاحي (اللي نجح قبل كده والطرق المباشرة) — قبل أي مجموعة */
    const val OPEN = "open"
    private const val MAX_HOSTS = 1000
    private const val MAX_KEYS = 3000
    private const val NETS = 8
    private const val SAVE_MS = 3000L

    private class Group(var at: Long) { val hosts = LinkedHashMap<String, Res>(); val keys = LinkedHashSet<Int>() }

    private val _live = MutableStateFlow(Live())
    val live: StateFlow<Live> = _live
    private val mem = HashMap<String, HashMap<String, Group>>()
    private var savedAt = 0L

    // ---------- المنطق (صافي) ----------

    /** نجاح واحد بيكسب، وتجربة فعلية بتكسب «مش على Cloudflare». الأقدم بيطلع لو العدد زاد */
    internal fun put(m: LinkedHashMap<String, Res>, host: String, r: Res, max: Int = MAX_HOSTS) {
        val h = host.trim().lowercase()
        if (h.isEmpty()) return
        val old = m[h]
        if (old == Res.OK || old == Res.NO && r == Res.OUT) return
        m[h] = r
        if (m.size > max) m.keys.first().let { m.remove(it) }
    }

    /** اللفة دي لسه بتاعتنا؟ لا لو المجموعة خلصت بعدها، أو عدّى عليها يوم */
    internal fun stale(at: Long, ended: Long, now: Long) = ended >= at || now - at >= HuntRings.EXHAUST_MS

    // ---------- الحفظ ----------

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("hunt_log", Context.MODE_PRIVATE)

    private fun net(ctx: Context, netKey: String): HashMap<String, Group> = mem.getOrPut(netKey) {
        val out = HashMap<String, Group>()
        runCatching {
            val o = JSONObject(sp(ctx).getString("n_$netKey", null) ?: return@runCatching)
            for (id in o.keys()) { val g = o.getJSONObject(id); out[id] = Group(g.optLong("t")).apply {
                g.optJSONObject("h")?.let { h -> h.keys().forEach { k -> Res.entries.firstOrNull { it.code == h.optString(k) }?.let { hosts[k] = it } } }
                g.optJSONArray("k")?.let { a -> for (i in 0 until a.length()) keys += a.optInt(i) }
            } }
        }
        out
    }

    @Synchronized private fun save(ctx: Context, netKey: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - savedAt < SAVE_MS) return
        savedAt = now
        val o = JSONObject()
        net(ctx, netKey).forEach { (id, g) -> o.put(id, JSONObject().put("t", g.at)
            .put("h", JSONObject().also { h -> g.hosts.forEach { (k, r) -> h.put(k, r.code) } })
            .put("k", JSONArray().also { a -> g.keys.forEach { a.put(it) } })) }
        val p = sp(ctx); val order = (listOf(netKey) + (p.getString("order", "") ?: "").split('\n').filter { it.isNotBlank() && it != netKey })
        p.edit().putString("n_$netKey", o.toString()).putString("order", order.take(NETS).joinToString("\n")).apply { order.drop(NETS).forEach { remove("n_$it") } }.apply()
    }

    // ---------- مستكشف المسارات بيكتب ----------

    /** داخلين مجموعة. لفة قديمة خلصت؟ بتتمسح ونبدأ لفة جديدة */
    @Synchronized fun enter(ctx: Context, netKey: String, ring: String, name: String) {
        if (ring != OPEN) {
            val m = net(ctx, netKey); val now = System.currentTimeMillis()
            if (m[ring]?.let { stale(it.at, HuntRings.finishedAt(ctx, netKey, ring), now) } != false) m[ring] = Group(now)
            save(ctx, netKey, force = true)
        }
        _live.update { it.copy(net = netKey, ring = ring, name = name, host = "", tick = it.tick + 1) }
    }

    /** العنوان اللي بيتجرّب دلوقتي */
    fun now(host: String) { if (host.isNotBlank()) _live.update { it.copy(host = host) } }

    fun note(ctx: Context, netKey: String, ring: String, host: String, r: Res) = note(ctx, netKey, ring, listOf(host), r)

    @Synchronized fun note(ctx: Context, netKey: String, ring: String, hosts: Collection<String>, r: Res) {
        val g = net(ctx, netKey)[ring] ?: return
        hosts.forEach { put(g.hosts, it, r) }
        save(ctx, netKey)
        _live.update { it.copy(tick = it.tick + 1) }
    }

    /** النت نفسه كان واقع: النتايج دي مش حكم على العناوين */
    @Synchronized fun undo(ctx: Context, netKey: String, ring: String, hosts: Collection<String>) {
        val g = net(ctx, netKey)[ring] ?: return
        hosts.forEach { h -> h.trim().lowercase().let { if (g.hosts[it] == Res.NO) g.hosts.remove(it) } }
        _live.update { it.copy(tick = it.tick + 1) }
    }

    fun win(p: ServerProfile, ringName: String) = _live.update { it.copy(win = p, winRing = ringName, tick = it.tick + 1) }
    fun lost(p: ServerProfile) = _live.update { if (it.win?.let { w -> MyWays.key(w) == MyWays.key(p) } == true) it.copy(win = null, tick = it.tick + 1) else it }
    /** بحث جديد بدأ */
    fun begin() = _live.update { Live(tick = it.tick + 1) }
    fun end(ctx: Context, netKey: String) { save(ctx, netKey, force = true); _live.update { it.copy(ring = "", host = "", tick = it.tick + 1) } }

    /** تركيبات اتجرّبت لحد آخرها في اللفة دي (بصمتها بس) */
    @Synchronized fun tried(ctx: Context, netKey: String, ring: String, keys: Collection<String>) {
        val g = net(ctx, netKey)[ring] ?: return
        if (g.keys.size + keys.size <= MAX_KEYS) keys.forEach { g.keys += it.hashCode() }
        save(ctx, netKey)
    }

    /** البحث وقف في نص المجموعة؟ دي التركيبات اللي مش محتاجة تتعاد */
    @Synchronized fun resume(ctx: Context, netKey: String, ring: String): Set<Int> = net(ctx, netKey)[ring]?.keys?.toSet().orEmpty()

    // ---------- الشاشة بتقرا ----------

    @Synchronized fun of(ctx: Context, netKey: String): Map<String, Seen> = net(ctx, netKey).mapValues { (_, g) -> Seen(g.at, LinkedHashMap(g.hosts)) }

    /** «ابدأ من المجموعة الأولى» */
    @Synchronized fun clear(ctx: Context, netKey: String) { net(ctx, netKey).clear(); save(ctx, netKey, force = true); _live.update { it.copy(tick = it.tick + 1) } }
}
