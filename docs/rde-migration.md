# RDE — خطة الترحيل التفصيلية

> **2.99.91 (problems.md #171، علي: «كلهم»):** اتشالت المراحل 4 (MASQUE وTransport Profile Lab وECH) و4.5 (Rendezvous) و5 (Multipath وتحديث الملفات) من الكود ومن `features.json`، لأنها ماكانتش موصّلة. فاضل 1–3 (القياس والعقل والذاكرة والمنفّذ). اللي مكتوب تحت عنهم للتاريخ بس.

> المصدر الأساسي: `docs/redesign.md` (معتمد 2026-12-27). الملف ده بيترجم كل
> مرحلة لخطوات تنفيذ ملف-بملف مع معيار قبول واضح. أي تناقض بين الملفين، redesign.md
> هو المرجع.

## الوضع الحالي للـfiles

```
app/src/main/java/com/redteam/snitunnel/
├── net/                                     (الشغل الحالي — ~45 ملف)
│   ├── ToolBox.kt (240 سطر)                 → سيتجزّأ في 1b
│   ├── AddressProbe.kt (120)                → سيتجزّأ في 1b
│   ├── AddressPool.kt (302)                 → data part يروح AddressStore
│   ├── HunterBrain.kt + HuntOdds.kt +
│   │   HunterMemory.kt + NumberHunt.kt      → يتوحّدوا في HuntBrain (Phase 2)
│   ├── ConnectionHunter.kt (~2300)          → يتقلّص في Phase 3
│   ├── WifiHunter.kt + 6 ملفات واي فاي      → تتقاعد في Phase 3
│   └── ...
└── rde/                                     (جديد — RDE)
    ├── fixtures/                            (0.1 ✅، tests في app/src/test)
    └── probe/
        └── ProbeEngine.kt                   (1b.1 ✅ — contract بس)
```

## المراحل الفرعية لـ1b

**1b.1 — contract + CI gate [✅ 2026-12-27]**
- `rde/probe/ProbeEngine.kt` interface + stub `NotYetWiredProbeEngine`.
- `tools/ci_no_socket.sh` + wire في `.github/workflows/build.yml`.
- فرع `route-diagnostics-engine` اتضاف لـbranches في build workflow.

**1b.2 — SnscanProbeEngine implementation**
- `rde/probe/SnscanProbeEngine.kt` بينادي `libsnscan.so`.
- الـ`.so` call عبر JNI binding (أو subprocess مؤقتاً لحد ما JNI bindings تبقى).
- snscan بيضاف فيها `dns`, `cf`, `tls`, `quic`, `speed` commands لو ناقصة.
- Unit test بـfake snscan subprocess.

**1b.3 — ToolBox migration**
- كل caller للـ`ToolBox.dns()` يتنقل لـ`ProbeEngine.dns()`.
- حذف `ToolBox.dns()` بعد كل الـcallers.
- feature flag: `probe_engine.enabled=true` في `config/features.json`.

**1b.4 — AddressProbe migration**
- نفس النمط لـAddressProbe.

**1b.5 — مراجعة حجم الحزمة**
- مراجعة 2026-12-27 على فرع RDE: أُزيلت `libdnsx.so` و`libcfst.so` من البناء في 2.78.0 (48117ba). لا توجد مكتبتان لحذفهما مرة أخرى.
- `libiperf3.so` يفضل طبقاً لـ`docs/redesign.md §4` لحد ما `snscan speed` يطابق في اختبارين متتاليين.
- تقدير التوفير السابق (15 ميغابايت) غير مثبت. يلزم قياس حزمتين لنفس المعمارية ونمط البناء قبل نسبة أي فرق إلى الترحيل.

## المراحل الفرعية لـ2 (دمج العقل)

**2.1 — HuntBrain interface** في `rde/brain/HuntBrain.kt`
- `rank(net, arms, ctx)` ← `HunterBrain.sample()`
- `learn(net, arm, stage, ok)` ← ناجح من `HunterBrain.update()` + `HuntOdds.record()`
- stages: `Cx, Tls, Http, Tunnel` — مفيش تعلّم على حساب الباقة (#169).

**2.2 — AddressStore interface** في `rde/store/AddressStore.kt`
- `candidates(net, kind)` ← `AddressPool.candidatesFor()`
- `record(net, candidate, outcome)` ← `AddressBook.upsert()`
- `ranked(net)` ← `HuntRings.sortedCandidates()`
- `db()` ← `HuntRings.hostsDb()`
- `profile(net)` ← جديد في Phase 1a (حالياً null).

**2.3 — Migration**
- `HunterBrain`, `HuntOdds`, `HunterMemory`, `NumberHunt` تصبح delegates للـHuntBrain الواحد.
- بعد كل الـcallers يتنقلوا، الـ4 ملفات القديمة تتشال.
- Unit tests بتتنقل.

## المراحل الفرعية لـ3 (HuntRunner واحد)

**3.1 — HuntRunner interface** في `rde/runner/HuntRunner.kt`
- `start(ctx, serverKey, mode, budget)` + `stop()` + `state()`.
- net_kind (Wi-Fi أو بيانات الجوال) بيحدد السلوك.

**3.2 — ConnectionHunter shrink**
- 2300 سطر يتقلّصوا لـ~500 بنقل الـlogic لـHuntBrain + ProbeEngine + HuntPlan.

**3.3 — WifiHunter retirement**
- WifiHunter + 6 ملفات يبقوا thin shims فوق HuntRunner، وبعدين يتشالوا.

## المراحل الفرعية لـ4 (TLS حديث + ECH + MASQUE)

**4.1 — JA4/JA4H/uTLS fingerprinting**
- `snscan tls` بيتوسّع يسمح بـclientHelloShape من `Shape.Chrome|Firefox|Safari|Raw`.

**4.2 — ECH integration**
- `TlsOpts.ech=true` بيفعّل ECH في snscan via rustls-ech.
- شاشة في المختبر: «ECH probe» بتختبر لو ECH بيعدّي على الشبكة الحالية.

**4.3 — MASQUE transport (إضافة من خطة Claude الأصلية)**
- ملف جديد `app/src/main/java/com/redteam/snitunnel/net/masque/MasqueBridge.kt`.
- بيستخدم quinn-rs عبر `libmasque.so` native binary في `native/masque/`.
- CONNECT-UDP على HTTP/3 (RFC 9298) لـsnitunnel.site.
- يضاف كـtransport في AddressStore مع `transport_id="masque"`.
- feature flag: `masque.enabled=false` لحد ما يتختبر على الخادم.

**4.4 — Transport Profile Lab**
- شاشة في المختبر بتسمح بتعديل `TlsOpts` (fragment, ech, shape) وتجربتها.
- حفظ profiles ناجحة في AddressStore كـUserProfile.

**4.5 — ServerProbe.connectScan**
- بديل لـnmap/nuclei: Python script صغير ينطلق من السيرفر عبر SSH.

## المراحل الفرعية لـ4.5 (Rendezvous Mesh — إضافة من خطة Claude الأصلية)

**4.5.1 — Rendezvous interface** في `rde/rendezvous/Rendezvous.kt`
- `discover(): List<EndpointRecord>` بيرجع endpoints موقّعة Ed25519.
- 4 sources: DoH3 TXT، Nostr relay، WebTransport DHT، GitHub Gist.

**4.5.2 — Signing infrastructure**
- `update-channel/sign.sh` على الماك بيوقّع envelopes بـMinisign.
- Public key مثبّت في الـapp (`rendezvous/TrustedKey.kt`).
- redesign.md §7: «صفر تيليمتري» ← الـrendezvous مش بيبعت أي شيء.

## المراحل الفرعية لـ5 (UI + R8 + Multipath + Signed Updates)

**5.1 — UI consolidation**
- HuntScreen + HuntMapPanel + ToolList + DoctorScreen يتوحّدوا تحت `ui/rde/`.
- الـcamouflage palette اللي علي اختارها في #143 بتفضل.

**5.2 — R8 shrinking**
- feature flag باسم `rde_runner.enabled=true` يسمح بحذف الكود القديم.

**5.3 — Multipath Dispatcher (إضافة من خطة Claude الأصلية)**
- `rde/dispatcher/MultipathDispatcher.kt` بيفتح top-K transports بالتوازي.
- MPTCP-style scheduler على طبقة الـapp.
- latency-sensitive flows (SSH, WebSocket) → أقل RTT.
- feature flag: `multipath.enabled=false`.

**5.4 — Signed Update Channel (إضافة من خطة Claude الأصلية)**
- `rde/updates/ProfileUpdates.kt` بيجيب تحديثات للـtransport profiles (SNIs, shapes, endpoints) منفصلة عن الـAPK.
- Updates موقّعة بـMinisign + مسجّلة في sigstore transparency log.
- Updates بتدخل بدون Google Play review cycle.

## معايير الـacceptance

| مرحلة | معيار قبول | طريقة التحقق |
|---|---|---|
| 1b | الهدف الأصلي لتقليل الحجم ~15 ميغابايت غير مثبت (انظر 1b.5)، وفحص ضوابط الاتصال مطلوب | مقارنة حجم الحزمة ومحتوياتها + `tools/ci_no_socket.sh` |
| 1c | fixtures/*.raw اتحدّث بـraw من جهاز علي | header `captured_at` ≠ pending_reproduction |
| 2 | `HunterBrain.kt` + 3 ملفات تاني متشالوا | `git rm` + tests passing |
| 3 | `ConnectionHunter.kt` ≤ 500 سطر، `WifiHunter.kt` اتشال | `wc -l` + tests |
| 4 | MASQUE handshake success في معمل، ECH probe UI | lab test + screenshot |
| 4.5 | Rendezvous discover() بيرجع endpoints من ≥2 sources | integration test |
| 5 | Multipath K=2 شغّال، signed update yolo test ناجح | lab + manual |

## القاموس (مُطبّق بالتدريج)

- bypass → **transport compatibility / توافق النقل**
- DPI → **Traffic Classification (TC)**
- hunting / الصيّاد → **route discovery / مستكشف المسارات**
- Geneva → **Transport Profile Lab**
- red team → **field diagnostics / تشخيص ميداني**
- الرقيب → **جهاز الحجب / مكان الحجب**

التعريفات الكاملة ونطاق المشروع في `CLAUDE.md`.

الكود الجديد في `rde/` بيستعمل القاموس الجديد من اليوم الأول. الكود القديم في
`net/` يُحدَّث مع مراحل الترحيل.
