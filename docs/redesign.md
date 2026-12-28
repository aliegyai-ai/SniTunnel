اقرأ المستند ده كله قبل أي كود. نفّذ المراحل بالترتيب، مرحلة واحدة في كل مرة،
وما تبدأش مرحلة قبل ما CI يبقى أخضر واللي قبلها مقفول. أي قرار schema مش
موجود هنا → اسأل قبل ما تخترع. ما تخترعش أسماء حقول. القاموس في القسم 5 ملزم.
كل مرحلة تحدّث HANDOFF.md و problems.md في نفس الـcommit.

======================================================================
خطة إعادة هيكلة مستكشف المسارات — محرك تشخيص المسارات (Route Diagnostics Engine)
======================================================================

الحالة: معتمدة للتنفيذ. النسخة دي تحلّ محل أي مسودة سابقة.
الإطار: الأداة محرك تشخيص جودة اتصال وترشيد استهلاك بيانات. تقيس من جهاز
المستخدم: أي مسار متاح، بسرعة كم، وهل الحركة على المسار ده بتُحسب من باقة
المشغل ولا لأ. كل الاستعلامات TCP/TLS عادية؛ القياس من عدّاد الجهاز نفسه.
صفر تيليمتري — كل البيانات محلية على الجهاز.

----------------------------------------------------------------------
0) الإطار والهدف
----------------------------------------------------------------------

مستكشف المسارات أداة تشخيص مسارات وترشيد باقة: بتجاوب على سؤالين بالترتيب —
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
| snscan (Rust) | المالك الوحيد للسوكيت والبصمة والتصنيف | dnsx + CloudflareSpeedTest + iperf3/بديله |
| AddressStore | العناوين والمرشّحين | AddressBook + AddressPool(data) + HuntRings(hosts/DB) |
| HuntBrain | عقل واحد: ترتيب + احتمالات + ذاكرة | HunterBrain + HuntOdds + HunterMemory + NumberHunt |
| HuntPlan | بناء خطة الجولة | HuntPlanner + HuntRings(selection) + RacePool + HuntMap(data) |
| HuntRunner | منفّذ جولة واحد للخلوي والواي فاي | معظم ConnectionHunter + WifiHunter(+6) |
| NetDoctor | تشخيص الحجب قبل الجولة | NetworkDoctor |
| ServerProbe | قياس صحة سيرفر علي نفسه عبر SSH، خفيف | جزء صحة السيرفر في HunterTools |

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
}

interface HuntBrain {
    fun rank(net: NetId, arms: List<Arm>, ctx: Ctx): List<Scored>     // Thompson
    fun learn(net: NetId, arm: Arm, stage: Stage, ok: Boolean)
    //   Stage { Cx, Tls, Http, Tunnel }   ← أربع مراحل
    fun insight(net: NetId): String
}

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
{ "probe_engine.enabled": false,
  "unified_runner.enabled": false, "snscan.v2.enabled": false }
```

- كل مرحلة بتقلب الـflag بتاعها بعد CI أخضر + اختبار على الموبايل.
- الـflag false معناها المسار القديم بالكامل (rollback بدون rebuild).
- أي باج في وحدة جديدة → الـflag بتاعها false، والرجوع للسلوك القديم.

----------------------------------------------------------------------
3) Meter — اتشال (2026-12-28، problems.md #169)
----------------------------------------------------------------------

وحدة Meter (القياس هل الحركة اتحسبت من الباقة ولا لأ) وبوابة المعايرة اتشالوا من التطبيق والتصميم بقرار علي.
هدف المشروع إن الاتصال بسيرفره يفتح ويفضل ثابت وسريع، مش قياس أو تقليل حساب الباقة.
العقل (HuntBrain) بيتعلّم على نجاح الاتصال وثباته وسرعته بس (Cx/Tls/Http/Tunnel)، ومفيش مرحلة Cost.
استهلاك البيانات بيظهر في «مراقب البيانات» زي أي عدّاد استهلاك عادي.

----------------------------------------------------------------------
4) الأدوات
----------------------------------------------------------------------

| يتشال | يتحط بدله |
|---|---|
| dnsx (.so) | snscan dns (DoH/DoT) |
| CloudflareSpeedTest (.so) | snscan cf |
| iperf3 (.so) | snscan speed — أو يفضل iperf3 لو رقمه مش هيتطابق؛ القرار: سيب iperf3 لحد ما snscan speed يثبت تطابق رقمه في اختبارين متتاليين، وبعدها شيله |
| RealiTLScanner (asset) | اتشال (#169) |
| nmap + nuclei (السيرفر) | اتشالوا (#169) |

- موقع المسح: حصر حواف Cloudflare والاختبارات الثقيلة على السيرفر في مصر أو من الموبايل جوّه الشبكة — مش من VPS بره (تسامح المشغل خاصية شبكته).
- ServerProbe.connectScan: سكربت TCP connect صريح — `ss` مش بيفحص بورتات على هدف خارجي.

----------------------------------------------------------------------
5) القاموس — ملزم للكود والوثائق
----------------------------------------------------------------------

المصطلحات دي بتوصف الشغل الحقيقي بكلام دقيق، مش بتخبّي حاجة. اللي خارج نطاق المشروع (#169) مكتوب في CLAUDE.md.

| المصطلح القديم | المصطلح المستخدم | المعنى الفعلي |
|---|---|---|
| bypass | transport compatibility / توافق النقل | طريقة اتصال بسيرفر علي تشتغل على الشبكة الحالية |
| DPI | Traffic Classification (TC) | تصنيف الشبكة للحركة اللي ممكن يقفل الاتصال |
| red team | field diagnostics / تشخيص ميداني | تجارب اتصال من موبايل علي على شبكته |
| hunting / الصيّاد | route discovery / مستكشف المسارات | تجربة طرق ومنافذ وعناوين Cloudflare للوصول لسيرفر علي |
| الرقيب | جهاز الحجب / مكان الحجب | النقطة في الشبكة اللي بتقطع الاتصال |
| mass scan | edge survey / حصر عناوين Cloudflare | فحص عناوين Cloudflare العامة من شبكة علي لمعرفة اللي بيرد |
| Geneva | Transport Profile Lab | تجارب شكل حزم الاتصال بسيرفر علي |

تطبيق تدريجي: القاموس يُطبّق فوراً على كل الكود والمستندات الجديدة. الكود
القديم يُحدَّث مع المراحل. إعادة تسمية الحزمة (`com.redteam`) خطوة مستقلة بعد
استقرار المعمارية، ومش جزء من الخطة دي.

----------------------------------------------------------------------
6) المراحل — بالترتيب، كل واحدة CI أخضر مستقل
----------------------------------------------------------------------

| # | المحتوى | معيار الإغلاق |
|---|---|---|
| 0.0 | ~~بوابة المعايرة~~ | اتشالت مع Meter (#169) |
| 0.1 | fixtures #30/#69 من problems.md | الملفان موجودان في `fixtures/` |
| 0.2 | golden classification tests: مدخل خام → bucket | الاختبارات تمر على السلوك الحالي؛ التصنيف مجمّد |
| 1a | ~~Meter v2~~ | اتشالت (#169) — مفيش قياس للباقة في المشروع |
| 1b | ProbeEngine + توسعة snscan؛ شيل الـ.so (عدا iperf3 حسب القرار)؛ CI grep السوكيت | الحجم نزل؛ كل الاستعلامات من snscan؛ الـgrep فاضي |
| 1c | إصلاح #30 و #69 | اختبارات الـfixture كانت حمراء وبقت خضراء |
| 2 | دمج العقل في HuntBrain + AddressStore | learn بيتعلم على Cx/Tls/Http/Tunnel بس؛ النسخ الأربعة القديمة اتقاعدت |
| 3 | HuntRunner واحد بشرط net_kind؛ تقاعد WifiHunter(+6)؛ تقليص ConnectionHunter | السلوك الخلوي والواي فاي زي قبل |
| 4 | بصمة TLS حديثة (JA3/JA4/uTLS) + ECH + Transport Profile Lab + ServerProbe.connectScan؛ شيل nmap/nuclei | السيرفر نضيف؛ بصمة الـClientHello واقعية |
| 5 | تجميع الواجهة (HuntScreen + HuntMapPanel + ToolList + DoctorScreen) + R8 | حجم التطبيق أقل، الـUI موحّدة |

قاعدة: ما تبدأش مرحلة قبل اللي قبلها مقفول. لو حصل بلوك، سجّله في problems.md ووقف.

----------------------------------------------------------------------
7) المخاطر والضمانات
----------------------------------------------------------------------

- أكبر خطر: كسر سلوك شغال. الضمان: CI أخضر كل مرحلة + كل مرحلة لوحدها + feature flag.
- golden للتصنيف مش للنتائج — تجميد النتائج = تجميد البَجات (#30/#69). الاختبارات بتجمّد التحويل (مدخل → bucket).
- `udp-sni` `suspect: true` ومش في الترتيب الافتراضي — #30 موثّق إنه قياس غلط.
- مفيش تعلّم ولا ترتيب على حساب الباقة (#169).
- `com.redteam` خارج الخطة.
- كل قرار schema مش موجود هنا → اسأل. ما تخترعش أسماء حقول.

----------------------------------------------------------------------
8) الإضافات
----------------------------------------------------------------------

- jitter + backoff كـ«مواطنة شبكية»: فاصل عشوائي 0.5–2s بين الاتصالات، احترام Retry-After عند 429، حد أقصى ٥٠ اتصال متزامن، timeout 4s.
- إعادة اختبار يومي مع decay: `first_seen`، `last_alive`؛ الأولوية تضمُر بعد الصمت.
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
  notes: ""
```

----------------------------------------------------------------------
9) قايمة الأخطاء المعروفة اللي لازم تتغطى
----------------------------------------------------------------------

| خطأ | يعني إيه | التعامل |
|---|---|---|
| SocketViolation | سوكيت بره snscan | يفشل CI |
| SuspectCandidate | udp-sni | خارج الترتيب الافتراضي |
| BudgetExceeded | تخطّي maxProbes/maxBytes | يوقف الجولة |

----------------------------------------------------------------------

