package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerGroups
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.SshVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 2.99.52 — «صيّاد الواي فاي» (طلب علي): على الواي فاي مفيش حجب، كل المواقع شغّالة لكن ساعات بطيئة جداً. فالصيّاد هنا مابيدوّرش على
 * طريق «بيعدّي» — بيقيس كل الطرق ويختار **الأسرع**: أنهي اسم موقع وبروتوكول ومنفذ وعنوان المشغّل سايبه بسرعته الكاملة.
 *
 * الحسابات في [WifiHunterMath]، والمراحل في [WifiHunterRace]، والقياس في [WifiHunterMeter]، والطرق في [WifiHunterPlan].
 * النتيجة بتتحفظ لكل شبكة واي فاي لوحدها، والاتصال عليها بيبدأ بأسرع طريق ([forConnect]). بيشتغل لما علي يدوس بس.
 */
object WifiHunter {
    private const val TAG = "WifiHunter"
    /** النتيجة القديمة مابتتستخدمش في الاتصال (المشغّل بيغيّر سياسته) */
    private const val FRESH_MS = 14L * 24 * 3600_000
    /** شبكة واي فاي طلعت بتحجب: اليوم ده صيّاد الحجب هو اللي يشتغل عليها على طول */
    private const val BLOCKED_MS = 24 * 3600_000L
    private const val KNOWN = 4
    private const val QUICK_BYTES = 40_000_000L
    /** أقل من كده مايكفيش قياس محترم */
    private const val MIN_BYTES = 25_000_000L

    data class State(
        val running: Boolean = false, val serverKey: String = "", val netKey: String = "", val net: String = "",
        val phase: WifiHunterRace.Phase = WifiHunterRace.Phase.LINE, val status: String = "", val done: Int = 0, val of: Int = 0,
        /** الخط من غير نفق، وسرعته من كل موقع: (الاسم، Mbps) */
        val line: WifiScore? = null, val sites: List<Pair<String, Double>> = emptyList(),
        /** الأسرع الأول */
        val rows: List<WifiScore> = emptyList(), val best: WifiScore? = null, val verdict: WifiHunterMath.Verdict? = null,
        val bytes: Long = 0, val sec: Int = 0, val at: Long = 0, val error: String? = null
    ) {
        /** 0..1 على كل المراحل */
        val progress: Float get() {
            val x = done.toFloat() / maxOf(of, 1)
            return when (phase) {
                WifiHunterRace.Phase.LINE -> 0.02f
                WifiHunterRace.Phase.SCREEN -> 0.05f + 0.5f * x
                WifiHunterRace.Phase.SEMI -> 0.55f + 0.2f * x
                WifiHunterRace.Phase.FINAL -> 0.75f + 0.25f * x
                WifiHunterRace.Phase.DONE -> 1f
            }
        }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    @Volatile private var meter: WifiHunterMeter? = null
    @Volatile private var passing = false

    fun isRunning() = job?.isActive == true
    /** الشبكة دي تبع قسم «الواي فاي»؟ */
    fun handles(netKey: String) = netKey.startsWith("wifi") || netKey == "eth"

    /** …ومفيهاش حجب؟ (واي فاي كافيه أو شركة بيحجب الخادم = شغل ConnectionHunter زي بيانات الجوال) */
    fun takes(ctx: Context, netKey: String) = handles(netKey) && !passing && System.currentTimeMillis() - sp(ctx).getLong("b_$netKey", 0) > BLOCKED_MS

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("wifi_hunter", Context.MODE_PRIVATE)
    /** «الاتصال بأسرع طريق تلقائياً على هذه الشبكة» — شغّال من الأول */
    fun auto(ctx: Context) = sp(ctx).getBoolean("auto", true)
    fun setAuto(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("auto", on).also { e -> if (on) sp(ctx).all.keys.filter { it.startsWith("p_") }.forEach(e::remove) }.apply()
    /** المستخدم اختار طريقة بإيده على الشبكة دي: كلمته بتمشي على «أسرع طريق» لحد قياس جديد أو «اتصل بأسرع طريق» */
    fun userPicked(ctx: Context) { NetworkMemory.current(ctx).first.let { if (handles(it)) sp(ctx).edit().putLong("p_$it", System.currentTimeMillis()).apply() } }
    /** صيّاد الحجب لقى إن الخادم نفسه هو الواقف ← الشبكة دي مابتحجبش، ومانفتكرش إنها كده 24 ساعة */
    fun notBlocked(ctx: Context, netKey: String) { if (sp(ctx).contains("b_$netKey")) sp(ctx).edit().remove("b_$netKey").apply() }

    fun stop() {
        job?.cancel(); job = null
        meter?.stop()
        _state.value = _state.value.copy(running = false, status = "توقّف")
    }

    /** [quick]: أحسن الطرق المحفوظة بس (حوالي 25 ثانية). [connect]: لو مش متصل، اتصل بالفايز على طول */
    @JvmOverloads
    fun start(ctx: Context, serverKey: String, quick: Boolean = false, connect: Boolean = false) {
        if (isRunning()) return
        val app = ctx.applicationContext
        ServerTester.appContext = app
        ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val (netKey, net) = NetworkMemory.current(app)
        _state.value = State(running = true, serverKey = serverKey, netKey = netKey, net = net, status = "جارٍ التجهيز…")
        job = scope.launch {
            try { if (!hunt(app, serverKey, netKey, net, quick, connect)) handOff(app, serverKey, connect) }
            catch (e: CancellationException) { throw e }
            catch (_: NetChanged) { fail("تغيّرت الشبكة أثناء القياس. أعد البحث على الشبكة الجديدة.") }
            catch (e: Exception) { AppLog.e(TAG, "انقطع صيّاد الواي فاي", e); fail(e.message ?: e.toString()) }
        }
    }

    /** ولا طريق فتح: دي شبكة بتحجب، ودي شغلة صيّاد الحجب. الخط نفسه واقع؟ هو برضه اللي بيشخّص */
    private fun handOff(app: Context, serverKey: String, connect: Boolean) = try {
        passing = true   // ConnectionHunter.start بيسأل takes: المرة دي بتاعته حتى لو الخط نفسه واقع
        AppLog.w(TAG, "ولا طريق فتح على هذه الشبكة — أسلّم إلى صيّاد الحجب")
        if (connect) ConnectionHunter.startAndConnect(app, serverKey) else ConnectionHunter.start(app, serverKey)
    } finally { passing = false }

    private class NetChanged : RuntimeException()
    private fun fail(msg: String) { AppLog.w(TAG, msg); _state.value = _state.value.copy(running = false, status = "توقّف", error = msg) }

    /** الطرق الأساس: مفاتيح «خادمي» لو مربوط، وإلا طرق الخادم المحفوظة — نفس قاعدة قسم فودافون */
    private fun bases(app: Context, serverKey: String): List<ServerProfile> =
        (if (MyServer.credId(app) == serverKey) MyServer.methods(app) else emptyList()).filter(ConnectionHunter::eligible).ifEmpty {
            ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
                .firstOrNull { it.key == serverKey }?.profiles.orEmpty().filter(ConnectionHunter::eligible)
        }

    /** عناوين Cloudflare للمقارنة: الأسرع في القياسات القديمة الأول، وبعدها عنوان من كل نطاق كبير */
    private fun cfIps(app: Context, netKey: String): List<String> =
        (HunterTools.cfstIps(app, netKey).take(3) + CfIps.goodNow(3) + AddressBook.hosts(app, 20, netKey).take(4) + ServerTester.CF_IPS.filterIndexed { i, _ -> i % 2 == 0 })
            .map { it.trim() }.filter { AddressPool.v4(it) != null && AddressPool.isCloudflare(it) }.distinct()

    /** false = ولا طريق فتح */
    private suspend fun hunt(app: Context, serverKey: String, netKey: String, net: String, quick: Boolean, connect: Boolean): Boolean {
        val room = HuntRings.DAY_BUDGET - HuntRings.spentToday(app, netKey)
        // عاوز يتصل، مش يقيس: المحفوظ كفاية
        if (room < MIN_BYTES && connect && saved(app, netKey)?.serverKey == serverKey && VpnStateHolder.status.value in IDLE) {
            AppLog.i(TAG, "بلغ القياس حد اليوم — الاتصال بأسرع طريق محفوظ")
            _state.value = saved(app, netKey) ?: State()
            if (ProfileStore.get(app).pinnedId.value == null) connect(app); return true
        }
        if (room < MIN_BYTES) return true.also { fail("بلغ القياس على $net حد ${HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت لهذا اليوم. يُستأنف غداً.") }
        // النفق الشغّال نفسه AmneziaWG؟ قياس طريق بنفس المفتاح هيخطف اتصاله من الخادم
        val awgBusy = onAwg()
        val bases = bases(app, serverKey).filter { !(awgBusy && it.protocol.isAwg) }
        val known = saved(app, netKey)?.takeIf { it.serverKey == serverKey }?.rows.orEmpty().filter { it.stage == 3 }.take(KNOWN)
            .mapNotNull { WifiHunterPlan.of(it.way.id, bases) }
        val fast = quick && known.isNotEmpty()
        val plan = (known + if (fast) emptyList() else WifiHunterPlan.build(bases, cfIps(app, netKey), HuntRings.mine(app).take(4))).distinctBy { it.way.id }
        if (plan.isEmpty()) return true.also { fail("لا توجد طريقة تصلح للمقارنة في هذا الخادم. اربط خادمك ثم اجلب الطرق.") }
        AppLog.i(TAG, "بدأ على $net: ${plan.size} طريقاً (${known.size} معروف)" + (if (fast) " — فحص سريع" else "") + if (awgBusy) " — من غير AmneziaWG (النفق الحالي يستخدمه)" else "")
        val items = ConcurrentHashMap(plan.associateBy { it.way.id })
        val lanes = WifiHunterLanes({ p -> p.protocol.isAwg && onAwg() }) { items[it]?.profile }
        var early: String? = null
        val m = WifiHunterMeter(lanes)
        meter = m
        val t0 = m.now()
        try {
            val o = WifiHunterRace(m, plan.map { it.way }, known.map { it.way.id }.toSet(),
                cross = { kept -> if (fast) emptyList() else WifiHunterPlan.cross(kept, items.values.toList()).onEach { items[it.way.id] = it }.map { it.way } },
                maxBytes = minOf(if (fast) QUICK_BYTES else WifiHunterRace.MAX_BYTES, room)
            ) { s ->
                if (NetworkMemory.current(app).first != netKey) throw NetChanged()
                // من زر الاتصال: اتصل بأسرع واحد من أول كام طريق فتحوا، والقياس يكمّل والمستخدم شغّال
                if (connect && early == null && VpnStateHolder.status.value in IDLE) firstWay(s.scores)?.let { w -> items[w.way.id]?.let { early = w.way.id; launchVpn(app, it.profile) } }
                show(s, m.used, ((m.now() - t0) / 1000).toInt())
            }.run()
            if (o.best != null || !fast) { finish(app, o, items, connect, early); return o.best != null }
        } finally { if (meter === m) meter = null; m.stop(); lanes.closeAll(); HuntRings.spend(app, netKey, m.used) }
        return hunt(app, serverKey, netKey, net, false, connect)   // المحفوظ كله وقع: بحث كامل
    }

    private fun onAwg() = VpnStateHolder.status.value !in IDLE && VpnStateHolder.message.value.contains("AmneziaWG")
    private val IDLE = setOf(VpnStatus.DISCONNECTED, VpnStatus.ERROR)

    /** أول اتصال من الزر: الأسرع من أول [EARLY] طرق فتحوا (مش AmneziaWG: لسه هنقيسه، ونسختين بنفس المفتاح بيقطعوا بعض) */
    internal fun firstWay(l: List<WifiScore>): WifiScore? = l.filter { it.ok && !it.way.solo && it.way.id != WifiScore.LINE }.takeIf { it.size >= EARLY }?.minByOrNull { it.pageMs }
    private const val EARLY = 3

    private fun rank(l: List<WifiScore>, best: WifiScore?) = l.filter { it.ok }
        .sortedWith(compareByDescending<WifiScore> { it.way.id == best?.way?.id }.thenByDescending { it.stage }.thenBy { it.pageMs })

    private fun show(s: WifiHunterRace.Step, bytes: Long, sec: Int) {
        val status = when (s.phase) {
            WifiHunterRace.Phase.LINE -> "قياس سرعة الخط من دون نفق…"
            WifiHunterRace.Phase.SCREEN -> "عيّنة صغيرة من كل طريق: ${s.done} من ${s.of}"
            WifiHunterRace.Phase.SEMI -> "قياس أدق لأسرع الطرق: ${s.done} من ${s.of}"
            WifiHunterRace.Phase.FINAL -> "الجولة النهائية: أسرع الطرق أمام الخط المباشر"
            WifiHunterRace.Phase.DONE -> "انتهى القياس"
        }
        _state.value = _state.value.copy(phase = s.phase, status = status, done = s.done, of = s.of, line = s.line.takeIf { it.ok },
            sites = s.sites.map { it.first to it.second.mbps }, rows = rank(s.scores, s.best), best = s.best, bytes = bytes, sec = sec)
    }

    /** الحكم في جملة واحدة، من اللي اتقاس فعلاً */
    fun say(v: WifiHunterMath.Verdict?): String = when (v) {
        WifiHunterMath.Verdict.FASTER -> "وُجد طريق أسرع من الاتصال المباشر. المشغّل يبطئ بعض المواقع، وهذا الطريق يتجاوز ذلك."
        WifiHunterMath.Verdict.FULL_SPEED -> "أسرع طريق يعطيك سرعة الخط كاملة تقريباً."
        WifiHunterMath.Verdict.PARTIAL -> "هذا أسرع طريق عبر خادمك الآن، والاتصال المباشر أسرع منه قليلاً."
        WifiHunterMath.Verdict.LINE_SLOW -> "الخط نفسه بطيء الآن، ولا يوجد طريق يزيد سرعته. اقترب من جهاز الواي فاي أو جرّب في وقت آخر."
        WifiHunterMath.Verdict.DIRECT -> "الاتصال المباشر أسرع بوضوح من كل طرق خادمك الآن. لأعلى سرعة على هذه الشبكة افصل النفق."
        WifiHunterMath.Verdict.ONLY -> "هذا أسرع طريق عبر خادمك. لم ينجح قياس الاتصال المباشر الآن، فلا توجد مقارنة به."
        WifiHunterMath.Verdict.NONE -> "لم يفتح أي طريق على هذه الشبكة: إما أنها تحجب الاتصال بخادمك أو أن الخادم متوقف. انتقل البحث إلى قسم «فودافون» ليحدد السبب."
        WifiHunterMath.Verdict.OFFLINE -> "لم يفتح أي طريق، والإنترنت نفسه لا يعمل على هذه الشبكة الآن. يستأنف البحث فور عودته."
        null -> ""
    }

    private fun f1(x: Double) = "%.1f".format(Locale.US, x)

    private fun finish(app: Context, o: WifiHunterRace.Outcome, items: Map<String, WifiItem>, connect: Boolean, early: String?) {
        val s = _state.value.copy(running = false, phase = WifiHunterRace.Phase.DONE, status = "انتهى القياس", line = o.line.takeIf { it.ok },
            rows = rank(o.scores, o.best), best = o.best, verdict = o.verdict, bytes = o.bytes, sec = (o.ms / 1000).toInt(), at = System.currentTimeMillis())
        if (o.best == null && o.line.ok) sp(app).edit().putLong("b_${s.netKey}", s.at).apply()
        _state.value = s
        AppLog.i(TAG, "انتهى على ${s.net}: ${o.verdict} · الخط ${f1(o.line.mbps)} Mbps · ${s.sec} ثانية · ${o.bytes / 1_000_000} MB · ${o.scores.size} طريقاً · " +
            s.rows.take(6).joinToString(" | ") { "${it.way.label} ${f1(it.mbps)}" })
        val best = o.best ?: return
        save(app, s)
        items[best.way.id]?.let { TriedMethods.recordNew(app, it.profile, s.netKey, s.net, "الواي فاي") }
        notifyDone(app, s)
        // داس «اتصال»، فبيتصل مهما كان الحكم. متصل من بدري بغيره؟ يتنقل لو الفرق يستاهل قطع ثانيتين، ولو فصل بإيده بنسيبه
        val st = VpnStateHolder.status.value
        val now = o.scores.firstOrNull { it.way.id == early }?.takeIf { it.ok }?.mbps ?: 0.0
        if (connect && ProfileStore.get(app).pinnedId.value == null && (if (early == null || st == VpnStatus.ERROR) st in IDLE else st == VpnStatus.CONNECTED && early != best.way.id && best.mbps >= now * WORTH)) connect(app)
    }

    // ---------- الحفظ: كل شبكة واي فاي ليها نتيجتها. أسماء وأرقام بس، والمفاتيح بتتاخد من الطرق المحفوظة وقت الاتصال ----------

    private fun json(s: WifiScore) = JSONObject().put("id", s.way.id).put("f", s.way.family).put("s", s.way.site).put("p", s.way.port).put("l", s.way.label)
        .put("st", s.stage).put("m", s.mbps).put("r", s.respMs).put("b", s.loadMs).put("u", s.upMbps)

    private fun score(o: JSONObject) = WifiScore(WifiWay(o.getString("id"), o.getString("f"), o.optString("s"), o.optInt("p"), o.optString("l")),
        o.optInt("st"), o.optDouble("m", 0.0), o.optDouble("r", 0.0), o.optDouble("b", 0.0), o.optDouble("u", 0.0))

    private fun save(ctx: Context, s: State) {
        val o = JSONObject().put("at", s.at).put("key", s.serverKey).put("net", s.net).put("v", s.verdict?.name).put("bytes", s.bytes).put("sec", s.sec)
            .put("rows", JSONArray().also { a -> s.rows.take(16).forEach { a.put(json(it)) } })
            .put("sites", JSONArray().also { a -> s.sites.forEach { a.put(JSONObject().put("n", it.first).put("m", it.second)) } })
        s.line?.let { o.put("line", json(it)) }
        sp(ctx).edit().putString("r_${s.netKey}", o.toString()).remove("b_${s.netKey}").apply()
    }

    /** آخر نتيجة على الشبكة دي (أول صف = الفايز) */
    fun saved(ctx: Context, netKey: String): State? = runCatching {
        val o = JSONObject(sp(ctx).getString("r_$netKey", null) ?: return null)
        val rows = o.getJSONArray("rows").let { a -> (0 until a.length()).map { score(a.getJSONObject(it)) } }
        State(serverKey = o.getString("key"), netKey = netKey, net = o.optString("net"), phase = WifiHunterRace.Phase.DONE, status = "آخر قياس",
            line = o.optJSONObject("line")?.let { score(it) }, rows = rows, best = rows.firstOrNull(),
            sites = o.optJSONArray("sites")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { x -> x.getString("n") to x.optDouble("m", 0.0) } } }.orEmpty(),
            verdict = WifiHunterMath.Verdict.entries.firstOrNull { it.name == o.optString("v") }, bytes = o.optLong("bytes"), sec = o.optInt("sec"), at = o.optLong("at"))
    }.getOrNull()

    /** سطور «التقرير الكامل» (فاضي = مااتقاسش على الشبكة دي) */
    fun report(ctx: Context, netKey: String): String {
        val s = saved(ctx, netKey) ?: return _state.value.error?.let { "صيّاد الواي فاي: $it" }.orEmpty()
        return "--- صيّاد الواي فاي ---\n${say(s.verdict)}\nقبل ${ComboLife.fmt(maxOf(System.currentTimeMillis() - s.at, 60_000L))} · ${s.sec} ثانية · ${s.bytes / 1_000_000} ميغابايت · " +
            "الخط ${f1(s.line?.mbps ?: 0.0)} Mbps (${s.sites.joinToString(" · ") { "${it.first} ${f1(it.second)}" }})\n" +
            s.rows.take(8).joinToString("\n") { "• ${it.way.label}: ${f1(it.mbps)} Mbps · ${it.respMs.toInt()} ms · مرحلة ${it.stage}" }
    }

    /**
     * أسرع طريق متقاس على الشبكة دي لنفس خادم [chosen]، أو null (مش واي فاي، أو مفيش قياس حديث، أو الاختيار التلقائي مقفول).
     * رقمه (id) = رقم الطريقة الأساس في المحفوظات، فالنجاح والفشل بيتسجّلوا عليها.
     */
    fun forConnect(ctx: Context, netKey: String, chosen: ServerProfile): ServerProfile? {
        if (!handles(netKey) || !auto(ctx)) return null
        val s = saved(ctx, netKey) ?: return null
        if (sp(ctx).getLong("p_$netKey", 0) > s.at) return null
        val best = s.best ?: return null
        if (System.currentTimeMillis() - s.at > FRESH_MS || ConnectionHunter.serverKeyFor(ctx, chosen.id) != s.serverKey) return null
        val p = WifiHunterPlan.of(best.way.id, bases(ctx.applicationContext, s.serverKey))?.profile ?: return null
        AppLog.i(TAG, "أسرع طريق على هذه الشبكة: ${best.way.label} (${f1(best.mbps)} Mbps)")
        return p
    }

    /** الأسرع مافتحش وطريق غيره فتح على نفس الشبكة: المرة الجاية نبدأ باللي بعده لو قريب منه، وإلا القياس ده بطل */
    fun failed(ctx: Context, netKey: String, p: ServerProfile) {
        val s = saved(ctx, netKey) ?: return
        // اللي وقع ممكن يكون «أول طريق فتح» والقياس لسه شغّال ← الفايز المحفوظ مالوش ذنب
        if (s.best?.let { WifiHunterPlan.of(it.way.id, bases(ctx.applicationContext, s.serverKey)) }?.profile != p) return
        val next = s.rows.getOrNull(1)?.takeIf { it.stage == 3 && it.pageMs <= s.rows[0].pageMs * 2 }
        AppLog.w(TAG, "${s.best?.way?.label} لم يفتح — " + (next?.let { "التالي: ${it.way.label}" } ?: "يلزم قياس جديد على هذه الشبكة"))
        if (next == null) sp(ctx).edit().remove("r_$netKey").apply() else save(ctx, s.copy(rows = s.rows.drop(1), best = next))
    }

    /** يتصل بأسرع طريق. متصل بغيره؟ يفصل ويرجع. false = إذن الـ VPN لسه مااتاخدش */
    fun connect(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val s = _state.value.takeIf { it.best != null && !it.running } ?: saved(app, NetworkMemory.current(app).first) ?: return false
        val p = s.best?.let { WifiHunterPlan.of(it.way.id, bases(app, s.serverKey)) }?.profile ?: return false
        if (VpnService.prepare(app) != null) return false
        ProfileStore.get(app).pin(null)   // 2.99.54: «اتصل بأسرع طريق» = المستخدم ساب التثبيت
        sp(app).edit().remove("p_${s.netKey}").apply()
        launchVpn(app, p)
        return true
    }

    /** الفرق اللي يستاهل نقطع اتصال شغّال ثانيتين عشانه */
    private const val WORTH = 1.3

    private fun launchVpn(app: Context, p: ServerProfile) {
        if (VpnService.prepare(app) != null || ProfileStore.get(app).pinnedId.value != null) return
        // من غيره الشاشة الرئيسية مالهاش طريقة حالية، فزرارها مابيعرفش إننا متصلين
        ProfileStore.get(app).let { if (it.active == null && it.get(p.id) != null) it.setActive(p.id) }
        scope.launch {
            val st = VpnStateHolder.status
            if (st.value == VpnStatus.CONNECTED || st.value == VpnStatus.CONNECTING) {
                app.startService(Intent(app, SshVpnService::class.java).setAction(SshVpnService.ACTION_DISCONNECT))
                repeat(20) { if (st.value != VpnStatus.DISCONNECTED) delay(250) }
                delay(500)
            }
            val i = Intent(app, SshVpnService::class.java).setAction(SshVpnService.ACTION_CONNECT).putExtra("profileJson", p.toJson().toString()).putExtra(SshVpnService.EXTRA_BY, SshVpnService.BY_WIFI)
            runCatching { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(i) else app.startService(i) }
                .onFailure { AppLog.w(TAG, "تعذّر بدء الاتصال", it) }
        }
    }

    private fun notifyDone(app: Context, s: State) = runCatching {
        val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return@runCatching
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            nm.createNotificationChannel(android.app.NotificationChannel("hunter", "Hunter", android.app.NotificationManager.IMPORTANCE_LOW))
        val tap = android.app.PendingIntent.getActivity(app, 9, Intent(app, com.redteam.snitunnel.MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) android.app.Notification.Builder(app, "hunter")
            else @Suppress("DEPRECATION") android.app.Notification.Builder(app)
        val text = say(s.verdict)
        nm.notify(4713, b.setContentTitle("أسرع طريق: ${s.best?.way?.label.orEmpty()}").setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentIntent(tap).setAutoCancel(true).build())
    }
}
