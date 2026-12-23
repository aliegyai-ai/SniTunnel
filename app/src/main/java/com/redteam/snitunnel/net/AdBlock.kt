package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.99.18 — حاجب الإعلانات جوه النفق (problems.md #67، علي: «خلي شغال من الاول»).
 *
 * الطلب لنطاق إعلانات ([AdLists]) بيتقفل **جوه Xray** (قاعدة توجيه ← مخرج `ads-block` من نوع blackhole) قبل ما
 * يطلع على الشبكة: صفر بايت من الداتا ومن احتياطي Cloudflare، ومش معتمد على الـ DNS المختار. Xray بيقرا اسم الموقع من
 * أول الاتصال (sniffing، للتوجيه بس) فبيمسك حتى التطبيق اللي بيتصل بعنوان IP.
 *
 * شغّال مع: VLESS وTrojan وShadowsocks وHysteria2 بمحرّك Xray (نسخ الـ VPN بس). مش مع AmneziaWG وSSH وHysteria2 الأصلي.
 * العدّ من سطور سجل Xray («-> ads-block]») — والسطور دي مابتدخلش السجل (كتير).
 */
object AdBlock {
    private const val TAG = "AdBlock"
    private const val PREF = "ad_block"
    const val OUT_TAG = "ads-block"

    @Volatile private var app: Context? = null
    @Volatile private var day = ""
    private val total = AtomicInteger()
    private val byRule = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile private var lastSave = 0L

    fun init(ctx: Context) {
        app = ctx.applicationContext
        runCatching {
            val o = JSONObject(sp(ctx).getString("stats", "{}") ?: "{}")
            day = o.optString("day")
            total.set(o.optInt("total"))
            o.optJSONObject("by")?.let { b -> b.keys().forEach { k -> byRule[k] = AtomicInteger(b.optInt(k)) } }
        }
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** الافتراضي «الإعلانات» — من غير سياق (اختبارات الـ config) = إيقاف */
    fun mode(): AdLists.Mode = app?.let { AdLists.mode(sp(it).getString("mode", AdLists.Mode.ADS.key)) } ?: AdLists.Mode.OFF

    fun setMode(ctx: Context, m: AdLists.Mode) {
        sp(ctx).edit().putString("mode", m.key).apply()
        AppLog.i(TAG, "حاجب الإعلانات: ${m.ar} (من الاتصال التالي)")
    }

    /** النطاقات اللي تتحجب دلوقتي — فاضية = من غير قاعدة */
    fun domains(): List<String> = AdLists.domains(mode())

    /** قاعدة Xray (أول قاعدة في التوجيه) */
    fun rule(): JSONObject? {
        val d = domains(); if (d.isEmpty()) return null
        return JSONObject().put("type", "field").put("domain", org.json.JSONArray(d.map { "domain:$it" })).put("outboundTag", OUT_TAG)
    }

    /** مخرج الحجب: بيقفل الاتصال فوراً (التطبيق مايستناش مهلة) */
    fun outbound(): JSONObject = JSONObject().put("tag", OUT_TAG).put("protocol", "blackhole")

    /** Xray بيقرا اسم الموقع من أول الاتصال للتوجيه بس (routeOnly — الوجهة نفسها ماتتغيّرش) */
    fun sniffing(): JSONObject = JSONObject().put("enabled", true).put("destOverride", org.json.JSONArray(listOf("http", "tls"))).put("routeOnly", true)

    /** من قارئ سجل Xray: سطر حجب ← بيتعدّ وبيرجع true (مايدخلش السجل) */
    fun onLogLine(line: String): Boolean {
        if (!line.contains("-> $OUT_TAG]")) return false
        count(AdLists.domainFromLog(line))
        return true
    }

    /** طلب إعلان اتقفل (من سجل Xray، أو من «التنزيل المتوازي» اللي بيقفله قبل ما يوصل لـ Xray) */
    fun count(domain: String?) {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (day != today) synchronized(this) { if (day != today) { day = today; total.set(0); byRule.clear() } }
        total.incrementAndGet()
        domain?.let { byRule.getOrPut(AdLists.ruleFor(it)) { AtomicInteger() }.incrementAndGet() }
        val now = System.currentTimeMillis()
        if (now - lastSave > 60_000) save(now)
    }

    private fun save(now: Long) {
        val c = app ?: return
        lastSave = now
        runCatching {
            val b = JSONObject(); byRule.forEach { (k, v) -> b.put(k, v.get()) }
            sp(c).edit().putString("stats", JSONObject().put("day", day).put("total", total.get()).put("by", b).toString()).apply()
        }
    }

    private fun todayCount(): Int = if (day == SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) total.get() else 0

    /** للرئيسية: «حُجب 340 طلب إعلان اليوم» — فاضي لو مفيش */
    fun homeLine(): String {
        if (mode() == AdLists.Mode.OFF) return ""
        val n = todayCount(); if (n == 0) return ""
        return "حُجب $n طلب إعلان اليوم"
    }

    /** للتقرير الشامل */
    fun summary(): String {
        val m = mode()
        if (m == AdLists.Mode.OFF) return "متوقف من الإعدادات"
        val n = todayCount()
        val top = byRule.entries.sortedByDescending { it.value.get() }.take(6).joinToString(" · ") { "${it.key} ${it.value.get()}" }
        return "${m.ar} (${domains().size} نطاق) · حُجب اليوم: $n طلب" + if (top.isNotBlank() && n > 0) "\nالأكثر: $top" else ""
    }
}
