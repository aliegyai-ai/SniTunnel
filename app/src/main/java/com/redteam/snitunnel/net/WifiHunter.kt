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
 * 2.99.56 (problems.md #113): «Hysteria2 وAmneziaWG فقط»، وعمق البحث ([Depth])، واحتياطي من الطرق اللي وصلت 5 Mbps ([WifiHunterBrain]).
 * النتيجة بتتحفظ لكل شبكة واي فاي لوحدها، والاتصال عليها بيبدأ بأسرع طريق ([forConnect]). بيشتغل لما علي يدوس بس.
 */
object WifiHunter {
    private const val TAG = "WifiHunter"
    /** النتيجة القديمة مابتتستخدمش في الاتصال (المشغّل بيغيّر سياسته) */
    private const val FRESH_MS = 14L * 24 * 3600_000
    /** شبكة واي فاي طلعت بتحجب: اليوم ده صيّاد الحجب هو اللي يشتغل عليها على طول */
    private const val BLOCKED_MS = 24 * 3600_000L
    private const val KNOWN = 4
    /** الطريق المقبول اللي مااتقاسش تاني بيفضل احتياطي أسبوع */
    private const val KEEP_MS = 7 * 24 * 3600_000L
    private const val MAX_SAVED = 80
    private const val QUICK_BYTES = 40_000_000L
    /** أقل من كده مايكفيش قياس محترم */
    private const val MIN_BYTES = 25_000_000L

    /**
     * عمق البحث — اختيار المستخدم. [NORMAL] محسوب من حد اليوم ([HuntRings.DAY_BUDGET])؛ التانيين هو اللي طلبهم وعارف
     * استهلاكهم، فليهم حدهم. [patience] = كام محاولة من غير ولا طريق مقبول قبل ما نقول مفيش.
     */
    enum class Depth(val bytes: Long, val min: Int, val goal: Int, val patience: Int) {
        NORMAL(WifiHunterRace.MAX_BYTES, 3, 6, 12), DEEP(300_000_000, 8, 20, 60), MAX(1_000_000_000, 30, 60, 200)
    }

    data class State(
        val running: Boolean = false, val serverKey: String = "", val netKey: String = "", val net: String = "",
        val phase: WifiHunterRace.Phase = WifiHunterRace.Phase.LINE, val status: String = "", val done: Int = 0, val of: Int = 0,
        /** الخط من غير نفق، وسرعته من كل موقع: (الاسم، Mbps) */
        val line: WifiScore? = null, val sites: List<Pair<String, Double>> = emptyList(),
        /** الأسرع الأول */
        val rows: List<WifiScore> = emptyList(), val best: WifiScore? = null, val verdict: WifiHunterMath.Verdict? = null,
        val bytes: Long = 0, val sec: Int = 0, val at: Long = 0, val error: String? = null,
        /** «Hysteria2 وAmneziaWG فقط» · العمق (null = من غير مرحلة الاحتياطي) · كام طريق اتجرّب · أحسن طريق من نوع تاني لو ولا واحد عدّى */
        val udpOnly: Boolean = false, val depth: Depth? = null, val tried: Int = 0, val control: WifiScore? = null,
        /** AmneziaWG مااتقاسش لأن النفق الحالي شغّال عليه */
        val noAwg: Boolean = false, val quitting: Boolean = false
    ) {
        /** اللي وصلوا 5 Mbps */
        val accepted: Int get() = rows.count { it.accepted }

        /** 0..1 على كل المراحل */
        val progress: Float get() {
            val x = done.toFloat() / maxOf(of, 1)
            if (phase == WifiHunterRace.Phase.MORE) return depth?.let { d -> 0.4f + 0.6f * maxOf(x, bytes.toFloat() / d.bytes, sec / (d.min * 60f)).coerceAtMost(1f) } ?: 1f
            return (if (depth != null && phase != WifiHunterRace.Phase.DONE) 0.4f else 1f) * when (phase) {
                WifiHunterRace.Phase.LINE -> 0.02f
                WifiHunterRace.Phase.SCREEN -> 0.05f + 0.5f * x
                WifiHunterRace.Phase.SEMI -> 0.55f + 0.2f * x
                WifiHunterRace.Phase.FINAL -> 0.75f + 0.25f * x
                else -> 1f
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
    /** آخر اختيار في القسم: «Hysteria2 وAmneziaWG فقط»؟ (العمق مابيتحفظش: 1000 ميغابايت مايتصرفوش بدوسة قديمة) */
    fun udpOnly(ctx: Context) = sp(ctx).getBoolean("udp_only", false)
    fun setUdpOnly(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("udp_only", on).apply()
    /** AmneziaWG مش هيدخل القياس دلوقتي؟ (النفق الشغّال بنفس مفتاحه) */
    fun awgInUse() = onAwg()
    /** المستخدم اختار طريقة بإيده على الشبكة دي: كلمته بتمشي على «أسرع طريق» لحد قياس جديد أو «اتصل بأسرع طريق» */
    fun userPicked(ctx: Context) { sp(ctx).edit().remove(PIN).apply(); NetworkMemory.current(ctx).first.let { if (handles(it)) sp(ctx).edit().putLong("p_$it", System.currentTimeMillis()).apply() } }
    /** صيّاد الحجب لقى إن الخادم نفسه هو الواقف ← الشبكة دي مابتحجبش، ومانفتكرش إنها كده 24 ساعة */
    fun notBlocked(ctx: Context, netKey: String) { if (sp(ctx).contains("b_$netKey")) sp(ctx).edit().remove("b_$netKey").apply() }

    /** الطريقة اللي الصيّاد نفسه ثبّتها («Hysteria2 وAmneziaWG فقط»): دي بس اللي بنغيّر اسمها ومنفذها حسب الشبكة ([variants]) */
    private const val PIN = "pin"
    @Volatile private var quitAt = 0L

    /** في مرحلة الاحتياطي: بيخلّص القياس الحالي ويحفظ اللي لقاه. قبلها (مفيش نتيجة لسه) بيقف على طول */
    fun stop() {
        val s = _state.value
        if (s.running && s.phase == WifiHunterRace.Phase.MORE && isRunning() && (quitAt == 0L || System.currentTimeMillis() - quitAt < 12_000)) {
            if (quitAt == 0L) quitAt = System.currentTimeMillis()
            _state.value = s.copy(quitting = true, status = "جارٍ حفظ ما وُجد…"); return
        }
        job?.cancel(); job = null
        meter?.stop()
        _state.value = _state.value.copy(running = false, status = "توقّف")
    }

    private class Ask(val quick: Boolean, val connect: Boolean, val depth: Depth, val udpOnly: Boolean)

    /**
     * [quick]: أحسن الطرق المحفوظة بس (حوالي 25 ثانية). [connect]: لو مش متصل، اتصل بالفايز على طول.
     * [udpOnly] = Hysteria2 وAmneziaWG بس، والفايز (لو وصل 5 Mbps) بيتوصّل بيه ويتثبّت 📌
     */
    @JvmOverloads
    fun start(ctx: Context, serverKey: String, quick: Boolean = false, connect: Boolean = false, depth: Depth = Depth.NORMAL, udpOnly: Boolean = false) {
        if (isRunning()) return
        val app = ctx.applicationContext
        ServerTester.appContext = app
        ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val (netKey, net) = NetworkMemory.current(app)
        quitAt = 0
        _state.value = State(running = true, serverKey = serverKey, netKey = netKey, net = net, status = "جارٍ التجهيز…", udpOnly = udpOnly)
        job = scope.launch {
            try { if (!hunt(app, serverKey, netKey, net, Ask(quick, connect, depth, udpOnly))) handOff(app, serverKey, connect) }
            catch (e: CancellationException) { throw e }
            catch (_: NetChanged) {
                val s = _state.value
                val kept = s.phase == WifiHunterRace.Phase.MORE && s.accepted > 0
                if (kept) save(app, s.copy(at = System.currentTimeMillis()))
                fail("تغيّرت الشبكة أثناء القياس." + if (kept) " حُفظت الطرق التي وُجدت." else " أعد البحث على الشبكة الجديدة.")
            }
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
    private suspend fun hunt(app: Context, serverKey: String, netKey: String, net: String, ask: Ask): Boolean {
        val connect = ask.connect; val udpOnly = ask.udpOnly
        // العميق اختيار صريح بحدّه هو؛ العادي من حد اليوم
        val room = if (ask.depth == Depth.NORMAL) HuntRings.DAY_BUDGET - HuntRings.spentToday(app, netKey) else ask.depth.bytes
        // عاوز يتصل، مش يقيس: المحفوظ كفاية
        if (room < MIN_BYTES && connect && saved(app, netKey)?.serverKey == serverKey && VpnStateHolder.status.value in IDLE) {
            AppLog.i(TAG, "بلغ القياس حد اليوم — الاتصال بأسرع طريق محفوظ")
            _state.value = saved(app, netKey) ?: State()
            if (ProfileStore.get(app).pinnedId.value == null) connect(app); return true
        }
        if (room < MIN_BYTES) return true.also { fail("بلغ القياس على $net حد ${HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت لهذا اليوم. يُستأنف غداً، أو اختر البحث العميق الآن.") }
        // النفق الشغّال نفسه AmneziaWG؟ قياس طريق بنفس المفتاح هيخطف اتصاله من الخادم
        val awgBusy = onAwg()
        val every = bases(app, serverKey).filter { !(awgBusy && it.protocol.isAwg) }
        val bases = if (udpOnly) every.filter { it.protocol.isHysteria || it.protocol.isAwg } else every
        val old = saved(app, netKey)?.takeIf { it.serverKey == serverKey }?.rows.orEmpty()
        val known = old.filter { it.stage == 3 || it.accepted }.mapNotNull { WifiHunterPlan.of(it.way.id, bases) }.take(KNOWN)
        val fast = ask.quick && known.isNotEmpty()
        val ips = cfIps(app, netKey); val mine = HuntRings.mine(app)
        val plan = (known + if (fast) emptyList() else if (udpOnly) WifiHunterPlan.buildUdp(bases, mine.take(6)) else WifiHunterPlan.build(bases, ips, mine.take(4))).distinctBy { it.way.id }
        if (plan.isEmpty()) return true.also { fail(if (udpOnly) "لا يوجد Hysteria2 ولا AmneziaWG متاح للقياس في هذا الخادم الآن." else "لا توجد طريقة تصلح للمقارنة في هذا الخادم. اربط خادمك ثم اجلب الطرق.") }
        // من زر الاتصال: السباق بس — هو عاوز نت دلوقتي، مش يجمّع احتياطي
        val pool = if (fast || connect) emptyList() else WifiHunterPlan.pool(bases, ips, mine.take(12))
        val control = if (!udpOnly) emptyList() else (old.filter { it.accepted }.mapNotNull { WifiHunterPlan.of(it.way.id, every) } + WifiHunterPlan.build(every, ips))
            .filter { it.way.family == WifiHunterPlan.REALITY || it.way.family == WifiHunterPlan.CF }.distinctBy { it.way.family }
        val more = if (pool.isEmpty()) null else WifiHunterRace.Deep(pool.map { it.way }, ask.depth.goal, minOf(ask.depth.bytes, room), ask.depth.min * 60_000L, ask.depth.patience, control.map { it.way })
        _state.value = _state.value.copy(depth = ask.depth.takeIf { more != null }, noAwg = awgBusy)
        AppLog.i(TAG, "بدأ على $net: ${plan.size} طريقاً (${known.size} معروف)" + (if (udpOnly) " — Hysteria2 وAmneziaWG فقط" else "") + (if (fast) " — فحص سريع" else "") +
            (if (more != null) " — ثم احتياطي من ${pool.size} تركيبة (${ask.depth})" else "") + if (awgBusy) " — من غير AmneziaWG (النفق الحالي يستخدمه)" else "")
        val items = ConcurrentHashMap((pool + control + plan).associateBy { it.way.id })
        val lanes = WifiHunterLanes({ p -> p.protocol.isAwg && onAwg() }) { items[it]?.profile }
        var early: String? = null
        val m = WifiHunterMeter(lanes)
        meter = m
        val t0 = m.now()
        var kept = 0
        try {
            val o = WifiHunterRace(m, plan.map { it.way }, known.map { it.way.id }.toSet(),
                cross = { kept -> if (fast) emptyList() else WifiHunterPlan.cross(kept, items.values.toList()).onEach { items[it.way.id] = it }.map { it.way } },
                maxBytes = minOf(if (fast) QUICK_BYTES else WifiHunterRace.MAX_BYTES, room), deep = more, quit = { quitAt > 0 }
            ) { s ->
                if (NetworkMemory.current(app).first != netKey) throw NetChanged()
                // من زر الاتصال: اتصل بأسرع واحد من أول كام طريق فتحوا، والقياس يكمّل والمستخدم شغّال
                if (connect && early == null && VpnStateHolder.status.value in IDLE) firstWay(s.scores)?.let { w -> items[w.way.id]?.let { early = w.way.id; launchVpn(app, it.profile) } }
                show(s, m.used, ((m.now() - t0) / 1000).toInt())
                // بحث نص ساعة ممكن يتقطع (بطارية، النظام قفل التطبيق): اللي اتلقى بيتحفظ أول بأول
                if (s.phase == WifiHunterRace.Phase.MORE) _state.value.let { if (it.accepted >= kept + 5) { kept = it.accepted; save(app, it.copy(at = System.currentTimeMillis())) } }
            }.run()
            if (o.best != null || !fast) { finish(app, o, items, ask, early); return o.best != null || udpOnly }
        } finally { if (meter === m) meter = null; m.stop(); lanes.closeAll(); if (ask.depth == Depth.NORMAL) HuntRings.spend(app, netKey, m.used) }
        return hunt(app, serverKey, netKey, net, Ask(false, connect, ask.depth, udpOnly))   // المحفوظ كله وقع: بحث كامل
    }

    private fun onAwg() = VpnStateHolder.status.value !in IDLE && VpnStateHolder.message.value.contains("AmneziaWG")
    private val IDLE = setOf(VpnStatus.DISCONNECTED, VpnStatus.ERROR)

    /** أول اتصال من الزر: الأسرع من أول [EARLY] طرق فتحوا (مش AmneziaWG: لسه هنقيسه، ونسختين بنفس المفتاح بيقطعوا بعض) */
    internal fun firstWay(l: List<WifiScore>): WifiScore? = l.filter { it.ok && !it.way.solo && it.way.id != WifiScore.LINE }.takeIf { it.size >= EARLY }?.minByOrNull { it.pageMs }
    private const val EARLY = 3

    private fun rank(l: List<WifiScore>, best: WifiScore?) = l.filter { it.ok }
        .sortedWith(compareByDescending<WifiScore> { it.way.id == best?.way?.id }.thenByDescending { it.accepted }.thenByDescending { it.stage }.thenBy { it.pageMs })

    private fun show(s: WifiHunterRace.Step, bytes: Long, sec: Int) {
        val status = when (s.phase) {
            WifiHunterRace.Phase.LINE -> "قياس سرعة الخط من دون نفق…"
            WifiHunterRace.Phase.SCREEN -> "عيّنة صغيرة من كل طريق: ${s.done} من ${s.of}"
            WifiHunterRace.Phase.SEMI -> "قياس أدق لأسرع الطرق: ${s.done} من ${s.of}"
            WifiHunterRace.Phase.FINAL -> "الجولة النهائية: أسرع الطرق أمام الخط المباشر"
            WifiHunterRace.Phase.MORE -> if (quitAt > 0) "جارٍ حفظ ما وُجد…" else "يجمع طرقاً احتياطية سريعة: ${s.done} من ${s.of} · جُرّب ${s.tried}"
            WifiHunterRace.Phase.DONE -> "انتهى القياس"
        }
        _state.value = _state.value.copy(phase = s.phase, status = status, done = s.done, of = s.of, line = s.line.takeIf { it.ok },
            sites = s.sites.map { it.first to it.second.mbps }, rows = rank(s.scores, s.best), best = s.best, bytes = bytes, sec = sec, tried = s.tried)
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

    /** الحكم، وفي «Hysteria2 وAmneziaWG فقط» مفيش تحويل لصيّاد الحجب */
    fun headline(s: State): String = if (s.udpOnly && s.verdict == WifiHunterMath.Verdict.NONE)
        "لم يفتح Hysteria2 ولا AmneziaWG على هذه الشبكة بأي اسم أو منفذ جُرّب." else say(s.verdict)

    /** قاعدة الـ 5 Mbps: كام طريق وصلها، ولو ولا واحد — ليه، من اللي اتقاس بس */
    fun note(s: State): String {
        if (s.at == 0L || s.verdict == null || s.verdict == WifiHunterMath.Verdict.OFFLINE) return ""
        val min = "${WifiHunterMath.GOOD.toInt()} Mbps"
        if (s.accepted > 0) return ""
        val line = maxOf(s.line?.mbps ?: 0.0, s.sites.maxOfOrNull { it.second } ?: 0.0)
        val c = s.control
        return "لم يصل أي طريق إلى $min من ${s.tried} جُرّبت. " + when {
            line > 0 && line < WifiHunterMath.GOOD -> "سرعة الخط المباشر نفسه الآن ${f1(line)} Mbps."
            s.udpOnly && c != null && c.mbps >= WifiHunterMath.GOOD ->
                "وصل ${c.way.family} إلى ${f1(c.mbps)} Mbps في اللحظة نفسها، فالشبكة غالباً تبطئ Hysteria2 وAmneziaWG نفسيهما. اختر «كل الطرق»."
            s.udpOnly && c != null -> "والطرق الأخرى إلى خادمك بطيئة أيضاً، فالمشكلة غالباً بين الشبكة والخادم أو في الخادم نفسه."
            line > 0 -> "سرعة الخط المباشر ${f1(line)} Mbps، فالبطء في الطريق إلى خادمك."
            else -> ""
        }
    }

    private fun f1(x: Double) = "%.1f".format(Locale.US, x)

    private fun finish(app: Context, o: WifiHunterRace.Outcome, items: Map<String, WifiItem>, ask: Ask, early: String?) {
        val connect = ask.connect
        val s = _state.value.copy(running = false, phase = WifiHunterRace.Phase.DONE, status = "انتهى القياس", line = o.line.takeIf { it.ok },
            rows = rank(o.scores, o.best), best = o.best, verdict = o.verdict, bytes = o.bytes, sec = (o.ms / 1000).toInt(), at = System.currentTimeMillis(),
            tried = o.tried, control = o.control, quitting = false)
        if (o.best == null && o.line.ok && !s.udpOnly) sp(app).edit().putLong("b_${s.netKey}", s.at).apply()
        _state.value = s
        AppLog.i(TAG, "انتهى على ${s.net}: ${o.verdict} · الخط ${f1(o.line.mbps)} Mbps · ${s.sec} ثانية · ${o.bytes / 1_000_000} MB · ${o.tried} طريقاً، ${s.accepted} مقبول · " + (o.control?.let { "نوع آخر: ${it.way.label} ${f1(it.mbps)} · " } ?: "") +
            s.rows.take(6).joinToString(" | ") { "${it.way.label} ${f1(it.mbps)}" })
        val best = o.best ?: return
        save(app, s, o.scores.map { it.way.id }.toSet())
        saved(app, s.netKey)?.let { _state.value = s.copy(rows = it.rows) }   // ومعاهم الاحتياطي اللي من قياسات قبل كده
        items[best.way.id]?.let { TriedMethods.recordNew(app, it.profile, s.netKey, s.net, "الواي فاي") }
        notifyDone(app, s)
        if (s.udpOnly) {
            // هو طلب الاتنين دول بالذات: أسرعهم يتوصّل ويتثبّت. أبطأ من 5؟ القرار ليه («اتصل بأسرع طريق»)
            if (best.accepted) items[best.way.id]?.let { use(app, s.netKey, it.profile, pin = true) }
            return
        }
        // داس «اتصال»، فبيتصل مهما كان الحكم. متصل من بدري بغيره؟ يتنقل لو الفرق يستاهل قطع ثانيتين، ولو فصل بإيده بنسيبه
        val st = VpnStateHolder.status.value
        val now = o.scores.firstOrNull { it.way.id == early }?.takeIf { it.ok }?.mbps ?: 0.0
        if (connect && ProfileStore.get(app).pinnedId.value == null && (if (early == null || st == VpnStatus.ERROR) st in IDLE else st == VpnStatus.CONNECTED && early != best.way.id && best.mbps >= now * WORTH)) connect(app)
    }

    // ---------- الحفظ: كل شبكة واي فاي ليها نتيجتها. أسماء وأرقام بس، والمفاتيح بتتاخد من الطرق المحفوظة وقت الاتصال ----------

    private fun json(s: WifiScore) = JSONObject().put("id", s.way.id).put("f", s.way.family).put("s", s.way.site).put("p", s.way.port).put("l", s.way.label)
        .put("st", s.stage).put("m", s.mbps).put("r", s.respMs).put("b", s.loadMs).put("u", s.upMbps).put("t", s.at).put("x", s.fails)

    private fun score(o: JSONObject) = WifiScore(WifiWay(o.getString("id"), o.getString("f"), o.optString("s"), o.optInt("p"), o.optString("l")),
        o.optInt("st"), o.optDouble("m", 0.0), o.optDouble("r", 0.0), o.optDouble("b", 0.0), o.optDouble("u", 0.0), at = o.optLong("t"), fails = o.optInt("x"))

    /** الجديد الأول، وبعده المقبول من قبل كده اللي مااتجرّبش المرة دي ([tested] = كل اللي اتجرّب، حتى اللي وقع) */
    private fun save(ctx: Context, s: State, tested: Set<String> = s.rows.map { it.way.id }.toSet()) {
        val before = saved(ctx, s.netKey)?.takeIf { it.serverKey == s.serverKey }?.rows.orEmpty()
        store(ctx, s.copy(rows = merge(s.rows, before, tested, s.at)))
    }

    internal fun merge(now: List<WifiScore>, before: List<WifiScore>, tested: Set<String>, at: Long): List<WifiScore> {
        val fresh = now.map { it.copy(at = at, fails = 0) }
        val good = fresh.filterIndexed { i, r -> i == 0 || r.accepted }
        val keep = before.filter { it.accepted && it.way.id !in tested && at - it.at in 0..KEEP_MS }
        // القديم اتقاس في وقت تاني، فبيجي بعد الجديد. واللي مش مقبول كام واحد بس للمقارنة
        return (good + keep).take(MAX_SAVED) + (fresh - good.toSet()).take(6)
    }

    private fun store(ctx: Context, s: State) {
        val o = JSONObject().put("at", s.at).put("key", s.serverKey).put("net", s.net).put("v", s.verdict?.name).put("bytes", s.bytes).put("sec", s.sec)
            .put("udp", s.udpOnly).put("n", s.tried)
            .put("rows", JSONArray().also { a -> s.rows.forEach { a.put(json(it)) } })
            .put("sites", JSONArray().also { a -> s.sites.forEach { a.put(JSONObject().put("n", it.first).put("m", it.second)) } })
        s.line?.let { o.put("line", json(it)) }
        s.control?.let { o.put("ctl", json(it)) }
        sp(ctx).edit().putString("r_${s.netKey}", o.toString()).remove("b_${s.netKey}").apply()
    }

    /** آخر نتيجة على الشبكة دي (أول صف = الفايز) */
    fun saved(ctx: Context, netKey: String): State? = runCatching {
        val o = JSONObject(sp(ctx).getString("r_$netKey", null) ?: return null)
        val rows = o.getJSONArray("rows").let { a -> (0 until a.length()).map { score(a.getJSONObject(it)) } }.map { if (it.at > 0) it else it.copy(at = o.optLong("at")) }
        State(serverKey = o.getString("key"), netKey = netKey, net = o.optString("net"), phase = WifiHunterRace.Phase.DONE, status = "آخر قياس",
            line = o.optJSONObject("line")?.let { score(it) }, rows = rows, best = rows.firstOrNull(),
            sites = o.optJSONArray("sites")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { x -> x.getString("n") to x.optDouble("m", 0.0) } } }.orEmpty(),
            verdict = WifiHunterMath.Verdict.entries.firstOrNull { it.name == o.optString("v") }, bytes = o.optLong("bytes"), sec = o.optInt("sec"), at = o.optLong("at"),
            udpOnly = o.optBoolean("udp"), tried = o.optInt("n"), control = o.optJSONObject("ctl")?.let { score(it) })
    }.getOrNull()

    /** سطور «التقرير الكامل» (فاضي = مااتقاسش على الشبكة دي) */
    fun report(ctx: Context, netKey: String): String {
        val s = saved(ctx, netKey) ?: return _state.value.error?.let { "صيّاد الواي فاي: $it" }.orEmpty()
        return "--- صيّاد الواي فاي ---\n${headline(s)} ${note(s)}\n" + (if (s.udpOnly) "Hysteria2 وAmneziaWG فقط · " else "") + "جُرّب ${s.tried} · المقبول (5 Mbps فأكثر) ${s.accepted}\nقبل ${ComboLife.fmt(maxOf(System.currentTimeMillis() - s.at, 60_000L))} · ${s.sec} ثانية · ${s.bytes / 1_000_000} ميغابايت · " +
            "الخط ${f1(s.line?.mbps ?: 0.0)} Mbps (${s.sites.joinToString(" · ") { "${it.first} ${f1(it.second)}" }})\n" +
            s.rows.take(8).joinToString("\n") { "• ${it.way.label}: ${f1(it.mbps)} Mbps · ${it.respMs.toInt()} ms · مرحلة ${it.stage}" }
    }

    /** إعدادات الطرق المحفوظة على الشبكة دي بالترتيب اللي نجرّبها بيه وقت الاتصال: الأسرع، وبعده احتياطي مختلف عنه ([WifiHunterMath.backups]) */
    private fun ready(ctx: Context, s: State, n: Int, ok: (ServerProfile) -> Boolean = { true }): List<ServerProfile> {
        if (System.currentTimeMillis() - s.at > FRESH_MS) return emptyList()
        val b = bases(ctx.applicationContext, s.serverKey)
        val rows = s.rows.filter { r -> WifiHunterPlan.of(r.way.id, b)?.let { ok(it.profile) } == true }
        return WifiHunterMath.backups(rows, n).mapNotNull { WifiHunterPlan.of(it.way.id, b)?.profile }
    }

    /**
     * أسرع طريق متقاس على الشبكة دي لنفس خادم [chosen] وبعده [BACKUPS] احتياطي، أو فاضي (مش واي فاي، أو مفيش قياس حديث، أو الاختيار
     * التلقائي مقفول). رقمه (id) = رقم الطريقة الأساس في المحفوظات، فالنجاح والفشل بيتسجّلوا عليها.
     */
    fun forConnect(ctx: Context, netKey: String, chosen: ServerProfile): List<ServerProfile> {
        if (!handles(netKey) || !auto(ctx)) return emptyList()
        val s = saved(ctx, netKey) ?: return emptyList()
        if (sp(ctx).getLong("p_$netKey", 0) > s.at || s.best == null || ConnectionHunter.serverKeyFor(ctx, chosen.id) != s.serverKey) return emptyList()
        return ready(ctx, s, 1 + BACKUPS).also { if (it.isNotEmpty()) AppLog.i(TAG, "أسرع طريق على هذه الشبكة: ${s.best.way.label} (${f1(s.best.mbps)} Mbps) + ${it.size - 1} احتياطي") }
    }
    private const val BACKUPS = 2

    /** الطريقة [p] الصيّاد هو اللي ثبّتها؟ أسماؤها ومنافذها السريعة على الشبكة دي بالترتيب (نفس الطريقة ونفس الخادم). وإلا فاضي */
    fun variants(ctx: Context, netKey: String, p: ServerProfile): List<ServerProfile> {
        if (!handles(netKey) || sp(ctx).getString(PIN, null) != p.id) return emptyList()
        return ready(ctx, saved(ctx, netKey) ?: return emptyList(), 12) { it.id == p.id }
    }

    /**
     * نتيجة محاولات الاتصال على الشبكة دي: [lost] مافتحوش، و[won] هو اللي فتح. الفايز الجديد يبقى الأول، واللي وقع ينزل للآخر (ومرتين = يتشال).
     * مفيش طريق محفوظ نافع؟ القياس كله بطل ← يلزم قياس جديد.
     */
    fun failed(ctx: Context, netKey: String, lost: List<ServerProfile>, won: ServerProfile? = null) {
        if (lost.isEmpty()) return
        val s = saved(ctx, netKey) ?: return
        val b = bases(ctx.applicationContext, s.serverKey)
        val of = s.rows.associate { it.way.id to WifiHunterPlan.of(it.way.id, b)?.profile }
        // اللي وقع ممكن يكون «أول طريق فتح» والقياس لسه شغّال ← المحفوظ مالوش ذنب
        val down = s.rows.filter { of[it.way.id] in lost }
        if (down.isEmpty()) return
        val rows = demote(s.rows, down.map { it.way.id }.toSet(), s.rows.firstOrNull { won != null && of[it.way.id] == won }?.way?.id)
        AppLog.w(TAG, "${down.joinToString("، ") { it.way.label }} لم يفتح — " + (rows.firstOrNull()?.let { "التالي: ${it.way.label}" } ?: "يلزم قياس جديد على هذه الشبكة"))
        if (rows.isEmpty()) sp(ctx).edit().remove("r_$netKey").apply() else store(ctx, s.copy(rows = rows, best = rows[0]))
    }

    internal fun demote(rows: List<WifiScore>, down: Set<String>, won: String?): List<WifiScore> {
        val (bad, good) = rows.partition { it.way.id in down }
        val limit = (bad.firstOrNull()?.pageMs ?: 0.0) * 2
        val next = good.firstOrNull { it.way.id == won } ?: good.firstOrNull { it.accepted || it.stage == 3 && it.pageMs <= limit } ?: return emptyList()
        return listOf(next) + (good - next) + bad.map { it.copy(fails = it.fails + 1) }.filter { it.accepted && it.fails < 2 }
    }

    /** يتصل بأسرع طريق، أو بالطريق [id] من القايمة (وبيبقى هو الأول على الشبكة دي). متصل بغيره؟ يفصل ويرجع. false = إذن الـ VPN لسه مااتاخدش */
    fun connect(ctx: Context, id: String? = null): Boolean {
        val app = ctx.applicationContext
        val s = _state.value.takeIf { it.best != null && !it.running } ?: saved(app, NetworkMemory.current(app).first) ?: return false
        val row = (if (id == null) s.best else s.rows.firstOrNull { it.way.id == id }) ?: return false
        val p = WifiHunterPlan.of(row.way.id, bases(app, s.serverKey))?.profile ?: return false
        if (VpnService.prepare(app) != null) return false
        if (row.way.id != s.best?.way?.id) {
            val t = s.copy(best = row, rows = listOf(row) + s.rows.filter { it.way.id != row.way.id })
            store(app, t); if (_state.value.best != null && !_state.value.running) _state.value = t
        }
        use(app, s.netKey, p, pin = s.udpOnly && (p.protocol.isHysteria || p.protocol.isAwg))
        return true
    }

    /** [pin] = المستخدم عاوز النوع ده بالذات: يتثبّت 📌، وعلى الشبكة دي بيتحاول بأسرع أسمائه ومنافذه ([variants]) */
    private fun use(app: Context, netKey: String, p: ServerProfile, pin: Boolean) {
        if (VpnService.prepare(app) != null) return
        val store = ProfileStore.get(app)
        val fixed = pin && store.get(p.id) != null
        store.pin(if (fixed) p.id else null)   // 2.99.54: «اتصل بأسرع طريق» = المستخدم ساب التثبيت القديم
        sp(app).edit().remove("p_$netKey").apply { if (fixed) putString(PIN, p.id) else remove(PIN) }.apply()
        launchVpn(app, p, pinned = fixed)
    }

    /** الفرق اللي يستاهل نقطع اتصال شغّال ثانيتين عشانه */
    private const val WORTH = 1.3

    private fun launchVpn(app: Context, p: ServerProfile, pinned: Boolean = false) {
        if (VpnService.prepare(app) != null || !pinned && ProfileStore.get(app).pinnedId.value != null) return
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
        val text = listOf(headline(s), note(s), if (s.accepted > 0) "الطرق المقبولة: ${s.accepted}." else "").filter { it.isNotBlank() }.joinToString(" ")
        nm.notify(4713, b.setContentTitle("أسرع طريق: ${s.best?.way?.label.orEmpty()}").setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentIntent(tap).setAutoCancel(true).build())
    }
}
