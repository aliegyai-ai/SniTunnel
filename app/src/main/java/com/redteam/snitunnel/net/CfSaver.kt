package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.CfPolicy.Block
import com.redteam.snitunnel.net.CfPolicy.Cool
import com.redteam.snitunnel.net.CfPolicy.MB
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * وضع «توفير» تلقائي على طرق Cloudflare — problems.md #63 (2.99.11)، #64 (2.99.12+).
 *
 * طرق Cloudflare على داتا فودافون = احتياطي محدود **بيتجدّد**: كل عنوان («مسار») ليه حد مجهول، ولما يخلص بيتقفل
 * (مهلة TCP) مدة وبعدين يرجع. الحسابات كلها في [CfPolicy] (كود صافي مختبَر)، والملف ده بيربطها بالتطبيق:
 *
 * 1. **نموذج المسار:** جاهز ← شغّال ← مستهلك (نقلنا منه قبل الحد) / مقفول (اتقفل فعلاً) ← رجع.
 *    مع كل قفلة بيتسجّل الاستهلاك والوقت ([Block])، ومع كل رجوع مدة القفل ([Cool]).
 * 2. **فحص الرجوع:** المقفول بيتفحص بمحاولة TCP واحدة (حجمها تقريباً صفر) بعد 15 دقيقة، و30، وبعدين كل ساعة.
 *    التطبيق مستثنى من الـ VPN، فالفحص بيخرج على الشبكة مباشرة. أول ما ينجح، العدّاد يرجع صفر والعنوان يرجع للخدمة.
 * 3. **العدّاد بيرجع صفر** لما المسار يرجع من القفل، أو يفضل مااستُعملش مدة قفل كاملة (مش آخر اليوم زي 2.99.11).
 *
 * بيشتغل لوحده مع وسيط Xray (نسخة الـ VPN) لما العنوان من Cloudflare والشبكة داتا — مش واي فاي ولا HTTP/3 ولا Reality.
 */
object CfSaver {
    private const val TAG = "CfSaver"
    private const val PREF = "cf_saver"
    private const val KEY = "j2"   // 2.99.12: شكل جديد — «j» بتاع 2.99.11 بيتساب
    private const val MAX_LANES = 40
    private const val MAX_OBS = 12
    /** فحص تأكيد بعد القفل — مهلة واحدة ممكن تكون إشارة ضعيفة مش حد */
    private const val CONFIRM_MS = 2 * 60_000L

    // ── الحالة المحفوظة لكل شبكة ──
    class LaneSt(
        var name: String = "", var used: Long = 0, var activeMs: Long = 0, var lastUse: Long = 0,
        /** نقلنا منه عند 80% (لسه مااتقفلش) */
        var spentAt: Long = 0,
        /** اتقفل فعلاً (مهلة TCP) — 0 = لأ */
        var blockedAt: Long = 0, var learn: Boolean = false,
        var probes: Int = 0, var nextProbe: Long = 0, var lastFailProbe: Long = 0,
        var experiment: Boolean = false,
        /** 2.99.14: الفحص الأول بعد دقيقتين أكّد القفل — لو نجح وقتها يبقى إغلاق عابر (إشارة ضعيفة) مش حد */
        var confirmed: Boolean = false,
    ) {
        val cooling get() = blockedAt > 0
        fun reset() { used = 0; activeMs = 0; spentAt = 0; blockedAt = 0; learn = false; probes = 0; nextProbe = 0; lastFailProbe = 0; experiment = false; confirmed = false }
    }
    class NetSt {
        val lanes = ConcurrentHashMap<String, LaneSt>()
        val blocks = mutableListOf<Block>()
        val cools = mutableListOf<Cool>()
        var notified = false
        /** 2.99.14: نتيجة آخر تجربة قياس */
        var lastExp = ""
    }
    private val nets = ConcurrentHashMap<String, NetSt>()
    @Volatile private var app: Context? = null

    // ── الجلسة الحالية (وسيط Xray واحد في المرة) ──
    interface Mover {
        /** واحد من [cands] بيوصل للخادم بالطريقة دي؟ يرجّع الأسرع — أو null */
        fun probe(cands: List<String>): String?
        /** الاتصالات الجديدة تروح [ip]. [dropOld] = يقفل اتصالات [old] فوراً (Xray بيعيد فتحها على الجديد) */
        fun moveTo(ip: String, old: String, dropOld: Boolean)
        /** يقفل كل اتصالات [ip] */
        fun drop(ip: String)
    }
    @Volatile var engaged = false; private set
    @Volatile private var net = ""
    @Volatile var currentIp = ""; private set
    @Volatile private var currentSince = 0L
    @Volatile var exhausted = false; private set
    /** عناوين Cloudflare اللي الطريقة الحالية تقدر تستخدمها (من الدفتر) ← الاسم */
    private val names = ConcurrentHashMap<String, String>()
    @Volatile private var mover: Mover? = null
    @Volatile private var session = 0
    private val busy = AtomicBoolean(false)
    @Volatile private var lastEval = 0L
    @Volatile private var lastSave = 0L
    /** 2.99.13: حد التنزيل التلقائي (كيلوبت) — [CfPolicy.adaptiveKbps] */
    @Volatile var adaptive = CfPolicy.CEIL_KBPS; private set
    @Volatile private var lastPlan = 0L
    /** 2.99.13: المسار الجاي اتفحص بدري — (العنوان، الوقت) */
    @Volatile private var warm: Pair<String, Long>? = null
    /** 2.99.14: معدل الاستهلاك الفعلي (كيلوبت، متوسط متحرك) — للتقدير «يكفي كام ساعة» */
    @Volatile var useKbps = 0.0; private set
    @Volatile private var planBytes = 0L
    @Volatile private var expStart = 0L

    fun init(ctx: Context) {
        app = ctx.applicationContext
        runCatching { load(ctx) }.onFailure { AppLog.w(TAG, "بيانات وضع التوفير تالفة — البدء من جديد", it); nets.clear() }
        startProber()
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = sp(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean("on", v).apply()
        AppLog.i(TAG, if (v) "وضع التوفير على طرق Cloudflare: مفعّل (من الاتصال التالي)" else "وضع التوفير على طرق Cloudflare: متوقف")
        if (!v && engaged) disengage(session)
    }

    @Volatile private var netCache = "" ; @Volatile private var netAt = 0L
    private fun netNow(): String {
        val c = app ?: return ""
        val now = System.currentTimeMillis()
        if (now - netAt > 5_000) { netCache = runCatching { NetworkMemory.current(c).first }.getOrDefault(""); netAt = now }
        return netCache
    }
    private fun st(n: String) = nets.getOrPut(n) { NetSt() }

    // ── اللي اتعلّمناه ──
    fun quota(n: String = net): Long = st(n).let { s -> synchronized(s) { CfPolicy.quota(s.blocks.toList()) } }
    fun timeQuota(n: String = net): Long? = st(n).let { s -> synchronized(s) { CfPolicy.timeQuotaMs(s.blocks.toList()) } }
    fun cool(n: String = net): Long = st(n).let { s -> synchronized(s) { CfPolicy.cooldown(s.cools.toList()) } }
    fun trigger(n: String = net): CfPolicy.Trigger = st(n).let { s -> synchronized(s) { CfPolicy.trigger(s.blocks.toList()) } }

    private fun frac(l: LaneSt, n: String = net) = CfPolicy.frac(l.used, l.activeMs, quota(n), timeQuota(n))

    /** العدّاد بيرجع صفر: المستهلك بعد مدة قفل من نقلنا منه، والمستعمل لو فضل مااستُعملش مدة قفل كاملة */
    private fun maintain(n: String, now: Long = System.currentTimeMillis()) {
        val s = st(n); val c = cool(n)
        s.lanes.values.forEach { l ->
            if (l.cooling) return@forEach
            if (l.spentAt > 0 && now - l.spentAt >= c) l.reset()
            else if (l.spentAt == 0L && l.used > 0 && now - l.lastUse >= c) l.reset()
        }
    }

    /** العناوين المستهلكة أو المقفولة على الشبكة الحالية — [CfIps] بيأخّرها (ولو مفيش غيرها بتتجرّب) */
    fun spentNow(): Set<String> {
        val c = app ?: return emptySet()
        if (!enabled(c)) return emptySet()
        val n = netNow(); if (!n.startsWith("cell")) return emptySet()
        maintain(n)
        return st(n).lanes.filter { (_, l) -> l.cooling || l.spentAt > 0 }.keys
    }

    private fun lane(n: String, ip: String) = st(n).lanes.getOrPut(ip) { LaneSt(name = names[ip] ?: "") }

    /** الوسيط بيناديها بعد ما يختار أول عنوان. بترجع رقم الجلسة (0 = الوضع مااشتغلش) — بيدّيه لـ [disengage] */
    fun engage(firstIp: String, candidates: Map<String, String>, m: Mover): Int {
        val ctx = app ?: return 0
        val n = netNow()
        if (!enabled(ctx) || !n.startsWith("cell") || !AddressPool.isCloudflare(firstIp)) {
            if (engaged) disengage(session)
            return 0
        }
        net = n; mover = m
        names.clear(); names.putAll(candidates.filterKeys { AddressPool.isCloudflare(it) })
        names.forEach { (ip, nm) -> st(n).lanes[ip]?.let { if (nm != ip) it.name = nm } }
        maintain(n)
        setCurrent(firstIp)
        exhausted = available().isEmpty() && frac(lane(n, firstIp)) >= CfPolicy.HARD_FRAC
        engaged = true
        onEngaged(ctx)
        AppLog.i(TAG, "وضع التوفير يعمل: ${label(firstIp)} — ${mb(lane(n, firstIp).used)}/${mb(quota())} ميغابايت · " +
            "${available().size} مسار متاح غيره · مدة القفل ${CfPolicy.dur(cool())}")
        return ++session
    }

    private fun setCurrent(ip: String) { currentIp = ip; currentSince = System.currentTimeMillis(); lane(net, ip) }

    private fun onEngaged(ctx: Context) { warm = null; plan(System.currentTimeMillis(), force = true); SpeedLimit.apply(ctx, net) }

    /** حالة كل مسارات الطريقة الحالية للتخطيط — المقفول والمستهلك: باقي قد إيه ويرجع */
    private fun planLanes(now: Long): List<CfPolicy.Lane> {
        val s = st(net); val c = cool()
        return names.keys.filter { !CfIps.isDead(it) || s.lanes[it]?.cooling == true }.map { ip ->
            val l = s.lanes[ip]
            when {
                l == null -> CfPolicy.Lane(0.0)
                l.cooling -> CfPolicy.Lane(frac(l), coolingFor = (c - (now - l.blockedAt)).coerceAtLeast(0))
                l.spentAt > 0 -> CfPolicy.Lane(frac(l), coolingFor = (c - (now - l.spentAt)).coerceAtLeast(0))
                else -> CfPolicy.Lane(frac(l))
            }
        }
    }

    /** 2.99.13: يحسب الحد التلقائي كل 30 ثانية — ولو اتغيّر أكتر من 10% يطبّقه */
    private fun plan(now: Long, force: Boolean = false) {
        if (!force && now - lastPlan < 30_000) return
        val dt = now - lastPlan
        lastPlan = now
        // 2.99.14: متوسط متحرك لمعدل الاستهلاك الفعلي
        if (!force && dt in 1..600_000) {
            val r = planBytes * 8.0 / dt   // بايت/مللي ثانية × 8 = كيلوبت/ث
            useKbps = if (useKbps == 0.0) r else 0.3 * r + 0.7 * useKbps
        }
        planBytes = 0
        checkExperiment(now)
        // مسار مستهلك عدّت عليه مدة قفل ← رجع متاح؛ لو كنا «خلصنا» نرجع للوضع العادي
        maintain(net, now)
        if (exhausted && available().isNotEmpty()) {
            exhausted = false; st(net).notified = false
            AppLog.i(TAG, "عادت مسارات Cloudflare متاحة (${available().size}) — رفع الحد")
            app?.let { SpeedLimit.apply(it, net) }
        }
        val k = CfPolicy.adaptiveKbps(planLanes(now), quota(), cool(), learned = st(net).let { s -> synchronized(s) { s.blocks.isNotEmpty() } })
        val old = adaptive
        adaptive = k
        if (force) return
        if (kotlin.math.abs(k - old) * 10 > old) {
            app?.let { SpeedLimit.apply(it, net) }
            AppLog.i(TAG, "الحد التلقائي: ↓ ${SpeedLimit.chip(k)} ميغابت/ث (كان ${SpeedLimit.chip(old)}) — ليكفي الاحتياطي حتى تعود المسارات")
        }
    }

    fun disengage(token: Int) {
        if (!engaged || token != session) return
        engaged = false; mover = null
        save(force = true)
        app?.let { SpeedLimit.apply(it) }
    }

    /** حد السرعة اللي الوضع بيفرضه دلوقتي (كيلوبت) — 0 = مفيش */
    fun capDownKbps() = if (!engaged || isExperiment()) 0 else if (exhausted) CfPolicy.LAST_KBPS else adaptive
    /** 2.99.13: سرعة الاتصال التقيل (بعد 2 ميجا) — 0 = من غير تنظيم */
    fun bulkKbps() = if (!engaged || isExperiment()) 0 else CfPolicy.bulkKbps(capDownKbps())
    private fun isExperiment() = st(net).lanes[currentIp]?.experiment == true
    fun capUpKbps() = if (!engaged) 0 else CfPolicy.UP_KBPS

    /** مسارات تانية لسه فيها حصة (مش الحالي، مش مستهلكة، مش مقفولة، مش مستبعدة) — الأقل استهلاكاً الأول */
    fun available(): List<String> {
        if (net.isEmpty()) return emptyList()
        val s = st(net)
        return names.keys.filter { ip ->
            if (ip == currentIp || CfIps.isDead(ip)) return@filter false
            val l = s.lanes[ip] ?: return@filter true
            !l.cooling && l.spentAt == 0L && frac(l) < CfPolicy.HARD_FRAC
        }.sortedBy { ip -> s.lanes[ip]?.let { frac(it) } ?: 0.0 }
    }

    /** الوسيط بيناديها مع كل قراءة (الاتجاهين) */
    fun add(ip: String, n: Int) {
        if (!engaged || n <= 0) return
        val l = lane(net, ip)
        val now = System.currentTimeMillis()
        synchronized(l) {
            if (l.lastUse > 0 && now - l.lastUse < 30_000) l.activeMs += now - l.lastUse
            l.lastUse = now; l.used += n
        }
        planBytes += n
        if (now - lastSave > 30_000) save(force = false)
        if (now - lastEval > 2_000) { lastEval = now; evaluate(now) }
    }

    /**
     * القرارات: نقل إجباري عند 80%، وتوزيع بالتساوي (2.99.13)، وتجهيز المسار الجاي بدري، والحد التلقائي —
     * وأي مسار تاني وصل 85% بتتقفل اتصالاته
     */
    private fun evaluate(now: Long) {
        if (busy.get()) return
        val cur = st(net).lanes[currentIp] ?: return
        plan(now)
        if (cur.experiment) return
        st(net).lanes.forEach { (ip, l) ->
            if (ip != currentIp && !l.cooling && l.used > 0 && frac(l) >= CfPolicy.HARD_FRAC + 0.05 && now - l.lastUse < 10_000)
                mover?.let { m -> async { m.drop(ip); AppLog.i(TAG, "${label(ip)} قرّب من حصته — أُغلقت اتصالاته المتبقية") } }
        }
        val cf = frac(cur)
        if (cf < CfPolicy.HARD_FRAC) { evaluateSoft(now, cur); return }
        if (exhausted) return
        val left = available()
        if (left.isEmpty()) { markExhausted(); return }
        val bestOther = st(net).lanes[left.first()]?.let { frac(it) } ?: 0.0
        if (CfPolicy.move(cf, bestOther, now - currentSince) == CfPolicy.Move.HARD) async { moveFrom(currentIp, left, hard = true) }
    }

    /** الأجزاء اللي بتشتغل قبل الـ 80% (2.99.13) */
    private fun evaluateSoft(now: Long, cur: LaneSt) {
        val cf = frac(cur)
        if (exhausted || cf >= CfPolicy.HARD_FRAC) return
        val left = available()
        if (left.isEmpty()) return
        val bestOther = st(net).lanes[left.first()]?.let { frac(it) } ?: 0.0
        val mv = CfPolicy.move(cf, bestOther, now - currentSince)
        if (mv == CfPolicy.Move.LEVEL) {
            async { moveFrom(currentIp, left, hard = false) }
            return
        }
        // تجهيز المسار الجاي: عند 60%، أو لما التوزيع قرّب (الحالي سابق بـ 20% ونص مدة الإقامة عدّت)
        val nearLevel = cf >= bestOther + CfPolicy.LEVEL_STEP * 0.8 && now - currentSince >= CfPolicy.MIN_DWELL_MS / 2
        val w = warm
        if ((cf >= CfPolicy.PREWARM_FRAC || nearLevel) && (w == null || now - w.second > 3 * CfPolicy.MIN || w.first !in left)) {
            val m = mover ?: return
            async {
                val pick = m.probe(left.take(4))
                warm = pick?.let { it to System.currentTimeMillis() }
                if (pick != null) AppLog.i(TAG, "المسار التالي جاهز: ${label(pick)}")
            }
        }
    }

    private fun async(f: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        Thread({ try { f() } catch (e: Exception) { AppLog.w(TAG, "وضع التوفير: خطأ", e) } finally { busy.set(false) } }, "cf-saver")
            .apply { isDaemon = true }.start()
    }

    private fun moveFrom(old: String, left: List<String>, hard: Boolean) {
        val m = mover ?: return
        val l = lane(net, old)
        AppLog.i(TAG, "${label(old)} وصل ${mb(l.used)} من ${mb(quota())} ميغابايت — " +
            (if (hard) "جارٍ الانتقال" else "توزيع الاستهلاك") + " (${left.size} مسار متاح)")
        // المسار المجهّز بدري (لو لسه طازة ومتاح) بيوفّر الفحص ← النقل في لحظة
        val w = warm
        val pick = if (w != null && System.currentTimeMillis() - w.second < 3 * CfPolicy.MIN && w.first in left) w.first else m.probe(left.take(6))
        warm = null
        if (pick == null) {
            AppLog.w(TAG, "لا يصل أي من ${left.size} مسار متاح إلى الخادم الآن")
            markExhausted(); return
        }
        if (hard) l.spentAt = System.currentTimeMillis()
        m.moveTo(pick, old, dropOld = hard)
        setCurrent(pick)
        exhausted = false
        st(net).notified = false
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "✅ مسار جديد: ${label(pick)} — ${mb(lane(net, pick).used)}/${mb(quota())} ميغابايت")
        save(force = true)
    }

    /** الوسيط اتنقل لوحده (عنوان وقع) */
    fun switchedTo(ip: String) {
        if (!engaged) return
        setCurrent(ip)
        exhausted = false
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "مسار جديد (بعد عطل): ${label(ip)} — ${mb(lane(net, ip).used)}/${mb(quota())} ميغابايت")
    }

    private fun markExhausted() {
        if (exhausted) return
        exhausted = true
        save(force = true)
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.w(TAG, "كل مسارات Cloudflare على هذه الشبكة استُهلكت الآن — البقاء على ${label(currentIp)} بسرعة ↓ ${SpeedLimit.chip(CfPolicy.LAST_KBPS)} ميغابت/ث")
        val s = st(net)
        if (!s.notified) { s.notified = true; notifyExhausted() }
    }

    /**
     * من [CfIps.bad] (أول مهلة TCP): العنوان اتقفل. لو استهلكنا عليه ≥ 1 ميجا، ده على الأرجح الحد ← نتعلّم منه.
     * في الحالتين بيبدأ فحص الرجوع.
     */
    fun onTimeout(ip: String) {
        val n = netNow(); if (!n.startsWith("cell")) return
        val s = st(n)
        val l = s.lanes.getOrPut(ip) { LaneSt(name = names[ip] ?: "") }
        if (l.cooling) return
        val now = System.currentTimeMillis()
        l.blockedAt = now; l.probes = 0; l.nextProbe = now + CONFIRM_MS; l.lastFailProbe = 0; l.confirmed = false
        l.learn = l.used >= CfPolicy.LEARN_MIN_BYTES
        if (l.learn) {
            synchronized(s) { s.blocks += Block(l.used, l.activeMs, now); while (s.blocks.size > MAX_OBS) s.blocks.removeAt(0) }
            AppLog.w(TAG, "${label(ip)} أُغلق بعد ${mb(l.used)} ميغابايت و${CfPolicy.dur(l.activeMs)} استعمال${if (l.experiment) " (تجربة القياس)" else ""} — " +
                "الحصة الآن ${mb(quota(n))} ميغابايت لكل مسار · نوع الحد: ${trigger(n).ar} · فحص تأكيد بعد دقيقتين")
        } else AppLog.i(TAG, "${label(ip)} مغلق (استهلاك قليل — ليس الحصة غالباً) — فحص تأكيد بعد دقيقتين")
        if (l.experiment) onExperimentBlocked(ip)
        prune(s)
        save(force = true)
    }

    // ── 2.99.14: تجربة قياس الحد ──
    /**
     * يستهلك المسار الحالي **بنفسه** لحد ما يتقفل (من غير حد وضع التوفير ولا نقل)، فنعرف الحد الحقيقي في جلسة واحدة؛
     * وفحص الرجوع بيقيس مدة القفل بعدها. التمن: المسار ده مقفول مدة قفل. بتقف لوحدها عند 500 ميجا أو 90 دقيقة.
     * بترجع رسالة لو مانفعتش.
     */
    fun startExperiment(): String? {
        if (!engaged) return "التجربة تعمل وأنت متصل بطريقة Cloudflare على بيانات الجوال."
        val l = st(net).lanes[currentIp] ?: return "لا يوجد مسار حالي."
        if (l.experiment) return null
        if (l.cooling) return "المسار الحالي مغلق بالفعل."
        l.experiment = true; expStart = System.currentTimeMillis()
        st(net).lastExp = "بدأت ${hhmm(expStart)} على ${label(currentIp)} (من ${mb(l.used)} ميغابايت)"
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "🧪 بدأت تجربة قياس الحد على ${label(currentIp)} — بلا حد سرعة من وضع التوفير وبلا انتقال حتى يُغلق المسار")
        save(force = true)
        return null
    }

    fun stopExperiment(reason: String = "أوقفها المستخدم") {
        val s = st(net)
        val e = s.lanes.entries.firstOrNull { it.value.experiment } ?: return
        e.value.experiment = false
        s.lastExp = "توقفت (${reason}) بعد ${mb(e.value.used)} ميغابايت و${CfPolicy.dur(e.value.activeMs)} استعمال دون أن يُغلق ${label(e.key)} — الحد أكبر من ذلك"
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "🧪 ${s.lastExp}")
        save(force = true)
    }

    fun experimentRunning() = engaged && isExperiment()

    private fun checkExperiment(now: Long) {
        val l = st(net).lanes[currentIp] ?: return
        if (!l.experiment) return
        if (l.used >= 500 * MB) stopExperiment("وصلت 500 ميغابايت")
        else if (expStart > 0 && now - expStart >= 90 * CfPolicy.MIN) stopExperiment("مرّت 90 دقيقة")
    }

    private fun onExperimentBlocked(ip: String) {
        val s = st(netNow())
        val l = s.lanes[ip] ?: return
        l.experiment = false
        s.lastExp = "${label(ip)} أُغلق بعد ${mb(l.used)} ميغابايت و${CfPolicy.dur(l.activeMs)} استعمال (الساعة ${hhmm(System.currentTimeMillis())}) — فحص الرجوع سيقيس مدة القفل"
        app?.let { SpeedLimit.apply(it, net) }
        notify("وضع التوفير: انتهت تجربة القياس", s.lastExp, 4713)
    }

    private fun hhmm(t: Long) = java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(t))

    private fun prune(s: NetSt) {
        if (s.lanes.size <= MAX_LANES) return
        s.lanes.entries.filter { !it.value.cooling }.sortedBy { it.value.lastUse }.take(s.lanes.size - MAX_LANES).forEach { s.lanes.remove(it.key) }
    }

    // ── فحص الرجوع ──
    private val proberStarted = AtomicBoolean(false)
    private fun startProber() {
        if (!proberStarted.compareAndSet(false, true)) return
        Thread({
            while (true) {
                try { Thread.sleep(60_000); probeDue() } catch (_: InterruptedException) { return@Thread } catch (e: Exception) { AppLog.w(TAG, "فحص الرجوع: خطأ", e) }
            }
        }, "cf-saver-probe").apply { isDaemon = true }.start()
    }

    private fun probeDue() {
        val c = app ?: return
        if (!enabled(c)) return
        val n = netNow(); if (!n.startsWith("cell")) return
        val s = nets[n] ?: return
        val now = System.currentTimeMillis()
        val due = s.lanes.entries.filter { it.value.cooling && it.value.nextProbe <= now }.sortedBy { it.value.nextProbe }.take(4)
        if (due.isEmpty()) return
        var changed = false
        for ((ip, l) in due) {
            val ok = tcpProbe(ip)
            val t = System.currentTimeMillis()
            if (netNow() != n) break   // الشبكة اتغيّرت وسط الفحص — النتيجة مش للشبكة دي
            if (ok && !l.confirmed) {
                // رجع في فحص التأكيد ← إغلاق عابر: مايتحسبش حد
                if (l.learn) synchronized(s) { s.blocks.removeAll { it.at == l.blockedAt } }
                AppLog.i(TAG, "${label(ip)} عاد خلال دقيقتين — إغلاق عابر (إشارة أو شبكة)، لم يُحسب حداً")
                val keepUsed = l.used; val keepActive = l.activeMs; val exp = l.experiment
                l.reset(); l.used = keepUsed; l.activeMs = keepActive; l.experiment = exp
                CfIps.ok(ip)
                changed = true
                continue
            }
            if (!ok && !l.confirmed) {
                l.confirmed = true; l.lastFailProbe = t
                l.nextProbe = l.blockedAt + CfPolicy.probeDelay(0)
                changed = true
                continue
            }
            if (ok) {
                val away = t - l.blockedAt
                if (l.learn) synchronized(s) {
                    s.cools += Cool(lowMs = (if (l.lastFailProbe > 0) l.lastFailProbe else l.blockedAt) - l.blockedAt, highMs = away)
                    while (s.cools.size > MAX_OBS) s.cools.removeAt(0)
                }
                AppLog.i(TAG, "✅ ${label(ip)} رجع بعد ${CfPolicy.dur(away)}" + if (l.learn) " — مدة القفل المُقدّرة الآن ${CfPolicy.dur(cool(n))}" else "")
                l.reset()
                CfIps.ok(ip)
                s.notified = false
                if (engaged && exhausted && n == net && names.containsKey(ip)) { exhausted = false; SpeedLimit.apply(c, net) }
            } else {
                l.lastFailProbe = t; l.probes++
                l.nextProbe = t + CfPolicy.probeDelay(l.probes)
            }
            changed = true
        }
        if (changed) save(force = true)
    }

    /** محاولة TCP واحدة (من غير بيانات) — التطبيق مستثنى من الـ VPN فبتخرج على الشبكة مباشرة */
    private fun tcpProbe(ip: String): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(ip, 443), 5_000) }; true
    }.getOrDefault(false)

    // ── العرض ──
    private fun label(ip: String): String {
        val nm = names[ip]?.takeIf { it != ip } ?: nets[net]?.lanes?.get(ip)?.name?.takeIf { it.isNotBlank() && it != ip }
        return nm?.let { "$it ($ip)" } ?: ip
    }
    private fun shortName(ip: String) = (names[ip]?.takeIf { it != ip } ?: st(net).lanes[ip]?.name?.takeIf { it.isNotBlank() })
        ?.removePrefix("www.")?.substringBefore('.') ?: ip
    fun mb(b: Long): String = if (b < 10 * MB) String.format(Locale.US, "%.1f", b / MB.toDouble()) else "${b / MB}"

    /** 2.99.14: «يكفي 2.5 ساعة» / «مستدام» / null لو مفيش بيانات كفاية */
    fun etaText(): String? {
        if (!engaged) return null
        if (isExperiment()) return "تجربة القياس جارية"
        if (useKbps <= 0.0) return null
        val eta = CfPolicy.etaMs(planLanes(System.currentTimeMillis()), quota(), cool(), useKbps) ?: return "مستدام بهذا الاستهلاك"
        return "يكفي ${CfPolicy.dur(eta)} بهذا الاستهلاك"
    }

    /** سطر للرئيسية وهو متصل: «توفير · speedtest · 12/20 ميغابايت · 4 مسارات متاحة» — فاضي لو الوضع مش شغّال */
    fun homeLine(): String {
        if (!engaged || currentIp.isEmpty()) return ""
        val left = available().size
        return "توفير · ${shortName(currentIp)} · ${mb(lane(net, currentIp).used)}/${mb(quota())} ميغابايت · " +
            (if (exhausted) "انتهت المسارات مؤقتاً" else "$left ${if (left == 1) "مسار" else "مسارات"} متاحة") +
            (etaText()?.let { " · $it" } ?: "")
    }

    // ── 2.99.14: لشاشة «مسارات Cloudflare» ──
    enum class State(val ar: String) { CURRENT("الحالي"), READY("جاهز"), SPENT("مستهلك"), COOLING("مغلق"), EXPERIMENT("تجربة") }
    data class LaneView(val ip: String, val name: String, val usedMb: String, val frac: Double, val state: State, val detail: String)
    data class View(
        val enabled: Boolean, val engaged: Boolean, val net: String, val quotaMb: String, val timeQuota: String?, val trigger: String,
        val cool: String, val coolLearned: Boolean, val blocks: Int, val capKbps: Int, val sustainKbps: Int, val useKbps: Int,
        val eta: String?, val exhausted: Boolean, val experiment: Boolean, val lastExp: String, val lanes: List<LaneView>,
    )

    fun view(): View? {
        val c = app ?: return null
        val n = if (engaged) net else netNow()
        val s = nets[n] ?: NetSt()
        val now = System.currentTimeMillis()
        val q = quota(n); val tq = timeQuota(n); val co = cool(n)
        val ips = if (engaged) names.keys.toList() else s.lanes.keys.toList()
        val lanes = ips.map { ip ->
            val l = s.lanes[ip] ?: LaneSt()
            val f = CfPolicy.frac(l.used, l.activeMs, q, tq)
            val (state, detail) = when {
                l.experiment -> State.EXPERIMENT to "بلا حد حتى يُغلق"
                l.cooling -> State.COOLING to ("منذ ${CfPolicy.dur(now - l.blockedAt)} · الفحص التالي بعد ${CfPolicy.dur((l.nextProbe - now).coerceAtLeast(0))}" +
                    " · يعود بعد نحو ${CfPolicy.dur((co - (now - l.blockedAt)).coerceAtLeast(CfPolicy.MIN))}")
                engaged && ip == currentIp -> State.CURRENT to "منذ ${CfPolicy.dur(now - currentSince)}"
                l.spentAt > 0 -> State.SPENT to "يعود بعد نحو ${CfPolicy.dur((co - (now - l.spentAt)).coerceAtLeast(CfPolicy.MIN))}"
                CfIps.isDead(ip) -> State.COOLING to "مستبعد على هذه الشبكة"
                else -> State.READY to if (l.lastUse > 0) "آخر استعمال منذ ${CfPolicy.dur(now - l.lastUse)}" else "لم يُستعمل"
            }
            LaneView(ip, names[ip]?.takeIf { it != ip } ?: l.name.ifBlank { ip }, mb(l.used), f, state, detail)
        }.sortedWith(compareBy({ it.state.ordinal }, { -it.frac }))
        val bl = synchronized(s) { s.blocks.size }; val cl = synchronized(s) { s.cools.isNotEmpty() }
        return View(enabled(c), engaged, n, mb(q), tq?.let { CfPolicy.dur(it) }, trigger(n).ar, CfPolicy.dur(co), cl, bl,
            capDownKbps(), CfPolicy.sustainableKbps(lanes.size, q, co), useKbps.toInt(), etaText(), exhausted, experimentRunning(), s.lastExp, lanes)
    }

    /** للتقرير الشامل */
    fun summary(): String? {
        val c = app ?: return null
        val n = netNow()
        val s = nets[n]
        val head = (if (enabled(c)) "مفعّل" else "متوقف من الإعدادات") + (if (engaged) " · يعمل الآن على ${label(currentIp)}" else "")
        if (s == null) return "$head · لا بيانات على هذه الشبكة بعد"
        val bl = synchronized(s) { s.blocks.toList() }; val co = synchronized(s) { s.cools.toList() }
        val lines = mutableListOf(head)
        lines += "الحصة لكل مسار: ${mb(quota(n))} ميغابايت" + (timeQuota(n)?.let { " أو ${CfPolicy.dur(it)} استعمال" } ?: "") +
            " · نوع الحد: ${trigger(n).ar} · مدة القفل: ${CfPolicy.dur(cool(n))}" + if (co.isEmpty()) " (افتراضية)" else ""
        lines += if (bl.isEmpty()) "الحدود المُلاحَظة: لا شيء بعد"
            else "الحدود المُلاحَظة (${bl.size}): " + bl.takeLast(6).joinToString(" · ") { "${mb(it.bytes)} ميغابايت/${CfPolicy.dur(it.activeMs)}" }
        if (engaged) lines += "الآن: الحد ↓ ${SpeedLimit.chip(capDownKbps())} ميغابت/ث · الاستهلاك الفعلي ${SpeedLimit.chip(useKbps.toInt())} · " +
            "المستدام ${SpeedLimit.chip(CfPolicy.sustainableKbps(names.size, quota(n), cool(n)))}" + (etaText()?.let { " · $it" } ?: "")
        if (s.lastExp.isNotBlank()) lines += "تجربة القياس: ${s.lastExp}"
        if (co.isNotEmpty()) lines += "مدد القفل المُلاحَظة (${co.size}): " + co.takeLast(6).joinToString(" · ") { "${CfPolicy.dur(it.lowMs)}–${CfPolicy.dur(it.highMs)}" }
        val now = System.currentTimeMillis()
        val ls = s.lanes.entries.filter { it.value.used > 0 || it.value.cooling || it.value.spentAt > 0 }
            .sortedByDescending { it.value.lastUse.coerceAtLeast(it.value.blockedAt) }.take(10)
        if (ls.isNotEmpty()) lines += "المسارات: " + ls.joinToString(" · ") { (ip, l) ->
            "${label(ip)} ${mb(l.used)}" + when {
                l.cooling -> " ✗ مغلق منذ ${CfPolicy.dur(now - l.blockedAt)} (فحص ${l.probes})"
                l.spentAt > 0 -> " ⏸ مستهلك"
                else -> ""
            }
        }
        return lines.joinToString("\n")
    }

    private fun notifyExhausted() = notify("وضع التوفير: انتهت مسارات Cloudflare مؤقتاً",
        "استُهلكت حصة كل عناوين Cloudflare المتاحة على هذه الشبكة الآن. الاتصال مستمر على آخر عنوان بسرعة " +
            "${SpeedLimit.chip(CfPolicy.LAST_KBPS)} ميغابت/ث، والعناوين تعود تلقائياً بعد نحو ${CfPolicy.dur(cool())}.", 4712)

    private fun notify(title: String, text: String, id: Int) {
        val c = app ?: return
        runCatching {
            val nm = c.getSystemService(android.app.NotificationManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                nm.createNotificationChannel(android.app.NotificationChannel("cf_saver", "Cloudflare saver", android.app.NotificationManager.IMPORTANCE_LOW))
            val tap = android.app.PendingIntent.getActivity(c, 8, Intent(c, com.redteam.snitunnel.MainActivity::class.java),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val b = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.app.Notification.Builder(c, "cf_saver")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(c)
            nm.notify(id, b.setContentTitle(title).setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_warning).setContentIntent(tap).setAutoCancel(true).build())
        }
    }

    // ── الحفظ ──
    private fun load(ctx: Context) {
        val o = JSONObject(sp(ctx).getString(KEY, "{}") ?: "{}")
        o.keys().forEach { n ->
            val j = o.getJSONObject(n); val s = NetSt()
            j.optJSONObject("lanes")?.let { ls -> ls.keys().forEach { ip ->
                val x = ls.getJSONObject(ip)
                s.lanes[ip] = LaneSt(x.optString("n"), x.optLong("u"), x.optLong("a"), x.optLong("lu"), x.optLong("sp"),
                    x.optLong("bl"), x.optBoolean("le"), x.optInt("pr"), x.optLong("np"), x.optLong("lf"), x.optBoolean("ex"), x.optBoolean("cf"))
            } }
            j.optJSONArray("blocks")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.blocks += Block(it.getLong(0), it.getLong(1), it.getLong(2)) } }
            j.optJSONArray("cools")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.cools += Cool(it.getLong(0), it.getLong(1)) } }
            s.notified = j.optBoolean("nt")
            s.lastExp = j.optString("le")
            nets[n] = s
        }
    }

    private fun save(force: Boolean) {
        val c = app ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 30_000) return
        lastSave = now
        runCatching {
            val o = JSONObject()
            nets.forEach { (n, s) ->
                val ls = JSONObject()
                s.lanes.forEach { (ip, l) ->
                    ls.put(ip, JSONObject().put("n", l.name).put("u", l.used).put("a", l.activeMs).put("lu", l.lastUse).put("sp", l.spentAt)
                        .put("bl", l.blockedAt).put("le", l.learn).put("pr", l.probes).put("np", l.nextProbe).put("lf", l.lastFailProbe).put("ex", l.experiment).put("cf", l.confirmed))
                }
                val (bl, co) = synchronized(s) { s.blocks.toList() to s.cools.toList() }
                o.put(n, JSONObject().put("lanes", ls)
                    .put("blocks", JSONArray(bl.map { JSONArray(listOf(it.bytes, it.activeMs, it.at)) }))
                    .put("cools", JSONArray(co.map { JSONArray(listOf(it.lowMs, it.highMs)) }))
                    .put("nt", s.notified).put("le", s.lastExp))
            }
            sp(c).edit().putString(KEY, o.toString()).apply()
        }
    }
}
