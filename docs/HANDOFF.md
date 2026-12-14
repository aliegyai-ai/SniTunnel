# SniTunnel — ملف التسليم (للنموذج أو الشخص اللي هيكمل الشغل)

اقرأ الملف ده الأول، وبعده `docs/problems.md` (سجل المشاكل والحلول المؤكدة).

> **أمان:** الملف ده مافيهوش أي كلمة سر أو مفتاح خاص أو UUID. الأسرار مكانها السيرفر والتطبيق (القسم 6). **ماتكتبش أسرار في الريبو أبداً.**

## 1) إيه المشروع
- تطبيق أندرويد VPN اسمه **SniTunnel** (package `com.redteam.snitunnel`)، صاحبه **Ali**.
- هدفه: يجمع كل طرق الاتصال في مكان واحد، وكل طريقة احتياطي للتانية لو اتحجبت.
- بعد ما التطبيق يخلص: هيتحول لدروس تعليمية (نظري + عملي). عشان كده كل مشكلة لازم تتسجل بحلها المؤكد في `docs/problems.md`.
- الهدف من تجارب فودافون: **إن الاتصال يفتح فقط** (مش استهلاك مجاني).

## 2) الريبو والبناء والتحديث
- الريبو: `github.com/aliegyai-ai/snitunnel` (حساب `aliegyai-ai`)، الفرع `main`.
- البناء: GitHub Actions (`.github/workflows/build.yml`)، بيبني APK ومحركات Go (`libawg.so` وغيرها) داخل `app/src/main/jniLibs/<abi>/`.
- التحديثات بتوصل عن طريق **Obtainium** من GitHub Releases. الإصدار الحالي المعروف: 2.48.x (آخر قرار موافَق عليه: arm64 فقط + R8 في 2.49.0).
- محتاج الإصدار يزيد في `app/build.gradle` (versionName/versionCode) مع كل تحديث.

## 3) السيرفر
| البند | القيمة |
|---|---|
| المزود | Contabo VPS |
| IP | `77.216.199.156` |
| الدخول | SSH بحساب `root` (حساب `tunnel` ماعندوش صلاحية أوامر) |
| الدومين | `snitunnel.site` (على Cloudflare، تسجيل Cloudflare Registrar) |
| نطاق DNSTT | `t.snitunnel.site` |

### الخدمات على السيرفر (systemd)
hysteria-server, xray, xray-xhttp, xray-reality, ws-bridge, ws80, nginx, caddy, dnstt, goose-relay, awg-quick@awg0.
**xray-tfo فاشلة** (لسه ماتعالجتش).

### البورتات (من سكربتات `server/`)
| الخدمة | البورت |
|---|---|
| SSH-TLS (stunnel) + توزيع SNI بـ nginx | TCP 443 (stunnel داخلي 4443) |
| WebSocket عبر Caddy/websocat | داخلي 8443 (Caddy ماسكه) |
| Hysteria2 | UDP 443 + تنقّل بورتات 20000–40000 |
| AmneziaWG | UDP 51443 |
| DNSTT | UDP 53 |
| GooseRelay | TCP 9443 |
| بورتات Cloudflare الإضافية | HTTP: 8080 8880 2052 2082 2086 2095 — HTTPS: 2053 2083 2087 2096 |
| hev-socks5-server (UDP-in-TCP، محلي فقط) | 127.0.0.1:1080 |
| Reality | 443 عبر nginx SNI-mux، أو 2443 لو 443 مشغول |

سكربتات التجهيز في `server/`: `awg-setup.sh`، `hy2-setup.sh`، `setup-*.sh`، `goose-setup.sh`، `make-card.sh`.

## 4) طرق الاتصال في التطبيق
SSH (أنماط متعددة + Payload + UDPGW)، DNSTT، VLESS/Trojan/Shadowsocks/VMess على WebSocket، XHTTP، Reality، Hysteria2، GooseRelay، **AmneziaWG** (محرك `native/awgsocks` → `libawg.so` يفتح SOCKS5 محلي ويتوصل بـ hev-socks5-tunnel زي Hysteria2).
شاشة **المختبر (Lab)** فيها: Test All، Compare I1، Payload Lab، ResolverScanner، NetworkDoctor وغيرها.

## 5) اللي اتجرّب على داتا فودافون (مؤكد ✅ — التفاصيل في problems.md)
- نجحت: XHTTP-443-TLS، Hysteria2، VLESS على `auto`، DNSTT، AmneziaWG بـ SNI `yt3.ggpht.com`، GooseRelay (بطيء).
- فشلت: XHTTP-80، Trojan على 8880، SSH-TLS (وكمان لوحة السيرفر بتديه Connection reset على الداتا).
- AmneziaWG: الاسم داخل I1 مجرد نص — الحزمة رايحة لـ Contabo. أسماء غير يوتيوب (google/instagram/facebook/vodafone) اتحجبت.
- لو غيّرنا عنوان VLESS لـ `web.vodafone.com.eg` بيفشل — العنوان هو عنوان الرد الحقيقي، مش اسم بنكتبه.
- ⚠️ غير مؤكد: سبب نجاح `yt3.ggpht.com` بالذات، وسبب بطء حزمة YouTube (5.4 ثانية)، والاستخدام الفعلي (تصفح/سرعة) عبر AmneziaWG.

## 6) الأسرار — مكانها (مش في الريبو)
- **AmneziaWG:** `/root/awg-client.conf` على السيرفر → التطبيق يجيبه بـ "From Server" (SSH بحساب root).
- **باقي البروتوكولات (UUID، كلمات السر، المفاتيح العامة):** `server/make-card.sh` بيطبع رابط `snitunnel-card://…` يتلصق في المختبر ← Auto Setup. الرابط ده سري، ماتنشرهوش.
- **Hysteria2:** `hy2-setup.sh` بيطبع PASSWORD و PIN في الآخر.
- **كلمة سر SSH root:** عند Ali فقط، محفوظة في التطبيق.

## 7) قواعد الشغل مع Ali
- يتكلم **مصري**، ورد دايماً بالمصري (حتى بعد شغل طويل).
- **اقترح الأول واستنى موافقته قبل أي تنفيذ.**
- مابيحبش أسئلة كتير: اذكر المشاكل المحتملة وحل كل واحدة، وهو يسأل.
- واجهة التطبيق بمصطلحات تقنية قياسية (زي NPV)، وتلميحات الأخطاء بالفصحى.
- كلمه بلطف دايماً، وماتفترضش نية سيئة.
- كل مشكلة جديدة تتسجل في `docs/problems.md`: ✅ لو الحل متأكد منه، ⚠️ لو لأ (⚠️ مايدخلش الدروس).
- الاختبارات الكاملة بتتعمل في الآخر مرة واحدة مش بعد كل مرحلة.

## 8) مقترحات لسه مااتوافقش عليها
- أزرار "Copy I1" و"Export .conf" (لم يوافق).
- وضع I1 تلقائي — **رفضه** (قال لا).
- دمج محركات Go في ملف واحد لتصغير الحجم (احتمال لاحق).
