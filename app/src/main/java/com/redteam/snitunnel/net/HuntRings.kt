package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 2.77 «دوائر البحث» (طلب علي 2026-12-16): الصيّاد بيبدأ بدايرة صغيرة ويوسّع —
 * فودافون ← خدمات مرتبطة بيها ← الاتصالات المصرية ← مواقع مصرية ← حكومية ← عربية ← اتصالات عربية ← عالمية ← البحث الواسع القديم.
 *
 * - القايمة في assets/hunt_rings.json (تتعدّل من غير كود). الترتيب في الملف = ترتيب البحث.
 * - لكل شبكة: الدايرة اللي خلصت مابتتعادش 24 ساعة، فالبحث بيكمّل من الدايرة اللي بعدها.
 * - حد يومي 50 ميجا لكل شبكة (قرار علي): بعده الصيّاد بيستنى لحد بكرة أو لما الشبكة تتغيّر.
 * - Cloudflare: الموقع بيتجرّب كعنوان بس لو فعلاً على Cloudflare (DNS على الموبايل) — النتيجة بتتحفظ 7 أيام.
 */
object HuntRings {
    private const val TAG = "HuntRings"
    private const val PREF = "hunt_rings"

    data class Ring(val id: String, val name: String, val hosts: List<String>)

    /** الدايرة الأخيرة: البحث الواسع القديم (عناوين Cloudflare عشوائية + الدفتر + CloudflareSpeedTest) */
    const val WIDE = "wide"
    /** حد البحث اليومي لكل شبكة */
    const val DAY_BUDGET = 50L * 1024 * 1024
    /** الدايرة اللي خلصت على شبكة مابتتعادش قبل كده */
    const val EXHAUST_MS = 24 * 3600_000L
    /** UDP (أسماء التمويه): عيّنة الأول، والباقي بس لو حاجة من العيّنة نجحت */
    const val UDP_SAMPLE = 3
    const val UDP_DEEP_MAX = 15
    /** التعمّق حوالين عنوان Cloudflare عدّى المصافحة */
    const val CF_DEEP_MAX = 24
    private const val CF_TTL = 7 * 24 * 3600_000L

    @Volatile private var cache: List<Ring>? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 2.81: «الدائرة صفر» — خدمات التطبيقات المتسطّبة على الموبايل ([PhoneRing])، قبل كل الدواير */
    const val PHONE = "phone"

    fun all(ctx: Context): List<Ring> {
        val phone = PhoneRing.hosts(ctx)
        val base = fileRings(ctx)
        return if (phone.isEmpty()) base else listOf(Ring(PHONE, "خدمات تطبيقاتك", phone)) + base
    }

    private fun fileRings(ctx: Context): List<Ring> {
        cache?.let { return it }
        val list = runCatching {
            val txt = ctx.assets.open("hunt_rings.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val a = JSONObject(txt).getJSONArray("rings")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val h = o.optJSONArray("hosts")
                val hosts = if (h == null) emptyList()
                    else (0 until h.length()).map { h.getString(it).trim().lowercase() }.filter { it.isNotBlank() }.distinct()
                Ring(o.getString("id"), o.optString("name", o.getString("id")), hosts)
            }
        }.onFailure { AppLog.w(TAG, "تعذّرت قراءة دوائر البحث", it) }.getOrDefault(emptyList())
        val out = if (list.none { it.id == WIDE }) list + Ring(WIDE, "بحث واسع في Cloudflare", emptyList()) else list
        cache = out
        return out
    }

    /** عدد الدواير من غير الدائرة صفر */
    fun count(ctx: Context) = fileRings(ctx).size
    fun position(ctx: Context, id: String) = fileRings(ctx).indexOfFirst { it.id == id } + 1
    fun nameOf(ctx: Context, id: String): String = all(ctx).firstOrNull { it.id == id }?.name.orEmpty()
    fun label(ctx: Context, r: Ring) =
        if (r.id == PHONE) "الدائرة صفر: ${r.name}" else "الدائرة ${position(ctx, r.id)} من ${count(ctx)}: ${r.name}"

    // ---------- حالة كل شبكة ----------

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private fun st(ctx: Context, netKey: String): JSONObject {
        val o = runCatching { JSONObject(sp(ctx).getString("st_$netKey", "{}") ?: "{}") }.getOrDefault(JSONObject())
        if (o.optString("day") != today()) { o.put("day", today()); o.put("spent", 0L) }
        if (o.optJSONObject("ex") == null) o.put("ex", JSONObject())
        return o
    }

    private fun save(ctx: Context, netKey: String, o: JSONObject) =
        sp(ctx).edit().putString("st_$netKey", o.toString()).apply()

    /** أول دايرة ماخلصتش على الشبكة دي في آخر 24 ساعة. null = كل الدواير خلصت */
    @Synchronized
    fun current(ctx: Context, netKey: String): Ring? {
        val ex = st(ctx, netKey).optJSONObject("ex") ?: JSONObject()
        val now = System.currentTimeMillis()
        return all(ctx).firstOrNull { now - ex.optLong(it.id, 0) >= EXHAUST_MS }
    }

    @Synchronized
    fun exhaust(ctx: Context, netKey: String, id: String) {
        val o = st(ctx, netKey)
        o.getJSONObject("ex").put(id, System.currentTimeMillis())
        save(ctx, netKey, o)
    }

    /** 2.83: «ابحث الآن» — كل الدواير ترجع متاحة على الشبكة دي */
    @Synchronized
    fun resetAll(ctx: Context, netKey: String) {
        val o = st(ctx, netKey)
        o.put("ex", org.json.JSONObject())
        save(ctx, netKey, o)
    }

    @Synchronized
    fun spend(ctx: Context, netKey: String, bytes: Long) {
        if (bytes <= 0) return
        val o = st(ctx, netKey)
        o.put("spent", o.optLong("spent") + bytes)
        save(ctx, netKey, o)
    }

    fun spentToday(ctx: Context, netKey: String): Long = st(ctx, netKey).optLong("spent")
    fun overBudget(ctx: Context, netKey: String) = spentToday(ctx, netKey) >= DAY_BUDGET

    // ---------- Cloudflare ----------

    /**
     * عنوان IPv4 للموقع لو هو على Cloudflare، وإلا null. النتيجة (حتى السلبية) بتتحفظ 7 أيام.
     * لو الـ DNS ماردّش (مهلة أو خطأ) مابنحفظش — يتجرّب تاني المرة الجاية.
     */
    suspend fun cfIp(ctx: Context, host: String): String? {
        val h = host.trim().lowercase()
        if (AddressPool.v4(h) != null) return h.takeIf { HuntPlanner.rangeOf(it) != null }
        val k = "cf_$h"
        val now = System.currentTimeMillis()
        sp(ctx).getString(k, null)?.let { s ->
            val at = s.substringBefore('|').toLongOrNull() ?: 0L
            if (now - at < CF_TTL) return s.substringAfter('|', "").ifBlank { null }
        }
        val d = io.async { runCatching { InetAddress.getAllByName(h).mapNotNull { it.hostAddress } }.getOrNull() }
        val ips = withTimeoutOrNull(4000) { d.await() } ?: return null
        if (ips.isEmpty()) return null
        val cf = ips.firstOrNull { AddressPool.v4(it) != null && HuntPlanner.rangeOf(it) != null }
        sp(ctx).edit().putString(k, "$now|${cf.orEmpty()}").apply()
        return cf
    }

    /** أسماء فرعية من شهادة الموقع (تحت نفس الدومين) — للتعمّق حوالين اسم نجح */
    suspend fun subNames(host: String, max: Int): List<String> {
        val d = io.async { runCatching { SimilarFinder.certNames(host, 4000) }.getOrDefault(emptyList()) }
        val sans = withTimeoutOrNull(6000) { d.await() } ?: emptyList()
        return HuntPlanner.expandNames(sans, host, max)
    }
}
