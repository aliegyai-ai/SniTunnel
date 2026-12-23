package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONObject

/**
 * 2.99.22 (problems.md #72): اسم SNI تلقائي لـ Reality من [YtNames.ALL] (يوتيوب، ومن 2.99.23 جوجل ومواقع تانية — #74).
 *
 * - خادم Reality بيبقى «تلقائي» لو الـ SNI المحفوظ فيه من أسماء يوتيوب (أي اسم تاني = يدوي وثابت).
 * - لكل شبكة: نجاح/فشل/أسرع وقت لكل اسم. الترتيب (من 2.99.40): بنسبة النجاح المنعّمة، وفي الآخر اللي فشل مرتين ورا بعض
 *   في آخر 30 دقيقة — [RouteMath.sniOrder].
 * - الاتصال والإعادة بيجرّبوا الأسماء بالترتيب ده؛ ونتيجة أداة المختبر بتتسجّل هنا كمان.
 */
object RealitySni {
    private const val TAG = "RealitySni"
    private const val PREF = "reality_sni"

    data class St(val ok: Int = 0, val fail: Int = 0, val streak: Int = 0, val ms: Long = 0, val at: Long = 0, val failAt: Long = 0)

    fun isReality(p: ServerProfile) = p.protocol.isXray && p.vSecurity == "reality"
    fun isAuto(p: ServerProfile) = isReality(p) && p.vSni.trim().lowercase() in YtNames.ALL && !isFree(p)

    /**
     * 2.99.51 (problems.md #101): «اسم حر» — Reality باسم مش من يوتيوب وأول رسالة متقسّمة. ده طريق لوحده: بيفضل شغّال لو أسماء
     * يوتيوب اتقفلت، وبيقع لو الشبكة بقت تجمّع الأجزاء. واسمه ثابت (التلقائي كان هيرجّعه لاسم يوتيوب).
     */
    fun isFree(p: ServerProfile) = isReality(p) && p.vFragment && p.vSni.trim().lowercase().let { it.isNotEmpty() && it !in YtNames.YOUTUBE }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun load(ctx: Context, net: String): JSONObject =
        runCatching { JSONObject(sp(ctx).getString("n_$net", "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun parse(o: JSONObject?) = if (o == null) St() else
        St(o.optInt("ok"), o.optInt("f"), o.optInt("s"), o.optLong("ms"), o.optLong("a"), o.optLong("fa"))

    @Synchronized
    fun stats(ctx: Context, net: String): Map<String, St> {
        val o = load(ctx, net)
        return YtNames.ALL.associateWith { parse(o.optJSONObject(it)) }
    }

    private fun blocked(s: St, now: Long) = RouteMath.sniBlocked(s.math(), now)

    private fun St.math() = RouteMath.NameSt(ok, fail, streak, ms, failAt)

    /**
     * الأسماء بالترتيب اللي هتتجرّب بيه على الشبكة دي.
     * 2.99.40 (problems.md #90): بنسبة النجاح ([RouteMath.sniOrder]) — قبل كده «آخر محاولة نجحت» كانت بتسبق كل حاجة،
     * فاسم نجح 4 وفشل 18 كان بيتجرّب قبل اسم نجح 12 وفشل 3 لمجرد إن الأخير فشل آخر مرة.
     */
    fun order(ctx: Context, net: String, now: Long = System.currentTimeMillis()): List<String> =
        RouteMath.sniOrder(YtNames.ALL, stats(ctx, net).mapValues { it.value.math() }, now)

    /** نفس الخادم بأول اسم في الترتيب — لو مش تلقائي بيرجع زي ما هو */
    fun pick(ctx: Context, p: ServerProfile, net: String): ServerProfile =
        if (!isAuto(p)) p else p.copy(vSni = order(ctx, net).first())

    /** الاسم اللي بعد [cur] في الترتيب (من غير اللي اتجرّبوا) — null لو خلصوا */
    fun next(ctx: Context, net: String, tried: Set<String>): String? = order(ctx, net).firstOrNull { it !in tried }

    @Synchronized
    fun ok(ctx: Context, net: String, name: String, ms: Long) = edit(ctx, net, name) { s ->
        s.copy(ok = s.ok + 1, streak = 0, ms = if (s.ms <= 0) ms else (s.ms * 2 + ms) / 3, at = System.currentTimeMillis())
    }

    @Synchronized
    fun fail(ctx: Context, net: String, name: String) = edit(ctx, net, name) { s ->
        s.copy(fail = s.fail + 1, streak = s.streak + 1, failAt = System.currentTimeMillis())
    }

    private fun edit(ctx: Context, net: String, name: String, f: (St) -> St) {
        val n = name.trim().lowercase()
        if (net == "none" || n !in YtNames.ALL) return
        val o = load(ctx, net)
        val s = f(parse(o.optJSONObject(n)))
        o.put(n, JSONObject().put("ok", s.ok).put("f", s.fail).put("s", s.streak).put("ms", s.ms).put("a", s.at).put("fa", s.failAt))
        sp(ctx).edit().putString("n_$net", o.toString()).apply()
        if (s.streak == 2) AppLog.w(TAG, "$n فشل مرتين متتاليتين على هذه الشبكة — يُؤخَّر إلى آخر الترتيب 30 دقيقة")
    }

    /**
     * مرة واحدة بعد تحديث 2.99.22 (قرار علي: Reality الوضع الأساسي): أول خادم Reality بيبقى الخادم المختار،
     * ولو الـ SNI بتاعه مش من أسماء يوتيوب (زي web.vodafone.com.eg اللي اتشال من الخادم 2026-12-20) بيتحوّل لأول اسم يوتيوب.
     */
    fun makePrimaryOnce(ctx: Context) {
        val app = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (app.getBoolean("reality_primary_2_99_22", false)) return
        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
        val r = store.profiles.value.firstOrNull { isReality(it) } ?: return   // مفيش Reality لسه — نجرّب تاني مع التشغيل الجاي
        val fixed = if (isAuto(r)) r else r.copy(vSni = YtNames.ALL.first())
        if (fixed !== r) store.upsert(fixed)
        store.suggestActive(r.id)
        app.edit().putBoolean("reality_primary_2_99_22", true).apply()
        AppLog.i(TAG, "Reality أصبح الخادم المختار (${r.name})" + if (fixed !== r) " — وتحوّل الاسم من ${r.vSni} إلى ${fixed.vSni}" else "")
    }

    /** سطور التقرير الشامل */
    fun reportLines(ctx: Context, net: String): List<String> {
        val st = stats(ctx, net)
        if (st.values.none { it.ok + it.fail > 0 }) return emptyList()
        val now = System.currentTimeMillis()
        return order(ctx, net, now).map { n ->
            val s = st.getValue(n)
            "• $n → " + if (s.ok + s.fail == 0) "لم يُجرَّب" else
                "نجح ${s.ok} · فشل ${s.fail}" + (if (s.ms > 0) " · \u200E${s.ms}ms" else "") + if (blocked(s, now)) " · مؤخَّر" else ""
        }
    }
}
