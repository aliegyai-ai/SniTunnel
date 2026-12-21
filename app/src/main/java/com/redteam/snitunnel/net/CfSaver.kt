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
 * وضع «توفير» تلقائي على طرق Cloudflare — problems.md #63 (2.99.11)، #64 (2.99.12–2.99.15)، #65 (2.99.16).
 *
 * طرق Cloudflare على داتا فودافون = احتياطي محدود **بيتجدّد**: كل **موقع** («مسار») ليه حد مجهول، ولما يخلص كل
 * عناوينه بتتقفل (مهلة TCP) مدة وبعدين ترجع. الحسابات كلها في [CfPolicy] (كود صافي مختبَر)، والملف ده بيربطها بالتطبيق:
 *
 * 1. **المسار = الموقع** (2.99.16): العناوين اللي جاية من نفس الاسم، والأسماء اللي بتشترك في عنوان، عدّاد واحد
 *    ([CfPolicy.groupSites]) — تجربة 18/12 قفلت عنواني speedtest في نفس اللحظة بعد 63 و31 ميجا (المجموع 94).
 * 2. **حالة المسار:** جاهز ← شغّال ← مستهلك (نقلنا منه قبل الحد) / مقفول (اتقفل فعلاً) ← رجع.
 *    مع كل قفلة بيتسجّل الاستهلاك والوقت ([Block])، ومع كل رجوع مدة القفل ([Cool]).
 * 3. **فحص الرجوع:** تأكيد بعد دقيقتين، وبعدين محاولة TCP واحدة (حجمها تقريباً صفر) في مواعيد [CfPolicy.nextProbe]
 *    (2.99.19: كل 10 دقايق حوالين مدة القفل المتعلّمة، وكل 20 بعد 90 دقيقة لو لسه مفيش قياس).
 *    التطبيق مستثنى من الـ VPN، فالفحص بيخرج على الشبكة مباشرة. أول ما ينجح، العدّاد يرجع صفر والمسار يرجع للخدمة.
 * 4. **العدّاد بيرجع صفر** لما المسار يرجع من القفل، أو يفضل مااستُعملش مدة قفل كاملة.
 *
 * بيشتغل لوحده مع وسيط Xray (نسخة الـ VPN) لما العنوان من Cloudflare والشبكة داتا — مش واي فاي ولا HTTP/3 ولا Reality.
 */
object CfSaver {
    private const val TAG = "CfSaver"
    private const val PREF = "cf_saver"
    private const val KEY = "j3"        // 2.99.16: المسار = الموقع
    private const val OLD_KEY = "j2"    // 2.99.12–2.99.15: المسار = العنوان ← بيتحوّل مرة واحدة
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
        /** 2.99.19: اتقفل وإحنا مستهلكين عليه صفر (كان مقفول من قبل غالباً) — بداية القفل مش معروفة، فمدته ماتتقاسش */
        var pre: Boolean = false,
    ) {
        val cooling get() = blockedAt > 0
        fun reset() { used = 0; activeMs = 0; spentAt = 0; blockedAt = 0; learn = false; probes = 0; nextProbe = 0; lastFailProbe = 0; experiment = false; confirmed = false; pre = false }
        /** دمج مسارين اتضح إنهم موقع واحد */
        fun absorb(o: LaneSt) {
            used += o.used; activeMs = maxOf(activeMs, o.activeMs); lastUse = maxOf(lastUse, o.lastUse); spentAt = maxOf(spentAt, o.spentAt)
            if (o.blockedAt > 0 && (blockedAt == 0L || o.blockedAt < blockedAt)) { blockedAt = o.blockedAt; nextProbe = o.nextProbe; probes = o.probes; confirmed = o.confirmed; pre = o.pre }
            learn = learn || o.learn; lastFailProbe = maxOf(lastFailProbe, o.lastFailProbe); experiment = experiment || o.experiment
        }
    }
    class NetSt {
        /** مفتاح المسار (الموقع) ← حالته */
        val lanes = ConcurrentHashMap<String, LaneSt>()
        /** 2.99.16: عنوان ← مفتاح المسار (محفوظ عشان القفل والفحص يعرفوا موقع العنوان حتى من غير اتصال) */
        val ipSite = ConcurrentHashMap<String, String>()
        val blocks = mutableListOf<Block>()
        val cools = mutableListOf<Cool>()
        var notified = false
        /** 2.99.14: نتيجة آخر تجربة قياس */
        var lastExp = ""
        /** 2.99.17: أحداث القفل بسياقها (problems.md #66) */
        val events = mutableListOf<CfPolicy.Event>()
        /** 2.99.19: «قفل بلا استهلاك» (أقل من 1 ميجا ولوحده) — منفصل عن الأحداث عشان مايلخبطش «الفرضيات» (problems.md #69) */
        val quiet = mutableListOf<CfPolicy.Event>()
        /** 2.99.19: كام مرة موقع اتقفل وإحنا مستهلكين عليه صفر (مقفول من قبل غالباً) */
        var preCount = 0
        fun ipsOf(site: String) = ipSite.filter { it.value == site }.keys.ifEmpty { setOf(site) }
    }
    private val nets = ConcurrentHashMap<String, NetSt>()
    @Volatile private var app: Context? = null

    // ── الجلسة الحالية (وسيط Xray واحد في المرة) ──
    interface Mover {
        /** واحد من [cands] بيوصل للخادم بالطريقة دي؟ يرجّع الأسرع — أو null */
        fun probe(cands: List<String>): String?
        /** الاتصالات الجديدة تروح [ips] (الأول هو الأسرع). [dropOld] = يقفل اتصالات [old] فوراً (Xray بيعيد فتحها على الجديد) */
        fun moveTo(ips: List<String>, old: Collection<String>, dropOld: Boolean)
        /** يقفل كل اتصالات [ips] */
        fun drop(ips: Collection<String>)
        /** 2.99.17: يشيل [ips] من قايمة الوسيط لو فيه غيرها — الاتصالات الجديدة ماتروحلهاش */
        fun exclude(ips: Collection<String>)
    }
    @Volatile var engaged = false; private set
    @Volatile private var net = ""
    /** مفتاح المسار الحالي */
    @Volatile var current = ""; private set
    @Volatile private var currentSince = 0L
    @Volatile var exhausted = false; private set
    /** عناوين Cloudflare اللي الطريقة الحالية تقدر تستخدمها ← مفتاح المسار */
    private val methodIps = ConcurrentHashMap<String, String>()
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
    /** 2.99.17: سياق أحداث القفل — بداية الجلسة، واتصالات الوسيط الجديدة (آخر 10 دقايق) */
    @Volatile private var engagedAt = 0L
    private val connTimes = java.util.ArrayDeque<Long>()
    /** 2.99.17: آخر مرة اتقفلت اتصالات موقع قرّب من حصته (مرة واحدة كل 10 دقايق، مش كل ثانيتين) */
    private val dropped = ConcurrentHashMap<String, Long>()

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
    private fun siteOf(n: String, ip: String) = methodIps[ip]?.takeIf { n == net } ?: st(n).ipSite[ip] ?: ip

    // ── اللي اتعلّمناه ──
    /** 2.99.17: القفلات اللي حصلت مع بعض (3 دقايق) — حتى لو مواقع مختلفة — حدث واحد */
    private fun merged(s: NetSt) = synchronized(s) { CfPolicy.mergeBlocks(s.blocks.toList()) }
    fun quota(n: String = net): Long = CfPolicy.quota(merged(st(n)))
    fun timeQuota(n: String = net): Long? = CfPolicy.timeQuotaMs(merged(st(n)))
    fun cool(n: String = net): Long = st(n).let { s -> synchronized(s) { CfPolicy.cooldown(s.cools.toList()) } }
    fun trigger(n: String = net): CfPolicy.Trigger = CfPolicy.trigger(merged(st(n)))
    /** 2.99.17: النموذج واضح؟ غير كده مفيش تقييد ولا نقل على أساس الحصة (السرعة 1 ميغابت، والنقل لما موقع يتقفل فعلاً) */
    fun clear(n: String = net) = CfPolicy.modelClear(trigger(n))

    private fun frac(l: LaneSt, n: String = net) = if (!clear(n)) 0.0 else CfPolicy.frac(l.used, l.activeMs, quota(n), timeQuota(n))

    /** العدّاد بيرجع صفر: المستهلك بعد مدة قفل من نقلنا منه، والمستعمل لو فضل مااستُعملش مدة قفل كاملة */
    private fun maintain(n: String, now: Long = System.currentTimeMillis()) {
        val s = st(n); val c = cool(n)
        s.lanes.values.forEach { l ->
            if (l.cooling) return@forEach
            if (l.spentAt > 0 && now - l.spentAt >= c) l.reset()
            else if (l.spentAt == 0L && l.used > 0 && now - l.lastUse >= c) l.reset()
        }
    }

    /** العناوين اللي مسارها مستهلك أو مقفول على الشبكة الحالية — [CfIps] بيأخّرها (ولو مفيش غيرها بتتجرّب) */
    fun spentNow(): Set<String> {
        val c = app ?: return emptySet()
        if (!enabled(c)) return emptySet()
        val n = netNow(); if (!n.startsWith("cell")) return emptySet()
        maintain(n)
        val s = st(n)
        val bad = s.lanes.filter { (_, l) -> l.cooling || l.spentAt > 0 }.keys
        if (bad.isEmpty()) return emptySet()
        return (s.ipSite.filter { it.value in bad }.keys + methodIps.filter { it.value in bad }.keys + bad).toSet()
    }

    /** 2.99.16: الوسيط بيسأل قبل ما يتصل بعنوان — مساره مقفول دلوقتي؟ (يتأخّر لآخر القايمة بدل محاولة كل دقيقة) */
    fun blocked(ip: String): Boolean {
        if (!engaged) return false
        return st(net).lanes[siteOf(net, ip)]?.cooling == true
    }

    private fun lane(n: String, site: String) = st(n).lanes.getOrPut(site) { LaneSt(name = site) }

    /**
     * الوسيط بيناديها بعد ما يختار أول عنوان. [candidates] = عنوان ← الأسماء اللي بيجي منها (من الدفتر).
     * بترجع رقم الجلسة (0 = الوضع مااشتغلش) — بيدّيه لـ [disengage].
     */
    fun engage(firstIp: String, candidates: Map<String, Set<String>>, m: Mover): Int {
        val ctx = app ?: return 0
        val n = netNow()
        if (!enabled(ctx) || !n.startsWith("cell") || !AddressPool.isCloudflare(firstIp)) {
            if (engaged) disengage(session)
            return 0
        }
        net = n; mover = m
        val s = st(n)
        // العناوين: الجديدة من الدفتر + اللي اتعرفت قبل كده (عشان الأسماء المشتركة في عنوان تتجمّع صح)
        val cf = candidates.filterKeys { AddressPool.isCloudflare(it) }
        val all = HashMap<String, MutableSet<String>>()
        s.ipSite.forEach { (ip, site) -> all.getOrPut(ip) { mutableSetOf() } += site }
        cf.forEach { (ip, ns) -> all.getOrPut(ip) { mutableSetOf() } += ns.filter { it != ip } }
        val g = CfPolicy.groupSites(all)
        // مسارات اتضح إنها موقع واحد ← دمج
        g.forEach { (ip, site) ->
            val old = s.ipSite[ip]
            if (old != null && old != site) s.lanes.remove(old)?.let { ol -> lane(n, site).absorb(ol); AppLog.i(TAG, "دمج المسار $old في $site (يشتركان في عنوان)") }
            s.ipSite[ip] = site
        }
        methodIps.clear(); cf.keys.forEach { methodIps[it] = g[it] ?: it }
        if (!methodIps.containsKey(firstIp)) methodIps[firstIp] = s.ipSite[firstIp] ?: firstIp
        maintain(n)
        setCurrent(methodIps.getValue(firstIp))
        engagedAt = System.currentTimeMillis(); synchronized(connTimes) { connTimes.clear() }; dropped.clear()
        exhausted = available().isEmpty() && frac(lane(n, current)) >= CfPolicy.HARD_FRAC
        engaged = true
        onEngaged(ctx)
        AppLog.i(TAG, "وضع التوفير يعمل: ${label(current)} — ${mb(lane(n, current).used)}/${mb(quota())} ميغابايت · " +
            "${available().size} مسار متاح غيره (${methodSites().size} موقع، ${methodIps.size} عنوان) · مدة القفل ${CfPolicy.dur(cool())}" +
            if (clear()) "" else " · نمط الإغلاق غير واضح بعد ← بلا تقييد على الحصة")
        return ++session
    }

    private fun methodSites() = methodIps.values.toSet()
    private fun methodIpsOf(site: String) = methodIps.filter { it.value == site }.keys.toList()

    private fun setCurrent(site: String) { current = site; currentSince = System.currentTimeMillis(); lane(net, site) }

    private fun onEngaged(ctx: Context) { warm = null; plan(System.currentTimeMillis(), force = true); SpeedLimit.apply(ctx, net) }

    /** المسار «مستبعد» لو كل عناوينه مستبعدة في [CfIps] */
    private fun siteDead(site: String) = methodIpsOf(site).let { it.isNotEmpty() && it.all { ip -> CfIps.isDead(ip) } }

    /** حالة كل مسارات الطريقة الحالية للتخطيط — المقفول والمستهلك: باقي قد إيه ويرجع */
    private fun planLanes(now: Long): List<CfPolicy.Lane> {
        val s = st(net); val c = cool()
        return methodSites().filter { !siteDead(it) || s.lanes[it]?.cooling == true }.map { site ->
            val l = s.lanes[site]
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
        val k = CfPolicy.adaptiveKbps(planLanes(now), quota(), cool(), learned = clear() && st(net).let { s -> synchronized(s) { s.blocks.isNotEmpty() } })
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
    fun bulkKbps() = if (!engaged || isExperiment() || !clear()) 0 else CfPolicy.bulkKbps(capDownKbps())

    /** 2.99.17: الوسيط بيبلّغ عن كل اتصال جديد بعنوان Cloudflare (سياق أحداث القفل) */
    fun onConnect() {
        if (!engaged) return
        val now = System.currentTimeMillis()
        synchronized(connTimes) { connTimes.addLast(now); while (connTimes.isNotEmpty() && now - connTimes.first > 10 * CfPolicy.MIN) connTimes.removeFirst() }
    }
    private fun conns10m(now: Long) = synchronized(connTimes) { connTimes.count { now - it <= 10 * CfPolicy.MIN } }

    /** 2.99.43 (problems.md #93): كل اتصال عبر الوسيط بحجمه ومدته — عشان نعرف القفل على الاتصال الواحد ولا على العنوان */
    class ConnRec(val ip: String, val start: Long) {
        val bytes = java.util.concurrent.atomic.AtomicLong()
        @Volatile var end = 0L
    }
    private val conns = ArrayList<ConnRec>()

    fun connStart(ip: String?): ConnRec? {
        if (!engaged || ip.isNullOrBlank()) return null
        val now = System.currentTimeMillis()
        val r = ConnRec(ip, now)
        synchronized(conns) {
            conns.removeAll { it.end > 0 && now - it.end > 10 * CfPolicy.MIN }
            if (conns.size > 400) conns.removeAt(0)
            conns += r
        }
        return r
    }

    fun connEnd(r: ConnRec?) { r?.end = System.currentTimeMillis() }

    /** أكبر/أطول اتصال على عناوين الموقع ده (للحدث) */
    private fun connStatsFor(n: String, site: String, now: Long): Pair<Long, Long> {
        val mine = synchronized(conns) { conns.filter { siteOf(n, it.ip) == site }.map { CfPolicy.Conn(it.start, it.end, it.bytes.get()) } }
        return CfPolicy.connStats(mine, now)
    }
    private fun isExperiment() = st(net).lanes[current]?.experiment == true
    fun capUpKbps() = if (!engaged) 0 else CfPolicy.UP_KBPS

    /** مسارات تانية لسه فيها حصة (مش الحالي، مش مستهلكة، مش مقفولة، مش مستبعدة) — الأقل استهلاكاً الأول */
    fun available(): List<String> {
        if (net.isEmpty()) return emptyList()
        val s = st(net)
        return methodSites().filter { site ->
            if (site == current || siteDead(site)) return@filter false
            val l = s.lanes[site] ?: return@filter true
            !l.cooling && l.spentAt == 0L && frac(l) < CfPolicy.HARD_FRAC
        }.sortedBy { site -> s.lanes[site]?.let { frac(it) } ?: 0.0 }
    }

    /** الوسيط بيناديها مع كل قراءة (الاتجاهين) */
    fun add(ip: String, n: Int) {
        if (!engaged || n <= 0) return
        val l = lane(net, siteOf(net, ip))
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
        val cur = st(net).lanes[current] ?: return
        plan(now)
        if (cur.experiment) return
        // مسار تاني (في الاتصال المتعدّد أو بعد التوزيع) قرّب من حصته: يتشال من الوسيط ويتقفل **مرة واحدة** —
        // 2.99.16 كان بيقفله كل ثانيتين والوسيط بيرجع يفتح له اتصالات جديدة (19/12 04:52، problems.md #66)
        st(net).lanes.forEach { (site, l) ->
            if (site != current && !l.cooling && l.used > 0 && frac(l) >= CfPolicy.HARD_FRAC + 0.05 && now - l.lastUse < 10_000 &&
                now - (dropped[site] ?: 0) > 10 * CfPolicy.MIN) {
                dropped[site] = now
                mover?.let { m -> async { val ips = methodIpsOf(site); m.exclude(ips); m.drop(ips); AppLog.i(TAG, "${label(site)} قرّب من حصته — أُخرج من الوسيط وأُغلقت اتصالاته") } }
            }
        }
        val cf = frac(cur)
        if (cf < CfPolicy.HARD_FRAC) { evaluateSoft(now, cur); return }
        if (exhausted) return
        val left = available()
        if (left.isEmpty()) { markExhausted(); return }
        val bestOther = st(net).lanes[left.first()]?.let { frac(it) } ?: 0.0
        if (CfPolicy.move(cf, bestOther, now - currentSince) == CfPolicy.Move.HARD) async { moveFrom(current, left, hard = true) }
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
            async { moveFrom(current, left, hard = false) }
            return
        }
        // تجهيز المسار الجاي: عند 60%، أو لما التوزيع قرّب (الحالي سابق بـ 20% ونص مدة الإقامة عدّت)
        val nearLevel = cf >= bestOther + CfPolicy.LEVEL_STEP * 0.8 && now - currentSince >= CfPolicy.MIN_DWELL_MS / 2
        val w = warm
        if ((cf >= CfPolicy.PREWARM_FRAC || nearLevel) && (w == null || now - w.second > 3 * CfPolicy.MIN || siteOf(net, w.first) !in left)) {
            val m = mover ?: return
            async {
                val pick = m.probe(candIps(left.take(3)))
                warm = pick?.let { it to System.currentTimeMillis() }
                if (pick != null) AppLog.i(TAG, "المسار التالي جاهز: ${label(siteOf(net, pick))}")
            }
        }
    }

    /** عناوين المسارات دي اللي مش مستبعدة، بالترتيب */
    private fun candIps(sites: List<String>) = sites.flatMap { site -> methodIpsOf(site).filter { !CfIps.isDead(it) }.ifEmpty { methodIpsOf(site) } }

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
        val pick = if (w != null && System.currentTimeMillis() - w.second < 3 * CfPolicy.MIN && siteOf(net, w.first) in left) w.first
            else m.probe(candIps(left.take(4)))
        warm = null
        if (pick == null) {
            AppLog.w(TAG, "لا يصل أي من ${left.size} مسار متاح إلى الخادم الآن")
            markExhausted(); return
        }
        val site = siteOf(net, pick)
        if (hard) l.spentAt = System.currentTimeMillis()
        // كل عناوين الموقع الجديد الشغّالة (الأسرع الأول) — نفس الحصة، فتوزيعها مابيضرّش
        val ips = listOf(pick) + methodIpsOf(site).filter { it != pick && !CfIps.isDead(it) }
        m.moveTo(ips, methodIpsOf(old), dropOld = hard)
        setCurrent(site)
        exhausted = false
        st(net).notified = false
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "✅ مسار جديد: ${label(site)} — ${mb(lane(net, site).used)}/${mb(quota())} ميغابايت")
        save(force = true)
    }

    /** الوسيط اتنقل لوحده (عنوان وقع) */
    fun switchedTo(ip: String) {
        if (!engaged) return
        val site = siteOf(net, ip)
        if (site == current) return
        setCurrent(site)
        exhausted = false
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "مسار جديد (بعد عطل): ${label(site)} — ${mb(lane(net, site).used)}/${mb(quota())} ميغابايت")
    }

    private fun markExhausted() {
        if (exhausted) return
        exhausted = true
        save(force = true)
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.w(TAG, "كل مسارات Cloudflare على هذه الشبكة استُهلكت الآن — البقاء على ${label(current)} بسرعة ↓ ${SpeedLimit.chip(CfPolicy.LAST_KBPS)} ميغابت/ث")
        val s = st(net)
        if (!s.notified) { s.notified = true; notifyExhausted() }
    }

    /**
     * من [CfIps.bad] (أول مهلة TCP على عنوان): موقعه اتقفل. لو استهلكنا عليه ≥ 1 ميجا، ده على الأرجح الحد ← نتعلّم منه.
     * في الحالتين بيبدأ فحص الرجوع، والوسيط بيوقف يجرّب عناوينه ([blocked]).
     */
    fun onTimeout(ip: String) {
        val n = netNow(); if (!n.startsWith("cell")) return
        val s = st(n)
        val site = siteOf(n, ip)
        val l = lane(n, site)
        if (l.cooling) return
        val now = System.currentTimeMillis()
        l.blockedAt = now; l.probes = 0; l.nextProbe = now + CONFIRM_MS; l.lastFailProbe = 0; l.confirmed = false
        l.learn = l.used >= CfPolicy.LEARN_MIN_BYTES
        l.pre = l.used <= 0
        val nIps = s.ipsOf(site).size
        val kind = recordEvent(n, s, l.used, now, if (engaged && n == net) connStatsFor(n, site, now) else -1L to -1L)
        if (l.learn) {
            synchronized(s) { s.blocks += Block(l.used, l.activeMs, now); while (s.blocks.size > MAX_OBS) s.blocks.removeAt(0) }
            AppLog.w(TAG, "${label(site)} أُغلق بعد ${mb(l.used)} ميغابايت و${CfPolicy.dur(l.activeMs)} استعمال${if (l.experiment) " (تجربة القياس)" else ""}" +
                (if (nIps > 1) " ($nIps عنوان معاً)" else "") +
                " — الحصة الآن ${mb(quota(n))} ميغابايت لكل مسار · نوع الحد: ${trigger(n).ar} · فحص تأكيد بعد دقيقتين")
        } else AppLog.i(TAG, when (kind) {
            CfPolicy.BlockKind.PRE -> "${label(site)} مغلق قبل أن نستعمله (استهلاك صفر — مغلق من قبل غالباً) — لا يُحسب حدثاً ولا تُقاس مدته · فحص تأكيد بعد دقيقتين"
            CfPolicy.BlockKind.QUIET -> "${label(site)} أُغلق بلا استهلاك تقريباً (${mb(l.used)} ميغابايت) — «قفل بلا استهلاك»: ليس الحصة، ويُسجَّل منفصلاً · فحص تأكيد بعد دقيقتين"
            else -> "${label(site)} مغلق مع حدث قفل آخر (استهلاك قليل) — فحص تأكيد بعد دقيقتين"
        })
        if (l.experiment) onExperimentBlocked(site)
        prune(s)
        save(force = true)
        // الوسيط: الاتصالات الجديدة تبعد عن الموقع ده لو فيه غيره في القايمة (من غير ما يستنى يفشل كل دقيقة)
        if (engaged && n == net && !l.experiment) {
            mover?.exclude(methodIpsOf(site))
            if (site == current) {
                val left = available()
                if (left.isNotEmpty()) async { moveFrom(site, left, hard = true) }
            }
        }
    }

    /**
     * 2.99.17: قفلة ← «حدث قفل». لو فيه حدث في آخر 3 دقايق (موقع تاني اتقفل معاه) بيتضم له، غير كده حدث جديد بسياقه:
     * مدة الجلسة، والاتصالات الجديدة في 10 دقايق. (الحجم = استهلاك المواقع المقفولة.)
     */
    private fun recordEvent(n: String, s: NetSt, bytes: Long, now: Long, cs: Pair<Long, Long>): CfPolicy.BlockKind = synchronized(s) {
        val last = s.events.lastOrNull()
        val kind = CfPolicy.blockKind(bytes, last?.let { now - it.at })
        val on = engaged && n == net
        fun ctx() = CfPolicy.Event(now, 1, bytes, if (on && engagedAt > 0) now - engagedAt else -1, if (on) conns10m(now) else -1, cs.first, cs.second)
        when (kind) {
            // 2.99.19: استهلاك صفر = مقفول من قبل غالباً — مش حدث (problems.md #69)
            CfPolicy.BlockKind.PRE -> s.preCount++
            CfPolicy.BlockKind.JOIN -> s.events[s.events.size - 1] = last!!.copy(sites = last.sites + 1, bytes = last.bytes + bytes,
                maxConnBytes = maxOf(last.maxConnBytes, cs.first), maxConnMs = maxOf(last.maxConnMs, cs.second))
            CfPolicy.BlockKind.QUIET -> {
                val q = s.quiet.lastOrNull()
                // اتنين «بلا استهلاك» في 3 دقايق = قفلة واحدة لأكتر من موقع
                if (q != null && now - q.at in 0..(3 * CfPolicy.MIN)) s.quiet[s.quiet.size - 1] = q.copy(sites = q.sites + 1, bytes = q.bytes + bytes)
                else { s.quiet += ctx(); while (s.quiet.size > MAX_OBS) s.quiet.removeAt(0) }
            }
            CfPolicy.BlockKind.EVENT -> {
                var e = ctx()
                // «قفل بلا استهلاك» قبله بـ 3 دقايق أو أقل = نفس الحدث (موقعين اتقفلوا مع بعض)
                val q = s.quiet.lastOrNull()
                if (q != null && now - q.at in 0..(3 * CfPolicy.MIN)) { s.quiet.removeAt(s.quiet.size - 1); e = e.copy(at = q.at, sites = q.sites + 1, bytes = bytes + q.bytes) }
                s.events += e
                while (s.events.size > MAX_OBS) s.events.removeAt(0)
            }
        }
        kind
    }

    // ── 2.99.14: تجربة قياس الحد ──
    /**
     * يستهلك المسار الحالي **بنفسه** لحد ما يتقفل (من غير حد وضع التوفير ولا نقل)، فنعرف الحد الحقيقي في جلسة واحدة؛
     * وفحص الرجوع بيقيس مدة القفل بعدها. التمن: المسار ده مقفول مدة قفل. بتقف لوحدها عند 500 ميجا أو 90 دقيقة.
     * بترجع رسالة لو مانفعتش.
     */
    fun startExperiment(): String? {
        if (!engaged) return "التجربة تعمل وأنت متصل بطريقة Cloudflare على بيانات الجوال."
        val l = st(net).lanes[current] ?: return "لا يوجد مسار حالي."
        if (l.experiment) return null
        if (l.cooling) return "المسار الحالي مغلق بالفعل."
        l.experiment = true; expStart = System.currentTimeMillis()
        st(net).lastExp = "بدأت ${hhmm(expStart)} على ${label(current)} (من ${mb(l.used)} ميغابايت)"
        app?.let { SpeedLimit.apply(it, net) }
        AppLog.i(TAG, "🧪 بدأت تجربة قياس الحد على ${label(current)} — بلا حد سرعة من وضع التوفير وبلا انتقال حتى يُغلق المسار")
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
        val l = st(net).lanes[current] ?: return
        if (!l.experiment) return
        if (l.used >= 500 * MB) stopExperiment("وصلت 500 ميغابايت")
        else if (expStart > 0 && now - expStart >= 90 * CfPolicy.MIN) stopExperiment("مرّت 90 دقيقة")
    }

    private fun onExperimentBlocked(site: String) {
        val s = st(netNow())
        val l = s.lanes[site] ?: return
        l.experiment = false
        s.lastExp = "${label(site)} أُغلق بعد ${mb(l.used)} ميغابايت و${CfPolicy.dur(l.activeMs)} استعمال (الساعة ${hhmm(System.currentTimeMillis())}) — فحص الرجوع سيقيس مدة القفل"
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
        for ((site, l) in due) {
            val ips = s.ipsOf(site)
            // عنوان واحد كفاية (الموقع كله بيتقفل ويرجع مع بعض) — لو فشل نجرّب التاني قبل ما نحكم
            val ok = ips.take(2).any { tcpProbe(it) }
            val t = System.currentTimeMillis()
            if (netNow() != n) break   // الشبكة اتغيّرت وسط الفحص — النتيجة مش للشبكة دي
            if (ok && !l.confirmed) {
                // رجع في فحص التأكيد ← إغلاق عابر: مايتحسبش حد
                if (l.learn) synchronized(s) { s.blocks.removeAll { it.at == l.blockedAt } }
                // والحدث بتاعه: لو لوحده بيتشال، لو معاه مواقع تانية بيقل واحد (2.99.19: ونفس الكلام في «بلا استهلاك»؛
                // واللي اتقفل من غير استهلاك ماكانش ليه حدث أصلاً)
                if (l.pre) synchronized(s) { s.preCount = (s.preCount - 1).coerceAtLeast(0) }
                else synchronized(s) {
                    fun undo(xs: MutableList<CfPolicy.Event>): Boolean {
                        val i = xs.indexOfLast { kotlin.math.abs(it.at - l.blockedAt) <= 3 * CfPolicy.MIN }
                        if (i < 0) return false
                        val e = xs[i]; if (e.sites <= 1) xs.removeAt(i) else xs[i] = e.copy(sites = e.sites - 1, bytes = (e.bytes - l.used).coerceAtLeast(0))
                        return true
                    }
                    if (!undo(s.events)) undo(s.quiet)
                    Unit
                }
                AppLog.i(TAG, "${label(site)} عاد خلال دقيقتين — إغلاق عابر (إشارة أو شبكة)، لم يُحسب حداً")
                val keepUsed = l.used; val keepActive = l.activeMs; val exp = l.experiment
                l.reset(); l.used = keepUsed; l.activeMs = keepActive; l.experiment = exp
                ips.forEach { CfIps.ok(it) }
                changed = true
                continue
            }
            if (!ok && !l.confirmed) {
                l.confirmed = true; l.lastFailProbe = t
                l.nextProbe = CfPolicy.nextProbe(l.blockedAt, t, 0, coolMids(s))
                changed = true
                continue
            }
            if (ok) {
                val away = t - l.blockedAt
                // 2.99.19: مدة القفل بتتقاس من أي قفلة بدايتها معروفة (حتى «بلا استهلاك») — مش من اللي كان مقفول قبل ما نستعمله
                val measured = !l.pre
                if (measured) synchronized(s) {
                    s.cools += Cool(lowMs = (if (l.lastFailProbe > 0) l.lastFailProbe else l.blockedAt) - l.blockedAt, highMs = away)
                    while (s.cools.size > MAX_OBS) s.cools.removeAt(0)
                }
                val lowMs = (if (l.lastFailProbe > 0) l.lastFailProbe else l.blockedAt) - l.blockedAt
                AppLog.i(TAG, "✅ ${label(site)} رجع بعد ${CfPolicy.dur(away)}" +
                    if (measured) " (آخر فحص فشل بعد ${CfPolicy.dur(lowMs)}) — مدة القفل المُقدّرة الآن ${CfPolicy.dur(cool(n))}"
                    else " (كان مغلقاً قبل استعماله — لم تُقَس مدته)")
                l.reset()
                ips.forEach { CfIps.ok(it) }
                s.notified = false
                if (engaged && exhausted && n == net && site in methodSites()) { exhausted = false; SpeedLimit.apply(c, net) }
            } else {
                l.lastFailProbe = t; l.probes++
                l.nextProbe = CfPolicy.nextProbe(l.blockedAt, t, l.probes, coolMids(s))
            }
            changed = true
        }
        if (changed) save(force = true)
    }

    /** 2.99.19: منتصف آخر 6 مدد قفل اتقاست — لمواعيد [CfPolicy.nextProbe] */
    private fun coolMids(s: NetSt): List<Long> = synchronized(s) { s.cools.takeLast(6).map { it.mid } }

    /** محاولة TCP واحدة (من غير بيانات) — التطبيق مستثنى من الـ VPN فبتخرج على الشبكة مباشرة */
    private fun tcpProbe(ip: String): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(ip, 443), 5_000) }; true
    }.getOrDefault(false)

    // ── العرض ──
    /** «www.speedtest.net (2 عنوان)» */
    private fun label(site: String): String {
        val k = st(net).ipsOf(site).size
        return if (k > 1) "$site ($k عنوان)" else site
    }
    private fun shortName(site: String) = if (site.any { it.isLetter() }) site.removePrefix("www.").substringBefore('.') else site
    fun mb(b: Long): String = if (b < 10 * MB) String.format(Locale.US, "%.1f", b / MB.toDouble()) else "${b / MB}"

    /** 2.99.14: «يكفي 2.5 ساعة» / «مستدام» / null لو مفيش بيانات كفاية */
    fun etaText(): String? {
        if (!engaged) return null
        if (isExperiment()) return "تجربة القياس جارية"
        if (!clear()) return "نمط الإغلاق قيد التعلّم"
        if (useKbps <= 0.0) return null
        val eta = CfPolicy.etaMs(planLanes(System.currentTimeMillis()), quota(), cool(), useKbps) ?: return "مستدام بهذا الاستهلاك"
        return "يكفي ${CfPolicy.dur(eta)} بهذا الاستهلاك"
    }

    /** سطر للرئيسية وهو متصل: «توفير · speedtest · 12/66 ميغابايت · 4 مسارات متاحة» — فاضي لو الوضع مش شغّال */
    fun homeLine(): String {
        if (!engaged || current.isEmpty()) return ""
        val left = available().size
        val q = if (clear()) "/${mb(quota())}" else ""
        return "توفير · ${shortName(current)} · ${mb(lane(net, current).used)}$q ميغابايت · " +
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
        val clear: Boolean = true, val events: List<String> = emptyList(),
    )

    fun view(): View? {
        val c = app ?: return null
        val n = if (engaged) net else netNow()
        val s = nets[n] ?: NetSt()
        val now = System.currentTimeMillis()
        val q = quota(n); val tq = timeQuota(n); val co = cool(n)
        val sites = if (engaged) methodSites().toList() else s.lanes.keys.toList()
        val lanes = sites.map { site ->
            val l = s.lanes[site] ?: LaneSt(name = site)
            val f = CfPolicy.frac(l.used, l.activeMs, q, tq)
            val ips = if (engaged) methodIpsOf(site) else s.ipsOf(site).toList()
            val (state, detail) = when {
                l.experiment -> State.EXPERIMENT to "بلا حد حتى يُغلق"
                l.cooling -> State.COOLING to ("منذ ${CfPolicy.dur(now - l.blockedAt)} · الفحص التالي بعد ${CfPolicy.dur((l.nextProbe - now).coerceAtLeast(0))}" +
                    " · يعود بعد نحو ${CfPolicy.dur((co - (now - l.blockedAt)).coerceAtLeast(CfPolicy.MIN))}")
                engaged && site == current -> State.CURRENT to "منذ ${CfPolicy.dur(now - currentSince)}"
                l.spentAt > 0 -> State.SPENT to "يعود بعد نحو ${CfPolicy.dur((co - (now - l.spentAt)).coerceAtLeast(CfPolicy.MIN))}"
                ips.isNotEmpty() && ips.all { CfIps.isDead(it) } -> State.COOLING to "مستبعد على هذه الشبكة"
                else -> State.READY to if (l.lastUse > 0) "آخر استعمال منذ ${CfPolicy.dur(now - l.lastUse)}" else "لم يُستعمل"
            }
            LaneView(ips.joinToString(", "), site, mb(l.used), f, state, (if (ips.size > 1) "${ips.size} عنوان · " else "") + detail)
        }.sortedWith(compareBy({ it.state.ordinal }, { -it.frac }))
        val bl = synchronized(s) { s.blocks.size }; val cl = synchronized(s) { s.cools.isNotEmpty() }
        return View(enabled(c), engaged, n, mb(q), tq?.let { CfPolicy.dur(it) }, trigger(n).ar, CfPolicy.dur(co), cl, bl,
            capDownKbps(), CfPolicy.sustainableKbps(lanes.size, q, co), useKbps.toInt(), etaText(), exhausted, experimentRunning(), s.lastExp, lanes,
            clear(n), eventLines(s))
    }

    /** للتقرير الشامل */
    fun summary(): String? {
        val c = app ?: return null
        val n = netNow()
        val s = nets[n]
        val head = (if (enabled(c)) "مفعّل" else "متوقف من الإعدادات") + (if (engaged) " · يعمل الآن على ${label(current)}" else "")
        if (s == null) return "$head · لا بيانات على هذه الشبكة بعد"
        val bl = synchronized(s) { s.blocks.toList() }; val co = synchronized(s) { s.cools.toList() }
        val lines = mutableListOf(head)
        lines += "الحصة لكل مسار (موقع): ${mb(quota(n))} ميغابايت" + (timeQuota(n)?.let { " أو ${CfPolicy.dur(it)} استعمال" } ?: "") +
            " · نوع الحد: ${trigger(n).ar} · مدة القفل: ${CfPolicy.dur(cool(n))}" + if (co.isEmpty()) " (افتراضية)" else ""
        lines += if (bl.isEmpty()) "الحدود المُلاحَظة: لا شيء بعد"
            else "الحدود المُلاحَظة (${bl.size}): " + bl.takeLast(6).joinToString(" · ") { "${mb(it.bytes)} ميغابايت/${CfPolicy.dur(it.activeMs)}" }
        if (engaged) lines += "الآن: الحد ↓ ${SpeedLimit.chip(capDownKbps())} ميغابت/ث · الاستهلاك الفعلي ${SpeedLimit.chip(useKbps.toInt())} · " +
            "المستدام ${SpeedLimit.chip(CfPolicy.sustainableKbps(methodSites().size, quota(n), cool(n)))}" + (etaText()?.let { " · $it" } ?: "")
        if (s.lastExp.isNotBlank()) lines += "تجربة القياس: ${s.lastExp}"
        eventLines(s).takeIf { it.isNotEmpty() }?.let { lines += "أحداث الإغلاق:"; lines += it }
        // 2.99.19 (problems.md #69)
        val qv = synchronized(s) { s.quiet.toList() }
        lines += "قفلات بلا استهلاك: ${qv.size}" + if (qv.isEmpty()) "" else " — " + qv.takeLast(6).joinToString(" · ") { e ->
            java.text.SimpleDateFormat("dd/MM HH:mm", Locale.US).format(java.util.Date(e.at)) +
                (if (e.sites > 1) " (${e.sites} موقع)" else "") + " ${mb(e.bytes)} ميغابايت" +
                (if (e.sessionMs > 0) " · النفق ${CfPolicy.dur(e.sessionMs)}" else "") +
                (if (e.conns10m >= 0) " · ${e.conns10m} اتصال/10 د" else "")
        }
        if (s.preCount > 0) lines += "مغلقة قبل استعمالها: ${s.preCount} (لا تُحسب أحداثاً)"
        if (co.isNotEmpty()) lines += "مدد القفل المُلاحَظة (${co.size}): " + co.takeLast(6).joinToString(" · ") { "${CfPolicy.dur(it.lowMs)}–${CfPolicy.dur(it.highMs)}" }
        val now = System.currentTimeMillis()
        val ls = s.lanes.entries.filter { it.value.used > 0 || it.value.cooling || it.value.spentAt > 0 }
            .sortedByDescending { it.value.lastUse.coerceAtLeast(it.value.blockedAt) }.take(10)
        if (ls.isNotEmpty()) lines += "المسارات: " + ls.joinToString(" · ") { (site, l) ->
            val ips = s.ipsOf(site)
            "$site [${ips.joinToString("+")}] ${mb(l.used)}" + when {
                l.cooling -> " ✗ مغلق منذ ${CfPolicy.dur(now - l.blockedAt)} (فحص ${l.probes})"
                l.spentAt > 0 -> " ⏸ مستهلك"
                else -> ""
            }
        }
        return lines.joinToString("\n")
    }

    /** حدث محفوظ — قبل 2.99.43 كان 5 خانات (من غير أكبر/أطول اتصال) */
    private fun evOf(a: JSONArray) = CfPolicy.Event(a.getLong(0), a.getInt(1), a.getLong(2), a.getLong(3), a.getInt(4),
        a.optLong(5, -1), a.optLong(6, -1))

    /** 2.99.17: جدول أحداث القفل + الفرضيات (الأثبت الأول) */
    fun eventLines(s: NetSt): List<String> {
        val ev = synchronized(s) { s.events.toList() }
        if (ev.isEmpty()) return emptyList()
        val out = ev.takeLast(6).map { e ->
            "• ${java.text.SimpleDateFormat("dd/MM HH:mm", Locale.US).format(java.util.Date(e.at))}: " +
                (if (e.sites > 0) "${e.sites} موقع" else "؟ موقع") + " · ${mb(e.bytes)} ميغابايت · " +
                (if (e.sessionMs > 0) "النفق ${CfPolicy.dur(e.sessionMs)}" else "النفق ؟") + " · " +
                (if (e.conns10m >= 0) "${e.conns10m} اتصال جديد/10 دقائق" else "الاتصالات ؟") +
                // 2.99.43 (#93)
                (if (e.maxConnBytes >= 0) " · أكبر اتصال ${mb(e.maxConnBytes)} ميغابايت في ${CfPolicy.dur(e.maxConnMs.coerceAtLeast(0))}" else "")
        }.toMutableList()
        val f = CfPolicy.factors(ev)
        out += if (f.isEmpty()) "الفرضيات: تحتاج 3 أحداث بسياق معروف (لديك ${ev.count { it.sessionMs > 0 }})"
            else "الفرضيات (الأثبت أرجح): " + f.joinToString(" · ") { (k, v) -> "${k.ar} ${(v * 100).toInt()}%" } +
                if (f.first().second <= 0.3) " ← «${f.first().first.ar}» ثابت تقريباً" else " ← لا عامل ثابت بعد"
        return out
    }

    private fun notifyExhausted() = notify("وضع التوفير: انتهت مسارات Cloudflare مؤقتاً",
        "استُهلكت حصة كل مواقع Cloudflare المتاحة على هذه الشبكة الآن. الاتصال مستمر على آخر موقع بسرعة " +
            "${SpeedLimit.chip(CfPolicy.LAST_KBPS)} ميغابت/ث، والمواقع تعود تلقائياً بعد نحو ${CfPolicy.dur(cool())}.", 4712)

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
    private fun laneFrom(x: JSONObject) = LaneSt(x.optString("n"), x.optLong("u"), x.optLong("a"), x.optLong("lu"), x.optLong("sp"),
        x.optLong("bl"), x.optBoolean("le"), x.optInt("pr"), x.optLong("np"), x.optLong("lf"), x.optBoolean("ex"), x.optBoolean("cf"),
        x.optBoolean("pz"))

    private fun load(ctx: Context) {
        val raw = sp(ctx).getString(KEY, null)
        if (raw == null) { migrate(ctx); return }
        val o = JSONObject(raw)
        o.keys().forEach { n ->
            val j = o.getJSONObject(n); val s = NetSt()
            j.optJSONObject("lanes")?.let { ls -> ls.keys().forEach { k -> s.lanes[k] = laneFrom(ls.getJSONObject(k)) } }
            j.optJSONObject("ips")?.let { m -> m.keys().forEach { ip -> s.ipSite[ip] = m.optString(ip) } }
            j.optJSONArray("blocks")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.blocks += Block(it.getLong(0), it.getLong(1), it.getLong(2)) } }
            j.optJSONArray("cools")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.cools += Cool(it.getLong(0), it.getLong(1)) } }
            s.notified = j.optBoolean("nt")
            s.lastExp = j.optString("le")
            loadEvents(j, s)
            nets[n] = s
        }
    }

    private fun loadEvents(j: JSONObject, s: NetSt) {
        // 2.99.19
        j.optJSONArray("qv")?.let { q -> for (i in 0 until q.length()) q.getJSONArray(i).let { s.quiet += evOf(it) } }
        s.preCount = j.optInt("pc")
        val a = j.optJSONArray("ev")
        if (a != null) { for (i in 0 until a.length()) a.getJSONArray(i).let { s.events += evOf(it) }; return }
        // قبل 2.99.17: أحداث من القفلات المدمجة (السياق مجهول)
        synchronized(s) { CfPolicy.mergeBlocks(s.blocks.toList()) }.forEach { b -> s.events += CfPolicy.Event(b.at, -1, b.bytes, -1, -1) }
    }

    /**
     * 2.99.16: بيانات 2.99.12–2.99.15 (مسار لكل عنوان) ← مسار لكل موقع: العناوين بتتجمّع باسمها المحفوظ، والقفلات اللي
     * حصلت مع بعض (خلال 3 دقايق) بتبقى قفلة واحدة — تجربة 18/12: 63 + 31 = 94 ميجا.
     */
    private fun migrate(ctx: Context) {
        val raw = sp(ctx).getString(OLD_KEY, null) ?: return
        val o = JSONObject(raw)
        o.keys().forEach { n ->
            val j = o.getJSONObject(n); val s = NetSt()
            val byIp = HashMap<String, LaneSt>()
            j.optJSONObject("lanes")?.let { ls -> ls.keys().forEach { ip -> byIp[ip] = laneFrom(ls.getJSONObject(ip)) } }
            val g = CfPolicy.groupSites(byIp.mapValues { (ip, l) -> setOf(l.name.ifBlank { ip }) })
            byIp.forEach { (ip, l) ->
                val site = g[ip] ?: ip
                s.ipSite[ip] = site
                val cur = s.lanes[site]
                if (cur == null) s.lanes[site] = l.also { it.name = site } else cur.absorb(l)
            }
            val bl = mutableListOf<Block>()
            j.optJSONArray("blocks")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { bl += Block(it.getLong(0), it.getLong(1), it.getLong(2)) } }
            s.blocks += CfPolicy.mergeBlocks(bl)
            j.optJSONArray("cools")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { s.cools += Cool(it.getLong(0), it.getLong(1)) } }
            s.notified = j.optBoolean("nt")
            s.lastExp = j.optString("le")
            loadEvents(j, s)
            nets[n] = s
            if (bl.size != s.blocks.size) AppLog.i(TAG, "تحويل بيانات وضع التوفير: ${byIp.size} عنوان ← ${s.lanes.size} موقع · ${bl.size} قفلة ← ${s.blocks.size}")
        }
        lastSave = 0
        save(force = true)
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
                s.lanes.forEach { (k, l) ->
                    ls.put(k, JSONObject().put("n", l.name).put("u", l.used).put("a", l.activeMs).put("lu", l.lastUse).put("sp", l.spentAt)
                        .put("bl", l.blockedAt).put("le", l.learn).put("pr", l.probes).put("np", l.nextProbe).put("lf", l.lastFailProbe).put("ex", l.experiment).put("cf", l.confirmed)
                        .put("pz", l.pre))
                }
                val ips = JSONObject(); s.ipSite.forEach { (ip, site) -> ips.put(ip, site) }
                val (bl, co) = synchronized(s) { s.blocks.toList() to s.cools.toList() }
                val ev = synchronized(s) { s.events.toList() }
                val qv = synchronized(s) { s.quiet.toList() }
                o.put(n, JSONObject().put("lanes", ls).put("ips", ips)
                    .put("ev", JSONArray(ev.map { JSONArray(listOf(it.at, it.sites, it.bytes, it.sessionMs, it.conns10m, it.maxConnBytes, it.maxConnMs)) }))
                    .put("qv", JSONArray(qv.map { JSONArray(listOf(it.at, it.sites, it.bytes, it.sessionMs, it.conns10m, it.maxConnBytes, it.maxConnMs)) }))
                    .put("pc", s.preCount)
                    .put("blocks", JSONArray(bl.map { JSONArray(listOf(it.bytes, it.activeMs, it.at)) }))
                    .put("cools", JSONArray(co.map { JSONArray(listOf(it.lowMs, it.highMs)) }))
                    .put("nt", s.notified).put("le", s.lastExp))
            }
            sp(c).edit().putString(KEY, o.toString()).apply()
        }
    }
}
