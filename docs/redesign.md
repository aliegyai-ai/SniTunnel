اقرأ المستند ده كله قبل أي كود. نفّذ المراحل بالترتيب، مرحلة واحدة في كل مرة،
وما تبدأش مرحلة قبل ما CI يبقى أخضر واللي قبلها مقفول. أي قرار schema مش
موجود هنا → اسأل قبل ما تخترع. ما تخترعش أسماء حقول. القاموس في القسم 5 ملزم.
كل مرحلة تحدّث HANDOFF.md و problems.md في نفس الـcommit.

======================================================================
خطة إعادة هيكلة الصيّاد — محرك تشخيص المسارات (Route Diagnostics Engine)
======================================================================

الحالة: معتمدة للتنفيذ. النسخة دي تحلّ محل أي مسودة سابقة.
الإطار: الأداة محرك تشخيص جودة اتصال وترشيد استهلاك بيانات. تقيس من جهاز
المستخدم: أي مسار متاح، بسرعة كم، وهل الحركة على المسار ده بتُحسب من باقة
المشغل ولا لأ. كل الاستعلامات TCP/TLS عادية؛ القياس من عدّاد الجهاز نفسه.
صفر تيليمتري — كل البيانات محلية على الجهاز.

----------------------------------------------------------------------
0) الإطار والهدف
----------------------------------------------------------------------

الصيّاد أداة تشخيص مسارات وترشيد باقة: بتجاوب على سؤالين بالترتيب —
(١) المسار ده متاح على الشبكة اللي أنا عليها؟
(٢) الحركة اللي عدّت عليه اتحسبت من باقتي ولا لأ؟
السؤال التاني هو اللي بيفرّق بين أداة مفيدة وأداة بتعدّ بورتات.
صفر تيليمتري، تخزين محلي فقط، مفيش تعديل على حزم أي مشغل، ومفيش اعتراض —
استعلامات من الجهاز وقراءة عدّاده هو.

----------------------------------------------------------------------
1) الوضع الحالي
----------------------------------------------------------------------

أربع طبقات متداخلة، ~45 ملف و~9000 سطر:

| الطبقة | الملفات |
|---|---|
| الفحص/القياس | ToolBox (نداء الـ.so)، AddressPool (probes بـ Kotlin)، AddressProbe، محرك snscan (Rust: dns/cf/tls/tls13/quic/cert/deep)، HunterServerTools (السيرفر: nmap/nuclei/tcpdump/RealiTLScanner)، NetworkDoctor |
| العناوين | AddressPool (نطاقات Cloudflare)، AddressBook (سجل لكل شبكة)، HuntRings (الدوائر + قاعدة المواقع + عناويني)، HuntMap (خريطة المحطات) |
| العقل | HunterBrain (Thompson arms)، HuntOdds (احتمالات per-key)، HunterMemory (ذاكرة per-net)، NumberHunt (تقييم جوار الـIP للواي فاي) |
| التشغيل | ConnectionHunter (~2300 سطر)، WifiHunter + 6 ملفات واي فاي، HuntPlanner، RacePool، HuntLink، HuntLog، HuntNotice، HuntService |
| الواجهة | HuntScreen، HuntRingsScreen، HunterSections، HuntDetails، HuntMapPanel، ToolList، DoctorScreen، AddressBookScreen، HunterServerToolsCard، LabToolsScreens |

المشاكل الجوهرية (موثّقة في problems.md):

1. تكرار العقل عبر 4 ملفات — كل واحد بيقيّم بطريقته؛ أربع إجابات على «هل ده حي».
2. تشغيل مزدوج — ConnectionHunter و WifiHunter بيكرّروا نفس المفاهيم.
3. الفحص نُص مهاجر — بعضه .so خارجي وبعضه Rust.
4. القياس بيضرب غلط — #30: «UDP مقفول» طلع خطأ؛ #69: مدة القفل تُقاس لحد ساعة غلط؛ القياس بعد الرجوع أقل من الحقيقي.
5. مفيش وحدة بتقول هل الحركة اتحسبت من الباقة — كل القياسات الحالية reachability/throughput فقط.

1.1 متطلب إلزامي قبل المرحلة 1c — fixtures

- افتح problems.md واقرأ مدخل #30 و #69 كاملين.
- أنشئ fixtures/problem_30.raw و fixtures/problem_69.raw بالرد الخام/السجل الخام اللي كان بيسبب الخطأ.
- لو الرد الخام مش مسجّل في problems.md: أول خطوة في المرحلة 1c هي إعادة إنتاجه وتسجيله في fixtures/ قبل أي كود إصلاح. المرحلة 1c مقفولة لحد ما الـfixture موجود.
- الاختبار يقرأ الـfixture ويؤكد إن التصنيف الحالي غلط (يفشل)، وبعد الإصلاح يبقى صح (ينجح). الاختبار مش بيعيد الاتصال بالشبكة.

----------------------------------------------------------------------
2) المعمارية — 9 وحدات
----------------------------------------------------------------------

| الوحدة | الدور | بتدمج مين |
|---|---|---|
| ProbeEngine (Kotlin رفيع) | جدولة وتجميع فقط — ممنوع يفتح سوكيت | ToolBox + AddressProbe + probes |
| snscan (Rust) | المالك الوحيد للسوكيت والبصمة والتصنيف | dnsx + CloudflareSpeedTest + iperf3/بديله + RealiTLScanner |
| AddressStore | العناوين والمرشّحين + خطة الباقة | AddressBook + AddressPool(data) + HuntRings(hosts/DB) |
| HuntBrain | عقل واحد: ترتيب + احتمالات + ذاكرة | HunterBrain + HuntOdds + HunterMemory + NumberHunt |
| HuntPlan | بناء خطة الجولة | HuntPlanner + HuntRings(selection) + RacePool + HuntMap(data) |
| HuntRunner | منفّذ جولة واحد للخلوي والواي فاي | معظم ConnectionHunter + WifiHunter(+6) |
| NetDoctor | تشخيص الحجب قبل الجولة | NetworkDoctor |
| ServerProbe | قياس من السيرفر عبر SSH، خفيف | HunterServerTools (بعد شيل nmap/nuclei) |
| Meter (v2) | أداة مراقبة يحرّكها المستخدم: Measurement + Verdict مفصولين + History + Override. **لا oracle** — شوف §3. | جديد |

2.1 قاعدة ملكية السوكيت — مفروضة في CI

snscan هو المالك الوحيد لفتح السوكيت. ProbeEngine بيملك الجدولة والتجميع
والحدود الزمنية — مش بيملك اتصال.

سكربت CI إلزامي (tools/ci_no_socket.sh)، يفشل البناء لو لقى أي من دول بره snscan:

```
grep -rnE "Socket\(|SSLContext|SSLSocket|createConnection|OkHttpClient|HttpURLConnection" \
  app/src/main/java/<probe_engine_path>/
# لازم يخرج فاضي
```

السبب: التصنيف (SSLError مقابل TimeoutError مقابل ConnectionRefused) لازم يكون من مكان واحد.

2.2 العقود

```
interface ProbeEngine {  // جدولة وتجميع فقط. ممنوع سوكيت.
    suspend fun dns(names: List<String>, resolver: Resolver): Map<String, List<IP>>
    suspend fun cf(targets: List<IP>, port: Int): List<Edge>        // Edge(ip, ms, loss)
    suspend fun tls(targets: List<IP>, sni: String, opts: TlsOpts): Map<IP, TlsResult>
    //   TlsOpts   { fragment: Boolean, ech: Boolean, clientHelloShape: Shape }
    //   TlsResult { state: Ok|SniRefused|Timeout|Reset, ms: Int, fp: Fingerprint }
    suspend fun quic(targets: List<IP>): Map<IP, Reach>
    suspend fun speed(target: IP, cfg: SpeedCfg): Mbps               // throughput فقط — مش تكلفة
}

// snscan (Rust) — نفس السطح عبر FFI: dns | cf | tls | cert | speed | udp
// حدود موحّدة: maxConcurrent = 50، timeout = 4s (قابل للتجاوز عبر cfg فقط)

interface AddressStore {
    fun candidates(net: NetId, kind: CandidateKind): List<Candidate>
    //   CandidateKind { CfEdge, Direct, UdpSni }   — UdpSni يحمل suspect=true
    fun record(net: NetId, candidate: Candidate, outcome: Outcome)
    fun ranked(net: NetId): List<Candidate>
    fun db(): HostsDb
    fun profile(net: NetId): PlanProfile
}

data class PlanProfile(
    val mcc: String,                       // "602"
    val mnc: String,                       // "02"
    val name: String,                      // "Vodafone EG"
    val unmeteredDomains: List<String>,    // مراجع معايرة مؤكدة
    val freeServices: List<String>,        // خدمات المتسامح معاها
    val verifiedAt: String,                // ISO-8601
    val notes: String?
)
// التخزين: planprofiles/<mcc>-<mnc>.json — بيانات، مش كود

interface HuntBrain {
    fun rank(net: NetId, arms: List<Arm>, ctx: Ctx): List<Scored>     // Thompson
    fun learn(net: NetId, arm: Arm, stage: Stage, ok: Boolean)
    //   Stage { Cx, Tls, Http, Tunnel, Cost }   ← خمس مراحل
    fun insight(net: NetId): String
}

// بند إلزامي: المرحلة Cost مفصولة عن Cx/Tls/Http/Tunnel. الـarm اللي بيكسب
// في الاتصال مش بالضرورة اللي بيكسب في التكلفة. learn بيتسجّل على Cost بعد
// Meter.verdict()، مش على Cx.

interface HuntPlan {
    fun round(net: NetId, mode: Mode): Plan
}

interface HuntRunner {
    fun start(ctx: Ctx, serverKey: String, mode: Mode, budget: Budget)
    fun stop()
    fun state(): State
}

data class Budget(val maxProbes: Int, val maxBytes: Long)
// افتراضي: maxProbes = 200 لكل جولة، maxBytes = 64 MiB

interface NetDoctor {
    suspend fun diagnose(): NetReport
    // NetReport { udp53: Boolean, tcp443: Boolean, icmp: Boolean,
    //             captivePortal: Boolean, latencySpikes: List<Spike>, netKind: NetKind }
}

interface ServerProbe {
    suspend fun connectScan(host: String, ports: List<Int>): List<Port>
    suspend fun measure(serverKey: String, what: What): ServerReport
}
```

2.3 Feature flags — إلزامية

كل وحدة جديدة ورا flag في `config/features.json`، الافتراضي false:

```
{ "meter.enabled": false, "probe_engine.enabled": false,
  "unified_runner.enabled": false, "snscan.v2.enabled": false }
```

- كل مرحلة بتقلب الـflag بتاعها بعد CI أخضر + اختبار على الموبايل.
- الـflag false معناها المسار القديم بالكامل (rollback بدون rebuild).
- أي باج في Meter الجديد → `meter.enabled=false`، الرجوع لسلوك ToolBox.

----------------------------------------------------------------------
3) عقد Meter — v2 (2026-12-27، بعد مراقبة Gate 0.0)
----------------------------------------------------------------------

**المبدأ:** Meter أداة **مراقبة** يحرّكها المستخدم، مش **oracle** يصدر حكم.
النسخة v1 (oracle) اتسقطت بعد تجربة v2.99.80: TrafficStats عدّ تنزيل الدومين
الـ"مجاني" على موبايل علي (freeDelta=309KB لـdownload=1.1MB). القياس وحده
لا يميّز zero-rated من billed، فلا يصح يصدر verdict لوحده.

v2 تفصل بين 3 حاجات كانت ملخبطة في v1:

| الحاجة | التعريف | السلطة |
|---|---|---|
| **Measurement** | قياس خام (methodology + raw values + timestamp) | Meter بتعمله |
| **Verdict** | تفسير (Unmetered/Metered/Unknown/UserVerified) | Algorithm أو User |
| **History** | كل الـmeasurements محفوظة، قابلة للتصدير | Meter بتخزنها |

كل Measurement مُسجّلة تلقائياً. لا يُفرز verdict في الهواء، ولا يُرمى
measurement بدون إجابة. User override لها الأولوية على Algorithm دايماً.

3.1 الأنواع

```kotlin
data class Measurement(
    val id: String,                    // UUID
    val timestamp: String,             // ISO-8601
    val candidate: Candidate,
    val methodology: Methodology,
    val netKind: NetKind,
    val raw: Map<String, Long>,        // methodology-specific values
    val verdict: Verdict,              // Unmetered | Metered | Unknown | UserVerified
    val verdictSource: VerdictSource,  // Algorithm | User
    val confidence: Double,            // 0.0 .. 1.0
    val notes: String?,
    val userOverride: UserOverride?    // if verdictSource == User
)

enum class Verdict { Unmetered, Metered, Unknown, UserVerified }
enum class VerdictSource { Algorithm, User }

enum class Methodology {
    KERNEL_BYTES,         // TrafficStats delta — v1's approach. غير كافٍ لوحده.
    BILLING_MANUAL,       // المستخدم يدخل باقة قبل/بعد. الـground truth.
    REACHABILITY_ONLY     // بس هل الـURL بيرد؟ لا يقيس تكلفة. مفيد لـfailover.
}

data class UserOverride(
    val reason: String,
    val by: String,       // اسم/معرّف
    val at: String        // ISO-8601
)

data class MeterConfig(
    val flushSeconds: Int = 8,
    val noiseWindowSeconds: Int = 30,
    val noiseThresholdBytes: Long = 30_000,
    val unmeteredHighConfidenceBytes: Long = 20_000,
    val unmeteredLowConfidenceBytes: Long = 50_000,
    val meteredThresholdBytes: Long = 100_000,
    val retryOnceAfterSeconds: Int = 20,
    val downloadTargetBytes: Long = 1_100_000,
    val cacheDisabled: Boolean = true,
    val freeRefUrl: String? = null,     // null = مش معدّل
    val meteredRefUrl: String? = null
)

data class MeasurementFilter(
    val methodology: Methodology? = null,
    val verdict: Verdict? = null,
    val since: String? = null,          // ISO-8601
    val netKind: NetKind? = null,
    val candidate: Candidate? = null
)

data class SyntheticInput(
    val raw: Map<String, Long>,
    val netKind: NetKind
)

data class MeterState(
    val methodology: Methodology,
    val config: MeterConfig,
    val measurementCount: Int,
    val lastMeasurementAt: String?,
    val enabled: Boolean
)
```

3.2 الـInterface

```kotlin
interface Meter {

    // --- Config (المستخدم بيدير) ---
    fun configure(cfg: MeterConfig)
    fun config(): MeterConfig
    fun resetConfig(): MeterConfig

    // --- References (المستخدم بيدير) ---
    fun setFreeRef(url: String)
    fun setMeteredRef(url: String)

    // --- Methodology (المستخدم بيدير) ---
    fun setMethodology(m: Methodology)
    fun availableMethodologies(): List<Methodology>

    // --- Measurement (المستخدم بيبدأ) ---
    suspend fun measure(candidate: Candidate): Measurement
    suspend fun measureNow(candidate: Candidate, m: Methodology): Measurement

    // --- History (المستخدم بيقرأ ويصدّر) ---
    fun measurements(filter: MeasurementFilter): List<Measurement>
    fun exportMeasurements(): String      // JSON
    fun importMeasurements(json: String)

    // --- Override (المستخدم بيقرر) ---
    fun overrideVerdict(id: String, v: Verdict, reason: String, by: String)
    fun clearOverride(id: String)

    // --- Simulation (المستخدم بيختبر منطق offline) ---
    fun simulate(candidate: Candidate, m: Methodology, synthetic: SyntheticInput): Measurement

    // --- Transparency (المستخدم بيراقب) ---
    fun state(): MeterState
    fun counters(): Map<String, Long>
}
```

3.3 Methodologies — بالتفصيل

**KERNEL_BYTES** — v1's approach. بتعمل:
1. iface + net_kind gate
2. noise window (configurable)
3. تنزيل `freeRefUrl` إلى `downloadTargetBytes`
4. settle `flushSeconds`
5. delta لـTrafficStats.getMobileRxBytes()
6. Algorithm verdict طبقاً لجدول العتبات في `MeterConfig`

**تحذير إلزامي:** KERNEL_BYTES وحدها لا تميّز zero-rated من billed على الأجهزة
اللي TrafficStats فيها لا يحترم zero-rating. لازم تأكيد من BILLING_MANUAL
على نفس الـnet/candidate قبل الاعتماد عليها.

**BILLING_MANUAL** — ground truth. بتعمل:
1. المستخدم يفتح إعدادات الباقة قبل القياس ويسجّل الرصيد
2. Meter بتسأل: "دخل الرصيد الحالي قبل التجربة" — المستخدم بيحطه
3. قياس عبر الـcandidate (download، أو استخدام فعلي لفترة زمنية)
4. المستخدم يفتح إعدادات الباقة بعد القياس ويسجّل الرصيد
5. `raw["billing.before"]`, `raw["billing.after"]`, `raw["billing.delta"]`
6. Algorithm verdict: delta == 0 → Unmetered, delta > 0 → Metered

**REACHABILITY_ONLY** — فحص اتصال بدون قياس. بتعمل:
1. HEAD/GET لـURL
2. `raw["http_code"]`, `raw["response_ms"]`
3. verdict = Unknown دايماً (لا تقيس تكلفة)
4. مفيد لـfailover: هل الـURL شغّال النهارده؟

3.4 جدار net_kind (نفس v1)

| الحالة | KERNEL_BYTES | BILLING_MANUAL | REACHABILITY_ONLY |
|---|---|---|---|
| Cellular | قياس عادي | قياس عادي | قياس عادي |
| Wifi | Unknown دايماً | غير متاحة (مفيش مشغل) | قياس عادي |
| Other (tethering) | Unknown | غير متاحة | قياس عادي |
| VPN شغّال | Unknown | غير متاحة | قياس عادي (ممكن) |
| مفيش iface | Unknown | غير متاحة | Unknown |

3.5 قواعد Verdict

- **ممنوع hidden state.** كل Measurement بترجع للـcaller وتتحفظ في History في نفس الوقت.
- **verdictSource لازم تكون محددة.** Algorithm verdict مختلف عن User verdict ولازم يتميّزوا.
- **UserVerified له الأولوية.** لو فيه override، يُستخدم. clearOverride() بيرجّع Algorithm.
- **مع عدم توفر BILLING_MANUAL:** KERNEL_BYTES بترجع verdict=Unknown، والـmeasurement
  بتتحفظ بالـraw values. **ممنوع تلفيق verdict.**
- **meter.enabled=false flag لسه بيحكم الموديول.** قبل 1a، الـflag false؛ Meter
  موجود بس لـdebug/testing.

3.6 1a — متى تُفتح

المرحلة 1a (دمج Meter في `HuntBrain.learn` على Cost stage) **تفضل مقفولة** لحد:

1. **BILLING_MANUAL measurement واحد على الأقل** على شبكة علي يؤكد نتيجة KERNEL_BYTES.
   يعني: نقيس نفس الـcandidate بالطريقتين، ولو الـverdict اتفق → KERNEL_BYTES بتستحق
   تدخل الـlearn loop. لو اختلف → لازم rethink تاني قبل 1a.
2. **أو موافقة صريحة من علي** على استخدام methodology تاني (زي REACHABILITY_ONLY)
   كمدخل لـHuntBrain.learn بدون verdict نهائي.

### ما يُحذف من v1

- ~~`Cost` data class~~ → اتبدل بـ`Measurement`
- ~~`CostState` enum~~ → اتبدل بـ`Verdict` (مع إضافة UserVerified)
- ~~`calibrate()` و `CalibrationRequired`~~ → مش موجودين. v2 بتسمح measurement بدون معايرة
  (verdict=Unknown confidence=0 مع raw values)
- ~~planprofiles/<mcc>-<mnc>.json كـschema ثابت~~ → بقت `exportMeasurements()` + History
  JSON، المستخدم بيختار يعمل export لأي subset. Schema قابل للتطور.
- ~~`verdict()` بترمي exceptions~~ → `measure()` ترجع دايماً Measurement، verdict داخلها

----------------------------------------------------------------------
4) الأدوات
----------------------------------------------------------------------

| يتشال | يتحط بدله |
|---|---|
| dnsx (.so) | snscan dns (DoH/DoT) |
| CloudflareSpeedTest (.so) | snscan cf |
| iperf3 (.so) | snscan speed — أو يفضل iperf3 لو رقمه مش هيتطابق؛ القرار: سيب iperf3 لحد ما snscan speed يثبت تطابق رقمه في اختبارين متتاليين، وبعدها شيله |
| RealiTLScanner (asset) | snscan tls/cert |
| nmap + nuclei (السيرفر) | ServerProbe.connectScan — ~٣٠ سطر Python |

- موقع المسح: حصر حواف Cloudflare والاختبارات الثقيلة على السيرفر في مصر أو من الموبايل جوّه الشبكة — مش من VPS بره (تسامح المشغل خاصية شبكته).
- ServerProbe.connectScan: سكربت TCP connect صريح — `ss` مش بيفحص بورتات على هدف خارجي.

----------------------------------------------------------------------
5) القاموس — ملزم للكود والوثائق
----------------------------------------------------------------------

| ما يتكتبش | يكتب إيه |
|---|---|
| bug host | Route Candidate / مرشّح مسار |
| zero-rating / نت مجاني | unmetered / غير محتسب |
| bypass | transport compatibility / توافق النقل |
| DPI | Traffic Classification (TC) |
| spoof | override / تخطي الهيدر |
| red team | field diagnostics |
| hunting | route discovery / استكشاف مسارات |
| mass scan | edge survey / حصر الحواف |
| Geneva | Transport Profile Lab |
| exploit / attack / vuln | probe / استعلام / reachability profile |

تطبيق تدريجي: القاموس يُطبّق فوراً على كل الكود والمستندات الجديدة. الكود
القديم يُحدَّث مع المراحل. إعادة تسمية الحزمة (`com.redteam`) خطوة مستقلة بعد
استقرار المعمارية، ومش جزء من الخطة دي.

----------------------------------------------------------------------
6) المراحل — بالترتيب، كل واحدة CI أخضر مستقل
----------------------------------------------------------------------

| # | المحتوى | معيار الإغلاق |
|---|---|---|
| 0.0 | ~~تجربة تأكيد مرجع المعايرة (v1)~~ → **INCONCLUSIVE** (v2.99.80، freeDelta=309KB > threshold)؛ Meter v1 oracle سقطت، v2 observation تحل محلها | ✅ مُغلقة بـINCONCLUSIVE؛ problems.md #148 |
| 0.1 | fixtures #30/#69 من problems.md | الملفان موجودان في `fixtures/` |
| 0.2 | golden classification tests: مدخل خام → bucket | الاختبارات تمر على السلوك الحالي؛ التصنيف مجمّد |
| 1a | Meter v2 observation داخل الكود الحالي (بدون ProbeEngine) — يشوف ToolBox و ConnectionHunter | **مقفولة** لحد ما BILLING_MANUAL measurement واحد يؤكد KERNEL_BYTES على شبكة علي (شوف §3.6)، أو موافقة صريحة من علي على methodology تانية. `measure()` بترجع Measurement دايماً، verdictSource محدد، history بيتخزن. |
| 1b | ProbeEngine + توسعة snscan؛ شيل الـ.so (عدا iperf3 حسب القرار)؛ CI grep السوكيت | الحجم نزل؛ كل الاستعلامات من snscan؛ الـgrep فاضي |
| 1c | إصلاح #30 و #69 | اختبارات الـfixture كانت حمراء وبقت خضراء |
| 2 | دمج العقل في HuntBrain + AddressStore | learn بيتعلم على Cost (Measurement verdict) بس لو verdictSource=UserVerified أو algorithm_confidence > حد معيّن؛ النسخ الأربعة القديمة اتقاعدت |
| 3 | HuntRunner واحد بشرط net_kind؛ تقاعد WifiHunter(+6)؛ تقليص ConnectionHunter | واي فاي → Unknown دايماً؛ السلوك الخلوي زي قبل |
| 4 | بصمة TLS حديثة (JA3/JA4/uTLS) + ECH + Transport Profile Lab + ServerProbe.connectScan؛ شيل nmap/nuclei | السيرفر نضيف؛ بصمة الـClientHello واقعية |
| 5 | تجميع الواجهة (HuntScreen + HuntMapPanel + ToolList + DoctorScreen) + R8 | حجم التطبيق أقل، الـUI موحّدة |

قاعدة: ما تبدأش مرحلة قبل اللي قبلها مقفول. لو حصل بلوك، سجّله في problems.md ووقف.

----------------------------------------------------------------------
7) المخاطر والضمانات
----------------------------------------------------------------------

- أكبر خطر: كسر سلوك شغال. الضمان: CI أخضر كل مرحلة + كل مرحلة لوحدها + feature flag.
- golden للتصنيف مش للنتائج — تجميد النتائج = تجميد البَجات (#30/#69). الاختبارات بتجمّد التحويل (مدخل → bucket).
- `udp-sni` `suspect: true` ومش في الترتيب الافتراضي — #30 موثّق إنه قياس غلط.
- learn على Cost كمرحلة خامسة مستقلة، مش على Cx. v2 Measurement verdict بيُستخدم، مش Cost oracle.
- PlanProfile محلي في AddressStore؛ التصدير YAML فقط. `.hcc` و `.ntt` مؤجّلين.
- `com.redteam` خارج الخطة.
- كل قرار schema مش موجود هنا → اسأل. ما تخترعش أسماء حقول.

----------------------------------------------------------------------
8) الإضافات
----------------------------------------------------------------------

- jitter + backoff كـ«مواطنة شبكية»: فاصل عشوائي 0.5–2s بين الاتصالات، احترام Retry-After عند 429، حد أقصى ٥٠ اتصال متزامن، timeout 4s.
- إعادة اختبار يومي مع decay: `first_seen`، `last_alive`، `last_unmetered`؛ الأولوية تضمُر بعد الصمت.
- صفر تيليمتري — لا إرسال خارجي غير استعلامات القياس نفسها.
- schema الـYAML (تصدير ملف تعريف مسار واحد):

```yaml
route:
  host: "104.17.148.22"
  port: 443
  sni: "www.speedtest.net"
  transport: "tcp"          # tcp | quic
  tls:
    version: "1.3"
    fingerprint: "chrome"   # ja3 profile أو "none"
    fragment: false
    ech: false
  cost:
    state: "unmetered"      # unmetered | metered | unknown
    confidence: 0.95
    verified_at: "2026-12-27T00:00:00Z"
  notes: ""
```

----------------------------------------------------------------------
9) قايمة الأخطاء المعروفة اللي لازم تتغطى
----------------------------------------------------------------------

| خطأ | يعني إيه | التعامل |
|---|---|---|
| MeterCounterUnavailable | TrafficStats لا يرد (iface مفقود / UNSUPPORTED) | `measure()` بترجع Measurement بـverdict=Unknown + raw["counter.available"]=0 |
| SocketViolation | سوكيت بره snscan | يفشل CI |
| SuspectCandidate | udp-sni | خارج الترتيب الافتراضي |
| BudgetExceeded | تخطّي maxProbes/maxBytes | يوقف الجولة |
| UnmeteredAmbiguous | KERNEL_BYTES delta في الـzone الملتبسة (50KB–100KB) | Measurement بـverdict=Unknown، retry مرة واحدة بعد `retryOnceAfterSeconds` |

لاحظ: **CalibrationRequired اتشالت** (كانت من v1). v2 تسمح measurement بدون معايرة — verdict=Unknown confidence=0 مع raw values.

----------------------------------------------------------------------

Stage 0.0 **مُغلقة بـINCONCLUSIVE** (2026-12-27، v2.99.80). الـnext: 1a بعد BILLING_MANUAL confirmation أو موافقة صريحة على methodology تاني. شوف §3.6 و problems.md #148.
