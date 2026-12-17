# الحالة الحية — SniTunnel

> الملف ده بيتكتب **أوتوماتيك** (workflow «Status») بعد كل push وبعد كل بناء ومرة كل يوم. **ماتعدّلوش بإيدك** — عدّل `docs/HANDOFF.md` في فرع الشغل.

آخر تغيير في البيانات: **2026-12-17 19:51** (توقيت القاهرة)

## الخلاصة

- **أحدث شغل:** فرع `phase-5-ui` — نسخة **2.99.4** (versionCode 137)، آخر تعديل 2026-12-17 19:34.
  - اقرا `docs/HANDOFF.md` من الفرع ده: https://github.com/aliegyai-ai/SniTunnel/blob/phase-5-ui/docs/HANDOFF.md
- **الإصدار الرسمي** (اللي Obtainium بيشوفه افتراضياً): **v2.52.0** — اتنشر 2026-12-14 10:08.
- **أحدث نسخة تجريبية** (Pre-release): **v2.99.4-test** — 2026-12-17 19:50.
- **main:** نسخة 2.52.0، آخر تعديل 2026-12-16 10:44.
  - `phase-5-ui` قدّام main بـ 111 commit ووراه بـ 0.
- **رقم المشكلة الجاي في `docs/problems.md`:** **58** (أعلى رقم مستخدم في كل الفروع: 57).

## الفروع الشغّالة

| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |
|---|---|---|---|---|---|---|
| `phase-5-ui` | 2.99.4 (137) | 2026-12-17 19:34 | 2.99.4: speed limit — small receive buffer on every local SOCKS entry… | +111 / −0 | [✅](https://github.com/aliegyai-ai/SniTunnel/actions/runs/50115345832) | ✅ آخر تعديل فيه توثيق |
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
| [v2.99.4-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.4-test) | تجريبي (Pre-release) | 2026-12-17 19:50 |
| [v2.99.3-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.3-test) | تجريبي (Pre-release) | 2026-12-17 18:12 |
| [v2.99.2-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.2-test) | تجريبي (Pre-release) | 2026-12-17 15:32 |
| [v2.99.1-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.1-test) | تجريبي (Pre-release) | 2026-12-17 13:54 |
| [v2.99.0-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.99.0-test) | تجريبي (Pre-release) | 2026-12-17 12:29 |
| [v2.98.3-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.3-test) | تجريبي (Pre-release) | 2026-12-17 11:41 |
| [v2.98.2-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.2-test) | تجريبي (Pre-release) | 2026-12-17 11:08 |
| [v2.98.1-test](https://github.com/aliegyai-ai/SniTunnel/releases/tag/v2.98.1-test) | تجريبي (Pre-release) | 2026-12-17 10:56 |

## آخر التعديلات على `phase-5-ui`

- 2026-12-17 19:34 · `78788ef` · 2.99.4: speed limit — small receive buffer on every local SOCKS entry while an upload limit is on. Android gives each new TCP connection a ~6 MB receive buffer, so after 2.99.3 shrank hev's send buffer the upload piled up in the SOCKS side instead (counter +32 MB in 25 s under a 0.5 Mbps cap). Reproduced on the build machine with real hev + TUN + 8 parallel uploads + Android TCP buffer sizes: counter 120 MB (before 2.99.3) / 55 MB (2.99.3) / 3.9 MB (this fix), really sent 1 MB in all three. SO_RCVBUF 32K on the listener (inherited by accepted sockets): Xray SOCKS inbound (Hysteria2 + Xray) via customSockopt + explicit policy bufferSize 4 KB, Xray relay socket, SSH SOCKS servers, awgsocks. Per-minute log line: tunnel counter vs bytes really sent over mobile data (TrafficStats). hev patch reads SNITUNNEL_SNDBUF for the Linux test. CI: upload through a real TUN with Linux hev, Android TCP buffers and a Hysteria ACL sink; counter minus real must be <= 6 MB, the 2.99.3 setup is recorded for comparison — problems.md #57
- 2026-12-17 18:14 · `3a6659e` · docs: 2.99.3 result — patch applied cleanly, QUIC blocked under a limit and allowed without one in the real-connection test, APK carries the new hev JNI and awgsocks flags [skip ci]
- 2026-12-17 17:58 · `a30d5e3` · 2.99.3: speed limit that holds on upload for every method — the kernel send buffer between tun2socks and the SOCKS side grew to ~4 MB per connection, so apps 'uploaded' at full speed into it (fast.com and the counter showed 30-40 MB under a 0.5 Mbps cap). hev patch (native/hev/0001-sndbuf.patch) sets SO_SNDBUF per new SOCKS connection from the app (TProxySetSndBuf), the Xray relay outbounds get the same via customSockopt, QUIC (UDP 443) is blocked while a limit is on (Hysteria2, Xray, SSH, AmneziaWG); AmneziaWG gets its own limiter in awgsocks (-down/-up/-noquic); any limit change reconnects so it all applies; CI checks UDP 443 passes without a limit and is blocked with one — problems.md #56
- 2026-12-17 17:05 · `3fbe01a` · docs: Ali's decision — on Vodafone Hysteria2 (Xray, Chrome-like QUIC, per-connection port range) is the main method; AmneziaWG sometimes shows connected with no internet [skip ci]
- 2026-12-17 17:02 · `ef37301` · docs: AmneziaWG on Vodafone 18.6 min clean; reminder that the speed limit does not apply to AmneziaWG (known since 2.94) [skip ci]
- 2026-12-17 16:34 · `b15c655` · docs: per-connection random port — first QUIC connection lived 12.8 min, then stateless resets resumed; quic-go review (server DisablePathManager follows address changes; parrot CID rotation only once) leaves the cause open [skip ci]
- 2026-12-17 16:26 · `8d9741c` · docs: fast.com confirms the Hysteria2 upload limit on the wire (500 Kbps); the app's upload counter overstates with UDP [skip ci]
- 2026-12-17 16:22 · `bbb5515` · docs: plain QUIC failed 3/3 on Vodafone, Chrome-like QUIC connected right after — settled; per-connection random port connects fine (3/3), no reset in the first 3.4 min [skip ci]
- 2026-12-17 16:07 · `6c02127` · docs: 2.99.2 first try — with Chrome-like QUIC off the Hysteria2 handshake got no answer on Vodafone (fallback AWG); with it on the 2.99.1 session lasted 1.4 h with resets every 2-5 min; Chrome-like QUIC likely what lets Xray through [skip ci]
- 2026-12-17 15:33 · `07ff315` · docs: 2.99.2 result — build, security and every real-connection case passed (per-connection port, plain QUIC) [skip ci]
- 2026-12-17 15:20 · `c88b075` · 2.99.2: Hysteria2 port range = random port per connection (udphop perConnRemote) instead of hopping mid-connection, which killed the connection every ~80 s on Vodafone; experimental setting to turn off Xray's Chrome-like QUIC (A/B for the ~3-minute stateless resets the server log traced to unknown connection IDs); Hysteria2 reconnects by itself when the speed limit or that setting changes while connected (the limit is fixed at connection start), and the start log line shows the effective limit; CI real-connection test covers per-connection port and plain QUIC — problems.md #55
- 2026-12-17 15:15 · `c4647fa` · docs: hysteria-server log — every client-side stateless reset is followed 33-44 s later by the server idle-closing the old connection, so the server had NOT closed it: it got a packet with an unknown connection ID; candidates noted (Xray Chrome-parrot QUIC vs Vodafone) [skip ci]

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
- #57 «حد السرعة»: عدّاد الرفع لسه بيتنفخ بعد 2.99.3، وfast.com بيبالغ في الرفع (2.99.4 — 2026-12-17)

---
قواعد تحديث التوثيق: `docs/HANDOFF.md` ← قسم «0) ابدأ من هنا». السكربت: `.github/scripts/update_status.py`.
