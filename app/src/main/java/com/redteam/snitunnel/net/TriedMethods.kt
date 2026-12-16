package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.74 «الطرق المجرَّبة»: كل طريقة اتصل بها التطبيق وثبت الاتصال عليها دقيقتين أو أكثر.
 * بتتحفظ نسخة كاملة من الطريقة (حتى لو اتمسحت من الخوادم أو الصيّاد غيّرها)، ومعاها الشبكة وآخر نجاح وعدد المرات.
 * الصيّاد مابيقراش من هنا (قرار علي 2026-12-16): الجزء ده للاتصال المباشر بطريقة نجحت قبل كده.
 */
object TriedMethods {
    private const val PREF = "tried_methods"
    private const val MAX = 40
    /** اسم الطريقة لما تتضاف للخوادم من هنا */
    const val PREFIX = "مجرَّبة · "
    /** مدة الثبات المطلوبة قبل التسجيل */
    const val STABLE_MS = 120_000L

    data class Entry(
        val sig: String,
        val label: String,
        val profile: ServerProfile,
        val netKey: String,
        val netLabel: String,
        val firstAt: Long,
        val lastAt: Long,
        val count: Int,
        /** 2.75: آخر مرة اتأكد إنها شغّالة (فحص الصيّاد السريع أو اتصال ثبت دقيقتين) */
        val liveAt: Long = 0,
        /** 2.75: آخر مرة الفحص السريع فشل عليها على الشبكة دي */
        val deadAt: Long = 0,
        /** 2.75: الصيّاد لقاها جديدة (مالهاش سجل قبل كده) */
        val isNew: Boolean = false
    ) {
        /** شغّالة دلوقتي: اتأكدت خلال آخر [LIVE_MS] وماوقفتش بعدها */
        fun live(now: Long = System.currentTimeMillis()) = liveAt > 0 && liveAt >= deadAt && now - liveAt < LIVE_MS
        val stopped get() = deadAt > liveAt

        fun toJson(): JSONObject = JSONObject().put("sig", sig).put("label", label).put("p", profile.toJson())
            .put("net", netKey).put("netLabel", netLabel).put("first", firstAt).put("last", lastAt).put("n", count)
            .put("live", liveAt).put("dead", deadAt).put("new", isNew)

        companion object {
            fun fromJson(o: JSONObject) = Entry(o.getString("sig"), o.optString("label"),
                ServerProfile.fromJson(o.getJSONObject("p")), o.optString("net"), o.optString("netLabel"),
                o.optLong("first"), o.optLong("last"), o.optInt("n", 1),
                o.optLong("live"), o.optLong("dead"), o.optBoolean("new"))
        }
    }

    /** 2.75: «شغّالة الآن» = اتأكدت خلال آخر 6 ساعات */
    const val LIVE_MS = 6 * 3600_000L

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    fun load(ctx: Context): List<Entry> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("list", "[]").orEmpty()
        val list = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i -> runCatching { Entry.fromJson(a.getJSONObject(i)) }.getOrNull() }
        }.getOrDefault(emptyList()).sortedByDescending { it.lastAt }
        _entries.value = list
        return list
    }

    private fun store(ctx: Context, list: List<Entry>) {
        val sorted = list.sortedByDescending { it.lastAt }.take(MAX)
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("list", JSONArray().also { a -> sorted.forEach { a.put(it.toJson()) } }.toString()).apply()
        _entries.value = sorted
    }

    /** المفتاح: نفس الطريقة على نفس الشبكة = سطر واحد */
    private fun key(p: ServerProfile, net: String) = ComboLife.sig(p) + "@" + net

    private fun clean(p: ServerProfile) = p.copy(name = p.name.removePrefix(PREFIX).removePrefix(MyServer.PREFIX)
        .removePrefix(ConnectionHunter.HUNTER_PREFIX).removePrefix("·").trim().ifBlank { ComboLife.label(p) })

    /** اتصال ثبت دقيقتين (من الخدمة) */
    @Synchronized
    fun record(ctx: Context, p: ServerProfile, netKey: String, netLabel: String) {
        val now = System.currentTimeMillis()
        val k = key(p, netKey)
        val list = load(ctx).toMutableList()
        val i = list.indexOfFirst { it.sig == k }
        if (i >= 0) list[i] = list[i].copy(profile = clean(p), label = ComboLife.label(p), lastAt = now, count = list[i].count + 1,
            netLabel = netLabel, liveAt = now)
        else list += Entry(k, ComboLife.label(p), clean(p), netKey, netLabel, now, now, 1, liveAt = now)
        store(ctx, list)
    }

    /** 2.75: الصيّاد لقى طريقة جديدة واتأكد منها (90 ثانية) */
    @Synchronized
    fun recordNew(ctx: Context, p: ServerProfile, netKey: String, netLabel: String) {
        val now = System.currentTimeMillis()
        val k = key(p, netKey)
        val list = load(ctx).toMutableList()
        val i = list.indexOfFirst { it.sig == k }
        val name = ComboLife.label(p)
        if (i >= 0) list[i] = list[i].copy(liveAt = now, lastAt = now, isNew = true, netLabel = netLabel)
        else list += Entry(k, name, clean(p).copy(name = name), netKey, netLabel, now, now, 0, liveAt = now, isNew = true)
        store(ctx, list)
    }

    /** 2.75: نتيجة الفحص السريع على الشبكة الحالية */
    @Synchronized
    fun markCheck(ctx: Context, p: ServerProfile, netKey: String, netLabel: String, ok: Boolean) {
        val now = System.currentTimeMillis()
        val k = key(p, netKey)
        val list = load(ctx).toMutableList()
        val i = list.indexOfFirst { it.sig == k }
        when {
            i >= 0 && ok -> list[i] = list[i].copy(liveAt = now, netLabel = netLabel)
            i >= 0 -> list[i] = list[i].copy(deadAt = now)
            // اشتغلت على شبكة تانية قبل كده وطلعت شغّالة هنا كمان → سطر للشبكة دي
            ok -> list += Entry(k, ComboLife.label(p), clean(p), netKey, netLabel, now, now, 0, liveAt = now)
            else -> return
        }
        store(ctx, list)
    }

    /** 2.75: بصمات كل الطرق المعروفة (على أي شبكة) — الصيّاد بيتخطّاها وهو بيدوّر على الجديد */
    fun knownSigs(ctx: Context): Set<String> = load(ctx).map { ComboLife.sig(it.profile) }.toSet()

    /** 2.75: الطرق اللي الفحص السريع هيجرّبها — الأحدث نجاحاً الأول، بصمة واحدة لكل طريقة */
    fun forQuickCheck(ctx: Context, max: Int): List<ServerProfile> =
        load(ctx).sortedByDescending { maxOf(it.lastAt, it.liveAt) }.map { it.profile }.distinctBy { ComboLife.sig(it) }.take(max)

    fun remove(ctx: Context, sig: String) = store(ctx, load(ctx).filter { it.sig != sig })

    fun clear(ctx: Context) = store(ctx, emptyList())

    /**
     * بيجهّز الطريقة في الخوادم (لو مش موجودة) ويخليها النشطة. بيرجّع رقمها.
     * مابيستخدمش اسم الصيّاد عشان النقل التلقائي بتاع الصيّاد مايشتغلش عليها.
     */
    fun prepare(ctx: Context, e: Entry): String {
        val store = ProfileStore.get(ctx)
        val sig = ComboLife.sig(e.profile)
        val same = store.profiles.value.firstOrNull { ComboLife.sig(it) == sig && !it.name.startsWith(ConnectionHunter.HUNTER_PREFIX) }
        val id = same?.id ?: e.profile.copy(id = java.util.UUID.randomUUID().toString(),
            name = PREFIX + e.profile.name).also { store.upsert(it) }.id
        store.setActive(id)
        return id
    }
}
