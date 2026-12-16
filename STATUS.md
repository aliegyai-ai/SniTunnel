# الحالة الحية — SniTunnel

> الملف ده بيتكتب **أوتوماتيك** (workflow «Status») بعد كل push وبعد كل بناء ومرة كل يوم. **ماتعدّلوش بإيدك** — عدّل `docs/HANDOFF.md` في فرع الشغل.

آخر تغيير في البيانات: **2026-12-16 07:50** (توقيت القاهرة)

## الخلاصة

- **أحدث شغل:** فرع `phase-5-ui` — نسخة **2.74.1** (versionCode 100)، آخر تعديل 2026-12-16 07:49.
  - اقرا `docs/HANDOFF.md` من الفرع ده: https://github.com/aliegyai-ai/SniTunnel/blob/phase-5-ui/docs/HANDOFF.md
- **الإصدار الرسمي** (اللي Obtainium بيشوفه افتراضياً): **v2.52.0** — اتنشر 2026-12-14 10:08.
- **أحدث نسخة تجريبية** (Pre-release): **v2.74.1-test** — 2026-12-16 07:21.
- **main:** نسخة 2.52.0، آخر تعديل 2026-12-16 07:50.
  - `phase-5-ui` قدّام main بـ 36 commit ووراه بـ 4 ← **فيه تعديلات على main لازم تدخل الفرع قبل الدمج.**
- **رقم المشكلة الجاي في `docs/problems.md`:** **28** (أعلى رقم مستخدم في كل الفروع: 27).

## ⚠️ تنبيهات

- رقم المشكلة **9** مستخدم لأكتر من مشكلة: «setup-reality.sh بيرفض SNI شغال ("doesn't answer …» في `main` / «مفتاح التوقيع كان مكشوف في الريبو العام» في `phase-5-ui`, `nmap-android-try`
- المشكلة **#9** «setup-reality.sh بيرفض SNI شغال ("doesn't answer TLS 1.3")» موجودة في `main` ومش في `phase-5-ui` — ماتضيعش وقت الدمج.
- المشكلة **#17** «IP السيرفر كان لسه مكتوب في ملفات GooseRelay والريبو عام» موجودة في `main` ومش في `phase-5-ui` — ماتضيعش وقت الدمج.
- `main`: آخر 1 تعديل من غير تحديث `docs/`.
- `nmap-android-try`: آخر 2 تعديل من غير تحديث `docs/`.

## الفروع الشغّالة

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `main` | 2.52.0 (77) | 2026-12-16 07:50 | ci: الحالة الحية أوتوماتيك (STATUS.md في فرع status) + CLAUDE.md [ski… | — | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49489203015) (لآخر commit اتبنى، مش الأخير) | ⚠️ 1 تعديل من غير تحديث docs |
| `phase-5-ui` | 2.74.1 (100) | 2026-12-16 07:49 | docs: HANDOFF أوضح + الحالة الحية أوتوماتيك (STATUS.md في فرع status)… | +36 / −4 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49724614957) (لآخر commit اتبنى، مش الأخير) | ✅ آخر تعديل فيه توثيق |
| `nmap-android-try` | 2.69.0 (94) | 2026-12-15 11:54 | nmap-try: fix bionic in6 macro and static pcre | +28 / −4 | — | ⚠️ 2 تعديل من غير تحديث docs |

## فروع قديمة (مدموجة في main، أو جوه `phase-5-ui`، أو مالمسهاش حد من 5 أيام)

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `phase-4-size` | 2.61.0 (86) | 2026-12-14 18:33 | HANDOFF: حالة خطة 3.0 — المرحلة 4 وقفت عند 34 ميجا | +12 / −4 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49336294115) | ✅ آخر تعديل فيه توثيق |
| `phase-3-tls` | 2.57.0 (82) | 2026-12-14 16:02 | 2.57.0: DNSTT اتقفل وبورته UDP 53 راح لـ Hysteria2 | +5 / −4 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49303920407) | ✅ آخر تعديل فيه توثيق |
| `phase-2-hunter` | 2.55.0 (80) | 2026-12-14 11:02 | 2.55.0: حارس الاتصال + الصيّاد من زرار الاتصال | +3 / −4 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49250044599) | ⚠️ 4 تعديل من غير تحديث docs |
| `phase-1-organize` | 2.52.0 (77) | 2026-12-14 09:38 | ci: pre-release تجريبي من فروع phase-* | +0 / −4 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49236966676) | ⚠️ 1 تعديل من غير تحديث docs |
| `signing-key-secrets` | 2.50.0 (75) | 2026-12-14 06:24 | 2.50.0: مفتاح توقيع جديد من GitHub Secrets | +0 / −8 | — | ⚠️ 1 تعديل من غير تحديث docs |
| `size-slim` | 2.49.0 (73) | 2026-12-13 19:55 | 2.49.0: تصغير الحجم — arm64 بس + R8 | +0 / −10 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/49143459269) | ✅ آخر تعديل فيه توثيق |
| `restore-v2.1.5` | 2.1.5 (18) | 2026-12-10 07:46 | v2.1.5: restore app after direct GitHub edits broke the build and add… | +1 / −84 | — | — |

## آخر الإصدارات

| الإصدار | النوع | اتنشر (القاهرة) |
|---|---|---|
| [v2.74.1-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.74.1-test) | تجريبي (Pre-release) | 2026-12-16 07:21 |
| [v2.74.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.74.0-test) | تجريبي (Pre-release) | 2026-12-16 07:01 |
| [v2.73.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.73.0-test) | تجريبي (Pre-release) | 2026-12-15 20:40 |
| [v2.72.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.72.0-test) | تجريبي (Pre-release) | 2026-12-15 20:13 |
| [v2.71.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.71.0-test) | تجريبي (Pre-release) | 2026-12-15 17:19 |
| [v2.70.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.70.0-test) | تجريبي (Pre-release) | 2026-12-15 16:57 |
| [v2.69.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.69.0-test) | تجريبي (Pre-release) | 2026-12-15 10:56 |
| [v2.68.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.68.0-test) | تجريبي (Pre-release) | 2026-12-15 10:30 |

## آخر التعديلات على `phase-5-ui`

- 2026-12-16 07:49 · `ae0d8a0` · docs: HANDOFF أوضح + الحالة الحية أوتوماتيك (STATUS.md في فرع status) [skip ci]
- 2026-12-16 07:13 · `d6ebcc7` · 2.74.1: pairing — when root password is refused, show a one-line key command for Termux and retry with the key; MSA error messages
- 2026-12-16 06:53 · `bb3517a` · 2.74.0: My Server (one-time pairing + fetch all methods), Tried Methods section, welcome screen, Arabic bottom bar (MSA)
- 2026-12-15 20:32 · `dea6606` · 2.73.0: hunter never stops (3s gap, usage notification every 50MB), smarter port pre-check, Address Book multi-select + bulk delete with undo
- 2026-12-15 20:04 · `721ae53` · 2.72.0: fix if-expression in healthBeforeHunt
- 2026-12-15 19:54 · `729be4b` · 2.72.0: hunter real-success verification (stage 4, 90s), combo lifetime + rest + hot switch, background standby, UDP every 3 rounds, don't save dead scans, server tools failure reasons
- 2026-12-15 17:09 · `ccd6538` · 2.71.0: RealiTLScanner asset — Android build stores .gz assets uncompressed without the extension; gzip on the phone before upload
- 2026-12-15 16:58 · `e515d8a` · 2.71.0: الصيّاد بيستخدم 5 أدوات زيادة (Xray TLS ping, CloudflareSpeedTest, dnsx, RealiTLScanner, iperf3) + 3 إصلاحات + الأدوات تكمّل في الخلفية
- 2026-12-15 16:47 · `5a95928` · CI: build hunter tools (dnsx, CloudflareSpeedTest, iperf3, RealiTLScanner) from official sources
- 2026-12-15 14:43 · `789fc60` · 2.70.0: الصيّاد بيستخدم Nmap ونتايج السيرفر عشان يلاقي طريقة شغالة
- 2026-12-15 10:48 · `842a235` · 2.69.0: port check — hunter's first step (skips closed Cloudflare ports per network) + «افحص البورتات» in server security (Wi-Fi only, ss read-only); problems.md #21
- 2026-12-15 10:21 · `a2d853f` · 2.68.0: «أمان السيرفر» screen (score, findings by severity, safe fixes, history); Lynis results in full report; agreed security plan in HANDOFF

## مستنية تجربة على موبايل علي (من `problems.md` في `phase-5-ui`)

- #10 DNSTT اتقفل وبورته (UDP 53) راح لـ Hysteria2
- #12 خانات الأرقام مش بتتمسح لآخرها
- #13 دفتر العناوين لونه أحمر وبيمسح غصب عننا
- #14 الكلام العربي بيتفكك وبيتقلب في بعض السطور
- #15 الوحدات مقلوبة في خانات الأرقام
- #16 فحص الأمان بـ Trivy (2026-12-15)
- #18 التقرير الشامل بيخفي اسم التطبيق: «Sni[secret]»
- #19 سطر نتيجة كل طريقة في التقرير متلخبط
- #20 شاشة «أمان السيرفر» وفحص Lynis (2026-12-15)
- #21 فحص البورتات: في الصيّاد وفي «أمان السيرفر» (2026-12-15)
- #22 الصيّاد بيستخدم كل الأدوات عشان يلاقي طريقة شغّالة (2026-12-15)
- #23 الصيّاد لقى طريقة وبعدها الاتصال وقع (2.70.0 — 2026-12-15)
- #25 الصيّاد بيحسب نجاح مزيّف، والتركيبات بتفصل، والفحص الميت بيتحفظ (2.72.0 — 2026-12-15)
- #26 الصيّاد بيقف بين الجولات، والدفتر مافيهوش حذف جماعي (2.73.0 — 2026-12-15)
- #27 التطبيق بدأ فاضي بعد التسطيب، وزرار «From server» مابيشتغلش (2.74.0 — 2026-12-16)

---
قواعد تحديث التوثيق: `docs/HANDOFF.md` ← قسم «0) ابدأ من هنا». السكربت: `.github/scripts/update_status.py`.
