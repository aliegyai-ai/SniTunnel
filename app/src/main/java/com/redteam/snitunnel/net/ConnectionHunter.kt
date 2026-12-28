package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerGroup
import com.redteam.snitunnel.profile.ServerGroups
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

/**
 * مستكشف المسارات: «دوّر لحد ما يشتغل» لسيرفر واحد.
 *
 * بيجرّب تركيبات (طريقة × عنوان × منفذ) بترتيب ذكي، وكل تركيبة بتعدّي على 3 مراحل من الأرخص للأغلى:
 *   1) فتح المنفذ (TCP)   2) المصافحة (TLS/WebSocket/XHTTP)   3) اتصال كامل + صفحة HTTPS حقيقية من جوه النفق
 * بيقف بس لما المرحلة 3 تنجح، أو لما المستخدم يوقفه، أو لما يوصل لحد الاستهلاك ويسأل.
 * التركيبة الناجحة بتتحفظ لكل شبكة لوحدها، وبتتحط في طريقة «Hunter · الشبكة» وتبقى النشطة.
 *
 * 2.53: طرق Xray اللي بتعدّي عبر Cloudflare (VLESS / Trojan / VMess — WebSocket وXHTTP وغيرهم).
 * 2.54: + Hysteria2 (أسماء SNI) وAmneziaWG (أسماء I1) وDNSTT وGooseRelay (آخر حل) — دول بيروحوا للمرحلة 3 على طول.
 * 2.57: DNSTT اتشال من مستكشف المسارات (اتقفل على السيرفر)، وHysteria2 بيتجرّب كمان على UDP 53.
 * 2.56: تقنيات TLS — لو المنفذ مفتوح والمصافحة اتقطعت (غالباً فلتر على الـ SNI)، بيعيد نفس التركيبة بـ
 *       Fragment، وFragment + حروف SNI مختلطة، وبصمة TLS عشوائية (مرحلة 3 على طول لأن الفحص العادي مابيطبّقش التقنيات).
 * 2.69: فحص المنافذ أول خطوة — قبل الجولة الأولى على كل شبكة (وكل 30 دقيقة) بيفحص منافذ Cloudflare الـ 13
 *       على عنوان Cloudflare واحد (والتاني للي مارِدّش بس)، ومنافذ السيرفر المباشرة (22 و443 و9443).
 *       منافذ Cloudflare المقفولة بتتشال من الجولة، والنتيجة بتتحفظ لكل شبكة. UDP مالوش فحص (Hysteria2 وAWG زي ما هم).
 * 2.70: أدوات مستكشف المسارات (HunterTools): طبيب الشبكة + Nmap قبل الجولة، صحة السيرفر، أسماء أوسع بذاكرة لكل شبكة،
 *       وبعد النجاح: عناوين احتياطي والسيرفر شاهد. الطرق اللي هتقع بتتأخر في الترتيب (مابتتشالش).
 * 2.72: (1) **النجاح الحقيقي** — المرحلة 4: أي تركيبة بتعدّي المرحلة 3 بتتأكد 90 ثانية (5 مواقع مختلفة + تنزيل 200 كيلو كل مرة)
 *       قبل ما تتحسب. اللي تفشل في التأكيد بترتاح ساعتين. (2) **العمر**: التركيبات المحفوظة بتتجرّب بالأطول عمراً، والمرتاحة آخر حاجة.
 *       (3) التركيبات التانية اللي عدّت المرحلة 3 في نفس الدفعة بتتحفظ «احتياطي» للخدمة. (4) **UDP كل 3 جولات** لو مقفول.
 *       (5) **الفحص الميت مايتحفظش**: لو ولا عنوان Cloudflare ردّ في الجولة، الفشل مابيتسجّلش على العناوين والمنافذ (غالباً النت واقع).
 * 2.73: **مابيقفش أبداً لحد ما يلاقي** (قرار علي): الجولة اللي بعدها بتبدأ بعد 3 ثواني بس، وحد الـ 50 ميجا بقى إشعار
 *       كل 50 ميجا بدل ما يقف ويسأل. الطريقة الوحيدة للوقوف: المستخدم يدوس. ولو فحص المنافذ طلع كله مقفول، بيجرّب
 *       عنوانين كمان من اللي نجحوا من قبل قبل ما يحكم.
 * 2.75: **فحص سريع للقديم + بحث عن الجديد بس** (قرار علي «ب»):
 *       (1) أول ما يبدأ على شبكة: كل طريقة اشتغلت من قبل (الطرق المجرَّبة + نجاحات مستكشف المسارات) بتتجرّب مرة سريعة
 *           (المرحلة 3 بس). الشغّالة بتتعلّم «شغّالة الآن»، والواقفة «توقفت على هذه الشبكة». ده **مش نجاح** لمستكشف المسارات.
 *       (2) بعدها بيدوّر على تركيبات **مالهاش سجل** بس (أي بصمة معروفة بيتخطّاها)، والطرق الأساس من مفاتيح «خادمي».
 *       (3) كل جديد بيعدّي التأكيد (90 ثانية) بيتحفظ «جديدة ✨» في الطرق المجرَّبة + إشعار، و**يواصل مستكشف المسارات البحث** من غير
 *           ما يتصل ولا يقف. الوقوف من المستخدم بس.
 * 2.77: **دواير البحث** (طلب علي — [HuntRings]): كل جولة = دايرة، من الأضيق للأوسع (فودافون ← خدماتها ← الاتصالات المصرية ←
 *       مواقع مصرية ← حكومية ← عربية ← اتصالات عربية ← عالمية ← البحث الواسع القديم). في كل دايرة: Cloudflare = كل مواقعها
 *       اللي على Cloudflare كعناوين (فحص المنفذ رخيص)، وUDP = عيّنة 3 أسماء تمويه. لو حاجة عدّت ← جولة تعمّق في نفس الدايرة
 *       (أسماء فرعية من الشهادة + جيران الـ IP)، وبعدين الدايرة اللي بعدها. «معروف» بقى = شغّال **على الشبكة دي** بس
 *       (طريق وقف هنا أو اشتغل على شبكة تانية بيتدوّر له). حد يومي لكل شبكة ([HuntRings.DAY_BUDGET]). بعد ما كل الدواير تخلص: بحث واسع
 *       بفترات بتطول (5 ← 15 ← 30 دقيقة)، وأي تغيير في الشبكة بيرجّعه للسرعة العادية.
 * 2.79: **نمسك في أي حاجة ممكن تنجح** (فكرة علي): (1) **بصمة الفشل** — كل فشل بيتصنّف (لا ردّ / رفض / قطع عند الاسم /
 *       وصل ولم يكمل…) ومستكشف المسارات بيرد على السبب: فلتر بالاسم ← تقنيات TLS بدري، وصل ولم يكمل ← نقل أو منفذ تاني على نفس
 *       العنوان. (2) **أنصاف النجاح بذرة** — التركيبة اللي قرّبت (عدّت المصافحة ووقعت بعدها، أو فشلت في التأكيد) بتتولّد
 *       منها نسخ بتغيير حاجة واحدة (منفذ / طريقة / تقنية) أول الجولة الجاية. (3) **مفيش ميت للأبد** — [HuntOdds]: درجة
 *       احتمال لكل عنوان ومنفذ واسم وتقنية على كل شبكة، بنجاح جزئي ونسيان وخريطة بالساعة، والترتيب بعيّنة عشوائية منها.
 * 2.80: النجاح القصير والجزئي بيتحفظوا (قسم لوحده) والخدمة بتجدّد الاتصال قبل الانقطاع المتوقع.
 * 2.81: **التلقيح المتبادل** — اللي نجح (أو شغّال الآن على الشبكة) في طريقة بيتجرّب في الطرق التانية: عنوان Cloudflare
 *       مع باقي البروتوكولات، واسم تمويه Hysteria2 ↔ AmneziaWG. و«الدائرة صفر» ([PhoneRing]) قبل كل الدواير، والدرجات
 *       بتبدأ من نتايج الشبكات التانية ([HuntOdds]).
 * 2.82: **الخادم شاهد قبل البحث** (فكرة 2) — مرة كل 6 ساعات لكل شبكة: هل الطلب بيوصل للخادم والرد بيتحجب، ولا مابيوصلش؟
 *       و**منافذ مباشرة بديلة لـ Reality** (2053 2083 2087 2096 من setup-cf-ports.sh، و5228 5223 993 995 465 587 8883 من
 *       server/direct-ports.sh لو اتشغّل) — بفحص منفذ رخيص الأول، فالمنفذ المقفول مابيكلّفش.
 * 2.83 (طلبات علي): (1) **مستكشف المسارات والاتصال مع بعض** — مستكشف المسارات مابيقفلش الـ VPN (التطبيق مستثنى منه، فتجاربه بتطلع على الشبكة
 *       الحقيقية، وكل تجربة ليها منفذ وملفات لوحدها). (2) **عدّاد للانتظار + «ابحث الآن»** ([searchNow]) وانتظار أقصر
 *       (2 ← 5 ← 15 دقيقة)، وبيصحى لوحده لو الشبكة اتغيّرت أو Cloudflare رجع يفتح. (3) **GooseRelay بدري** (مع أول دايرة)،
 *       و**سبب التخطّي ظاهر**. (4) **عنوان ناجح = تركيبة واحدة** — أول تركيبة تنجح على عنوان Cloudflare بتقفله في البحث على
 *       الشبكة دي، والنسخ الاحتياطي من عناوين تانية بس (ومفيش نسخ احتياطي بأسماء تمويه لـ UDP).
 * 2.84 (Rust — خطة علي): **فحص TLS** — قبل الجولة، محرك الفحص بيعمل مصافحة TLS خام باسمنا على كل عناوين Cloudflare في
 *       الجولة مرة واحدة (48 مع بعض)، واللي مابيوصلش بيتشال قبل ما ياخد دوره (وبصمته بتتسجّل، واللي اتقطع عند الاسم بيروح
 *       للتقنيات). **فحص QUIC** — منافذ Hysteria2 (الأساسي و53 و80 و8080 وعيّنة من نطاق التنقّل) بتتفحص بحزمة QUIC صغيرة
 *       قبل المحرّك الكامل: اللي بيرد يتقدّم، واللي مابيردّش يتأخر (مابيتشالش).
 * 2.86: Hysteria2 بيتجرّب كمان على UDP 80 و8080 (الخادم بيحوّلهم لـ 443).
 * 2.89 (من تقرير فودافون 2026-12-16 — مستكشف المسارات قال «Cloudflare مغلق» والـ VPN اتصل عبر Cloudflare بعدها بدقيقة):
 *       (1) حكم «Cloudflare مغلق» بيتشال فوراً لو أي اتصال عبر Cloudflare نجح ([cfWorks] — من الـ VPN أو من تجربة)، ومابيتحكمش
 *       بيه غير بعد تأكيد تاني بعد دقيقتين (وبفحص TLS باسمنا لو محرك الفحص موجود). (2) الفحص السريع: لو كل الطرق فشلت مع بعض
 *       = عطل شبكة لحظي — مابيتسجّلش «توقفت» لحد، وإعادة بعد دقيقة. (3) «فحص هادي» على داتا الموبايل (توازي أقل، وفاصل بين
 *       الدفعات، ومن غير عناوين إضافية في فحص المنافذ). وكل قفلة/فتحة لـ Cloudflare بتتسجّل بالوقت ([cfFlips]).
 *       (4) «عنوان ناجح = تركيبة واحدة» للمباشر كمان: Reality أو Hysteria2 شغّال على عنوان الخادم ← باقي منافذه مابتتجرّبش
 *       لحد ما يقف. (5) «كفاية كده»: 3 أنواع طرق شغّالة على الشبكة (Cloudflare والمباشر وUDP…) ← مستكشف المسارات يستنى 30 دقيقة
 *       ويتأكد منها بس.
 * 2.99.52: **السباق** ([RaceRun]) مكان الدفعات: كل الأشكال مع بعض (8 حارات على الداتا)، والميتة بتتعرف في 3 ثواني بدل 24. أول جولة
 *       ([Racer.opening]) = اللي اشتغل قبل كده + كل أشكال الطريق المباشر + عناوين Cloudflare جديدة ([CfDeep])، والترتيب من
 *       [SelfDiagnosis] (بيعرف نوع الحجب من غير الشاهد). أول رد حقيقي = «تعمل الآن» فوراً، والتأكيد 90 ثانية بيكمّل جنبه.
 *       الدواير بقت للي مالقاش حاجة في الافتتاح. مفيش انتظار دقيقة ولا دقيقتين: النت واقع ← بيستناه يرجع ويكمّل.
 */
object ConnectionHunter {

    data class Attempt(val label: String, val stage: Int, val ok: Boolean, val note: String = "")

    data class State(
        val running: Boolean = false,
        val serverKey: String = "",
        val net: String = "",
        val round: Int = 0,
        val tried: Int = 0,
        val passed1: Int = 0,
        val passed2: Int = 0,
        val bytes: Long = 0,
        val status: String = "",
        val recent: List<Attempt> = emptyList(),
        val winner: String? = null,
        val budgetHit: Boolean = false,
        val error: String? = null,
        /** نتيجة فحص المنافذ قبل الجولة (سطر للعرض) */
        val preCheck: String = "",
        /** 2.70: سطر أدوات مستكشف المسارات (الشبكة والسيرفر واللي اتأخر) */
        val tools: String = "",
        /** 2.72: التأكيد الشغّال دلوقتي (المرحلة 4) */
        val verify: Verify? = null,
        /** 2.72: «UDP مقفول — Hysteria2 وAmneziaWG في الجولة N» */
        val udpNote: String = "",
        /** 2.75: الفحص السريع — كام طريقة قديمة لسه شغّالة (من كام اتجرّبت) */
        val liveCount: Int = 0,
        val checked: Int = 0,
        /** 2.75.2: نفس الفحص بالطرق (كل طريق = كل نسخه) */
        val liveRoutes: Int = 0,
        val checkedRoutes: Int = 0,
        /** 2.75.2: Cloudflare مقفول على الشبكة (اتأكد بعناوين تانية) — بيتجرّب كل 30 دقيقة بس */
        val cfBlocked: Boolean = false,
        /** 2.75: الطرق الجديدة اللي لقاها في البحث ده */
        val found: List<String> = emptyList(),
        /** 2.99.39: آخر نجاح ينفع تتشغّل عليه «أدوات ما بعد النجاح» بزرار (اسم الطريقة) */
        val afterWinReady: String? = null,
        /** 2.77: الدايرة الحالية للعرض («الدائرة 3 من 9: مواقع مصرية») */
        val ring: String = "",
        /** 2.77: استهلاك البحث النهارده على الشبكة دي (الحد [HuntRings.DAY_BUDGET]) */
        val dayBytes: Long = 0,
        /** 2.79: بصمة الحجب على الشبكة دي للعرض («قطع عند الاسم 12 · لا ردّ 40 — …») */
        val traits: String = "",
        /** 2.79: نسخ معدّلة من محاولات قرّبت، اتحطت أول الجولة */
        val nearMiss: Int = 0,
        /** 2.80: طرق شغّالة جزئياً أو لفترة قصيرة لقاها في البحث ده */
        val partials: Int = 0,
        /** 2.83: الجولة الجاية امتى (0 = مش مستني) وليه: "idle" (مالقاش جديد) أو "budget" (حد اليوم) */
        val waitUntil: Long = 0,
        val waitWhy: String = "",
        /** 2.83: سبب التخطّي في الجولة للعرض */
        val skipped: String = "",
        /** 2.99.31: سطر «عقل مستكشف المسارات» للعرض (اتعلّم من كام تجربة، أوضح إشارة، تغيّر الحجب، وقف الجولة بدري) */
        val brain: String = "",
        /** 2.99.50: سطر «المحقّق» (نوع الحجب على الشبكة دي)، وتفاصيله لزرار ⓘ */
        val detective: String = "",
        val detectiveMore: String = "",
        /** 2.99.53: أول طريقة شغّالة اتأكد منها في البحث ده (محفوظة وردّت، أو جديدة واتأكدت) — زرار «اتصل» بعد ما مستكشف المسارات يقف */
        val ready: ServerProfile? = null
    )

    /** 2.72: تقدّم التأكيد للعرض */
    data class Verify(val label: String, val sec: Int, val of: Int, val sitesOk: Int, val sitesTried: Int, val bytes: Long, val line: String)

    const val HUNTER_PREFIX = "⚡ Hunter"
    const val BUDGET_BYTES = 50L * 1024 * 1024
    /** المستخدم وقّفه بإيده */
    internal const val STOPPED = "توقّف"

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    /** 2.99.61: المجموعة اللي البحث واقف عندها دلوقتي ([HuntRings.Ring.id]، أو [HuntLog.OPEN] في السباق الافتتاحي) */
    @Volatile private var station = HuntLog.OPEN

    // 2.79: بصمة الفشل على الشبكة الحالية (المرحلة 1 و2)، والانقطاع بعد كام ثانية في التأكيد
    private val whyCount = java.util.concurrent.ConcurrentHashMap<AddressPool.Why, Int>()
    private val dropSecs = java.util.concurrent.ConcurrentLinkedDeque<Int>()
    /** 2.82: سطر «الخادم شاهد» للشبكة الحالية */
    @Volatile private var witnessNote = ""
    /** 2.99.50: حكم المحقّق على الشبكة الحالية (null = مفيش حكم ينفع نرتّب بيه) */
    @Volatile private var verdict: InvestigatorRules.Verdict? = null
    /** 2.99.51 (#101): «توأم فودافون» — بيرتّب جوه درجة المحقّق، وبيتعلّم من كل محاولة (null = مفيش حكم أو النوع مش في الجدول) */
    @Volatile private var twin: Twin.Belief? = null
    @Volatile private var twinTable: Twin.Table? = null
    /** آخر حكم للمحقّق حتى لو «غير معروف» — نتايج المحاولات بتتسجّل بيه في التقرير عشان النوع الجديد يتضاف للتوأم */
    @Volatile private var lastVerdict: InvestigatorRules.Verdict? = null
    @Volatile private var detectiveBase = ""
    /** مفتاح الطريقة في التوأم ← نتايجها على الشبكة دي بالترتيب («✗✓») */
    private val twinTries = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** المتأخّر في الجولة دي (خدمته واقفة على الخادم مثلاً) — مابيتقدّمش حتى لو الشبكة بتعدّيه */
    @Volatile private var lateKinds: Set<String> = emptySet()
    /** التركيبات المرتاحة (فصلت مرتين أو فشلت في التأكيد) — بتفضل في الآخر خالص حتى لو الحكم في صفها */
    @Volatile private var restingKeys: Set<String> = emptySet()

    /** 2.82: منافذ Reality البديلة (كلها بتتحوّل لـ 443 على الخادم لو السكربتات اتشغّلت — المقفول بيتكشف بفحص المنفذ) */
    private val REALITY_ALT_PORTS = listOf(2053, 2083, 2087, 2096, 5228, 5223, 993, 995, 465, 587, 8883)

    /** الطرق المباشرة للخادم: الطريقة نفسها + (لـ Reality) نفس الطريقة على المنافذ البديلة */
    private fun directCands(b: ServerProfile): List<Cand> {
        val out = arrayListOf(Cand(b, b, ComboLife.routeLabel(b), "مباشر إلى الخادم", false))
        if (b.protocol.isXray && b.vSecurity.equals("reality", true))
            REALITY_ALT_PORTS.filter { it != b.vPort }.forEach { port ->
                val p = b.copy(vPort = port)
                out += Cand(b, p, ComboLife.routeLabel(p), "منفذ مباشر بديل", false)
            }
        return out
    }

    // 2.72 (#5): فشل المرحلة 1 بيتأجّل لآخر الجولة — بيتسجّل بس لو عنوان Cloudflare واحد على الأقل ردّ فيها
    private val pendingNeg = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Int>>()
    private val roundAlive = java.util.concurrent.atomic.AtomicInteger()

    private val TLS_PORTS = listOf(443, 2053, 2083, 2087, 2096, 8443)
    private val PLAIN_PORTS = listOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
    private const val PER_ROUND = 60
    /** 2.73: استراحة قصيرة بين الجولات (بس عشان نتيجة الجولة تتقري) — مفيش انتظار طويل */
    private const val ROUND_GAP_MS = 3_000L
    // تقدير تقريبي للاستهلاك (بايت) لكل مرحلة
    private const val COST_TCP = 400L
    private const val COST_FULL = 60_000L
    private const val PREF = "conn_hunter"
    /** 2.72: مدة التأكيد (النجاح الحقيقي) */
    const val VERIFY_SEC = 90
    /** 2.72: لو UDP مقفول على الشبكة، Hysteria2 وAWG بيتجرّبوا في الجولات 1 و4 و7… بس */
    private const val UDP_EVERY = 3
    /** فحص المنافذ بيتعاد كل 30 دقيقة على نفس الشبكة */
    private const val PRE_TTL = 30 * 60_000L
    /** منافذ السيرفر المباشرة (TCP) اللي بنشوفها واصلة ولا لأ: SSH وSSH-TLS وGooseRelay */
    private val DIRECT_PORTS = listOf(22, 443, 9443)

    /**
     * تركيبة واحدة. [cf] = طريقة عبر Cloudflare (عندها مرحلة 1 و2)؛ الباقي (UDP/DNS/Google) بيروح للمرحلة 3 على طول.
     * [profile] = الإعداد الكامل اللي هيتجرّب.
     */
    private data class Cand(val base: ServerProfile, val profile: ServerProfile, val label: String, val why: String,
                            val cf: Boolean, val host: String = "", val port: Int = 0, val trick: Boolean = false,
                            /** 2.70: "hy" أو "awg" لو التركيبة بتجرّب اسم — عشان ذاكرة الأسماء */
                            val nameKind: String = "", val name: String = "",
                            /** 2.77: id الدايرة اللي التركيبة جاية منها (فاضي = البحث الواسع) */
                            val ring: String = "")

    /** UPGRADE (2.79): المصافحة عدّت باسمنا والخادم ماكمّلش — قرّب جداً (مش فلتر بالاسم) */
    private enum class Outcome { PORT, HANDSHAKE, UPGRADE, FULL, WIN }

    /** تقنيات TLS لتركيبة اتقطعت عند المصافحة */
    private fun trickVariants(c: Cand): List<Cand> = listOf(
        Cand(c.base, c.profile.copy(vFragment = true), "${c.label} · Fragment", "تقنية TLS", false, c.host, c.port, trick = true),
        Cand(c.base, c.profile.copy(vFragment = true, vSniMixed = true), "${c.label} · Fragment + SNI مختلط", "تقنية TLS", false, c.host, c.port, trick = true),
        Cand(c.base, c.profile.copy(vFp = "randomized"), "${c.label} · بصمة عشوائية", "تقنية TLS", false, c.host, c.port, trick = true)
    ) + (
        // 2.99.36 (أدوات مستكشف المسارات): أشكال تقسيم أكتر — العقل بيعرف لوحده أنهي بيعدّي على كل شبكة
        TlsTricks.FRAG_MODES.keys.map { m ->
            Cand(c.base, c.profile.copy(vFragment = true, vFragMode = m), "${c.label} · Fragment ($m)", "تقنية TLS", false, c.host, c.port, trick = true)
        } +
        // ECH: Cloudflare بس (الاسم الحقيقي بيتشفّر جوه اسم Cloudflare العام)
        listOfNotNull(Cand(c.base, c.profile.copy(vEch = true), "${c.label} · ECH", "تقنية TLS", false, c.host, c.port, trick = true)
            .takeIf { c.cf && c.profile.vSecurity.equals("tls", true) && !isH3(c.profile) })
    )

    /**
     * 2.99.8: XHTTP على HTTP/3 عبر Cloudflare — QUIC بشكل Chrome على UDP (زي Hysteria2) بس لعنوان Cloudflare. Cloudflare بيسمع
     * QUIC على 443 بس، وتقنيات TLS (Fragment / SNI مختلط) بتاعة TCP مالهاش معنى هنا، ولو UDP مقفول على الشبكة بتستنى زي Hysteria2
     */
    private fun isH3(p: ServerProfile) = p.vNetwork == "xhttp" && p.vAlpn.trim() == "h3"

    private fun isCf(p: ServerProfile) =
        (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN || p.protocol == ProtocolType.VMESS) &&
            !p.vSecurity.equals("reality", true)

    /** أسماء I1 لـ AmneziaWG بالترتيب — yt3.ggpht.com أثبت نجاحه على داتا فودافون (problems.md #3) */
    // 2.99.22 (قرار علي 2026-12-20): أسماء يوتيوب بس — www.gstatic.com وwww.google.com اتشالوا
    private val AWG_NAMES = listOf("yt3.ggpht.com", "i.ytimg.com", "www.youtube.com", "s.ytimg.com")
    private val HY_SNIS = listOf("www.youtube.com", "yt3.ggpht.com", "s.ytimg.com", "i.ytimg.com")

    /** الطرق اللي مستكشف المسارات يقدر يدوّر لها في الإصدار ده */
    fun eligible(p: ServerProfile): Boolean = !p.name.startsWith(HUNTER_PREFIX) &&
        (isCf(p) || p.protocol.isHysteria || p.protocol.isAwg || p.protocol.isGoose || isDirectTcp(p))

    /** 2.75.2: طرق TCP مباشرة للخادم (Reality وSSH-TLS) — كانت موجودة على الخادم ومستكشف المسارات مش شايفها */
    private fun isDirectTcp(p: ServerProfile) =
        (p.protocol.isXray && p.vSecurity.equals("reality", true)) || p.protocol == ProtocolType.SSH_TLS

    fun isRunning() = job?.isActive == true

    private fun vpnConnected() = com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTED

    /** 2.99.39: آخر نجاح — «أدوات ما بعد النجاح» بقت بزرار (قرار علي) بدل ما تشتغل لوحدها */
    private class WinCtx(val serverKey: String, val c: Cand, val netKey: String, val serverIp: String)
    @Volatile private var lastWin: WinCtx? = null

    /**
     * 2.99.39: «أدوات ما بعد النجاح» بزرار: عناوين احتياطي جنب العنوان الناجح + صحة الخادم + الخادم شاهد + iperf3.
     * لازم تكون متصل. بترجع null لو بدأت، أو سبب لو ماينفعش.
     */
    fun runAfterWin(ctx: Context): String? {
        val w = lastWin ?: return "لا يوجد نجاح حديث لمستكشف المسارات"
        if (isRunning()) return "انتظر حتى يتوقف مستكشف المسارات"
        if (!vpnConnected()) return "اتصل أولاً ثم أعد المحاولة"
        val app = ctx.applicationContext
        val group = ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { it.key == w.serverKey } ?: return "لم يُعثر على الخادم"
        update { it.copy(afterWinReady = null, status = "أدوات ما بعد النجاح: جارٍ التأكد من ثبات الاتصال…") }
        afterWin(app, group, w.c, w.netKey, w.serverIp, stableSec = 15)   // انت متصل أصلاً — 15 ثانية كفاية
        return null
    }

    /**
     * 2.72: التركيبات اللي نجحت على الشبكة دي لنفس السيرفر (بإعدادها الكامل) — الخدمة بتستخدمها في النقل والاحتياطي.
     * الأحدث الأول؛ ComboLife بيرتّبها بالعمر.
     */
    fun combos(app: Context, netKey: String, credId: String): List<ServerProfile> {
        // الطرق ممكن تبقى تبع السيرفر بالـ credId أو بالمطابقة (ServerGroups) — بناخد الاتنين
        val groupBases = runCatching {
            ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
                .firstOrNull { it.key == credId }?.profiles?.map { it.id }?.toSet()
        }.getOrNull().orEmpty()
        return winners(app, netKey).mapNotNull { o ->
            val prof = o.optJSONObject("profile")?.let { runCatching { ServerProfile.fromJson(it) }.getOrNull() } ?: return@mapNotNull null
            prof.takeIf { (it.credId == credId || o.optString("base") in groupBases) && it.protocol.implemented }
        }.distinctBy { ComboLife.sig(it) }
    }

    /** السيرفر اللي الطريقة دي تبعه (لو مستكشف المسارات يقدر يشتغل عليه) */
    fun serverKeyFor(ctx: Context, profileId: String): String? {
        val app = ctx.applicationContext
        return ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { g -> g.profiles.any { it.id == profileId } && g.profiles.any(::eligible) }?.key
    }

    @Volatile private var wantLink = false

    /** 2.99.52: من **زر الاتصال** (مش من كارت مستكشف المسارات): يتصل على أول طريقة تردّ، والتأكيد والبحث يكمّلوا وانت متصل ([HuntLink]) */
    @Synchronized
    fun startAndConnect(ctx: Context, serverKey: String, blocked: Boolean = false) { wantLink = true; try { start(ctx, serverKey, blocked = blocked) } finally { wantLink = false } }

    /** أول سيرفر يقدر مستكشف المسارات يشتغل عليه */
    fun firstHuntable(ctx: Context): String? {
        val app = ctx.applicationContext
        return ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { g -> g.profiles.any(::eligible) }?.key
    }

    fun stop() {
        job?.cancel(); job = null
        _state.value = _state.value.copy(running = false, status = STOPPED, verify = null)
    }

    /**
     * [budgetBytes]: كل قد إيه يطلع إشعار الاستهلاك (2.73: مستكشف المسارات مابيقفش عنده).
     * [blocked] = الواي فاي ده فيه حجب فعلاً (مستكشف السرعة مالقاش حاجة) ← استكشاف الحجب نفسه، مش التحويل لمستكشف السرعة
     * [fresh] (2.99.53) = المستخدم طلب طرق **جديدة** بالذات ← الدواير بتكمّل حتى لو طريقة محفوظة ردّت. من غيرها بيقف عندها (problems.md #107)
     */
    fun start(ctx: Context, serverKey: String, budgetBytes: Long = BUDGET_BYTES, blocked: Boolean = false, fresh: Boolean = false) {
        if (isRunning()) return
        val app = ctx.applicationContext
        // 2.99.52: على الواي فاي السؤال «مين الأسرع؟» مش «مين بيعدّي؟»
        if (!blocked && WifiHunter.takes(app, com.redteam.snitunnel.NetworkMemory.current(app).first)) { WifiHunter.start(app, serverKey, connect = wantLink); return }
        ServerTester.appContext = app
        ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val carried = if (_state.value.serverKey == serverKey && _state.value.budgetHit) _state.value.bytes else 0L
        accounted = carried
        _state.value = State(running = true, serverKey = serverKey, bytes = carried, status = "جارٍ التجهيز…")
        val link = wantLink
        HuntLog.begin()
        com.redteam.snitunnel.vpn.HuntService.follow(app)   // 2.99.65 (#128): يكمّل والشاشة مقفولة
        job = scope.launch {
            try { hunt(app, serverKey, carried + budgetBytes, link, fresh) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                AppLog.e("Hunter", "مستكشف المسارات انقطع", e)
                _state.value = _state.value.copy(running = false, error = e.message ?: e.toString())
            }
            finally { saveBrain(app); runCatching { NetworkMemory.current(app).first.let { account(app, it); HuntLog.end(app, HuntLog.live.value.net.ifBlank { it }) } } }
        }
    }

    private fun update(f: (State) -> State) { synchronized(this) { _state.value = f(_state.value) } }

    private fun push(a: Attempt) = update { s -> s.copy(recent = (listOf(a) + s.recent).take(6)) }

    private suspend fun hunt(app: Context, serverKey: String, budget: Long, wantLink: Boolean, fresh: Boolean) {
        // 2.83: مابنقفلش الـ VPN — التطبيق مستثنى منه، فتجارب مستكشف المسارات بتطلع على الشبكة الحقيقية حتى والمستخدم متصل
        val store = ProfileStore.get(app)
        val group = ServerGroups.group(store.profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { it.key == serverKey }
        // 2.75: لو الخادم مربوط («خادمي»)، الطرق الأساس = مفاتيح الخادم بس (مش الطرق المحفوظة ولا اللي نجح من قبل)
        val keyBases = if (MyServer.credId(app) == serverKey) MyServer.methods(app).filter(::eligible) else emptyList()
        val bases = keyBases.ifEmpty { group?.profiles.orEmpty().filter(::eligible) }
        if (keyBases.isNotEmpty()) AppLog.i("Hunter", "الطرق الأساس من مفاتيح «خادمي»: ${keyBases.size}")
        if (bases.isEmpty() || group == null) {
            update { it.copy(running = false, error = "لا توجد طريقة يستطيع مستكشف المسارات تجربتها لهذا الخادم. اربط خادمك من «خادمي ومستكشف المسارات» ثم اجلب الطرق.") }
            return
        }
        AppLog.i("Hunter", "بدأ مستكشف المسارات لـ ${group.name}: ${bases.size} طريقة أساس")
        // 2.99.39 (قرار علي: «مش عاوز مستكشف المسارات يشتغل غير لما أنا أشغّله»): بيقف لوحده — لقى طرق، أو اتصلت، أو خلصت الدواير
        val startedConnected = vpnConnected()
        val link = if (wantLink) HuntLink(app) { NetworkMemory.current(app).first } else null
        fun connectedSinceStart() = !startedConnected && vpnConnected() && link?.active != true
        fun finish(msg: String) {
            AppLog.i("Hunter", "توقّف مستكشف المسارات: $msg")
            update { it.copy(running = false, status = msg) }
        }
        // IP السيرفر: من ملف السيرفر، أو من عنوان Hysteria2/AmneziaWG (دول بيروحوا للسيرفر مباشرة) — في الذاكرة بس
        val serverIp = (listOfNotNull(group.cred?.serverIp) + bases.map { it.serverIp } + bases.map { it.hyServer } + bases.map { it.awgEndpoint })
            .map { it.trim().substringBefore(':') }.firstOrNull { AddressPool.v4(it) != null }.orEmpty()
        // 5) صحة السيرفر قبل الجولة (على الواي فاي بس — على الداتا بنستخدم آخر نتيجة)
        update { it.copy(status = "جارٍ الكشف على الخادم…") }
        runCatching { HunterTools.healthBeforeHunt(app, group) }
        // 2.71: لوحة الأدوات — كل أداة: شغّالة/نجحت/فشلت/مش موجودة
        ToolBox.Log.reset(app, HunterTools.health(app, serverKey)?.optJSONArray("have")?.let { a -> (0 until a.length()).map { a.optString(it) } })
        val triedThisNet = HashSet<String>()
        var nextNotify = budget
        var lastNet = ""
        var round = 0
        var udpDead = false   // 2.72: جولة كاملة كل تجارب UDP فيها فشلت
        // 2.77: دواير البحث — جولة تعمّق في نفس الدايرة لو ظهرت إشارة، وتباطؤ لما كل الدواير تخلص
        var deepRing: String? = null
        var deepNames: List<String> = emptyList()
        var deepCf: List<Pair<String, String>> = emptyList()
        var idle = 0
        // 2.79: المحاولات اللي قرّبت (بذرة للجولة الجاية)
        val nearMiss = ArrayList<Cand>()
        // 2.81: اللي نجح أو شغّال — بيتلقّح في الطرق التانية أول الجولة الجاية
        val pollen = ArrayList<ServerProfile>()
        var racer: Racer? = null
        var resumed = false
        while (currentCoroutineContext().isActive) {
            if (connectedSinceStart()) { finish("تم الاتصال — توقّف مستكشف المسارات"); return }
            if (!online(app)) {
                update { it.copy(status = "لا يوجد اتصال بالإنترنت — في الانتظار") }
                delay(2_000); continue
            }
            val (netKey, netLabel) = NetworkMemory.current(app)
            if (netKey != lastNet) {
                triedThisNet.clear(); lastNet = netKey; round = 0; udpDead = false
                deepRing = null; deepNames = emptyList(); deepCf = emptyList(); idle = 0
                racer = null
                nearMiss.clear(); pollen.clear(); whyCount.clear(); dropSecs.clear(); witnessNote = ""; verdict = null
                twin = null; lastVerdict = null; twinTries.clear()
                update { it.copy(traits = "", nearMiss = 0, detective = "", detectiveMore = "", ready = null) }
            }
            account(app, netKey)
            // 2.77: الحد اليومي لكل شبكة (2.99.52: 300 ميجا) — بعده مستكشف المسارات بيستنى لحد بكرة أو لما الشبكة تتغيّر
            if (HuntRings.overBudget(app, netKey)) {
                val mb = HuntRings.DAY_BUDGET / (1024 * 1024)
                update { it.copy(net = netLabel, ring = "", dayBytes = HuntRings.spentToday(app, netKey),
                    status = "بلغ البحث على $netLabel حد $mb ميغابايت لهذا اليوم — يُستأنف غداً أو عند تغيّر الشبكة") }
                finish("بلغ البحث على $netLabel حد $mb ميغابايت لهذا اليوم — توقّف مستكشف المسارات")
                return
            }
            val bytes0 = _state.value.bytes
            if (bytes0 >= nextNotify) {
                notifyUsage(app, bytes0 / (1024 * 1024), netLabel)
                while (nextNotify <= bytes0) nextNotify += BUDGET_BYTES
            }
            round++
            // 2.99.52: أول جولة = سباق الافتتاح: اللي اشتغل قبل كده + كل أشكال الطريق المباشر + Cloudflare، كله مع بعض
            if (round == 1) {
                racer = Racer(app, group, netKey, netLabel, serverIp, bases, triedThisNet, link, ::connectedSinceStart)
                // 2.99.72 (#141): «أكمل البحث» بعد سباق افتتاحي كامل من قريب ← على المجموعات على طول، من غير ما يعيده كله
                resumed = !wantLink && HuntRings.openedRecently(app, netKey) &&
                    (fresh || HuntMap.loadCell(app, netKey).any { it.done > 0 || it.st == HuntMap.St.DONE })
                if (resumed) {
                    update { it.copy(net = netLabel, round = 1) }
                    AppLog.i("Hunter", "يكمل من المجموعات: السباق الافتتاحي خلص على $netLabel من قريب")
                } else {
                    station = HuntLog.OPEN; HuntLog.enter(app, netKey, HuntLog.OPEN, "ما نجح من قبل والطرق المباشرة")
                    val end = racer!!.opening()
                    account(app, netKey)
                    if (end == RaceRun.End.DONE) HuntRings.markOpened(app, netKey)
                    if (end == RaceRun.End.NO_INTERNET) {
                        if (!waitInternet(app, netKey, netLabel)) { finish("لا يوجد اتصال بالإنترنت على $netLabel — توقّف مستكشف المسارات"); return }
                        round = 0; continue
                    }
                    // الشبكة غابت لحظة والسباق وقف في نصه: لما ترجع نبدأه من الأول، مش نعدّي للدواير من غيره
                    if (end == RaceRun.End.STOPPED && racer!!.lostNet) round = 0
                    if (end == RaceRun.End.STOPPED) continue   // اتصل، أو الشبكة اتغيّرت، أو كفاية — أول الدايرة بتقرّر
                    val total = _state.value.found.size
                    if (total > 0) {
                        finish("وُجدت $total ${if (total == 1) "طريقة جديدة" else "طرق جديدة"} على $netLabel — توقّف مستكشف المسارات (تجدها في «طرقي»)")
                        return
                    }
                    // 2.99.53 (#107): طريقة محفوظة ردّت رد حقيقي = المستخدم عنده طريق شغّال. قبلها كان بيلف على كل الدواير (في المعمل 5–6 دقايق)
                    // ويقول «دون طرق جديدة» من غير ما يذكرها
                    val works = racer!!.oldWorking()
                    if (works.isNotEmpty() && !fresh) {
                        finish("تعمل الآن على $netLabel: ${works.joinToString(" و")} — توقّف مستكشف المسارات")
                        return
                    }
                    if (racer!!.serverDown) {
                        WifiHunter.notBlocked(app, netKey)
                        // 2.99.70 (#133): كل الطرق محجوبة إلا DNS (المنفذ 53) ← نوضّح السبب بدل «لا يردّ» المجرّدة. 2.99.74: DNSTT رجع، فالملاذ بقى شغّال.
                        val msg = if (HunterTools.dnsEscape(app, netKey))
                            "كل الطرق إلى خادمك محجوبة على $netLabel إلا DNS (المنفذ 53). الملاذ الأخير طريقة «SSH-DNSTT» — تمر داخل استعلامات DNS (بطيئة، للطوارئ)"
                        else "الشبكة تعمل لكن خادمك لا يردّ من أي طريق — تحقق من أنه يعمل، ثم أعد البحث"
                        finish(msg); return
                    }
                }
                // 2.81: اللي طلع شغّال الآن على الشبكة دي ← تلقيح
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.forEach { pollen += it.profile }
                // 2.99.50 (#100): المحقّق — نوع الحجب هنا إيه بالظبط (لو خدمة الشاهد متركّبة على الخادم)
                if (!investigate(app, group, bases, netKey, netLabel, serverIp)) {
                    // 2.82: الخادم شاهد (مرة كل 6 ساعات لكل شبكة)
                    update { it.copy(status = "الخادم شاهد: هل تصل طلبات هذه الشبكة إلى الخادم؟…") }
                    val w = runCatching { HunterTools.witnessBeforeHunt(app, group, netKey, serverIp) }.getOrNull()
                    witnessNote = witnessNoteOf(w)
                    if (w != null) update { it.copy(bytes = it.bytes + 30_000, traits = traitsLine()) }
                }
                racer!!.diagnose()
            }
            val race = racer ?: continue
            // 2.75.1: «معروف» بالطريق (النوع + المدخل) مش بالتمويه — اسم SNI أو عنوان Cloudflare تاني مش طريقة جديدة
            // 2.77 (قرار علي): «معروف» = طريق شغّال على الشبكة دي بس. اللي وقف هنا أو اشتغل على شبكة تانية بيتدوّر له
            val known = race.known.apply { clear()
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.forEach { add(ComboLife.routeSig(it.profile)) }
            }
            // 2.83 (طلب علي): «عنوان ناجح = تركيبة واحدة» — عناوين Cloudflare اللي عندها تركيبة شغّالة على الشبكة دي
            val winHosts = race.winHosts.apply { clear()
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() && isCf(it.profile) && it.profile.vServer.isNotBlank() }
                    .forEach { add(it.profile.vServer.trim().lowercase()) }
                // 2.89: والمباشر كمان — Reality/Hysteria2 شغّال على عنوان الخادم ← باقي منافذه مابتتجرّبش لحد ما يقف
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.mapNotNull { directKey(it.profile) }.forEach { add(it) }
            }
            skipLive.clear(); skipHosts.clear(); skipNotCf.set(0)
            // 2.89: «كفاية كده» — 3 أنواع طرق شغّالة هنا ← مابندوّرش على جديد؛ بنستنى 30 دقيقة ونتأكد منها (الفحص السريع)
            val fams = TriedMethods.load(app).filter { it.netKey == netKey && it.live() && !it.replied }.map { family(it.profile) }.toSet()
            brainLive = fams
            if (fams.size >= ENOUGH_FAMILIES || race.enough) {
                val names = fams.joinToString(" و") { FAMILY_NAMES[it] ?: it }
                update { it.copy(net = netLabel, round = round, status = "على $netLabel تعمل $names — يكفي؛ يتأكد منها كل 30 دقيقة") }
                finish("على $netLabel تعمل $names — يكفي، توقّف مستكشف المسارات")
                return
            }
            // الخطوة الأولى: فحص المنافذ على الشبكة دي (رخيص — أقل من 10 كيلو)
            val pre = preCheckResult(app, netKey)
            if (pre == null || System.currentTimeMillis() - pre.optLong("at") > PRE_TTL) {
                update { it.copy(net = netLabel, round = round, status = "جارٍ فحص المنافذ على $netLabel…") }
                preCheck(app, netKey, bases, serverIp)
            } else {
                update { it.copy(preCheck = preCheckLine(pre)) }
            }
            // 1) طبيب الشبكة: إيه المحجوب هنا (كل 30 دقيقة لكل شبكة) + 2.71: dnsx
            if (!HunterTools.netFresh(app, netKey)) {
                update { it.copy(status = "طبيب الشبكة يكشف على $netLabel…", bytes = it.bytes + 40_000) }
                ToolBox.Log.track("طبيب الشبكة", "جارٍ الكشف على $netLabel", { o -> HunterTools.netLine(o).removePrefix("الشبكة: ") }) {
                    HunterTools.netCheck(app, netKey, preHosts(app, netKey, bases).firstOrNull())
                }
                if (ToolBox.has(app, ToolBox.ENGINE)) {
                    update { it.copy(status = "فحص DNS يسأل خوادم DNS خارج الشبكة…", bytes = it.bytes + 10_000) }
                    val names = bases.filter(::isCf).flatMap { listOf(it.vServer, it.vHost, it.vSni) }
                    ToolBox.Log.track(ToolBox.DNS_SCAN, "يسأل 1.1.1.1 و8.8.8.8 و9.9.9.9", { o -> HunterTools.dnsLine(o).removePrefix("فحص DNS: ") }) {
                        HunterTools.dnsCheck(app, netKey, names)
                    }
                }
            } else {
                ToolBox.Log.set("طبيب الشبكة", ToolBox.St.SKIP, "نتيجته محفوظة من أقل من 30 دقيقة")
                if (ToolBox.has(app, ToolBox.ENGINE)) ToolBox.Log.set(ToolBox.DNS_SCAN, ToolBox.St.SKIP,
                    HunterTools.dnsLine(HunterTools.dnsResult(app, netKey)).removePrefix("فحص DNS: ").ifBlank { "نتيجته محفوظة" })
            }
            // 2.71: Xray TLS ping — هل الاسم (SNI) بيعدّي على عنوان Cloudflare شغّال؟
            tlsStep(app, netKey, bases, netLabel)
            // 2.84: فحص QUIC لمنافذ Hysteria2 (مرة كل 30 دقيقة لكل شبكة)
            quicStep(app, netKey, bases)
            val later = HunterTools.later(app, netKey, serverKey).let { l ->
                val udpLive0 = TriedMethods.load(app).any { it.netKey == netKey && it.live() && (it.profile.protocol.isHysteria || it.profile.protocol.isAwg) }
                // 2.84: QUIC ردّ على منفذ Hysteria2 الأساسي ← Hysteria2 مايتأخرش
                val quicBase = bases.firstOrNull { it.protocol.isHysteria }?.let { quicOk(app, netKey)[it.hyPort] } == true
                when { udpLive0 -> l - setOf("hy", "awg"); quicBase -> l - "hy"; else -> l }
            }
            if (later.isNotEmpty()) AppLog.i("Hunter", "تأخّرت في الترتيب: " + later.entries.joinToString(" · ") { "${it.key}: ${it.value}" })
            update { it.copy(tools = toolsLine(app, netKey, serverKey, later)) }
            val closed = closedCfPorts(preCheckResult(app, netKey))
            // 2.72 (#4): UDP مقفول (طبيب الشبكة قال، أو جولة كاملة فشلت كل تجارب UDP فيها) ← Hysteria2 وAWG كل 3 جولات بس
            val net0 = HunterTools.netResult(app, netKey)
            // 2.75.2: لو فيه طريقة UDP شغّالة فعلاً على الشبكة دي، UDP مفتوح مهما قال طبيب الشبكة
            val udpLive = TriedMethods.load(app).any { it.netKey == netKey && it.live() && (it.profile.protocol.isHysteria || it.profile.protocol.isAwg) }
            // 2.84: لو أي منفذ Hysteria2 ردّ على فحص QUIC، UDP مفتوح
            val quicAny = quicOk(app, netKey).values.any { it }
            val udpBlocked = !udpLive && !quicAny && !InvestigatorRules.udpOpen(verdict) && (udpDead || net0?.optString("udp") == "FAIL" || net0?.optString("quic") == "FAIL")
            val hasUdp = bases.any { it.protocol.isHysteria || it.protocol.isAwg }
            val udpNow = !udpBlocked || round % UDP_EVERY == 1
            val udpNote = if (hasUdp && udpBlocked && !udpNow) {
                var n = round + 1; while (n % UDP_EVERY != 1) n++
                "UDP مغلق هنا — ستُجرَّب Hysteria2 وAmneziaWG في الجولة $n"
            } else ""
            if (udpNote.isNotEmpty()) AppLog.i("Hunter", udpNote)
            update { it.copy(net = netLabel, round = round, status = "الجولة $round على $netLabel", udpNote = udpNote, brain = brainLine(app, netKey)) }

            val cfOff = cfBlocked(app, netKey)
            update { it.copy(cfBlocked = cfOff) }
            if (cfOff) AppLog.i("Hunter", "Cloudflare مغلق على $netLabel (تأكد بعناوين أخرى) — لن يُجرَّب حتى فحص المنافذ التالي")
            // 2.77: الدايرة الحالية (null = كل الدواير خلصت على الشبكة دي ← بحث واسع على فترات)
            val ring = HuntRings.current(app, netKey)
            val wide = ring == null || ring.id == HuntRings.WIDE
            val deep = ring != null && deepRing == ring.id
            val ringLine = when {
                ring == null -> "انتهت كل المجموعات على هذه الشبكة — عناوين جديدة من Cloudflare"
                deep -> HuntRings.label(app, ring) + " · تعمّق"
                else -> HuntRings.label(app, ring)
            }
            update { it.copy(ring = ringLine, dayBytes = HuntRings.spentToday(app, netKey)) }
            station = ring?.id ?: HuntRings.WIDE
            HuntLog.enter(app, netKey, station, ring?.name ?: "عناوين جديدة من Cloudflare")
            var cands = if (ring != null && !wide) ringPlan(app, ring, bases, netKey, triedThisNet, closed, udpNow, known, deep, deepNames, deepCf, winHosts, if (deep) emptySet() else HuntLog.resume(app, netKey, ring.id))
                else plan(app, bases, netKey, triedThisNet, closed, later, udpNow, known, cfOff, winHosts)
            if (wide && (cands.isEmpty() || (!cfOff && bases.any(::isCf) && cands.none { it.cf }))) {
                triedThisNet.clear(); cands = plan(app, bases, netKey, triedThisNet, closed, later, udpNow, known, cfOff, winHosts)
            }
            // 2.79: أنصاف النجاح بذرة — نسخ من المحاولات اللي قرّبت، بتغيير حاجة واحدة، أول الجولة
            val seeds = nearMiss.distinctBy { key(it) }.takeLast(6)
            nearMiss.clear()
            val crossed = pollen.distinctBy { ComboLife.sig(it) }.takeLast(8).flatMap { cross(it, bases) }
                .filter { key(it) !in triedThisNet && !skipped(it, known, winHosts) }.distinctBy { key(it) }.take(12)
            pollen.clear()
            if (crossed.isNotEmpty()) AppLog.i("Hunter", "تلقيح: ${crossed.size} تجربة من عناوين وأسماء نجحت في طرق أخرى")
            val muts = crossed + seeds.flatMap { mutate(app, it, bases, netKey) }
                .filter { key(it) !in triedThisNet && !skipped(it, known, winHosts) && crossed.none { x -> key(x) == key(it) } }
                .distinctBy { key(it) }.take(18)
            if (muts.isNotEmpty()) {
                val mk = muts.map { key(it) }.toSet()
                cands = muts + cands.filter { key(it) !in mk }
                AppLog.i("Hunter", "${seeds.size} محاولة قرّبت من النجاح — ${muts.size} نسخة معدّلة أول الجولة")
            }
            // 2.99.50: اسم الخادم ممنوع هنا ← Reality بأسماء تانية من القايمة التلقائية
            if (InvestigatorRules.nameFilter(verdict)) cands = cands + otherNames(bases, verdict)
                .filter { key(it) !in triedThisNet && !skipped(it, known, winHosts) }
            // 2.99.51 (#101): وReality مع تقسيم أول رسالة — بعد الطرق العادية
            cands = cands + splitNames(bases, verdict).filter { key(it) !in triedThisNet && !skipped(it, known, winHosts) }
            // 2.99.50: المتوقّع يعدّي الأول، وبعده اللي مانعرفش عنه، والمتوقّع يتحجب في الآخر (مفيش حاجة بتتشال)
            lateKinds = later.keys.toSet()
            if (verdict != null) {
                val t = System.currentTimeMillis()
                restingKeys = cands.filter { ComboLife.stat(app, netKey, it.profile).resting(t) }.map { key(it) }.toSet()
                cands = cands.sortedBy(::tierOf)
            }
            update { it.copy(nearMiss = muts.size) }
            update { it.copy(skipped = skippedLine()) }
            AppLog.i("Hunter", "$ringLine — ${cands.size} تركيبة" + skippedLine().let { if (it.isBlank()) "" else " · $it" })
            update { it.copy(status = "$ringLine — ${cands.size} تركيبة على $netLabel") }
            pendingNeg.clear(); roundAlive.set(0)
            pendingReach.clear(); brainAlive.set(0); roundTried = 0; brainStopped = 0
            var udpTried = 0; var udpOk = 0
            var foundNow = 0
            val blocked = ArrayList<Cand>()   // المنفذ مفتوح والمصافحة اتقطعت
            val ringCf = ArrayList<Cand>()    // 2.77: عناوين من الدايرة عدّت المصافحة (إشارة للتعمّق)
            val ringUdp = ArrayList<Cand>()   // 2.77: أسماء من الدايرة نجحت (UDP)
            /** true = يقف (اتصل، كفاية، الحد، أو الشبكة اتغيّرت) — أول الدايرة بتقول السبب وتقفل */
            suspend fun runList(list: List<Cand>): Boolean {
                val before = _state.value.found.size
                val end = race.list(list) { c, o ->
                    if (c.ring.isNotEmpty() && c.cf && (o == Outcome.FULL || o == Outcome.WIN || o == Outcome.UPGRADE)) ringCf += c
                    // 2.79: قرّبت — عدّت المصافحة (أو وصلت باسمنا) ووقعت بعدها، أو عدّت ومااتأكدتش
                    if ((c.cf || c.trick) && (o == Outcome.FULL || o == Outcome.UPGRADE)) nearMiss += c
                    if (c.ring.isNotEmpty() && !c.cf && o == Outcome.WIN) ringUdp += c
                    if (o == Outcome.HANDSHAKE && c.cf && c.base.vSecurity.equals("tls", true)) blocked += c
                    if (isUdp(c)) { udpTried++; if (o == Outcome.WIN) udpOk++ }
                }
                foundNow += _state.value.found.size - before
                return end == RaceRun.End.STOPPED
            }
            if (runList(cands)) continue
            // تقنيات TLS على أول 6 تركيبات اتقطعت عند المصافحة
            if (blocked.isNotEmpty()) {
                val tricks = blocked.take(6).flatMap(::trickVariants).filter { key(it) !in triedThisNet && !skipped(it, known, winHosts) }
                if (tricks.isNotEmpty()) {
                    update { it.copy(status = "تنقطع المصافحة — جارٍ تجربة تقنيات TLS (${tricks.size})") }
                    AppLog.i("Hunter", "${blocked.size} تركيبة انقطعت عند المصافحة — تجربة Fragment وSNI المختلط والبصمة العشوائية")
                    if (runList(tricks)) continue
                }
            }
            commitNeg(app, netKey, round)
            if (udpTried > 0 && udpOk == 0 && foundNow == 0 && !udpDead) {
                udpDead = true
                AppLog.i("Hunter", "الجولة $round: فشلت جميع تجارب UDP ($udpTried) — ستُجرَّب Hysteria2 وAWG كل $UDP_EVERY جولات")
            }
            // 2.79: بصمة الحجب + فلتر بالاسم ← تقنيات TLS بدري لمدة 6 ساعات
            val wc = whyCount.toMap()
            val sniFails = (wc[AddressPool.Why.TLS_RESET] ?: 0) + (wc[AddressPool.Why.TLS_TIMEOUT] ?: 0)
            val stage2 = sniFails + (wc[AddressPool.Why.NO_UPGRADE] ?: 0) + (wc[AddressPool.Why.TLS_CERT] ?: 0)
            if (sniFails >= 3 && sniFails * 2 >= stage2) sp(app).edit().putLong("sni_filter_$netKey", System.currentTimeMillis()).apply()
            update { it.copy(traits = traitsLine(), skipped = skippedLine(), brain = brainLine(app, netKey)) }
            HuntOdds.flush(app, netKey)
            saveBrain(app)
            // 2.77: حساب الدايرة — تعمّق لو فيه إشارة، وإلا الدايرة خلصت على الشبكة دي (24 ساعة)
            account(app, netKey)
            if (ring != null && !wide) {
                if (!deep && (ringCf.isNotEmpty() || ringUdp.isNotEmpty())) {
                    update { it.copy(status = "${HuntRings.label(app, ring)}: ظهرت إشارة — يجهّز التعمّق…") }
                    deepNames = ringDeepNames(ring, ringUdp)
                    deepCf = ringDeepCf(app, ringCf)
                    deepRing = ring.id
                    AppLog.i("Hunter", "${ring.name}: ${ringCf.size} عنوان عبر المصافحة و${ringUdp.size} اسم نجح — تعمّق بـ ${deepCf.size} عنوان و${deepNames.size} اسم")
                    if (deepNames.isEmpty() && deepCf.isEmpty()) { HuntRings.exhaust(app, netKey, ring.id); deepRing = null }
                } else {
                    HuntRings.exhaust(app, netKey, ring.id)
                    deepRing = null; deepNames = emptyList(); deepCf = emptyList()
                }
                idle = 0
            } else if (ring != null) {
                // أول بحث واسع بعد الدواير
                HuntRings.exhaust(app, netKey, ring.id)
                idle = if (foundNow > 0) 0 else 1
            } else idle = if (foundNow > 0) 0 else idle + 1
            update { it.copy(dayBytes = HuntRings.spentToday(app, netKey)) }
            // 2.99.39 (قرار علي): مفيش «بحث على فترات» — لقى طرق ← يقف؛ خلصت الدواير (جولة البحث الواسع) ← يقف
            val total = _state.value.found.size
            if (foundNow > 0 || total > 0) {
                finish("وُجدت $total ${if (total == 1) "طريقة جديدة" else "طرق جديدة"} على $netLabel — توقّف مستكشف المسارات (تجدها في «طرقي»)")
                return
            }
            if (wide) {
                // 2.99.53: بحث عن الجديد بالذات ومالقاش — اللي شغّال أصلاً يتقال برضه (2.99.72: ولو السباق ماتعادش، من «الطرق المجرَّبة»)
                val works = racer?.oldWorking().orEmpty().ifEmpty { if (!resumed) emptyList() else
                    TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.map { ComboLife.routeLabel(it.profile) }.distinct() }
                finish("انتهت كل المجموعات على $netLabel دون طرق جديدة — توقّف مستكشف المسارات. " +
                    if (works.isEmpty()) "شغّله ثانيةً لتبدأ من جديد" else "ما زالت تعمل: ${works.joinToString(" و")}")
                return
            }
            update { it.copy(status = "انتهت الجولة $round دون طرق جديدة — تبدأ الجولة ${round + 1} الآن") }
            AppLog.i("Hunter", "انتهت الجولة $round (${cands.size} تركيبة) — التالية الآن")
            if (waitFor(app, netKey, ROUND_GAP_MS, "") == Wake.USER) {
                // «ابحث الآن»: الدواير من الأول على الشبكة دي
                HuntRings.resetAll(app, netKey)
                idle = 0; deepRing = null; deepNames = emptyList(); deepCf = emptyList(); triedThisNet.clear()
                update { it.copy(status = "يبحث الآن من المجموعة الأولى…") }
            }
        }
    }

    // ---------- 2.99.52: السباق ----------

    /**
     * استكشاف شبكة واحدة بـ [RaceRun]: حارات كتير مع بعض بدل دفعات من 2، والنتايج بتروح لنفس الذاكرة القديمة (العقل، الدرجات، الدفتر، التوأم).
     * اللي بيعدّي طلب حقيقي بيتسجّل «تعمل الآن» **فوراً** (تقدر تتصل بيه)، والتأكيد الطويل بيكمّل جنب السباق على الأنواع التانية.
     */
    private class Racer(private val app: Context, private val group: ServerGroup, private val netKey: String, private val netLabel: String,
                        private val serverIp: String, private val bases: List<ServerProfile>, private val tried: MutableSet<String>, private val link: HuntLink?, private val connected: () -> Boolean) : RaceRun.Host {
        val known: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        val winHosts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val cands = java.util.concurrent.ConcurrentHashMap<String, Cand>()
        private val won: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val busy: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val testing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()   // عناوين بتتأكد دلوقتي
        private val oldIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()   // حارات اشتغلت قبل كده
        private val olds = java.util.concurrent.ConcurrentHashMap<String, Boolean>()                  // ← لسه شغّالة هنا؟
        private val n = java.util.concurrent.atomic.AtomicInteger()
        private val gentle = gentle(netKey)
        private var onResult: (Cand, Outcome) -> Unit = { _, _ -> }
        /** 2.99.61: اللي طلعت له نتيجة من الجزء الشغّال — بيتكتب في [HuntLog] عشان البحث يكمّل من بعده لو وقف */
        private val settled: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private var cfFound: CfDeep.Found? = null
        private var checkedAt = 0L; private var stopWhy = false
        /** السباق وقف عشان الشبكة اتغيّرت أو غابت */
        var lostNet = false; private set
        @Volatile private var awgTaken = vpnOnAwg(app)
        /** شكل الطريق من غير حجب — عشان نعرف مفتاح كل طريقة في التوأم من قبل ما يبقى فيه حكم */
        private val plain = InvestigatorRules.Verdict("ok", listOf(setOf("none")),
            bases.firstOrNull(RealitySni::isReality)?.vSni?.trim().orEmpty(), bases.firstOrNull(RealitySni::isReality)?.vPort ?: 443,
            bases.firstOrNull { it.protocol.isHysteria }?.hyPort ?: 443)
        private val diag = SelfDiagnosis(table(app), plain.name, plain.tcpPort, plain.udpPort)

        init {
            if (lastVerdict == null) lastVerdict = plain
            skipAwg = awgTaken && bases.any { it.protocol.isAwg }
            if (skipAwg) AppLog.i("Hunter", "الاتصال الحالي عبر AmneziaWG — لن تُجرَّب طرق AmneziaWG حتى لا ينقطع")
        }

        /** الشبكة شغّالة وCloudflare بتوصل، والخادم نفسه لا */
        val serverDown get() = diag.state == SelfDiagnosis.State.SERVER_DOWN && cfFound?.state.let { it == null || it == CfDeep.State.ORIGIN }

        // ---- الافتتاح

        suspend fun opening(): RaceRun.End = coroutineScope {
            val old = (TriedMethods.forQuickCheck(app, QUICK_MAX) + winners(app, netKey).mapNotNull { o ->
                o.optJSONObject("profile")?.let { runCatching { ServerProfile.fromJson(it) }.getOrNull() }
            }).filter { it.protocol.implemented && !AddressBook.isAuto(it.vServer) }.distinctBy { ComboLife.sig(it) }.take(QUICK_MAX)
            update { it.copy(net = netLabel, round = 1, status = "السباق: يجرّب الطرق كلها معاً على $netLabel…",
                liveCount = 0, checked = 0, liveRoutes = 0, checkedRoutes = 0, skipped = skippedLine()) }
            val items = ArrayList<RaceRun.Item>()
            // اللي اشتغل على الشبكة دي الأول، وبعده اللي اشتغل على غيرها — وبين الأشكال الجديدة، التاريخ بيرجّح
            val here = TriedMethods.load(app).filter { it.netKey == netKey && it.liveAt > 0 }.map { ComboLife.sig(it.profile) }.toSet() +
                winners(app, netKey).mapNotNull { o -> o.optJSONObject("profile")?.let { runCatching { ComboLife.sig(ServerProfile.fromJson(it)) }.getOrNull() } }
            old.forEach { p -> item(Cand(p, p, ComboLife.label(p), "عملت من قبل", isCf(p), if (isCf(p)) p.vServer.trim() else "", if (isCf(p)) p.vPort else 0), 0.97,
                if (ComboLife.sig(p) in here) 4.0 else 2.0)?.let { oldIds += it.id; items += it } }
            val oldSigs = old.map { ComboLife.sig(it) }.toSet()
            val cfBases = bases.filter(::isCf)
            val hosts = (cfBases.map { it.vServer.trim() } + CfDeep.spares(app, netKey, 3).map { it.ip } +
                runCatching { AddressBook.hosts(app, 3, netKey) }.getOrDefault(emptyList())).filter { it.isNotBlank() && !AddressBook.isAuto(it) }.distinct().take(5)
            (RacePool.of(bases, REALITY_ALT_PORTS, HY_SNIS, AWG_NAMES) + hosts.flatMap { RacePool.cloudflare(cfBases, it) })
                .filter { ComboLife.sig(it.profile) !in oldSigs }.forEach { w -> of(w)?.let { items += it } }
            AppLog.i("Hunter", "السباق على $netLabel: ${items.size} حارة (${old.size} عملت من قبل)")
            val more = Channel<RaceRun.Item>(Channel.UNLIMITED)
            helpers = listOf(launch { deepCf(cfBases, hosts, more) })
            tailor = { b -> if (tailored.add(b.id)) helpers = helpers + launch { shape(b, more) } }
            val end = RaceRun(diag, gentle).run(items, this@Racer, more, refs = true)
            tailor = {}; helpers.forEach { it.cancel() }
            if (end != RaceRun.End.NO_INTERNET) { keepOlds(); commitNeg(app, netKey, 1); saveCf() } else { pendingNeg.clear(); pendingReach.clear() }
            diagnose()
            end
        }

        /** الشغل اللي بيجيب حارات جديدة والسباق شغّال */
        private var helpers: List<Job> = emptyList()
        private var tailor: (ServerProfile) -> Unit = {}
        private val tailored = HashSet<String>()
        override fun pending() = helpers.any { it.isActive }

        /** AmneziaWG العادي وقع: «الترزي» بيجرّب كل أشكال الحزم في تشغيلة واحدة، واللي بيعدّي يدخل حارة */
        private suspend fun shape(b: ServerProfile, more: Channel<RaceRun.Item>) {
            val r = Race.withAwgKey(b) { withContext(Dispatchers.IO) { AwgBridge.tailor(ServerTester.nativeLibDir, app.cacheDir.absolutePath, b, 4) } }
            bytes(20_000)
            AppLog.i("Hunter", "شكل حزم AmneziaWG: ${r.message}")
            val q = r.profile ?: return
            val s = com.redteam.snitunnel.profile.AwgShapes.label(q)
            if (s.isNotEmpty()) item(Cand(b, q, "AmneziaWG · $s", "شكل الحزم", false), 0.9, 3.0)?.let { more.trySend(it) }
        }

        /** عناوين Cloudflare جديدة والسباق شغّال: كل عنوان يوصل للخادم بيدخل حارة على طول */
        private suspend fun deepCf(cfBases: List<ServerProfile>, hosts: List<String>, more: Channel<RaceRun.Item>) {
            val ask = cfBases.firstNotNullOfOrNull { CfDeep.Ask.of(it) } ?: return
            if (!ToolBox.has(app, ToolBox.ENGINE)) return
            delay(1000)   // الحارات المباشرة الأول
            if ("cf" in won) return
            ToolBox.Log.set(ToolBox.CF_SCAN, ToolBox.St.RUNNING, "يبحث عن عناوين تصل إلى خادمك")
            suspend fun find(frag: Int) = CfDeep.find(app, ask, 3, netKey, gentle, seeds = hosts.filter { AddressPool.v4(it) != null }, frag = frag) { g ->
                RacePool.cloudflare(cfBases, g.ip, g.port, ask.tls, frag > 0).forEach { w -> of(w, 1.5)?.let { more.trySend(it) } }
            }.also { bytes(it.bytes) }
            var f = find(0)
            if (f.state == CfDeep.State.NAME) f = find(40)   // الاسم بيتقطع — نفس العناوين والاسم متقسّم
            cfFound = f
            ToolBox.Log.set(ToolBox.CF_SCAN, if (f.good.isEmpty()) ToolBox.St.FAIL else ToolBox.St.OK, f.line())
        }

        /** نتيجة Cloudflare مكان فحص المنافذ (صالحة 30 دقيقة). «مقفول» من بحث كامل بس، ومن غير ولا عنوان ردّ */
        private fun saveCf() {
            val f = cfFound ?: return
            if (f.state != CfDeep.State.CLOSED || "cf" in won) return
            flip(app, netKey, false); cfOpenSignal = false
            sp(app).edit().putString("pre_$netKey", JSONObject().put("at", System.currentTimeMillis()).put("cfBlocked", true).toString()).apply()
        }

        /** اللي اشتغل قبل كده: لسه شغّال هنا ولا وقف (مش نجاح جديد لمستكشف المسارات) */
        private fun keepOlds() {
            val done = olds.map { (id, ok) -> cands.getValue(id).profile to ok }
            done.filter { !it.second }.forEach { (p, _) -> TriedMethods.markCheck(app, p, netKey, netLabel, false) }
            showOlds()
            if (done.isNotEmpty()) AppLog.i("Hunter", "من الطرق التي عملت سابقاً: ${done.count { it.second }} من ${done.size} ما زالت تعمل على $netLabel")
        }

        /** المحفوظة اللي ردّت رد حقيقي دلوقتي (أسماء الطرق من غير تكرار) */
        fun oldWorking(): List<String> = olds.filter { it.value }.keys.map { ComboLife.routeLabel(cands.getValue(it).profile) }.distinct()

        private fun showOlds() {
            val done = olds.map { (id, ok) -> ComboLife.routeSig(cands.getValue(id).profile) to ok }
            update { it.copy(checked = done.size, liveCount = done.count { d -> d.second }, checkedRoutes = done.map { d -> d.first }.toSet().size,
                liveRoutes = done.filter { d -> d.second }.map { d -> d.first }.toSet().size) }
        }

        // ---- قايمة دايرة

        /** [on] = نتيجة كل تركيبة (للتعمّق وأنصاف النجاح). STOPPED = يقف، والسبب بيبان أول دايرة [hunt] */
        suspend fun list(l: List<Cand>, on: (Cand, Outcome) -> Unit): RaceRun.End {
            onResult = on
            val (lanes, others) = l.filter { !(awgTaken && it.profile.protocol.isAwg) }.partition { Race.can(it.profile) }
            for (part in ranked(lanes).chunked(LANES)) {
                val alive = brainAlive.get()
                settled.clear()
                fun items() = part.mapIndexedNotNull { k, c -> item(c, 0.9, 1.0 / (1 + k)) }
                var end: RaceRun.End
                try {
                    end = RaceRun(diag, gentle, byValue = false).run(items(), this)
                    // ولا رد من أي عنوان؟ لو النت نفسه وقع نستناه ونعيد نفس الجزء، بدل ما نظلم التركيبات
                    if (end == RaceRun.End.DONE && brainAlive.get() == alive && !RaceRun.internet()) {
                        pendingNeg.clear(); pendingReach.clear()
                        settled.clear(); HuntLog.undo(app, netKey, station, part.map(::hostOf))
                        if (!waitInternet(app, netKey, netLabel)) return RaceRun.End.STOPPED
                        end = RaceRun(diag, gentle, byValue = false).run(items(), this)
                    }
                } finally { if (station != HuntRings.WIDE) HuntLog.tried(app, netKey, station, settled.toList()) }   // حتى لو المستخدم وقّف البحث هنا
                part.forEach { if (it.cf || it.trick || !isUdp(it)) tried += key(it) }
                diagnose()
                if (end != RaceRun.End.DONE) return end
            }
            // اللي مالوش حارة (GooseRelay وSSH-TLS): اتصال كامل زي الأول
            for (c in others) {
                if (stop()) return RaceRun.End.STOPPED
                if (skipped(c, known, winHosts)) continue
                tried += key(c)
                HuntLog.now(hostOf(c))
                val o = tryCand(app, c, netKey)
                note(c, o == Outcome.WIN)
                on(c, o)
                if (o == Outcome.WIN && settle(c)) update { it.copy(ready = it.ready ?: mine(c)) }
            }
            return if (stop()) RaceRun.End.STOPPED else RaceRun.End.DONE
        }

        /** درجة المحقّق والتوأم الأول، وجواها ترتيب العقل — واللي العقل شايف تكلفته أكبر من فرصته بيتساب (بعد أول [BRAIN_MIN_ROUND]) */
        private fun ranked(l: List<Cand>): List<Cand> {
            val r = if (!brainOn(app) || l.size < 3) emptyList() else runCatching { brain(app).rank(brainCtx(netKey), l.map(::armOf), Random(), batch = l.size) }
                .onFailure { AppLog.w("Hunter", "العقل: تعذّر الترتيب — يكمل بالترتيب القديم", it) }.getOrDefault(emptyList())
            val pos = r.withIndex().associate { (k, s) -> s.arm.id to k }
            val bad = if (brain(app).observations(netKey) < BRAIN_MIN_OBS) emptySet() else r.filter { it.index < 0 }.map { it.arm.id }.toSet()
            val at = l.withIndex().associate { (k, c) -> key(c) to k / BRAIN_WINDOW }
            val s = l.sortedWith(compareBy({ tierOf(it) }, { at[key(it)] }, { pos[key(it)] ?: 0 }))
            return s.filterIndexed { k, c -> k < BRAIN_MIN_ROUND || key(c) !in bad }.also { brainStopped += s.size - it.size }
        }

        // ---- حارة

        private fun of(w: RacePool.Way, weight: Double = 1.0): RaceRun.Item? {
            val cf = isCf(w.profile)
            val c = Cand(w.base, w.profile, w.label, w.why, cf, if (cf) w.profile.vServer.trim() else "", if (cf) w.profile.vPort else 0,
                trick = cf && w.profile.vFragment && !w.base.vFragment, nameKind = w.nameKind, name = w.name)
            val resting = ComboLife.stat(app, netKey, c.profile).resting(System.currentTimeMillis())
            val history = if (!brainOn(app)) 1.0 else 0.5 + runCatching { brain(app).predict(netKey, armOf(c), HunterBrain.Stage.TUNNEL) }.getOrDefault(0.5)
            return item(c, w.sure, weight * history * if (resting) 0.3 else 1.0)
        }

        private fun item(c: Cand, sure: Double, weight: Double): RaceRun.Item? {
            if (!Race.can(c.profile) || (awgTaken && c.profile.protocol.isAwg)) return null
            val id = "r${n.incrementAndGet()}"
            cands[id] = c
            return RaceRun.Item(id, c.profile, probe(c, sure), line(c.profile), weight = weight)
        }

        private fun probe(c: Cand, sure: Double): SelfDiagnosis.Probe {
            val p = c.profile
            if (isCf(p)) {
                val way = InvestigatorRules.Way(InvestigatorRules.Path.DIRECT_TLS, plain.tcpPort, "cloudflare", frag = p.vFragMode.trim().takeIf { p.vFragment })
                return SelfDiagnosis.Probe(SelfDiagnosis.To.CLOUDFLARE, Twin.methodOf(way, plain), isH3(p), sure, plain = !p.vSecurity.equals("tls", true))
            }
            return SelfDiagnosis.Probe(SelfDiagnosis.To.SERVER, Twin.methodOf(wayOf(p, c.trick), plain), RacePool.udp(p), sure)
        }

        /** كفاية واحد مؤكد من كل خط: Cloudflare · Reality باسمه · Reality باسم حر · Hysteria2 · AmneziaWG */
        private fun line(p: ServerProfile) = when {
            p.protocol.isHysteria -> "hy"
            p.protocol.isAwg -> "awg"
            RealitySni.isFree(p) -> "free"
            else -> family(p)
        }

        // ---- RaceRun.Host

        /** 3 أنواع شغّالة = كفاية */
        val enough get() = won.map { when (it) { "hy", "awg" -> "udp"; "free" -> "direct"; else -> it } }.toSet().size >= ENOUGH_FAMILIES

        override suspend fun stop(): Boolean {
            if (link == null) yieldToConnect()
            if (connected() || enough) return true
            val now = System.currentTimeMillis()
            if (now - checkedAt > 1000) {
                checkedAt = now
                link?.watch()
                awgTaken = vpnOnAwg(app)
                account(app, netKey)
                lostNet = NetworkMemory.current(app).first != netKey
                stopWhy = lostNet || HuntRings.overBudget(app, netKey)
            }
            return stopWhy
        }

        override fun wanted(i: RaceRun.Item): Boolean = !(awgTaken && i.profile.protocol.isAwg) && i.family !in won && i.family !in busy &&
            (i.id in oldIds || !skipped(cands.getValue(i.id), known, winHosts))

        /** عنوان Cloudflare ممكن يتقفل في نص التأكيد (بيحصل على فودافون) — لو هو الأمل الوحيد، عنوان تاني يتأكد جنبه بدل ما نبدأ من الأول */
        override fun second(i: RaceRun.Item) = i.family == "cf" && won.isEmpty() && busy == setOf("cf") && cands.getValue(i.id).host !in testing

        override fun started(i: RaceRun.Item) { update { it.copy(tried = it.tried + 1) }; HuntLog.now(hostOf(cands.getValue(i.id))) }

        /** 2.99.61: اللي الخريطة بتكتبه: عنوان Cloudflare، أو اسم التمويه، أو الموقع اللي الطريق المباشر بيقلّده */
        private fun hostOf(c: Cand) = c.host.ifBlank { c.name }.ifBlank { MyWays.entry(c.profile).first }

        /** نتيجة عنوان من مجموعة ← الخريطة. الطرق المباشرة مش عناوين من المجموعة، والسباق الافتتاحي مش مجموعة */
        private fun note(c: Cand, ok: Boolean) {
            val ring = c.ring.ifBlank { station }
            val host = c.host.ifBlank { c.name }
            if (c.cf || c.trick || !isUdp(c)) settled += key(c)
            if (host.isNotBlank() && ring != HuntLog.OPEN && (c.ring.isNotBlank() || ring == HuntRings.WIDE))
                HuntLog.note(app, netKey, ring, host, if (ok) HuntLog.Res.OK else HuntLog.Res.NO)
        }

        override fun bytes(n: Long) = update { it.copy(bytes = it.bytes + n * 108 / 100) }   // 8% = المصافحة والإعادات اللي الوسيط مابيشوفهاش

        override fun seen(i: RaceRun.Item, s: Shot) {
            val c = cands.getValue(i.id)
            if (s.how == How.LOCAL) return
            val arm = armOf(c)
            runCatching { brain(app).cost(arm, HunterBrain.Stage.TUNNEL, s.bytes / 1024.0, s.ms / 1000.0) }
            val reached = s.how != How.DEAD && s.how != How.REFUSED && s.how != How.NO_ROUTE
            if (reached) { brainAlive.incrementAndGet(); if (c.cf) roundAlive.incrementAndGet(); update { it.copy(passed1 = it.passed1 + 1) } }
            if (s.ok) { update { it.copy(passed2 = it.passed2 + 1) }; return }
            val cut = s.how == How.RESET || s.how == How.SILENT
            val udp = i.probe.udp
            if (i.id in oldIds) { olds[i.id] = false; showOlds() }
            val why = when (s.how) {
                How.REFUSED -> AddressPool.Why.REFUSED
                How.RESET -> AddressPool.Why.TLS_RESET
                How.SILENT -> AddressPool.Why.TLS_TIMEOUT
                How.CLOSED, How.STALLED -> AddressPool.Why.NO_UPGRADE
                else -> AddressPool.Why.TIMEOUT
            }
            if (!udp) noteWhy(why)
            if (!reached || udp) { pendingReach += netKey to arm; if (c.cf) pendingNeg += c.host to c.port }
            else {
                brainObserve(app, netKey, arm, if (c.cf && !cut) 2 else 1, true)
                if (c.cf) { portStat(app, netKey, c.port, !cut); HunterMemory(app).update(netKey, listOf(c.host to !cut)) }
            }
            odds(c, if (!reached) 0.0 else if (cut) 0.35 else 0.6)
            twinSee(app, netKey, c.profile, false)
            if (c.nameKind.isNotEmpty() && c.name.isNotEmpty()) HunterTools.nameResult(app, netKey, c.nameKind, c.name, false)
            push(Attempt(c.label, if (!reached && !udp) 1 else 2, false, if (udp) (if (s.how == How.STALLED) "ردّ ثم توقف" else "لا ردّ عبر UDP") else whyLabel(why)))
            diagShow()
            note(c, false)
            if (c.profile.protocol.isAwg && c.profile.awgCut == 0) tailor(c.base)
            onResult(c, if (!reached) Outcome.PORT else if (cut) Outcome.HANDSHAKE else Outcome.UPGRADE)
        }

        override suspend fun test(i: RaceRun.Item, port: Int): Boolean? {
            val c = cands.getValue(i.id)
            if (i.family in won) return null
            if (busy.add(i.family)) testing.clear() else if (second(i)) busy += SECOND else return null
            testing += c.host
            val r = runCatching { withContext(Dispatchers.IO) { ServerTester.httpsLatency(port, tries = 1, timeoutMs = 8000) } }
            currentCoroutineContext().ensureActive()
            val ok = r.isSuccess
            val arm = armOf(c); val tun = arm.stages.indexOf(HunterBrain.Stage.TUNNEL)
            brainObserve(app, netKey, arm, if (ok) tun + 1 else tun, !ok)
            twinSee(app, netKey, c.profile, ok)
            if (c.nameKind.isNotEmpty() && c.name.isNotEmpty()) HunterTools.nameResult(app, netKey, c.nameKind, c.name, ok)
            if (c.cf) {
                cfWorks(app, netKey); portStat(app, netKey, c.port, true)
                AddressBook.record(app, c.host, ok, ms = r.getOrNull(), port = c.port)
                HunterMemory(app).update(netKey, listOf(c.host to true), real = if (ok) listOf(c.host) else emptyList())
            }
            odds(c, if (ok) 0.9 else 0.6)
            push(Attempt(c.label, 3, ok, if (ok) "${r.getOrNull()} ms" else "الطلب الصغير عدّى والصفحة لم تكتمل"))
            if (i.id in oldIds) { olds[i.id] = ok; showOlds() }
            diagShow()
            note(c, ok)
            onResult(c, if (ok) Outcome.WIN else Outcome.FULL)
            if (ok) {
                if (i.id !in oldIds) HuntLog.win(mine(c), HuntRings.nameOf(app, c.ring))
                TriedMethods.markCheck(app, mine(c), netKey, netLabel, true, replied = i.id !in oldIds)
                update { it.copy(status = "✓ ${ComboLife.routeLabel(c.profile)} ${if (i.id in oldIds) "ما زالت تعمل" else "ردّت"} — " +
                    (if (link?.willing == true) "يتصل بها الآن" else "يمكنك الاتصال بها الآن") +
                    if (i.id in oldIds) "، ويبحث لثوانٍ عن نوع آخر" else "، والتأكيد مستمر (دقيقة ونصف)") }
                AppLog.i("Hunter", "✓ أول رد حقيقي: ${c.label} (${r.getOrNull()} ms)")
            } else free(i)
            return ok
        }

        override suspend fun keep(i: RaceRun.Item): Boolean {
            val c = cands.getValue(i.id)
            link?.offer(mine(c))
            try {
                // اللي اتأكد منها قبل كده: الرد الحقيقي كفاية
                return (i.id in oldIds || settle(c)).also { if (it) { won += i.family; update { s -> s.copy(ready = s.ready ?: mine(c)) } } }
            } finally { free(i) }
        }

        /** تأكيد خلص: التاني (لو فيه) بياخد مكان الأول */
        private fun free(i: RaceRun.Item) { if (!busy.remove(SECOND)) busy -= i.family }

        /** التأكيد الطويل وحفظ النتيجة. true = طريقة جديدة مؤكدة */
        private suspend fun settle(c: Cand): Boolean {
            // AmneziaWG والاتصال عليها دلوقتي: محرّك تاني بنفس المفتاح بيقطعه ← ثباته هو التأكيد
            val held = if (c.profile.protocol.isAwg) link?.hold(mine(c), VERIFY_SEC) else null
            val v = when (held) {
                true -> V.OK
                false -> { TriedMethods.markCheck(app, mine(c), netKey, netLabel, false); V.FAIL }
                null -> if (c.profile.protocol.isAwg && vpnOnAwg(app)) V.PARTIAL else Race.withAwgKey(c.profile) { verifyCand(app, c, netKey, group.key, netLabel) }
            }
            if (v != V.OK) link?.drop(mine(c))
            if (v == V.FAIL) HuntLog.lost(mine(c))   // ردّت ووقعت في التأكيد: ماتفضلش مكتوبة «وُجد»
            // 2.80: الجزئي اتحفظ — مانعيدش تأكيده في نفس الشبكة
            if (v == V.PARTIAL) tried += key(c)
            // كانت «✓ ردّت» — والسباق بيرجع لها كل شوية ([RaceRun])
            if (v == V.FAIL && won.isEmpty()) update { it.copy(status = "${ComboLife.routeLabel(c.profile)} ردّت ثم انقطعت — " +
                (if (c.profile.protocol.isAwg) "" else "يعيد تجربتها كل بضع ثوانٍ، ") + "والبحث مستمر") }
            if (v != V.OK) return false
            known += ComboLife.routeSig(c.profile)
            if ((c.cf || c.trick) && c.host.isNotBlank()) winHosts += hostKey(c)
            directKey(c.profile)?.let { winHosts += it }
            newFound(app, group.key, c, netKey, netLabel)
            lastWin = WinCtx(group.key, c, netKey, serverIp)
            update { it.copy(afterWinReady = c.label) }
            // 2.75.1: نسختين احتياطي من عناوين تانية — من اللي البحث العميق لقاهم بيوصلوا
            if (c.cf) backups(CfDeep.spares(app, netKey, 2, not = listOf(c.host), port = c.port).map { mine(c).copy(vServer = it.ip) })
            return true
        }

        private suspend fun backups(l: List<ServerProfile>) {
            if (l.isEmpty()) return
            val s = Race.open(l.map { RaceLane(it.vServer, it) })
            try {
                coroutineScope { l.map { p -> async { p to s.shot(p.vServer).ok } }.awaitAll() }.filter { it.second }.forEach { (p, _) ->
                    TriedMethods.markCheck(app, p, netKey, netLabel, true, replied = true); winHosts += p.vServer.lowercase() }
            } finally { bytes(s.bytes()); s.close() }
        }

        private fun mine(c: Cand) = c.profile.copy(credId = if (group.key == ServerGroups.OTHER) c.base.credId else group.key, backupAddresses = "")

        private fun odds(c: Cand, r: Double) {
            if ((c.cf || c.trick) && c.host.isNotBlank()) {
                HuntOdds.record(app, netKey, HuntOdds.IP, HuntOdds.ipKey(c.host), r)
                HuntOdds.record(app, netKey, HuntOdds.PORT, c.port.toString(), r)
                HuntOdds.record(app, netKey, HuntOdds.TRICK, HuntOdds.trickKey(c.profile.vFragment, c.profile.vSniMixed, c.profile.vFp, c.profile.vFragMode, c.profile.vEch), r)
            }
            if (c.nameKind.isNotEmpty()) HuntOdds.record(app, netKey, HuntOdds.NAME, "${c.nameKind}:${c.name}", r)
        }

        // ---- التشخيص

        private var mineVerdict: InvestigatorRules.Verdict? = null

        /** حكم التشخيص الذاتي بيرتّب ويظهر زي حكم المحقّق — لو المحقّق نفسه ماقالش حاجة (الشاهد مش متركّب) */
        fun diagnose() {
            if (verdict == null || verdict === mineVerdict) {
                val v = diag.verdict()
                if (v != mineVerdict || twin == null) { mineVerdict = v; verdict = v; if (v != null) twinStart(app, v) }
            } else diag.hint(verdict)
            diagShow()
        }

        private fun diagShow() {
            if (verdict != null && verdict !== mineVerdict) return
            detectiveBase = diag.text()
            update { it.copy(detective = diag.line()) }
            twinShow(app, netKey)
        }
    }

    private const val SECOND = "+"
    /** أقصى حارات في محرّك واحد */
    private const val LANES = 60

    private fun vpnOnAwg(app: Context): Boolean {
        val st = com.redteam.snitunnel.VpnStateHolder.status.value
        if (st != com.redteam.snitunnel.VpnStatus.CONNECTED && st != com.redteam.snitunnel.VpnStatus.CONNECTING) return false
        return com.redteam.snitunnel.VpnStateHolder.message.value.contains("AmneziaWG") ||
            ProfileStore.get(app).active?.protocol.let { it == null || it.isAwg || it == ProtocolType.SMART }
    }

    private fun table(app: Context): Twin.Table = twinTable ?: runCatching { Twin.parse(app.assets.open("twin.tsv").bufferedReader().use { it.readText() }) }
        .onFailure { AppLog.w("Hunter", "التوأم: تعذّرت قراءة الجدول — يكمل مستكشف المسارات من غيره", it) }
        .getOrElse { Twin.Table(1, emptyList(), emptyList()) }.also { twinTable = it }

    /** النت نفسه واقع: سؤال صغير كل كام ثانية، ويكمّل أول ما يرجع. false = فات [OFFLINE_MS] */
    private suspend fun waitInternet(app: Context, netKey: String, netLabel: String): Boolean {
        update { it.copy(net = netLabel, status = "لا إنترنت على $netLabel الآن — يكمل البحث فور عودته", detective = "التشخيص الذاتي: لا إنترنت على هذه الشبكة الآن") }
        AppLog.w("Hunter", "لا يردّ أي عنوان على $netLabel — الإنترنت نفسه متوقف، ومستكشف المسارات ينتظر عودته")
        val t0 = System.currentTimeMillis(); var gap = 1500L
        while (System.currentTimeMillis() - t0 < OFFLINE_MS) {
            delay(gap); gap = (gap * 3 / 2).coerceAtMost(10_000)
            if (NetworkMemory.current(app).first != netKey) return true
            update { it.copy(bytes = it.bytes + 400) }
            if (RaceRun.internet()) { AppLog.i("Hunter", "عاد الإنترنت على $netLabel بعد ${(System.currentTimeMillis() - t0) / 1000} ثانية"); return true }
        }
        return false
    }
    private const val OFFLINE_MS = 10 * 60_000L

    /** استهلاك اليوم بيتحسب أول بأول (كان آخر الجولة بس — والوقوف في النص كان بيضيّعه) */
    @Volatile private var accounted = 0L
    @Synchronized
    private fun account(app: Context, netKey: String) {
        val b = _state.value.bytes
        if (b > accounted) { HuntRings.spend(app, netKey, b - accounted); accounted = b; _state.value = _state.value.copy(dayBytes = HuntRings.spentToday(app, netKey)) }
    }

    // ---------- 2.99.31: عقل مستكشف المسارات (HunterBrain — docs/hunter-brain.md) ----------

    @Volatile private var brainObj: HunterBrain? = null
    /** فشل الوصول بيستنى لآخر الجولة (لو مفيش حاجة وصلت خالص يبقى النت نفسه واقف — مابنتعلّمش منه) */
    private val pendingReach = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, HunterBrain.Arm>>()
    private val brainAlive = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var roundTried = 0
    @Volatile private var brainStopped = 0
    @Volatile private var brainLive: Set<String> = emptySet()
    private const val BRAIN_FILE = "hunter_brain.txt"
    /** العقل مابيوقفش الجولة قبل التجربة رقم كده (استكشاف مضمون في كل جولة) */
    private const val BRAIN_MIN_ROUND = 16
    /** ولا قبل ما يكون اتعلّم من كام نتيجة على الشبكة دي */
    private const val BRAIN_MIN_OBS = 40

    /** العقل بيرتّب جوه كل كام تركيبة من القايمة (عشان ترتيب الأولويات اللي فوق يفضل محترم) */
    private const val BRAIN_WINDOW = 24

    private fun brainOn(app: Context) = com.redteam.snitunnel.AppSettings(app).hunterBrain

    @Synchronized
    private fun brain(app: Context): HunterBrain = brainObj ?: HunterBrain().also { b ->
        runCatching { java.io.File(app.filesDir, BRAIN_FILE).takeIf { it.exists() }?.readText()?.let(b::load) }
            .onFailure { AppLog.w("Hunter", "العقل: تعذّرت قراءة ذاكرته — يبدأ من جديد", it) }
        brainObj = b
    }

    private fun saveBrain(app: Context) {
        val b = brainObj ?: return
        runCatching {
            val tmp = java.io.File(app.filesDir, "$BRAIN_FILE.tmp")
            tmp.writeText(b.save())
            tmp.renameTo(java.io.File(app.filesDir, BRAIN_FILE))
        }.onFailure { AppLog.w("Hunter", "العقل: تعذّر حفظ ذاكرته", it) }
    }

    /** التركيبة بعيون العقل: النوع، العنوان، المنفذ، التقنية، الاسم، المصدر، والمراحل اللي بتعدّيها فعلاً في [tryCand] */
    private fun armOf(c: Cand): HunterBrain.Arm {
        val p = c.profile
        val fam = when {
            isH3(p) -> "cf-h3"
            isCf(p) -> if (p.vSecurity.equals("tls", true)) "cf-tls" else "cf-ws"
            p.protocol.isHysteria -> "hy"
            p.protocol.isAwg -> "awg"
            p.protocol.isGoose -> "goose"
            p.protocol == ProtocolType.SSH_TLS -> "ssh"
            p.protocol.isXray && p.vSecurity.equals("reality", true) -> "reality"
            else -> "other"
        }
        val stages = when {
            c.cf -> listOf(HunterBrain.Stage.REACH, HunterBrain.Stage.TLS, HunterBrain.Stage.TUNNEL, HunterBrain.Stage.HOLD)
            fam == "reality" && p.vServer.isNotBlank() -> listOf(HunterBrain.Stage.REACH, HunterBrain.Stage.TUNNEL, HunterBrain.Stage.HOLD)
            else -> listOf(HunterBrain.Stage.TUNNEL, HunterBrain.Stage.HOLD)
        }
        val port = when { c.port > 0 -> c.port; fam == "hy" -> p.hyPort; fam == "reality" -> p.vPort; else -> 0 }
        val viaHost = (c.cf || c.trick) && c.host.isNotBlank()
        val trick = if (viaHost || p.vFragment) HuntOdds.trickKey(p.vFragment, p.vSniMixed, p.vFp, p.vFragMode, p.vEch) else "none"
        // المصدر من غير أرقام (مثلاً «جار …» أو «دائرة: …») عشان يتجمّع
        val src = c.why.substringBefore(':').filter { !it.isDigit() && it != '.' }.trim().take(24)
        return HunterBrain.Arm(key(c), family(p), fam, if (viaHost) c.host.trim() else "", port, trick, c.name.trim(), src, c.ring, stages)
    }

    private fun brainCtx(netKey: String) = HunterBrain.Ctx(netKey, brainLive)

    private fun brainObserve(app: Context, netKey: String, arm: HunterBrain.Arm, passed: Int, failed: Boolean) {
        runCatching { brain(app).observe(netKey, arm, passed, failed) }.onFailure { AppLog.w("Hunter", "العقل: تعذّر التعلّم", it) }
    }

    /** سطر العرض: «العقل: تعلّم من 412 نتيجة هنا · يعمل هنا: المنفذ 2053 · مغلق هنا: المنفذ 443 · …» */
    private fun brainLine(app: Context, netKey: String): String = runCatching {
        val b = brain(app)
        val obs = b.observations(netKey)
        if (obs == 0) return@runCatching ""
        val parts = arrayListOf("تعلّم من $obs نتيجة على هذه الشبكة")
        b.insight(netKey).takeIf { it.isNotBlank() }?.let { parts += it }
        val sh = b.shiftAt(netKey)
        if (sh > 0 && System.currentTimeMillis() - sh < 24 * 3600_000L)
            parts += "رصد تغيّراً في الحجب قبل ${minutes((System.currentTimeMillis() - sh) / 60_000)}"
        if (brainStopped > 0) parts += "أوقف الجولة مبكراً وتجاوز $brainStopped تركيبة لا تستحق استهلاك البيانات"
        if (!brainOn(app)) parts += "يتعلّم دون أن يرتّب (موقوف من الإعدادات)"
        "العقل: " + parts.joinToString(" · ")
    }.getOrDefault("")

    // ---------- 2.84 (Rust): فحص TLS وفحص QUIC بمحرك الفحص ----------

    private fun quicResult(app: Context, netKey: String): JSONObject? =
        sp(app).getString("quic_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** منفذ ← ردّ على QUIC؟ (آخر فحص على الشبكة، خلال 30 دقيقة) */
    private fun quicOk(app: Context, netKey: String): Map<Int, Boolean> {
        val o = quicResult(app, netKey) ?: return emptyMap()
        if (System.currentTimeMillis() - o.optLong("at") > PRE_TTL) return emptyMap()
        val m = o.optJSONObject("ports") ?: return emptyMap()
        return m.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to m.optBoolean(k) } }.toMap()
    }

    private fun quicLine(o: JSONObject?): String {
        val m = o?.optJSONObject("ports") ?: return ""
        val ks = m.keys().asSequence().toList().sortedBy { it.toIntOrNull() ?: 0 }
        if (ks.isEmpty()) return ""
        // 2.99.53 (#109): حزمة الفحص إصدارها غريب عشان الخادم يرد عليها، والشبكة ممكن ترميها وتعدّي QUIC العادي ← ✗ هنا مش معناها إن Hysteria2 مقفول
        val shape = if (ks.none { m.optBoolean(it) } && InvestigatorRules.udpOpen(verdict)) " (تمنع الشبكة حزمة الفحص نفسها، وHysteria2 يمرّ)" else ""
        return "فحص QUIC: " + ks.joinToString(" ") { "$it${if (m.optBoolean(it)) "✓" else "✗"}" } + shape
    }

    /** 2.84: منافذ Hysteria2 (الأساسي و53 و80 و8080 و3 من نطاق التنقّل) — حزمة QUIC صغيرة لكل منفذ (حوالي 2.5 كيلو) */
    private fun quicStep(app: Context, netKey: String, bases: List<ServerProfile>) {
        if (!ToolBox.has(app, ToolBox.ENGINE)) return
        val hy = bases.firstOrNull { it.protocol.isHysteria && it.hyServer.isNotBlank() } ?: return
        // مع تمويه salamander الخادم بيرمي أي حزمة QUIC عادية — الفحص مالوش معنى
        if (hy.hyObfs.isNotBlank()) { ToolBox.Log.set(ToolBox.QUIC_SCAN, ToolBox.St.SKIP, "تمويه Salamander مفعّل — الفحص لا ينطبق"); return }
        val old = quicResult(app, netKey)
        if (old != null && System.currentTimeMillis() - old.optLong("at") < PRE_TTL) {
            ToolBox.Log.set(ToolBox.QUIC_SCAN, ToolBox.St.SKIP, quicLine(old).removePrefix("فحص QUIC: ").ifBlank { "نتيجته محفوظة" })
            return
        }
        val host = hy.hyServer.trim().substringBefore(',').let { h -> if (h.count { it == ':' } == 1) h.substringBefore(':') else h }
        val rnd = Random()
        val hop = Regex("(\\d+)\\s*-\\s*(\\d+)").find(hy.hyHop)?.let { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            if (b > a) List(3) { a + rnd.nextInt(b - a + 1) } else emptyList()
        }.orEmpty()
        val ports = (listOf(hy.hyPort, 53, 80, 8080) + hop).distinct()
        update { it.copy(status = "فحص QUIC لمنافذ Hysteria2 (${ports.size})…", bytes = it.bytes + ports.size * 2_600L) }
        val res = ToolBox.Log.track(ToolBox.QUIC_SCAN, "جارٍ فحص ${ports.size} منفذاً", { o -> quicLine(o).removePrefix("فحص QUIC: ") }) {
            ToolBox.quicScan(app, ports.map { "$host:$it" })?.let { m ->
                JSONObject().put("at", System.currentTimeMillis()).put("ports", JSONObject().apply {
                    ports.forEach { p -> put(p.toString(), m["$host:$p"]?.r.let { it == "vn" || it == "data" }) }
                })
            }
        } ?: return
        sp(app).edit().putString("quic_$netKey", res.toString()).apply()
        AppLog.i("Hunter", quicLine(res))
    }

    // ---------- 2.83: الانتظار و«ابحث الآن» ----------

    @Volatile private var wakeNow = false

    /** 2.83: زرار «ابحث الآن» — يلغي انتظار الجولة الجاية ويبدأ الدوائر من الأول على الشبكة دي */
    fun searchNow() { wakeNow = true }

    private enum class Wake { TIME, USER, NET, CF }

    /**
     * انتظار بين الجولات. 2.83: بيصحى بدري لو الشبكة اتغيّرت، أو المستخدم داس «ابحث الآن»، أو (لو Cloudflare كان مغلق)
     * Cloudflare رجع يفتح — بفحص عنوانين على 443 كل دقيقة (أقل من كيلو).
     */
    private suspend fun waitFor(app: Context, netKey: String, ms: Long, why: String = ""): Wake {
        val end = System.currentTimeMillis() + ms
        wakeNow = false
        if (ms > ROUND_GAP_MS) update { it.copy(waitUntil = end, waitWhy = why) }
        val watchCf = ms > 60_000 && cfBlocked(app, netKey)
        var nextCf = System.currentTimeMillis() + 60_000
        var tick = 0
        try {
            while (currentCoroutineContext().isActive) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return Wake.TIME
                delay(minOf(left, 1_000L))
                if (wakeNow) {
                    wakeNow = false
                    AppLog.i("Hunter", "«ابحث الآن» — إلغاء الانتظار")
                    return Wake.USER
                }
                if (++tick % 5 == 0 && online(app)) {
                    val (k, _) = NetworkMemory.current(app)
                    if (k != netKey) return Wake.NET
                }
                // 2.89: اتصال عبر Cloudflare نجح (الـ VPN مثلاً) وهو مستني بسبب القفل
                if (watchCf && cfOpenSignal) { cfOpenSignal = false; return Wake.CF }
                if (watchCf && System.currentTimeMillis() >= nextCf) {
                    nextCf += 60_000
                    update { it.copy(bytes = it.bytes + COST_TCP * 2) }
                    if (CF_VERIFY.take(2).any { h -> AddressPool.check(h, 443, 3000) != null }) {
                        sp(app).edit().remove("pre_$netKey").apply()
                        flip(app, netKey, true)
                        AppLog.i("Hunter", "Cloudflare عاد يفتح على هذه الشبكة — يُستأنف البحث الآن")
                        return Wake.CF
                    }
                }
            }
            return Wake.TIME
        } finally {
            update { it.copy(waitUntil = 0, waitWhy = "") }
        }
    }

    // ---------- 2.83: سبب التخطّي + «عنوان ناجح = تركيبة واحدة» ----------

    private val skipLive = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val skipHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** الـ VPN متصل بـ AmneziaWG: أي حارة بنفس المفتاح بتخطف الاتصال منه */
    @Volatile private var skipAwg = false
    private val skipNotCf = java.util.concurrent.atomic.AtomicInteger()

    private fun hostKey(c: Cand) = c.host.trim().lowercase()

    /** التركيبة تتخطّى؟ (طريقها شغّال هنا، أو عنوانها عنده تركيبة شغّالة) — وبيسجّل السبب للعرض */
    private fun skipped(c: Cand, known: Set<String>, winHosts: Set<String>): Boolean {
        if (ComboLife.routeSig(c.profile) in known) { skipLive += ComboLife.routeLabel(c.profile); return true }
        if ((c.cf || c.trick) && c.host.isNotBlank() && hostKey(c) in winHosts) { skipHosts += hostKey(c); return true }
        directKey(c.profile)?.let { if (it in winHosts) { skipHosts += it; return true } }
        return false
    }

    /** 2.89: «عنوان ناجح = تركيبة واحدة» للمباشر: Reality أو Hysteria2 على عنوان الخادم (أي منفذ) */
    private fun directKey(p: ServerProfile): String? = when {
        p.protocol.isXray && p.vSecurity.equals("reality", true) && p.vServer.isNotBlank() ->
            (if (RealitySni.isFree(p)) "d|free|" else "d|reality|") + p.vServer.trim().lowercase()   // 2.99.51: «الاسم الحر» طريق لوحده
        p.protocol.isHysteria && p.hyServer.isNotBlank() -> "d|hy|" + p.hyServer.trim().substringBefore(',').substringBefore(':').lowercase()
        else -> null
    }

    /** 2.89: نوع الطريق لقاعدة «كفاية كده» */
    private fun family(p: ServerProfile): String = when {
        p.protocol.isHysteria || p.protocol.isAwg -> "udp"
        p.protocol.isGoose -> "goose"
        isCf(p) && !p.vServer.trim().let { AddressPool.v4(it) != null && !AddressPool.isCloudflare(it) } -> "cf"
        else -> "direct"
    }

    private fun skippedLine(): String {
        val parts = listOfNotNull(
            skipLive.size.takeIf { it > 0 }?.let { "طرق تعمل الآن: $it" },
            skipHosts.size.takeIf { it > 0 }?.let { "عناوين لها تركيبة تعمل: $it" },
            skipNotCf.get().takeIf { it > 0 }?.let { "مواقع ليست على Cloudflare: $it" },
            "AmneziaWG (الاتصال الحالي يستخدمها، وتجربتها تقطعه)".takeIf { skipAwg })
        return if (parts.isEmpty()) "" else "تخطّى في هذه الجولة — " + parts.joinToString(" · ")
    }

    /**
     * 2.77: تركيبات دايرة. Cloudflare: كل مواقع الدايرة اللي على Cloudflare كعناوين (فحص المنفذ رخيص ~400 بايت) —
     * حتى لو Cloudflare «مغلق» هنا، لأن ده الهدف: عناوين ممكن الشبكة سايباها مفتوحة. UDP: الاسم تمويه بس — عيّنة،
     * والباقي في جولة التعمّق لو اسم منها نجح. الطرق المباشرة للخادم مرة واحدة على الشبكة.
     */
    private suspend fun ringPlan(app: Context, ring: HuntRings.Ring, bases: List<ServerProfile>, netKey: String, tried: Set<String>,
                                 closedPorts: Set<Int>, includeUdp: Boolean, known: Set<String>,
                                 deep: Boolean, deepNames: List<String>, deepCf: List<Pair<String, String>>,
                                 winHosts: Set<String> = emptySet(),
                                 /** 2.99.61: اللي اتجرّب من المجموعة دي قبل ما البحث يقف في نصها */
                                 resumed: Set<Int> = emptySet()): List<Cand> {
        val why = "مجموعة: ${ring.name}"
        val out = ArrayList<Cand>()
        val goodPorts = portRank(app, netKey)
        // الطرق المعروفة هنا بتتشال تحت بالطريق الفعلي (النوع + المنفذ)، مش هنا
        val cfBases = bases.filter(::isCf)
        if (cfBases.isNotEmpty()) {
            val hosts: List<Pair<String, String>> = if (deep) deepCf else {
                update { it.copy(status = "${HuntRings.label(app, ring)} — يتحقق من المواقع المستضافة على Cloudflare…") }
                // 2.90: بالتوازي، والقاعدة المصرية: بس اللي CI علّمه إنه على Cloudflare (من غير DNS على الباقي)
                val check = if (ring.id == HuntRings.DB) ring.hosts.filter { HuntRings.dbIsCf(app, it) } else ring.hosts
                coroutineScope { check.map { h -> async { HuntRings.cfIp(app, h)?.let { h to why } } }.awaitAll() }.filterNotNull()
            }
            if (!deep) {
                AppLog.i("Hunter", "${ring.name}: ${hosts.size} من ${ring.hosts.size} موقعاً على Cloudflare")
                skipNotCf.addAndGet(ring.hosts.size - hosts.size)
                val on = hosts.map { it.first }.toSet()
                HuntLog.note(app, netKey, ring.id, ring.hosts.filter { it !in on && (ring.id == HuntRings.DB || HuntRings.notCf(app, it)) }, HuntLog.Res.OUT)
            }
            for (b in cfBases) {
                if (isH3(b) && !includeUdp) continue   // 2.99.8: UDP مقفول هنا
                val tls = b.vSecurity.equals("tls", true)
                val ports = (listOf(b.vPort) + (if (isH3(b)) emptyList() else if (tls) listOf(443, 8443) else listOf(80, 8080))).distinct()
                    .filter { it !in closedPorts }.sortedByDescending { goodPorts[it] ?: 0 }.take(2)
                for ((h, w) in hosts) for (p in ports)
                    out += Cand(b, b.copy(vServer = h, vPort = p, backupAddresses = ""), "${b.protocol.label} · $h:$p", w, true, h, p, ring = ring.id)
            }
        }
        if (includeUdp) {
            // 2.90: «عناويني» ممكن فيها IPs — اسم التمويه لازم يكون اسم موقع
            val names = if (deep) deepNames else ring.hosts.filter { AddressPool.v4(it) == null }.take(HuntRings.UDP_SAMPLE)
            for (b in bases) when {
                b.protocol.isHysteria -> names.forEach { n ->
                    out += Cand(b, b.copy(hySni = n), "Hysteria2 · SNI $n", why, false, nameKind = "hy", name = n, ring = ring.id)
                }
                b.protocol.isAwg -> names.forEach { n ->
                    out += Cand(b, b.copy(awgI1Mode = com.redteam.snitunnel.profile.AwgPresets.SNI, awgI1Sni = n),
                        "AmneziaWG · I1 $n", why, false, nameKind = "awg", name = n, ring = ring.id)
                }
            }
        }
        bases.filter(::isDirectTcp).forEach { b -> out += directCands(b) }
        val now = System.currentTimeMillis()
        val (ready, resting) = byOdds(app, netKey, out.filter { key(it) !in tried && key(it).hashCode() !in resumed && !skipped(it, known, winHosts) }
            .distinctBy { key(it) }, Random())
            .partition { !ComboLife.stat(app, netKey, it.profile).resting(now) }
        return ready + resting
    }

    /**
     * 2.79: ترتيب بعيّنة من درجات [HuntOdds] (بتتحسب مرة واحدة لكل تركيبة قبل الترتيب).
     * Cloudflare: العنوان × المنفذ × التقنية، والعنصر الجديد بيبدأ من درجة على حسب مصدره. UDP: اسم التمويه. الباقي: 0.5.
     */
    private fun byOdds(app: Context, netKey: String, list: List<Cand>, rnd: Random): List<Cand> {
        if (list.size < 2) return list
        // 2.99.31: العقل (لو مفعّل) — ولو وقع لأي سبب بنرجع للترتيب القديم
        if (brainOn(app)) runCatching {
            val byId = list.associateBy { key(it) }
            return brain(app).rank(brainCtx(netKey), list.map(::armOf), rnd, batch = 6).mapNotNull { byId[it.arm.id] }
        }.onFailure { AppLog.w("Hunter", "العقل: تعذّر الترتيب — الترتيب القديم", it) }
        fun prior(why: String) = when {
            why.startsWith("عنوان الطريقة") || why.startsWith("دفتر") -> 0.6
            why.startsWith("فحص Cloudflare") -> 0.65
            why.startsWith("فحص DNS") -> 0.55
            why.startsWith("عينة") -> 0.45
            else -> 0.5
        }
        return list.map { c ->
            val score = when {
                c.host.isNotBlank() && (c.cf || c.trick) ->
                    HuntOdds.sample(app, netKey, HuntOdds.IP, HuntOdds.ipKey(c.host), rnd, prior(c.why)) *
                        HuntOdds.sample(app, netKey, HuntOdds.PORT, c.port.toString(), rnd) *
                        HuntOdds.sample(app, netKey, HuntOdds.TRICK, HuntOdds.trickKey(c.profile.vFragment, c.profile.vSniMixed, c.profile.vFp, c.profile.vFragMode, c.profile.vEch), rnd, 0.6)
                c.nameKind.isNotEmpty() -> HuntOdds.sample(app, netKey, HuntOdds.NAME, "${c.nameKind}:${c.name}", rnd)
                else -> 0.5
            }
            c to score
        }.sortedByDescending { it.second }.map { it.first }
    }

    /** 2.77: التعمّق حوالين عنوان Cloudflare عدّى المصافحة: أسماء فرعية من شهادته (على Cloudflare) + جيران الـ IP */
    private suspend fun ringDeepCf(app: Context, hits: List<Cand>): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        val rnd = Random()
        for (c in hits.distinctBy { it.host }.take(3)) {
            HuntRings.subNames(c.host, 8).forEach { n -> if (HuntRings.cfIp(app, n) != null) out.putIfAbsent(n, "فرعي من ${c.host}") }
            HuntRings.cfIp(app, c.host)?.let { ip ->
                HuntPlanner.neighbors(ip, n24 = 3, n20 = 2, n16 = 1, rnd = rnd).forEach { (n, _) -> out.putIfAbsent(n, "جار ${c.host}") }
            }
        }
        val seen = hits.map { it.host }.toSet()
        return out.filterKeys { it !in seen }.toList().take(HuntRings.CF_DEEP_MAX)
    }

    /** 2.77: التعمّق في أسماء UDP: أسماء فرعية من شهادة الاسم اللي نجح + باقي أسماء الدايرة */
    private suspend fun ringDeepNames(ring: HuntRings.Ring, hits: List<Cand>): List<String> {
        if (hits.isEmpty()) return emptyList()
        val won = hits.map { it.name }.filter { it.isNotBlank() }.distinct()
        val subs = won.take(2).flatMap { HuntRings.subNames(it, 5) }
        return (subs + ring.hosts.drop(HuntRings.UDP_SAMPLE)).filter { it !in won }.distinct().take(HuntRings.UDP_DEEP_MAX)
    }

    private fun key(c: Cand) = "${c.base.id}|${c.label}"

    private fun online(app: Context): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        return cm.activeNetwork != null
    }

    /** اتصال كامل لتركيبة مالهاش حارة في [Race] (GooseRelay وSSH-TLS) */
    private suspend fun tryCand(app: Context, c: Cand, netKey: String): Outcome {
        update { it.copy(tried = it.tried + 1, bytes = it.bytes + COST_FULL) }
        val arm = armOf(c)
        val t0 = System.currentTimeMillis()
        val r = ServerTester.test(c.profile)
        val tun = arm.stages.indexOf(HunterBrain.Stage.TUNNEL)
        brainObserve(app, netKey, arm, if (r.ok) tun + 1 else tun, !r.ok)
        if (r.ok) brainAlive.incrementAndGet()
        runCatching { brain(app).cost(arm, HunterBrain.Stage.TUNNEL, COST_FULL / 1024.0, (System.currentTimeMillis() - t0) / 1000.0) }
        push(Attempt(c.label, 3, r.ok, if (r.ok) "${r.totalMs} ms" else r.summary))
        return if (r.ok) Outcome.WIN else Outcome.FULL
    }

    // ---------- 2.79: بصمة الفشل وأنصاف النجاح ----------

    private fun noteWhy(w: AddressPool.Why) { whyCount.merge(w, 1) { a, b -> a + b } }

    private fun whyLabel(w: AddressPool.Why): String = when (w) {
        AddressPool.Why.OK -> "نجح"
        AddressPool.Why.DNS -> "فشل DNS"
        AddressPool.Why.TIMEOUT -> "لا ردّ"
        AddressPool.Why.REFUSED -> "رفض فوري"
        AddressPool.Why.RESET -> "قطع فوري"
        AddressPool.Why.TLS_RESET -> "قطع عند الاسم"
        AddressPool.Why.TLS_TIMEOUT -> "تجاهل بعد الاسم"
        AddressPool.Why.TLS_CERT -> "شهادة غريبة"
        AddressPool.Why.NO_UPGRADE -> "وصل ولم يكمل"
        AddressPool.Why.OTHER -> "سبب آخر"
    }

    /** سطر بصمة الحجب: أكتر 3 أسباب + معناها واللي مستكشف المسارات بيعمله + الانقطاع في التأكيد */
    private fun traitsLine(): String {
        val m = whyCount.toMap()
        if (m.isEmpty() && dropSecs.isEmpty() && witnessNote.isBlank()) return ""
        val top = m.entries.sortedByDescending { it.value }.take(3).joinToString(" · ") { "${whyLabel(it.key)} ${it.value}" }
        val sni = (m[AddressPool.Why.TLS_RESET] ?: 0) + (m[AddressPool.Why.TLS_TIMEOUT] ?: 0)
        val ip = (m[AddressPool.Why.TIMEOUT] ?: 0) + (m[AddressPool.Why.DNS] ?: 0)
        val rej = (m[AddressPool.Why.REFUSED] ?: 0) + (m[AddressPool.Why.RESET] ?: 0)
        val up = m[AddressPool.Why.NO_UPGRADE] ?: 0
        val mx = maxOf(sni, ip, rej, up)
        val hint = when {
            mx == 0 -> ""
            sni == mx -> "الشبكة تفلتر باسم الموقع — تُجرَّب تقنيات TLS أولاً"
            up == mx -> "العناوين تصل والخادم لا يكمل — يُجرَّب نقل أو منفذ آخر على العنوان نفسه"
            rej == mx -> "الشبكة ترفض المنافذ — تُبدَّل المنافذ"
            else -> "الشبكة تحجب العناوين نفسها — تُبدَّل العناوين والنطاقات"
        }
        val drops = dropSecs.toList().sorted()
        val drop = if (drops.size >= 2) "الاتصال ينقطع غالباً بعد ~${drops[drops.size / 2]} ثانية" else ""
        return listOf(if (top.isNotBlank()) "بصمة الحجب: $top" else "", hint, drop, witnessNote).filter { it.isNotBlank() }.joinToString(" — ")
    }

    /** 2.82: معنى «الخادم شاهد» في سطر: الطلب بيوصل والرد بيتحجب، ولا مابيوصلش أصلاً */
    // ---------- 2.99.50 (#100): المحقّق ----------

    /** true = المحقّق شغّال على الخادم ده (سواء حكم أو مستني تقرير) — false = الطريقة القديمة */
    private suspend fun investigate(app: Context, group: ServerGroup, bases: List<ServerProfile>, netKey: String, netLabel: String, serverIp: String): Boolean {
        update { it.copy(status = "المحقّق: يسأل خادمك عمّا يصل إليه من $netLabel…") }
        fun show() {
            val f = Investigator.last(app, netKey) ?: run { verdict = null; twin = null; update { it.copy(detective = "", detectiveMore = "") }; return }
            verdict = f.verdict.takeIf { it.usable }
            detectiveBase = f.more()
            if (f.verdict != lastVerdict || twin == null) twinStart(app, f.verdict)
            update { it.copy(detective = f.line) }
            twinShow(app, netKey)
        }
        val changed = runCatching { brain(app).shiftAt(netKey) }.getOrDefault(0L)
        val t0 = System.currentTimeMillis()
        val on = try {
            Investigator.beforeHunt(app, group, bases, netKey, serverIp, changed) { if (NetworkMemory.current(app).first == netKey) show() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { AppLog.w("Hunter", "المحقّق: تعذّر العمل — يكمل مستكشف المسارات كالمعتاد", e); false }
        if (on) {
            Investigator.last(app, netKey)?.takeIf { it.at >= t0 }?.let { f -> update { it.copy(bytes = it.bytes + (f.kb * 1024).toLong()) } }
            show()
        }
        return on
    }

    // ---------- 2.99.51 (#101): توأم فودافون ----------

    /** حكم جديد ← الأشكال الممكنة من الجدول، وعليها كل اللي اتجرّب هنا لحد دلوقتي */
    private fun twinStart(app: Context, v: InvestigatorRules.Verdict) {
        lastVerdict = v
        twin = runCatching {
            val t = twinTable ?: Twin.parse(app.assets.open("twin.tsv").bufferedReader().use { it.readText() }).also { twinTable = it }
            Twin.belief(t, v)
        }.onFailure { AppLog.w("Hunter", "التوأم: تعذّرت قراءة الجدول — يكمل مستكشف المسارات بترتيب المحقّق", it) }.getOrNull()
        twin?.let { b -> twinTries.forEach { (m, r) -> r.forEach { b.see(m, it == '✓') } } }
    }

    /** نتيجة محاولة حقيقية. خدمة واقفة على الخادم ← فشلها مش دليل على الحجب */
    private fun twinSee(app: Context, netKey: String, p: ServerProfile, ok: Boolean) {
        val v = lastVerdict ?: return
        if (!ok && isLate(p)) return
        val m = Twin.methodOf(wayOf(p), v) ?: return
        twinTries.merge(m, if (ok) "✓" else "✗") { a, b -> (a + b).takeLast(6) }
        twin?.see(m, ok)
        twinShow(app, netKey)
    }

    private fun twinShow(app: Context, netKey: String) {
        val t = twin?.text().orEmpty()
        update { it.copy(detectiveMore = listOf(detectiveBase, t).filter { x -> x.isNotBlank() }.joinToString("\n\n")) }
        val tries = twinTries.toSortedMap().entries.joinToString(" · ") { "${it.key} ${it.value}" }
        sp(app).edit().putString("twin_$netKey", listOf(t, if (tries.isBlank()) "" else "نتائج التجارب بمفاتيح التوأم: $tries",
            if (lastVerdict?.status == "unknown") "نوع حجب جديد: هذه التفاصيل تكفي لإضافته إلى التوأم." else "").filter { it.isNotBlank() }.joinToString("\n")).apply()
    }

    /** للتقرير الشامل */
    fun twinReport(ctx: Context, netKey: String): String? = sp(ctx.applicationContext).getString("twin_$netKey", null)?.takeIf { it.isNotBlank() }

    /** 0 = متوقّع يعدّي · 1 = مانعرفش · 2 = متوقّع يتحجب ([InvestigatorRules.rank]) · 3 = مرتاحة */
    private fun classOf(c: Cand): Int {
        if (key(c) in restingKeys) return 3
        val r = InvestigatorRules.rank(verdict, wayOf(c.profile, c.trick))
        return if (isLate(c.base)) maxOf(r, 1) else r
    }

    /** 2.99.51: درجة المحقّق الأول، وجواها ترتيب التوأم، وجواه الطرق العادية قبل «الاسم الحر» */
    private fun tierOf(c: Cand): Int {
        val k = classOf(c)
        val t = if (k == 3) 0 else twin?.rank(wayOf(c.profile, c.trick)) ?: 0
        return k * 6 + t * 2 + if (RealitySni.isReality(c.profile) && c.profile.vFragment) 1 else 0
    }

    private fun isLate(p: ServerProfile) = (p.protocol.isHysteria && "hy" in lateKinds) || (p.protocol.isAwg && "awg" in lateKinds)

    /**
     * 2.99.53 (#108): المحقّق شايف إيه في الطريقة دي دلوقتي — لزرار الاتصال: 0 = متوقّع تعدّي · 1 = مانعرفش (أو مفيش حكم حديث) · 2 = متوقّع تتحجب.
     * نجاح حقيقي على الشبكة دي بعد الحكم أصدق منه.
     */
    fun expected(ctx: Context, netKey: String, p: ServerProfile): Int = runCatching {
        val f = Investigator.last(ctx, netKey)?.takeIf { it.fresh && it.verdict.usable && it.at > brain(ctx.applicationContext).shiftAt(netKey) } ?: return 1
        if (NetworkMemory.stat(ctx, p.id, netKey).lastOkAt > f.at) return 0
        InvestigatorRules.rank(f.verdict, wayOf(if (RealitySni.isAuto(p)) p.copy(vSni = "") else p))   // الاسم التلقائي بيتغيّر — مانحكمش بيه
    }.getOrDefault(1)

    /** الطريقة زي ما الشبكة بتشوفها — عشان نعرف حكم المحقّق عليها */
    private fun wayOf(p: ServerProfile, trick: Boolean = false): InvestigatorRules.Way {
        return when {
            p.protocol.isHysteria -> InvestigatorRules.Way(InvestigatorRules.Path.HYSTERIA, if (p.hyHop.isBlank()) p.hyPort else 0, obfs = p.hyObfs.isNotBlank())
            p.protocol.isAwg -> InvestigatorRules.Way(InvestigatorRules.Path.AWG, p.awgEndpoint.substringAfterLast(':', "").toIntOrNull() ?: 0, cut = p.awgCut, mtu = p.awgMtu)
            p.protocol == ProtocolType.SSH_TLS -> InvestigatorRules.Way(InvestigatorRules.Path.DIRECT_TLS, p.plPort, p.plSni.trim(), reality = false)
            isDirectTcp(p) -> InvestigatorRules.Way(InvestigatorRules.Path.DIRECT_TLS, p.vPort, p.vSni.trim(), trick = trick,
                frag = p.vFragMode.trim().ifEmpty { if (TlsTricks.fragCustom) "custom" else "" }.takeIf { p.vFragment })
            else -> InvestigatorRules.Way(InvestigatorRules.Path.OTHER)
        }
    }

    /** Reality بـ 4 أسماء غير الاسم الممنوع (الأسماء اليدوية مابتتغيّرش). 2.99.51: الرابع من جوجل — لو يوتيوب كله هو الممنوع */
    private fun otherNames(bases: List<ServerProfile>, v: InvestigatorRules.Verdict?): List<Cand> =
        bases.filter { RealitySni.isAuto(it) }.take(1).flatMap { b ->
            fun free(l: List<String>) = l.filter { !it.equals(v?.name, true) && !it.equals(b.vSni.trim(), true) }
            (free(YtNames.YOUTUBE).take(3) + free(YtNames.GOOGLE).take(1)).map { n ->
                val p = b.copy(vSni = n)
                Cand(b, p, "${ComboLife.routeLabel(p)} · SNI $n", "اسم آخر", false)
            }
        }

    /**
     * 2.99.51 (#101): Reality وأول رسالة متقسّمة. باسم جوجل («اسم حر») دايماً، عشان يبقى فيه طريق شغّال لو أسماء يوتيوب اتقفلت؛
     * وبالاسم الممنوع نفسه لو المحقّق قال إن الحجب بالاسم. أول واحد ينجح بيوقف الباقي ([skipped]).
     * "split" مش هنا: في التوأم مابيعدّيش من حاجة الباقي مابيعدّيش منها.
     */
    private fun splitNames(bases: List<ServerProfile>, v: InvestigatorRules.Verdict?): List<Cand> =
        bases.filter { RealitySni.isAuto(it) }.take(1).flatMap { b ->
            val names = listOfNotNull(YtNames.GOOGLE.first(), v?.name?.takeIf { InvestigatorRules.nameFilter(v) && it.lowercase() in YtNames.YOUTUBE })
            names.flatMap { n -> listOf("tiny2", "tiny", "slow", "").map { m ->
                val p = b.copy(vSni = n, vFragment = true, vFragMode = m, vSniMixed = false)
                Cand(b, p, "${ComboLife.routeLabel(p)} · $n · Fragment" + if (m.isEmpty()) "" else " ($m)", "تقسيم أول رسالة", false)
            } }
        }

    private fun witnessNoteOf(w: JSONObject?): String {
        if (w == null || w.has("missing")) return ""
        val t = w.optJSONObject("tcp") ?: return ""
        val ks = t.keys().asSequence().toList().sortedBy { it.toIntOrNull() ?: 0 }
        val noReply = ks.filter { t.optString(it) == "NO_REPLY" }
        val blocked = ks.filter { t.optString(it) == "BLOCKED" }
        val u = w.optJSONObject("udp")
        val udpBlocked = if (u == null) emptyList()
            else u.keys().asSequence().toList().filter { u.optString(it) == "BLOCKED" }.sortedBy { it.toIntOrNull() ?: 0 }
        return listOfNotNull(
            if (noReply.isNotEmpty()) "الطلب يصل إلى الخادم والرد يُحجب في الطريق (TCP ${noReply.joinToString(" و")})" else null,
            if (blocked.isNotEmpty()) "لا يصل إلى الخادم أصلاً (TCP ${blocked.joinToString(" و")})" else null,
            if (udpBlocked.isNotEmpty()) "UDP ${udpBlocked.joinToString(" و")} لا يصل" else null
        ).joinToString("، ").let { if (it.isBlank()) "" else "الخادم شاهد: $it" }
    }

    /** 2.79: الشبكة اتأكد إنها بتفلتر بالاسم في آخر 6 ساعات */
    private fun sniFilter(app: Context, netKey: String): Boolean =
        System.currentTimeMillis() - sp(app).getLong("sni_filter_$netKey", 0) < 6 * 3600_000L

    /**
     * 2.81: التلقيح المتبادل — مكوّن نجح في طريقة بيتجرّب في الطرق التانية: عنوان Cloudflare ومنفذه مع باقي البروتوكولات
     * والنقل (نفس نوع الأمان)، واسم تمويه Hysteria2 كاسم I1 لـ AmneziaWG والعكس.
     */
    private fun cross(p: ServerProfile, bases: List<ServerProfile>): List<Cand> {
        val out = ArrayList<Cand>()
        val why = "تلقيح من طريقة ناجحة"
        when {
            isCf(p) && p.vServer.isNotBlank() && !AddressBook.isAuto(p.vServer) -> {
                val h = p.vServer.trim()
                bases.filter { isCf(it) && it.vSecurity.equals(p.vSecurity, true) && !(it.protocol == p.protocol && it.vNetwork == p.vNetwork) }
                    .forEach { b ->
                        out += Cand(b, b.copy(vServer = h, vPort = p.vPort, backupAddresses = ""), "${b.protocol.label} · $h:${p.vPort}",
                            "$why: العنوان نفسه", true, h, p.vPort)
                    }
            }
            p.protocol.isHysteria && p.hySni.isNotBlank() -> bases.filter { it.protocol.isAwg }.forEach { b ->
                out += Cand(b, b.copy(awgI1Mode = com.redteam.snitunnel.profile.AwgPresets.SNI, awgI1Sni = p.hySni.trim()),
                    "AmneziaWG · I1 ${p.hySni.trim()}", "$why: اسم Hysteria2", false, nameKind = "awg", name = p.hySni.trim())
            }
            p.protocol.isAwg && p.awgI1Mode == com.redteam.snitunnel.profile.AwgPresets.SNI && p.awgI1Sni.isNotBlank() ->
                bases.filter { it.protocol.isHysteria }.forEach { b ->
                    out += Cand(b, b.copy(hySni = p.awgI1Sni.trim()), "Hysteria2 · SNI ${p.awgI1Sni.trim()}", "$why: اسم AmneziaWG",
                        false, nameKind = "hy", name = p.awgI1Sni.trim())
                }
        }
        return out
    }

    /**
     * 2.79: نسخ من محاولة قرّبت، كل نسخة متغيّر فيها حاجة واحدة: منفذ تاني من نفس النوع، أو طريقة تانية (نقل أو بروتوكول)
     * على نفس العنوان والمنفذ، أو تقنيات TLS.
     */
    private fun mutate(app: Context, c: Cand, bases: List<ServerProfile>, netKey: String): List<Cand> {
        val out = ArrayList<Cand>()
        val p = c.profile
        if (c.host.isBlank() || !isCf(p)) return out
        val why = "تعديل على محاولة قريبة"
        val tls = p.vSecurity.equals("tls", true)
        val sfx = if (c.trick) " · " + c.label.substringAfterLast(" · ") else ""
        val rank = portRank(app, netKey)
        (if (isH3(p)) emptyList() else if (tls) TLS_PORTS else PLAIN_PORTS).filter { it != c.port }.sortedByDescending { rank[it] ?: 0 }.take(2).forEach { port ->
            out += Cand(c.base, p.copy(vPort = port), "${c.base.protocol.label} · ${c.host}:$port$sfx", "$why: منفذ آخر",
                true, c.host, port, ring = c.ring)
        }
        bases.filter { isCf(it) && it.id != c.base.id && it.vSecurity.equals(p.vSecurity, true) && (!isH3(it) || c.port == 443) }.take(2).forEach { b2 ->
            out += Cand(b2, b2.copy(vServer = c.host, vPort = c.port, backupAddresses = "", vFragment = p.vFragment,
                vSniMixed = p.vSniMixed, vFp = p.vFp), "${b2.protocol.label} · ${c.host}:${c.port}$sfx", "$why: طريقة أخرى",
                true, c.host, c.port, ring = c.ring)
        }
        if (tls && !c.trick && !isH3(p)) out += trickVariants(c)
        return out
    }

    /** ترتيب التركيبات: اللي نجح هنا ← جيرانه ← دفتر العناوين ← عينة متوازنة من Cloudflare */
    private fun plan(app: Context, bases: List<ServerProfile>, netKey: String, tried: Set<String>,
                     closedPorts: Set<Int> = emptySet(), later: Map<String, String> = emptyMap(),
                     includeUdp: Boolean = true, known: Set<String> = emptySet(), cfOff: Boolean = false,
                     winHosts: Set<String> = emptySet()): List<Cand> {
        val rnd = Random()
        val hm = HunterMemory(app)
        // 2.79: «مفيش ميت للأبد» — النطاق اللي فشل بياخد فرصة على حسب درجته (بتعلى مع الوقت)، مش بيتشال 3 أيام
        val dead = hm.dead(netKey).filter { HuntOdds.sample(app, netKey, HuntOdds.IP, it, rnd, prior = 0.3) < 0.4 }.toSet()
        val hosts = LinkedHashMap<String, String>()
        fun add(h: String, why: String) {
            val t = h.trim()
            if (t.isBlank() || AddressBook.isAuto(t)) return
            if (AddressPool.v4(t) != null && HuntPlanner.key24(t) in dead) return
            hosts.putIfAbsent(t, why)
        }
        // 2.75: مابيبدأش من عناوين اللي نجح من قبل — دي بيتأكد منها الفحص السريع
        bases.filter(::isCf).forEach { add(it.vServer, "عنوان الطريقة") }
        val book = runCatching {
            AddressBook.ranked(app, netKey).filter { AddressBook.health(it, netKey).rank >= AddressBook.Health.OTHER_NET.rank }.map { it.host }
        }.getOrDefault(emptyList())
        book.take(12).forEach { add(it, "دفتر العناوين") }
        // 2.71: أسرع عناوين CloudflareSpeedTest على الشبكة دي + العناوين الحقيقية من dnsx
        CfDeep.spares(app, netKey, 10).forEach { add(it.ip, "فحص Cloudflare") }
        HunterTools.dnsIps(app, netKey).take(4).forEach { add(it, "فحص DNS") }
        hm.good(netKey).take(6).forEach { sub ->
            HuntPlanner.neighbors("$sub.1", n24 = 3, n20 = 2, n16 = 1, rnd = rnd).forEach { (ip, why) -> add(ip, why) }
        }
        HuntPlanner.balanced(24, avoid = dead, rnd = rnd).forEach { add(it, "عينة Cloudflare") }

        val goodPorts = portRank(app, netKey)
        val cf = ArrayList<Cand>()
        for (b in bases.filter(::isCf)) {
            if (cfOff) break
            if (isH3(b) && !includeUdp) continue   // 2.99.8: UDP مقفول هنا ← بيستنى زي Hysteria2
            val tls = b.vSecurity.equals("tls", true)
            val ports = (listOf(b.vPort) + (if (isH3(b)) emptyList() else if (tls) TLS_PORTS else PLAIN_PORTS)).distinct()
                .filter { it !in closedPorts }   // فحص المنافذ قال إنه مغلق على هذه الشبكة
                .sortedByDescending { goodPorts[it] ?: 0 }
                .filter { (goodPorts[it] ?: 0) > -3 || rnd.nextInt(5) == 0 }   // المنافذ المغلقة هنا: عينة صغيرة بس
            for ((h, why) in hosts) for (p in ports)
                cf += Cand(b, b.copy(vServer = h, vPort = p, backupAddresses = ""), "${b.protocol.label} · $h:$p", why, true, h, p)
        }
        // الطرق اللي مش عبر Cloudflare: تنويعات قليلة بتروح للمرحلة 3 على طول
        val udp = ArrayList<Cand>(); val last = ArrayList<Cand>(); val direct = ArrayList<Cand>()
        for (b in bases) when {
            b.protocol.isHysteria -> {
                // 3) الأسماء: الحالي + أحسن اللي نجح على الشبكة دي + اسمين جداد من القايمة الأوسع
                HunterTools.pickNames(app, netKey, "hy", listOf(b.hySni) + HY_SNIS.take(2), HY_SNIS + HunterTools.EXTRA_NAMES).forEach { n ->
                    udp += Cand(b, b.copy(hySni = n), "Hysteria2 · SNI $n", "اسم QUIC", false, nameKind = "hy", name = n)
                }
                // UDP 53 بيتحوّل لـ Hysteria2 على السيرفر (dnstt-to-hy2.sh) — منفذ ثابت من غير تنقّل
                if (b.hyPort != 53) listOf(b.hySni.ifBlank { HY_SNIS.first() }).forEach { n ->
                    udp += Cand(b, b.copy(hyPort = 53, hyHop = ""), "Hysteria2 · UDP 53 · SNI $n", "منفذ 53", false)
                }
                // 2.86 (موافقة علي): الخادم بيحوّل UDP 80 و8080 لـ Hysteria2 كمان (اتشاف في iptables 2026-12-16).
                // لو فحص QUIC قال المنفذ مابيردّش، التركيبة بتتأخر لآخر الجولة (lateUdp) — مش بتتشال
                listOf(80, 8080).filter { it != b.hyPort }.forEach { port ->
                    val n = b.hySni.ifBlank { HY_SNIS.first() }
                    udp += Cand(b, b.copy(hyPort = port, hyHop = ""), "Hysteria2 · UDP $port · SNI $n", "منفذ $port", false)
                }
            }
            b.protocol.isAwg -> {
                val cur = if (b.awgI1Mode == com.redteam.snitunnel.profile.AwgPresets.SNI) b.awgI1Sni else ""
                HunterTools.pickNames(app, netKey, "awg", listOf(cur) + AWG_NAMES.take(2), AWG_NAMES + HunterTools.EXTRA_NAMES).forEach { n ->
                    udp += Cand(b, b.copy(awgI1Mode = com.redteam.snitunnel.profile.AwgPresets.SNI, awgI1Sni = n),
                        "AmneziaWG · I1 $n", "اسم I1", false, nameKind = "awg", name = n)
                }
                udp += Cand(b, b, "AmneziaWG · ${b.awgI1Mode}", "إعداد الطريقة", false)
            }
            // DNSTT اتقفل على السيرفر ومنفذه راح لـ Hysteria2 (2026-12-14) — مستكشف المسارات مابيجرّبهوش
            // 2.75.2: TCP مباشر للخادم — مرحلة 3 على طول
            isDirectTcp(b) -> direct += directCands(b)
        }
        // الترتيب: اللي نجح هنا ← أول 8 من Cloudflare ← UDP (Hysteria2/AWG) ← باقي Cloudflare ← DNSTT وGoose
        // 2.75: أي تركيبة ليها سجل (بصمة معروفة) بتتخطّى — مستكشف المسارات بيدوّر على الجديد بس
        val fresh = { l: List<Cand> -> l.filter { key(it) !in tried && !skipped(it, known, winHosts) } }
        // 2.79: الترتيب بعيّنة من درجة كل عنوان ومنفذ (اللي قرّب ينجح الأول، والجديد بعشوائية)
        val cfF = byOdds(app, netKey, fresh(cf), rnd)
        // 2.70: الطرق اللي الأدوات قالت إنها هتقع بتتأخر (مابتتشالش)
        // 2.84: منفذ Hysteria2 مارِدّش على فحص QUIC ← يتأخر (مابيتشالش)
        val qk = quicOk(app, netKey)
        fun lateUdp(c: Cand) = (c.base.protocol.isHysteria && ("hy" in later || (c.profile.hyPort == 53 && "hy53" in later) ||
            // 2.99.53 (#109): المحقّق شايف المنفذ ده بيعدّي ← فحص QUIC مابيأخّرهوش
            (qk[c.profile.hyPort] == false && InvestigatorRules.rank(verdict, wayOf(c.profile)) != 0))) || (c.base.protocol.isAwg && "awg" in later)
        val udpF = if (includeUdp) byOdds(app, netKey, fresh(udp), rnd) else emptyList()
        val udpEarly = udpF.filterNot(::lateUdp); val udpLate = udpF.filter(::lateUdp)
        // فلتر أسماء (SNI) على الشبكة: تقنيات TLS على أول 3 عناوين Cloudflare على طول بدل ما نستنى المصافحة تتقطع
        val sniTricks = if (HunterTools.netResult(app, netKey)?.optString("sni") == "FAIL" || HunterTools.tlsBlocked(app, netKey) ||
            sniFilter(app, netKey) || CensorLocator.nameFilter(app, netKey) || InvestigatorRules.nameFilter(verdict))   // 2.99.36: مكان الحجب
            cfF.filter { it.base.vSecurity.equals("tls", true) }.take(3).flatMap(::trickVariants).filter { key(it) !in tried && !skipped(it, known, winHosts) }
        else emptyList()
        val directF = fresh(direct)
        val ordered = if ("cf" in later || cfOff)
            udpEarly + directF + cfF.take(8) + sniTricks + cfF.drop(8).take(PER_ROUND) + udpLate + fresh(last)
        else
            cfF.take(8) + sniTricks + udpEarly + directF + cfF.drop(8).take(PER_ROUND) + udpLate + fresh(last)
        // 2.72 (#2): التركيبات المرتاحة (فصلت مرتين، أو فشلت في التأكيد) بتتجرّب في الآخر خالص
        val now = System.currentTimeMillis()
        val (fresh2, resting) = ordered.distinctBy { key(it) }.partition { !ComboLife.stat(app, netKey, it.profile).resting(now) }
        if (resting.isNotEmpty()) AppLog.i("Hunter", "${resting.size} تركيبة موقوفة مؤقتاً — ستُجرَّب في النهاية")
        return fresh2 + resting
    }

    private fun isUdp(c: Cand) = c.base.protocol.isHysteria || c.base.protocol.isAwg || isH3(c.base)

    /** 2.72 (#5): فشل المرحلة 1 في الجولة بيتسجّل بس لو الشبكة كانت شغّالة (عنوان Cloudflare واحد على الأقل ردّ) */
    private fun commitNeg(app: Context, netKey: String, round: Int) {
        // 2.99.31: فشل الوصول للعقل — بنفس القاعدة: بيتسجّل بس لو حاجة واحدة على الأقل وصلت في الجولة (الشبكة شغّالة)
        val reach = generateSequence { pendingReach.poll() }.toList()
        if (reach.isNotEmpty() && brainAlive.get() > 0) reach.forEach { (n, a) -> brainObserve(app, n, a, 0, true) }
        val neg = generateSequence { pendingNeg.poll() }.toList()
        if (neg.isEmpty()) return
        if (roundAlive.get() == 0) {
            AppLog.w("Hunter", "الجولة $round: لم يردّ أي عنوان Cloudflare (${neg.size} محاولة) — غالباً الإنترنت نفسه متوقف، لذلك لم يُسجَّل الفشل على العناوين والمنافذ")
            return
        }
        neg.forEach { (h, p) -> portStat(app, netKey, p, false) }
        HunterMemory(app).update(netKey, neg.map { it.first to false })
    }

    /**
     * 2.72 (#1): المرحلة 4 — «النجاح الحقيقي». التركيبة لازم تفضل شغّالة [VERIFY_SEC] ثانية وتفتح مواقع مختلفة وتنزّل داتا.
     * اللي تفشل بترتاح ساعتين (ComboLife) وبتتسجّل بالسبب.
     */
    /** 2.80: نتيجة التأكيد — PARTIAL = شغّالة جزئياً أو لفترة قصيرة (بتتحفظ في قسم لوحدها، مش «تعمل الآن») */
    private enum class V { OK, PARTIAL, FAIL }

    private suspend fun verifyCand(app: Context, c: Cand, netKey: String, serverKey: String, netLabel: String): V {
        // 2.99.52: ممكن كذا تأكيد مع بعض (نوع مختلف لكل واحد) — الشاشة بتعرض أولهم
        fun mine() = _state.value.verify.let { it == null || it.label == c.label }
        update { if (mine()) it.copy(verify = Verify(c.label, 0, VERIFY_SEC, 0, 0, 0, "جارٍ فتح النفق…")) else it }
        AppLog.i("Hunter", "المرحلة 4 (التأكيد): ${c.label}")
        var last = 0L
        val r = ServerTester.verify(c.profile, VERIFY_SEC) { pr ->
            val d = pr.bytes - last; last = pr.bytes
            update { it.copy(bytes = it.bytes + maxOf(0, d) * 115 / 100,   // 15% = التشفير والعناوين فوق المحتوى
                verify = if (mine()) Verify(c.label, pr.sec, pr.of, pr.sitesOk, pr.sitesTried, pr.bytes, pr.line) else it.verify) }
        }
        if (r.bytes > last) update { it.copy(bytes = it.bytes + (r.bytes - last) * 115 / 100) }
        update { if (mine()) it.copy(verify = null) else it }
        push(Attempt(c.label, 4, r.ok, r.reason))
        if (r.ok) AppLog.i("Hunter", "✅ التأكيد نجح: ${c.label} — ${r.reason}" + (if (r.exitIpOk == true) " · الطلبات خارجة من الخادم" else ""))
        var v = if (r.ok) V.OK else V.FAIL
        if (!r.ok) {
            TriedMethods.markCheck(app, c.profile, netKey, netLabel, false)   // كانت «تعمل الآن» من أول رد حقيقي
            val dropped = r.reason.contains("انقطع") || r.reason.contains("وقف بعد")
            // 2.79: بيقع بعد كام ثانية؟ (بصمة: الشبكة بتقطع الاتصالات الطويلة)
            if (dropped) {
                dropSecs.addLast(r.sec)
                while (dropSecs.size > 10) dropSecs.pollFirst()
            }
            // 2.80: «النجاح القصير نجاح» و«النجاح الجزئي نجاح» — بشرط إن الطلبات خرجت من الخادم فعلاً
            val viaServer = r.exitIpOk != false
            val short = dropped && viaServer && r.sec >= 20 && r.sitesOk >= 1
            val partial = !dropped && viaServer && r.sitesOk >= 2 && r.distinctOk >= 2
            if (short || partial) {
                v = V.PARTIAL
                val credId = if (serverKey == ServerGroups.OTHER) c.base.credId else serverKey
                val note = if (short) "تنقطع بعد ~${r.sec} ثانية — يُجدَّد الاتصال تلقائياً قبلها"
                    else "تعمل جزئياً: فُتح ${r.sitesOk} من 5 مواقع"
                TriedMethods.recordPartial(app, c.profile.copy(credId = credId, backupAddresses = ""), netKey, netLabel,
                    if (short) "short" else "partial", note, HuntRings.nameOf(app, c.ring))
                // العمر المعتاد للتركيبة (الخدمة بتجدّد الاتصال قبله)
                if (short) ComboLife.session(app, netKey, c.profile, r.sec * 1000L, dropped = true)
                AppLog.i("Hunter", "◐ ${c.label}: $note — محفوظة في «تعمل جزئياً أو لفترة قصيرة»، والبحث مستمر عن نسخة كاملة")
                update { it.copy(partials = it.partials + 1,
                    status = "◐ ${ComboLife.routeLabel(c.profile)}: $note — والبحث مستمر") }
            } else {
                AppLog.w("Hunter", "✗ نجاح مزيّف: ${c.label} — ${r.reason}")
                ComboLife.rest(app, netKey, c.profile, "التأكيد فشل: ${r.reason}", ComboLife.FAKE_REST_MS)
            }
        }
        // 2.99.31: العقل — مرحلة الثبات (الجزئي مالوش حكم واضح فمابيتعلّمش منه) + تكلفة التأكيد الفعلية
        runCatching {
            val arm = armOf(c)
            if (v != V.PARTIAL) brain(app).learn(netKey, arm, HunterBrain.Stage.HOLD, v == V.OK)
            brain(app).cost(arm, HunterBrain.Stage.HOLD, r.bytes / 1024.0, r.sec.toDouble())
        }
        val reward = when (v) { V.OK -> 1.0; V.PARTIAL -> 0.75; V.FAIL -> 0.5 }
        if (c.host.isNotBlank()) {
            HuntOdds.record(app, netKey, HuntOdds.IP, HuntOdds.ipKey(c.host), reward)
            HuntOdds.record(app, netKey, HuntOdds.PORT, c.port.toString(), reward)
        }
        if (c.nameKind.isNotEmpty()) HuntOdds.record(app, netKey, HuntOdds.NAME, "${c.nameKind}:${c.name}", reward)
        return v
    }

    // ---------- 2.71: TLS ping وCloudflareSpeedTest ----------

    private suspend fun tlsStep(app: Context, netKey: String, bases: List<ServerProfile>, netLabel: String) {
        if (!ToolBox.has(app, "xray")) return
        val old = HunterTools.tlsResult(app, netKey)
        if (old != null && System.currentTimeMillis() - old.optLong("at") < PRE_TTL) {
            ToolBox.Log.set("Xray TLS ping", ToolBox.St.SKIP, HunterTools.tlsLine(old).removePrefix("TLS ping: ").ifBlank { "نتيجته محفوظة" }); return
        }
        val tlsBases = bases.filter { isCf(it) && it.vSecurity.equals("tls", true) }
        val snis = tlsBases.map { it.vSni.ifBlank { it.vHost } }.filter { it.isNotBlank() }.distinct()
        if (snis.isEmpty()) { ToolBox.Log.set("Xray TLS ping", ToolBox.St.SKIP, "لا يوجد طريقة TLS عبر Cloudflare"); return }
        val pre = preCheckResult(app, netKey)
        val open = ports(pre, "cf").filterValues { it }.keys
        val port = (tlsBases.map { it.vPort } + TLS_PORTS).firstOrNull { it in open } ?: 443
        val host = preHosts(app, netKey, bases).firstOrNull() ?: return
        update { it.copy(status = "Xray TLS ping يجرّب الاسم على $netLabel…", bytes = it.bytes + 8_000L * snis.size) }
        ToolBox.Log.track("Xray TLS ping", "جارٍ تجربة ${snis.size} اسماً على المنفذ $port", { o -> HunterTools.tlsLine(o).removePrefix("TLS ping: ") }) {
            HunterTools.tlsCheck(app, netKey, host, snis, port)
        }
    }

    // ---------- فحص المنافذ (أول خطوة) ----------

    /** عناوين Cloudflare للفحص: اللي نجح هنا ← دفتر العناوين ← عينة عشوائية */
    private fun preHosts(app: Context, netKey: String, bases: List<ServerProfile>): List<String> {
        val out = LinkedHashSet<String>()
        winners(app, netKey).map { it.optString("host").trim() }.forEach { if (it.isNotBlank()) out += it }
        runCatching { AddressBook.hosts(app, 3, netKey) }.getOrDefault(emptyList()).forEach { if (!AddressBook.isAuto(it)) out += it.trim() }
        bases.filter(::isCf).map { it.vServer.trim() }.forEach { if (it.isNotBlank() && !AddressBook.isAuto(it)) out += it }
        out += HuntPlanner.balanced(2)
        return out.filter { it.isNotBlank() }.take(2)
    }

    /**
     * منافذ Cloudflare الـ 13 على أول عنوان، واللي مارِدّش بيتجرّب على عنوان تاني (عشان عنوان واقع مايقفلش منفذ غلط)،
     * ومنافذ السيرفر المباشرة لو الـ IP معروف. النتيجة بتتحفظ لكل شبكة (الـ IP نفسه مابيتحفظش).
     */
    private suspend fun preCheck(app: Context, netKey: String, bases: List<ServerProfile>, serverIp: String) {
        val hosts = preHosts(app, netKey, bases)
        val cfPorts = (TLS_PORTS + PLAIN_PORTS).distinct()
        suspend fun probe(host: String, ports: List<Int>): Map<Int, Boolean> = coroutineScope {
            // 2.99.47: Nmap اتشال من التطبيق (3.7 ميجا) — الفحص الداخلي بس
            ports.chunked(8).flatMap { chunk ->
                update { it.copy(bytes = it.bytes + COST_TCP * chunk.size) }
                chunk.map { p -> async { p to (AddressPool.check(host, p, 1500) != null) } }.awaitAll()
            }.toMap()
        }
        val cf = HashMap<Int, Boolean>()
        hosts.firstOrNull()?.let { cf += probe(it, cfPorts) }
        val retry = cfPorts.filter { cf[it] != true }
        if (retry.isNotEmpty()) hosts.getOrNull(1)?.let { h -> probe(h, retry).forEach { (p, ok) -> if (ok) cf[p] = true } }
        // 2.99.52: كله مقفول؟ [CfDeep.alive] بيسأل عناوين من نطاقات مختلفة في ثواني (كان انتظار دقيقتين)
        var cfBlockedNow = false
        if (cf.values.none { it }) {
            update { it.copy(status = "منافذ Cloudflare لا تردّ — تأكيد بعناوين أخرى…") }
            val f = bases.firstNotNullOfOrNull { CfDeep.Ask.of(it) }?.let { CfDeep.alive(app, it, netKey, gentle(netKey), seeds = CF_VERIFY) }
            if (f != null) update { it.copy(bytes = it.bytes + f.bytes) }
            if (f?.state == CfDeep.State.OFFLINE) { AppLog.w("Hunter", "فحص المنافذ: الإنترنت متوقف — لم تُحفظ النتيجة"); return }
            cfBlockedNow = f == null || f.state == CfDeep.State.CLOSED
            f?.good?.forEach { cf[it.port] = true }
            AppLog.i("Hunter", "تأكيد Cloudflare: " + (f?.line() ?: "لا توجد طريقة عبر Cloudflare"))
            if (cfBlockedNow) { flip(app, netKey, false); cfOpenSignal = false }
        }
        val direct = if (AddressPool.v4(serverIp) != null) probe(serverIp, DIRECT_PORTS) else emptyMap()
        val o = JSONObject().put("at", System.currentTimeMillis()).put("cfBlocked", cfBlockedNow)
            .put("cf", JSONObject().apply { cf.forEach { (p, ok) -> put(p.toString(), ok) } })
            .put("direct", JSONObject().apply { direct.forEach { (p, ok) -> put(p.toString(), ok) } })
        // 2.72 (#5): كله مقفول (Cloudflare والسيرفر) = غالباً النت نفسه واقع — مابنحفظش عشان الجولة الجاية تعيد الفحص
        // 2.75.2: «النت واقع» بس لو كمان مفيش طريقة UDP شغّالة هنا وجوجل مابيردّش (فودافون ممكن تقفل Cloudflare والمباشر مع إن النت شغّال)
        val allDead = cf.values.none { it } && direct.values.none { it } &&
            TriedMethods.load(app).none { it.netKey == netKey && it.live() } &&
            AddressPool.check("8.8.8.8", 443, 3000) == null
        if (allDead) {
            val line = preCheckLine(o) + " — الجميع مغلق (غالباً الإنترنت متوقف)، لم تُحفظ النتيجة"
            update { it.copy(preCheck = line) }
            AppLog.w("Hunter", "فحص المنافذ: $line")
            return
        }
        sp(app).edit().putString("pre_$netKey", o.toString()).apply()
        val line = preCheckLine(o)
        update { it.copy(preCheck = line) }
        AppLog.i("Hunter", "فحص المنافذ: $line")
    }

    /** 2.75.2: عناوين Cloudflare معروفة للتأكيد (موقع Cloudflare نفسه ونطاقات CDN مختلفة) */
    private val CF_VERIFY = listOf("104.16.123.96", "172.67.0.1", "188.114.96.1", "162.159.0.1")

    /** 2.75.2: Cloudflare اتأكد إنه مقفول في آخر فحص منافذ (صالح 30 دقيقة) */
    private fun cfBlocked(app: Context, netKey: String): Boolean = preCheckResult(app, netKey)?.let {
        it.optBoolean("cfBlocked") && System.currentTimeMillis() - it.optLong("at") < PRE_TTL &&
            cfOkAt(app, netKey) < it.optLong("at")   // 2.89: اتصال عبر Cloudflare نجح بعد الحكم ← الحكم ملغي
    } == true

    private fun preCheckResult(app: Context, netKey: String): JSONObject? =
        sp(app).getString("pre_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun ports(o: JSONObject?, k: String): Map<Int, Boolean> = runCatching {
        val m = o?.optJSONObject(k) ?: return@runCatching emptyMap<Int, Boolean>()
        m.keys().asSequence().associate { it.toInt() to m.getBoolean(it) }
    }.getOrDefault(emptyMap())

    /** منافذ Cloudflare المقفولة — لو كله مقفول (غالباً النت نفسه واقع أو Cloudflare كله محجوب) مابنشيلش حاجة */
    internal fun closedCfPorts(o: JSONObject?): Set<Int> {
        val cf = ports(o, "cf")
        if (cf.isEmpty() || cf.values.none { it }) return emptySet()
        return cf.filterValues { !it }.keys
    }

    private fun preCheckLine(o: JSONObject): String {
        val cf = ports(o, "cf"); val d = ports(o, "direct")
        return buildString {
            append("منافذ Cloudflare: مفتوحة ${cf.filterValues { it }.keys.sorted().joinToString(" ").ifBlank { "-" }}")
            cf.filterValues { !it }.keys.sorted().takeIf { it.isNotEmpty() }?.let { append(" · مغلقة ${it.joinToString(" ")}") }
            if (d.isNotEmpty()) append(" | الخادم مباشرة: " + d.toSortedMap().entries.joinToString(" ") { "${it.key}${if (it.value) "✓" else "✗"}" })
            if (o.optBoolean("cfBlocked")) append(" — Cloudflare مغلق (تأكّد بعناوين أخرى)")
        }
    }

    // ---------- 2.70: أدوات مستكشف المسارات ----------

    private val LATER_LABEL = mapOf("hy" to "Hysteria2", "hy53" to "UDP 53", "awg" to "AmneziaWG", "goose" to "GooseRelay", "cf" to "Cloudflare")

    private fun toolsLine(app: Context, netKey: String, serverKey: String, later: Map<String, String>): String = listOf(
        HunterTools.netLine(HunterTools.netResult(app, netKey)),
        HunterTools.dnsLine(HunterTools.dnsResult(app, netKey)),
        HunterTools.tlsLine(HunterTools.tlsResult(app, netKey)),
        HunterTools.cfstLine(HunterTools.cfstResult(app, netKey)),
        quicLine(quicResult(app, netKey)),
        HunterTools.healthLine(HunterTools.health(app, serverKey)),
        HunterTools.witnessLine(HunterTools.witness(app, netKey)),
        if (later.isEmpty()) "" else "تأخّر: " + later.entries.joinToString("، ") { "${LATER_LABEL[it.key] ?: it.key} (${it.value})" }
    ).filter { it.isNotBlank() }.joinToString("\n")

    /**
     * بعد النجاح: يستنى الـ VPN يوصل (40 ثانية بالكتير)، و2.71: يستنى الاتصال يفضل واصل دقيقتين متواصلين
     * (لو وقع في النص الأدوات مابتشتغلش عشان ماتزحمش الاتصال وهو بيقوم)، وبعدين عناوين احتياطي + صحة السيرفر +
     * السيرفر شاهد + iperf3. بيشتغل لوحده (مش جوه job مستكشف المسارات) عشان مستكشف المسارات خلص فعلاً.
     */
    private fun afterWin(app: Context, group: com.redteam.snitunnel.profile.ServerGroup, c: Cand, netKey: String, serverIp: String,
                         stableSec: Int = STABLE_SEC) {
        scope.launch {
            fun connected() = com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTED
            val ok = kotlinx.coroutines.withTimeoutOrNull(40_000) { while (!connected()) delay(1000); true } == true
            if (!ok) { AppLog.i("Hunter", "لم يتصل VPN خلال 40 ثانية — أُجِّلت أدوات ما بعد النجاح"); return@launch }
            if (!isRunning()) update { it.copy(status = "جارٍ التأكد من ثبات الاتصال (${stableSec} ثانية) قبل أدوات الخادم…") }
            for (i in 0 until stableSec) {
                delay(1000)
                if (!connected() || isRunning()) {
                    AppLog.i("Hunter", "لم يثبت الاتصال ${stableSec} ثانية (انقطع بعد ${i}s) — أُلغيت أدوات ما بعد النجاح")
                    if (!isRunning()) update { it.copy(status = "⚠ انقطع الاتصال بعد ${i} ثانية من النجاح — لم تعمل أدوات الخادم") }
                    return@launch
                }
            }
            val host = c.host.takeIf { it.isNotBlank() && (c.cf || c.trick) }
            val r = runCatching {
                HunterTools.afterWin(app, group, netKey, host, serverIp,
                    onBytes = { b -> if (!isRunning()) update { it.copy(bytes = it.bytes + b) } },
                    onLine = { l -> if (!isRunning()) update { it.copy(status = l) } })
            }.onFailure { AppLog.w("Hunter", "أدوات ما بعد النجاح انقطعت", it) }.getOrNull() ?: return@launch
            r.mbps?.let { saveMbps(app, netKey, key(c), it) }
            if (!isRunning()) update { s -> s.copy(
                status = "✅ ${s.winner ?: "يعمل"}" + (if (r.backups > 0) " · ${r.backups} عنوان احتياطي في الدفتر" else "") +
                    (r.mbps?.let { " · السرعة %.1f ميجابت/ث".format(it) } ?: ""),
                tools = toolsLine(app, netKey, group.key, HunterTools.later(app, netKey, group.key))) }
        }
    }

    /** 2.75 (3): طريقة جديدة عدّت التأكيد — بتتحفظ + إشعار، ويواصل مستكشف المسارات البحث */
    private fun newFound(app: Context, serverKey: String, c: Cand, netKey: String, netLabel: String) {
        val credId = if (serverKey == ServerGroups.OTHER) c.base.credId else serverKey
        val p = c.profile.copy(credId = credId, backupAddresses = "")
        val ringName = HuntRings.nameOf(app, c.ring)
        TriedMethods.recordNew(app, p, netKey, netLabel, ringName)
        // ذاكرة النجاح للشبكة (الخدمة بتستخدمها في النقل) — من غير ما تبقى أولوية في البحث
        synchronized(this) {
            val old = winners(app, netKey)
            val e = JSONObject().put("key", key(c)).put("base", c.base.id).put("host", c.host).put("port", c.port)
                .put("at", System.currentTimeMillis()).put("label", c.label).put("profile", p.toJson()).put("spare", false)
            val arr = JSONArray(); (listOf(e) + old.filterNot { it.optString("key") == key(c) }).take(8).forEach { arr.put(it) }
            sp(app).edit().putString("win_$netKey", arr.toString()).apply()
        }
        AppLog.i("Hunter", "✨ طريقة جديدة على $netLabel: ${c.label} (${c.why}) — يواصل مستكشف المسارات البحث")
        val rl = ComboLife.routeLabel(c.profile)
        update { it.copy(found = it.found + rl, winner = rl, status = "✨ وُجدت طريقة جديدة: $rl — البحث مستمر عن طرق مختلفة") }
        runCatching {
            val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return@runCatching
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                nm.createNotificationChannel(android.app.NotificationChannel("hunter", "Hunter", android.app.NotificationManager.IMPORTANCE_LOW))
            val tap = com.redteam.snitunnel.vpn.HuntService.tap(app, 8)
            val n = _state.value.found.size
            val text = "$rl على $netLabel" + (if (ringName.isNotBlank()) " (من مجموعة: $ringName)" else "") +
                ". محفوظة في «طرقي». مستكشف المسارات مستمر في البحث عن طرق مختلفة."
            val b = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.app.Notification.Builder(app, "hunter")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(app)
            nm.notify(4712, b.setContentTitle("مستكشف المسارات وجد طريقة جديدة ($n)").setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentIntent(tap).setAutoCancel(true).build())
        }
    }

    private const val QUICK_MAX = 10
    /** 2.89: «كفاية كده» */
    private const val ENOUGH_FAMILIES = 3
    private val FAMILY_NAMES = mapOf("cf" to "Cloudflare", "direct" to "المباشر", "udp" to "UDP", "goose" to "GooseRelay")

    /** 2.73: إشعار الاستهلاك (بدل ما مستكشف المسارات يقف عند الحد) */
    private fun notifyUsage(app: Context, mb: Long, netLabel: String) {
        runCatching {
            val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                nm.createNotificationChannel(android.app.NotificationChannel("hunter", "Hunter", android.app.NotificationManager.IMPORTANCE_LOW))
            val tap = com.redteam.snitunnel.vpn.HuntService.tap(app, 7)
            val text = "استهلك مستكشف المسارات $mb ميغابايت على $netLabel وما زال يبحث — اضغط الزر في التطبيق إن أردت إيقافه."
            val b = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.app.Notification.Builder(app, "hunter")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(app)
            nm.notify(4711, b.setContentTitle("مستكشف المسارات: $mb ميغابايت").setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_download).setContentIntent(tap).setAutoCancel(true).build())
        }
    }

    /** 2.71: الاتصال لازم يفضل واصل المدة دي قبل أدوات السيرفر */
    private const val STABLE_SEC = 120

    @Synchronized
    private fun saveMbps(app: Context, netKey: String, k: String, mbps: Double) {
        val arr = JSONArray()
        winners(app, netKey).forEach { o -> if (o.optString("key") == k) o.put("mbps", mbps); arr.put(o) }
        sp(app).edit().putString("win_$netKey", arr.toString()).apply()
    }

    // ---------- الذاكرة ----------

    private fun sp(app: Context) = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** «دقيقة / دقيقتين / 5 دقائق / 15 دقيقة» */
    private fun minutes(n: Long): String = when {
        n == 1L -> "دقيقة"
        n == 2L -> "دقيقتين"
        n in 3..10 -> "$n دقائق"
        else -> "$n دقيقة"
    }

    // ---------- 2.89: حكم «Cloudflare مغلق» + الفحص الهادي على الداتا ----------

    /** داتا الموبايل: توازي أقل وفاصل بين الدفعات (فودافون ممكن تقفل لحظياً لما تشوف فحص كتير مرة واحدة) */
    private fun gentle(netKey: String) = netKey.startsWith("cell")

    /** الطريقة دي عبر Cloudflare؟ (للخدمة) */
    fun isCfRoute(p: ServerProfile) = isCf(p) && !p.vServer.trim().let { AddressPool.v4(it) != null && !AddressPool.isCloudflare(it) }

    @Volatile private var cfOpenSignal = false

    @Volatile private var connSeenAt = 0L

    /**
     * 2.95 (تصميم علي «زر الاتصال ومستكشف المسارات شغّال»): الـ VPN بيتصل دلوقتي ← مستكشف المسارات يستنى قبل الدفعة الجاية عشان مايزاحمش
     * الاتصال على النت (خصوصاً الداتا). 60 ثانية بالكتير من أول ما شاف «جارٍ الاتصال» — لو الخدمة فضلت تعيد المحاولة
     * أكتر من كده (اتصال بيفشل) مستكشف المسارات بيكمّل عادي.
     */
    private suspend fun yieldToConnect() {
        fun connecting() = com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTING
        if (!connecting()) { connSeenAt = 0L; return }
        val t0 = System.currentTimeMillis()
        if (connSeenAt == 0L) connSeenAt = t0
        if (t0 - connSeenAt >= 60_000) return
        val prev = _state.value.status
        update { it.copy(status = "متوقف مؤقتاً حتى ينتهي الاتصال") }
        AppLog.i("Hunter", "الـ VPN يتصل — مستكشف المسارات متوقف مؤقتاً")
        while (connecting() && System.currentTimeMillis() - connSeenAt < 60_000) delay(500)
        if (!connecting()) connSeenAt = 0L
        update { it.copy(status = prev) }
        AppLog.i("Hunter", "مستكشف المسارات يكمل بعد ${(System.currentTimeMillis() - t0) / 1000} ثانية")
    }

    /**
     * 2.89: اتصال عبر Cloudflare نجح على الشبكة دي (الـ VPN أو تجربة من مستكشف المسارات) ← حكم «Cloudflare مغلق» بيتشال فوراً،
     * ومستكشف المسارات لو مستني بيصحى.
     */
    fun cfWorks(ctx: Context, netKey: String? = null) {
        val k = netKey ?: NetworkMemory.current(ctx).first
        val was = cfBlocked(ctx, k)
        sp(ctx).edit().putLong("cfok_$k", System.currentTimeMillis()).apply()
        if (was) {
            flip(ctx, k, true)
            AppLog.i("Hunter", "نجح اتصال عبر Cloudflare على ${AddressBook.netLabel(k)} — أُلغي حكم «Cloudflare مغلق»")
            cfOpenSignal = true
        }
    }

    private fun cfOkAt(app: Context, netKey: String) = sp(app).getLong("cfok_$netKey", 0L)

    /** 2.93: آخر مرة اتصال عبر Cloudflare نجح على الشبكة دي (للتقرير) — 0 = مفيش */
    fun cfLastOk(ctx: Context, netKey: String): Long = cfOkAt(ctx, netKey)

    /** تسجيل قفلة/فتحة Cloudflare بالوقت (آخر 20) — عشان نعرف النمط (لحظي؟ بعد فحص كتير؟ ساعات معيّنة؟) */
    private fun flip(app: Context, netKey: String, open: Boolean) {
        val arr = runCatching { JSONArray(sp(app).getString("cfflips_$netKey", "[]")) }.getOrDefault(JSONArray())
        val list = (0 until arr.length()).map { arr.getJSONObject(it) } + JSONObject().put("at", System.currentTimeMillis()).put("open", open)
        sp(app).edit().putString("cfflips_$netKey", JSONArray(list.takeLast(20)).toString()).apply()
        AppLog.i("Hunter", "⇅ Cloudflare على ${AddressBook.netLabel(netKey)}: ${if (open) "مفتوح" else "مغلق"}")
    }

    /** سطر للتقرير: «18:29 ✗ · 18:30 ✓» (آخر 24 ساعة) */
    fun cfFlips(ctx: Context, netKey: String): String {
        val arr = runCatching { JSONArray(sp(ctx).getString("cfflips_$netKey", "[]")) }.getOrNull() ?: return ""
        val day = System.currentTimeMillis() - 24 * 3600_000L
        val f = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
        return (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optLong("at") > day }
            .joinToString(" · ") { f.format(java.util.Date(it.optLong("at"))) + if (it.optBoolean("open")) " ✓" else " ✗" }
    }

    private fun winners(app: Context, netKey: String): List<JSONObject> = runCatching {
        val a = JSONArray(sp(app).getString("win_$netKey", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    /** نقاط المنفذ على الشبكة: +1 لكل نجاح، −1 لكل فشل (بين −5 و+5) */
    private fun portRank(app: Context, netKey: String): Map<Int, Int> = runCatching {
        val o = JSONObject(sp(app).getString("ports_$netKey", "{}") ?: "{}")
        o.keys().asSequence().associate { it.toInt() to o.getInt(it) }
    }.getOrDefault(emptyMap())

    @Synchronized
    private fun portStat(app: Context, netKey: String, port: Int, ok: Boolean) {
        val m = portRank(app, netKey).toMutableMap()
        m[port] = ((m[port] ?: 0) + if (ok) 1 else -1).coerceIn(-5, 5)
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k.toString(), v) }
        sp(app).edit().putString("ports_$netKey", o.toString()).apply()
    }
}
