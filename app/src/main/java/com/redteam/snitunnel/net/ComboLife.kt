package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ProtocolType

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.72: عمر كل تركيبة (طريقة × عنوان × منفذ × اسم) على كل شبكة، والتركيبة الاحتياطية.
 *
 * - **العمر:** كل جلسة بتتسجّل مدتها (من ما الاتصال وصل لحد ما وقع أو اتقفل). العمر المعتاد = الوسيط لآخر 8 جلسات.
 *   مستكشف المسارات والتبديل بيبدأوا بالأطول عمراً.
 * - **الراحة:** التركيبة اللي تفصل مرتين في نص ساعة بترتاح نص ساعة، والاتصال بيتنقل للي بعدها دون أن يُغلق VPN.
 *   التركيبة اللي تفشل في «التأكيد» (نجاح مزيّف) بترتاح ساعتين.
 * - **الاحتياطي:** وانت متصل، تركيبة تانية بتتجرّب في الخلفية كل شوية (اختبار كامل عبرها) — لو اللي شغّالة وقعت،
 *   الاتصال بيتنقل عليها على طول. (التطبيق نفسه مستثنى من الـ VPN، فالاختبار بيطلع على الشبكة مباشرة.)
 *
 * مفيش IP سيرفر بيتحفظ هنا غير جوه إعداد التركيبة نفسها (زي ما مستكشف المسارات بيحفظها).
 */
object ComboLife {
    private const val PREF = "combo_life"
    const val DROP_WINDOW_MS = 30 * 60_000L
    const val REST_MS = 30 * 60_000L
    const val FAKE_REST_MS = 2 * 60 * 60_000L
    /** الاحتياطي بيعتبر جاهز لو اتجرّب ونجح من أقل من كده */
    const val STANDBY_FRESH_MS = 10 * 60_000L
    private const val KEEP_SESSIONS = 8

    // ---------- المفتاح ----------

    /** بصمة التركيبة: النوع + العنوان + المنفذ + الاسم + التقنيات — من غير أي باسوورد أو مفتاح */
    fun sig(p: ServerProfile): String = when {
        p.protocol.isHysteria -> "hy|${p.hyServer.trim()}|${p.hyPort}|${p.hySni.trim()}|${p.hyHop.isNotBlank()}"
        p.protocol.isAwg -> "awg|${p.awgEndpoint.trim()}|${p.awgI1Mode}|${if (p.awgI1Mode == com.redteam.snitunnel.profile.AwgPresets.SNI) p.awgI1Sni.trim() else ""}" +
            (if (p.awgCut > 0 || p.awgMtu < 1200) "|${p.awgCut}|${p.awgMtu}" else "")   // 2.99.52: شكل الحزم
        p.protocol.isGoose -> "goose"
        p.protocol.isXray -> "x|${p.protocol.name}|${p.vServer.trim()}|${p.vPort}|${p.vNetwork}|${p.vSecurity}|${p.vSni.ifBlank { p.vHost }.trim()}|" +
            "${p.vFragment}|${p.vSniMixed}|${p.vFp}|${p.vFragMode}|${p.vEch}"
        else -> "o|${p.protocol.name}|${p.plProxy.trim()}|${p.plHost.trim()}|${p.plPort}|${p.serverIp.trim()}"
    }

    /**
     * 2.75.1: بصمة «الطريق» — النوع + المدخل، من غير التمويه (اسم SNI/I1) ولا عنوان Cloudflare بالظبط ولا تقنيات TLS.
     * تركيبات بنفس الطريق = نسخ (تمويه أو عنوان مختلف) من طريقة واحدة: لو الطريق اتقفل بيقعوا كلهم مع بعض.
     */
    fun routeSig(p: ServerProfile): String = when {
        p.protocol.isHysteria -> "hy|${p.hyServer.trim()}|${p.hyPort}"
        p.protocol.isAwg -> "awg|${p.awgEndpoint.trim()}"
        p.protocol.isGoose -> "goose"
        p.protocol.isXray && p.vSecurity.equals("reality", true) -> "x|reality|${p.vServer.trim()}|${p.vPort}" + if (RealitySni.isFree(p)) "|free" else ""
        p.protocol.isXray -> "x|${p.protocol.name}|${p.vNetwork.ifBlank { "ws" }}|${p.vSecurity.lowercase()}|${p.vPort}"
        else -> "o|${p.protocol.name}|${p.plPort}|${p.serverIp.trim()}"
    }

    /** اسم الطريق للعرض (من غير التمويه) */
    fun routeLabel(p: ServerProfile): String = when {
        p.protocol.isHysteria -> "Hysteria2 · UDP ${p.hyPort}"
        p.protocol.isAwg -> "AmneziaWG"
        p.protocol.isGoose -> "GooseRelay"
        p.protocol.isXray && p.vSecurity.equals("reality", true) -> "VLESS · Reality · ${p.vPort}" + if (RealitySni.isFree(p)) " · اسم حر" else ""
        p.protocol.isXray -> "${if (p.protocol == ProtocolType.SHADOWSOCKS) "Shadowsocks" else p.protocol.label} · " +
            "${when (p.vNetwork.ifBlank { "ws" }) { "ws" -> "WS"; "xhttp" -> if (p.vAlpn.trim() == "h3") "XHTTP · HTTP/3" else "XHTTP"; "grpc" -> "gRPC"; else -> p.vNetwork.uppercase() }} · " +
            "${if (p.vSecurity.equals("none", true)) "بدون TLS" else "TLS"} · ${p.vPort} (Cloudflare)"
        else -> p.protocol.label
    }

    /** التمويه أو المدخل اللي بيفرّق نسخة عن التانية في نفس الطريق */
    fun variantLabel(p: ServerProfile): String = when {
        p.protocol.isHysteria -> p.hySni.trim()
        p.protocol.isAwg -> (if (p.awgI1Mode == com.redteam.snitunnel.profile.AwgPresets.SNI) p.awgI1Sni.trim() else p.awgI1Mode) + awgShape(p)
        p.protocol.isXray && !p.vSecurity.equals("reality", true) -> p.vServer.trim() + (if (p.vFragment) " (Fragment)" else "")
        RealitySni.isFree(p) -> p.vSni.trim()
        else -> ""
    }

    private fun awgShape(p: ServerProfile) = com.redteam.snitunnel.profile.AwgShapes.label(p).let { if (it.isEmpty()) "" else " · $it" }

    /** وصف قصير للعرض */
    fun label(p: ServerProfile): String = when {
        p.protocol.isHysteria -> "Hysteria2 · ${p.hyPort} · ${p.hySni}"
        p.protocol.isAwg -> "AmneziaWG · " + (if (p.awgI1Mode == com.redteam.snitunnel.profile.AwgPresets.SNI) p.awgI1Sni else p.awgI1Mode) + awgShape(p)
        p.protocol.isGoose -> "GooseRelay"
        p.protocol.isXray -> "${p.protocol.label} · ${p.vServer}:${p.vPort}" + (if (RealitySni.isFree(p)) " · اسم حر" else "") +
            (if (p.vFragment) " · Fragment" else "") + (if (p.vSniMixed) " · SNI مختلط" else "")
        else -> p.protocol.label
    }

    // ---------- التخزين ----------

    data class Stat(
        val sessions: List<Long> = emptyList(),
        val drops: List<Long> = emptyList(),
        val restUntil: Long = 0,
        val restWhy: String = "",
        val lastAt: Long = 0,
        val label: String = ""
    ) {
        /** العمر المعتاد (الوسيط) — 0 لو مفيش جلسات */
        val lifeMs: Long get() = if (sessions.isEmpty()) 0 else sessions.sorted()[sessions.size / 2]
        fun resting(now: Long = System.currentTimeMillis()) = restUntil > now
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun load(ctx: Context, net: String): JSONObject =
        runCatching { JSONObject(sp(ctx).getString("n_$net", "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun save(ctx: Context, net: String, o: JSONObject) {
        // حد أقصى 40 تركيبة لكل شبكة (الأحدث)
        if (o.length() > 40) {
            val keep = o.keys().asSequence().toList().sortedByDescending { o.optJSONObject(it)?.optLong("a") ?: 0 }.take(40).toSet()
            o.keys().asSequence().toList().filter { it !in keep }.forEach { o.remove(it) }
        }
        sp(ctx).edit().putString("n_$net", o.toString()).apply()
    }

    private fun longs(a: JSONArray?): List<Long> = a?.let { x -> (0 until x.length()).map { x.optLong(it) } }.orEmpty()

    private fun parse(o: JSONObject?): Stat = if (o == null) Stat() else Stat(
        longs(o.optJSONArray("s")), longs(o.optJSONArray("d")), o.optLong("r"), o.optString("rw"), o.optLong("a"), o.optString("l"))

    private fun write(o: JSONObject, sig: String, st: Stat) {
        o.put(sig, JSONObject().put("s", JSONArray(st.sessions)).put("d", JSONArray(st.drops)).put("r", st.restUntil)
            .put("rw", st.restWhy).put("a", st.lastAt).put("l", st.label))
    }

    /**
     * 2.99.20 (problems.md #70): الأعمار والراحات اللي اتسجّلت قبل كده كان جزء كبير منها انقطاعات سببها نوم الهاتف،
     * فكانت بتقصّر «العمر المعتاد» وتشغّل التجديد كل كام دقيقة. بنمسحها مرة واحدة بس (الاحتياطي الجاهز sb_ مابيتمسحش).
     */
    @Synchronized
    fun resetLearnedOnce(ctx: Context) {
        val app = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        // 2.99.92 (problems.md #172): مسح تاني — الأعمار كانت بتتحسب من الفصل اليدوي وتغيير الشبكة والتحديث كمان، فعمر Hysteria2 على
        // فودافون اتعلّم 41 ثانية والتجديد بقى كل 35 ثانية
        for ((key, why) in listOf("combo_reset_2_99_20" to "كانت متأثرة بانقطاعات نوم الهاتف", "combo_reset_2_99_92" to "كانت تُحسب من الفصل اليدوي وتغيّر الشبكة")) {
            if (app.getBoolean(key, false)) continue
            val e = sp(ctx).edit()
            sp(ctx).all.keys.filter { it.startsWith("n_") }.forEach { e.remove(it) }
            e.apply()
            app.edit().putBoolean("combo_reset_2_99_20", true).putBoolean(key, true).apply()
            AppLog.i(TAG, "مُسحت أعمار التركيبات مرة واحدة ($why)")
        }
    }

    @Synchronized
    fun stat(ctx: Context, net: String, p: ServerProfile): Stat = parse(load(ctx, net).optJSONObject(sig(p)))

    /**
     * جلسة خلصت. [dropped] = وقعت (مش المستخدم قفلها ولا الشبكة اتغيرت).
     * بيرجّع true لو التركيبة دخلت راحة دلوقتي (فصلت مرتين في نص ساعة).
     */
    @Synchronized
    fun session(ctx: Context, net: String, p: ServerProfile, ms: Long, dropped: Boolean): Boolean {
        if (net == "none" || ms < 0) return false
        val now = System.currentTimeMillis()
        val o = load(ctx, net); val k = sig(p)
        val st = parse(o.optJSONObject(k))
        // 2.99.92 (#172): العمر المعتاد من الانقطاعات الحقيقية بس. جلسة خلصت من غير انقطاع (فصل يدوي، شبكة اتغيرت، تبديل، تحديث)
        // بتتحسب بس لو أطول من العمر المعروف — دليل إنها بتعيش أكتر، مش أقل
        val sessions = if (dropped || ms > st.lifeMs) (st.sessions + ms).takeLast(KEEP_SESSIONS) else st.sessions
        val drops = if (dropped) (st.drops + now).filter { now - it < 24 * 3600_000L }.takeLast(5) else st.drops
        val recent = drops.count { now - it < DROP_WINDOW_MS }
        val restNow = dropped && recent >= 2 && !st.resting(now)
        val next = st.copy(sessions = sessions, drops = drops, lastAt = now, label = label(p),
            restUntil = if (restNow) now + REST_MS else st.restUntil,
            restWhy = if (restNow) "فصلت مرتين في نص ساعة" else st.restWhy)
        write(o, k, next); save(ctx, net, o)
        AppLog.i(TAG, "جلسة ${label(p)}: ${ms / 1000}ث${if (dropped) " (انقطعت)" else ""} · العمر المعتاد ${fmt(next.lifeMs)}" +
            if (restNow) " — انقطعت مرتين خلال نصف ساعة: ستُوقَف ${REST_MS / 60_000} دقيقة" else "")
        return restNow
    }

    /** راحة فورية (مثلاً 3 محاولات إعادة اتصال فشلت عليها، أو فشلت في التأكيد) */
    @Synchronized
    fun rest(ctx: Context, net: String, p: ServerProfile, why: String, ms: Long = REST_MS) {
        val now = System.currentTimeMillis()
        val o = load(ctx, net); val k = sig(p)
        val st = parse(o.optJSONObject(k))
        write(o, k, st.copy(restUntil = maxOf(st.restUntil, now + ms), restWhy = why, lastAt = now, label = label(p)))
        save(ctx, net, o)
        AppLog.i(TAG, "${label(p)} ستُوقَف ${ms / 60_000} دقيقة — $why")
    }

    /** ترتيب: اللي مش مرتاحة الأول، وبعدين الأطول عمراً (والمجهولة في النص — بعد اللي عاشت أكتر من 5 دقايق) */
    fun rank(ctx: Context, net: String, list: List<ServerProfile>): List<ServerProfile> {
        val now = System.currentTimeMillis()
        val all = synchronized(this) { load(ctx, net) }
        fun st(p: ServerProfile) = parse(all.optJSONObject(sig(p)))
        return list.withIndex().sortedWith(compareBy<IndexedValue<ServerProfile>> { st(it.value).resting(now) }
            .thenByDescending { st(it.value).lifeMs.let { l -> if (l == 0L) 5 * 60_000L else l } }
            .thenBy { it.index }).map { it.value }
    }

    // ---------- الاحتياطي ----------

    data class Standby(val sig: String, val label: String, val profileJson: String, val ok: Boolean,
                       val ms: Long, val at: Long, val why: String = "") {
        fun ready(now: Long = System.currentTimeMillis()) = ok && now - at < STANDBY_FRESH_MS
        fun profile(): ServerProfile? = runCatching { ServerProfile.fromJson(JSONObject(profileJson)) }.getOrNull()
    }

    @Synchronized
    fun setStandby(ctx: Context, net: String, p: ServerProfile, ok: Boolean, ms: Long, why: String = "") {
        val s = Standby(sig(p), label(p), p.toJson().toString(), ok, ms, System.currentTimeMillis(), why)
        sp(ctx).edit().putString("sb_$net", JSONObject().put("sig", s.sig).put("label", s.label).put("p", s.profileJson)
            .put("ok", ok).put("ms", ms).put("at", s.at).put("why", why).toString()).apply()
        update { it.copy(standby = s) }
    }

    fun standby(ctx: Context, net: String): Standby? = runCatching {
        val o = JSONObject(sp(ctx).getString("sb_$net", null) ?: return null)
        Standby(o.getString("sig"), o.optString("label"), o.getString("p"), o.optBoolean("ok"), o.optLong("ms"), o.optLong("at"), o.optString("why"))
    }.getOrNull()

    fun clearStandby(ctx: Context, net: String) {
        sp(ctx).edit().remove("sb_$net").apply()
        update { it.copy(standby = null) }
    }

    // ---------- العرض اللحظي ----------

    data class Live(
        /** التركيبة الشغّالة دلوقتي (لطرق مستكشف المسارات بس) */
        val current: String = "",
        val since: Long = 0,
        val lifeMs: Long = 0,
        val standby: Standby? = null,
        /** «بيجرّب الاحتياطي…» أو «مفيش تركيبة تانية محفوظة» */
        val standbyNote: String = "",
        /** آخر نقل تلقائي (للعرض) */
        val lastSwitch: String = ""
    )

    private val _live = MutableStateFlow(Live())
    val live: StateFlow<Live> = _live

    @Synchronized
    fun update(f: (Live) -> Live) { _live.value = f(_live.value) }

    fun resetLive() { _live.value = Live() }

    // ---------- التقرير ----------

    fun reportLines(ctx: Context, net: String): List<String> {
        val now = System.currentTimeMillis()
        val o = synchronized(this) { load(ctx, net) }
        val rows = o.keys().asSequence().map { parse(o.optJSONObject(it)) }.filter { it.label.isNotBlank() }
            .sortedByDescending { it.lifeMs }.take(8).map { st ->
                "• ${st.label}: عمرها المعتاد ${fmt(st.lifeMs)} (${st.sessions.size} جلسة، انقطعت ${st.drops.size})" +
                    (if (st.resting(now)) " · مرتاحة ${(st.restUntil - now) / 60_000} دقيقة (${st.restWhy})" else "")
            }.toList()
        val sb = standby(ctx, net)?.let { s ->
            "الاحتياطي: ${s.label} — " + (if (s.ok) "جُرِّب ونجح (${s.ms}ms) منذ ${(now - s.at) / 60_000} دقيقة" else "فشل: ${s.why}")
        }
        return rows + listOfNotNull(sb)
    }

    fun fmt(ms: Long): String = when {
        ms <= 0 -> "غير معروف بعد"
        ms < 60_000 -> "${ms / 1000} ثانية"
        ms < 3600_000 -> "${ms / 60_000} دقيقة"
        else -> "%.1f ساعة".format(ms / 3600_000.0)
    }

    private const val TAG = "Combo"
}
