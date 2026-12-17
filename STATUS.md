# الحالة الحية — SniTunnel

> الملف ده بيتكتب **أوتوماتيك** (workflow «Status») بعد كل push وبعد كل بناء ومرة كل يوم. **ماتعدّلوش بإيدك** — عدّل `docs/HANDOFF.md` في فرع الشغل.

آخر تغيير في البيانات: **2026-12-17 22:06** (توقيت القاهرة)

## الخلاصة

- **أحدث شغل:** فرع `phase-5-ui` — نسخة **2.99.6** (versionCode 139)، آخر تعديل 2026-12-17 21:55.
  - اقرا `docs/HANDOFF.md` من الفرع ده: https://github.com/aliegyai-ai/SniTunnel/blob/phase-5-ui/docs/HANDOFF.md
- **الإصدار الرسمي** (اللي Obtainium بيشوفه افتراضياً): **v2.52.0** — اتنشر 2026-12-14 10:08.
- **أحدث نسخة تجريبية** (Pre-release): **v2.99.6-test** — 2026-12-17 22:06.
- **main:** نسخة 2.52.0، آخر تعديل 2026-12-16 10:44.
  - `phase-5-ui` قدّام main بـ 119 commit ووراه بـ 0.
- **رقم المشكلة الجاي في `docs/problems.md`:** **60** (أعلى رقم مستخدم في كل الفروع: 59).

## الفروع الشغّالة

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `phase-5-ui` | 2.99.6 (139) | 2026-12-17 21:55 | ci: split the build — 'build' (engines + APK, no publishing) and 'tes… | +119 / −0 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/50143880734) | ✅ آخر تعديل فيه توثيق |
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
| [v2.99.6-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.6-test) | تجريبي (Pre-release) | 2026-12-17 22:06 |
| [v2.99.5-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.5-test) | تجريبي (Pre-release) | 2026-12-17 20:33 |
| [v2.99.4-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.4-test) | تجريبي (Pre-release) | 2026-12-17 19:50 |
| [v2.99.3-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.3-test) | تجريبي (Pre-release) | 2026-12-17 18:12 |
| [v2.99.2-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.2-test) | تجريبي (Pre-release) | 2026-12-17 15:32 |
| [v2.99.1-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.1-test) | تجريبي (Pre-release) | 2026-12-17 13:54 |
| [v2.99.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.0-test) | تجريبي (Pre-release) | 2026-12-17 12:29 |
| [v2.98.3-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.3-test) | تجريبي (Pre-release) | 2026-12-17 11:41 |

## آخر التعديلات على `phase-5-ui`

- 2026-12-17 21:55 · `295e02d` · ci: split the build — 'build' (engines + APK, no publishing) and 'test' (Xray configs, Hysteria2 real connection, tun2socks on a real TUN; builds its own linux Xray and hev) run in parallel, 'publish' runs after both, 'security' after build. Same gate: any failed test, nothing is published. Last full run was ~17 min in sequence (Hysteria2 tests 6.3 + Gradle 5.9 + Xray 1.4 …). Docs: 2.99.6 result (plain-QUIC sleep test passes at 120 s, Chrome shape cut as expected), Ali's decision
- 2026-12-17 21:35 · `2604fd2` · 2.99.6: fix the phone-sleep CI test — the first build stopped because the Chrome-like QUIC shape (default, needed on Vodafone) pins max_idle_timeout to 30 s like Chrome whatever the config says (apernet/quic-go chrome_parrot.go), so the effective timeout stayed 30 s against a 120 s server. Counted case is now plain QUIC (120 s on both sides must survive a 60 s freeze); the Chrome-shape case is recorded for information. Docs record the finding — problems.md #59
- 2026-12-17 21:20 · `e46f556` · 2.99.6: Hysteria2 idle timeout 120 s (the maximum Xray and the official server accept) instead of 30 — while the phone sleeps the CPU is stopped and no keepalives go out, so the server closed the connection after 30 s and the phone got 'received a stateless reset' on wake (server log 20:03–20:09: closed after 30 s of silence, once 31 s after a fresh connection; push connections like mtalk.google.com died with it). Effective timeout is the lower of the two sides, so server/hy2-setup.sh now writes quic.maxIdleTimeout 120s (Ali applies it on his server). New log line when the phone slept >= 20 s (elapsedRealtime vs uptimeMillis). CI: main test servers use 120 s like the new setup script, a 4th server keeps the 30 s default; Xray is frozen (SIGSTOP) 60 s with an open echo connection — must survive at 120 s, recorded for comparison at 30 s — problems.md #59
- 2026-12-17 21:09 · `c956d00` · docs: 2.99.5 on Ali's phone — 26 fake-DNS names restored after a manual reconnect, no 100.64 dial errors (short session), speed-limit minute lines still match; stateless resets (#55) still there [skip ci]
- 2026-12-17 20:35 · `87a36b8` · docs: 2.99.5 result — both hev patches applied cleanly; two-session TUN test passed (old address reaches the same name, new names get new addresses, unnamed fake address reset in <0.1 s), old problem reproduced without the file; upload TUN test still passes [skip ci]
- 2026-12-17 20:17 · `946da2a` · 2.99.5: tun2socks fake-DNS table (hev mapdns) kept across sessions — each new session handed out 100.64.0.0, 100.64.0.1… again to other names, so an app holding an address from the previous session reached a different site, or the bare address went to the server and timed out (Ali's report: dial tcp4 100.64.0.60:443). hev patch 0002: table saved to SNITUNNEL_MAPDNS_FILE (compacted at start, new names appended and flushed), safe names only; a fake address with no name is refused at once (reset) instead of being forwarded. App sets the file before starting tun2socks and logs how many names were restored. build.yml applies all native/hev patches; new CI step runs two hev sessions on a real TUN (old address must reach the same name, new names must not reuse old addresses, unnamed fake address refused fast) plus the no-file comparison — problems.md #58
- 2026-12-17 20:00 · `100f04e` · docs: 2.99.4 on Ali's phone (Vodafone, Hysteria2, 0.5/0.5) — counter 8.4 MB vs 8.5 MB really sent over mobile data in 3 min, upload held at the limit, fast.com 3.2 Mbps / 8 MB instead of 36 / 30; side note on a fake-DNS address reaching Xray in an older session [skip ci]
- 2026-12-17 19:51 · `4964f2e` · docs: 2.99.4 result — TUN upload test with Android buffers: counter 3.9 MB vs 1.9 MB really sent with the fix, 50.8 vs 1.8 MB without it (2.99.3 setup); all Xray checks passed [skip ci]
- 2026-12-17 19:34 · `78788ef` · 2.99.4: speed limit — small receive buffer on every local SOCKS entry while an upload limit is on. Android gives each new TCP connection a ~6 MB receive buffer, so after 2.99.3 shrank hev's send buffer the upload piled up in the SOCKS side instead (counter +32 MB in 25 s under a 0.5 Mbps cap). Reproduced on the build machine with real hev + TUN + 8 parallel uploads + Android TCP buffer sizes: counter 120 MB (before 2.99.3) / 55 MB (2.99.3) / 3.9 MB (this fix), really sent 1 MB in all three. SO_RCVBUF 32K on the listener (inherited by accepted sockets): Xray SOCKS inbound (Hysteria2 + Xray) via customSockopt + explicit policy bufferSize 4 KB, Xray relay socket, SSH SOCKS servers, awgsocks. Per-minute log line: tunnel counter vs bytes really sent over mobile data (TrafficStats). hev patch reads SNITUNNEL_SNDBUF for the Linux test. CI: upload through a real TUN with Linux hev, Android TCP buffers and a Hysteria ACL sink; counter minus real must be <= 6 MB, the 2.99.3 setup is recorded for comparison — problems.md #57
- 2026-12-17 18:14 · `3a6659e` · docs: 2.99.3 result — patch applied cleanly, QUIC blocked under a limit and allowed without one in the real-connection test, APK carries the new hev JNI and awgsocks flags [skip ci]
- 2026-12-17 17:58 · `a30d5e3` · 2.99.3: speed limit that holds on upload for every method — the kernel send buffer between tun2socks and the SOCKS side grew to ~4 MB per connection, so apps 'uploaded' at full speed into it (fast.com and the counter showed 30-40 MB under a 0.5 Mbps cap). hev patch (native/hev/0001-sndbuf.patch) sets SO_SNDBUF per new SOCKS connection from the app (TProxySetSndBuf), the Xray relay outbounds get the same via customSockopt, QUIC (UDP 443) is blocked while a limit is on (Hysteria2, Xray, SSH, AmneziaWG); AmneziaWG gets its own limiter in awgsocks (-down/-up/-noquic); any limit change reconnects so it all applies; CI checks UDP 443 passes without a limit and is blocked with one — problems.md #56
- 2026-12-17 17:05 · `3fbe01a` · docs: Ali's decision — on Vodafone Hysteria2 (Xray, Chrome-like QUIC, per-connection port range) is the main method; AmneziaWG sometimes shows connected with no internet [skip ci]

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
- #55 Hysteria2 على فودافون: تنقّل المنافذ بيقتل الاتصال، وreset كل 3 دقايق، وحد السرعة مابيتطبّقش لو اتغيّر وانت متصل (2.99.2 — 2026-12-17)
- #56 «حد السرعة»: الرفع بيبان أكبر بكتير من الحد (fast.com والعدّاد)، وAmneziaWG مالوش حد (2.99.3 — 2026-12-17)
- #59 Hysteria2: «received a stateless reset» بعد ما الهاتف ينام — الخادم بيقفل الاتصال بعد 30 ثانية من غير إشارات (2.99.6 — 2026-12-17)

---
قواعد تحديث التوثيق: `docs/HANDOFF.md` ← قسم «0) ابدأ من هنا». السكربت: `.github/scripts/update_status.py`.
