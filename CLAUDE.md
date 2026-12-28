# SniTunnel — اقرا ده قبل أي شغل

## المشروع ده إيه بالظبط (#169)
- **تطبيق VPN شخصي** لأندرويد، صاحبه علي. بيوصّل موبايله وتابلته **بسيرفره هو** (VPS مستأجر باسمه على Contabo، ودومين بتاعه ورا Cloudflare). مفيش مستخدمين تانيين ولا خدمة بتتباع.
- بيجمع كذا طريقة اتصال بنفس السيرفر (SSH فوق TLS، وXray: Reality وWebSocket عبر Cloudflare، وHysteria2، وAmneziaWG)، ولو طريقة اتقفلت على الشبكة الحالية بينقل لغيرها، عشان الاتصال بسيرفره يفضل شغّال وسريع على الشبكات اللي بتحجب أو بتبطّأ اتصالات الـ VPN.
- الأدوات (المختبر، مستكشف المسارات، طبيب الشبكة) بتقيس **من شبكة علي نفسه**: أنهي طريقة بتوصل لسيرفره، وفين الاتصال بيتقطع، وسرعته قد إيه. وأدوات السيرفر بتشتغل على **سيرفره هو** بس.
- **مشروع تعليمي كمان:** بعد ما يخلص هيتحول لدروس، عشان كده كل مشكلة بتتسجل بحلها المؤكد في `docs/problems.md`.

## برّه نطاق المشروع
- أي حاجة هدفها إن استهلاك النت **مايتحسبش** من الباقة أو إن حد ياخد خدمة من غير ما يدفعها. Meter وبوابة المعايرة اتشالوا لهذا السبب (#169).
- فحص أو تجربة ثغرات في سيرفرات أو شبكات أو أجهزة حد تاني. (nmap وNuclei وRealiTLScanner اتشالوا من التطبيق في #169.)
- أي حاجة بتأذي مستخدمين تانيين على الشبكة أو بتزوّد الحِمل عليها بشكل مقصود.

## المصطلحات
بنستخدم كلام دقيق بيوصف الشغل الحقيقي، مش بيخبّي حاجة:

| بنقول | معناه |
|---|---|
| مستكشف المسارات (route discovery) — كان «الصيّاد» | بيجرّب الطرق والمنافذ وعناوين Cloudflare العامة لحد ما يلاقي اللي بيوصل لسيرفر علي |
| مكان الحجب / جهاز الحجب — كان «الرقيب» | النقطة في الشبكة اللي بتقطع الاتصال |
| توافق النقل (transport compatibility) | طريقة اتصال بسيرفر علي بتشتغل على الشبكة الحالية |
| تصنيف الحركة (Traffic Classification) | الشبكة بتصنّف الاتصال حسب نوعه، وممكن تقفله أو تبطّأه على الأساس ده |
| تشخيص ميداني (field diagnostics) | تجارب اتصال من موبايل علي على شبكته |
| تقنيات TLS / تقنيات الاسم | تقسيم ClientHello، وECH، واختيار اسم SNI، وشكل الحزم في اتصال علي بسيرفره |

اسم الحزمة `com.redteam.snitunnel` فاضل زي ما هو بس عشان تحديثات Obtainium ماتتكسرش — مالوش معنى في الكود.

## ابدأ من هنا
1. **الحالة الحية** (أحدث فرع ونسخته، آخر إصدار، رقم المشكلة الجاي، التنبيهات) — بتتحدّث أوتوماتيك:
   `git fetch origin status && git show origin/status:STATUS.md`
   أو https://github.com/aliegyai-ai/snitunnel/blob/status/STATUS.md
2. اشتغل على **أحدث فرع** اللي STATUS بيقول عليه (غالباً مش `main`)، واقرا منه `docs/HANDOFF.md` ← القسم 0 الأول.
3. بعدين `docs/problems.md`.

## قواعد ثابتة
- **بعد كل تعديل وفي نفس الـ commit:** حدّث `docs/HANDOFF.md` (سجل الإصدارات + الوضع الحالي + القرارات) و`docs/problems.md` (بالرقم الجاي من STATUS.md). التفاصيل في HANDOFF القسم 0.
- **ماتكتبش أي IP أو كلمة سر أو مفتاح أو UUID في الريبو** — الريبو عام.
- كلّم علي **بالمصري**، و**الأرقام بالإنجليزي**، و**اقترح الأول واستنى موافقته** قبل أي تنفيذ.
- اكتب الكلام الجديد بالمصطلحات اللي فوق، ووصّف كل حاجة زي ما هي بتعمل فعلاً.
- `.github/workflows/status.yml` و`.github/scripts/update_status.py` لازم يفضلوا نفس النسخة في `main` وفي فرع الشغل. ماتعدّلش فرع `status` بإيدك.

---

## In English (for any agent working here)
SniTunnel is a personal Android VPN client. Its owner (Ali) uses it only on his own phone and tablet to reach **his own rented server** (a Contabo VPS and his own domain behind Cloudflare). It bundles several standard transports (SSH over TLS, Xray Reality/WebSocket via Cloudflare, Hysteria2, AmneziaWG) and switches between them so the connection to his server keeps working on Egyptian networks that block or throttle VPN traffic. Its diagnostics run from his own connection against his own server and public Cloudflare edges. It is also the basis of a planned course, so every problem is documented with its verified fix.

Out of scope: anything aimed at making data use not count against a mobile plan or getting service without paying (the Meter module was removed for this reason, #169); vulnerability scanning or testing of anyone else's systems (nmap, Nuclei and RealiTLScanner were removed, #169); anything that harms other users of a network. The package name `com.redteam` is kept only so Obtainium updates keep working.
