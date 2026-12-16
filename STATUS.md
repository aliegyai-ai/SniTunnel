# الحالة الحية — SniTunnel

> الملف ده بيتكتب **أوتوماتيك** (workflow «Status») بعد كل push وبعد كل بناء ومرة كل يوم. **ماتعدّلوش بإيدك** — عدّل `docs/HANDOFF.md` في فرع الشغل.

آخر تغيير في البيانات: **2026-12-16 15:34** (توقيت القاهرة)

## الخلاصة

- **أحدث شغل:** فرع `phase-5-ui` — نسخة **2.84.0** (versionCode 113)، آخر تعديل 2026-12-16 15:25.
  - اقرا `docs/HANDOFF.md` من الفرع ده: https://github.com/aliegyai-ai/SniTunnel/blob/phase-5-ui/docs/HANDOFF.md
- **الإصدار الرسمي** (اللي Obtainium بيشوفه افتراضياً): **v2.52.0** — اتنشر 2026-12-14 10:08.
- **أحدث نسخة تجريبية** (Pre-release): **v2.83.0-test** — 2026-12-16 14:17.
- **main:** نسخة 2.52.0، آخر تعديل 2026-12-16 10:44.
  - `phase-5-ui` قدّام main بـ 57 commit ووراه بـ 0.
- **رقم المشكلة الجاي في `docs/problems.md`:** **41** (أعلى رقم مستخدم في كل الفروع: 40).

## ⚠️ تنبيهات

- `phase-5-ui`: آخر بناء فشل — [التفاصيل](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49807324360).

## الفروع الشغّالة

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `phase-5-ui` | 2.84.0 (113) | 2026-12-16 15:25 | 2.84.0: Rust plan step 1 — snscan tls (raw ClientHello first-reply cl… | +57 / −0 | [❌ فشل](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49807324360) | ✅ آخر تعديل فيه توثيق |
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
| [v2.83.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.83.0-test) | تجريبي (Pre-release) | 2026-12-16 14:17 |
| [v2.82.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.82.0-test) | تجريبي (Pre-release) | 2026-12-16 12:59 |
| [v2.81.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.81.0-test) | تجريبي (Pre-release) | 2026-12-16 12:45 |
| [v2.80.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.80.0-test) | تجريبي (Pre-release) | 2026-12-16 12:34 |
| [v2.79.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.79.0-test) | تجريبي (Pre-release) | 2026-12-16 12:20 |
| [v2.78.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.78.0-test) | تجريبي (Pre-release) | 2026-12-16 11:56 |
| [v2.77.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.77.0-test) | تجريبي (Pre-release) | 2026-12-16 11:31 |
| [v2.76.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.76.0-test) | تجريبي (Pre-release) | 2026-12-16 11:15 |

## آخر التعديلات على `phase-5-ui`

- 2026-12-16 15:25 · `e6938d0` · 2.84.0: Rust plan step 1 — snscan tls (raw ClientHello first-reply classifier) and quic (version-negotiation probe); hunter TLS prescreen of all Cloudflare addresses before the round and QUIC check of Hysteria2 ports (main, 53, 80, 8080, hop sample) — problems.md #40
- 2026-12-16 14:08 · `8b9808a` · 2.83.0: hunter and VPN connection run together; wait countdown + «ابحث الآن» + shorter back-off with early wake; GooseRelay early; skip reasons shown; one working combo per Cloudflare address (alternates from other addresses only, none for UDP) — problems.md #39
- 2026-12-16 13:17 · `597360c` · docs: identified the undocumented server ports (TorrServer, AmneziaWG in Docker, unused 8443/udp) [skip ci]
- 2026-12-16 13:16 · `0ecc119` · docs: ufw active, allow rules added for the 7 direct ports; undocumented allowed ports noted [skip ci]
- 2026-12-16 13:12 · `112b679` · docs: direct-ports.sh ran on the server (7 TCP ports → 443); Hysteria2 also on UDP 80 and 8080 [skip ci]
- 2026-12-16 12:49 · `ce65775` · 2.82.0: server witness before the hunt (does the request reach the server and the reply get blocked, or never arrive?) and Reality alternative direct ports with a cheap port probe; server/direct-ports.sh prepared (not run) — problems.md #38
- 2026-12-16 12:36 · `0c88825` · 2.81.0: cross-pollination (working Cloudflare address tried with the other protocols, Hysteria2 ↔ AmneziaWG disguise names, odds start from other networks) and ring zero from the phone's own apps (ordered by mobile data use when usage access is on) — problems.md #37
- 2026-12-16 12:22 · `98203aa` · 2.80.0: short-lived and partial successes are kept (own section, no 2h rest, seeds for mutation); VPN service refreshes a short-lived combo before its expected drop without closing the VPN — problems.md #36
- 2026-12-16 12:10 · `2eb9039` · 2.79.0: hunter keeps anything that might work — failure fingerprint (Why per port/handshake failure, SNI-filter → early TLS tricks, drop-after-N-seconds), near-miss seeds mutated one variable at a time, HuntOdds (partial credit, 6h forgetting, hour map, Thompson ordering) instead of 3-day dead ranges — problems.md #35
- 2026-12-16 11:47 · `48117ba` · 2.78.0: Rust scan engine (native/snscan, std only, ~400 KB) replaces dnsx (30 MB) and CloudflareSpeedTest (8.5 MB) — dns and cf commands, early stop at 64 good Cloudflare IPs; tools shown as «فحص DNS» and «فحص Cloudflare» — problems.md #34
- 2026-12-16 11:23 · `e79601a` · 2.77.0: hunter search rings (Vodafone → its services → Egyptian telecoms → Egyptian → government → Arab → Arab telecoms → global → wide), deepen on a signal, 50 MB/day per network, back-off after all rings; known = live on this network; quick check one per route first; tried list keeps live entries — problems.md #33
- 2026-12-16 11:05 · `2a1fe15` · 2.76.0: تعريب الواجهة بالكامل (فصحى) + فحص CI للكلمات العامية — problems.md #32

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

---
قواعد تحديث التوثيق: `docs/HANDOFF.md` ← قسم «0) ابدأ من هنا». السكربت: `.github/scripts/update_status.py`.
