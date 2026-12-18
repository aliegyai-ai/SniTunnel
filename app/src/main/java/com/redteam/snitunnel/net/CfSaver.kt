package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 2.99.11 (علي: «ابدا» 2026-12-18 08:48) — وضع «توفير» تلقائي على طرق Cloudflare — problems.md #63.
 *
 * السبب (#62): على داتا فودافون كل عنوان Cloudflare بيتقفل (مهلة TCP) بعد استهلاك معيّن في اليوم — الأرجح مواقع مجانية
 * بحد يومي، وfast.com خلّص حد speedtest في دقيقة. يعني طرق Cloudflare = احتياطي محدود السعة، ولازم يستحمل أطول وقت.
 *
 * - **يشتغل لوحده** لما وسيط Xray (نسخة الـ VPN) يتصل بعنوان Cloudflare على **بيانات الجوال**. مش على الواي فاي،
 *   ولا HTTP/3 (مابيعدّيش على الوسيط)، ولا Hysteria2/AmneziaWG (مباشرة للخادم). مفتاح في الإعدادات (مفعّل افتراضياً).
 * - **حد سرعة:** ↓ 1 · ↑ 0.5 ميغابت (أو حد علي لو أقل) — بيتدمج في [SpeedLimit.apply]. لما كل المسارات تخلص: ↓ 0.5.
 * - **«مسار» = الشبكة + عنوان Cloudflare (IP)** — مش الاسم بس: presidency وnagwa كانوا على نفس العنوان واتقفلوا مع
 *   بعض، والقفل نفسه مهلة TCP على العنوان. الاسم (اللي جه منه العنوان في الدفتر) للعرض بس.
 * - **العدّاد:** بايتات الوسيط (تنزيل + رفع) لكل عنوان، ويرجع صفر مع اليوم الجديد (تاريخ الموبايل).
 * - **الحصة بتتعلّم:** بتبدأ [DEFAULT_QUOTA]. لما عنوان استهلكنا عليه ≥ 1 ميجا يبقى مهلة ([CfIps.bad])، استهلاكه وقتها
 *   بيتسجّل «حد مُلاحَظ» — الحصة = 70% من أقل حد مُلاحَظ (آخر 5)، ومش أقل من [MIN_QUOTA].
 * - **التنقّل:** عند 80% من الحصة الوسيط بيدوّر على عنوان تاني من الدفتر (مش مستهلك النهارده ومش مستبعد)، ويتأكد إنه
 *   بيوصل للخادم **قبل** ما يسيب القديم، وبعدين يقفل اتصالات القديم (Xray بيعيد فتحها على الجديد — ثواني).
 *   القديم بيتعلّم «مستهلك» لحد آخر اليوم.
 * - **كلّه خلص:** إشعار مرة في اليوم لكل شبكة، والسرعة ↓ 0.5، والاتصال بيكمّل على آخر عنوان (مابيقفلش الـ VPN).
 */
object CfSaver {
    private const val TAG = "CfSaver"
    private const val PREF = "cf_saver"
    const val DEFAULT_QUOTA = 20L * 1024 * 1024
    const val MIN_QUOTA = 3L * 1024 * 1024
    private const val LEARN_MIN_BYTES = 1L * 1024 * 1024
    private const val ROTATE_AT = 0.8
    const val CAP_DOWN_KBPS = 1000
    const val CAP_UP_KBPS = 500
    const val CAP_LAST_DOWN_KBPS = 500

    @Volatile private var app: Context? = null

    // ── حالة يوم واحد لشبكة واحدة ──
    private class Day(var date: String = "", val bytes: ConcurrentHashMap<String, AtomicLong> = ConcurrentHashMap(),
                      val spent: MutableSet<String> = ConcurrentHashMap.newKeySet(), var notified: Boolean = false)
    private val days = ConcurrentHashMap<String, Day>()
    /** حدود مُلاحَظة لكل شبكة (بايت) — آخر 5، بتعدّي الأيام */
    private val deaths = ConcurrentHashMap<String, MutableList<Long>>()

    // ── الجلسة الحالية (وسيط Xray واحد في المرة) ──
    @Volatile var engaged = false; private set
    @Volatile private var net = ""
    @Volatile var currentIp = ""; private set
    @Volatile var exhausted = false; private set
    /** عناوين Cloudflare اللي الطريقة الحالية تقدر تستخدمها (من الدفتر) ← الاسم */
    private val names = ConcurrentHashMap<String, String>()
    @Volatile private var rotator: ((String) -> Boolean)? = null
    private val rotating = AtomicBoolean(false)
    @Volatile private var lastSave = 0L

    fun init(ctx: Context) {
        app = ctx.applicationContext
        runCatching {
            val o = JSONObject(sp(ctx).getString("j", "{}") ?: "{}")
            o.keys().forEach { n ->
                val j = o.getJSONObject(n)
                val d = Day(j.optString("date"))
                j.optJSONObject("bytes")?.let { b -> b.keys().forEach { ip -> d.bytes[ip] = AtomicLong(b.optLong(ip)) } }
                j.optJSONArray("spent")?.let { a -> for (i in 0 until a.length()) d.spent += a.optString(i) }
                d.notified = j.optBoolean("notified")
                days[n] = d
                j.optJSONArray("deaths")?.let { a -> deaths[n] = MutableList(a.length()) { a.optLong(it) } }
            }
        }
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = sp(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean("on", v).apply()
        AppLog.i(TAG, if (v) "وضع التوفير على طرق Cloudflare: مفعّل (من الاتصال التالي)" else "وضع التوفير على طرق Cloudflare: متوقف")
        if (!v && engaged) disengage(session)
    }

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun day(n: String): Day {
        val d = days.getOrPut(n) { Day() }
        val t = today()
        if (d.date != t) synchronized(d) {
            if (d.date != t) {
                if (d.date.isNotEmpty()) AppLog.i(TAG, "يوم جديد — عدّادات المسارات رجعت صفر")
                d.date = t; d.bytes.clear(); d.spent.clear(); d.notified = false
                if (n == net) exhausted = false
            }
        }
        return d
    }

    fun quota(n: String = net): Long {
        val ds = deaths[n]?.toList().orEmpty()
        if (ds.isEmpty()) return DEFAULT_QUOTA
        return maxOf(MIN_QUOTA, ((ds.minOrNull() ?: return DEFAULT_QUOTA) * 0.7).toLong())
    }

    fun used(ip: String): Long = if (net.isEmpty()) 0 else day(net).bytes[ip]?.get() ?: 0

    /** العناوين المستهلكة النهارده على الشبكة الحالية — فاضية لو الوضع متوقف أو مش على الداتا */
    fun spentNow(): Set<String> {
        val c = app ?: return emptySet()
        if (!enabled(c)) return emptySet()
        val n = runCatching { NetworkMemory.current(c).first }.getOrDefault("")
        if (!n.startsWith("cell")) return emptySet()
        return day(n).spent.toSet()
    }

    /**
     * الوسيط بيناديها بعد ما يختار أول عنوان. بترجع رقم الجلسة (0 = الوضع مااشتغلش) — الوسيط بيدّيه لـ [disengage]،
     * عشان وسيط قديم بيقفل مايوقّفش جلسة وسيط جديد. [rotate] = «انقل لعنوان غير ده» (true لو نجح).
     */
    fun engage(firstIp: String, candidates: Map<String, String>, rotate: (String) -> Boolean): Int {
        val ctx = app ?: return 0
        val n = runCatching { NetworkMemory.current(ctx).first }.getOrDefault("")
        if (!enabled(ctx) || !n.startsWith("cell") || !AddressPool.isCloudflare(firstIp)) {
            if (engaged) disengage(session)
            return 0
        }
        net = n; currentIp = firstIp; rotator = rotate
        names.clear(); names.putAll(candidates.filterKeys { AddressPool.isCloudflare(it) })
        val d = day(n)
        exhausted = available().isEmpty() && bytesOf(firstIp, d) >= quota() * ROTATE_AT
        engaged = true
        SpeedLimit.apply(ctx, n)
        AppLog.i(TAG, "وضع التوفير يعمل: ${label(firstIp)} — ${mb(bytesOf(firstIp, d))}/${mb(quota())} ميغابايت · " +
            "${available().size} مسار متاح غيره · الحد ↓ ${SpeedLimit.chip(capDownKbps())} · ↑ ${SpeedLimit.chip(CAP_UP_KBPS)} ميغابت/ث")
        return ++session
    }

    @Volatile private var session = 0

    fun disengage(token: Int) {
        val ctx = app
        if (!engaged || token != session) return
        engaged = false; rotator = null
        save(force = true)
        ctx?.let { SpeedLimit.apply(it) }
    }

    /** حد السرعة اللي الوضع بيفرضه دلوقتي (كيلوبت) — 0 = مفيش */
    fun capDownKbps() = if (!engaged) 0 else if (exhausted) CAP_LAST_DOWN_KBPS else CAP_DOWN_KBPS
    fun capUpKbps() = if (!engaged) 0 else CAP_UP_KBPS

    private fun bytesOf(ip: String, d: Day) = d.bytes[ip]?.get() ?: 0L

    /** مسارات تانية لسه فيها حصة (مش الحالي، مش مستهلكة، مش مستبعدة) */
    fun available(): List<String> {
        if (net.isEmpty()) return emptyList()
        val d = day(net); val q = quota()
        return names.keys.filter { it != currentIp && it !in d.spent && !CfIps.isDead(it) && bytesOf(it, d) < q * ROTATE_AT }
    }

    /** الوسيط بيناديها مع كل قراءة (الاتجاهين) */
    fun add(ip: String, n: Int) {
        if (!engaged || n <= 0) return
        val d = day(net)
        val total = d.bytes.getOrPut(ip) { AtomicLong() }.addAndGet(n.toLong())
        val now = System.currentTimeMillis()
        if (now - lastSave > 30_000) save(force = false)
        if (ip == currentIp && !exhausted && total >= quota() * ROTATE_AT && rotating.compareAndSet(false, true)) {
            Thread({ try { rotate(ip, total) } finally { rotating.set(false) } }, "cf-saver-rotate").apply { isDaemon = true }.start()
        }
    }

    private fun rotate(old: String, used: Long) {
        val d = day(net)
        val left = available()
        AppLog.i(TAG, "${label(old)} وصل ${mb(used)} من ${mb(quota())} ميغابايت — جارٍ الانتقال (${left.size} مسار متاح)")
        val r = rotator
        val moved = left.isNotEmpty() && r != null && runCatching { r(old) }.getOrDefault(false)
        if (moved) {
            d.spent += old
            save(force = true)
            return
        }
        // مفيش مسار تاني بيوصل — نكمّل على ده بسرعة أقل
        exhausted = true
        save(force = true)
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.w(TAG, "كل مسارات Cloudflare على هذه الشبكة استُهلكت اليوم — البقاء على ${label(old)} بسرعة ↓ ${SpeedLimit.chip(CAP_LAST_DOWN_KBPS)} ميغابت/ث")
        if (!d.notified) { d.notified = true; save(force = true); notifyExhausted() }
    }

    /** الوسيط بيبلّغ إنه اتنقل فعلاً */
    fun switchedTo(ip: String) {
        currentIp = ip
        exhausted = false
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "✅ مسار جديد: ${label(ip)} — ${mb(used(ip))}/${mb(quota())} ميغابايت")
    }

    /**
     * من [CfIps.bad]: مهلة TCP على عنوان. لو كنا استهلكنا عليه النهارده ≥ 1 ميجا، ده على الأرجح الحد اليومي ← نتعلّم منه.
     */
    fun onTimeout(ip: String) {
        val c = app ?: return
        val n = runCatching { NetworkMemory.current(c).first }.getOrDefault("")
        if (!n.startsWith("cell")) return
        val d = day(n)
        val b = bytesOf(ip, d)
        if (b < LEARN_MIN_BYTES) return
        val l = deaths.getOrPut(n) { mutableListOf() }
        synchronized(l) { l += b; while (l.size > 5) l.removeAt(0) }
        d.spent += ip
        AppLog.w(TAG, "${label(ip)} أُغلق بعد ${mb(b)} ميغابايت اليوم — الحصة الجديدة لكل مسار ${mb(quota(n))} ميغابايت")
        save(force = true)
    }

    private fun label(ip: String) = names[ip]?.takeIf { it != ip }?.let { "$it ($ip)" } ?: ip
    private fun shortName(ip: String) = names[ip]?.takeIf { it != ip }?.removePrefix("www.")?.substringBefore('.') ?: ip
    private fun mb(b: Long): String = if (b < 10L * 1024 * 1024) String.format(Locale.US, "%.1f", b / 1048576.0) else "${b / 1048576}"

    /** سطر للرئيسية وهو متصل: «توفير · speedtest · 12/20 ميغابايت · 4 مسارات متاحة» — فاضي لو الوضع مش شغّال */
    fun homeLine(): String {
        if (!engaged || currentIp.isEmpty()) return ""
        val left = available().size
        return "توفير · ${shortName(currentIp)} · ${mb(used(currentIp))}/${mb(quota())} ميغابايت · " +
            if (exhausted) "استُهلكت كل المسارات اليوم" else "$left ${if (left == 1) "مسار" else "مسارات"} متاحة"
    }

    /** للتقرير الشامل */
    fun summary(): String? {
        val c = app ?: return null
        val n = runCatching { NetworkMemory.current(c).first }.getOrDefault("")
        val d = days[n] ?: return if (enabled(c)) null else "متوقف من الإعدادات"
        val ds = deaths[n]?.toList().orEmpty()
        val lines = mutableListOf<String>()
        lines += (if (enabled(c)) "مفعّل" else "متوقف من الإعدادات") + (if (engaged) " · يعمل الآن على ${label(currentIp)}" else "") +
            " · الحصة لكل مسار ${mb(quota(n))} ميغابايت" +
            (if (ds.isEmpty()) " (افتراضية — لم يُلاحَظ حد بعد)" else " (حدود مُلاحَظة: ${ds.joinToString { mb(it) }})")
        if (d.date == today() && d.bytes.isNotEmpty())
            lines += "اليوم: " + d.bytes.entries.sortedByDescending { it.value.get() }.take(8)
                .joinToString(" · ") { (ip, b) -> "${label(ip)} ${mb(b.get())}" + if (ip in d.spent) " ✗" else "" }
        return lines.joinToString("\n")
    }

    private fun notifyExhausted() {
        val c = app ?: return
        runCatching {
            val nm = c.getSystemService(android.app.NotificationManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                nm.createNotificationChannel(android.app.NotificationChannel("cf_saver", "Cloudflare saver", android.app.NotificationManager.IMPORTANCE_LOW))
            val tap = android.app.PendingIntent.getActivity(c, 8, Intent(c, com.redteam.snitunnel.MainActivity::class.java),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val text = "استُهلكت حصة كل عناوين Cloudflare المتاحة على هذه الشبكة اليوم. الاتصال مستمر على آخر عنوان بسرعة " +
                "${SpeedLimit.chip(CAP_LAST_DOWN_KBPS)} ميغابت/ث حتى يُغلق. أضف عناوين جديدة من دفتر العناوين لزيادة الاحتياطي."
            val b = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.app.Notification.Builder(c, "cf_saver")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(c)
            nm.notify(4712, b.setContentTitle("وضع التوفير: انتهت مسارات Cloudflare").setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_warning).setContentIntent(tap).setAutoCancel(true).build())
        }
    }

    private fun save(force: Boolean) {
        val c = app ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 30_000) return
        lastSave = now
        runCatching {
            val o = JSONObject()
            (days.keys + deaths.keys).distinct().forEach { n ->
                val j = JSONObject()
                days[n]?.let { d ->
                    j.put("date", d.date)
                    j.put("bytes", JSONObject().apply { d.bytes.forEach { (ip, b) -> put(ip, b.get()) } })
                    j.put("spent", JSONArray(d.spent.toList()))
                    j.put("notified", d.notified)
                }
                deaths[n]?.let { l -> j.put("deaths", JSONArray(synchronized(l) { l.toList() })) }
                o.put(n, j)
            }
            sp(c).edit().putString("j", o.toString()).apply()
        }
    }
}
