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
| Meter | قياس الاستهلاك والحكم بالتكلفة | جديد |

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
3) عقد Meter — تفصيلي
----------------------------------------------------------------------

```
enum class CostState { Unmetered, Metered, Unknown }

data class Cost(
    val state: CostState,
    val confidence: Double,        // 0.0 .. 1.0
    val rawDelta: Bytes,           // القراءة قبل القياس
    val routeDelta: Bytes          // الاستهلاك أثناء القياس عبر المسار
)

interface Meter {
    suspend fun iface(): NetIface?               // null = مفيش واجهة خلية نشطة
    suspend fun kind(iface: NetIface): NetKind   // Cellular | Wifi | Other
    suspend fun baseline(iface: NetIface): Bytes
    suspend fun delta(iface: NetIface, since: Bytes): Bytes
    suspend fun calibrate(): Calibration         // إلزامي قبل أول جولة
    suspend fun verdict(candidate: Candidate, route: Route): Cost
}
```

`verdict` يرمي `CalibrationRequired` لو المعايرة مش موجودة/منتهية — مش يرجّع Unknown بصمت.

3.1 بروتوكول القياس

1. `rx0 = baseline(iface)` — من `/sys/class/net/<iface>/statistics/rx_bytes` (أو TrafficStats في APK).
2. تنزيل ١ MiB عبر المسار المرشّح (route.tunnel لو تونيل، أو الـcandidate مباشرة) — مش ١٠٠ كيلو.
3. انتظار ٨ ثواني (meter flush).
4. `rx1 = baseline(iface)`، `routeDelta = rx1 - rx0`.
5. الحكم:

| routeDelta | state | confidence |
|---|---|---|
| < 20 KB | Unmetered | 0.95 |
| 20 KB – 50 KB | Unmetered | 0.80 |
| 50 KB – 100 KB | Unknown → إعادة محاولة واحدة بعد 20s | 0.30 |
| > 100 KB | Metered | 0.80 |
| سالب / reset | Unknown | 0.0 |

- المحاولة التانية لو لسه Unknown → Unknown نهائي (confidence 0.0).
- كل الدوال (baseline, delta) بتقرأ عدّاد الجهاز فقط — ممنوع أي نداء شبكي جواها.

3.2 جدار net_kind

| الحالة | الحكم | السبب |
|---|---|---|
| Cellular | قياس طبيعي | فيه عدّاد باقة المشغل |
| Wifi | Unknown دايماً | مفيش عدّاد مشغل؛ delta هتكون صفر/اعتباطية |
| Other (USB tethering) | Unknown | الـiface مش بتاع المشغل |
| VPN شغّال | Unknown | الـVPN بيخلط الحركة |
| مفيش iface | Unknown | مفيش قياس ممكن |
| delta سالب | Unknown | meter reset / rollover |

3.3 المعايرة (calibrate())

- إلزامية قبل أول جولة. `verdict()` يرمي `CalibrationRequired` لو مفيش معايرة صالحة.
- مرجع غير محتسب: `web.vodafone.com.eg` — لسه محتاج تأكيد تجريبي قبل المرحلة 1a (انظر 3.4).
- مرجع محتسب: `example.com` (أو أي دومين مؤكد محتسب على الشبكة الحالية).
- العتبة per-device + per-net.
- كاش ٣٠ يوم لكل شبكة؛ `--recalibrate` يفرض.
- تحذير: المعايرة لازم تتم وVPN/HTTP Custom مقفولين وعلى بيانات خلوية.
- ناتج المعايرة يتخزن في `planprofiles/<mcc>-<mnc>.json` — يحدّث `unmeteredDomains` و `verifiedAt`.

3.4 بوابة 0.0 — تأكيد المرجع قبل أي كود

قبل المرحلة 1a، لازم تجربة موثّقة على Termux:

- على بيانات خلوية، VPN مقفول.
- `rx0` → تنزيل ١ MiB من `web.vodafone.com.eg` → انتظار ٨s → `rx1`.
- النتيجة المطلوبة: `routeDelta < 50 KB` → المرجع مؤكد، يتكتب في `planprofiles/602-02.json` مع `verifiedAt`.
- لو فشل: جرّب `www.vodafone.com.eg` ثم أي دومين داخل نطاق المشغل. لو كلهم فشلوا → المرحلة 1a متوقف. ارفع تقرير في problems.md قبل أي كود.
- ملاحظة من problems.md #4: `web.vodafone.com.eg` اتسجّل إنه فشل كـSNI لـVLESS — الاستخدام هنا مختلف (مرجع HTTP مش SNI)، بس التأكيد مطلوب.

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
| 0.0 | تجربة تأكيد مرجع المعايرة (3.4) | نتيجة موثّقة في `planprofiles/602-02.json` — أو البلوك |
| 0.1 | fixtures #30/#69 من problems.md | الملفان موجودان في `fixtures/` |
| 0.2 | golden classification tests: مدخل خام → bucket | الاختبارات تمر على السلوك الحالي؛ التصنيف مجمّد |
| 1a | Meter فقط جوه الكود الحالي (بدون ProbeEngine) — يشوف ToolBox و ConnectionHunter | `verdict()` يرجّع Unmetered على المرجع، Metered على example.com، Unknown على wifi، ويرمي `CalibrationRequired` قبل المعايرة |
| 1b | ProbeEngine + توسعة snscan؛ شيل الـ.so (عدا iperf3 حسب القرار)؛ CI grep السوكيت | الحجم نزل؛ كل الاستعلامات من snscan؛ الـgrep فاضي |
| 1c | إصلاح #30 و #69 | اختبارات الـfixture كانت حمراء وبقت خضراء |
| 2 | دمج العقل في HuntBrain + AddressStore | learn بيتعلم على Cost؛ النسخ الأربعة القديمة اتقاعدت |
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
- learn على Cost كمرحلة خامسة مستقلة، مش على Cx.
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
| CalibrationRequired | `verdict()` قبل معايرة صالحة | يرمي، مش يرجّع Unknown |
| MeterUnavailable | مفيش iface/عدّاد مقروء | Unknown + سطر في اللوج |
| SocketViolation | سوكيت بره snscan | يفشل CI |
| SuspectCandidate | udp-sni | خارج الترتيب الافتراضي |
| BudgetExceeded | تخطّي maxProbes/maxBytes | يوقف الجولة |

----------------------------------------------------------------------

ابدأ بـ0.0. ابعتلي ناتج `planprofiles/602-02.json` أو تقرير البلوك في `problems.md` قبل أي كود.
