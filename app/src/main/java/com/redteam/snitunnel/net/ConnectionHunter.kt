package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

/**
 * الصيّاد: «دوّر لحد ما يشتغل» لسيرفر واحد.
 *
 * بيجرّب تركيبات (طريقة × عنوان × منفذ) بترتيب ذكي، وكل تركيبة بتعدّي على 3 مراحل من الأرخص للأغلى:
 *   1) فتح المنفذ (TCP)   2) المصافحة (TLS/WebSocket/XHTTP)   3) اتصال كامل + صفحة HTTPS حقيقية من جوه النفق
 * بيقف بس لما المرحلة 3 تنجح، أو لما المستخدم يوقفه، أو لما يوصل لحد الاستهلاك ويسأل.
 * التركيبة الناجحة بتتحفظ لكل شبكة لوحدها، وبتتحط في طريقة «Hunter · الشبكة» وتبقى النشطة.
 *
 * 2.53: طرق Xray اللي بتعدّي عبر Cloudflare (VLESS / Trojan / VMess — WebSocket وXHTTP وغيرهم).
 * 2.54: + Hysteria2 (أسماء SNI) وAmneziaWG (أسماء I1) وDNSTT وGooseRelay (آخر حل) — دول بيروحوا للمرحلة 3 على طول.
 * 2.57: DNSTT اتشال من الصيّاد (اتقفل على السيرفر)، وHysteria2 بيتجرّب كمان على UDP 53.
 * 2.56: حيل TLS — لو المنفذ مفتوح والمصافحة اتقطعت (غالباً فلتر على الـ SNI)، بيعيد نفس التركيبة بـ
 *       Fragment، وFragment + حروف SNI مختلطة، وبصمة TLS عشوائية (مرحلة 3 على طول لأن الفحص العادي مابيطبّقش الحيل).
 * 2.69: فحص المنافذ أول خطوة — قبل الجولة الأولى على كل شبكة (وكل 30 دقيقة) بيفحص منافذ Cloudflare الـ 13
 *       على عنوان Cloudflare واحد (والتاني للي مارِدّش بس)، ومنافذ السيرفر المباشرة (22 و443 و9443).
 *       منافذ Cloudflare المقفولة بتتشال من الجولة، والنتيجة بتتحفظ لكل شبكة. UDP مالوش فحص (Hysteria2 وAWG زي ما هم).
 * 2.70: أدوات الصيّاد (HunterTools): طبيب الشبكة + Nmap قبل الجولة، صحة السيرفر، أسماء أوسع بذاكرة لكل شبكة،
 *       وبعد النجاح: عناوين احتياطي والسيرفر شاهد. الطرق اللي هتقع بتتأخر في الترتيب (مابتتشالش).
 * 2.72: (1) **النجاح الحقيقي** — المرحلة 4: أي تركيبة بتعدّي المرحلة 3 بتتأكد 90 ثانية (5 مواقع مختلفة + تنزيل 200 كيلو كل مرة)
 *       قبل ما تتحسب. اللي تفشل في التأكيد بترتاح ساعتين. (2) **العمر**: التركيبات المحفوظة بتتجرّب بالأطول عمراً، والمرتاحة آخر حاجة.
 *       (3) التركيبات التانية اللي عدّت المرحلة 3 في نفس الدفعة بتتحفظ «احتياطي» للخدمة. (4) **UDP كل 3 جولات** لو مقفول.
 *       (5) **الفحص الميت مايتحفظش**: لو ولا عنوان Cloudflare ردّ في الجولة، الفشل مابيتسجّلش على العناوين والمنافذ (غالباً النت واقع).
 * 2.73: **مابيقفش أبداً لحد ما يلاقي** (قرار علي): الجولة اللي بعدها بتبدأ بعد 3 ثواني بس، وحد الـ 50 ميجا بقى إشعار
 *       كل 50 ميجا بدل ما يقف ويسأل. الطريقة الوحيدة للوقوف: المستخدم يدوس. ولو فحص المنافذ طلع كله مقفول، بيجرّب
 *       عنوانين كمان من اللي نجحوا من قبل قبل ما يحكم.
 * 2.75: **فحص سريع للقديم + بحث عن الجديد بس** (قرار علي «ب»):
 *       (1) أول ما يبدأ على شبكة: كل طريقة اشتغلت من قبل (الطرق المجرَّبة + نجاحات الصيّاد) بتتجرّب مرة سريعة
 *           (المرحلة 3 بس). الشغّالة بتتعلّم «شغّالة الآن»، والواقفة «توقفت على هذه الشبكة». ده **مش نجاح** للصيّاد.
 *       (2) بعدها بيدوّر على تركيبات **مالهاش سجل** بس (أي بصمة معروفة بيتخطّاها)، والطرق الأساس من مفاتيح «خادمي».
 *       (3) كل جديد بيعدّي التأكيد (90 ثانية) بيتحفظ «جديدة ✨» في الطرق المجرَّبة + إشعار، و**يواصل الصيّاد البحث** من غير
 *           ما يتصل ولا يقف. الوقوف من المستخدم بس.
 * 2.77: **دواير البحث** (طلب علي — [HuntRings]): كل جولة = دايرة، من الأضيق للأوسع (فودافون ← خدماتها ← الاتصالات المصرية ←
 *       مواقع مصرية ← حكومية ← عربية ← اتصالات عربية ← عالمية ← البحث الواسع القديم). في كل دايرة: Cloudflare = كل مواقعها
 *       اللي على Cloudflare كعناوين (فحص المنفذ رخيص)، وUDP = عيّنة 3 أسماء تمويه. لو حاجة عدّت ← جولة تعمّق في نفس الدايرة
 *       (أسماء فرعية من الشهادة + جيران الـ IP)، وبعدين الدايرة اللي بعدها. «معروف» بقى = شغّال **على الشبكة دي** بس
 *       (طريق وقف هنا أو اشتغل على شبكة تانية بيتدوّر له). حد يومي 50 ميجا لكل شبكة. بعد ما كل الدواير تخلص: بحث واسع
 *       بفترات بتطول (5 ← 15 ← 30 دقيقة)، وأي تغيير في الشبكة بيرجّعه للسرعة العادية.
 * 2.79: **نمسك في أي حاجة ممكن تنجح** (فكرة علي): (1) **بصمة الفشل** — كل فشل بيتصنّف (لا ردّ / رفض / قطع عند الاسم /
 *       وصل ولم يكمل…) والصيّاد بيرد على السبب: فلتر بالاسم ← حيل TLS بدري، وصل ولم يكمل ← نقل أو منفذ تاني على نفس
 *       العنوان. (2) **أنصاف النجاح بذرة** — التركيبة اللي قرّبت (عدّت المصافحة ووقعت بعدها، أو فشلت في التأكيد) بتتولّد
 *       منها نسخ بتغيير حاجة واحدة (منفذ / طريقة / حيلة) أول الجولة الجاية. (3) **مفيش ميت للأبد** — [HuntOdds]: درجة
 *       احتمال لكل عنوان ومنفذ واسم وحيلة على كل شبكة، بنجاح جزئي ونسيان وخريطة بالساعة، والترتيب بعيّنة عشوائية منها.
 * 2.80: النجاح القصير والجزئي بيتحفظوا (قسم لوحده) والخدمة بتجدّد الاتصال قبل الانقطاع المتوقع.
 * 2.81: **التلقيح المتبادل** — اللي نجح (أو شغّال الآن على الشبكة) في طريقة بيتجرّب في الطرق التانية: عنوان Cloudflare
 *       مع باقي البروتوكولات، واسم تمويه Hysteria2 ↔ AmneziaWG. و«الدائرة صفر» ([PhoneRing]) قبل كل الدواير، والدرجات
 *       بتبدأ من نتايج الشبكات التانية ([HuntOdds]).
 * 2.82: **الخادم شاهد قبل البحث** (فكرة 2) — مرة كل 6 ساعات لكل شبكة: هل الطلب بيوصل للخادم والرد بيتحجب، ولا مابيوصلش؟
 *       و**منافذ مباشرة بديلة لـ Reality** (2053 2083 2087 2096 من setup-cf-ports.sh، و5228 5223 993 995 465 587 8883 من
 *       server/direct-ports.sh لو اتشغّل) — بفحص منفذ رخيص الأول، فالمنفذ المقفول مابيكلّفش.
 * 2.83 (طلبات علي): (1) **الصيّاد والاتصال مع بعض** — الصيّاد مابيقفلش الـ VPN (التطبيق مستثنى منه، فتجاربه بتطلع على الشبكة
 *       الحقيقية، وكل تجربة ليها منفذ وملفات لوحدها). (2) **عدّاد للانتظار + «ابحث الآن»** ([searchNow]) وانتظار أقصر
 *       (2 ← 5 ← 15 دقيقة)، وبيصحى لوحده لو الشبكة اتغيّرت أو Cloudflare رجع يفتح. (3) **GooseRelay بدري** (مع أول دايرة)،
 *       و**سبب التخطّي ظاهر**. (4) **عنوان ناجح = تركيبة واحدة** — أول تركيبة تنجح على عنوان Cloudflare بتقفله في البحث على
 *       الشبكة دي، والنسخ الاحتياطي من عناوين تانية بس (ومفيش نسخ احتياطي بأسماء تمويه لـ UDP).
 * 2.84 (Rust — خطة علي): **فحص TLS** — قبل الجولة، محرك الفحص بيعمل مصافحة TLS خام باسمنا على كل عناوين Cloudflare في
 *       الجولة مرة واحدة (48 مع بعض)، واللي مابيوصلش بيتشال قبل ما ياخد دوره (وبصمته بتتسجّل، واللي اتقطع عند الاسم بيروح
 *       للحيل). **فحص QUIC** — منافذ Hysteria2 (الأساسي و53 و80 و8080 وعيّنة من نطاق التنقّل) بتتفحص بحزمة QUIC صغيرة
 *       قبل المحرّك الكامل: اللي بيرد يتقدّم، واللي مابيردّش يتأخر (مابيتشالش).
 * 2.86: Hysteria2 بيتجرّب كمان على UDP 80 و8080 (الخادم بيحوّلهم لـ 443).
 * 2.89 (من تقرير فودافون 2026-12-16 — الصيّاد قال «Cloudflare مغلق» والـ VPN اتصل عبر Cloudflare بعدها بدقيقة):
 *       (1) حكم «Cloudflare مغلق» بيتشال فوراً لو أي اتصال عبر Cloudflare نجح ([cfWorks] — من الـ VPN أو من تجربة)، ومابيتحكمش
 *       بيه غير بعد تأكيد تاني بعد دقيقتين (وبفحص TLS باسمنا لو محرك الفحص موجود). (2) الفحص السريع: لو كل الطرق فشلت مع بعض
 *       = عطل شبكة لحظي — مابيتسجّلش «توقفت» لحد، وإعادة بعد دقيقة. (3) «فحص هادي» على داتا الموبايل (توازي أقل، وفاصل بين
 *       الدفعات، ومن غير عناوين إضافية في فحص المنافذ). وكل قفلة/فتحة لـ Cloudflare بتتسجّل بالوقت ([cfFlips]).
 *       (4) «عنوان ناجح = تركيبة واحدة» للمباشر كمان: Reality أو Hysteria2 شغّال على عنوان الخادم ← باقي منافذه مابتتجرّبش
 *       لحد ما يقف. (5) «كفاية كده»: 3 أنواع طرق شغّالة على الشبكة (Cloudflare والمباشر وUDP…) ← الصيّاد يستنى 30 دقيقة
 *       ويتأكد منها بس.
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
        /** 2.70: سطر أدوات الصيّاد (الشبكة والسيرفر واللي اتأخر) */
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
        /** 2.99.31: سطر «عقل الصيّاد» للعرض (اتعلّم من كام تجربة، أوضح إشارة، تغيّر الحجب، وقف الجولة بدري) */
        val brain: String = "",
        /** 2.99.50: سطر «المحقّق» (نوع الحجب على الشبكة دي)، وتفاصيله لزرار ⓘ */
        val detective: String = "",
        val detectiveMore: String = ""
    )

    /** 2.72: تقدّم التأكيد للعرض */
    data class Verify(val label: String, val sec: Int, val of: Int, val sitesOk: Int, val sitesTried: Int, val bytes: Long, val line: String)

    const val HUNTER_PREFIX = "⚡ Hunter"
    const val BUDGET_BYTES = 50L * 1024 * 1024

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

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
    private const val PARALLEL = 4
    /** 2.73: استراحة قصيرة بين الجولات (بس عشان نتيجة الجولة تتقري) — مفيش انتظار طويل */
    private const val ROUND_GAP_MS = 3_000L
    // تقدير تقريبي للاستهلاك (بايت) لكل مرحلة
    private const val COST_TCP = 400L
    private const val COST_PROBE = 6_000L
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

    /** حيل TLS لتركيبة اتقطعت عند المصافحة */
    private fun trickVariants(c: Cand): List<Cand> = listOf(
        Cand(c.base, c.profile.copy(vFragment = true), "${c.label} · Fragment", "حيلة TLS", false, c.host, c.port, trick = true),
        Cand(c.base, c.profile.copy(vFragment = true, vSniMixed = true), "${c.label} · Fragment + SNI مختلط", "حيلة TLS", false, c.host, c.port, trick = true),
        Cand(c.base, c.profile.copy(vFp = "randomized"), "${c.label} · بصمة عشوائية", "حيلة TLS", false, c.host, c.port, trick = true)
    ) + (
        // 2.99.36 (أدوات الصيّاد): أشكال تقسيم أكتر — العقل بيعرف لوحده أنهي بيعدّي على كل شبكة
        TlsTricks.FRAG_MODES.keys.map { m ->
            Cand(c.base, c.profile.copy(vFragment = true, vFragMode = m), "${c.label} · Fragment ($m)", "حيلة TLS", false, c.host, c.port, trick = true)
        } +
        // ECH: Cloudflare بس (الاسم الحقيقي بيتشفّر جوه اسم Cloudflare العام)
        listOfNotNull(Cand(c.base, c.profile.copy(vEch = true), "${c.label} · ECH", "حيلة TLS", false, c.host, c.port, trick = true)
            .takeIf { c.cf && c.profile.vSecurity.equals("tls", true) && !isH3(c.profile) })
    )

    /**
     * 2.99.8: XHTTP على HTTP/3 عبر Cloudflare — QUIC بشكل Chrome على UDP (زي Hysteria2) بس لعنوان Cloudflare. Cloudflare بيسمع
     * QUIC على 443 بس، وحيل TLS (Fragment / SNI مختلط) بتاعة TCP مالهاش معنى هنا، ولو UDP مقفول على الشبكة بتستنى زي Hysteria2
     */
    private fun isH3(p: ServerProfile) = p.vNetwork == "xhttp" && p.vAlpn.trim() == "h3"

    private fun isCf(p: ServerProfile) =
        (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN || p.protocol == ProtocolType.VMESS) &&
            !p.vSecurity.equals("reality", true)

    /** أسماء I1 لـ AmneziaWG بالترتيب — yt3.ggpht.com أثبت نجاحه على داتا فودافون (problems.md #3) */
    // 2.99.22 (قرار علي 2026-12-20): أسماء يوتيوب بس — www.gstatic.com وwww.google.com اتشالوا
    private val AWG_NAMES = listOf("yt3.ggpht.com", "i.ytimg.com", "www.youtube.com", "s.ytimg.com")
    private val HY_SNIS = listOf("www.youtube.com", "yt3.ggpht.com", "s.ytimg.com", "i.ytimg.com")

    /** الطرق اللي الصيّاد يقدر يدوّر لها في الإصدار ده */
    fun eligible(p: ServerProfile): Boolean = !p.name.startsWith(HUNTER_PREFIX) &&
        (isCf(p) || p.protocol.isHysteria || p.protocol.isAwg || p.protocol.isGoose || isDirectTcp(p))

    /** 2.75.2: طرق TCP مباشرة للخادم (Reality وSSH-TLS) — كانت موجودة على الخادم والصيّاد مش شايفها */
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
        val w = lastWin ?: return "لا يوجد نجاح حديث للصيّاد"
        if (isRunning()) return "انتظر حتى يتوقف الصيّاد"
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

    /** السيرفر اللي الطريقة دي تبعه (لو الصيّاد يقدر يشتغل عليه) */
    fun serverKeyFor(ctx: Context, profileId: String): String? {
        val app = ctx.applicationContext
        return ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { g -> g.profiles.any { it.id == profileId } && g.profiles.any(::eligible) }?.key
    }

    /** أول سيرفر يقدر الصيّاد يشتغل عليه */
    fun firstHuntable(ctx: Context): String? {
        val app = ctx.applicationContext
        return ServerGroups.group(ProfileStore.get(app).profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { g -> g.profiles.any(::eligible) }?.key
    }

    fun stop() {
        job?.cancel(); job = null
        _state.value = _state.value.copy(running = false, status = "توقّف")
    }

    /** [budgetBytes]: كل قد إيه يطلع إشعار الاستهلاك (2.73: الصيّاد مابيقفش عنده) */
    fun start(ctx: Context, serverKey: String, budgetBytes: Long = BUDGET_BYTES) {
        if (isRunning()) return
        val app = ctx.applicationContext
        ServerTester.appContext = app
        ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val carried = if (_state.value.serverKey == serverKey && _state.value.budgetHit) _state.value.bytes else 0L
        _state.value = State(running = true, serverKey = serverKey, bytes = carried, status = "جارٍ التجهيز…")
        job = scope.launch {
            try { hunt(app, serverKey, carried + budgetBytes) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                AppLog.e("Hunter", "الصيّاد انقطع", e)
                _state.value = _state.value.copy(running = false, error = e.message ?: e.toString())
            }
            finally { saveBrain(app) }
        }
    }

    private fun update(f: (State) -> State) { synchronized(this) { _state.value = f(_state.value) } }

    private fun push(a: Attempt) = update { s -> s.copy(recent = (listOf(a) + s.recent).take(6)) }

    private suspend fun hunt(app: Context, serverKey: String, budget: Long) {
        // 2.83: مابنقفلش الـ VPN — التطبيق مستثنى منه، فتجارب الصيّاد بتطلع على الشبكة الحقيقية حتى والمستخدم متصل
        val store = ProfileStore.get(app)
        val group = ServerGroups.group(store.profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { it.key == serverKey }
        // 2.75: لو الخادم مربوط («خادمي»)، الطرق الأساس = مفاتيح الخادم بس (مش الطرق المحفوظة ولا اللي نجح من قبل)
        val keyBases = if (MyServer.credId(app) == serverKey) MyServer.methods(app).filter(::eligible) else emptyList()
        val bases = keyBases.ifEmpty { group?.profiles.orEmpty().filter(::eligible) }
        if (keyBases.isNotEmpty()) AppLog.i("Hunter", "الطرق الأساس من مفاتيح «خادمي»: ${keyBases.size}")
        if (bases.isEmpty() || group == null) {
            update { it.copy(running = false, error = "لا توجد طريقة يستطيع الصيّاد تجربتها لهذا الخادم. اربط خادمك من «الطرق المجرَّبة» ثم اجلب الطرق.") }
            return
        }
        AppLog.i("Hunter", "بدأ الصيّاد لـ ${group.name}: ${bases.size} طريقة أساس")
        // 2.99.39 (قرار علي: «مش عاوز الصيّاد يشتغل غير لما أنا أشغّله»): بيقف لوحده — لقى طرق، أو اتصلت، أو خلصت الدواير
        val startedConnected = vpnConnected()
        fun connectedSinceStart() = !startedConnected && vpnConnected()
        fun finish(msg: String) {
            AppLog.i("Hunter", "توقّف الصيّاد: $msg")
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
        while (currentCoroutineContext().isActive) {
            if (connectedSinceStart()) { finish("تم الاتصال — توقّف الصيّاد"); return }
            if (!online(app)) {
                update { it.copy(status = "لا يوجد اتصال بالإنترنت — في الانتظار") }
                delay(10_000); continue
            }
            val (netKey, netLabel) = NetworkMemory.current(app)
            if (netKey != lastNet) {
                triedThisNet.clear(); lastNet = netKey; round = 0; udpDead = false
                deepRing = null; deepNames = emptyList(); deepCf = emptyList(); idle = 0
                nearMiss.clear(); pollen.clear(); whyCount.clear(); dropSecs.clear(); witnessNote = ""; verdict = null
                twin = null; lastVerdict = null; twinTries.clear()
                update { it.copy(traits = "", nearMiss = 0, detective = "", detectiveMore = "") }
            }
            // 2.77: الحد اليومي لكل شبكة (قرار علي: 50 ميجا) — بعده الصيّاد بيستنى لحد بكرة أو لما الشبكة تتغيّر
            if (HuntRings.overBudget(app, netKey)) {
                val mb = HuntRings.DAY_BUDGET / (1024 * 1024)
                update { it.copy(net = netLabel, ring = "", dayBytes = HuntRings.spentToday(app, netKey),
                    status = "بلغ البحث على $netLabel حد $mb ميغابايت لهذا اليوم — يُستأنف غداً أو عند تغيّر الشبكة") }
                finish("بلغ البحث على $netLabel حد $mb ميغابايت لهذا اليوم — توقّف الصيّاد")
                return
            }
            val bytes0 = _state.value.bytes
            round++
            // 2.75 (1): أول جولة على الشبكة — فحص سريع للطرق اللي اشتغلت من قبل (مش نجاح للصيّاد)
            if (round == 1) {
                quickCheck(app, netKey, netLabel)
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
                // 2.99.51: اللي الفحص السريع لسه مأكّده شغّال هنا = دليل للتوأم
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() && System.currentTimeMillis() - it.liveAt < TWIN_FRESH_MS }
                    .forEach { twinSee(app, netKey, it.profile, true) }
            }
            // 2.75.1: «معروف» بالطريق (النوع + المدخل) مش بالتمويه — اسم SNI أو عنوان Cloudflare تاني مش طريقة جديدة
            // 2.77 (قرار علي): «معروف» = طريق شغّال على الشبكة دي بس. اللي وقف هنا أو اشتغل على شبكة تانية بيتدوّر له
            val known = HashSet<String>().apply {
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.forEach { add(ComboLife.routeSig(it.profile)) }
            }
            // 2.83 (طلب علي): «عنوان ناجح = تركيبة واحدة» — عناوين Cloudflare اللي عندها تركيبة شغّالة على الشبكة دي
            val winHosts = HashSet<String>().apply {
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() && isCf(it.profile) && it.profile.vServer.isNotBlank() }
                    .forEach { add(it.profile.vServer.trim().lowercase()) }
                // 2.89: والمباشر كمان — Reality/Hysteria2 شغّال على عنوان الخادم ← باقي منافذه مابتتجرّبش لحد ما يقف
                TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.mapNotNull { directKey(it.profile) }.forEach { add(it) }
            }
            skipLive.clear(); skipHosts.clear(); skipNotCf.set(0)
            // 2.89: «كفاية كده» — 3 أنواع طرق شغّالة هنا ← مابندوّرش على جديد؛ بنستنى 30 دقيقة ونتأكد منها (الفحص السريع)
            val fams = TriedMethods.load(app).filter { it.netKey == netKey && it.live() }.map { family(it.profile) }.toSet()
            brainLive = fams
            if (fams.size >= ENOUGH_FAMILIES) {
                val names = fams.joinToString(" و") { FAMILY_NAMES[it] ?: it }
                update { it.copy(net = netLabel, round = round, status = "على $netLabel تعمل $names — يكفي؛ يتأكد منها كل 30 دقيقة") }
                finish("على $netLabel تعمل $names — يكفي، توقّف الصيّاد")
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
            // 2.71: CloudflareSpeedTest — أسرع عناوين Cloudflare على الشبكة دي (مرة كل 24 ساعة)
            if (!cfBlocked(app, netKey)) cfstStep(app, netKey, bases, netLabel)
            else if (ToolBox.has(app, ToolBox.ENGINE)) ToolBox.Log.set(ToolBox.CF_SCAN, ToolBox.St.SKIP, "Cloudflare مغلق على هذه الشبكة — يُعاد الفحص كل 30 دقيقة")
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
                ring == null -> "انتهت كل الدوائر على هذه الشبكة — بحث واسع على فترات"
                deep -> HuntRings.label(app, ring) + " · تعمّق"
                else -> HuntRings.label(app, ring)
            }
            update { it.copy(ring = ringLine, dayBytes = HuntRings.spentToday(app, netKey)) }
            var cands = if (ring != null && !wide) ringPlan(app, ring, bases, netKey, triedThisNet, closed, udpNow, known, deep, deepNames, deepCf, winHosts)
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
            suspend fun runList(list: List<Cand>): Boolean {
                // 2.99.31: العقل بيختار كل دفعة من أول [BRAIN_WINDOW] في القايمة بعد ما يتعلّم من الدفعة اللي قبلها،
                // وبيوقف القايمة لو أحسن اللي فاضل تكلفته المتوقعة أكبر من قيمته (بعد [BRAIN_MIN_ROUND] تجربة على الأقل)
                val rest = ArrayList(list)
                val useBrain = brainOn(app)
                while (rest.isNotEmpty()) {
                    if (!currentCoroutineContext().isActive) return true
                    if (connectedSinceStart()) { finish("تم الاتصال — توقّف الصيّاد"); return true }
                    val k = parallel(netKey)
                    if (twin != null) rest.sortBy(::tierOf)   // 2.99.51: كل محاولة بتغيّر رأي التوأم
                    val pick = if (useBrain && rest.size > k) runCatching { brainPick(app, netKey, rest, k) }
                        .onFailure { AppLog.w("Hunter", "العقل: تعذّر الترتيب — يكمل بالترتيب القديم", it) }.getOrNull() else null
                    if (pick != null && roundTried >= BRAIN_MIN_ROUND && pick.second < 0 && brain(app).observations(netKey) >= BRAIN_MIN_OBS) {
                        brainStopped += rest.size
                        AppLog.i("Hunter", "العقل: أوقف القائمة مبكراً — ${rest.size} تركيبة متبقية تكلفتها المتوقعة أكبر من فرصتها على هذه الشبكة")
                        return false
                    }
                    val batch0 = pick?.first ?: rest.take(k)
                    val picked = batch0.map { key(it) }.toSet()
                    rest.removeAll { key(it) in picked }
                    roundTried += batch0.size
                    yieldToConnect()
                    // 2.75.1: الطريق اتلقى في نص الجولة ← باقي نسخه (تمويه/عنوان تاني) مابتتجرّبش
                    // 2.83: والعنوان اللي لقى تركيبة شغّالة في نص الجولة ← باقي التركيبات عليه مابتتجرّبش
                    val batch = batch0.filter { !skipped(it, known, winHosts) }
                    if (batch.isEmpty()) continue
                    // 2.73: مابيقفش عند الحد — إشعار كل 50 ميجا ويكمّل
                    if (_state.value.bytes >= nextNotify) {
                        val mb = _state.value.bytes / (1024 * 1024)
                        notifyUsage(app, mb, netLabel)
                        AppLog.w("Hunter", "استهلك الصيّاد $mb ميغابايت وما زال يبحث (إشعار — لا يتوقف)")
                        while (nextNotify <= _state.value.bytes) nextNotify += BUDGET_BYTES
                    }
                    // تنويعات Cloudflare والحيل مابتتعادش في نفس الشبكة لحد ما تخلص؛ UDP بيتجرّب كل جولة
                    // 2.77: والطرق المباشرة وGoose كمان مرة واحدة (كانت بتتعاد كل جولة)
                    batch.filter { it.cf || it.trick || !isUdp(it) }.forEach { triedThisNet += key(it) }
                    val results = coroutineScope { batch.map { c -> async { c to tryCand(app, c, netKey) } }.awaitAll() }
                    // 2.89: مصافحة عبر Cloudflare عدّت ← Cloudflare مش مقفول (حتى لو فحص المنافذ قال كده)
                    if (results.any { (c, o) -> c.cf && o != Outcome.PORT }) cfWorks(app, netKey)
                    if (gentle(netKey)) delay(1_500)
                    results.forEach { (c, o) ->
                        if (c.ring.isNotEmpty() && c.cf && (o == Outcome.FULL || o == Outcome.WIN || o == Outcome.UPGRADE)) ringCf += c
                        // 2.79: قرّبت — عدّت المصافحة (أو وصلت باسمنا) ووقعت بعدها
                        if ((c.cf || c.trick) && (o == Outcome.FULL || o == Outcome.UPGRADE)) nearMiss += c
                        if (c.ring.isNotEmpty() && !c.cf && o == Outcome.WIN) ringUdp += c
                    }
                    results.filter { it.second == Outcome.HANDSHAKE && it.first.cf && it.first.base.vSecurity.equals("tls", true) }
                        .forEach { blocked += it.first }
                    results.filter { isUdp(it.first) }.forEach { (_, o) -> udpTried++; if (o == Outcome.WIN) udpOk++ }
                    // 2.72 (#1): المرحلة 4 — اللي عدّى المرحلة 3 لازم يثبت 90 ثانية قبل ما يتحسب نجاح
                    val passed = results.filter { it.second == Outcome.WIN }.map { it.first }
                        .filter { !skipped(it, known, winHosts) }
                    for (c in passed) {
                        if (!currentCoroutineContext().isActive) return true
                        if (skipped(c, known, winHosts)) continue
                        val v = verifyCand(app, c, netKey, serverKey, netLabel)
                        // 2.79: نجح 3 مراحل ووقع في التأكيد = قرّب جداً — بذرة (والجزئي كمان: يمكن نسخة منه تبقى كاملة)
                        if (v != V.OK) nearMiss += c
                        // 2.80: الجزئي اتحفظ — مانعيدش تأكيده في نفس الشبكة لحد ما القايمة تتجدّد
                        if (v == V.PARTIAL) triedThisNet += key(c)
                        // 2.81: النجاح (الكامل أو الجزئي) بيتلقّح في الطرق التانية
                        if (v != V.FAIL) pollen += c.profile
                        if (v == V.OK) {
                            // 2.75 (3): جديدة ✨ — بتتحفظ ويواصل الصيّاد البحث (مابيتصلش ولا بيقف)
                            known += ComboLife.routeSig(c.profile)
                            if ((c.cf || c.trick) && c.host.isNotBlank()) winHosts += hostKey(c)
                            directKey(c.profile)?.let { winHosts += it }
                            foundNow++
                            newFound(app, serverKey, c, netKey, netLabel)
                            lastWin = WinCtx(serverKey, c, netKey, serverIp)
                            update { it.copy(afterWinReady = c.label) }
                            // 2.75.1: نسختين احتياطي من نفس الطريق (تمويه أو عنوان تاني) — فحص سريع بس، عشان النقل لو النسخة دي اتقفلت
                            alternates(app, c, cands, netKey, netLabel, winHosts).forEach { triedThisNet += key(it) }
                        }
                    }
                }
                return false
            }
            // 2.84 (Rust): فحص TLS سريع لكل عناوين Cloudflare في الجولة مرة واحدة — اللي مابيوصلش بيتشال قبل دوره
            val screened = prescreen(app, netKey, cands, triedThisNet)
            cands = screened.first
            blocked += screened.second.filter { it.base.vSecurity.equals("tls", true) }
            if (runList(cands)) return
            // حيل TLS على أول 6 تركيبات اتقطعت عند المصافحة
            if (blocked.isNotEmpty()) {
                val tricks = blocked.take(6).flatMap(::trickVariants).filter { key(it) !in triedThisNet && !skipped(it, known, winHosts) }
                if (tricks.isNotEmpty()) {
                    update { it.copy(status = "تنقطع المصافحة — جارٍ تجربة حيل TLS (${tricks.size})") }
                    AppLog.i("Hunter", "${blocked.size} تركيبة انقطعت عند المصافحة — تجربة Fragment وSNI المختلط والبصمة العشوائية")
                    if (runList(tricks)) return
                }
            }
            commitNeg(app, netKey, round)
            if (udpTried > 0 && udpOk == 0 && foundNow == 0 && !udpDead) {
                udpDead = true
                AppLog.i("Hunter", "الجولة $round: فشلت جميع تجارب UDP ($udpTried) — ستُجرَّب Hysteria2 وAWG كل $UDP_EVERY جولات")
            }
            // 2.79: بصمة الحجب + فلتر بالاسم ← حيل TLS بدري لمدة 6 ساعات
            val wc = whyCount.toMap()
            val sniFails = (wc[AddressPool.Why.TLS_RESET] ?: 0) + (wc[AddressPool.Why.TLS_TIMEOUT] ?: 0)
            val stage2 = sniFails + (wc[AddressPool.Why.NO_UPGRADE] ?: 0) + (wc[AddressPool.Why.TLS_CERT] ?: 0)
            if (sniFails >= 3 && sniFails * 2 >= stage2) sp(app).edit().putLong("sni_filter_$netKey", System.currentTimeMillis()).apply()
            update { it.copy(traits = traitsLine(), skipped = skippedLine(), brain = brainLine(app, netKey)) }
            HuntOdds.flush(app, netKey)
            saveBrain(app)
            // 2.77: حساب الدايرة — تعمّق لو فيه إشارة، وإلا الدايرة خلصت على الشبكة دي (24 ساعة)
            HuntRings.spend(app, netKey, _state.value.bytes - bytes0)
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
                finish("وُجدت $total ${if (total == 1) "طريقة جديدة" else "طرق جديدة"} على $netLabel — توقّف الصيّاد (تجدها في «الطرق المجرَّبة»)")
                return
            }
            if (wide) {
                finish("خلصت كل الدوائر على $netLabel دون طرق جديدة — توقّف الصيّاد. اضغط «ابحث» لتبدأ من جديد")
                return
            }
            update { it.copy(status = "انتهت الجولة $round دون طرق جديدة — تبدأ الجولة ${round + 1} الآن") }
            AppLog.i("Hunter", "انتهت الجولة $round (${cands.size} تركيبة) — التالية الآن")
            if (waitFor(app, netKey, ROUND_GAP_MS, "") == Wake.USER) {
                // «ابحث الآن»: الدواير من الأول على الشبكة دي
                HuntRings.resetAll(app, netKey)
                idle = 0; deepRing = null; deepNames = emptyList(); deepCf = emptyList(); triedThisNet.clear()
                update { it.copy(status = "يبحث الآن من الدائرة الأولى…") }
            }
        }
    }

    // ---------- 2.99.31: عقل الصيّاد (HunterBrain — docs/hunter-brain.md) ----------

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
    /** العقل بيختار الدفعة من أول كام تركيبة في القايمة (عشان ترتيب الأولويات اللي فوق — المؤجَّل والمرتاح — يفضل محترم) */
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

    /** التركيبة بعيون العقل: النوع، العنوان، المنفذ، الحيلة، الاسم، المصدر، والمراحل اللي بتعدّيها فعلاً في [tryCand] */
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

    /** الدفعة الجاية من أول [BRAIN_WINDOW] في [rest] — والمؤشّر لأحسن واحدة (سالب = مابقاش فيه حاجة تستاهل) */
    private fun brainPick(app: Context, netKey: String, rest: List<Cand>, k: Int): Pair<List<Cand>, Double> {
        // 2.99.50: العقل بيختار جوه أعلى درجة من حكم المحقّق — وينزل للي بعدها لو شاف إن مابقاش فيها حاجة تستاهل
        val groups = if (verdict == null) listOf(rest) else rest.groupBy(::tierOf).toSortedMap().values
        var first: Pair<List<Cand>, Double>? = null
        for (g in groups) {
            val win = g.take(BRAIN_WINDOW)
            val byId = win.associateBy { key(it) }
            val r = brain(app).rank(brainCtx(netKey), win.map(::armOf), Random(), batch = k)
            val p = r.take(k).mapNotNull { byId[it.arm.id] } to (r.firstOrNull()?.index ?: 1.0)
            if (p.second >= 0 || roundTried < BRAIN_MIN_ROUND) return p
            if (first == null) first = p
        }
        return first ?: (rest.take(k) to 1.0)
    }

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

    private val TLS_PASS = setOf("hello", "alert", "other", "open")

    private fun whyOf(r: String): AddressPool.Why = when (r) {
        "timeout", "unreach" -> AddressPool.Why.TIMEOUT
        "refused" -> AddressPool.Why.REFUSED
        "reset" -> AddressPool.Why.RESET
        "tls_reset" -> AddressPool.Why.TLS_RESET
        "tls_timeout" -> AddressPool.Why.TLS_TIMEOUT
        "dns" -> AddressPool.Why.DNS
        else -> AddressPool.Why.OTHER
    }

    /**
     * 2.84: مصافحة TLS خام باسمنا (SNI) على كل عناوين Cloudflare في الجولة مرة واحدة (محرك الفحص — 48 مع بعض).
     * بيرجّع (التركيبات اللي تفضل، التركيبات اللي اتقطعت عند الاسم — للحيل). لو ولا عنوان ردّ، مابيشيلش حاجة
     * (غالباً الشبكة نفسها أو المحرك — والمراحل العادية تحكم).
     */
    private fun prescreen(app: Context, netKey: String, cands: List<Cand>, tried: MutableSet<String>): Pair<List<Cand>, List<Cand>> {
        if (!ToolBox.has(app, ToolBox.ENGINE)) return cands to emptyList()
        val cf = cands.filter { it.cf && it.host.isNotBlank() && !it.host.contains(':') }
        if (cf.size < 8) return cands to emptyList()
        val bad = HashMap<String, AddressPool.Why>()
        var checked = 0; var good = 0
        ToolBox.Log.set(ToolBox.TLS_SCAN, ToolBox.St.RUNNING, "جارٍ فحص ${cf.size} تركيبة")
        for ((sni, list) in cf.groupBy { if (it.base.vSecurity.equals("tls", true)) it.base.vSni.ifBlank { it.base.vHost }.trim() else "" }) {
            val targets = list.map { "${it.host.trim()}:${it.port}" }.distinct().take(400)
            update { it.copy(status = "فحص TLS سريع لـ ${targets.size} عنواناً بمحرك الفحص…") }
            val res = ToolBox.tlsScan(app, targets, sni, threads = if (gentle(netKey)) 8 else 48) ?: continue
            checked += res.size
            val ok = res.values.count { it.r in TLS_PASS }
            good += ok
            update { it.copy(bytes = it.bytes + ok * 4_000L + (res.size - ok) * 600L) }
            if (ok == 0) continue
            cfWorks(app, netKey)
            // 2.99.31: نتايج الفحص السريع للعقل (مرحلتي الوصول والاسم) — مرة لكل عنوان:منفذ
            runCatching {
                val armBy = list.associateBy { "${it.host.trim()}:${it.port}" }
                res.forEach { (t, p) ->
                    val a = armBy[t]?.let(::armOf) ?: return@forEach
                    when (p.r) {
                        "hello", "alert" -> brainObserve(app, netKey, a, 2, false)
                        "open", "other" -> brainObserve(app, netKey, a, 1, false)
                        "tls_reset", "tls_timeout" -> brainObserve(app, netKey, a, 1, true)
                        else -> pendingReach += netKey to a
                    }
                }
            }
            res.forEach { (t, p) ->
                if (p.r in TLS_PASS) return@forEach
                val w = whyOf(p.r)
                bad[t] = w
                noteWhy(w)
                val reward = if (w == AddressPool.Why.TLS_RESET || w == AddressPool.Why.TLS_TIMEOUT) 0.35 else 0.0
                HuntOdds.record(app, netKey, HuntOdds.IP, HuntOdds.ipKey(t.substringBeforeLast(':')), reward)
                HuntOdds.record(app, netKey, HuntOdds.PORT, t.substringAfterLast(':'), reward)
            }
        }
        if (checked == 0) { ToolBox.Log.set(ToolBox.TLS_SCAN, ToolBox.St.FAIL, "لم تصل نتيجة"); return cands to emptyList() }
        ToolBox.Log.set(ToolBox.TLS_SCAN, ToolBox.St.OK, "ردّ $good من $checked عنواناً")
        if (bad.isEmpty()) return cands to emptyList()
        val (drop, keep) = cands.partition { it.cf && "${it.host.trim()}:${it.port}" in bad }
        drop.forEach { tried += key(it) }
        val sniCut = drop.filter { bad["${it.host.trim()}:${it.port}"].let { w -> w == AddressPool.Why.TLS_RESET || w == AddressPool.Why.TLS_TIMEOUT } }
        push(Attempt("فحص TLS سريع", 1, false, "استُبعدت ${drop.size} تركيبة لا تصل"))
        AppLog.i("Hunter", "فحص TLS (محرك الفحص): ${bad.size} عنواناً لا يصل من $checked — استُبعدت ${drop.size} تركيبة قبل الجولة" +
            (if (sniCut.isNotEmpty()) "، منها ${sniCut.size} انقطعت عند الاسم (للحيل)" else ""))
        return keep to sniCut
    }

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
        return "فحص QUIC: " + ks.joinToString(" ") { "$it${if (m.optBoolean(it)) "✓" else "✗"}" }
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
            skipNotCf.get().takeIf { it > 0 }?.let { "مواقع ليست على Cloudflare: $it" })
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
                                 winHosts: Set<String> = emptySet()): List<Cand> {
        val why = "دائرة: ${ring.name}"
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
        val (ready, resting) = byOdds(app, netKey, out.filter { key(it) !in tried && !skipped(it, known, winHosts) }
            .distinctBy { key(it) }, Random())
            .partition { !ComboLife.stat(app, netKey, it.profile).resting(now) }
        return ready + resting
    }

    /**
     * 2.79: ترتيب بعيّنة من درجات [HuntOdds] (بتتحسب مرة واحدة لكل تركيبة قبل الترتيب).
     * Cloudflare: العنوان × المنفذ × الحيلة، والعنصر الجديد بيبدأ من درجة على حسب مصدره. UDP: اسم التمويه. الباقي: 0.5.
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

    /** المراحل التلاتة لتركيبة واحدة. 2.79: كل فشل بيتصنّف (بصمة)، وكل محاولة بتدّي نجاح جزئي لعناصرها في [HuntOdds] */
    private suspend fun tryCand(app: Context, c: Cand, netKey: String): Outcome {
        val b = c.base
        update { it.copy(tried = it.tried + 1) }
        val ipK = HuntOdds.ipKey(c.host)
        val portK = c.port.toString()
        val trK = HuntOdds.trickKey(c.profile.vFragment, c.profile.vSniMixed, c.profile.vFp, c.profile.vFragMode, c.profile.vEch)
        fun odds(r: Double) {
            if ((c.cf || c.trick) && c.host.isNotBlank()) {
                HuntOdds.record(app, netKey, HuntOdds.IP, ipK, r)
                HuntOdds.record(app, netKey, HuntOdds.PORT, portK, r)
                HuntOdds.record(app, netKey, HuntOdds.TRICK, trK, r)
            }
            if (c.nameKind.isNotEmpty()) HuntOdds.record(app, netKey, HuntOdds.NAME, "${c.nameKind}:${c.name}", r)
        }
        val arm = armOf(c)
        var tlsKnown = true
        // 2.82: Reality مباشر — فحص المنفذ الأول (رخيص) عشان المنافذ البديلة المقفولة ماتكلّفش اتصال كامل
        if (!c.cf && c.profile.protocol.isXray && c.profile.vSecurity.equals("reality", true) && c.profile.vServer.isNotBlank()) {
            update { it.copy(bytes = it.bytes + COST_TCP) }
            val p0 = AddressPool.probe(c.profile.vServer.trim(), c.profile.vPort, 2000)
            if (p0.why != AddressPool.Why.OK) {
                noteWhy(p0.why)
                pendingReach += netKey to arm
                twinSee(app, netKey, c.profile, false)
                push(Attempt(c.label, 1, false, "المنفذ لم يرد · ${whyLabel(p0.why)}")); return Outcome.PORT
            }
            brainAlive.incrementAndGet()
        }
        if (c.cf) {
            update { it.copy(bytes = it.bytes + COST_TCP) }
            // 1) المنفذ
            val p1 = AddressPool.probe(c.host, c.port, 1500)
            if (p1.why != AddressPool.Why.OK) {
                pendingNeg += c.host to c.port   // 2.72: بيتسجّل آخر الجولة لو الشبكة نفسها تعمل
                pendingReach += netKey to arm
                noteWhy(p1.why)
                HuntOdds.record(app, netKey, HuntOdds.IP, ipK, 0.0)
                HuntOdds.record(app, netKey, HuntOdds.PORT, portK, 0.0)
                push(Attempt(c.label, 1, false, "المنفذ لم يرد · ${whyLabel(p1.why)}")); return Outcome.PORT
            }
            roundAlive.incrementAndGet(); brainAlive.incrementAndGet()
            update { it.copy(passed1 = it.passed1 + 1, bytes = it.bytes + COST_PROBE) }
            // 2) المصافحة
            val path = when (b.protocol) { ProtocolType.TROJAN -> b.vPath.ifBlank { "/trojan" }; ProtocolType.VMESS -> b.vPath.ifBlank { "/" }; else -> b.vPath.ifBlank { "/vless" } }
            val sni = b.vSni.ifBlank { b.vHost }
            val verify = AddressPool.probeFor(b.vNetwork, b.vSecurity, b.vHost, path, sni)
            tlsKnown = verify != null
            if (verify != null) {
                val p2 = AddressPool.probe(c.host, c.port, 3500, verify)
                if (p2.why != AddressPool.Why.OK) {
                    noteWhy(p2.why)
                    // وصل باسمنا والخادم ماكمّلش = العنوان والمنفذ كويسين (مش فلتر بالاسم)
                    val up = p2.why == AddressPool.Why.NO_UPGRADE
                    portStat(app, netKey, c.port, up)
                    HunterMemory(app).update(netKey, listOf(c.host to up))
                    odds(if (up) 0.6 else 0.35)
                    // العقل: المصافحة وقعت = الوصول عدّى والاسم وقع؛ وصل باسمنا والخادم ماكمّلش = النفق وقع
                    brainObserve(app, netKey, arm, if (up) 2 else 1, true)
                    push(Attempt(c.label, 2, false, if (up) "وصل باسمنا ولم يكمل الخادم" else "المصافحة فشلت · ${whyLabel(p2.why)}"))
                    return if (up) Outcome.UPGRADE else Outcome.HANDSHAKE
                }
            }
            portStat(app, netKey, c.port, true)
            HunterMemory(app).update(netKey, listOf(c.host to true))
            update { it.copy(passed2 = it.passed2 + 1) }
        }
        // 3) اتصال كامل + صفحة حقيقية
        update { it.copy(bytes = it.bytes + COST_FULL) }
        val t0 = System.currentTimeMillis()
        val r = ServerTester.test(c.profile)
        twinSee(app, netKey, c.profile, r.ok)
        val tun = arm.stages.indexOf(HunterBrain.Stage.TUNNEL)
        // النفق وقع ومرحلة الاسم ماتفحصتش (نوع نقل من غير فحص مصافحة) ← مانعرفش وقع فين: الوصول بس
        if (!r.ok && c.cf && !tlsKnown) brainObserve(app, netKey, arm, 1, false)
        else brainObserve(app, netKey, arm, if (r.ok) tun + 1 else tun, !r.ok)
        if (r.ok) brainAlive.incrementAndGet()
        runCatching { brain(app).cost(arm, HunterBrain.Stage.TUNNEL, COST_FULL / 1024.0, (System.currentTimeMillis() - t0) / 1000.0) }
        if (c.nameKind.isNotEmpty()) HunterTools.nameResult(app, netKey, c.nameKind, c.name, r.ok)
        if (c.cf || (c.trick && r.ok)) {
            AddressBook.record(app, c.host, r.ok, ms = r.totalMs.takeIf { r.ok }, port = c.port)
            if (r.ok) HunterMemory(app).update(netKey, emptyList(), real = listOf(c.host))
        }
        odds(when { r.ok -> 0.9; c.cf -> 0.6; c.trick -> 0.3; else -> 0.0 })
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

    /** سطر بصمة الحجب: أكتر 3 أسباب + معناها واللي الصيّاد بيعمله + الانقطاع في التأكيد */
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
            sni == mx -> "الشبكة تفلتر باسم الموقع — تُجرَّب حيل TLS أولاً"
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
        } catch (e: Exception) { AppLog.w("Hunter", "المحقّق: تعذّر العمل — يكمل الصيّاد كالمعتاد", e); false }
        if (on) {
            Investigator.last(app, netKey)?.takeIf { it.at >= t0 }?.let { f -> update { it.copy(bytes = it.bytes + (f.kb * 1024).toLong()) } }
            show()
        }
        return on
    }

    // ---------- 2.99.51 (#101): توأم فودافون ----------

    private const val TWIN_FRESH_MS = 10 * 60_000L

    /** حكم جديد ← الأشكال الممكنة من الجدول، وعليها كل اللي اتجرّب هنا لحد دلوقتي */
    private fun twinStart(app: Context, v: InvestigatorRules.Verdict) {
        lastVerdict = v
        twin = runCatching {
            val t = twinTable ?: Twin.parse(app.assets.open("twin.tsv").bufferedReader().use { it.readText() }).also { twinTable = it }
            Twin.belief(t, v)
        }.onFailure { AppLog.w("Hunter", "التوأم: تعذّرت قراءة الجدول — يكمل الصيّاد بترتيب المحقّق", it) }.getOrNull()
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

    /** الطريقة زي ما الشبكة بتشوفها — عشان نعرف حكم المحقّق عليها */
    private fun wayOf(p: ServerProfile, trick: Boolean = false): InvestigatorRules.Way {
        return when {
            p.protocol.isHysteria -> InvestigatorRules.Way(InvestigatorRules.Path.HYSTERIA, if (p.hyHop.isBlank()) p.hyPort else 0, obfs = p.hyObfs.isNotBlank())
            p.protocol.isAwg -> InvestigatorRules.Way(InvestigatorRules.Path.AWG, p.awgEndpoint.substringAfterLast(':', "").toIntOrNull() ?: 0)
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
     * على نفس العنوان والمنفذ، أو حيل TLS.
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
        HunterTools.cfstIps(app, netKey).take(10).forEach { add(it, "فحص Cloudflare") }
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
            // DNSTT اتقفل على السيرفر ومنفذه راح لـ Hysteria2 (2026-12-14) — الصيّاد مابيجرّبهوش
            // 2.75.2: TCP مباشر للخادم — مرحلة 3 على طول
            isDirectTcp(b) -> direct += directCands(b)
        }
        // الترتيب: اللي نجح هنا ← أول 8 من Cloudflare ← UDP (Hysteria2/AWG) ← باقي Cloudflare ← DNSTT وGoose
        // 2.75: أي تركيبة ليها سجل (بصمة معروفة) بتتخطّى — الصيّاد بيدوّر على الجديد بس
        val fresh = { l: List<Cand> -> l.filter { key(it) !in tried && !skipped(it, known, winHosts) } }
        // 2.79: الترتيب بعيّنة من درجة كل عنوان ومنفذ (اللي قرّب ينجح الأول، والجديد بعشوائية)
        val cfF = byOdds(app, netKey, fresh(cf), rnd)
        // 2.70: الطرق اللي الأدوات قالت إنها هتقع بتتأخر (مابتتشالش)
        // 2.84: منفذ Hysteria2 مارِدّش على فحص QUIC ← يتأخر (مابيتشالش)
        val qk = quicOk(app, netKey)
        fun lateUdp(c: Cand) = (c.base.protocol.isHysteria && ("hy" in later || (c.profile.hyPort == 53 && "hy53" in later) ||
            qk[c.profile.hyPort] == false)) || (c.base.protocol.isAwg && "awg" in later)
        val udpF = if (includeUdp) byOdds(app, netKey, fresh(udp), rnd) else emptyList()
        val udpEarly = udpF.filterNot(::lateUdp); val udpLate = udpF.filter(::lateUdp)
        // فلتر أسماء (SNI) على الشبكة: حيل TLS على أول 3 عناوين Cloudflare على طول بدل ما نستنى المصافحة تتقطع
        val sniTricks = if (HunterTools.netResult(app, netKey)?.optString("sni") == "FAIL" || HunterTools.tlsBlocked(app, netKey) ||
            sniFilter(app, netKey) || CensorLocator.nameFilter(app, netKey) || InvestigatorRules.nameFilter(verdict))   // 2.99.36: محدِّد الرقيب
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
        update { it.copy(status = "✓ ${c.label} اجتازت المراحل الثلاث — جارٍ التأكد من عملها فعلاً (دقيقة ونصف)…",
            verify = Verify(c.label, 0, VERIFY_SEC, 0, 0, 0, "جارٍ فتح النفق…")) }
        AppLog.i("Hunter", "المرحلة 4 (التأكيد): ${c.label}")
        var last = 0L
        val r = ServerTester.verify(c.profile, VERIFY_SEC) { pr ->
            val d = pr.bytes - last; last = pr.bytes
            update { it.copy(bytes = it.bytes + maxOf(0, d),
                verify = Verify(c.label, pr.sec, pr.of, pr.sitesOk, pr.sitesTried, pr.bytes, pr.line)) }
        }
        if (r.bytes > last) update { it.copy(bytes = it.bytes + (r.bytes - last)) }
        update { it.copy(verify = null) }
        push(Attempt(c.label, 4, r.ok, r.reason))
        if (r.ok) AppLog.i("Hunter", "✅ التأكيد نجح: ${c.label} — ${r.reason}" + (if (r.exitIpOk == true) " · الطلبات خارجة من الخادم" else ""))
        var v = if (r.ok) V.OK else V.FAIL
        if (!r.ok) {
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

    private suspend fun cfstStep(app: Context, netKey: String, bases: List<ServerProfile>, netLabel: String) {
        if (!ToolBox.has(app, ToolBox.ENGINE)) return
        if (HunterTools.cfstEmptyRecently(app, netKey)) {
            ToolBox.Log.set(ToolBox.CF_SCAN, ToolBox.St.SKIP, "آخر تشغيل لم يجد عناوين — لن يُعاد قبل ساعة")
            return
        }
        if (HunterTools.cfstFresh(app, netKey)) {
            ToolBox.Log.set(ToolBox.CF_SCAN, ToolBox.St.SKIP, HunterTools.cfstLine(HunterTools.cfstResult(app, netKey)).removePrefix("فحص Cloudflare: "))
            return
        }
        val open = ports(preCheckResult(app, netKey), "cf").filterValues { it }.keys
        val cfBases = bases.filter(::isCf)
        if (cfBases.isEmpty()) { ToolBox.Log.set(ToolBox.CF_SCAN, ToolBox.St.SKIP, "لا يوجد طريقة عبر Cloudflare"); return }
        val port = (cfBases.map { it.vPort } + TLS_PORTS + PLAIN_PORTS).firstOrNull { open.isEmpty() || it in open } ?: cfBases.first().vPort
        // 2.78: محرك الفحص بيقف لما يلاقي 64 عنوان كويس (عادةً بضع مئات من الاتصالات) — التقدير ~1.5 ميجا لو Cloudflare مغلق
        update { it.copy(status = "فحص Cloudflare يبحث عن أسرع عناوين Cloudflare على $netLabel (دقيقتان كحدٍّ أقصى)…",
            bytes = it.bytes + 1_500_000) }
        ToolBox.Log.track(ToolBox.CF_SCAN, "جارٍ مسح نطاقات Cloudflare على المنفذ $port", { o -> HunterTools.cfstLine(o).removePrefix("فحص Cloudflare: ") }) {
            HunterTools.cfstRun(app, netKey, port)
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
        // 2.73: كله مقفول؟ غالباً العنوانين نفسهم واقعين — نجرّب عنوانين كمان نجحوا من قبل (والمنافذ الأساسية الأول)
        if (cf.values.none { it } && !gentle(netKey)) {
            val more = moreHosts(app, netKey, hosts)
            if (more.isNotEmpty()) AppLog.i("Hunter", "فحص المنافذ: الجميع مغلق على أول عنوانين — جارٍ تجربة ${more.size} عنواناً آخر")
            for (h in more) {
                probe(h, listOf(443, 80, 8443, 8080)).forEach { (p, ok) -> if (ok) cf[p] = true }
                if (cf.values.any { it }) {
                    probe(h, cfPorts.filter { cf[it] != true }).forEach { (p, ok) -> if (ok) cf[p] = true }
                    break
                }
            }
        }
        // 2.75.2: كله مقفول؟ تأكيد بفحص داخلي (من غير Nmap) ومهلة أطول على عناوين Cloudflare معروفة قبل ما نحكم
        var cfBlockedNow = false
        if (cf.values.none { it }) {
            val verify = (HunterTools.dnsIps(app, netKey).take(2) + CF_VERIFY).filter { it !in hosts }.distinct().take(4)
            update { it.copy(status = "منافذ Cloudflare لا تردّ — تأكيد بعناوين أخرى…", bytes = it.bytes + COST_TCP * verify.size * 2) }
            val res = coroutineScope {
                verify.flatMap { h -> listOf(443, 80).map { p -> async { p to (AddressPool.check(h, p, 3000) != null) } } }.awaitAll()
            }
            res.filter { it.second }.forEach { cf[it.first] = true }
            var okAny = res.any { it.second }
            // 2.89: قبل الحكم — تأكيد تاني بعد دقيقتين (فودافون بتقفل لحظياً) + مصافحة TLS باسمنا على عناوين أكتر
            if (!okAny) {
                AppLog.i("Hunter", "تأكيد Cloudflare: ${verify.size} عناوين أخرى لم تردّ — إعادة التأكيد بعد دقيقتين قبل الحكم")
                update { it.copy(status = "Cloudflare لا يردّ — إعادة التأكيد بعد دقيقتين…") }
                val t0 = System.currentTimeMillis()
                while (System.currentTimeMillis() - t0 < 120_000 && currentCoroutineContext().isActive && cfOkAt(app, netKey) < t0) delay(2_000)
                okAny = cfOkAt(app, netKey) >= t0
                if (!okAny) {
                    val sni = bases.firstOrNull(::isCf)?.let { it.vSni.ifBlank { it.vHost } }.orEmpty().trim()
                    val targets = (verify + hosts + CF_VERIFY).filter { AddressPool.v4(it) != null }.distinct().take(8).map { "$it:443" }
                    val tls = if (sni.isNotBlank()) ToolBox.tlsScan(app, targets, sni, threads = 4) else null
                    okAny = if (tls != null) tls.values.any { it.r == "hello" || it.r == "alert" || it.r == "other" }
                        else coroutineScope { verify.map { h -> async { AddressPool.check(h, 443, 4000) != null } }.awaitAll() }.any { it }
                    update { it.copy(bytes = it.bytes + targets.size * 2_000L) }
                }
            }
            cfBlockedNow = !okAny
            AppLog.i("Hunter", if (okAny) "تأكيد Cloudflare: ردّ في التأكيد الثاني — Cloudflare غير مغلق (كان انقطاعاً لحظياً)"
                else "تأكيد Cloudflare: لا ردّ في محاولتين يفصلهما دقيقتان — Cloudflare مغلق على هذه الشبكة")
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

    /** 2.73: عناوين تانية للفحص: اللي نجحت في الدفتر على أي شبكة ← CloudflareSpeedTest ← عناوين Cloudflare ثابتة */
    private fun moreHosts(app: Context, netKey: String, used: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            AddressBook.ranked(app, netKey).filter { AddressPool.v4(it.host) != null && AddressBook.health(it, netKey).rank >= AddressBook.Health.OTHER_NET.rank }
                .map { it.host }
        }.getOrDefault(emptyList()).forEach { out += it }
        HunterTools.cfstIps(app, netKey).forEach { out += it }
        out += listOf("104.16.0.1", "172.67.0.1")
        return out.filter { it !in used }.take(2)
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

    // ---------- 2.70: أدوات الصيّاد ----------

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
     * السيرفر شاهد + iperf3. بيشتغل لوحده (مش جوه job الصيّاد) عشان الصيّاد خلص فعلاً.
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

    /**
     * 2.75 (1): فحص سريع للطرق اللي اشتغلت من قبل — المرحلة 3 بس (حوالي 60 كيلو للطريقة)، 10 بالكتير، 3 مع بعض.
     * النتيجة بتروح «الطرق المجرَّبة» (شغّالة الآن / توقفت على هذه الشبكة). مش نجاح للصيّاد.
     */
    private suspend fun quickCheck(app: Context, netKey: String, netLabel: String, retry: Boolean = false) {
        val olds = (TriedMethods.forQuickCheck(app, QUICK_MAX) + winners(app, netKey).mapNotNull { o ->
            o.optJSONObject("profile")?.let { runCatching { ServerProfile.fromJson(it) }.getOrNull() }
        }).filter { it.protocol.implemented && !AddressBook.isAuto(it.vServer) }.distinctBy { ComboLife.sig(it) }.take(QUICK_MAX)
        if (olds.isEmpty()) { update { it.copy(liveCount = 0, checked = 0, liveRoutes = 0, checkedRoutes = 0) }; return }
        AppLog.i("Hunter", "فحص سريع لـ ${olds.size} نسخة عملت سابقاً على $netLabel" + if (retry) " (إعادة)" else "")
        var done = 0; var live = 0
        val routesAll = HashSet<String>(); val routesLive = HashSet<String>()
        // 2.89: النتايج بتتسجّل في الآخر — لو كله فشل مع بعض ده عطل شبكة، مش الطرق
        val results = ArrayList<Pair<ServerProfile, Boolean>>()
        update { it.copy(status = "يتأكد من الطرق التي عملت سابقاً (0/${olds.size})…", liveCount = 0, checked = 0, liveRoutes = 0, checkedRoutes = 0) }
        for (batch in olds.chunked(if (gentle(netKey)) 2 else 3)) {
            yieldToConnect()
            if (!currentCoroutineContext().isActive) return
            val rs = coroutineScope { batch.map { p -> async { p to runCatching { ServerTester.test(p) }.getOrNull() } }.awaitAll() }
            for ((p, r) in rs) {
                val ok = r?.ok == true
                done++; if (ok) live++
                routesAll += ComboLife.routeSig(p); if (ok) routesLive += ComboLife.routeSig(p)
                results += p to ok
                if (ok && isCf(p)) cfWorks(app, netKey)
            }
            update { it.copy(bytes = it.bytes + COST_FULL * batch.size, checked = done, liveCount = live,
                checkedRoutes = routesAll.size, liveRoutes = routesLive.size,
                status = "يتأكد من الطرق التي عملت سابقاً ($done/${olds.size})…") }
            if (gentle(netKey)) delay(1_500)
        }
        if (!retry && live == 0 && done >= 3) {
            AppLog.w("Hunter", "الفحص السريع: فشلت الطرق كلها ($done) معاً — غالباً عطل لحظي في $netLabel لا في الطرق. " +
                "لن تُسجَّل «توقفت»، وإعادة بعد دقيقة")
            update { it.copy(status = "فشلت كل الطرق معاً — غالباً عطل لحظي في الشبكة؛ إعادة بعد دقيقة…") }
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 60_000 && currentCoroutineContext().isActive) delay(1_000)
            return quickCheck(app, netKey, netLabel, retry = true)
        }
        results.forEach { (p, ok) ->
            TriedMethods.markCheck(app, p, netKey, netLabel, ok)
            push(Attempt(ComboLife.label(p), 0, ok, if (ok) "تعمل الآن" else "توقفت هنا"))
        }
        AppLog.i("Hunter", "الفحص السريع: ${routesLive.size} من ${routesAll.size} طرق ($live من $done نسخ) ما زالت تعمل على $netLabel")
        update { it.copy(status = "${routesLive.size} من ${routesAll.size} طرق قديمة ما زالت تعمل — يبحث الآن عن طرق جديدة") }
    }

    /** 2.75 (3): طريقة جديدة عدّت التأكيد — بتتحفظ + إشعار، ويواصل الصيّاد البحث */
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
        AppLog.i("Hunter", "✨ طريقة جديدة على $netLabel: ${c.label} (${c.why}) — يواصل الصيّاد البحث")
        val rl = ComboLife.routeLabel(c.profile)
        update { it.copy(found = it.found + rl, winner = rl, status = "✨ وُجدت طريقة جديدة: $rl — البحث مستمر عن طرق مختلفة") }
        runCatching {
            val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return@runCatching
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                nm.createNotificationChannel(android.app.NotificationChannel("hunter", "Hunter", android.app.NotificationManager.IMPORTANCE_LOW))
            val tap = android.app.PendingIntent.getActivity(app, 8, Intent(app, com.redteam.snitunnel.MainActivity::class.java),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val n = _state.value.found.size
            val text = "$rl على $netLabel" + (if (ringName.isNotBlank()) " (من دائرة: $ringName)" else "") +
                ". محفوظة في «الطرق المجرَّبة» ← تعمل الآن. الصيّاد مستمر في البحث عن طرق مختلفة."
            val b = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.app.Notification.Builder(app, "hunter")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(app)
            nm.notify(4712, b.setContentTitle("الصيّاد وجد طريقة جديدة ($n)").setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentIntent(tap).setAutoCancel(true).build())
        }
    }

    private const val QUICK_MAX = 10
    /** 2.89: «كفاية كده» */
    private const val ENOUGH_FAMILIES = 3
    private const val ENOUGH_WAIT_MS = 30 * 60_000L
    private val FAMILY_NAMES = mapOf("cf" to "Cloudflare", "direct" to "المباشر", "udp" to "UDP", "goose" to "GooseRelay")

    /**
     * 2.75.1: لحد نسختين تانيين من نفس الطريق (من قايمة الجولة) — المرحلة 3 بس، والناجحة بتتحفظ نسخة للطريق.
     * 2.83 (عنوان ناجح = تركيبة واحدة): من **عناوين Cloudflare تانية** بس — مش نفس العنوان، ولا عنوان عنده تركيبة شغّالة.
     * لـ UDP مفيش نسخ احتياطي (كلها نفس عنوان الخادم بأسماء تمويه مختلفة).
     */
    private suspend fun alternates(app: Context, c: Cand, round: List<Cand>, netKey: String, netLabel: String,
                                   winHosts: MutableSet<String>): List<Cand> {
        if (!(c.cf || c.trick) || c.host.isBlank()) return emptyList()
        val route = ComboLife.routeSig(c.profile); val h = hostKey(c)
        val alts = round.filter { it.cf && !it.trick && it.host.isNotBlank() && ComboLife.routeSig(it.profile) == route &&
                hostKey(it) != h && hostKey(it) !in winHosts }
            .distinctBy { hostKey(it) }.take(2)
        if (alts.isEmpty()) return emptyList()
        update { it.copy(status = "✨ ${ComboLife.routeLabel(c.profile)} — يجهّز عناوين احتياطية (${alts.size})…") }
        val rs = coroutineScope { alts.map { a -> async { a to runCatching { ServerTester.test(a.profile) }.getOrNull() } }.awaitAll() }
        update { it.copy(bytes = it.bytes + COST_FULL * alts.size) }
        rs.forEach { (a, r) ->
            if (r?.ok == true) {
                TriedMethods.markCheck(app, a.profile.copy(credId = c.profile.credId, backupAddresses = ""), netKey, netLabel, true)
                winHosts += hostKey(a)
            }
            push(Attempt(ComboLife.variantLabel(a.profile).ifBlank { a.label }, 3, r?.ok == true, "عنوان احتياطي"))
        }
        AppLog.i("Hunter", "عناوين احتياطية لـ ${ComboLife.routeLabel(c.profile)}: ${rs.count { it.second?.ok == true }} من ${alts.size}")
        return alts
    }

    /** 2.73: إشعار الاستهلاك (بدل ما الصيّاد يقف عند الحد) */
    private fun notifyUsage(app: Context, mb: Long, netLabel: String) {
        runCatching {
            val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                nm.createNotificationChannel(android.app.NotificationChannel("hunter", "Hunter", android.app.NotificationManager.IMPORTANCE_LOW))
            val tap = android.app.PendingIntent.getActivity(app, 7, Intent(app, com.redteam.snitunnel.MainActivity::class.java),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val text = "استهلك الصيّاد $mb ميغابايت على $netLabel وما زال يبحث — اضغط الزر في التطبيق إن أردت إيقافه."
            val b = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) android.app.Notification.Builder(app, "hunter")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(app)
            nm.notify(4711, b.setContentTitle("الصيّاد: $mb ميغابايت").setContentText(text)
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
    private fun parallel(netKey: String) = if (gentle(netKey)) 2 else PARALLEL

    /** الطريقة دي عبر Cloudflare؟ (للخدمة) */
    fun isCfRoute(p: ServerProfile) = isCf(p) && !p.vServer.trim().let { AddressPool.v4(it) != null && !AddressPool.isCloudflare(it) }

    @Volatile private var cfOpenSignal = false

    @Volatile private var connSeenAt = 0L

    /**
     * 2.95 (تصميم علي «زر الاتصال والصيّاد شغّال»): الـ VPN بيتصل دلوقتي ← الصيّاد يستنى قبل الدفعة الجاية عشان مايزاحمش
     * الاتصال على النت (خصوصاً الداتا). 60 ثانية بالكتير من أول ما شاف «جارٍ الاتصال» — لو الخدمة فضلت تعيد المحاولة
     * أكتر من كده (اتصال بيفشل) الصيّاد بيكمّل عادي.
     */
    private suspend fun yieldToConnect() {
        fun connecting() = com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTING
        if (!connecting()) { connSeenAt = 0L; return }
        val t0 = System.currentTimeMillis()
        if (connSeenAt == 0L) connSeenAt = t0
        if (t0 - connSeenAt >= 60_000) return
        val prev = _state.value.status
        update { it.copy(status = "متوقف مؤقتاً حتى ينتهي الاتصال") }
        AppLog.i("Hunter", "الـ VPN يتصل — الصيّاد متوقف مؤقتاً")
        while (connecting() && System.currentTimeMillis() - connSeenAt < 60_000) delay(500)
        if (!connecting()) connSeenAt = 0L
        update { it.copy(status = prev) }
        AppLog.i("Hunter", "الصيّاد يكمل بعد ${(System.currentTimeMillis() - t0) / 1000} ثانية")
    }

    /**
     * 2.89: اتصال عبر Cloudflare نجح على الشبكة دي (الـ VPN أو تجربة من الصيّاد) ← حكم «Cloudflare مغلق» بيتشال فوراً،
     * والصيّاد لو مستني بيصحى.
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

    private fun win(app: Context, serverKey: String, c: Cand, netKey: String, netLabel: String, spares: List<Cand> = emptyList()) {
        // 1) ذاكرة الشبكة — 2.72: + لحد 2 «احتياطي» (عدّوا المرحلة 3 في نفس الدفعة؛ الخدمة بتجرّبهم في الخلفية قبل ما تستخدمهم)
        val old = winners(app, netKey)
        fun entryOf(x: Cand, spare: Boolean) = JSONObject().put("key", key(x)).put("base", x.base.id).put("host", x.host).put("port", x.port)
            .put("at", System.currentTimeMillis()).put("label", x.label).put("profile", x.profile.toJson()).put("spare", spare)
            .also { e -> old.firstOrNull { it.optString("key") == key(x) && it.has("mbps") }?.let { e.put("mbps", it.optDouble("mbps")) } }
        val mine = listOf(entryOf(c, false)) + spares.map { entryOf(it, true) }
        val keys = mine.map { it.optString("key") }.toSet()
        val arr = JSONArray(); (mine + old.filterNot { it.optString("key") in keys }).take(8).forEach { arr.put(it) }
        sp(app).edit().putString("win_$netKey", arr.toString()).apply()
        if (spares.isNotEmpty()) AppLog.i("Hunter", "حُفظ ${spares.size} من الاحتياطي: " + spares.joinToString(" · ") { it.label })

        // 2) طريقة «Hunter · الشبكة» واحدة لكل سيرفر وشبكة — بتتحدّث كل مرة بدل ما تتكرر
        val store = ProfileStore.get(app)
        val idKey = "pid_${serverKey}_$netKey"
        val id = sp(app).getString(idKey, null)?.takeIf { store.get(it) != null } ?: java.util.UUID.randomUUID().toString()
        val credId = if (serverKey == ServerGroups.OTHER) c.base.credId else serverKey
        // 2.71: عناوين احتياطي للوسيط (لو العنوان الناجح وقع بعد كده، الاتصال بيتنقل لواحد منهم من غير ما يقع)
        val backups = if (c.cf && c.profile.vSecurity != "reality") (HunterTools.cfstIps(app, netKey).take(4) + HunterTools.dnsIps(app, netKey).take(2) +
            runCatching { AddressBook.hosts(app, 3, netKey) }.getOrDefault(emptyList()) + c.base.vServer)
            .map { it.trim() }.filter { it.isNotBlank() && !AddressBook.isAuto(it) && it != c.host }.distinct().take(6)
        else emptyList()
        val p = c.profile.copy(id = id, name = "$HUNTER_PREFIX · $netLabel", credId = credId,
            backupAddresses = if (backups.isEmpty()) c.profile.backupAddresses else backups.joinToString("\n"))
        store.upsert(p)
        store.setActive(p.id)
        sp(app).edit().putString(idKey, p.id).apply()
        AppLog.i("Hunter", "✅ وجد تركيبة تعمل على $netLabel: ${c.label} (${c.why})")
        update { it.copy(running = false, winner = c.label, status = "✅ وجد تركيبة تعمل: ${c.label}") }

        // 3) يوصّل على طول لو إذن الـ VPN متاخد من قبل
        if (VpnService.prepare(app) == null) {
            val i = Intent(app, com.redteam.snitunnel.vpn.SshVpnService::class.java).apply {
                action = com.redteam.snitunnel.vpn.SshVpnService.ACTION_CONNECT
                putExtra("profileJson", p.toJson().toString())
            }
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) app.startForegroundService(i)
                else app.startService(i)
            }.onFailure { AppLog.w("Hunter", "تعذّر بدء الاتصال تلقائياً", it) }
        }
    }
}
