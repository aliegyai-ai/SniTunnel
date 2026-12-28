package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 2.99.10 (علي: «نعم» 2026-12-18 07:57) — ذاكرة عناوين Cloudflare لكل شبكة.
 * «تشخيص Cloudflare» (07:35، فودافون) أثبت إن المشكلة مش الاسم ولا القناة: فيه عناوين Cloudflare بعينها فودافون
 * مابيوصّلهاش خالص (TCP مهلة 3/3 — منها عنوان payfort)، والعناوين التانية كل المراحل فيها نصف ثانية.
 * هنا: كل عنوان Cloudflare (IP) اتجرّب على الشبكة دي — وصل (ok) ولا مهلة (bad):
 *  - مهلة ← «ميت» 3 ساعات، وكل مهلة متتالية بتضاعف المدة لحد 24 ساعة؛ أي نجاح بيرجّعه فوراً.
 *  - الاتصال بيبدأ بآخر عنوان نجح (لوحده، بسرعة) قبل ما يجرّب الكل، والميت بيتشال من التجربة (إلا لو مفيش غيره).
 * بيتسجّل من: AddressPool (فحص العناوين وقت الاتصال)، وسيط Xray، و«تشخيص Cloudflare». عناوين Cloudflare بس —
 * عنوان الخادم المباشر مالوش دعوة.
 */
object CfIps {
    private const val TAG = "CfIps"
    private const val PREF = "cf_ips"
    private const val BASE_DEAD_MS = 3 * 3600_000L
    private const val MAX_DEAD_MS = 24 * 3600_000L
    private const val GOOD_FOR_MS = 12 * 3600_000L

    class St(var ok: Int = 0, var fail: Int = 0, var streak: Int = 0, var lastOk: Long = 0, var deadUntil: Long = 0, var ms: Long = 0)

    @Volatile private var app: Context? = null
    private val nets = ConcurrentHashMap<String, ConcurrentHashMap<String, St>>()
    @Volatile private var cachedNet = ""; @Volatile private var cachedAt = 0L

    fun init(ctx: Context) {
        app = ctx.applicationContext
        runCatching {
            val o = JSONObject(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("j", "{}") ?: "{}")
            o.keys().forEach { n ->
                val m = ConcurrentHashMap<String, St>()
                val ips = o.getJSONObject(n)
                ips.keys().forEach { ip ->
                    val a = ips.getJSONArray(ip)
                    m[ip] = St(a.optInt(0), a.optInt(1), a.optInt(2), a.optLong(3), a.optLong(4), a.optLong(5))
                }
                nets[n] = m
            }
        }
    }

    private fun net(): String {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 20_000 && cachedNet.isNotEmpty()) return cachedNet
        val c = app ?: return ""
        cachedNet = runCatching { NetworkMemory.current(c).first }.getOrDefault("")
        cachedAt = now
        return cachedNet
    }

    private fun map(): ConcurrentHashMap<String, St>? = net().takeIf { it.isNotEmpty() }?.let { nets.getOrPut(it) { ConcurrentHashMap() } }

    private fun cf(ip: String) = AddressPool.v4(ip) != null && AddressPool.isCloudflare(ip)

    fun ok(ip: String, ms: Long = 0) {
        if (!cf(ip)) return
        val m = map() ?: return
        val s = m.getOrPut(ip) { St() }
        val now = System.currentTimeMillis()
        val wasDead = s.deadUntil > now
        // الوسيط بينادي دي مع كل اتصال — الحفظ على القرص مرة في الدقيقة بالكتير للعنوان الواحد
        val dirty = wasDead || s.streak > 0 || now - s.lastOk > 60_000
        s.ok++; s.streak = 0; s.lastOk = now; s.deadUntil = 0; if (ms > 0) s.ms = ms
        if (wasDead) AppLog.i(TAG, "عنوان Cloudflare $ip عاد يعمل على هذه الشبكة")
        if (dirty) save()
    }

    /** مهلة في الوصول (TCP) — مش أي خطأ: الرفض أو القطع مش دليل إن العنوان محجوب */
    fun bad(ip: String) {
        if (!cf(ip)) return
        val m = map() ?: return
        val s = m.getOrPut(ip) { St() }
        val now = System.currentTimeMillis()
        if (s.deadUntil > now) return
        CfSaver.onTimeout(ip)   // 2.99.11: لو استهلكنا عليه النهارده، ده على الأرجح الحد اليومي (problems.md #63)
        s.fail++; s.streak++
        val dur = (BASE_DEAD_MS shl (s.streak - 1).coerceIn(0, 3)).coerceAtMost(MAX_DEAD_MS)
        s.deadUntil = now + dur
        AppLog.w(TAG, "عنوان Cloudflare $ip لا يُوصَل إليه على هذه الشبكة — مستبعد ${dur / 3600_000} ساعة")
        save()
    }

    /** 2.99.92 (#172): حالة العناوين على الشبكة الحالية — لترتيب مراحل [AddressPool.staged] ولشاشة العناوين الاحتياطية */
    fun info(ips: Collection<String>): Map<String, BackupPlan.Info> {
        val m = map() ?: return emptyMap()
        return ips.mapNotNull { ip -> m[ip]?.let { ip to BackupPlan.Info(it.lastOk, it.deadUntil, it.ms, it.streak) } }.toMap()
    }

    fun isDead(ip: String): Boolean = map()?.get(ip)?.let { it.deadUntil > System.currentTimeMillis() } ?: false

    /** آخر عناوين نجحت على الشبكة دي (الأحدث الأول) — من الأهداف المعروضة بس */
    fun recentGood(candidates: Collection<String>): List<String> {
        val m = map() ?: return emptyList()
        val now = System.currentTimeMillis()
        val spent = CfSaver.spentNow()
        return candidates.filter { ip -> ip !in spent && m[ip]?.let { it.deadUntil <= now && now - it.lastOk < GOOD_FOR_MS } == true }
            .sortedByDescending { m[it]?.lastOk ?: 0 }
    }

    /** 2.99.38: عناوين Cloudflare اللي نجحت على الشبكة دي ومش مستبعدة دلوقتي (الأحدث الأول) — لمحدِّد جهاز الحجب */
    fun goodNow(n: Int = 5): List<String> {
        val m = map() ?: return emptyList()
        val now = System.currentTimeMillis()
        return m.entries.filter { (_, st) -> st.deadUntil <= now && now - st.lastOk < GOOD_FOR_MS }
            .sortedByDescending { it.value.lastOk }.map { it.key }.take(n)
    }

    /** الأهداف من غير الميتة — ولو كلها ميتة بترجع كلها (يمكن الشبكة اتغيّرت) */
    fun <T> alive(targets: List<T>, ipOf: (T) -> String): List<T> {
        val keep = targets.filterNot { isDead(ipOf(it)) }
        val dropped = targets.size - keep.size
        if (dropped > 0 && keep.isNotEmpty()) AppLog.i(TAG, "تخطّي $dropped عنوان Cloudflare مستبعد على هذه الشبكة")
        // 2.99.11: المستهلك النهارده في وضع التوفير بيتأخّر — ولو مفيش غيره بيتجرّب (problems.md #63)
        val spent = CfSaver.spentNow()
        if (spent.isNotEmpty()) {
            val fresh = keep.filterNot { ipOf(it) in spent }
            if (fresh.isNotEmpty()) {
                if (fresh.size < keep.size) AppLog.i(TAG, "تخطّي ${keep.size - fresh.size} عنوان استُهلكت حصته اليوم (وضع التوفير)")
                return fresh
            }
        }
        return keep.ifEmpty { targets }
    }

    fun summary(): String? {
        val m = map() ?: return null
        if (m.isEmpty()) return null
        val now = System.currentTimeMillis()
        val dead = m.filterValues { it.deadUntil > now }.keys
        val good = m.filterValues { it.deadUntil <= now && now - it.lastOk < GOOD_FOR_MS }.entries.sortedByDescending { it.value.lastOk }
        return "يعمل حديثاً: ${good.size}" + (if (good.isNotEmpty()) " (" + good.take(4).joinToString { it.key } + ")" else "") +
            " · مستبعد: ${dead.size}" + (if (dead.isNotEmpty()) " (" + dead.take(6).joinToString() + ")" else "")
    }

    private fun save() {
        val c = app ?: return
        runCatching {
            val o = JSONObject()
            val cutoff = System.currentTimeMillis() - 7 * 24 * 3600_000L
            nets.forEach { (n, m) ->
                val j = JSONObject()
                m.entries.filter { it.value.lastOk > cutoff || it.value.deadUntil > cutoff }.sortedByDescending { maxOf(it.value.lastOk, it.value.deadUntil) }
                    .take(200).forEach { (ip, s) ->
                        j.put(ip, org.json.JSONArray(listOf(s.ok, s.fail, s.streak, s.lastOk, s.deadUntil, s.ms)))
                    }
                o.put(n, j)
            }
            c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("j", o.toString()).apply()
        }
    }
}
