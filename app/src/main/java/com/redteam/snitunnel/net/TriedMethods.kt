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
 * بتتحفظ نسخة كاملة من الطريقة (حتى لو اتمسحت من الخوادم أو مستكشف المسارات غيّرها)، ومعاها الشبكة وآخر نجاح وعدد المرات.
 * مستكشف المسارات مابيقراش من هنا (قرار علي 2026-12-16): الجزء ده للاتصال المباشر بطريقة نجحت من قبل.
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
        /** 2.75: آخر مرة اتأكد إنها شغّالة (فحص مستكشف المسارات السريع أو اتصال ثبت دقيقتين) */
        val liveAt: Long = 0,
        /** 2.75: آخر مرة الفحص السريع فشل عليها على الشبكة دي */
        val deadAt: Long = 0,
        /** 2.75: مستكشف المسارات لقاها جديدة (مالهاش سجل من قبل) */
        val isNew: Boolean = false,
        /** 2.77: اسم دايرة البحث اللي مستكشف المسارات لقاها فيها (فاضي = مش من دواير البحث) */
        val ring: String = "",
        /** 2.80: آخر مرة مستكشف المسارات لقاها «شغّالة جزئياً» أو «لفترة قصيرة» (مش نجاح كامل — مستكشف المسارات بيكمّل يدوّر للطريق ده) */
        val partialAt: Long = 0,
        /** "partial" (بعض المواقع بس) أو "short" (بتنقطع بعد وقت معروف — الخدمة بتجدّد الاتصال قبله) */
        val partialKind: String = "",
        val partialNote: String = "",
        /** 2.99.52: ردّت رد حقيقي واحد والتأكيد الطويل لسه ماخلصش (أو البحث وقف قبله) */
        val replied: Boolean = false
    ) {
        /** شغّالة دلوقتي: اتأكدت خلال آخر [LIVE_MS] وماوقفتش بعدها */
        fun live(now: Long = System.currentTimeMillis()) = liveAt > 0 && liveAt >= deadAt && now - liveAt < LIVE_MS
        val stopped get() = deadAt > liveAt

        fun toJson(): JSONObject = JSONObject().put("sig", sig).put("label", label).put("p", profile.toJson())
            .put("net", netKey).put("netLabel", netLabel).put("first", firstAt).put("last", lastAt).put("n", count)
            .put("live", liveAt).put("dead", deadAt).put("new", isNew).put("ring", ring)
            .put("pAt", partialAt).put("pKind", partialKind).put("pNote", partialNote).put("rep", replied)

        companion object {
            fun fromJson(o: JSONObject) = Entry(o.getString("sig"), o.optString("label"),
                ServerProfile.fromJson(o.getJSONObject("p")), o.optString("net"), o.optString("netLabel"),
                o.optLong("first"), o.optLong("last"), o.optInt("n", 1),
                o.optLong("live"), o.optLong("dead"), o.optBoolean("new"), o.optString("ring"),
                o.optLong("pAt"), o.optString("pKind"), o.optString("pNote"), o.optBoolean("rep"))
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
        // 2.77: الترتيب بالأحدث من (آخر اتصال، آخر تأكيد) — عشان طريقة لسه شغّالة ماتتمسحش لأن آخر اتصال بيها قديم
        val sorted = list.sortedByDescending { maxOf(it.lastAt, it.liveAt) }.take(MAX)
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
            netLabel = netLabel, liveAt = now, replied = false)
        else list += Entry(k, ComboLife.label(p), clean(p), netKey, netLabel, now, now, 1, liveAt = now)
        store(ctx, list)
    }

    /** 2.83: عنوان Cloudflare للطريقة (VLESS/Trojan/VMess مش Reality) — null لو مش عبر Cloudflare */
    private fun cfHost(p: ServerProfile): String? =
        if ((p.protocol == com.redteam.snitunnel.profile.ProtocolType.VLESS || p.protocol == com.redteam.snitunnel.profile.ProtocolType.TROJAN ||
                p.protocol == com.redteam.snitunnel.profile.ProtocolType.VMESS) && !p.vSecurity.equals("reality", true) && p.vServer.isNotBlank())
            p.vServer.trim().lowercase() else null

    /** 2.83 (عنوان ناجح = تركيبة واحدة): فيه تركيبة تانية شغّالة على نفس العنوان والشبكة؟ */
    private fun hostTaken(list: List<Entry>, p: ServerProfile, netKey: String, sig: String): Boolean {
        val h = cfHost(p) ?: return false
        return list.any { it.netKey == netKey && it.sig != sig && it.live() && cfHost(it.profile) == h }
    }

    /** 2.75: مستكشف المسارات لقى طريقة جديدة واتأكد منها (90 ثانية) */
    @Synchronized
    fun recordNew(ctx: Context, p: ServerProfile, netKey: String, netLabel: String, ring: String = "") {
        val now = System.currentTimeMillis()
        val k = key(p, netKey)
        val list = load(ctx).toMutableList()
        val i = list.indexOfFirst { it.sig == k }
        if (i < 0 && hostTaken(list, p, netKey, k)) return
        val name = ComboLife.label(p)
        if (i >= 0) list[i] = list[i].copy(liveAt = now, lastAt = now, isNew = true, replied = false, netLabel = netLabel, ring = ring.ifBlank { list[i].ring })
        else list += Entry(k, name, clean(p).copy(name = name), netKey, netLabel, now, now, 0, liveAt = now, isNew = true, ring = ring)
        store(ctx, list)
    }

    /**
     * 2.80: مستكشف المسارات لقى طريقة «شغّالة جزئياً» (فتحت بعض المواقع) أو «لفترة قصيرة» (بتنقطع بعد [note]).
     * مابتتحسبش «تعمل الآن» (فمستكشف المسارات بيكمّل يدوّر للطريق ده)، لكن بتظهر في قسم لوحدها وتقدر تتصل بيها.
     */
    @Synchronized
    fun recordPartial(ctx: Context, p: ServerProfile, netKey: String, netLabel: String, kind: String, note: String, ring: String = "") {
        val now = System.currentTimeMillis()
        val k = key(p, netKey)
        val list = load(ctx).toMutableList()
        val i = list.indexOfFirst { it.sig == k }
        val name = ComboLife.label(p)
        if (i >= 0) list[i] = list[i].copy(lastAt = now, partialAt = now, partialKind = kind, partialNote = note, netLabel = netLabel,
            ring = ring.ifBlank { list[i].ring })
        else list += Entry(k, name, clean(p).copy(name = name), netKey, netLabel, now, now, 0,
            partialAt = now, partialKind = kind, partialNote = note, ring = ring)
        store(ctx, list)
    }

    /** 2.75: نتيجة الفحص السريع على الشبكة الحالية. [replied] = أول رد بس، والتأكيد الطويل جاي وراه */
    @Synchronized
    fun markCheck(ctx: Context, p: ServerProfile, netKey: String, netLabel: String, ok: Boolean, replied: Boolean = false) {
        val now = System.currentTimeMillis()
        val k = key(p, netKey)
        val list = load(ctx).toMutableList()
        val i = list.indexOfFirst { it.sig == k }
        when {
            // اللي اتأكدت قبل كده وردّت تاني = لسه مؤكدة
            i >= 0 && ok -> list[i] = list[i].copy(liveAt = now, netLabel = netLabel, replied = replied && (list[i].replied || !list[i].live(now)))
            i >= 0 -> list[i] = list[i].copy(deadAt = now)
            // اشتغلت على شبكة تانية من قبل وطلعت شغّالة هنا كمان → سطر للشبكة دي (2.83: لو عنوانها مالوش تركيبة شغّالة هنا)
            ok && !hostTaken(list, p, netKey, k) -> list += Entry(k, ComboLife.label(p), clean(p), netKey, netLabel, now, now, 0, liveAt = now, replied = replied)
            else -> return
        }
        store(ctx, list)
    }

    /** 2.75: بصمات كل الطرق المعروفة (على أي شبكة) */
    fun knownSigs(ctx: Context): Set<String> = load(ctx).map { ComboLife.sig(it.profile) }.toSet()

    /** 2.75.1: الطرق المعروفة بالطريق (من غير التمويه) — مستكشف المسارات بيتخطّاها وهو بيدوّر على الجديد */
    fun knownRoutes(ctx: Context): Set<String> = load(ctx).map { ComboLife.routeSig(it.profile) }.toSet()

    /**
     * 2.75.1: «طريق» = كل النسخ (أسماء تمويه أو عناوين Cloudflare) لنفس الطريقة على نفس الشبكة — كارت واحد.
     * [variants] مرتّبة: الشغّالة الأحدث الأول.
     */
    data class Route(val key: String, val netKey: String, val netLabel: String, val label: String, val variants: List<Entry>) {
        val best get() = variants.first()
        fun live(now: Long = System.currentTimeMillis()) = variants.any { it.live(now) }
        fun liveVariants(now: Long = System.currentTimeMillis()) = variants.filter { it.live(now) }
        val isNew get() = variants.any { it.isNew }
        /** كل النسخ الشغّالة ردّت بس، ولا واحدة خلّصت التأكيد */
        fun onlyReplied(now: Long = System.currentTimeMillis()) = liveVariants(now).let { l -> l.isNotEmpty() && l.all { it.replied } }
        /** 2.80: آخر «شغّالة جزئياً / لفترة قصيرة» في نسخ الطريق */
        val partialAt get() = variants.maxOf { it.partialAt }
        val partialNote get() = variants.maxByOrNull { it.partialAt }?.partialNote.orEmpty()
        /** 2.77: الدايرة اللي مستكشف المسارات لقى فيها الطريق */
        val ring get() = variants.firstOrNull { it.ring.isNotBlank() }?.ring.orEmpty()
        val liveAt get() = variants.maxOf { it.liveAt }
        val lastAt get() = variants.maxOf { maxOf(it.lastAt, it.liveAt) }
        val stopped get() = variants.all { it.stopped }
        val deadAt get() = variants.maxOf { it.deadAt }
        val count get() = variants.sumOf { it.count }
    }

    fun routes(list: List<Entry>, now: Long = System.currentTimeMillis()): List<Route> =
        list.groupBy { ComboLife.routeSig(it.profile) + "@" + it.netKey }.map { (k, es) ->
            val sorted = es.sortedWith(compareByDescending<Entry> { it.live(now) }.thenByDescending { maxOf(it.liveAt, it.lastAt) })
            Route(k, sorted.first().netKey, sorted.first().netLabel, ComboLife.routeLabel(sorted.first().profile), sorted)
        }.sortedByDescending { it.lastAt }

    /** 2.75.1: نسخ تانية من نفس الطريق على الشبكة دي (للنقل لما النسخة الحالية تتقفل) */
    fun variants(ctx: Context, p: ServerProfile, netKey: String): List<ServerProfile> {
        val now = System.currentTimeMillis()
        val r = ComboLife.routeSig(p); val sig = ComboLife.sig(p)
        return load(ctx).filter { it.netKey == netKey && ComboLife.routeSig(it.profile) == r && ComboLife.sig(it.profile) != sig && !it.stopped }
            .sortedWith(compareByDescending<Entry> { it.live(now) }.thenByDescending { it.liveAt })
            .map { it.profile }
    }

    fun removeRoute(ctx: Context, route: Route) {
        val sigs = route.variants.map { it.sig }.toSet()
        store(ctx, load(ctx).filter { it.sig !in sigs })
    }

    /** 2.75: الطرق اللي الفحص السريع هيجرّبها — الأحدث نجاحاً الأول، بصمة واحدة لكل طريقة */
    fun forQuickCheck(ctx: Context, max: Int): List<ServerProfile> {
        // 2.77: نسخة واحدة من كل طريق الأول (عشان كل الطرق المعروفة تتجرّب على الشبكة دي)، وبعدها باقي النسخ لو فيه مكان
        val all = load(ctx).sortedByDescending { maxOf(it.lastAt, it.liveAt) }.map { it.profile }.distinctBy { ComboLife.sig(it) }
        val perRoute = all.distinctBy { ComboLife.routeSig(it) }
        return (perRoute + all.filter { p -> perRoute.none { it === p } }).take(max)
    }

    fun remove(ctx: Context, sig: String) = store(ctx, load(ctx).filter { it.sig != sig })

    /** 2.99.91 (#171): «استرجاع» آخر تنضيف لـ «طرقي» */
    fun restore(ctx: Context, back: List<Entry>) { if (back.isNotEmpty()) store(ctx, (load(ctx) + back).distinctBy { it.sig }) }

    fun clear(ctx: Context) = store(ctx, emptyList())

    /**
     * بيجهّز الطريقة في الخوادم (لو مش موجودة) ويخليها النشطة. بيرجّع رقمها.
     * مابيستخدمش اسم مستكشف المسارات عشان النقل التلقائي بتاع مستكشف المسارات مايشتغلش عليها.
     */
    fun prepare(ctx: Context, e: Entry): String = prepare(ctx, e.profile)

    fun prepare(ctx: Context, p: ServerProfile): String {
        val store = ProfileStore.get(ctx)
        val sig = ComboLife.sig(p)
        val same = store.profiles.value.firstOrNull { ComboLife.sig(it) == sig && !it.name.startsWith(ConnectionHunter.HUNTER_PREFIX) }
        val id = same?.id ?: p.copy(id = java.util.UUID.randomUUID().toString(),
            name = PREFIX + clean(p).name).also { store.upsert(it) }.id
        store.setActive(id)
        return id
    }

    /**
     * 2.75.1: الاتصال بطريق — بأحسن نسخة (الشغّالة الأحدث). لطرق Cloudflare العناوين التانية بتبقى «عناوين احتياطي».
     * طريقة واحدة في «الخوادم» لكل طريق وشبكة (بتتحدّث بدل ما تتكرر). الخدمة بتنقل للنسخة اللي بعدها لو دي اتقفلت.
     */
    fun prepare(ctx: Context, r: Route): String {
        val store = ProfileStore.get(ctx)
        val best = r.best.profile
        val others = r.variants.drop(1).map { it.profile }
        val backups = if (best.protocol.isXray && !best.vSecurity.equals("reality", true))
            others.map { it.vServer.trim() }.filter { it.isNotBlank() && it != best.vServer.trim() && !AddressBook.isAuto(it) }.distinct().joinToString("\n")
        else best.backupAddresses
        val name = PREFIX + r.label + " · " + r.netLabel
        val existing = store.profiles.value.firstOrNull { it.name == name }
        val p = best.copy(id = existing?.id ?: java.util.UUID.randomUUID().toString(), name = name, backupAddresses = backups)
        store.upsert(p)
        store.setActive(p.id)
        return p.id
    }
}
