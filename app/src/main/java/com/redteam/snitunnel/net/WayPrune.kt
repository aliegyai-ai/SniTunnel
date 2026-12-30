package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.99.91 — تنضيف «طرقي» لوحده (طلب علي، problems.md #171): القايمة كانت فيها حوالي 50 طريقة، وكتير منها مانجحش ولا مرة.
 * المحفوظات (ProfileStore) مالهاش حد، فكل طريقة مستكشف المسارات أو «المجرَّبة» جهّزوها كانت بتفضل على طول.
 *
 * بيتشال لوحده:
 *  - طريقة التطبيق نفسه عملها («مجرَّبة · » أو «⚡ Hunter») ومانجحتش ولا مرة على أي شبكة، وفشلت [FAILS] مرات أو عدّى عليها [NEW_DAYS] أيام.
 *  - طريقة التطبيق عملها نجحت قبل كده وآخر نجاح ليها من [OLD_DAYS] يوم أو أكتر. وزيها في «المجرَّبة» (TriedMethods).
 *  - طرق نوعها مابقاش في التطبيق (DNSTT وTor اتشالوا في #170)، من أي مصدر.
 * مابيتشالش أبداً: طرق «خادمي» (بترجع مع جلب الطرق من الخادم)، واللي علي ضافها بنفسه، والنشطة، والمثبّتة.
 * بيشتغل مرة في اليوم بالكتير ([maybe]) وبعد كل بحث ([afterSearch])، وآخر تنضيف بيترجع بـ [restore] لمدة [UNDO_DAYS] أيام.
 */
object WayPrune {
    private const val PREF = "way_prune"
    private const val TAG = "WayPrune"
    const val FAILS = 3
    const val NEW_DAYS = 7
    const val OLD_DAYS = 30
    const val UNDO_DAYS = 7
    private const val DAY = 86_400_000L

    enum class Why { UNSUPPORTED, NEVER, STALE }

    /** طريقة واحدة زي ما التنضيف شايفها. [ok]/[fail] = مجموع كل الشبكات، [seenAt] = أول مرة التنضيف شافها */
    data class Cand(
        val id: String, val made: Boolean, val keep: Boolean, val supported: Boolean,
        val ok: Int, val fail: Int, val lastOkAt: Long, val seenAt: Long
    )

    /** منطق صافي (بيتجرّب في WayPruneTest): مين يتشال وليه */
    fun pick(all: List<Cand>, now: Long): Map<String, Why> = all.mapNotNull { c ->
        when {
            c.keep -> null
            !c.supported -> Why.UNSUPPORTED
            !c.made -> null
            c.ok == 0 && (c.fail >= FAILS || now - c.seenAt >= NEW_DAYS * DAY) -> Why.NEVER
            c.ok > 0 && now - c.lastOkAt >= OLD_DAYS * DAY -> Why.STALE
            else -> null
        }?.let { c.id to it }
    }.toMap()

    /** «المجرَّبة»: آخر مرة اشتغلت (اتصال أو تأكيد) من [OLD_DAYS] يوم أو أكتر */
    fun staleTried(list: List<TriedMethods.Entry>, now: Long): List<String> =
        list.filter { now - maxOf(it.lastAt, it.liveAt, it.partialAt) >= OLD_DAYS * DAY }.map { it.sig }

    /** آخر تنضيف: إمتى، وكام طريقة، وهل لسه ينفع يترجع */
    data class Last(val at: Long = 0, val count: Int = 0, val undo: Boolean = false)
    private val _last = MutableStateFlow(Last())
    val last: StateFlow<Last> = _last

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isMade(p: ServerProfile) = p.name.startsWith(TriedMethods.PREFIX) || p.name.startsWith(ConnectionHunter.HUNTER_PREFIX)

    /** مرة في اليوم بالكتير */
    fun maybe(ctx: Context, now: Long = System.currentTimeMillis()) {
        if (now - sp(ctx).getLong("ran", 0) < DAY) { refresh(ctx, now); return }
        run(ctx, now)
    }

    /** بعد بحث مستكشف المسارات: الطرق اللي فشلت في البحث ده بتتحسب على طول */
    fun afterSearch(ctx: Context) { runCatching { run(ctx) }.onFailure { AppLog.w(TAG, "التنضيف بعد البحث", it) } }

    @Synchronized
    fun run(ctx: Context, now: Long = System.currentTimeMillis()): Int {
        val app = ctx.applicationContext; val store = ProfileStore.get(app); val s = sp(app)
        val seen = runCatching { JSONObject(s.getString("seen", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val profiles = store.profiles.value
        val keep = setOfNotNull(store.activeId.value, store.pinnedId.value) + com.redteam.snitunnel.AppSettings(ctx).let { setOf(it.dualOne, it.dualTwo) } // 2.99.95: وطريقين «جلستان معاً»
        val cands = profiles.map { p ->
            if (!seen.has(p.id)) seen.put(p.id, now)
            val t = NetworkMemory.totals(app, p.id)
            Cand(p.id, isMade(p), p.id in keep, p.protocol.implemented, t.ok, t.fail, t.lastOkAt, seen.optLong(p.id, now))
        }
        val gone = pick(cands, now)
        val tried = TriedMethods.load(app); val oldSigs = staleTried(tried, now).toSet()
        // اللي اتشال مايفضلش في «أول مرة اتشاف» (ولو رجع بالاسترجاع بيبدأ عدّه من جديد)
        profiles.map { it.id }.toSet().let { ids -> seen.keys().asSequence().toList().filter { it !in ids || it in gone }.forEach { seen.remove(it) } }
        s.edit().putString("seen", seen.toString()).putLong("ran", now).apply()
        if (gone.isEmpty() && oldSigs.isEmpty()) { refresh(app, now); return 0 }
        val undo = JSONObject().put("at", now)
            .put("p", JSONArray().also { a -> profiles.filter { it.id in gone }.forEach { a.put(it.toJson()) } })
            .put("t", JSONArray().also { a -> tried.filter { it.sig in oldSigs }.forEach { a.put(it.toJson()) } })
        s.edit().putString("undo", undo.toString()).apply()
        gone.keys.forEach { store.delete(it) }
        oldSigs.forEach { TriedMethods.remove(app, it) }
        val n = gone.size + oldSigs.size
        AppLog.i(TAG, "حُذفت $n طريقة: " + Why.entries.joinToString(" · ") { w -> "${w.name} ${gone.values.count { it == w }}" } + " · مجرَّبة قديمة ${oldSigs.size}")
        refresh(app, now)
        return n
    }

    /** يرجّع آخر تنضيف زي ما كان. بيرجّع كام طريقة رجعت */
    @Synchronized
    fun restore(ctx: Context, now: Long = System.currentTimeMillis()): Int {
        val app = ctx.applicationContext; val s = sp(app)
        val u = s.getString("undo", null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return 0
        if (now - u.optLong("at") >= UNDO_DAYS * DAY) { s.edit().remove("undo").apply(); refresh(app, now); return 0 }
        val store = ProfileStore.get(app)
        val p = u.optJSONArray("p") ?: JSONArray(); val t = u.optJSONArray("t") ?: JSONArray()
        (0 until p.length()).forEach { i -> runCatching { store.upsert(ServerProfile.fromJson(p.getJSONObject(i))) } }
        TriedMethods.restore(app, (0 until t.length()).mapNotNull { i -> runCatching { TriedMethods.Entry.fromJson(t.getJSONObject(i)) }.getOrNull() })
        s.edit().remove("undo").apply()
        AppLog.i(TAG, "استُرجع آخر تنضيف: ${p.length() + t.length()} طريقة")
        refresh(app, now)
        return p.length() + t.length()
    }

    private fun refresh(ctx: Context, now: Long) {
        val u = sp(ctx).getString("undo", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val n = u?.let { (it.optJSONArray("p")?.length() ?: 0) + (it.optJSONArray("t")?.length() ?: 0) } ?: 0
        _last.value = Last(u?.optLong("at") ?: 0, n, u != null && n > 0 && now - u.optLong("at") < UNDO_DAYS * DAY)
    }

    /** سطر في «التقرير الشامل» */
    fun report(ctx: Context): String {
        refresh(ctx, System.currentTimeMillis())
        val l = _last.value; val ran = sp(ctx).getLong("ran", 0)
        return "تنضيف الطرق: " + (if (ran == 0L) "لم يعمل بعد" else "آخر فحص قبل ${ComboLife.fmt(maxOf(System.currentTimeMillis() - ran, 60_000L))}") +
            (if (l.count == 0) "" else if (l.undo) " · آخر حذف ${l.count} طريقة (يمكن استرجاعها)" else " · آخر حذف ${l.count} طريقة")
    }
}
