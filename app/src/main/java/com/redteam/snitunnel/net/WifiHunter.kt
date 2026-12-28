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
 * 2.99.52 — «مستكشف الواي فاي» (طلب علي): على الواي فاي مفيش حجب، كل المواقع شغّالة لكن ساعات بطيئة جداً. فمستكشف المسارات هنا مابيدوّرش على
 * طريق «بيعدّي» — بيقيس كل الطرق ويختار **الأسرع**: أنهي اسم موقع وبروتوكول ومنفذ وعنوان المشغّل سايبه بسرعته الكاملة.
 *
 * الحسابات في [WifiHunterMath]، والمراحل في [WifiHunterRace]، والقياس في [WifiHunterMeter]، والطرق في [WifiHunterPlan].
 * 2.99.56 (problems.md #113): «Hysteria2 وAmneziaWG فقط»، وعمق البحث ([Depth])، واحتياطي من الطرق المقبولة ([WifiHunterBrain]).
 * 2.99.63 «مستكشف العناوين» (طلب علي، problems.md #125): الأهم **عناوين كتير مختلفة** بتوصل 1 Mbps، مش كام طريق على نفس العنوان. فقبل السباق
 * بنمسح عناوين Cloudflare ([sweep]) ونقيس اللي وصل لخادمك فعلاً، والعنوان بيتعدّ مرة واحدة مهما كان له منافذ وأنواع.
 * النتيجة بتتحفظ لكل شبكة واي فاي لوحدها، والاتصال عليها بيبدأ بأسرع طريق ([forConnect]). بيشتغل لما علي يدوس بس.
 */
object WifiHunter {
    private const val TAG = "WifiHunter"
    /** النتيجة القديمة مابتتستخدمش في الاتصال (المشغّل بيغيّر سياسته) */
    private const val FRESH_MS = 14L * 24 * 3600_000
    /** شبكة واي فاي طلعت بتحجب: اليوم ده مستكشف الحجب هو اللي يشتغل عليها على طول */
    private const val BLOCKED_MS = 24 * 3600_000L
    private const val KNOWN = 6
    /** في بحث العناوين المحفوظ بيدخل للمقارنة بس: المطلوب عناوين جديدة */
    private const val KNOWN_ADDR = 3
    /** «مستكشف الأرقام»: كام عنوان محفوظ يتقاس معاهم، وكام عنوان في الدفعة */
    private const val KNOWN_NUMS = 3
    private const val NUMS = 12
    /** عناوين زيادة عن المطلوب: مش كل اللي وصل للخادم سرعته كفاية */
    private const val EXTRA = 8
    /** الطريق المقبول اللي مااتقاسش تاني بيفضل احتياطي أسبوع */
    private const val KEEP_MS = 7 * 24 * 3600_000L
    private const val MAX_SAVED = 150
    /** أقل عدد في أول سباق حتى لو كل حاجة اتقاست قريب */
    private const val MIN_PLAN = 16
    private const val CF_NEW = 9
    /** أقل من كده مايكفيش قياس محترم */
    private const val MIN_BYTES = 25_000_000L

    /**
     * عمق البحث — اختيار المستخدم. [NORMAL] محسوب من حد اليوم ([HuntRings.DAY_BUDGET])؛ التانيين هو اللي طلبهم وعارف
     * استهلاكهم، فليهم حدهم. [goal] = كام عنوان جديد مختلف (وفي «Hysteria2 وAmneziaWG فقط» كام طريق: كلهم على عنوان واحد).
     * [patience] = كام محاولة من غير ولا طريق مقبول قبل ما نقول مفيش.
     */
    enum class Depth(val bytes: Long, val min: Int, val goal: Int, val patience: Int) {
        NORMAL(WifiHunterRace.MAX_BYTES, 4, 10, 30), DEEP(300_000_000, 10, 25, 60), MAX(600_000_000, 25, 50, 100)
    }

    /** [MAYBE] = عيّنة صغيرة سريعة، لسه ماتأكدتش */
    enum class Dot { FAST, SLOW, MAYBE }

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
        val noAwg: Boolean = false, val quitting: Boolean = false,
        /** 2.99.57: سرعة أسرع 4 وهم شغّالين مع بعض (0 = مااتقاستش) */
        val together: Double = 0.0,
        /** كل طريق اتجرّب بالترتيب — نقط الشاشة */
        val dots: List<Dot> = emptyList(),
        /** 2.99.61 (الخريطة): الطريق اللي بيتقاس دلوقتي، وكل اللي اتقاس في البحث ده، وكام طريق بطيء اتخطّى */
        val now: WifiWay? = null, val all: List<WifiScore> = emptyList(), val skipped: Int = 0,
        /** 2.99.63: بنعدّ عناوين مختلفة (false = طرق، زي قبل كده) · كام عنوان اتفحص قبل القياس، وكام وصل للخادم · كام واحد جديد في البحث ده */
        val byAddr: Boolean = false, val swept: Int = 0, val reached: Int = 0, val fresh: Int = 0,
        /** 2.99.64 «مستكشف الأرقام»: عناوين رقمية بس · مركز البحث · كل دايرة وكل مجموعة بأرقامها · عناوين كانت محفوظة قبل البحث ده · الرفع بيتنظّم؟ */
        val numbers: Boolean = false, val center: String = "", val circles: List<NumberHunt.Circle> = emptyList(), val groups: List<NumberHunt.Row> = emptyList(),
        val had: Set<String> = emptySet(), val paced: Boolean = false,
        /** 2.99.68: وصلت للخادم بس أبطأ من الحد، واحد لكل عنوان. مابتظهرش في النتيجة: «السرب» بس بيستخدمها */
        val slow: List<WifiScore> = emptyList()
    ) {
        /** سطور البحث ده ([list] مقسومة): عناوين جديدة، وعناوين كانت محفوظة */
        val fresher: List<WifiScore> get() = list.filter { it.way.addr !in had && (it.at == 0L || it.at == at) }
        val older: List<WifiScore> get() = list.filter { it.way.addr in had || it.at != 0L && it.at != at }
        /** كام عنوان مختلف (أو طريق) وصل للحد */
        val accepted: Int get() = if (byAddr) WifiHunterMath.addresses(rows) else rows.count { it.accepted }
        /** اللي بيتعرض: سطر لكل عنوان */
        val list: List<WifiScore> get() = if (byAddr) WifiHunterMath.onePer(rows) else rows.filter { it.accepted }.sortedByDescending { it.mbps }

        /** 0..1 على كل المراحل */
        val progress: Float get() {
            val x = done.toFloat() / maxOf(of, 1)
            if (phase == WifiHunterRace.Phase.MORE) return depth?.let { d -> 0.4f + 0.6f * maxOf(x, bytes.toFloat() / d.bytes, sec / (d.min * 60f)).coerceAtMost(1f) } ?: 1f
            return (if (depth != null && phase != WifiHunterRace.Phase.DONE) 0.4f else 1f) * when (phase) {
                WifiHunterRace.Phase.SWEEP -> 0.01f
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
    /** آخر اختيار في القسم: «Hysteria2 وAmneziaWG فقط»؟ (العمق مابيتحفظش: 1000 ميغابايت مايتصرفوش بدوسة قديمة) */
    // 2.99.63: المفتاح جديد — القديم كان مفتوح من نفسه، والاتنين دول عنوان واحد بس، فمش هما اللي بيجيبوا عناوين كتير
    fun udpOnly(ctx: Context) = sp(ctx).getBoolean("udp_only_2", false)
    fun setUdpOnly(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("udp_only_2", on).apply()
    /** 2.99.64: بيدوّر على إيه؟ أرقام Cloudflare بس (الافتراضي)، أو كل الطرق والأسماء، أو Hysteria2 وAmneziaWG */
    enum class Mode { NUMBERS, ALL, UDP }
    fun mode(ctx: Context) = if (udpOnly(ctx)) Mode.UDP else if (sp(ctx).getBoolean("numbers", true)) Mode.NUMBERS else Mode.ALL
    fun setMode(ctx: Context, m: Mode) { setUdpOnly(ctx, m == Mode.UDP); if (m != Mode.UDP) sp(ctx).edit().putBoolean("numbers", m == Mode.NUMBERS).apply() }
    /** «ابحث حول عنوان»: آخر عنوان المستخدم كتبه للشبكة دي (فاضي = أسرع عنوان معروف) */
    fun around(ctx: Context, netKey: String): String = sp(ctx).getString("ar_$netKey", "").orEmpty()
    fun setAround(ctx: Context, netKey: String, ip: String) = sp(ctx).edit().putString("ar_$netKey", ip).apply()
    /** ذاكرة «مستكشف الأرقام» للشبكة دي: الدواير والمجموعات (فاضية = لسه مابدأش) */
    fun numbers(ctx: Context, netKey: String): NumberHunt = NumberHunt(NumberHunt.ranges()).load(sp(ctx).getString("num_$netKey", null), System.currentTimeMillis())
    fun forgetNumbers(ctx: Context, netKey: String) = sp(ctx).edit().remove("num_$netKey").apply()

    /** AmneziaWG مش هيدخل القياس دلوقتي؟ (النفق الشغّال بنفس مفتاحه) */
    fun awgInUse() = onAwg()
    /** المستخدم اختار طريقة بإيده على الشبكة دي: كلمته بتمشي على «أسرع طريق» لحد قياس جديد أو «اتصل بأسرع طريق» */
    fun userPicked(ctx: Context) { sp(ctx).edit().remove(PIN).apply(); NetworkMemory.current(ctx).first.let { if (handles(it)) sp(ctx).edit().putLong("p_$it", System.currentTimeMillis()).remove("tm_$it").apply() } }
    /** مستكشف الحجب لقى إن الخادم نفسه هو الواقف ← الشبكة دي مابتحجبش، ومانفتكرش إنها كده 24 ساعة */
    fun notBlocked(ctx: Context, netKey: String) { if (sp(ctx).contains("b_$netKey")) sp(ctx).edit().remove("b_$netKey").apply() }

    /** الطريقة اللي مستكشف المسارات نفسه ثبّتها («Hysteria2 وAmneziaWG فقط»): دي بس اللي بنغيّر اسمها ومنفذها حسب الشبكة ([variants]) */
    private const val PIN = "pin"
    @Volatile private var quitAt = 0L

    /** في مرحلة الاحتياطي: بيخلّص القياس الحالي ويحفظ اللي لقاه. قبلها أو بعدها بيقف على طول، ولو كان لقى طرق سريعة بيحفظها */
    fun stop() {
        val s = _state.value
        if (s.running && s.phase == WifiHunterRace.Phase.MORE && isRunning() && (quitAt == 0L || System.currentTimeMillis() - quitAt < 12_000)) {
            if (quitAt == 0L) quitAt = System.currentTimeMillis()
            _state.value = s.copy(quitting = true, status = "جارٍ حفظ ما وُجد…"); return
        }
        job?.cancel(); job = null
        meter?.stop()
        val app = ServerTester.appContext
        val end = _state.value.copy(running = false, quitting = false, status = "توقّف")
        _state.value = end
        if (s.running && s.accepted > 0 && app != null) {
            val at = System.currentTimeMillis()
            val t = end.copy(at = at, phase = WifiHunterRace.Phase.DONE, best = s.rows.first { it.accepted }, rows = s.rows.sortedByDescending { it.accepted })
            save(app, t); learn(app, s.netKey, s.all, lineOf(s)); _state.value = t
        } else if (s.running && app != null) learn(app, s.netKey, s.all, lineOf(s))   // البطيء اللي عرفناه مايتعادش المرة الجاية
    }

    /** قياسات اتاخدت قبل ما «منظّم الرفع» يفتح في نص البحث (#126) */
    @Volatile private var loaded: Set<String> = emptySet()

    private class Ask(val connect: Boolean, val depth: Depth, val udpOnly: Boolean, val again: Boolean, val numbers: Boolean, val center: String?)

    /**
     * [connect]: من زر الاتصال — لو مش متصل، اتصل بالفايز على طول. من شاشة مستكشف المسارات النتيجة بتتعرض والمستخدم هو اللي يوصّل.
     * [udpOnly] = Hysteria2 وAmneziaWG بس · [again] (2.99.61) = «من المجموعة الأولى»: يقيس حتى اللي طلع بطيء قريب
     */
    @JvmOverloads
    fun start(ctx: Context, serverKey: String, connect: Boolean = false, depth: Depth = Depth.NORMAL, udpOnly: Boolean = false, again: Boolean = false, numbers: Boolean = false, center: String? = null) {
        if (isRunning()) return
        val app = ctx.applicationContext
        if (!sp(app).getBoolean("clean64", false)) { SpeedBook.dropSlow(app); CfDeep.forgetWifi(app); sp(app).edit().putBoolean("clean64", true).apply() }
        ServerTester.appContext = app
        ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val (netKey, net) = NetworkMemory.current(app)
        quitAt = 0; loaded = emptySet()
        _state.value = State(running = true, serverKey = serverKey, netKey = netKey, net = net, status = "جارٍ التجهيز…", udpOnly = udpOnly)
        com.redteam.snitunnel.vpn.HuntService.follow(app)   // 2.99.65 (#128): يكمّل والشاشة مقفولة
        val me = System.nanoTime(); turn = me; val t0 = System.currentTimeMillis()
        // بيتكتب من الأول: لو النظام قفل التطبيق في النص، التقرير يقول إنه بدأ وماخلصش
        note(app, netKey, t0, "بحث ${stamp(t0)} على $net: بدأ ولم يصل إلى نهايته بعد (ما زال يعمل، أو أُغلق التطبيق أثناءه).")
        job = scope.launch {
            val pacer = UploadPacer.Hunt(app, netKey)   // 2.99.64 (#126): رفع التطبيقات مايزحمش القياس
            try { if (!hunt(app, serverKey, netKey, net, Ask(connect, depth, udpOnly, again, numbers, center), pacer)) handOff(app, serverKey, connect) }
            catch (e: CancellationException) { throw e }
            catch (_: NetChanged) {
                val s = _state.value
                val kept = s.phase == WifiHunterRace.Phase.MORE && s.accepted > 0
                if (kept) save(app, s.copy(at = System.currentTimeMillis()))
                fail("تغيّرت الشبكة أثناء القياس." + if (kept) " حُفظت الطرق التي وُجدت." else " أعد البحث على الشبكة الجديدة.")
            }
            catch (e: Exception) { AppLog.e(TAG, "انقطع مستكشف الواي فاي", e); fail(e.message ?: e.toString()) }
            finally {
                // بحث جديد بدأ قبل ما ده يخلص؟ الحالة بقت بتاعته
                val s = _state.value
                if (turn == me) runCatching { note(app, netKey, t0, tale(s, depth, t0, System.currentTimeMillis(), pacer.note())) }
                pacer.close()
            }
        }
    }
    @Volatile private var turn = 0L

    /** ولا طريق فتح: دي شبكة بتحجب، ودي شغلة مستكشف الحجب. الخط نفسه واقع؟ هو برضه اللي بيشخّص */
    private fun handOff(app: Context, serverKey: String, connect: Boolean) = try {
        passing = true   // ConnectionHunter.start بيسأل takes: المرة دي بتاعته حتى لو الخط نفسه واقع
        AppLog.w(TAG, "ولا طريق فتح على هذه الشبكة — أسلّم إلى مستكشف الحجب")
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

    /**
     * 2.99.63: [want] عنوان Cloudflare جديد بيوصل لخادمك فعلاً (اتصال وشهادة ورد الخادم، حوالي 5 كيلو للواحد). [skip] = محفوظ أو اتقاس قريب.
     * الترتيب: عنوان من كل مجموعة الأول.
     */
    private suspend fun sweep(app: Context, bases: List<ServerProfile>, netKey: String, want: Int, skip: Set<String>, seeds: List<String>, found: (Int) -> Unit): CfDeep.Found? {
        val ask = WifiHunterPlan.cfWays(bases).firstNotNullOfOrNull { CfDeep.Ask.of(it) } ?: return null
        var n = 0
        return CfDeep.find(app, ask, want, netKey, gentle = false, maxBytes = want * 9_000L + 200_000, maxMs = 25_000, seeds = seeds.filter { it !in skip }, skip = skip) { found(++n) }
    }

    /** عناوين Cloudflare للمقارنة: الأسرع في القياسات القديمة الأول، وبعدها عنوان من كل نطاق كبير */
    private fun cfIps(app: Context, netKey: String, seen: Set<String>): List<String> =
        (HunterTools.cfstIps(app, netKey).take(3) + CfIps.goodNow(3) + AddressBook.hosts(app, 20, netKey).take(4) + ServerTester.CF_IPS.filterIndexed { i, _ -> i % 2 == 0 })
            .map { it.trim() }.filter { AddressPool.v4(it) != null && AddressPool.isCloudflare(it) }.distinct()
            // 2.99.61: القايمة اتقاست؟ عناوين تانية من نطاقات Cloudflare بدل ما نعيد نفسها
            .let { l -> if (l.count { it !in seen } >= CF_NEW) l else l + AddressPool.randomCloudflare(CF_NEW).filter { it !in l } }

    /** false = ولا طريق فتح */
    private suspend fun hunt(app: Context, serverKey: String, netKey: String, net: String, ask: Ask, pacer: UploadPacer.Hunt): Boolean {
        val connect = ask.connect; val udpOnly = ask.udpOnly
        // العميق اختيار صريح بحدّه هو؛ العادي من حد اليوم
        val room = if (ask.depth == Depth.NORMAL) HuntRings.DAY_BUDGET - HuntRings.spentToday(app, netKey) else ask.depth.bytes
        // عاوز يتصل، مش يقيس: المحفوظ كفاية
        if (room < MIN_BYTES && connect && saved(app, netKey)?.serverKey == serverKey && VpnStateHolder.status.value in IDLE) {
            AppLog.i(TAG, "بلغ القياس حد اليوم — الاتصال بأسرع طريق محفوظ")
            _state.value = saved(app, netKey) ?: State()
            if (ProfileStore.get(app).pinnedId.value == null) again(app, netKey); return true
        }
        if (room < MIN_BYTES) return true.also { fail("بلغ القياس على $net حد ${HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت لهذا اليوم. يُستأنف غداً، أو اختر البحث العميق الآن.") }
        // النفق الشغّال نفسه AmneziaWG؟ قياس طريق بنفس المفتاح هيخطف اتصاله من الخادم
        val awgBusy = onAwg()
        val every = bases(app, serverKey).filter { !(awgBusy && it.protocol.isAwg) }
        val bases = if (udpOnly) every.filter { it.protocol.isHysteria || it.protocol.isAwg } else every
        val old = saved(app, netKey)?.takeIf { it.serverKey == serverKey }?.rows.orEmpty()
        // «اتصل» عاوز نت دلوقتي، و«Hysteria2 وAmneziaWG فقط» كلهم على عنوان واحد ← نعدّ طرق. غير كده نعدّ عناوين
        val addrs = !udpOnly && WifiHunterPlan.cfWays(bases).isNotEmpty(); val byAddr = addrs && !connect
        _state.value = _state.value.copy(byAddr = addrs, had = if (addrs) old.filter { it.accepted }.map { it.way.addr }.toSet() else emptySet())
        // 2.99.64: الهاتف بيرفع حاجة دلوقتي؟ الرفع يتنظّم الأول، وبعده القياس (#126)
        if (!connect) { _state.value = _state.value.copy(status = "يتأكد أن الخط هادئ قبل القياس…"); if (pacer.settle()) _state.value = _state.value.copy(paced = true) }
        // نبدأ من أسرع اللي في دفتر السرعة، وبعده نتيجة آخر بحث
        val book = SpeedBook.load(app, netKey)
        val nums = if (byAddr && ask.numbers) numbers(app, netKey) else null
        val known = (book.filter { it.fast }.sortedByDescending { it.mbps }.map { it.way.id } + old.filter { it.stage == 3 || it.accepted }.map { it.way.id }).distinct()
            .mapNotNull { WifiHunterPlan.of(it, bases) }.filter { nums == null || it.way.family == WifiHunterPlan.CF }.let { l -> if (nums != null) l.distinctBy { it.way.addr }.take(KNOWN_NUMS) else if (byAddr) l.distinctBy { it.way.addr }.take(KNOWN_ADDR) else l.take(KNOWN) }
        // 2.99.61 (طلب علي، problems.md #122): البطيء اللي اتقاس من أقل من 3 أيام بيتساب، والأسماء والعناوين اللي لسه ماتجرّبتش بتاخد مكانه
        val t = System.currentTimeMillis()
        val slow = if (ask.again) emptyMap() else SpeedBook.slow(book, t)
        val seen = if (ask.again) emptySet() else SpeedBook.seen(book, t)
        val ips = cfIps(app, netKey, seen); val mine = HuntRings.mine(app).sortedBy { it in seen }
        val ahead = known.map { it.way.id }.toSet()
        val spare = WifiHunterPlan.spare(bases, mine, seen, HuntRings.wifiNames(app))
        // العناوين اللي تتساب: المحفوظة، واللي اتقاست قريب (سريعة أو بطيئة)
        val had = if (!byAddr || ask.again) emptySet() else old.filter { it.accepted }.map { it.way.addr }.toSet()
        val hit = ArrayList<Pair<String, Int>>(); val gone = HashSet<String>(); var swept = 0
        var scored = emptyList<WifiScore>()
        /** السرعات اللي اتقاست لحد دلوقتي تدخل «مستكشف الأرقام»: هي اللي بتقوله يروح فين بعد كده */
        fun teach(save: Boolean) {
            val h = nums ?: return
            scored.filter { it.way.family == WifiHunterPlan.CF }.groupBy { it.way.addr }.forEach { (a, l) -> AddressPool.v4(a)?.let { h.speed(it, l.maxOf { x -> x.mbps }) } }
            _state.value = _state.value.copy(circles = h.circles(), groups = h.rows())
            if (save) sp(app).edit().putString("num_$netKey", h.json()).apply()
        }
        if (nums != null) {
            (book.filter { it.fair || it.fast }.map { it.way to it.mbps } + old.map { it.way to it.mbps }).filter { it.first.family == WifiHunterPlan.CF }.forEach { (w, m) -> AddressPool.v4(w.addr)?.let { nums.hint(it, m) } }
            val c = ask.center?.let { AddressPool.v4(it) } ?: nums.fastest().takeIf { it > 0 }
            if (c != null) nums.around(c) else nums.seed(ips.mapNotNull { AddressPool.v4(it) })
            _state.value = _state.value.copy(numbers = true, center = c?.let { CfPicker.str(it) }.orEmpty())
            teach(false)
        }
        val probe = WifiHunterPlan.cfWays(bases).firstNotNullOfOrNull { CfDeep.Ask.of(it) }
        suspend fun more(n: Int): List<Pair<String, Int>> {
            val was = hit.size
            if (nums != null && probe != null) {
                teach(true)
                var x = 0
                // دفعات صغيرة: كل دفعة بتتقاس قبل ما نختار اللي بعدها
                val f = CfDeep.around(app, probe, netKey, nums, minOf(n, NUMS)) { _state.value = _state.value.copy(reached = was + ++x, status = "يفحص عناوين جديدة: ${was + x} تصل إلى خادمك") }
                val new = f.good.map { it.ip to it.port }.filter { gone.add(it.first) }
                hit += new; swept += f.tried; _state.value = _state.value.copy(swept = swept, reached = hit.size)
                teach(true)
                return new
            }
            val f = sweep(app, bases, netKey, n, seen + had + gone, if (was == 0) ips else emptyList()) { x -> _state.value = _state.value.copy(reached = was + x, status = "يبحث عن عناوين تصل إلى خادمك: ${was + x}") } ?: return emptyList()
            val new = CfDeep.spread(f.good).map { it.ip to it.port }.filter { gone.add(it.first) }
            hit += new; swept += f.tried; _state.value = _state.value.copy(swept = swept, reached = hit.size)
            return new
        }
        if (byAddr) {
            _state.value = _state.value.copy(depth = ask.depth, phase = WifiHunterRace.Phase.SWEEP, status = "يبحث عن عناوين تصل إلى خادمك…")
            // الفحص ماقدرش يوصل لحاجة؟ القايمة المعروفة تدخل السباق زي ما كانت، والقياس هو اللي يحكم
            if (more(ask.depth.goal + EXTRA).isEmpty()) hit += ips.filter { nums == null || AddressPool.v4(it) != null }.map { it to 443 }
        }
        // العنوان اللي بنبحث حوله بيتقاس دايماً، حتى لو كان بطيء إمبارح
        val plan = (known + WifiHunterPlan.fresh(if (nums != null) WifiHunterPlan.buildNums(bases, hit) else if (byAddr) WifiHunterPlan.buildAddr(bases, hit, mine.take(4), seen) else if (udpOnly) WifiHunterPlan.buildUdp(bases, mine.take(6), seen, spare) else WifiHunterPlan.build(bases, ips, mine.take(4), seen, spare), slow.filterKeys { nums == null || !it.contains("|${_state.value.center}|") }, if (byAddr) 0 else MIN_PLAN)).distinctBy { it.way.id }
        if (plan.isEmpty()) return true.also { fail(if (udpOnly) "لا يوجد Hysteria2 ولا AmneziaWG متاح للقياس في هذا الخادم الآن." else "لا توجد طريقة تصلح للمقارنة في هذا الخادم. اربط خادمك ثم اجلب الطرق.") }
        // من زر الاتصال: السباق بس — هو عاوز نت دلوقتي، مش يجمّع احتياطي
        // والسريع المحفوظ أصلاً مابيتعدّش تاني: العدد المطلوب = طرق جديدة
        val have = if (ask.again) emptySet() else old.filter { it.accepted }.map { it.way.id }.toSet() - ahead
        val pool = if (connect) emptyList() else if (byAddr) WifiHunterPlan.poolAddr(bases, hit) else WifiHunterPlan.pool(bases, ips, mine.take(12), spare).filter { it.way.id !in have }.let { WifiHunterPlan.fresh(it, slow, ask.depth.goal * 3) }
        val skipped = slow.keys.count { id -> plan.none { it.way.id == id } && pool.none { it.way.id == id } }
        val control = if (!udpOnly) emptyList() else (old.filter { it.accepted }.mapNotNull { WifiHunterPlan.of(it.way.id, every) } + WifiHunterPlan.build(every, ips))
            .filter { it.way.family == WifiHunterPlan.REALITY || it.way.family == WifiHunterPlan.CF }.distinctBy { it.way.family }
        val items = ConcurrentHashMap((pool + control + plan).associateBy { it.way.id })
        val more = if (pool.isEmpty()) null else WifiHunterRace.Deep(pool.map { it.way }, ask.depth.goal, minOf(ask.depth.bytes, room), ask.depth.min * 60_000L, ask.depth.patience, control.map { it.way },
            byAddr = byAddr, had = had, refill = { n -> if (byAddr) WifiHunterPlan.poolAddr(bases, more(n + EXTRA).ifEmpty { if (nums != null) more(n + EXTRA) else emptyList() }).onEach { items[it.way.id] = it }.map { it.way } else emptyList() },
            hints = book.filter { it.sure && System.currentTimeMillis() - it.at < SpeedBook.RECENT_MS }.associateBy { it.way.id }.let { b -> pool.mapNotNull { p -> b[p.way.id]?.let { p.way to it.fast } } })
        _state.value = _state.value.copy(depth = ask.depth.takeIf { more != null }, noAwg = awgBusy, skipped = skipped)
        AppLog.i(TAG, "بدأ على $net: ${plan.size} طريقاً (${known.size} معروف)" + (if (udpOnly) " — Hysteria2 وAmneziaWG فقط" else "") +
            (if (byAddr) " — $swept عنواناً فُحص و${hit.size} للقياس، والمحفوظ ${had.size}" else "") + (if (more != null) " — ثم احتياطي من ${pool.size} تركيبة (${ask.depth})" else "") + (if (skipped > 0) " — تخطّى $skipped طريقاً بطيئاً قيس قريباً" else "") + if (awgBusy) " — من غير AmneziaWG (النفق الحالي يستخدمه)" else "")
        val lanes = WifiHunterLanes({ p -> p.protocol.isAwg && onAwg() }) { items[it]?.profile }
        var early: String? = null
        val m = WifiHunterMeter(lanes)
        meter = m
        val t0 = m.now()
        var kept = 0
        try {
            val o = WifiHunterRace(m, plan.map { it.way }, known.map { it.way.id }.toSet(),
                cross = { kept -> WifiHunterPlan.cross(kept, items.values.toList()).onEach { items[it.way.id] = it }.map { it.way } },
                maxBytes = minOf(WifiHunterRace.MAX_BYTES, room), deep = more, quit = { quitAt > 0 }
            ) { s ->
                if (NetworkMemory.current(app).first != netKey) throw NetChanged()
                // من زر الاتصال: اتصل بأسرع واحد من أول كام طريق فتحوا، والقياس يكمّل والمستخدم شغّال
                if (connect && early == null && VpnStateHolder.status.value in IDLE) firstWay(s.scores)?.let { w -> items[w.way.id]?.let { early = w.way.id; launchVpn(app, it.profile) } }
                show(s, m.used, ((m.now() - t0) / 1000).toInt())
                if (pacer.openedAt > 0 && !_state.value.paced) {
                    // المنظّم اشتغل في نص البحث: اللي طلع بطيء قبله ممكن يكون مظلوم، فمايتكتبش عليه حاجة
                    _state.value = _state.value.copy(paced = true)
                    loaded = s.scores.filter { !it.accepted }.map { it.way.id }.toSet()
                    s.scores.filter { it.way.id in loaded }.forEach { x -> AddressPool.v4(x.way.addr)?.let { nums?.forget(it) } }
                }
                if (nums != null) { scored = s.scores.filter { it.way.id !in loaded }; teach(false) }
                // بحث نص ساعة ممكن يتقطع (بطارية، النظام قفل التطبيق): اللي اتلقى بيتحفظ أول بأول
                if (s.phase == WifiHunterRace.Phase.MORE) _state.value.let { if (it.accepted >= kept + 5) { kept = it.accepted; save(app, it.copy(at = System.currentTimeMillis())); learn(app, netKey, s.scores, lineOf(it)) } }
            }.run()
            finish(app, o, items, ask, early)
            return o.best != null || udpOnly
        } finally { runCatching { teach(true) }; if (meter === m) meter = null; m.stop(); lanes.closeAll(); if (ask.depth == Depth.NORMAL) HuntRings.spend(app, netKey, m.used) }
    }

    /** كل اللي اتقاس يدخل دفتر السرعة؛ وعناوين Cloudflare سرعتها تتكتب في دفتر العناوين كمان */
    private fun learn(app: Context, netKey: String, all: List<WifiScore>, line: Double) = runCatching {
        val l = all.filter { it.way.id !in loaded }
        SpeedBook.add(app, netKey, SpeedBook.of(l, System.currentTimeMillis(), line))
        l.filter { it.way.family == WifiHunterPlan.CF && it.stage >= 2 && it.ok }.groupBy { it.way.site }.values.map { x -> x.maxBy { it.mbps } }
            .forEach { AddressBook.record(app, it.way.site, true, it.respMs.toLong(), it.mbps, netKey, addIfMissing = it.accepted) }
    }.onFailure { AppLog.w(TAG, "دفتر السرعة", it) }

    /** أحسن سرعة للخط من غير نفق في البحث ده */
    private fun lineOf(s: State) = maxOf(s.line?.mbps ?: 0.0, s.sites.maxOfOrNull { it.second } ?: 0.0)

    private fun onAwg() = VpnStateHolder.status.value !in IDLE && VpnStateHolder.message.value.contains("AmneziaWG")
    private val IDLE = setOf(VpnStatus.DISCONNECTED, VpnStatus.ERROR)

    /** أول اتصال من الزر: الأسرع من أول [EARLY] طرق فتحوا (مش AmneziaWG: لسه هنقيسه، ونسختين بنفس المفتاح بيقطعوا بعض) */
    internal fun firstWay(l: List<WifiScore>): WifiScore? = l.filter { it.ok && !it.way.solo && it.way.id != WifiScore.LINE }.takeIf { it.size >= EARLY }?.minByOrNull { it.pageMs }
    private const val EARLY = 3

    private fun rank(l: List<WifiScore>, best: WifiScore?) = l.filter { it.ok }
        .sortedWith(compareByDescending<WifiScore> { it.way.id == best?.way?.id }.thenByDescending { it.accepted }.thenByDescending { it.stage }.thenBy { it.pageMs })

    private fun show(s: WifiHunterRace.Step, bytes: Long, sec: Int) {
        val status = when (s.phase) {
            WifiHunterRace.Phase.SWEEP -> "يبحث عن عناوين جديدة تصل إلى خادمك…"
            WifiHunterRace.Phase.LINE -> "قياس سرعة الخط من دون نفق…"
            WifiHunterRace.Phase.SCREEN -> "عيّنة صغيرة من كل طريق: ${s.done} من ${s.of}"
            WifiHunterRace.Phase.SEMI -> "قياس أدق لأسرع الطرق: ${s.done} من ${s.of}"
            WifiHunterRace.Phase.FINAL -> "الجولة النهائية: أسرع الطرق أمام الخط المباشر"
            WifiHunterRace.Phase.MORE -> if (quitAt > 0) "جارٍ حفظ ما وُجد…" else if (_state.value.byAddr) "يقيس العناوين: ${s.done} من ${s.of} · جُرّب ${s.tried}" else "يجمع طرقاً احتياطية: ${s.done} من ${s.of} · جُرّب ${s.tried}"
            WifiHunterRace.Phase.TEAM -> "يقيس أسرع الطرق وهي تعمل معاً…"
            WifiHunterRace.Phase.DONE -> "انتهى القياس"
        }
        _state.value = _state.value.copy(phase = s.phase, status = status, done = s.done, of = s.of, line = s.line.takeIf { it.ok },
            sites = s.sites.map { it.first to it.second.mbps }, rows = rank(s.scores, s.best), best = s.best, bytes = bytes, sec = sec, tried = s.tried, dots = dots(s.scores), now = s.now, all = s.scores,
            // 2.99.70 (#139): عدّاد «عناوين جديدة» يتحرّك في كل مرحلة ويطابق كارت النتيجة (كان بيفضل 0 في مرحلة الفحص)
            fresh = if (_state.value.byAddr) s.scores.filter { it.accepted && it.way.addr !in _state.value.had }.distinctBy { it.way.addr }.size
                else if (s.phase == WifiHunterRace.Phase.MORE || s.phase == WifiHunterRace.Phase.SWEEP) s.done else _state.value.fresh)
    }

    private fun dots(l: List<WifiScore>) = l.map { if (it.accepted) Dot.FAST else if (it.stage == 1 && it.mbps >= WifiHunterMath.GOOD) Dot.MAYBE else Dot.SLOW }

    /** الحكم في جملة واحدة، من اللي اتقاس فعلاً */
    fun say(v: WifiHunterMath.Verdict?): String = when (v) {
        WifiHunterMath.Verdict.FASTER -> "أسرع عنوان وُجد يعطيك سرعة أعلى من قياس الخط قبله."
        WifiHunterMath.Verdict.FULL_SPEED -> "أسرع طريق يعطيك سرعة الخط كاملة تقريباً."
        WifiHunterMath.Verdict.PARTIAL -> "هذا أسرع طريق عبر خادمك الآن، وسرعته قريبة من سرعة الخط."
        WifiHunterMath.Verdict.LINE_SLOW -> "الخط نفسه بطيء الآن، ولا يوجد طريق يزيد سرعته. اقترب من جهاز الواي فاي أو جرّب في وقت آخر."
        WifiHunterMath.Verdict.DIRECT -> "هذا أسرع طريق إلى خادمك وُجد حتى الآن. بحث جديد يكمل من حيث توقّف."
        WifiHunterMath.Verdict.ONLY -> "هذا أسرع طريق عبر خادمك. لم ينجح قياس الاتصال المباشر الآن، فلا توجد مقارنة به."
        WifiHunterMath.Verdict.NONE -> "لم يفتح أي طريق على هذه الشبكة: إما أنها تحجب الاتصال بخادمك أو أن الخادم متوقف. انتقل البحث إلى قسم «فودافون» ليحدد السبب."
        WifiHunterMath.Verdict.OFFLINE -> "لم يفتح أي طريق، والإنترنت نفسه لا يعمل على هذه الشبكة الآن. يستأنف البحث فور عودته."
        null -> ""
    }

    /** الحكم، وفي «Hysteria2 وAmneziaWG فقط» مفيش تحويل لمستكشف الحجب */
    fun headline(s: State): String = if (s.byAddr && s.at > 0 && s.fresher.isEmpty() && s.verdict != WifiHunterMath.Verdict.OFFLINE)
        "لم يُعثر على عناوين جديدة في هذا البحث." + (if (s.older.isNotEmpty()) " العناوين المحفوظة أدناه كما هي." else "") else if (s.udpOnly && s.verdict == WifiHunterMath.Verdict.NONE)
        "لم يفتح Hysteria2 ولا AmneziaWG على هذه الشبكة بأي اسم أو منفذ جُرّب." else say(s.verdict)

    /** قاعدة الحد ([WifiHunterMath.GOOD]): ولا طريق وصله — ليه، من اللي اتقاس بس */
    fun note(s: State): String {
        if (s.at == 0L || s.verdict == null || s.verdict == WifiHunterMath.Verdict.OFFLINE) return ""
        val min = "${WifiHunterMath.GOOD.toInt()} Mbps"
        if (s.accepted > 0) return ""
        val line = lineOf(s)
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
            tried = o.tried, control = o.control, quitting = false, together = o.together, dots = dots(o.scores), now = null, all = o.scores)
        // 2.99.70 (#135): «الشبكة بتحجب» يتسجّل بس لو الخط نفسه سليم وسريع وولا طريق فتح — مش لو الخط نفسه بطيء
        if (o.best == null && o.line.ok && o.line.mbps >= WifiHunterMath.GOOD && o.verdict != WifiHunterMath.Verdict.LINE_SLOW && !s.udpOnly)
            sp(app).edit().putLong("b_${s.netKey}", s.at).apply()
        _state.value = s
        AppLog.i(TAG, "انتهى على ${s.net}: ${o.verdict} · الخط ${f1(o.line.mbps)} Mbps · ${s.sec} ثانية · ${o.bytes / 1_000_000} MB · ${o.tried} طريقاً، ${s.accepted} مقبول · " + (o.control?.let { "نوع آخر: ${it.way.label} ${f1(it.mbps)} · " } ?: "") +
            s.rows.take(6).joinToString(" | ") { "${it.way.label} ${f1(it.mbps)}" })
        learn(app, s.netKey, o.scores, lineOf(s))
        val best = o.best ?: return
        save(app, s, o.scores.map { it.way.id }.toSet())
        saved(app, s.netKey)?.let { _state.value = s.copy(rows = it.rows, slow = it.slow) }   // ومعاهم الاحتياطي اللي من قياسات قبل كده
        items[best.way.id]?.let { TriedMethods.recordNew(app, it.profile, s.netKey, s.net, "الواي فاي") }
        if (com.redteam.snitunnel.vpn.HuntService.refused.value) com.redteam.snitunnel.vpn.HuntService.announce(app, true)
        // داس «اتصال»، فبيتصل مهما كان الحكم. متصل من بدري بغيره؟ يتنقل لو الفرق يستاهل قطع ثانيتين، ولو فصل بإيده بنسيبه
        val st = VpnStateHolder.status.value
        val now = o.scores.firstOrNull { it.way.id == early }?.takeIf { it.ok }?.mbps ?: 0.0
        if (connect && ProfileStore.get(app).pinnedId.value == null && (if (early == null || st == VpnStatus.ERROR) st in IDLE else st == VpnStatus.CONNECTED && early != best.way.id && best.mbps >= now * WORTH)) again(app, s.netKey)
    }

    // ---------- الحفظ: كل شبكة واي فاي ليها نتيجتها. أسماء وأرقام بس، والمفاتيح بتتاخد من الطرق المحفوظة وقت الاتصال ----------

    private fun json(s: WifiScore) = JSONObject().put("id", s.way.id).put("f", s.way.family).put("s", s.way.site).put("p", s.way.port).put("l", s.way.label)
        .put("st", s.stage).put("m", s.mbps).put("r", s.respMs).put("b", s.loadMs).put("u", s.upMbps).put("t", s.at).put("x", s.fails)

    private fun score(o: JSONObject) = WifiScore(WifiWay(o.getString("id"), o.getString("f"), o.optString("s"), o.optInt("p"), o.optString("l")),
        o.optInt("st"), o.optDouble("m", 0.0), o.optDouble("r", 0.0), o.optDouble("b", 0.0), o.optDouble("u", 0.0), at = o.optLong("t"), fails = o.optInt("x"))

    /** الجديد الأول، وبعده المقبول من قبل كده اللي مااتجرّبش المرة دي ([tested] = كل اللي اتجرّب، حتى اللي وقع) */
    private fun save(ctx: Context, s: State, tested: Set<String> = s.rows.map { it.way.id }.toSet()) {
        val old = saved(ctx, s.netKey)?.takeIf { it.serverKey == s.serverKey }
        val rows = merge(s.rows, old?.rows.orEmpty(), tested, s.at)
        store(ctx, s.copy(rows = rows, slow = slowOnes(s.all, old?.slow.orEmpty(), rows, tested, s.at)))
    }

    internal fun merge(now: List<WifiScore>, before: List<WifiScore>, tested: Set<String>, at: Long): List<WifiScore> {
        val fresh = now.map { it.copy(at = at, fails = 0) }
        val good = fresh.filterIndexed { i, r -> i == 0 || r.accepted }
        val keep = before.filter { it.accepted && it.way.id !in tested && at - it.at in 0..KEEP_MS }
        // القديم اتقاس في وقت تاني، فبيجي بعد الجديد. واللي مش مقبول كام واحد بس للمقارنة
        return (good + keep).take(MAX_SAVED) + (fresh - good.toSet()).take(6)
    }

    /** البطيء اللي بيوصل: الجديد الأول، والأسرع منه الأول. مابيدخلش فيه عنوان مقبول، ولا AmneziaWG (مفتاح واحد) */
    internal fun slowOnes(now: List<WifiScore>, before: List<WifiScore>, rows: List<WifiScore>, tested: Set<String>, at: Long): List<WifiScore> {
        val good = rows.filter { it.accepted }.map { it.way.addr }.toSet()
        val keep = before.filter { it.way.id !in tested && at - it.at in 0..KEEP_MS }
        return (now.filter { !it.accepted && it.mbps >= SLOWEST && it.way.id != WifiScore.LINE }.map { it.copy(at = at, fails = 0) } + keep)
            .filter { !it.way.solo && it.way.addr != WifiWay.SERVER && it.way.addr !in good }.sortedByDescending { it.mbps }.distinctBy { it.way.addr }.take(SwarmBrain.MAX)
    }
    /** أبطأ من كده مكسبه أقل من تمن الاتصال نفسه */
    private const val SLOWEST = 0.2

    private fun store(ctx: Context, s: State) {
        val o = JSONObject().put("at", s.at).put("key", s.serverKey).put("net", s.net).put("v", s.verdict?.name).put("bytes", s.bytes).put("sec", s.sec)
            .put("udp", s.udpOnly).put("n", s.tried).put("tg", s.together).put("ad", s.byAddr).put("sw", s.swept).put("rc", s.reached).put("nm", s.numbers).put("ce", s.center).put("hd", JSONArray(s.had)).put("pc", s.paced)
            .put("rows", JSONArray().also { a -> s.rows.forEach { a.put(json(it)) } }).put("slow", JSONArray().also { a -> s.slow.forEach { a.put(json(it)) } })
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
            udpOnly = o.optBoolean("udp"), tried = o.optInt("n"), together = o.optDouble("tg", 0.0),
            byAddr = o.optBoolean("ad", !o.optBoolean("udp")), swept = o.optInt("sw"), reached = o.optInt("rc"), numbers = o.optBoolean("nm"), center = o.optString("ce"), paced = o.optBoolean("pc"),
            had = o.optJSONArray("hd")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(), control = o.optJSONObject("ctl")?.let { score(it) },
            slow = o.optJSONArray("slow")?.let { a -> (0 until a.length()).map { score(a.getJSONObject(it)) } }.orEmpty())
    }.getOrNull()

    /** 2.99.60 («طرقي»): آخر شبكة واي فاي اتقاست (أحدث نتيجة محفوظة). null = مفيش */
    fun lastNet(ctx: Context): String? = sp(ctx).all.keys.filter { it.startsWith("r_") }
        .maxByOrNull { k -> runCatching { JSONObject(sp(ctx).getString(k, "{}") ?: "{}").optLong("at") }.getOrDefault(0) }?.removePrefix("r_")

    /** إعداد كل طريق في النتيجة [s]: رقمه ← الإعداد (اللي الخادم مابقاش عنده طريقته مابيرجعش) */
    fun profiles(ctx: Context, s: State): Map<String, ServerProfile> {
        val b = bases(ctx.applicationContext, s.serverKey)
        return s.rows.mapNotNull { r -> WifiHunterPlan.of(r.way.id, b)?.let { r.way.id to it.profile } }.toMap()
    }

    /** المستخدم حذف الطريق ده من «طرقي» */
    fun forget(ctx: Context, netKey: String, id: String) {
        val s = saved(ctx, netKey) ?: return
        val rows = s.rows.filter { it.way.id != id }
        if (rows.size == s.rows.size) return
        if (rows.isEmpty()) sp(ctx).edit().remove("r_$netKey").apply() else store(ctx, s.copy(rows = rows, best = rows[0]))
        val live = _state.value
        if (!live.running && live.netKey == netKey) _state.value = if (rows.isEmpty()) State() else live.copy(rows = rows, best = rows[0])
    }

    // ---------- 2.99.66 (problems.md #130): آخر بحث بيتحفظ دايماً، نجح ولا لأ، والتقرير بيعرضه على أي شبكة ----------

    private fun note(ctx: Context, netKey: String, at: Long, text: String) = sp(ctx).edit().putString("l_$netKey", JSONObject().put("at", at).put("t", text).toString()).apply()
    private fun stamp(at: Long) = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(at))
    /** خط واقع = 0.04 مش «0.0» */
    private fun f2(x: Double) = if (x <= 0) "فشل القياس" else if (x < 0.01) "أقل من 0.01" else "%.${if (x < 1) 2 else 1}f".format(Locale.US, x)

    /** حكاية البحث كلها في كام سطر: الخط من غير نفق، وكام عنوان وصل واتقاس، والأسرع، والمنظّم */
    internal fun tale(s: State, depth: Depth, from: Long, to: Long, pacer: String): String {
        val done = s.phase == WifiHunterRace.Phase.DONE && s.error == null
        val kind = if (s.numbers) "مستكشف الأرقام" + (if (s.center.isNotEmpty()) " حول ${s.center}" else "") else if (s.udpOnly) "Hysteria2 وAmneziaWG فقط" else if (s.byAddr) "مستكشف العناوين" else "كل الطرق"
        val fresh = if (s.byAddr) s.all.filter { it.accepted }.map { it.way.addr }.toSet().size else s.all.count { it.accepted }
        val top = s.all.filter { it.ok }.sortedByDescending { it.mbps }.take(5)
        return listOfNotNull(
            "بحث ${stamp(from)} على ${s.net}: $kind · ${when (depth) { Depth.NORMAL -> "عادي"; Depth.DEEP -> "عميق"; Depth.MAX -> "الأعمق" }} · ${(to - from) / 1000} ثانية · ${"%.1f".format(Locale.US, s.bytes / 1e6)} ميغابايت",
            if (done) "النتيجة: ${headline(s)} ${note(s)}".trim() else "لم يكتمل: ${s.error ?: s.status} (المرحلة ${s.phase})",
            if (s.line == null && s.sites.isEmpty()) "الخط من دون نفق: لم يُقَس" else "الخط من دون نفق: ${f2(lineOf(s))}" + (if (lineOf(s) > 0) " Mbps" else "") + (if (s.sites.isEmpty()) "" else " (${s.sites.joinToString(" · ") { "${it.first} ${f2(it.second)}" }})") +
                (s.line?.takeIf { it.respMs > 0 }?.let { " · يردّ خلال ${it.respMs.toInt()} ms" } ?: ""),
            (if (s.byAddr && s.swept > 0) "فُحص ${s.swept} عنواناً ووصل ${s.reached} إلى الخادم · " else "") + "قيس ${s.all.size} · ردّ ${s.all.count { it.ok }} · تأكّدت سرعته (${WifiHunterMath.GOOD.toInt()} Mbps فأكثر) $fresh",
            top.takeIf { it.isNotEmpty() }?.joinToString(" | ", "الأسرع: ") { "${it.way.label} ${f2(it.mbps)} Mbps، ${it.respMs.toInt()} ms" },
            pacer
        ).joinToString("\n")
    }

    /** آخر بحث على كل شبكة واي فاي، الأحدث الأول */
    fun last(ctx: Context, n: Int): List<Pair<String, String>> = sp(ctx).all.entries.filter { it.key.startsWith("l_") }
        .mapNotNull { e -> runCatching { JSONObject(e.value as String).let { Triple(e.key.removePrefix("l_"), it.getLong("at"), it.getString("t")) } }.getOrNull() }
        .sortedByDescending { it.second }.take(n).map { it.first to it.third }

    /** سطور «التقرير الكامل» (فاضي = ماحصلش بحث على أي واي فاي) */
    fun report(ctx: Context, netKey: String): String {
        val l = last(ctx, 3).map { it.second }
        // المحفوظ: الشبكة دي، ولو مفيش عليها حاجة (بيانات الجوال مثلاً) آخر واي فاي اتقاس
        val s = saved(ctx, netKey) ?: lastNet(ctx)?.let { saved(ctx, it) }
        if (l.isEmpty() && s == null) return _state.value.error?.let { "مستكشف الواي فاي: $it" }.orEmpty()
        return (if (l.isEmpty()) "" else l.joinToString("\n\n", "--- آخر بحث واي فاي ---\n", if (s == null) "" else "\n\n")) + (s?.let { kept(it) } ?: "")
    }

    private fun kept(s: State): String {
        return "--- المحفوظ من مستكشف الواي فاي (${s.net}، ${stamp(s.at)}) ---\n${headline(s)} ${note(s)}\n" + (if (s.udpOnly) "Hysteria2 وAmneziaWG فقط · " else "") + "جُرّب ${s.tried} · " + (if (s.byAddr) "عناوين مختلفة" else "المقبول") + " (${WifiHunterMath.GOOD.toInt()} Mbps فأكثر) ${s.accepted}" + (if (s.swept > 0) " · فُحص ${s.swept} ووصل ${s.reached}" else "") + "\nقبل ${ComboLife.fmt(maxOf(System.currentTimeMillis() - s.at, 60_000L))} · ${s.sec} ثانية · ${s.bytes / 1_000_000} ميغابايت · " +
            "الخط ${f1(s.line?.mbps ?: 0.0)} Mbps (${s.sites.joinToString(" · ") { "${it.first} ${f1(it.second)}" }})\n" +
            s.list.ifEmpty { s.rows }.take(if (s.byAddr) 25 else 8).joinToString("\n") { "• ${it.way.label}: ${f1(it.mbps)} Mbps · ${it.respMs.toInt()} ms · مرحلة ${it.stage}" }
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
        if (!handles(netKey)) return emptyList()
        val s = saved(ctx, netKey) ?: return emptyList()
        if (sp(ctx).getLong("p_$netKey", 0) > s.at || s.best == null || ConnectionHunter.serverKeyFor(ctx, chosen.id) != s.serverKey) return emptyList()
        return ready(ctx, s, 1 + BACKUPS).also { if (it.isNotEmpty()) AppLog.i(TAG, "أسرع طريق على هذه الشبكة: ${s.best.way.label} (${f1(s.best.mbps)} Mbps) + ${it.size - 1} احتياطي") }
    }
    private const val BACKUPS = 2

    /** الطريقة [p] مستكشف المسارات هو اللي ثبّتها؟ أسماؤها ومنافذها السريعة على الشبكة دي بالترتيب (نفس الطريقة ونفس الخادم). وإلا فاضي */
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

    // ---------- 2.99.57: «أسرع 4 مع بعض» (problems.md #114) ----------

    /** الطرق اللي تنفع للفريق: المقبولة، ومن Hysteria2 وAmneziaWG بس لو ده اللي اتطلب في البحث */
    private fun fits(s: State) = s.rows.filter { it.accepted && (!s.udpOnly || it.way.family == WifiHunterPlan.HY || it.way.family == WifiHunterPlan.AWG) }

    /** الأربعة اللي هيشتغلوا مع بعض (الأسرع الأول)، وعدد الاحتياطي اللي وراهم */
    fun teamOf(s: State): Pair<List<WifiScore>, Int> { val f = fits(s); val t = four(s, f); return t to spares(s, f, t).size }
    private fun four(s: State, f: List<WifiScore>, first: String? = null) = if (s.byAddr) WifiHunterMath.crew(f, first = first) else WifiHunterMath.team(f, first = first)
    /** AmneziaWG مايبقاش احتياطي: تاني نسخة منه بنفس المفتاح بتقطع الأولى */
    private fun spares(s: State, f: List<WifiScore>, t: List<WifiScore>): List<WifiScore> {
        val l = f.filter { r -> r !in t && r.way.family != WifiHunterPlan.AWG }.sortedByDescending { it.mbps }
        if (!s.byAddr) return l.take(SPARES)
        // عناوين غير الأربعة، كل واحد مرة. مفيش كفاية؟ طرق تانية على نفس العناوين أحسن من مفيش
        val (new, same) = WifiHunterMath.onePer(l).partition { r -> t.none { it.way.addr == r.way.addr } }
        return (new + if (new.size >= TeamBrain.SIZE) emptyList() else same).take(SPARES)
    }

    /** المستخدم اختار الفريق على الشبكة دي؟ ← الأربعة وبعدهم الاحتياطي، جاهزين للاتصال. فاضية = طريق واحد عادي */
    fun team(ctx: Context, netKey: String): List<TeamLane> {
        val first = sp(ctx).getString("tm_$netKey", null) ?: return emptyList()
        val s = saved(ctx, netKey) ?: return emptyList()
        if (!handles(netKey) || System.currentTimeMillis() - s.at > FRESH_MS) return emptyList()
        // حد السرعة شغّال: مفيش داعي نجمّع سرعة، والحد بيتحسب على طريق واحد
        if (SpeedLimit.isActive()) { AppLog.i(TAG, "حد السرعة مفعّل — اتصال بطريق واحد"); return emptyList() }
        val b = bases(ctx.applicationContext, s.serverKey)
        val rows = fits(s).filter { r -> WifiHunterPlan.of(r.way.id, b)?.let { Race.can(it.profile) } == true }
        val four = four(s, rows, first)
        val spare = spares(s, rows, four)
        val used = (four + spare).map { it.way.addr }.toSet()
        // 2.99.68: البطيء اللي بيوصل يكمّل «السرب» لحد 24
        val guests = if (s.udpOnly) emptyList() else s.slow.filter { it.way.addr !in used }.take((SwarmBrain.MAX - four.size - spare.size).coerceAtLeast(0))
        fun lane(r: WifiScore, guest: Boolean) = runCatching { TeamLane(r.way, r.mbps, WifiHunterPlan.of(r.way.id, b)!!.profile.also { require(!guest || Race.can(it)) }, lead = r.way.id == first, guest = guest) }.getOrNull()
        val l = (four + spare).mapNotNull { lane(it, false) }
        return if (l.size > 1) l + guests.mapNotNull { lane(it, true) } else emptyList()
    }

    // ---------- 2.99.68 «السرب» (problems.md #132) ----------

    /** كام عنوان ينفع يدخل السرب من النتيجة دي */
    fun swarmOf(s: State): Int { val (t, sp) = teamOf(s); return (t.size + sp + if (s.udpOnly) 0 else s.slow.size).coerceAtMost(SwarmBrain.MAX) }
    /** العدد اللي نفع آخر مرة على الشبكة دي (0 = مفيش) */
    fun swarmBest(ctx: Context, netKey: String): Int = sp(ctx).getInt("sw_$netKey", 0)
    fun swarmBest(ctx: Context, netKey: String, n: Int) = sp(ctx).edit().putInt("sw_$netKey", n).apply()
    /** سرعة الخط من غير نفق في آخر بحث (0 = مش معروفة) */
    fun lineMbps(ctx: Context, netKey: String): Double = saved(ctx, netKey)?.let(::lineOf) ?: 0.0
    /** كل واحد فيهم مخرج في نفس المحرّك، فالعدد ده رخيص */
    private const val SPARES = 24

    /**
     * 2.99.58: طرق نفس الخادم على **بيانات الجوال** ([CellHelp]) — اللي نجحت عليها قبل كده الأول، وبعدها اللي مااتجرّبتش.
     * من غير AmneziaWG: مفتاح واحد، ونسخة تانية منه بتقطع اللي شغّالة في الفريق.
     */
    fun cellWays(ctx: Context): List<ServerProfile> = runCatching {
        val app = ctx.applicationContext; val net = NetworkMemory.cellKey(app)
        val key = saved(app, NetworkMemory.current(app).first)?.serverKey ?: return emptyList()
        val mine = ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll()).firstOrNull { it.key == key }?.profiles.orEmpty().filter(ConnectionHunter::eligible)
        val l = (mine + bases(app, key)).distinctBy { it.id }.filter { !it.protocol.isAwg && Race.can(it) && !NetworkMemory.isDead(app, it.id, net) }
        val rank = NetworkMemory.rank(app, l.map { it.id }, net)
        l.sortedWith(compareBy<ServerProfile> { ConnectionHunter.expected(app, net, it) == 2 }.thenBy { NetworkMemory.stat(app, it.id, net).ok == 0 }.thenBy { rank.indexOf(it.id) })
            .take(3).map { RealitySni.pick(app, it, net) }
    }.getOrElse { AppLog.w(TAG, "طرق بيانات الجوال", it); emptyList() }

    /** يتصل بأسرع 4 مع بعض، وعلى الشبكة دي زر الاتصال بيفضل يعمل كده. [id] = يبدأ بالموقع ده. طريق واحد بس؟ اتصال عادي بيه */
    fun connectTeam(ctx: Context, id: String? = null): Boolean {
        val app = ctx.applicationContext
        val s = current(app) ?: return id != null && connect(ctx, id)
        val four = four(s, fits(s), id)
        if (four.size < 2 || id != null && four[0].way.id != id || SpeedLimit.isActive()) return connect(ctx, id)
        val p = WifiHunterPlan.of(four[0].way.id, bases(app, s.serverKey))?.profile ?: return false
        if (VpnService.prepare(app) != null) return false
        sp(app).edit().putString("tm_${s.netKey}", id ?: "*").apply()
        use(app, s.netKey, p, pin = s.udpOnly)
        return true
    }

    private fun current(app: Context) = _state.value.takeIf { it.best != null && !it.running && it.netKey == NetworkMemory.current(app).first } ?: saved(app, NetworkMemory.current(app).first)
    /** من زر الاتصال: بنفس اللي المستخدم اختاره قبل كده على الشبكة دي (الفريق أو طريق واحد) */
    private fun again(app: Context, netKey: String) = if (sp(app).contains("tm_$netKey")) connectTeam(app) else connect(app)

    /** طريق الموقع ده من دفتر السرعة: أحسن منفذ متقاس، وإلا المنفذ الأنجح هنا. null = الخادم مافيهوش طريقة تنفع */
    fun wayFor(ctx: Context, serverKey: String, netKey: String, site: SpeedBook.Site): WifiItem? {
        val app = ctx.applicationContext; val b = bases(app, serverKey)
        val id = site.best?.way?.id ?: if (b.any { it.protocol.isHysteria }) "h|${site.name}|${SpeedBook.likelyPort(SpeedBook.load(app, netKey))}" else "a|${site.name}"
        return WifiHunterPlan.of(id, b)
    }

    /** 2.99.61 (الخريطة): أسماء Reality اللي الخادم بيقبلها، ومنافذ Hysteria2 التانية، وعنده طريق Cloudflare؟ */
    class Known(val names: List<String>, val ports: List<Int>, val cf: Boolean)
    fun known(ctx: Context, serverKey: String): Known = bases(ctx.applicationContext, serverKey).let { b ->
        val r = b.firstOrNull(WifiHunterPlan::isReality); val h = b.firstOrNull { it.protocol.isHysteria }
        Known(r?.let { (listOf(it.vSni.trim()) + YtNames.ALL).filter { n -> n.isNotBlank() }.distinct() }.orEmpty(), h?.let(WifiHunterPlan::ports).orEmpty(), b.any { ConnectionHunter.isCfRoute(it) })
    }

    /** 2.99.61: كام طريق بطيء هيتخطّاه البحث الجاي على الشبكة دي */
    fun willSkip(ctx: Context, netKey: String): Int = SpeedBook.slow(SpeedBook.load(ctx, netKey), System.currentTimeMillis()).size

    /** أسماء للدفتر لسه ماتقاستش على الشبكة دي */
    fun bookNames(ctx: Context, serverKey: String): List<String> = bases(ctx.applicationContext, serverKey).let { b ->
        if (b.none { it.protocol.isHysteria || it.protocol.isAwg }) emptyList() else WifiHunterPlan.udpNames(b, HuntRings.mine(ctx)) }

    /** «اتصل به» من الدفتر: الموقع السريع بيقود الأربعة، والبطيء أو الجديد بيتوصّل بيه لوحده (اختيار المستخدم) */
    fun connectSite(ctx: Context, serverKey: String, netKey: String, site: SpeedBook.Site): Boolean {
        val app = ctx.applicationContext
        val w = wayFor(app, serverKey, netKey, site)?.way ?: return false
        val s = saved(app, netKey)?.takeIf { it.serverKey == serverKey }
        val at = System.currentTimeMillis()
        val row = WifiScore(w, 2, site.best?.mbps ?: 0.0, at = site.best?.at ?: at)
        // مش في نتيجة آخر بحث؟ يتضاف لها، والاتصال بيمشي زي أي طريق فيها
        if (s?.rows?.none { it.way.id == w.id } != false) {
            val t = (s ?: State(serverKey = serverKey, netKey = netKey, net = NetworkMemory.current(app).second, at = at, best = row, phase = WifiHunterRace.Phase.DONE)).let { it.copy(rows = it.rows + row, best = it.best ?: row) }
            store(app, t); if (!_state.value.running) _state.value = t
        }
        return if (site.kind == SpeedBook.Kind.FAST) connectTeam(app, w.id) else connect(app, w.id)
    }

    /** «قِس الآن»: 2 ميجابايت من الموقع ده عبر الخادم. بيرجّع السرعة (0 = مافتحش)، أو null = مش ممكن دلوقتي */
    suspend fun measure(ctx: Context, serverKey: String, netKey: String, site: SpeedBook.Site): Double? {
        val app = ctx.applicationContext
        val item = wayFor(app, serverKey, netKey, site) ?: return null
        if (isRunning() || item.way.solo && onAwg() || NetworkMemory.current(app).first != netKey) return null
        ServerTester.appContext = app; ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val lanes = WifiHunterLanes({ p -> p.protocol.isAwg && onAwg() }) { item.profile }
        val m = WifiHunterMeter(lanes)
        return try {
            m.prepare(listOf(item.way))
            val v = if (m.open(item.way) == null) 0.0 else m.down(item.way, 2_000_000, 3000, 3).mbps
            SpeedBook.add(app, netKey, listOf(SpeedBook.Entry(item.way, v, System.currentTimeMillis(), true)))
            AppLog.i(TAG, "دفتر السرعة: ${item.way.label} ${f1(v)} Mbps")
            v
        } finally { m.stop(); lanes.closeAll(); HuntRings.spend(app, netKey, m.used) }
    }

    /** يتصل بأسرع طريق، أو بالطريق [id] من القايمة (وبيبقى هو الأول على الشبكة دي). متصل بغيره؟ يفصل ويرجع. false = إذن الـ VPN لسه مااتاخدش */
    fun connect(ctx: Context, id: String? = null): Boolean {
        val app = ctx.applicationContext
        val s = current(app) ?: return false
        val row = (if (id == null) s.best else s.rows.firstOrNull { it.way.id == id }) ?: return false
        val p = WifiHunterPlan.of(row.way.id, bases(app, s.serverKey))?.profile ?: return false
        if (VpnService.prepare(app) != null) return false
        if (row.way.id != s.best?.way?.id) {
            val t = s.copy(best = row, rows = listOf(row) + s.rows.filter { it.way.id != row.way.id })
            store(app, t); if (_state.value.best != null && !_state.value.running) _state.value = t
        }
        sp(app).edit().remove("tm_${s.netKey}").apply()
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
}
