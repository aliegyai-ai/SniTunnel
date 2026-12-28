package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONObject

/**
 * 2.99.92 — أسماء احتياطية لـ Hysteria2 لكل شبكة (طلب علي، problems.md #172).
 * Hysteria2 بيكلّم عنوان الخادم مباشرة، واللي بيتغيّر هو الاسم (SNI) اللي بيظهر للشبكة. لما الطريقة مثبّتة والاسم الحالي يقف،
 * الاتصال بيجرّب آخر اسمين اشتغلوا على نفس الشبكة — نفس الخادم ونفس المنفذ، فالطريقة المثبّتة مابتتغيّرش.
 * الاسم اللي يفشل [FAILS] مرات ورا بعض على شبكة بيتشال منها [OFF_MS] (يوم)، وبعدها يرجع يتجرّب.
 * الأسماء: اللي نجحت قبل كده على الشبكة دي بس (من هنا، ومن «المجرَّبة»، ومن طرق Hysteria2 التانية لنفس الخادم) — مفيش أسماء جديدة مااتجرّبتش.
 */
object HyNames {
    private const val PREF = "hy_names"
    const val FAILS = 3
    const val OFF_MS = 24 * 3600_000L
    const val BACKUPS = 2

    data class St(val ok: Int = 0, val fail: Int = 0, val streak: Int = 0, val lastOk: Long = 0, val failAt: Long = 0, val ms: Long = 0) {
        fun off(now: Long) = streak >= FAILS && now - failAt < OFF_MS
    }

    /**
     * منطق صافي (HyNamesTest): ترتيب المحاولة. [own] = اسم الطريقة المثبّتة، بيتجرّب الأول إلا لو مقفول على الشبكة دي.
     * بعده الأسماء اللي نجحت هنا (الأحدث الأول)، من غير المقفولة. [seen] = اسم ← آخر نجاح له على الشبكة دي من مصادر تانية
     * (طرق الخادم و«المجرَّبة»)، و0 = مانجحش هنا ومايدخلش.
     */
    fun order(own: String, seen: Map<String, Long>, stats: Map<String, St>, now: Long): List<String> {
        val me = own.trim().lowercase()
        val ev = seen.entries.associate { it.key.trim().lowercase() to it.value }
        fun last(n: String) = maxOf(stats[n]?.lastOk ?: 0, ev[n] ?: 0)
        val good = (ev.keys + stats.keys).filter { it.isNotBlank() && it != me }.distinct()
            .filter { n -> last(n) > 0 && stats[n]?.off(now) != true }
            .sortedWith(compareByDescending<String> { last(it) }.thenBy { stats[it]?.ms ?: Long.MAX_VALUE })
        val first = if (me.isBlank() || stats[me]?.off(now) == true) emptyList() else listOf(me)
        return first + good + (if (first.isEmpty() && me.isNotBlank()) listOf(me) else emptyList())   // مقفول؟ آخر حاجة، مش ممنوع
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun key(p: ServerProfile) = "${p.hyServer.trim().lowercase()}|${p.hyPort}"

    private fun load(ctx: Context, net: String, k: String): JSONObject =
        runCatching { JSONObject(sp(ctx).getString("$net#$k", "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun stats(ctx: Context, net: String, p: ServerProfile): Map<String, St> {
        val o = load(ctx, net, key(p))
        return o.keys().asSequence().associateWith { n ->
            o.optJSONObject(n)?.let { St(it.optInt("ok"), it.optInt("f"), it.optInt("s"), it.optLong("a"), it.optLong("fa"), it.optLong("ms")) } ?: St()
        }
    }

    /** أسماء نجحت على الشبكة دي من مصادر تانية: طرق Hysteria2 لنفس الخادم والمنفذ، و«المجرَّبة» → آخر نجاح */
    private fun seen(ctx: Context, net: String, p: ServerProfile): Map<String, Long> {
        val k = key(p); val out = HashMap<String, Long>()
        fun put(n: String, at: Long) { val m = n.trim().lowercase(); if (m.isNotBlank() && at > 0) out[m] = maxOf(out[m] ?: 0, at) }
        ProfileStore.get(ctx).profiles.value.filter { it.protocol.isHysteria && key(it) == k }
            .forEach { put(it.hySni, com.redteam.snitunnel.NetworkMemory.stat(ctx, it.id, net).lastOkAt) }
        TriedMethods.load(ctx).filter { it.netKey == net && it.profile.protocol.isHysteria && key(it.profile) == k && it.count > 0 }
            .forEach { put(it.profile.hySni, maxOf(it.lastAt, it.liveAt)) }
        return out
    }

    /** نسخ الطريقة [p] بالأسماء بالترتيب (هي الأولى عادةً)، لحد 1 + [BACKUPS]، من غير [tried] */
    fun tries(ctx: Context, net: String, p: ServerProfile, tried: Set<String>, now: Long = System.currentTimeMillis()): List<ServerProfile> {
        if (!p.protocol.isHysteria || net == "none") return listOf(p)
        val all = order(p.hySni, seen(ctx, net, p), stats(ctx, net, p), now)
        val left = all.filter { it !in tried }.ifEmpty { all }
        return left.take(1 + BACKUPS).map { n -> if (n == p.hySni.trim().lowercase()) p else p.copy(hySni = n) }
    }

    @Synchronized
    fun ok(ctx: Context, net: String, p: ServerProfile, ms: Long) = edit(ctx, net, p) { s ->
        s.copy(ok = s.ok + 1, streak = 0, lastOk = System.currentTimeMillis(), ms = if (s.ms <= 0) ms else (s.ms * 2 + ms) / 3)
    }

    @Synchronized
    fun fail(ctx: Context, net: String, p: ServerProfile) = edit(ctx, net, p) { s ->
        s.copy(fail = s.fail + 1, streak = s.streak + 1, failAt = System.currentTimeMillis())
    }

    private fun edit(ctx: Context, net: String, p: ServerProfile, f: (St) -> St) {
        val n = p.hySni.trim().lowercase()
        if (net == "none" || n.isBlank() || !p.protocol.isHysteria) return
        val k = key(p); val o = load(ctx, net, k)
        val s = f(stats(ctx, net, p)[n] ?: St())
        o.put(n, JSONObject().put("ok", s.ok).put("f", s.fail).put("s", s.streak).put("a", s.lastOk).put("fa", s.failAt).put("ms", s.ms))
        // 20 اسم بالكتير لكل خادم وشبكة: الأحدث نجاحاً أو فشلاً
        if (o.length() > 20) o.keys().asSequence().toList().sortedBy { o.optJSONObject(it)?.let { j -> maxOf(j.optLong("a"), j.optLong("fa")) } ?: 0 }
            .take(o.length() - 20).forEach { o.remove(it) }
        sp(ctx).edit().putString("$net#$k", o.toString()).apply()
    }

    /** سطور التقرير والشاشة: كل اسم وحالته على الشبكة دي */
    fun rows(ctx: Context, net: String, p: ServerProfile, now: Long = System.currentTimeMillis()): List<Pair<String, String>> =
        stats(ctx, net, p).entries.sortedByDescending { it.value.lastOk }.map { (n, s) ->
            n to when {
                s.off(now) -> "متوقف يوماً (فشل ${s.streak} مرات متتالية)"
                s.ok > 0 -> "يعمل · نجح ${s.ok}" + if (s.ms > 0) " · ${s.ms} ms" else ""
                else -> "لم ينجح بعد · فشل ${s.fail}"
            }
        }
}
