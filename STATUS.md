# الحالة الحية — SniTunnel

> الملف ده بيتكتب **أوتوماتيك** (workflow «Status») بعد كل push وبعد كل بناء ومرة كل يوم. **ماتعدّلوش بإيدك** — عدّل `docs/HANDOFF.md` في فرع الشغل.

آخر تغيير في البيانات: **2026-12-17 13:55** (توقيت القاهرة)

## الخلاصة

- **أحدث شغل:** فرع `phase-5-ui` — نسخة **2.99.1** (versionCode 134)، آخر تعديل 2026-12-17 13:41.
  - اقرا `docs/HANDOFF.md` من الفرع ده: https://github.com/aliegyai-ai/SniTunnel/blob/phase-5-ui/docs/HANDOFF.md
- **الإصدار الرسمي** (اللي Obtainium بيشوفه افتراضياً): **v2.52.0** — اتنشر 2026-12-14 10:08.
- **أحدث نسخة تجريبية** (Pre-release): **v2.99.1-test** — 2026-12-17 13:54.
- **main:** نسخة 2.52.0، آخر تعديل 2026-12-16 10:44.
  - `phase-5-ui` قدّام main بـ 96 commit ووراه بـ 0.
- **رقم المشكلة الجاي في `docs/problems.md`:** **55** (أعلى رقم مستخدم في كل الفروع: 54).

## الفروع الشغّالة

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `phase-5-ui` | 2.99.1 (134) | 2026-12-17 13:41 | 2.99.1: Hysteria2 (Xray) parity with the original client — keepAliveP… | +96 / −0 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/50044580878) | ✅ آخر تعديل فيه توثيق |
| `main` | 2.52.0 (77) | 2026-12-16 10:44 | docs: مشكلة setup-reality رقمها 31 بدل 9 (رقم 9 في phase-5-ui واخد مف… | — | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49489203015) (لآخر commit اتبنى، مش الأخير) | ✅ آخر تعديل فيه توثيق |
| `nmap-android-try` | 2.69.0 (94) | 2026-12-15 11:54 | nmap-try: fix bionic in6 macro and static pcre | +28 / −7 | — | ✅ آخر تعديل فيه توثيق |

## فروع قديمة (مدموجة في main، أو جوه `phase-5-ui`، أو مالمسهاش حد من 5 أيام)

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `phase-4-size` | 2.61.0 (86) | 2026-12-14 18:33 | HANDOFF: حالة خطة 3.0 — المرحلة 4 وقفت عند 34 ميجا | +12 / −7 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49336294115) | ✅ آخر تعديل فيه توثيق |
| `phase-3-tls` | 2.57.0 (82) | 2026-12-14 16:02 | 2.57.0: DNSTT اتقفل وبورته UDP 53 راح لـ Hysteria2 | +5 / −7 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49303920407) | ✅ آخر تعديل فيه توثيق |
| `phase-2-hunter` | 2.55.0 (80) | 2026-12-14 11:02 | 2.55.0: حارس الاتصال + الصيّاد من زرار الاتصال | +3 / −7 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49250044599) | ⚠️ 4 تعديل من غير تحديث docs |
| `phase-1-organize` | 2.52.0 (77) | 2026-12-14 09:38 | ci: pre-release تجريبي من فروع phase-* | +0 / −7 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49236966676) | ✅ آخر تعديل فيه توثيق |
| `signing-key-secrets` | 2.50.0 (75) | 2026-12-14 06:24 | 2.50.0: مفتاح توقيع جديد من GitHub Secrets | +0 / −11 | — | ⚠️ 1 تعديل من غير تحديث docs |
| `size-slim` | 2.49.0 (73) | 2026-12-13 19:55 | 2.49.0: تصغير الحجم — arm64 بس + R8 | +0 / −13 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49143459269) | ✅ آخر تعديل فيه توثيق |
| `restore-v2.1.5` | 2.1.5 (18) | 2026-12-10 07:46 | v2.1.5: restore app after direct GitHub edits broke the build and add… | +1 / −87 | — | — |

## آخر الإصدارات

| الإصدار | النوع | اتنشر (القاهرة) |
|---|---|---|
| [v2.99.1-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.1-test) | تجريبي (Pre-release) | 2026-12-17 13:54 |
| [v2.99.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.0-test) | تجريبي (Pre-release) | 2026-12-17 12:29 |
| [v2.98.3-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.3-test) | تجريبي (Pre-release) | 2026-12-17 11:41 |
| [v2.98.2-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.2-test) | تجريبي (Pre-release) | 2026-12-17 11:08 |
| [v2.98.1-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.1-test) | تجريبي (Pre-release) | 2026-12-17 10:56 |
| [v2.98.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.0-test) | تجريبي (Pre-release) | 2026-12-17 09:38 |
| [v2.97.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.97.0-test) | تجريبي (Pre-release) | 2026-12-17 09:05 |
| [v2.96.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.96.0-test) | تجريبي (Pre-release) | 2026-12-17 08:49 |

## آخر التعديلات على `phase-5-ui`

- 2026-12-17 13:41 · `15d6dae` · 2.99.1: Hysteria2 (Xray) parity with the original client — keepAlivePeriod 10 / maxIdleTimeout 30 (Xray sends no keepalive by default, so QUIC died after 30 s of silence and every open connection dropped at once), and force-brutal when an upload limit is set (the server answers Rx=0 and Xray's 'brutal' then falls back to BBR, ignoring the limit: fast.com uploaded 53.8 MB under a 0.5 Mbps cap). Real-connection CI test gains 'idle 40 s connection stays alive' and 'upload limit 1 Mbps' for both clients — problems.md #54
- 2026-12-17 12:31 · `6b14f1e` · docs: 2.99.0 result — build, security and the gating real-connection test passed; APK 24.34 MB (was 33.39; 42.31 before the cleanup) [skip ci]
- 2026-12-17 12:19 · `a80b2d2` · 2.99.0: Hysteria2 runs on the Xray engine only — libhysteria.so (9 MB) is no longer built or shipped (Ali approved after the 12:12 Vodafone bench: Xray 95% speed, 1.04x CPU, 'as good or better'). HysteriaBridge is now just shared helpers (validate, pin, Xray-aware Arabic error mapping); TunnelManager and the address-book SNI test use XrayHyBridge; engine setting, TunnelConfig.hyEngine and the double bench removed; no-pin methods now need a real certificate (Xray has no insecure mode). The real-connection CI test now gates the build — problems.md #53
- 2026-12-17 11:43 · `ebc3ba7` · docs: 2.98.3 result — all real-connection CI cases pass and the failure reason now shows at the app's log level [skip ci]
- 2026-12-17 11:30 · `31655e1` · 2.98.3: Xray logs the reason a Hysteria2 dial failed ('failed to process outbound traffic > ...') at Info level, and the engine ran at warning, so the failure message stayed 'Connection reset' — loglevel info + access none, routine [Info] lines kept out of the app log; CI real-connection test checks the reason line appears at the app's log level — problems.md #52
- 2026-12-17 11:26 · `15c8582` · docs: second Vodafone bench (11:26) — original Hysteria2 0/2 again, Xray engine 1/2 (6.1 Mbps, 120 ms CPU/MB); day total original 1/6 vs Xray 2/6, possible Chrome-QUIC-fingerprint advantage noted as unconfirmed [skip ci]
- 2026-12-17 11:22 · `9d24fc7` · docs: first on-phone bench of 2.98.2 (Vodafone data) — Xray Hysteria2 engine reached the real server 1/2 while the original and AmneziaWG failed 2/2 and the direct download failed (bad network, no comparison) [skip ci]
- 2026-12-17 11:10 · `387cbec` · docs: 2.98.2 result — Xray Hysteria2 engine passes every real-connection CI case (plain, hopping, salamander+hopping, salamander, Brutal, DNS over UDP; wrong pin rejected), APK 33.39 MB [skip ci]
- 2026-12-17 10:58 · `ad61b14` · 2.98.2: Xray reverses finalmask.udp (last = closest to the network), so udphop must be LAST — salamander + port hopping on the Xray Hysteria2 engine failed with 'incorrect index: 1 *udphop.Config' (found by the real-connection CI test; xray run -test accepts the wrong order). Fixed in XrayHyBridge and the test generator — problems.md #52
- 2026-12-17 10:44 · `c654e42` · 2.98.1: Hysteria2 real-connection test, run 2 result — Xray passes plain, port hopping (like the real server), Brutal limit, DNS over UDP, wrong pin rejected; fails only salamander + hopping (closes instantly, nothing sent). Run 3: Xray debug log in the test + salamander-without-hopping case to isolate — problems.md #52
- 2026-12-17 10:31 · `329c9b6` · 2.98.1: fix the Hysteria2 real-connection test itself — cert now matches server/hy2-setup.sh (CN only; a SAN without the SNI makes the official server refuse with 'tls: internal error' via sniGuard dns-san, which failed every client incl. the original); add port-hopping-without-salamander case (like the real server); unbuffered output — problems.md #52
- 2026-12-17 10:20 · `ed9d9d7` · 2.98.1: engine bench takes the native lib dir from the app (was empty right after opening → every engine 'missing'); Xray Hysteria2 failure waits for Xray's own error line; full report stays under 19000 chars keeping the NEWEST log lines (paste cuts at 20000), log screen copies the selected filter; CI: real-connection test of Hysteria2 via Xray against the official Hysteria2 server (plain, salamander + port hopping via iptables, Brutal limit, wrong pin must fail), original client as baseline — problems.md #52

## مستنية تجربة على موبايل علي (من `problems.md` في `phase-5-ui`)

- #10 DNSTT اتقفل وبورته (UDP 53) راح لـ Hysteria2
- #12 خانات الأرقام مش بتتمسح لآخرها
- #13 دفتر العناوين لونه أحمر وبيمسح غصب عننا
- #14 الكلام العربي بيتفكك وبيتقلب في بعض السطور
- #15 الوحدات مقلوبة في خانات الأرقام
- #16 فحص الأمان بـ Trivy (2026-12-15)
- #17 IP السيرفر كان لسه مكتوب في ملفات GooseRelay والريبو عام
- #18 التقرير الشامل بيخفي اسم التطبيق: «Sni[secret]»
- #19 سطر نتيجة كل طريقة في التقرير متلخبط
- #20 شاشة «أمان السيرفر» وفحص Lynis (2026-12-15)
- #21 فحص البورتات: في الصيّاد وفي «أمان السيرفر» (2026-12-15)
- #22 الصيّاد بيستخدم كل الأدوات عشان يلاقي طريقة شغّالة (2026-12-15)
- #23 الصيّاد لقى طريقة وبعدها الاتصال وقع (2.70.0 — 2026-12-15)
- #25 الصيّاد بيحسب نجاح مزيّف، والتركيبات بتفصل، والفحص الميت بيتحفظ (2.72.0 — 2026-12-15)
- #26 الصيّاد بيقف بين الجولات، والدفتر مافيهوش حذف جماعي (2.73.0 — 2026-12-15)
- #27 التطبيق بدأ فاضي بعد التسطيب، وزرار «From server» مابيشتغلش (2.74.0 — 2026-12-16)
- #28 الصيّاد بيرجع لنفس اللي نجح قبل كده ويحسبه نجاح (2.75.0 — 2026-12-16)
- #29 الصيّاد جاب 7 «طرق جديدة» وهي في الحقيقة طريقتين (2.75.1 — 2026-12-16)
- #30 الصيّاد على داتا فودافون: 232 تجربة من غير جديد، و«UDP مقفول» غلط، و13.6 ميجا (2.75.2 — 2026-12-16)
- #32 الواجهة كانت مخلوطة عامية وإنجليزي (2.76.0 — 2026-12-16)
- #33 الصيّاد بيدوّر عشوائي وبيلف على الفاضي (2.77.0 — 2026-12-16)
- #34 dnsx وCloudflareSpeedTest واخدين 39 ميجا من التطبيق (2.78.0 — 2026-12-16)
- #35 الصيّاد بيرمي حاجات كان ممكن تنجح (2.79.0 — 2026-12-16)
- #36 تركيبة بتشتغل دقيقة وتقع، أو بتفتح بعض المواقع بس، كانت بتترمي (2.80.0 — 2026-12-16)
- #37 اللي نجح في طريقة أو على شبكة مابيفيدش الباقي (2.81.0 — 2026-12-16)
- #38 الصيّاد مش عارف الطلب بيتقفل فين، وReality بيتجرّب على منفذ واحد بس (2.82.0 — 2026-12-16)
- #39 مش عارف يتصل والصيّاد شغّال، وبيستنى 5 دقايق من غير سبب واضح، ونفس العنوان بكذا تركيبة (2.83.0 — 2026-12-16)
- #40 الصيّاد بيضيّع وقت على عناوين ميتة، وبيأخّر Hysteria2 حتى لو UDP شغّال (2.84.0 — 2026-12-16)
- #41 مفيش أرقام تقول هل AmneziaWG (Go) بيهدر معالج/بطارية — قرار Rust من غير قياس (2.85.0 — 2026-12-16)
- #42 التطبيق بقى مش بيتصل بطرق كان بيتصل بيها (2.80–2.85 — اتصلّح 2.86.0 — 2026-12-16)
- #44 الصيّاد حكم إن Cloudflare مقفول على فودافون والـ VPN اتصل عبره بعدها بدقيقة، وبيكرّر نفس الطريقة على كل المنافذ (2.89.0 — 2026-12-16)
- #45 علي عايز يضيف عناوين للصيّاد من التطبيق، وقاعدة عناوين مصرية كبيرة (2.90.0 — 2026-12-16)
- #46 القاعدة المصرية صغيرة (حوالي 6 آلاف) — الأسماء المصرية (.eg) نفسها قليلة (2.91.0 — 2026-12-17)
- #47 الصيّاد بياخد 200 اسم بس في اليوم من القاعدة (60 ألف)، والسطر بتاعها متقطّع والتاريخ مقلوب (2.92.0 — 2026-12-17)
- #48 «متصل» بس فيسبوك وواتساب واقفين — وسيط Xray بيرفض كل اتصال من غير ما يجرّب («no relay target») (2.93.0 — 2026-12-17)
- #49 علي عايز يحدّد سرعة الإنترنت اللي التطبيق بيدّيها لباقي التطبيقات (2.94.0 — 2026-12-17)
- #50 الصيّاد شغّال ودوسة الاتصال مالهاش أي أثر ظاهر — والدوسة التانية بتلغي (2.95.0 — 2026-12-17)
- #51 حجم التطبيق كبر لـ 42.3 ميجا، وفيه كود ميت لطرق اتشالت (2.96.0 — 2026-12-17)
- #52 Hysteria2 بمحرّك Xray فشل على فودافون بـ «Connection reset» من غير سبب — والتقرير اتقطع وأول 3 قياسات فشلت كلها (2.98.1 — 2026-12-17)
- #53 التطبيق فيه محرّكين لـ Hysteria2 (9 ميجا زيادة) — شلنا الأصلي بعد ما Xray طلع زيه أو أحسن (2.99.0 — 2026-12-17)
- #54 Hysteria2 بمحرّك Xray: الاتصالات بتقع مرة واحدة بعد سكوت، وحد الرفع مش متطبّق (2.99.1 — 2026-12-17)

---
قواعد تحديث التوثيق: `docs/HANDOFF.md` ← قسم «0) ابدأ من هنا». السكربت: `.github/scripts/update_status.py`.
