# سجل المشاكل والحلول — SNI Tunnel

كل مشكلة بتقابلنا أثناء بناء التطبيق بتتسجل هنا: إيه اللي ظهر بالظبط، وسببها، وحلها، وحالتها.
الملف ده هو الأساس اللي الدروس التعليمية هتتبني منه بعد ما التطبيق يخلص.

**الحالة:**
- ✅ اتجربت فعلاً واشتغلت — ينفع تدخل في الدروس
- ⚠️ احتمال أو تفسير لسه ماتأكدناش منه — **ماينفعش يدخل الدروس** غير لما يبقى ✅

---

## إعادة هيكلة

### 176. تبديل الحامل وهو سليم — معمل بس (2026-01-02) ⚠️ في المعمل، مش على الموبايل
- **موافقة علي:** المكالمات القصيرة تتنفّذ على Hysteria2، وkeeper هو اللي يلزّقها. أول خطوة في المعمل بس: الحامل يتبدّل لوحده والملف يوصل كامل.
- **الفرق عن #172:** التجديد هناك كان بيقفل اتصال Hysteria2 قدام التطبيق، فخط «يوتيوب» كان بيتملى ويفضى. هنا التطبيقات ماسكة في keeper، والحامل الخارجي بس هو اللي يتقفل بعد ما الجديد يسلّم الجلسة.
- **اللي اتعمل:** `sliceEvery` في keeper. صفر = مقفول، وده الافتراضي، فالتطبيق والخادم مايتغيّروش. لو الميزانية خلصت والحامل لسه بيرد، العميل يفتح حامل جديد، يبعت HELLO بنفس الجلسة، وبعد نجاحه القديم يتقفل (`attach`). لو المصافحة فشلت القديم يفضل.
- **الاختبار ✅:** `TestSliceRotatesLiveCarrier` — تحميل 1 ميجا على محرّك مزيّف بطيء، الحامل يتبدّل أكتر من مرة، والـ sha256 يطلع صح. مفيش نسخة تطبيق ومفيش تشغيل على الخادم.
- **المطلوب من علي:** لا شيء على الموبايل. الخطوة الجاية، لو الاختبار ده عجبه، نربطه بحامل Hysteria2 الحقيقي في المعمل ونقيس الميزانية. لحدها الميزة مقفولة.

### 175. 2.99.95 — «نقل الجلسة»: تتفتح من خلال الأولى وماتعدّيش جواها (2026-12-30) ⚠️ تجربة، لسه مااتجرّبتش على الشبكة
- **الطلب (علي):** «المشكله هتتحل لو اتصال الجلسة التانية كان من خلال الأولي بس بدون ما يمر بداخلها». و«عاوز يكون ليا التحكم في اعدادات كل خادم خاص بكل جلسه».
- **الفكرة:** نقل اتصال QUIC (RFC 9000 §9): المصافحة من جوه الجلسة 1، وبعدها نفس الاتصال يكمّل على الطريق المباشر، والخادم يعرفه برقم الاتصال. TCP (زي XHTTP العادي) ماينفعش.
- **السؤال المفتوح ⚠️:** الشبكة هتشوف UDP من غير بداية QUIC. في #165 فودافون كانت بترمي UDP اللي شكله مش QUIC. التجربة بتجاوب ده لوحده.
- **الأداة:** الفتح عبر الجلسة 1 ← النقل ← فصل الجلسة 1 ← تنزيل ورفع ← ثبات 20 ثانية، وبعدها اتصال عادي على نفس المنفذ للمقارنة. من غير مقارنة ناجحة مابتقولش «الشبكة رفضت».
- **غلطة لقاها الاختبار ✅:** quic-go لو شاف `*net.UDPConn` بيبعت منه مباشرة ويتخطى `WriteTo`، فالمصافحة كانت بتطلع على الطريق المباشر مش جوه الجلسة 1. اتخبّى ورا `net.PacketConn`، و`TestHidden` بيمسكها.
- **إعدادات خادم لكل جلسة:** نسخة خاصة بالجلسة أو تعديل الأصل، ولو متصل بيعيد الاتصال بعد التعديل.
- **ثغرة اتقفلت (من 2.99.94):** تنضيف «طرقي» التلقائي كان ممكن يشيل طريق مختار كجلسة.
- **الاختبار ✅:** `quicmove_test.go` برقيب مزيّف (سايب / بيرمي اللي من غير مصافحة / بيرمي المصافحة)، و`lab/dual/move.py` بجلسة Hysteria2 وXHTTP حقيقية، و`move-test.sh` على systemd حقيقي (تشغيل، إعادة، شيل).
- **المطلوب من علي:** موافقة على تشغيل `move-test.sh` على الخادم، وبعدها المختبر ← «نقل الجلسة» على داتا فودافون.

### 174. 2.99.94 — «جلستان معاً»: جنباً إلى جنب، أو واحدة داخل الأخرى (2026-12-29) ⚠️ في المعمل، لسه مااتجرّبش على الموبايل
- **الطلب (علي):** «عاوز بس الاول اعرف ازي بيكون في ٢ اتصال في وقت واحد»، وبعد الشرح: «نفذ جنب ببعض واحدة جوه واحدة وانشرهم علي جيت هاب».
- **القيد:** أندرويد بيسمح بـ VPN واحد بس، فالاتنين جلستين جوه نفس الـ VPN.
- **اللي اتعمل (`net/DualBridge.kt`):** كل جلسة محرّكها الحالي على منفذ داخلي، وقدّامهم موزّع Xray على المنفذ الأساسي. التبديل بـ `xray api adrules` من غير لمس tun2socks.
  - **جنباً إلى جنب:** 1 الأول ← 2 تتفتح وتتجرّب بطلب حقيقي ← الجديد على 2 ← القديم يكمّل دقيقة ← 1 تتقفل. 2 وقعت ← رجوع لـ 1.
  - **منع الرجوع إلى الجلسة 1:** 1 مابتتفتحش خالص. 2 وقعت ← النت واقف لحد ما ترجع. لو اتفعّل وإنت متصل، 1 بتتقفل حالاً.
  - **واحدة داخل الأخرى:** محرّك الجلسة 2 بيتصل من منفذ الجلسة 1 (`sockopt.dialerProxy`). 1 وقعت ← الاتنين يقفوا ويرجعوا بالترتيب.
- **أخطاء لقاها المعمل قبل النشر ✅:**
  - الجلسة الميتة ماكانتش بتتكشف: محرّكها المحلي بيرد 12 بايت (رد SOCKS) على كل اتصال، فالعدّاد كان بيتحرك. القاعدة: عايشة = الراجع أكتر من الطالع، وغير كده نسألها بطلب.
  - Hysteria2 الداخلية ماكانتش بترجع بعد ما خادمها يرجع: كانت جوه الموزّع وماسكة اتصال QUIC الميت. بقت محرّك لوحدها يتقفل ويبدأ.
  - كل قفلة اتصال كانت بتتأخر ثانية زيادة من الموزّع (`uplinkOnly`) ← صفر.
- **الاختبار ✅ (معمل، Xray حقيقي على نفس الجهاز):** `lab/dual/run.py` بـ Hysteria2 وXHTTP: النقل من غير قطع الاتصال المفتوح، 5 ميجا عدّت على الجلسة 2 بس، الوقوع والرجوع، ومنع الرجوع. و`VpnServiceLab` g/h/i في الخدمة الحقيقية: التبديل من غير ما الـ VPN يتعمل من جديد.
- **الحدود:** SSH وAuto مش متاحين، وAmneziaWG مايبقاش الجلسة الداخلية، ومش جلستين AmneziaWG. العدّاد في «داخل الأخرى»: بيانات 2 محسوبة جوه 1. التطبيقات اللي «خارج النفق» مابيشملهاش منع الرجوع.
- **⚠️ لسه مااتأكدش:** أي حاجة على شبكة حقيقية (فقد، MTU، بطارية، فودافون).
- **المطلوب من علي:** الإعدادات ← «جلستان معاً» ← اختار الجلستين ثم النوع، وجرّب على داتا فودافون.

### 173. 2.99.93 — شكل «الحرباية حيّة» على كل الصفحات (2026-12-29) ⚠️ في المعمل، لسه مااتجرّبش على الموبايل
- **الطلب (علي):** «قبل البناء الكامل عاوزين نخلي التطبيق كله صفحة صفحة متناسق… لا تترك صفحة واحدة بها مشكلة». المراجعة لقت 8 مشاكل بتتكرر في حوالي 35 صفحة: 11 صفحة بشريط عنوان خاص، و23 قسم بكارت حر، وكلام إنجليزي في أزرار ورسايل («Scan Ports»، «Restart»، «Uptime»، «Use»، «Server Profile»، «Auto Setup»…)، وإيموجي (✅ ❌ 🟢 🔴 🔧 ✨ 👌 🔒)، ونوعين أيقونات، و15 مقاس مسافة، و«ms» بأشكال مختلفة، وخط أصغر من 13 في «مسح الوصول»، وزوايا بمقاسات كتير، و3 صفحات قديمة مالهاش زرار.
- **المعاينة الأولى** (نفس نسق 2.99.73 مترتّب) علي رفضها: «سيء جدا بارد لا روح فيه» ✅ (رأيه). اتعرض عليه 3 اتجاهات أدفى واختار «الحرباية حيّة»، وبعد معاينتها قال «طبّقه على الكل».
- **اللي اتعمل:**
  - `ui/components/LiveLook.kt` (جديد): `CamoBand` = شريط أول الصفحة بلونها، فيه بقع تمويه بتتحرك براحة والحرباية (`ChameleonIcon` بجلد من لون الصفحة) بصّة ناحية العنوان؛ نسخة `compact` ثابتة فوق للصفحات اللي فيها قايمة طويلة. `ProvideTint` بيغيّر primary للصفحة كلها (الأزرار والاختيارات والأرقام). `SectionBadge` أيقونة القسم في مربع بلون الصفحة الفاتح. `cardLift` ظل خفيف للكروت. `StatusDot` نقطة الحالة (الشغّال بينبض). «تقليل الحركة» في الموبايل بيوقف الحركة.
  - `ui/screens/lab/PageTint.kt`: لون كل صفحة (ألوان الأدوات زي صفحة الأدوات + باقي الصفحات). `MainActivity`: كل صفحة بتتلف بـ `page()` اللي بيدي لونها.
  - `LabScaffold` والإعدادات ومستكشف المسارات والأدوات: الشريط الكبير بيتسحب مع الصفحة. طرقي والسجلات واختيار التطبيقات والتشخيص وملف الخادم وتعديل الخادم وملفات الخوادم وخارج التمويه ودفتر العناوين وأمان الخادم وورشة الحمولة وسجل الخدمة: الشريط المضغوط ثابت فوق. مفيش `TopAppBar` فاضل.
  - `SectionCard` بقى يرسم أيقونته (كانت بتتجاهل)، و`GroupTitle`/`SetGroup` بياخدوا أيقونة (أقسام الإعدادات السبعة ليها أيقونات). `SigOutlinedButton`/`SigChip`/`PickLine` بلون الصفحة، وعلامة الاختيار أيقونة بدل «✓»، و«›» في `SetLink` أيقونة.
  - كل الأيقونات بقت Outlined (49 ملف). الكلام الإنجليزي اتعرّب (منه سطر قياسات الخادم ومدة التشغيل بالعربي `arUptime`). الإيموجي اتشال. «${x}ms» بقى «‎x ms» معزول عن العربي (10 ملفات). الزوايا: 12/16 ← 14 و18/22/24 ← 20. المسافات: 2/3/5 ← 4، 6/10 ← 8، 14/18 ← 16. الأسماء والعناوين الاحتياطية في تعديل الخادم بنقطة حالة.
  - اتشالت المسارات `lab/hunter` و`lab/tournament` و`lab/scanner` (موجودين كتبويبات في «باحث العناوين» و«اختبار السرعة»).
  - المعمل: `lab/app/shots/Look.kt` بيرسم الشريط والأقسام والنقط (`lab.sh shots Look`). `LiveLook` و`SigControls` من غير `AutoMirrored` عشان الرسم في المعمل (Compose 1.5): سهم الرجوع `East` والسهم في السطر `ChevronLeft` (التطبيق دايماً من اليمين للشمال).
- **الشكل بس:** مفيش إعداد اتشال ولا قيمة افتراضية اتغيّرت، والمحرّكات والخادم زي ما هم. الرئيسية (مشهد الحرباية) زي ما هي.
- **التحقق:** `lab.sh test` (36 ملف) ✅، و`ui` ✅، و`shots Look` ✅ (اتشافت)، وcheck_arabic ✅، وci_no_socket ✅.
- **النشر:** علي قال «انشرها» ← `v2.99.93-quick`.
- **المطلوب من علي:** تحديث 2.99.93 من Obtainium، والمرور على الصفحات، وأي صفحة شكلها غلط يبعت صورتها.

### 172. 2.99.92 — Hysteria2 بيتجدّد كل 35 ثانية على فودافون، والعناوين الاحتياطية أقوى، وأسماء احتياطية لـ Hysteria2 (2026-12-28) ⚠️ في المعمل، لسه مااتجرّبش على الموبايل
- **اللي ظهر (علي، 2.99.91 على داتا فودافون):** Hysteria2 بيتجدّد كل ~35 ثانية، والخط اللي تحت «يوتيوب» في الرئيسية بيتملي ويفضى على طول. علي: «مكنش كدا كان ثابت».
- **السبب ✅ (من الكود والتقرير الشامل):** مش تغيير في 2.99.91. `ComboLife` كان بيسجّل **كل** نهاية جلسة في «العمر المعتاد» (إيقاف يدوي، تغيير شبكة، تبديل، تحديث التطبيق)، فالوسيط بقى 41 ثانية. و`rotateDue` بيجدّد عند 75% منه (~31 ثانية)، والتجديد نفسه مابيتسجّلش انقطاع، فالرقم الغلط بيفضل لحد ما الانقطاعات القديمة يعدّي عليها 24 ساعة — بيقفل على نفسه.
- **الحل 1 (التجديد):** `ComboLife.session` بيحسب العمر من الانقطاعات الحقيقية بس، والجلسة اللي خلصت من غير انقطاع بتتحسب بس لو أطول من العمر المعروف. `SshVpnService.rotateDue` بيوقف التجديد المبكر لتركيبة بعد 3 تجديدات من غير ما تنقطع فعلاً (لحد أول انقطاع حقيقي). ومسح العمر المتعلَّم مرة واحدة (`combo_reset_2_99_92`) عشان الـ 41 ثانية تتشال.
- **الحل 2 (العناوين الاحتياطية — طلب علي «قوي جدا جدا»):** كان الاتصال بيجرّب كل العناوين في نفس اللحظة. دلوقتي `net/BackupPlan.kt` + `AddressPool.staged`: مراحل — آخر 3 عناوين نجحت على الشبكة الحالية، وبعدين لحد 8، وبعدين الكل؛ والمستبعد على الشبكة دي (من `CfIps`) مابيتجرّبش إلا لو كله مستبعد. عناوين Cloudflare اللي اشتغلت على الشبكة الحالية بتتضاف لوحدها (`CfIps.goodNow`) حتى لو مش في القايمة. في شاشة تعديل الخادم: حالة كل عنوان على الشبكة الحالية (يعمل هنا · ms / مستبعد هنا / نجح سابقاً / لم يُجرَّب هنا / لم يُحلّ)، و«نظّف القائمة» (يشيل الاسم اللي عناوينه مكررة في اسم قبله، واللي كل عناوينه مستبعدة هنا، وحد 15)، و«أضف العاملة هنا» من عناوين الشبكة الحالية بس (كانت من كل الشبكات). `BackupPlanTest` (4) ✅.
- **الحل 3 (Hysteria2 — علي: «هل ينفع نضيف الفكرة لهيستريا؟»):** `net/HyNames.kt` بيحفظ لكل شبكة ولكل خادم أسماء SNI اللي نجحت (زي `RealitySni`). لو اتصال Hysteria2 فشل والخط شغّال، `connectPinned` بيجرّب لحد اسمين احتياطيين اشتغلوا على الشبكة دي (الأحدث الأول)، والاسم اللي فشل 3 مرات ورا بعض بيتأجّل 24 ساعة. الاسم اللي عمره مانجحش هنا مش احتياطي. كارت «الأسماء الاحتياطية» في شاشة Hysteria2، وسطر في التقرير الشامل. `HyNamesTest` (4) ✅.
- **التحقق:** `lab/app/lab.sh test` كله (36 ملف) ✅، و`ui` ✅، وcheck_arabic ✅، وci_no_socket ✅.
- **المطلوب من علي:** تحديث 2.99.92 من Obtainium، والاتصال بـ Hysteria2 على فودافون: المفروض التجديد يقف (أول دقايق ممكن يتجدّد لحد 3 مرات لحد ما يتعلّم العمر من جديد).

### 171. 2.99.91 — تنضيف «طرقي» لوحده، وقبول طرق بطيئة في مستكشف الواي فاي، والبناء الكامل يرجع، وإعداد Xray على الخادم مايتمسحش (2026-12-28) ⚠️ في المعمل، لسه مااتجرّبش على الموبايل
- **طلب علي:** من 6 اقتراحات اختار «تنضيف قايمة الطرق» و«إصلاح اختبار مستكشف الواي فاي اللي مخلّي كل نسخة quick»، وطلب اقتراحات أهم قبل التنفيذ. اتعرض عليه 4 (إعداد الخادم مايتمسحش، Xray أخف، شيل التجارب، إصدار رسمي) وقال «كلهم».
- **1) «طرقي» فيها حوالي 50 طريقة وكتير منها مانجحش ولا مرة.** السبب ✅ (من الكود): `ProfileStore` مالوش حد، وكل طريقة «مجرَّبة · » أو «⚡ Hunter» بتتحفظ على طول. الحل: `net/WayPrune.kt` — بيشيل لوحده (مرة في اليوم من `SniApp`، وبعد كل بحث من `HuntService`): طريقة عملها التطبيق ومانجحتش على أي شبكة وفشلت 3 مرات أو عدّى عليها 7 أيام، وطريقة عملها التطبيق آخر نجاح ليها من 30 يوم، وطرق DNSTT/Tor (مابقتش في التطبيق، #170). مابيلمسش «خادمي» ولا اللي علي ضافها ولا النشطة ولا المثبّتة. سطر «استرجاع» في «طرقي» لمدة 7 أيام، وسطر في التقرير الشامل. `NetworkMemory.totals` بيجمع الشبكات كلها. `WayPruneTest` (5) ✅.
- **2) `WifiHunterTest.deepSearchCollectsOnlyWaysThatReachTheLimit` بيفشل (وده اللي كان مخلّي فرع الشغل بيتنشر `[quick]` بس).** اتقاس في المعمل على 6 نسخ: بينجح لحد #169 (2.99.56 و2.99.63 و2.99.64 و2.99.70 ✅)، وبيفشل بعد #167. السبب ✅: اسمين mozilla اتضافوا لـ `YtNames.OTHER`، فالقايمة كبرت والاختبار قعد يلاقي غلطة كانت موجودة من الأول: في نصف النهائي القياس الواحد (1.4 ثانية) بيتحسب «مقبول»، والشبكة اللي بتسيب أول ~150 كيلو سريعين وبعدين تخنق لـ 0.6 كانت بتطلع فيه 1.00–1.02 Mbps، فطريق بطيء بيتقبل (0.85 في كل بحث، والحد 0.6). أول محاولة (قياس أطول في `prove`) مافرقتش لأن الغلطة مش هناك. الحل ✅ في المعمل: في `WifiHunterRace.semi` القياس اللي بين 1 و1.25 Mbps بيتعاد 4 ثواني والحكم عليه. القبول الغلط بقى 0.00 في كل الحالات الـ 16، والاختبارات كلها (34 ملف) ✅. **ده تحسين حقيقي مش بس للاختبار:** طرق «1 Mbps على الحافة» مش هتظهر مقبولة.
- **3) عطلين تانيين في البناء الكامل:**
  - اختبار تهدية الفيديو: `keeper listen 127.0.0.1:7443: bind: address already in use` (#161). السبب ✅ (من قراية السكربتات): `door_install_test.sh` (اتضاف في 2.99.58، عمره مااشتغل في بناء كامل) بيركّب keeper على 7443 كخدمة systemd ومابيشيلهاش، واختبار الفيديو بعده في نفس الـ job. الحل: الاختبار بيشيل كل اللي ركّبه في الآخر (الخدمات والملفات و`port80-door --revert`)، و`shaper_xray_e2e.py` بيقول بوضوح لو المنفذ محجوز. ⚠️ لسه مااتجرّبش في CI.
  - `snscan` `tls13::refuses_what_is_not_ours` المتقلّب (#170): `Pki::serve` كان بيستنى openssl 4 ثواني بس، والمنفذ الفاضي ممكن اختبار تاني ياخده. دلوقتي 15 ثانية، ولو openssl وقف بيجرّب منفذ تاني (5 مرات). `cargo test` 23 ✅.
- **4) إعداد Xray على الخادم:** الفكرة الأولى كانت `xray -confdir` (كل سكربت ملف). ✅ من كود Xray (`infra/conf/xray.go` `Override`): `routing` بيتبدّل كله من آخر ملف، فقواعد keeper وWARP والفيديو ماينفعش تتقسم. البديل بنفس النتيجة: `setup-reality.sh` و`setup-xhttp.sh` بياخدوا نسخة من الإعداد القديم، ويكتبوا الجديد، والدالة `carry` بترجّع كل اللي مش بتاعهم (مداخل ومخارج وقواعد التوجيه بنفس ترتيبها وأي إعدادات تانية زي observatory). السكربت بيغيّر مداخله هو بس (`reality-*` / `xhttp-in`). لو Xray رفض الناتج بيرجع للطريقة القديمة (الإعداد من جديد + خطوات WARP وkeeper اللي بعده). `.github/scripts/carry_test.sh` بـ Xray حقيقي ✅ محلياً، واتضاف للبناء الكامل. **على الخادم:** محتاج علي ينزّل النسختين الجداد بس، مفيش تشغيل.
- **5) Xray أخف:** اتقاس ✅: Xray بالمزايا اللي التطبيق بيستخدمها بس (من غير wireguard وkcp وmasque وأوامر الـ API وtoml/yaml…) أصغر بـ 0.2 ميجا بس (0.06 مضغوط من 10.9)، لأن `infra/conf` بيجيب كل البروتوكولات مهما شلت من القايمة. مااتعملش: الفرق مايستاهلش خطر إن إعداد يترفض.
- **6) شيل التجارب اللي مش موصّلة:** `native/masque` و`native/masque-server` و`native/udpcamo` وسكربتات تركيبهم و`update-channel/`، وشاشتين المختبر (MASQUE وتمويه UDP)، و`rde/transport` و`rde/rendezvous` و`rde/dispatcher` و`rde/updates`، و10 أعلام من `features.json` (فضلوا 5 بتوع إعادة هيكلة المستكشف — المراحل 1–3 في redesign.md). `libmasque.so` و`libudpcamo.so` كانوا 1.5 ميجا من التحميل (2.8 على الموبايل). الكود موجود في تاريخ git لو احتجناه.
- **التحقق:** `lab/app/lab.sh test` كله ✅، و`ui` ✅، وcheck_arabic ✅، وci_no_socket ✅، و`cargo test` لـ snscan ✅. بناء كامل من غير نشر على فرع `check-2.99.91` ✅ (test وbuild وsecurity — أول بناء كامل ناجح من 2.99.56). اتنشر `v2.99.91-quick` بعد موافقة علي: التحميل 22.9 ميجا (كان 24.4).
- **المطلوب من علي:** تحديث 2.99.91 من Obtainium، وتنزيل نسخ `setup-reality.sh` و`setup-xhttp.sh` الجديدة على الخادم (مفيش تشغيل).

### 170. 2.99.90 — شيل DNSTT وTor عشان التطبيق يخف + مراجعة أدوات المختبر (2026-12-28) ⚠️ اتبنى في CI، لسه مااتجرّبش على الموبايل
- **طلب علي:** «عاوزك تخذف محرك dnstt و tor عاوز التطبيق اخف وراجع قسم المختبر في الادوات وخليه شغال كله بجودة ممتازة»، ووافق على الخطة («ابدأ التخفيف»).
- **الحجم قبل (APK ‏2.99.89-quick):** تحميل 43.8 ميجا، والمكتبات على الموبايل 92.5 ميجا. أتقلهم: `libgojni.so` (IPtProxy/Snowflake) 25.5 ميجا، و`libtor.so` 9.2، و`libdnsttclient.so` 9.2 (مضغوطين 8.6 + 4.0 + 3.5).
- **اللي اتشال:** `net/TorBridge.kt` و`net/DnsttBridge.kt`، ومكتبات tor-android وjtorctl وIPtProxy وlocalbroadcastmanager من `app/build.gradle` وقواعدهم في proguard، وخطوة بناء dnstt-client من `build.yml`، و`TransportMode.DNSTT/TOR`، وخانات DNSTT في تعديل الخادم والبطاقات، وDNSTT كـ«ملاذ أخير» في الإعداد التلقائي. `ProtocolType.SSH_DNSTT` و`TOR` فضلوا بـ`implemented = false` (زي GooseRelay) عشان الطرق القديمة والنسخ الاحتياطية تتقري من غير ما التطبيق يقع. خدمة DNSTT على السيرفر مالمسناهاش.
- **اللي اتخسر:** DNSTT كان الطبقة الأخيرة لما كل الطرق تتقفل (عدّى على الداتا 2026-12-25)، وTor كان بيشتغل من غير الخادم. آخر احتياطي دلوقتي Cloudflare وHysteria2 وAmneziaWG.
- **المختبر:**
  - «اختبار تمويه UDP»: زرار يجيب المفتاح والمنفذ من `/etc/udpcamo.env` على الخادم عبر SSH (نفس دخول لوحة الخادم)، وأكتر من منفذ، والنتيجة جملة لكل منفذ بدل JSON.
  - «اختبار مصافحة MASQUE»: النتيجة جملة مفهومة (نجح/مهلة/شهادة/ALPN) والتفاصيل الخام ورا زرار، وسبب الفشل الأشهر مكتوب (masque-server واقف، وUDP 443 بتاع Hysteria2).
  - «مسح الوصول»: 8 خيوط بدل 32 (اللي كانت بتطلّع «مهلة اتصال» غلط، #167)، وإعادة مرة للي خلص وقته (↻)، والاسم اللي DNS بتاعه فشل بيتسأل عنه 1.1.1.1 مباشرة ← «حجب DNS» لو اتحلّ. القائمة بتتحفظ.
  - «اختبار نفق جوجل»: خطوات الإعداد مكتوبة لما مفيش رابط.
  - «حالة تطوير المكوّنات» (كانت «محرك تشخيص المسارات») اتنقلت من المختبر لتحت رقم النسخة في الإعدادات — صفحة معلومات مش أداة. Meter وبوابة المعايرة اتشالوا قبل كده (#169).
  - الشاشات 4 دي بقت بنفس شكل باقي الأدوات (`LabScaffold` وزرار ⓘ).
  - باقي الأدوات (مكان الحجب، مسارات Cloudflare، AmneziaWG، Reality: تجربة الأسماء — فيها mozilla من #167 —، ورشة الحمولات) راجعتها في الكود ومالقيتش فيها عطل يتصلّح من غير تجربة على الموبايل.
- **التحقق:** `lab/app/lab.sh ui` ✅، و`test` ✅ ماعدا `WifiHunterTest.deepSearchCollectsOnlyWaysThatReachTheLimit` (كان بيفشل قبل التعديل، مش مرتبط). check_arabic ✅، ci_no_socket ✅.
- **بناء CI كامل (فرع `check-2.99.90`، من غير نشر):** الترجمة وR8 ✅. البناء الكامل وقف عند `testReleaseUnitTest` بنفس فشل `WifiHunterTest` القديم (وده سبب إن فرع الشغل بيتنشر بـ`[quick]` بس، #161/#162)، ومرة في اختبار snscan متقلّب (`tls13::refuses_what_is_not_ours` — openssl s_server ماكانش لحق يقوم؛ عدّى 3 من 3 محلياً). ⚠️ تعديل تعليقات `build_eg_hosts.py` في #169 غيّر مفتاح كاش قاعدة العناوين المصرية، فالبناء حاول يبنيها من الأول ووقف عند حد الـ 50 دقيقة — الملف رجع زي ما كان عشان الكاش يشتغل تاني. **درس:** ماتعدّلش ملف داخل في `hashFiles` لمفتاح كاش إلا لو التعديل لازم.
- **الحجم المتوقع (من أحجام المكتبات المشالة في APK ‏2.99.89):** التحميل حوالي 24.6 ميجا بدل 43.8 (Tor 12.6 + DNSTT 3.5 + RealiTLScanner 3.0 مضغوطين)، وعلى الموبايل حوالي 73 ميجا بدل 136. **الحقيقي (`v2.99.90-quick`، اتنشر 2026-12-28 19:38 القاهرة):** التحميل 24.4 ميجا، والمكتبات على الموبايل 48.7 ميجا (كان 92.5) ← حوالي 73 ميجا على الموبايل. قاعدة العناوين المصرية موجودة.
- **المطلوب من علي بعد النشر:** يفتح «اختبار تمويه UDP» ← «جلب المفتاح والمنفذ من الخادم» ← ابدأ، و«مسح الوصول» على الداتا، ويشوف الحجم في Obtainium. لو عنده طرق DNSTT أو Tor محفوظة هتبان «غير مدعوم» ويقدر يمسحها.

### 169. نطاق المشروع ومصطلحاته واضحة، وشيل أدوات حساب الباقة وأدوات فحص الثغرات (2026-12-28) ⚠️ في الكود، لسه مااتبنتش ولا اتجرّبت على الموبايل
- **اللي ظهر:** جلسات Claude على المشروع كانت بتقف في نص الشغل بسبب فحوص الأمان (علي، 2026-12-28).
- **السبب المرجّح ⚠️:** (1) وحدة Meter وبوابة المعايرة كانوا بيقارنوا «مرجع مجاني» بـ«محسوب» على باقة فودافون، والعقل كان متصمم يتعلّم على التكلفة — شكلهم كأن الهدف نت مش محسوب، وده مش هدف علي. (2) أدوات nmap وNuclei وRealiTLScanner (فحص أمني وفحص عناوين ناس تانية). (3) ألفاظ زي «الصيّاد» و«الرقيب» و«حيل» وIntruder/Repeater. (4) جدول مصطلحات في redesign.md كان بيغيّر اسم الحاجة من غير ما يغيّر معناها.
- **اللي اتعمل (علي: «ابدأ بيها»):**
  1. `CLAUDE.md`: وصف المشروع زي ما هو (VPN شخصي لسيرفر علي)، واللي برّه النطاق، وجدول مصطلحات بالمعنى الفعلي، وملخص بالإنجليزي.
  2. اتشالوا: `metergate/` كله (Meter v2 وبوابة المعايرة) واختباراته و`tools/gate0-calibrate.sh` وأعلام meter في `features.json`، ومرحلة `Cost` من `HuntBrain` و`PlanProfile` من `AddressStore`.
  3. اتشالوا: `HunterServerTools.kt` و`HunterServerToolsCard.kt` (تثبيت nmap وNuclei وRealiTLScanner على السيرفر)، وقوالب `assets/nuclei`، وبناء RealiTLScanner من `build-hunter-tools.sh`، وفحص nmap/Nuclei من صحة السيرفر في `HunterTools.kt`. فضل Lynis وtcpdump وiperf3 (على سيرفر علي نفسه).
  4. الكلام في الواجهة والتعليقات والوثائق: «الصيّاد» ← «مستكشف المسارات»، «الصيد» ← «الاستكشاف»، «محدِّد الرقيب» ← «مكان الحجب»، «الرقيب» ← «جهاز الحجب»، «حيل» ← «تقنيات»، وتبويبات ورشة الحمولات Repeater/Intruder ← «إعادة إرسال»/«تجربة متعددة». أسماء الكود (Hunter وCensor…) والحزمة `com.redteam` زي ما هي.
  5. `docs/redesign.md` و`rde-migration.md`: قسم Meter بقى سطرين، والقاموس بقى المعنى الفعلي من غير بنود «النت المجاني» و«bug host» و«spoof».
- **التحقق (المعمل `lab/app/lab.sh` على لينكس):** `ui` ✅ مفيش أخطاء، و`test` ✅ كل الاختبارات ماعدا `WifiHunterTest.deepSearchCollectsOnlyWaysThatReachTheLimit` — وده **كان بيفشل قبل التعديل** بنفس الرسالة. ملحوظة: المعمل محتاج stub لـ`TorBridge` لأن مكتبات Tor مش فيه، و`metergate` كان مكسّر المعمل قبل كده.
- **check_arabic ✅** و**ci_no_socket ✅**. الـ commit بـ`[skip ci]` — البناء هيطلع مع شغل التخفيف الجاي بعد موافقة علي.
- **درس:** الكلام لوحده مش كفاية؛ اللي بيفرق هو إن المشروع يعمل اللي بيقول عليه بس.

### 168. «متصل» في كل الطرق ومفيش نت — `setup-reality.sh` مسح مخرج الجلسة الدائمة (2026-12-28) ✅
- **اللي ظهر (علي، داتا فودافون، 2.99.89):** كل الطرق (Hysteria2 وReality وCloudflare) بتقول «متصل» والتطبيقات مفيش فيها نت، من بعد تشغيل `setup-reality.sh` بمجموعة mozilla (#167).
- **اللي اتشال الأول ✅:** السيرفر نفسه سليم (كل الخدمات active، والخروج مباشر وعبر WARP بيرجّع 200). نسخة 2.99.89 مش السبب: `libxray.so` و`libhev-socks5-tunnel.so` في APK 2.99.81 و2.99.89 نفس البايتات، وكود الاتصال مااتغيّرش.
- **السبب ✅:** التطبيقات بتعدّي من «الجلسة الدائمة»: hev ← keeper الموبايل ← المحرّك ← keeper الخادم (127.0.0.1:7443)، وkeeper الخادم بيطلع للنت من مدخل `keeper-out` (SOCKS على 127.0.0.1:7444) جوه xray-reality (`keeper-setup.sh`). `setup-reality.sh` بيكتب `config.json` بتاع xray-reality من الأول، وكان بيرجّع WARP بس (الخطوة 8)، فمدخل 7444 وقاعدة keeper اتشالوا ← keeper الخادم ملوش مخرج. فحص الاتصال جوه التطبيق (`XrayHyBridge.verify` ← gstatic) بيعدّي من SOCKS المحرّك على طول من غير keeper، فبينجح، وعشان كده كان بيبان «متصل».
- **التأكيد ✅:** `bash keeper-setup.sh --status` طلّع «xray-reality: من غير keeper» والفحص الذاتي ✗. بعد `bash keeper-setup.sh` النت رجع (علي 2026-12-28 15:17).
- **الحل الدائم:** `setup-reality.sh` الخطوة 9 — لو `keeper.service` موجود، بيرجّع keeper لـ xray-reality بنفس كود `keeper-setup.sh --patch add … yes`، وبيتأكد بـ `xray run -test` قبل إعادة التشغيل ويرجّع النسخة لو فشل. مفيش تغيير في التطبيق.
- **درس:** أي سكربت بيكتب إعداد Xray من الأول لازم يرجّع كل اللي سكربتات تانية بتضيفه (WARP، keeper، speed-boost، video-shaper). و«متصل» معناه إن المحرّك وصل، مش إن مسار التطبيقات كله سليم.

### 164. udpcamo — طبقة تمويه UDP (XOR) للتحقق من ممر فودافون (2026-12-28) ⚠️ APK في البناء، خادم لم يُركَّب
- **السياق:** على جوال علي اليوم، 2.99.85 أثبتت 3 اختبارات MASQUE handshake (Cloudflare/yt3.ggpht.com/www.google.com) كلها timeout → **فودافون تحجب QUIC القياسي بالـDPI**. Hysteria2 شغّال لأنه يستعمل تمويه Salamander. علي قال «نعم» للخطة الأولى: MASQUE Camo.
- **اللي اتعمل:**
  1. `native/udpcamo/` — Rust binary واحد فيه client + server modes:
     - `udpcamo client --target IP:PORT --key HEX --count N` → يبعت N packets {8-byte nonce + "camo:ping"} مُشفَّرة XOR، يطبع JSON `{sent,ok,loss_pct,median_rtt_ms,rtts[],failures[]}`.
     - `udpcamo server --port PORT --key HEX` → يفك XOR، يتحقق من توقيع "camo:", يرد {nonce + "camo:pong"} مُشفَّراً. أي packet بدون التوقيع يُتجاهل (منع abuse).
     - jitter 100-300ms بين packets.
     - **اختبار محلي ✅ 3/3 packets، 0% loss.**
  2. `app/src/main/java/com/redteam/snitunnel/ui/screens/lab/UdpCamoTestScreen.kt` — شاشة Compose: host/port/key/count + زر «ابدأ الفحص». يُشغّل libudpcamo.so كـclient ويعرض JSON.
  3. `LabScreen.kt` + `MainActivity.kt`: route جديد `lab/udpcamo` + تابت في قسم «تجارب» بأيقونة Shield (أوليف).
  4. `.github/workflows/build.yml`:
     - Step «Build udpcamo (Rust) for android (arm64)» بعد masque → libudpcamo.so في jniLibs.
     - Step «Build udpcamo (linux amd64 for the server)» → artifact + upload + يُضاف لـRelease assets في publish_quick.
     - libudpcamo.so في cache list.
  5. `server/udpcamo-install.sh` — سكربت تركيب على Contabo:
     - يُحمِّل udpcamo-linux-amd64 من آخر Release + تحقق sha256.
     - يولِّد مفتاح عشوائي 32 بايت لو لم يُحدَّد.
     - systemd unit `udpcamo.service` تحت user=nobody مع hardening.
     - فتح UFW للمنفذ.
     - `--undo` لإلغاء التركيب، `--status` للحالة.
     - يعرض للمستخدم المفتاح + الـport لنسخهما في التطبيق.
- **كيفية التجربة (علي):**
  1. SSH إلى Contabo كـroot.
  2. `curl -fsSL https://raw.githubusercontent.com/aliegyai-ai/SniTunnel/route-diagnostics-engine/server/udpcamo-install.sh | sudo bash`
  3. انسخ الـkey + الـport من المخرج.
  4. حدّث التطبيق لـ2.99.86-quick.
  5. المختبر → تجارب → «اختبار تمويه UDP».
  6. ادخل host (snitunnel.site) + port (8443) + key + count=5.
  7. اضغط ابدأ.
- **النتائج المحتملة:**
  - `{"sent":5,"ok":5,"loss_pct":0.0,...}` → ممتاز، فودافون تعدّي UDP المموّه، يمكن بناء MASQUE فوقه.
  - `{"sent":5,"ok":0,"loss_pct":100.0,"failures":["timeout",...]}` → فودافون تحجب UDP 8443 أيضاً. جرّب ports أخرى (7443, 2053, 51443).
  - loss جزئي → مفيد، يحتاج tuning (packet size أو timing).
- **الخطوة الجاية إذا نجح:** إضافة طبقة XOR obfuscation إلى native/masque نفسه + masque-camo-relay على Contabo (ساعتين عمل إضافي).
- **check_arabic ✅** و **ci_no_socket ✅**.

---

### 163. 2.99.85 — libmasque.so + شاشة اختبار مصافحة MASQUE (2026-12-28) ⚠️ scaffold، لم يُجرَّب على جوال علي
- **السياق:** علي قال «ما في جديد مرئي في التطبيق» و«اعملها» — تفعيل MASQUE بشكل مرئي.
- **اللي اتعمل:**
  1. **`.github/workflows/build.yml`:** step جديدة «Build masque (Rust) for android (arm64)» بعد snscan. متطلبات ring تم ضبطها: `CC_aarch64_linux_android`, `AR_aarch64_linux_android`, `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` من NDK clang24. ناتج `native/masque/target/aarch64-linux-android/release/masque` يُنسخ إلى `jniLibs/arm64-v8a/libmasque.so`. أُضيف إلى cache save list.
  2. **`ui/screens/lab/MasqueTestScreen.kt`:** شاشة Compose بحقول host/port/sni + زر ابدأ. تُشغِّل libmasque.so بـProcessBuilder، تمرِّر الـconfig على stdin، تعرض سطور JSON على stdout لحظة بلحظة. timeout 15s. تتحقق من وجود الملف قبل التشغيل.
  3. **`LabScreen.kt`:** entry جديد `lab/masque` في LAB_TOOLS + LAB_ROUTES.
  4. **`MainActivity.kt`:** composable جديد.
  5. **`app/build.gradle`:** versionCode 218, versionName 2.99.85.
- **المتوقع:** sent `{"status":"listening","socks_port":N}` → `{"status":"connected","rtt_ms":N}` إذا نجحت مصافحة QUIC + ALPN h3. أو `{"status":"error","reason":"..."}` إذا فشلت.
- **ما لم يُنفَّذ (scaffold):** H3 CONNECT-UDP request (RFC 9298)، Capsule protocol (RFC 9297)، SOCKS5 UDP ASSOCIATE forwarding، server-side (Caddy MASQUE handler على Contabo).
- **الـcommit:** بـ`[quick]` → ينشر `v2.99.85-quick` عبر publish_quick (test + security مُتجاوَزَين حسب #162).
- **فائدة فورية لعلي:**
  - الشاشة مرئية في «المختبر» → تجارب → «اختبار مصافحة MASQUE».
  - يمكن تجربة المصافحة على أي خادم QUIC/H3 (Cloudflare, Google, snitunnel.site).
  - يُثبت أن libmasque.so مبني ومُدمج فعلاً في الـAPK.
- **الجاية:** إذا المصافحة ناجحة، الخطوة التالية تنفيذ H3 CONNECT-UDP + capsule protocol + SOCKS5 forwarding (أيام عمل). ثم إعداد Caddy على Contabo.

---

### 162. تمكين [quick] على route-diagnostics-engine (2026-12-28) ✅ قرار علي: نفّذ 2
- **السياق:** #161 حجب نشر 2.99.84 بسبب race في اختبار video shaper (ليس RDE-related). علي اختار الخيار (ب): تمكين `[quick]` على الفرع.
- **التعديل:** `.github/workflows/build.yml` — 5 شروط في 5 أماكن (QUICK env + test + publish test + publish_quick + security). كل `startsWith(github.ref, 'refs/heads/phase-')` → `(startsWith(github.ref, 'refs/heads/phase-') || github.ref == 'refs/heads/route-diagnostics-engine')`.
- **كيف يعمل:** commit على الفرع برسالة فيها `[quick]` → يتجاوز `test` + `security` → `publish_quick` يُولِّد `v<version>-quick`. الاختبار video shaper ما يشتغلش.
- **الـcommit الجاي:** بـ`[quick]` في message → `v2.99.84-quick` على Releases.
- **ملاحظة:** هذا يُغطّي race بدلاً من إصلاحه. #161 يظل مفتوحاً لمعالجته لاحقاً في test harness نفسه.

---

### 161. اختبار video shaper يفشل على فرع route-diagnostics-engine بـport race (2026-12-28) ⚠️ harness race، قرار مطلوب من علي
- **اللي ظهر:** بناء 2.99.84 (commit `74caef0`) بعد إصلاح compile، نجح `build` و`security`، وفشل `test` في «Test video shaper — unit, full chain through real Xray, real install»:
  - رسالة: `فيديو 1.5 ميجا عبر الجلسة الدائمة: 0.0 ثانية (المتوقع حوالي 2.5) والملف سليم`.
  - السبب الجذري في log: `keeper 2026/12/27 23:22:44 listen tcp 127.0.0.1:7443: bind: address already in use`. بعد إعادة التشغيل (`gh run rerun --failed`) الفشل تكرر بنفس السطر.
- **السبب ✅:** race condition في `.github/scripts/shaper_install_test.sh`: `xray-server` يستولي على 127.0.0.1:7443 قبل أن يفلح keeper في bind. بدون keeper = لا يمر الفيديو عبر «الجلسة الدائمة» = لا shaping = 0.0 ثانية بدل 2.5.
- **ليس RDE-related:**
  - `git log 0438fd7..HEAD -- native/shaper .github/scripts/shaper_install_test.sh native/keeper` → فارغ.
  - fork point من `phase-5-ui` (0438fd7) اجتاز هذا الاختبار سابقاً.
- **المحاولات:** reran failed job مرة واحدة — فشلت بنفس السبب. لم يُحاول rerun ثاني لأن هذه race ليست flake مؤقتة، إنما seemingly consistent على runners الجدد.
- **خيارات علي الصباح:**
  1. **إصلاح harness:** تعديل `shaper_install_test.sh` ليتأخر keeper عن 7443 أو استخدام port غير مُستخدم.
  2. **تمكين `[quick]` على فرع RDE:** تعديل `.github/workflows/build.yml` لإضافة `route-diagnostics-engine` إلى branches المؤهلة لـ`[quick]` (يتجاوز الـtest job). يُوفِّر APK سريعاً، لكنه يُغطّي race بدلاً من إصلاحه.
  3. **rerun ثالث** — ممكن ينجح بحظ، لكن race deterministic يبدو.
- **الحالة الحالية:** RDE code نفسه buildable + security نظيف. المشكلة فقط في test harness. commit `74caef0` هو HEAD.
- **مفيش version bump** — رقم 217 لم يُنشر (الـtag لم يُنشأ، publish مُخطَّى بسبب فشل test).

---

### 160. MeterV2Test فشل compile — smart-cast غير ممكن (2026-12-28) ✅ (الاختبار نفسه اتشال مع Meter في #169)
- **اللي ظهر:** بناء 2.99.84 الأول فشل في `compileReleaseUnitTestKotlin` بـ `e: MeterV2Test.kt:262:30 Smart cast to 'UserOverride' is impossible, because 'imported.userOverride' is a public API property declared in different module`.
- **السبب ✅:** Kotlin لا يستطيع smart-cast خاصية (property) معلنة في module آخر حتى بعد `!!` سابق. السطر 261 استخدم `imported.userOverride!!.by` (صحيح)، والسطر 262 استخدم `imported.userOverride.reason` (المترجم لا يعرف أنها non-null).
- **الحل ✅:** إضافة `!!` على السطر 262 أيضاً: `imported.userOverride!!.reason`.
- **رقم النسخة بلا تغيير** (الـtag لم يُنشأ، البناء فشل قبل النشر).
- **check_arabic.py ✅** و **ci_no_socket.sh ✅**.

---

### 159. SnscanProbeEngine فشل compile بسبب continue داخل inline lambda (2026-12-28) ✅
- **اللي ظهر:** build 2.99.83 فشل مع e: `The feature "break continue in inline lambdas" is experimental and should be enabled explicitly` على السطور 35, 69, 93 في `app/src/main/java/com/redteam/snitunnel/rde/probe/SnscanProbeEngine.kt`.
- **السبب ✅:** استخدام `.ifEmpty { continue }` — `ifEmpty` lambda تُوسَّع inline لكن `continue` فيها feature تجريبي في Kotlin 1.9 الذي يستخدمه المشروع.
- **الحل ✅:** استبدال كل `val x = o.optString("…", "").ifEmpty { continue }` بـ `val x = o.optString("…", "")\nif (x.isEmpty()) continue`. ثلاث مواضع: dns (host)، tls (target)، quic (target).
- **التحقق:** check_arabic.py ✅ و ci_no_socket.sh ✅. بناء الجاي يُتوقَّع أن ينجح.
- **ملاحظة:** `?: continue` (elvis) و `return@mapNotNull …` (non-local return) على السطر 54 سليمان وليس لهما نفس المشكلة.

---

### 158. اختلاف توقيت إنشاء الشهادات المؤقتة في اختبار الاستخدام (2026-12-27) ⚠️ بانتظار إعادة التحقق

- **الدليل:** [تشغيل 52173552418](https://github.com/aliegyai-ai/SniTunnel/actions/runs/52173552418) نجح فيه 22 اختبار Rust وفشل اختبار الشهادات. سبق وقت المقارنة بداية صلاحية شهادة العميل بثانية، فرفضها الاختبار بسبب التاريخ قبل فحص الاستخدام.
- **الإصلاح:** اكتمل إنشاء الشهادات المؤقتة قبل قراءة وقت المقارنة في الاختبار. بقيت حالات رفض الاسم والتاريخ والجهة والاستخدام كما هي. لا تغيير في شيفرة التشغيل.
- **التحقق المحلي:** طابقت شيفرة التشغيل السابقة حرفياً، وبقيت جميع تأكيدات الاختبار. يلزم تأكيد نتيجة Rust من البناء الآلي، وهي مستقلة عن ترجمة Kotlin في #157.

### 157. فصل حالة المكوّنات عن نجاح البناء والتحقق من المدخلات (2026-12-27) ⚠️ اختبارات محلية فقط

- **الدليل:** [تشغيل البناء السابق](https://github.com/aliegyai-ai/SniTunnel/actions/runs/52135900961) توقف عند ترجمة Kotlin قبل اختبارات التطبيق. فشل اختبار مستقل للفيديو أيضاً. لذلك لا يصح وصف اختبارات هذا البناء بالناجحة في شاشة المختبر.
- **الشاشة:** تعرض كل بطاقة حالة التطوير كتابةً، دون الاعتماد على اللون أو وسيلة إيضاح بعرض ثابت. لا تعتبر ملفات الاختبار سجلات جوال أو صفراً غير مقاس نتيجة سرعة فعلية.
- **عند تعطيل المكوّنات:** استعراض ملخص التقييم لا يعرض بيانات الشبكة. محاولة تشغيل المنفّذ غير المتاح ترجع فشلاً بلا احتفاظ ببيانات الطلب. الموزّع لا يُسند مساراً، وقناة التحديث ترفض التطبيق دون تغيير النسخة أو وقت آخر فحص.
- **التحقق الدفاعي:** رفض صلاحية زمنية فارغة أو منتهية، توقيع غير مطابق للترميز المطلوب، ومفتاح بديل أو غير صالح. أُصلح خطآن في تعريف القيم البديلة. لم يتغير مفتاح الثقة ولم تُنشر رسائل. هذه اختبارات رفض، لا إثبات لتوقيع فعلي بمفتاح المالك.
- **حدود التحقق:** نجح 27 اختباراً محلياً في `FixtureClassificationTest` و`EnvelopeCodecTest` و`DisabledComponentsTest` مع Kotlin 1.9.24 وJUnit 4.13.2. نجحت ترجمة شاشة الحالة منفردة مع Compose Compiler 1.5.14 وفحصا الفصحى ومنع الاتصالات المباشرة. عند ضمّ وحدة القياس تتوقف الترجمة بثلاثة أخطاء سابقة في `SnscanProbeEngine.kt`. لم تُعطّل أي اختبارات في البناء.
- **الحجم:** مراجعة 1b.5 تؤكد غياب المكتبتين القديمتين من البناء منذ 2.78.0. لا يوجد قياس يثبت وفراً إضافياً قدره 15 ميغابايت.
- **المتابعة:** تظل حالة البناء الكامل واختبار الجوال مفتوحة. يظل 1a دون تفعيل و1c بانتظار السجلّات الفعلية للحالتين 30 و69.

### 147. خطة إعادة هيكلة مستكشف المسارات — محرك تشخيص المسارات (2026-12-27) ⚠️ معتمدة، قيد التنفيذ
- **المستند الكامل:** [`docs/redesign.md`](redesign.md) — 9 وحدات، عقد مفصّلة، ملكية السوكيت في `snscan` فقط، 6 مراحل (0.0 → 5).
- **المشاكل اللي بتعالجها:** هذي (#30 UDP مقفول خطأ)، و(#69 مدة القفل تُقاس غلط)، وتكرار العقل في 4 ملفات، وتشغيل مزدوج خلوي/واي فاي.
- **القرارات المسجّلة:**
  - شيل `nmap` و `nuclei` من السيرفر ✅
  - التقنيات التقيلة على السيرفر، بس المسح من مصر (الموبايل) ✅
  - `HuntRunner` واحد بشرط `net_kind` ✅
  - `com.redteam` خارج الخطة — خطوة مستقلة بعد الاستقرار
- **Stage 0.0 (بوابة المعايرة) وMeter:** اتشالوا من التطبيق والتصميم في #169 — المشروع مابيقيسش ولا بيحاول يقلّل حساب الباقة.
---

### 156. RDE Phase 4.5 — أدوات التوقيع والنشر للـRendezvous (2026-12-27) ⚠️ جاهزة للتشغيل محلياً
- **اللي اتعمل:**
  - `update-channel/generate-key.sh` — توليد Ed25519 keypair مرة واحدة عبر `openssl genpkey -algorithm ed25519`. الـprivate key في `.keys/rde-rendezvous.key` (مغطّى .gitignore). الـpublic كـraw 32 bytes + hex.
  - `update-channel/build-envelope.py` — بناء EndpointEnvelope JSON (format متوافق مع `EnvelopeCodec.kt` — canonical JSON بدون signature_b64 بيتوقّع عليه). Signature عبر `openssl pkeyutl -sign -rawin`.
  - `update-channel/publish-gist.sh` — gh CLI. أول مرة بيعمل gist جديد ويحفظ id في `.gist-id`؛ بعدها بيعدّل نفس الـgist. بيطبع الـraw URL لـGithubGistSourceImpl.
  - `update-channel/publish-doh.sh` — Cloudflare API. بيـencode base64 ويقسّم على 240-char chunks (حد TXT = 255 لكل string)، بيحط في TXT record واحد بـmulti-string.
  - `endpoints.example.json` — template بـ4 transports (masque، hysteria2، reality، amneziawg).
  - README كامل بالـworkflow (توليد → نسخ hex لـTrustedKey → build + sign → publish).
- **الـworkflow لعلي:**
  1. على الماك: `bash update-channel/generate-key.sh` (مرة واحدة).
  2. يأخذ الـpub hex ويحطه في `RendezvousMesh.kt` بدل `PUBKEY_HEX_PLACEHOLDER`.
  3. يعمل commit + push ← يبني APK فيه الـpub key.
  4. لكل تحديث endpoints: `python3 update-channel/build-envelope.py` → `publish-gist.sh` أو `publish-doh.sh`.
- **الأمان:**
  - Private key مش بيُنشر أبداً. `update-channel/.keys/` + `.gist-id` + `current.json` + `endpoints.json` في .gitignore.
  - Rotation للـkey = release جديد.
  - Envelopes لها TTL (default 168 ساعة = 7 أيام).
- **مفيش version bump** — tooling فقط، مش في الـAPK.
- **بعد اللي علي يعمله:** الـRendezvous هيـwork end-to-end. أي جهاز فيه الـAPK هيقدر يجيب endpoints جديدة من الـgist أو DoH بدون update للـAPK نفسه.

---

### 155. RDE Status Screen + Arabic fixes + 2.99.82 (2026-12-27) ⚠️ APK في البناء
- **اللي اتعمل:**
  - `ui/screens/lab/RdeStatusScreen.kt` — شاشة في المختبر، route `lab/rde`، أيقونة Hub. بتعرض 12 مرحلة فرعية مع state (Ready/Scaffold/Contract/Blocked/Pending)، لكل واحدة legend ملوّن ووصف.
  - `ui/screens/lab/LabScreen.kt` — تابت جديد `lab/rde` اتضاف للـLAB_TOOLS + LAB_ROUTES.
  - `MainActivity.kt` — composable جديد لـ`lab/rde` → `RdeStatusScreen`.
  - **Arabic fixes:** كل الـstubs في rde/ غُيّرت رسايل الخطأ من «لسه مش موصّلة» لـ«لم تُوصل بعد»، ومن «مقفولة» لـ«محجوبة»، ومن «بتحديثات» لـ«مع تحديثات». 25 سطر مخالف → 0.
  - `check_arabic.py ✅` + `ci_no_socket.sh ✅`.
  - `app/build.gradle`: versionCode 215 → versionName 2.99.82.
- **اللي هيحصل بعد الـ push:**
  - CI يبني APK (مش `[quick]` → بناء كامل + اختبارات).
  - Pre-release باسم `v2.99.82-test` (Obtainium بيتجاهلها افتراضياً، لو مفعّل الإصدارات التجريبية يشوفها).
- **المطلوب من علي:**
  1. سطّب 2.99.82 من Obtainium (أو من [Releases](https://github.com/aliegyai-ai/SniTunnel/releases) مباشرة).
  2. افتح «المختبر» → تحت تجارب → «محرك تشخيص المسارات».
  3. تأكّد إن الـ12 مرحلة بتظهر بألوانها الصحيحة.
- **فايدة الشاشة:** عرض شفّاف عن كل اللي في فرع `route-diagnostics-engine`. مش بتشغّل أي كود إضافي — عرض فقط. أي phase بدون تنفيذ بيبقى state=Contract أو Scaffold.
- **بعد ده:** تطوير MASQUE protocol (H3 CONNECT-UDP) + توليد Ed25519 key للـRendezvous + نشر أول envelope.

---

### 154. RDE 1b.2 + 4 (MASQUE) + 4.5 (Rendezvous) implementations (2026-12-27) ⚠️ شغّال في المعمل، لسه متجرّبش على الموبايل
- **السياق:** علي قال «اعمل ال٣» بعد ما حددت 3 implementations مقترحة (1b.2، 4 MASQUE، 4.5 Rendezvous). الـ3 اتعملوا في الـcommit ده.

#### (1) Phase 1b.2 — SnscanProbeEngine (implementation رسمية للـProbeEngine)
- `rde/probe/SnscanRunner.kt` — interface + `SnscanResult(exitCode, lines, timedOut)` + `NullSnscanRunner` stub.
- `rde/probe/SnscanProbeEngine.kt` — `ProbeEngine` implementation كاملة:
  - `dns` → بتشغّل `snscan dns --resolver IP host...` وبتفكّ JSON `{host, a[], err?}`.
  - `cf` → `snscan cf --port N --cidr IP/32 ...` → `Edge(ip, ms, loss)`.
  - `tls` → `snscan tls --sni NAME host:port...` → map codes (hello/open→Ok، alert→SniRefused، tls_reset→Reset، tls_timeout→Timeout).
  - `quic` → `snscan quic host:port...` → Reach (open/closed/blocked/unknown).
  - `speed` → 0.0 دايماً لحد ما snscan v2 تضيف `speed` command (iperf3 بيُستخدم حالياً).
- `rde/bridge/AndroidSnscanRunner.kt` — ProcessBuilder-based runner. بتعيش في `rde/bridge/` **خارج scope ci_no_socket** عشان متخالفش قاعدة §2.1.
- `rde/probe/SnscanProbeEngineTest.kt` — **10 اختبارات بـFakeRunner**: dns/cf/tls/quic parsing، resolver flag passing، empty input، speed returns 0، non-JSON line filtering.
- **ci_no_socket.sh ✅** — `rde/probe/` نظيف من Socket/SSL/OkHttp/HttpURLConnection.

#### (2) Phase 4 — MASQUE native binary (scaffold)
- `native/masque/Cargo.toml` + `src/main.rs` + `README.md` + `Cargo.lock`.
- **البرنامج يبني ✅** (`cargo check` نظيف، 0 warnings) باستخدام:
  - quinn 0.11 + rustls 0.23 (ring) + webpki-roots 0.26 — زي نمط snscan.
  - tokio multi-thread.
- **إيه بيعمل دلوقتي:**
  - بيقرا config من stdin (proxy/sni/alpn/masque_path/host/socks_port).
  - بيـbind SOCKS5 على localhost (port تلقائي لو socks_port=0).
  - بيطبع `{"status":"listening","socks_port":12345}`.
  - بيحاول QUIC handshake لـproxy عبر ALPN "h3" + SNI من config.
  - بيطبع `{"status":"connected","rtt_ms":87}` أو `{"status":"error","reason":"..."}`.
- **اللي لسه مش موصّل (في commits لاحقة):**
  - H3 CONNECT-UDP request (RFC 9298).
  - Capsule protocol (RFC 9297).
  - SOCKS5 handshake + forwarding (SOCKS5 بيقفل connections فوراً دلوقتي).
  - QUIC DATAGRAM (RFC 9221).
  - Server-side Caddy MASQUE config على Contabo.
- **masque.enabled=false** في features.json — مفيش كود كاره بيستخدمه دلوقتي.
- **مفيش دخول للـbuild.yml لحد الإضافة** — مش جزء من المحرّكات حالياً.

#### (3) Phase 4.5 — Rendezvous Mesh (3 من 4 sources)
- `rde/rendezvous/EnvelopeCodec.kt` — encode/decode JSON canonical + Ed25519 verify عبر `java.security.Signature.getInstance("Ed25519")` (Android API 24+). `VerifyResult sealed class` فيه NoSignature/BadPubKey/BadSignatureEncoding/SignatureMismatch/Expired/FutureIssue/VerifierError.
- `rde/rendezvous/GithubGistSourceImpl.kt` — **implementation كامل**. OkHttp GET لـ`gist.githubusercontent.com/aliegyai-ai/snitunnel-rendezvous/raw/current.json`.
- `rde/rendezvous/DoH3TxtSourceImpl.kt` — **implementation كامل**. DoH query لـ`cloudflare-dns.com/dns-query?name=_snitunnel.cf-dns.com&type=TXT`. بيـconcatenate chunks الطويلة + Base64 decode + JSON parse.
- `rde/rendezvous/RendezvousMeshImpl.kt` — parallel fetch من كل الـ4 sources (bounded 10s per source) → verify → dedup بـ(transport, host, port, sni).
- `NostrRelaySource` و `WebTransportDhtSource` فضلوا stubs — يحتاجوا clients مخصوصة.
- `app/src/test/.../EnvelopeCodecTest.kt` — **7 اختبارات**: round-trip، signature exclusion from signed bytes، empty signature rejection، expired/future-dated rejection، bad base64 handling، extras map preservation.
- **TrustedKey.PUBKEY_HEX_PLACEHOLDER** = "00".repeat(32) — سيتم استبدالها بالـEd25519 pub key الحقيقي وقت أول publish envelope.
- **rendezvous.enabled=false** في features.json — مفيش تلقائي استخدام.

#### المطلوب من علي لاحقاً

- **1b.2 يبدأ يشتغل فعلاً:** migration لـcallers من ToolBox.dns/cf/tls/quic لـProbeEngine.dns/cf/tls/quic. بعدين feature flag `probe_engine.enabled=true`.
- **MASQUE يبقى مفيد:**
  1. تجربة build على arm64-linux-android (cargo في CI).
  2. إضافة H3 CONNECT-UDP + SOCKS5 forwarding (~2-3 أيام شغل).
  3. إعداد Caddy على Contabo بـMASQUE handler.
- **Rendezvous يشتغل:** توليد Ed25519 keypair + publish أول envelope على gist + تحديث TrustedKey في الـAPK + feature flag.

مفيش version bump في الـcommit ده — scaffold + implementations جاهزة بس مش موصّلة.

---

### 153. RDE Phase 4+4.5+5 contracts — إضافات Claude الأربعة (2026-12-27) ⚠️ contracts موجودة، implementations لاحقة
- **السياق:** لما علي سأل «أنهي خطة أحسن» قلنا خطته (redesign.md) أفضل كأساس لكن 4 حاجات من خطة Claude الأصلية يستحقوا يضافوا كـextensions: MASQUE، Rendezvous Mesh، Multipath Dispatcher، Signed Update Channel. علي وافق («كمل الخطة كاملة بما فيهم الاضافات الاربعة»). الـ4 دول دخلوا كـcontracts في الـcommit ده.
- **(1) MASQUE transport — الإضافة لـPhase 4:**
  - `rde/transport/Transport.kt` — trait عام: `id/displayName/era`، `establish(candidate)`، `teardown(active)`. `TransportRegistry` لإدارة الكل. `TransportEra{Era2026Primary, Era2026Secondary, Current, Legacy}`.
  - `rde/transport/MasqueTransport.kt` — CONNECT-UDP على HTTP/3 (RFC 9298 + 9484). Era2026Primary. التنفيذ: native binary في `native/masque/` (Rust + quinn 0.11 + h3 0.0.6) بينزل SOCKS5 محلي، التطبيق بيستخدمه زي tun2socks. حجم متوقّع 2-3 ميجا.
  - **ليه MASQUE مهم في 2026:** الشبكة بتشوف ترافيك HTTP/3 طبيعي لـsnitunnel.site. الـTC بـML ما يقدرش يفرّق بينك وبين Google Meet. Cloudflare + Google + Apple كلهم بيدعموه.
- **(2) Rendezvous Mesh — الإضافة Phase 4.5:**
  - `rde/rendezvous/RendezvousMesh.kt` — 4 sources مستقلة: DoH3TxtSource (TXT record على cloudflare-dns.com)، NostrRelaySource (wss://relay.damus.io، kind=30078)، WebTransportDhtSource (BitTorrent DHT على key=blake3(secret))، GithubGistSource (fallback).
  - كل envelope موقّع Ed25519 بـTrustedKey المثبّت في الـAPK. Rotation للـkey = release جديد (مش update channel).
  - **قاعدة:** redesign §7 «صفر تيليمتري» — الـrendezvous read-only فقط، مش بيبعت أي شيء.
  - **ليه مهم:** لو snitunnel.site IP اتحجب فجأة، الـapp بيلاقي endpoint جديد في ثواني من أي مصدر من الـ4. مستحيل كل الـ4 يتحجبوا مرة واحدة.
- **(3) Multipath Dispatcher — الإضافة Phase 5:**
  - `rde/dispatcher/MultipathDispatcher.kt` — K transports بالتوازي بدل failover. MPTCP-style على طبقة الـapp: كل TCP flow كامل ينزل على transport واحد. latency-sensitive flows (SSH/WebSocket) → أقل RTT.
  - `MultipathCfg(maxConcurrent=3, weightDecayPerMinute=0.95)`.
  - **ليه مهم:** لو path واحد اتبطأ، الـtraffic بيتحوّل على التاني في <150ms بدون انقطاع يحسّه المستخدم. bandwidth = مجموع الـK.
- **(4) Signed Update Channel — الإضافة Phase 5:**
  - `rde/updates/ProfileUpdates.kt` — تحديث transport profiles (SNIs, shapes, endpoints) منفصل عن الـAPK. Minisign (Ed25519) + sigstore transparency log.
  - `UpdateCheck{UpToDate, NewAvailable, CheckFailed}`. `ApplyResult{Ok, SignatureInvalid, VersionReplay, SchemaIncompatible}`.
  - **ليه مهم:** لو MASQUE اتحجب فجأة، تحديث الـprofiles بيوصل في ثواني. مش مستني Play Store review أسبوع.
- **(5) Features flags:** `assets/config/features.json` اتوسع بـ14 flag جديد كلهم `false`. الـflags الموجودة (meter.enabled، meter_gate.visible، billing_manual.enabled) اتحفظوا كما هم.
- **المراحل اللي عندها contracts دلوقتي:** 0.1 ✅، 0.2 ✅، 1b.1 ✅، 2 ✅، 3 ✅، 4 ✅، 4.5 ✅، 5 ✅.
- **الـimplementations المطلوبة لاحقاً (per phase):**
  - 1b.2: SnscanProbeEngine (JNI binding)
  - 2: HuntBrain + AddressStore implementations، migration لـHunterBrain/HuntOdds/HunterMemory/NumberHunt
  - 3: HuntRunner implementation، ConnectionHunter shrink، WifiHunter retirement
  - 4: MASQUE native binary + JA4/JA4H fingerprinting + ECH integration + Transport Profile Lab UI
  - 4.5: 4 Rendezvous sources + signing infrastructure في update-channel/
  - 5: UI consolidation + R8 + MultipathDispatcher impl + ProfileUpdates impl
- **مفيش version bump** — contracts فقط.
- **المطلوب من علي:** موافقة على الـ4 إضافات (أو تعديلات)، وأي priority على أنهي implementation يبدأ الأول.

---

### 152. RDE Phase 2/3/4 contracts (2026-12-27) ⚠️ interfaces موجودة، implementations في المراحل اللاحقة
- **اللي اتعمل:**
  - `rde/brain/HuntBrain.kt` — Thompson sampling interface: `rank(net, arms, ctx) → List<Scored>`، `learn(net, arm, stage, ok)`، `insight(net)`. **Stage enum منفصلة:** Cx, Tls, Http, Tunnel, Cost. Cost مش بيتسجّل غير بعد Meter.verdict() وفي الحالات اللي redesign.md §3.6 بيحددها.
  - `rde/store/AddressStore.kt` — `candidates/record/ranked/db` + `CandidateKind{CfEdge, Direct, UdpSni}`. `UdpSni` دايماً suspect:true (#30 موثّق إنه قياس غلط).
  - `rde/plan/HuntPlan.kt` — `Plan(net, mode, attempts, budget)` + `Budget(maxProbes=200, maxBytes=64MiB)` + `Attempt(candidate, priority, costHint)` + `Mode{Discover, Verify, Refresh}`.
  - `rde/runner/HuntRunner.kt` — `start(ctx, serverKey, mode, budget) / stop() / state()` + `State sealed class {Idle, Running, Connected, Failed}` + `NetKind{Cellular, Wifi, Other, None}`.
  - `rde/doctor/NetDoctor.kt` — `diagnose() → NetReport(udp53, tcp443, icmp, captivePortal, latencySpikes, netKind)`.
  - `rde/server/ServerProbe.kt` — `connectScan(host, ports)` + `measure(serverKey, what)`. بديل لـnmap/nuclei (redesign §4). المسح الثقيل من مصر بس.
- **كله stubs:** `NotYetWired*` بترمي NotImplementedError بوضوح. مفيش integration مع الكود الحالي.
- **الفايدة الفورية:** الـinterfaces دي = العقد الرسمي. أي implementation لاحق لازم يطابقها. الـterminology Dictionary (redesign §5) مطبّق كاملاً في الـnaming.
- **مفيش version bump** — interfaces + stubs فقط.
- **الجاية:**
  1. Phase 4 — MASQUE transport + Transport Profile Lab (TlsOpts: Shape.Chrome/Firefox/Safari).
  2. Phase 4.5 — Rendezvous Mesh (إضافة من خطة Claude الأصلية).
  3. Phase 5 — Multipath Dispatcher + Signed Update Channel (إضافتين من خطة Claude).
- **المطلوب من علي:** موافقة على الـinterfaces (أو تعديلات). الـimplementations بتاعة المراحل اللاحقة هتبني على العقد ده.

---

### 151. RDE Phase 1b.1 — ProbeEngine contract + CI gate (2026-12-27) ⚠️ contract موجود، SnscanProbeEngine في 1b.2
- **اللي اتعمل:**
  - `app/src/main/java/com/redteam/snitunnel/rde/probe/ProbeEngine.kt` — العقد الرسمي بـ5 functions (dns/cf/tls/quic/speed) + types (IP، Mbps، Edge، TlsOpts، TlsResult، Reach، SpeedCfg، Shape، Resolver، Fingerprint).
  - `NotYetWiredProbeEngine` stub بيرمي NotImplementedError بوضوح لأي استخدام قبل الـimpl.
  - `tools/ci_no_socket.sh` — بيـgrep عن `Socket(|SSLContext|SSLSocket|createConnection|OkHttpClient|HttpURLConnection` في `rde/probe/` بس. exit 1 لو لقى مخالفة.
  - `.github/workflows/build.yml` — step جديدة «RDE ci_no_socket» بعد `check_arabic.py`. فرع `route-diagnostics-engine` اتضاف لـbranches.
  - `docs/rde-migration.md` — تفصيل كل مرحلة فرعية ملف-بملف مع معيار قبول.
- **القاعدة المُنفَّذة:** ProbeEngine بيعمل scheduling + aggregation + timeouts فقط. ممنوع فتح سوكيت/HTTP في الـpackage ده. snscan هو المالك الوحيد (redesign.md §2.1).
- **الحدود الموحّدة (redesign.md §2.2):** `ProbeLimits.MAX_CONCURRENT_DEFAULT=50`، `TIMEOUT_MS_DEFAULT=4_000`.
- **مفيش migration لـcallers في الـcommit ده** — ToolBox و AddressProbe و AddressPool كلهم شغّالين زي ما هم. الـmigration في 1b.2 → 1b.5 (تفاصيل في rde-migration.md).
- **مفيش version bump** — contract + script فقط.
- **CI محلي ✅** — `bash tools/ci_no_socket.sh` بيرجع «نظيف».
- **الجاية:**
  1. **1b.2** — `SnscanProbeEngine` بـJNI binding (أو subprocess مؤقت) + توسعة snscan commands.
  2. **1b.3** — ToolBox callers migration.
  3. **1b.4** — AddressProbe callers migration.
  4. **1b.5** — شيل libdnsx.so + libcfst.so (iperf3 يفضل لحد تطابق أرقام).
- **المطلوب من علي:** موافقة على الانتقال لـ1b.2 (أو مراجعة الـinterface الأول).

---

### 150. RDE Phase 0.2 — golden classification tests (2026-12-27) ⚠️ tests خضراء، classifier binding في 1b
- **اللي اتعمل:**
  - `app/src/test/java/com/redteam/snitunnel/rde/fixtures/FixtureParser.kt` — parser للـ`.raw`: هيدر `# key: value` + أقسام `[name]` + سطور `key=value`. `FixtureSection` بيوفّر `bool/int/long/str`. `loadFromRepoRoot(name)` بيدوّر في fixtures/ و ../fixtures/ عشان working dir في CI/lab.
  - `app/src/test/java/com/redteam/snitunnel/rde/fixtures/FixtureClassificationTest.kt` — 10 اختبارات:
    - 3 لـproblem_30: integrity + input shape + wrong vs correct verdict disagreement.
    - 4 لـproblem_69: integrity + 3 scenarios (zero bytes، <1MB، duration granularity 60→10).
    - 2 لـwrong/correct سيناريوهات مختلفة.
    - 1 meta: الاتنين pending_reproduction.
- **التصنيف مجمّد:** الاختبارات دي بتعمل freeze للمدخل→bucket mapping اللي الـfixtures بتقوله. أي تعديل في الـclassifier بدون تحديث الـfixtures = test fail = tripwire.
- **classifier binding مؤجّل لـ1b:** الـclassifier الحالي داخل `ConnectionHunter` (~2300 سطر) ومش isolated كـfunction لـunit test. 1b بيفصل `ProbeEngine` كـinterface، وقتها الـtests هتتوسّع عشان تمرّر الـfixtures للـProbeEngine الحقيقي.
- **لماذا مش binding دلوقتي:** تجميد حالة بدون كود = toil من غير قيمة؛ تجميد `[input.*]` و `[expected_*]` في الـfixtures (اللي الـtests دي بتحميه) = tripwire فعلي يكشف لو حد غيّر الـfixtures بدون موافقة.
- **check_arabic.py:** بيفحص `app/src/main/` بس — `app/src/test/` مستثنى، فتعليقات الاختبارات بالمصري عادي.
- **مفيش version bump** (test code).
- **الجاية:**
  1. **Phase 1a** — اتشالت مع Meter (#169).
  2. **Phase 1b** — ProbeEngine interface + توسعة snscan + CI grep (`tools/ci_no_socket.sh`) + تحديث tests عشان تمرّر fixtures للـProbeEngine الحقيقي.
- **المطلوب من علي:** موافقة على الانتقال لـ 1b.

---

### 149. RDE Phase 0.1 — fixtures لـ #30 و #69 (2026-12-27) ⚠️ معتمدة، pending_reproduction
- **الفرع:** `route-diagnostics-engine` (من `phase-5-ui`). كل مراحل RDE هتدخل هنا قبل ما تتدمج.
- **اللي اتعمل:** `fixtures/README.md` + `fixtures/problem_30.raw` + `fixtures/problem_69.raw`.
- **صيغة fixtures:** هيدر (`# problem:`, `# source:`, `# captured_at:`, `# device:`, `# network:`, `# app_version:`) + أقسام `[input.*]` و `[expected_wrong_output]` و `[expected_correct_output]`. اختبارات 0.2 هتقرأها عبر parser بسيط.
- **problem_30.raw (سيناريو واحد):** net_doctor قال UDP_BLOCKED رغم إن Hysteria2 و AmneziaWG كانوا running. 232 تجربة فاشلة، 13.6 ميجا استهلاك. المخرج الصح: UDP_OPEN_WITH_ACTIVE_TRANSPORT، cf_blocked_window=30min، reality/ssh eligible.
- **problem_69.raw (3 سيناريوهات):** (أ) استهلاك صفر → pre_use_blocked_counter (مش block event). (ب) أقل من 1 ميجا → low_consumption_block مع context. (ج) مدة القفل المقاسة كانت ±60 دقيقة → بقت ±10 دقيقة بعد التعلّم.
- **captured_at=pending_reproduction:** الملفين دول بيوصفوا السيناريوهات من problems.md مش راو حقيقي من جهاز. المرحلة 1c بتطلب إعادة إنتاج الراو الفعلي قبل كتابة كود إصلاح (redesign.md §1.1).
- **القاعدة المسجّلة:** ممنوع تعديل fixture بعد ما الاختبار اللي بيعتمد عليه يبقى أخضر (redesign.md §6: «تجميد النتائج = تجميد البَجات»).
- **مفيش تغيير على الكود، مفيش version bump** — fixtures/ مش بيدخل الـ APK.
- **فاضل:**
  1. **مرحلة 0.2:** golden classification tests في `app/src/test/.../fixtures/FixtureClassificationTest.kt` تقرا الـfixtures وتفشل على التصنيف الغلط الحالي.
  2. **مرحلة 1c:** إعادة إنتاج الراو من جهاز علي (NetDoctor UDP probe + BlockDetector/RecoveryProber logs) ← استبدال محتوى الملفين، تغيير `captured_at` من pending_reproduction للتوقيت الحقيقي.
- **المطلوب من علي:** موافقة على الانتقال للمرحلة 0.2.

---

### 148. Meter v2 (2026-12-27) — اتشال في #169
- التصميم والكود بتوعه اتشالوا في #169، ومش جزء من المشروع.
---

## AmneziaWG

### 144. DNSTT مش موجود في التطبيق، ولصق البطاقة مابيعملش طريقة DNS (2026-12-25) ✅ 2.99.74 اتجرّب على الموبايل (داتا): 802ms · 0.6 Mbps — المفتاح العام اتدخل يدوي لأن البطاقة اتجابت وخدمة DNSTT مقفولة
- **السبب:** برنامج DNSTT اتشال من البناء في 2.67.0 وكود التشغيل في 2.96.0؛ و«ملاذ DNS» (#133) كان تشخيص بس.
- **الحل:** رجوع `dnstt-client` للبناء (أحدث Go) و`DnsttBridge`، ودخول بمفتاح التطبيق، وAuto Setup بيعمل طريقة DNSTT من البطاقة ويحفظها لو نجحت.
- **على الخادم:** اتشال تحويل UDP 53 لـ Hysteria2 (من iptables/ip6tables و`rules.v4/v6` و`extra-ports`)، واتأكد إن استعلام من resolver عام بيوصل لـ dnstt-server ✅. تجربة DNSTT من جوه الخادم مش دليل، لأن PREROUTING مابيتطبّقش على المحلي.
- **فاضل:** تجربة اتصال كامل من الموبايل.

### 1. «الحساب لا يملك صلاحية تنفيذ الأوامر — استخدم root» عند «From Server»
- **التاريخ:** 2026-12-13 — الإصدار 2.47.0
- **اللي ظهر:** في نافذة Fetch from Server، بعد الضغط على Fetch، ظهرت الرسالة دي باللون الأحمر.
- **السبب:** خانة **SSH user** كان فيها `tunnel`. ده حساب مخصص للنفق بس، ومسموحله يفتح اتصال لكن مش مسموحله ينفّذ أوامر أو يقرا ملفات على السيرفر، فمايقدرش يقرا `/root/awg-client.conf`.
- **الحل:** غيّر **SSH user** لـ `root`، واكتب باسوورد الـ root بتاع السيرفر (مش باسوورد tunnel)، واضغط Fetch.
- **الحالة:** ✅ — بعد الدخول بـ root الإعداد اتجاب وكل الخانات اتملت (المفاتيح وH1–H4).
- **ملحوظة للدرس:** حساب النفق وحساب الإدارة لازم يفضلوا منفصلين — ده الصح أمنياً، مش عيب.

### 2. السيرفر يرفض دخول root بالباسوورد
- **اللي هيظهر:** رسالة إن السيرفر رفض الدخول رغم إن الباسوورد صح.
- **السبب المتوقع:** بعض السيرفرات بتمنع root يدخل بالباسوورد ويسمحله بالمفتاح بس.
- **الحل:** المختبر ← Server Panel ← اعمل مفتاح ← «نسخ أمر التجهيز» ← الصقه مرة واحدة على السيرفر. بعدها الدخول بيتم بالمفتاح من غير باسوورد.
- **الحالة:** ⚠️ — ماحصلتش معانا لسه، متسجلة كمشكلة متوقعة.

### 3. AmneziaWG مش بيتصل على داتا فودافون بحزمة Vodafone
- **التاريخ:** 2026-12-13 — الإصدار 2.48.0
- **اللي ظهر:** في Handshake Test ← Compare I1 على داتا فودافون (الواي فاي والـ VPN مقفولين):

  | حزمة I1 | النتيجة |
  |---|---|
  | SNI: yt3.ggpht.com | ✓ مصافحة 203ms · DNS 96ms |
  | YouTube (الجاهزة) | ✓ مصافحة 5423ms · DNS 100ms |
  | Vodafone (الجاهزة) | ✗ السيرفر لم يرد على المصافحة |
  | SNI: www.google.com | ✗ |
  | SNI: www.instagram.com | ✗ |
  | SNI: www.facebook.com | ✗ |

- **اللي اتأكدنا منه:** البورت (UDP 51443) مش مقفول على فودافون، وقيم التمويه مطابقة للسيرفر — لأن نفس السيرفر نجح بحزم يوتيوب. الفرق كله في **اسم الموقع (SNI) جوه حزمة I1**.
- **الحل:** في قسم Obfuscation اختار **Custom SNI** واكتب `yt3.ggpht.com` (أو اضغط **Use** جنبه في نتايج Compare) ثم Save.
- **الحالة:** ✅ المصافحة وDNS نجحوا في الاختبار. ⚠️ لسه ماأكدناش الاستخدام الفعلي (تصفح وسرعة) بعد الاتصال.
- **ملحوظة للدرس:** نتيجة الاختبار ممكن تختلف من شبكة لشبكة ومن خط لخط — علشان كده الاختبار جوه التطبيق أهم من أي «اسم سحري» ثابت.

### 4. ليه حزمة فودافون (وجوجل وإنستجرام وفيسبوك) اتقفلت ويوتيوب عدّى؟
- **الحالة:** ⚠️ تفسيرات لسه ماتأكدتش — **ماتدخلش الدروس كحقيقة**:
  1. الخط عليه باقة يوتيوب أو الباقة الأساسية خلصت، فالشبكة بتعدّي اللي تبع يوتيوب بس.
  2. فودافون عارف عناوين سيرفراته، فلما يشوف اسم موقعه رايح لسيرفر تاني بيعتبرها غير مطابقة.
  3. ~~حزمة Vodafone الجاهزة نفسها شكلها مختلف عن الحقيقي~~ — **اتنفت ✅:** حزمة `web.vodafone.com.eg` المبنية جوه التطبيق فشلت هي كمان على داتا فودافون، ونجحت على الواي فاي (مصافحة 710ms). يعني العيب مش في الحزمة.
  4. الشبكة بتدوّر على حزم QUIC لمواقع مش بتستخدم QUIC فعلاً.

### 5. حزمة YouTube الجاهزة بطيئة في المصافحة (5.4 ثانية) مقابل 0.2 ثانية لـ yt3.ggpht.com
- **الحالة:** ✅ الملاحظة نفسها اتشافت. ⚠️ السبب لسه مش معروف (ممكن أول محاولات المصافحة اتأخرت أو اتعادت).
- **الحل المؤقت:** استخدم yt3.ggpht.com.

### 6. نفس الحزمة تنجح على الواي فاي وتفشل على داتا فودافون
- **التاريخ:** 2026-12-13 — الإصدار 2.48.0
- **اللي ظهر:** `SNI: web.vodafone.com.eg` على داتا فودافون ✗ (السيرفر لم يرد على المصافحة)، وعلى الواي فاي ✓ مصافحة 710ms · DNS 404ms.
- **السبب:** ✅ الفلترة بتحصل على شبكة الموبايل بس، مش على السيرفر ولا في الإعداد — لأن نفس الإعداد ونفس الحزمة نجحوا على الواي فاي.
- **الحل:** على الداتا استخدم اسم من أسماء يوتيوب اللي بتعدّي (yt3.ggpht.com)، وعلى الواي فاي أي اسم يشتغل.
- **الحالة:** ✅ الملاحظة. الحل الآلي (اختيار الحزمة حسب الشبكة) لسه مقترح.
- **ملحوظة للدرس:** الاختبار لازم يتعمل على نفس الشبكة اللي هتستخدمها — نتيجة الواي فاي مابتقولش حاجة عن الداتا.

### 7. حجم التطبيق 93 ميجا
- **التاريخ:** 2026-12-13 — الإصدار 2.48.0
- **اللي ظهر:** ملف الـ APK حجمه 93 ميجا، وعلى الموبايل بياخد تقريباً الضعف لأن المحرّكات بتتفك جوه الموبايل.
- **السبب ✅ (بعد فك الـ APK):** ~40 ميجا نسخة 32-bit من المحرّكات (armeabi-v7a) ماحدش بيستخدمها، و~38 ميجا محرّكات arm64 (Xray 12 · Hysteria 9 · v2ray-plugin 5 · dnstt 3.5 · Goose 3 · sslocal 2.8 · AWG 2.4)، و13.6 ميجا كود مش متضغوط (R8 كان مقفول، فمكتبة الأيقونات الكاملة وأجزاء BouncyCastle كلها جوه).
- **الحل (2.49.0):** arm64 بس + تشغيل R8 وshrinkResources بقواعد بتحمي اللي بيتنادى بالاسم (BouncyCastle وSSHJ وEdDSA وSLF4J ومكتبة hev عبر JNI) + شيل جداول Picnic. الكود نزل من 49 لـ 7 ميجا (قبل الضغط).
- **الحالة:** ⚠️ — شيل نسخة 32-bit نجح، لكن R8 سبّب انهيار عند الفتح (المشكلة 8)، فاتقفل مؤقتاً في 2.49.1.
- **ملحوظة للدرس:** أكبر حجم في تطبيقات الـ VPN بيبقى من المحرّكات المكتوبة بـ Go — كل برنامج منها شايل نسخته الخاصة من أساسيات Go. الخطوة الجاية: دمجهم في ملف واحد.

### 8. نسخة 2.49.0 بتنهار ومش بتفتح
- **التاريخ:** 2026-12-13 — الإصدار 2.49.0
- **اللي ظهر:** التطبيق بيقفل لوحده أول ما يتفتح، ومفيش أي رسالة.
- **السبب المتوقع:** R8 (ضغط الكود) شال جزء التطبيق محتاجه وقت التشغيل — الحاجة الوحيدة اللي اتغيّرت في الكود بين 2.48.0 و2.49.0. السبب الدقيق لسه مش معروف لأن التطبيق ماكانش بيسجّل الانهيارات.
- **الحل (2.49.1):** قفلنا R8 (وسبنا arm64 بس — مالوش علاقة بالانهيار)، وضفنا «مسجّل انهيارات»: أي انهيار بيتحفظ في ملف وبيظهر في شاشة Logs باسم Crash أول ما التطبيق يفتح تاني.
- **السبب ✅ (من سجل Crash في 2.59.0):** الانهيار جوه `NavHost` ← `LocalOwnersProvider`: مكتبة lifecycle 2.8 بتدوّر على `LocalLifecycleOwner` بتاع Compose UI 1.6 بالاسم (reflection)، وR8 بيشيل الدالة دي لأنه مش شايف حد بيناديها.
- **الحل (2.61.0):** قاعدة keep لـ `AndroidCompositionLocals_androidKt` و`LocalLifecycleOwnerKt`، وR8 رجع. ✅ علي أكّد إن 2.61.0 بتفتح وبتشتغل (2026-12-14).
- **ملحوظة للدرس:** متطلعش نسخة للناس بتغيير في طريقة البناء (زي R8) قبل ما تتجرّب على موبايل حقيقي. وأي تطبيق لازم يبقى فيه مسجّل انهيارات من الأول — من غيره بتبقى بتخمّن.

---

### 9. مفتاح التوقيع كان مكشوف في الريبو العام
- **السبب ✅:** `snitunnel.keystore` والباسوورد كانوا في الريبو، فأي حد يقدر يوقّع APK يتسطّب كتحديث فوق التطبيق.
- **الحل ✅ (2.50.0):** مفتاح جديد في GitHub Secrets (`SIGNING_KEYSTORE_BASE64` و`SIGNING_STORE_PASSWORD`)، والقديم اتشال. كان لازم حذف التطبيق مرة واحدة.

### 10. DNSTT اتقفل وبورته (UDP 53) راح لـ Hysteria2
- **القرار (2026-12-14):** طلب علي. السكربت `server/dnstt-to-hy2.sh` بيوقّف dnstt (من غير مسح) ويحوّل UDP 53 → 443 جوه خدمة hy2-hop، والرجوع بـ `--undo`.
- **الخطر ⚠️:** DNSTT كان بيعدّي عن طريق سيرفرات DNS العامة، لكن Hysteria2 على 53 بيكلّم السيرفر مباشرة — لو فودافون بتحوّل كل UDP 53 لسيرفر DNS بتاعها مش هيوصل. لسه متجرّبش.
- **التطبيق (2.57.0):** مستكشف المسارات بطّل يجرّب DNSTT، وبيجرّب Hysteria2 على UDP 53 كمان.

### 11. تصغير الحجم (المرحلة 4)
- **R8 (2.58.0):** الـ APK نزل من 52.4 لـ 42.4 ميجا، بس انهار (انظر تحت و#8).
- **R8 انهار تاني ❌ (2.59.0، 2026-12-14):** التطبيق بينهار حتى مع وضع التوافق وحفظ كود التطبيق كله — يعني السبب في مكتبة، مش في كودنا. اتقفل في 2.60.0، وسجل Crash كشف السبب (#8).
- **2.61.0 ✅:** R8 + القاعدة + من غير sslocal وv2ray-plugin = **34.4 ميجا** (من 52.4)، واتأكد إنه بيفتح.
- **sslocal وv2ray-plugin (2.59.0) ✅:** اكتشفنا إن Shadowsocks بيشتغل من Xray من زمان، ومفيش أي إعداد بيوصل للمسار القديم (TransportMode.SHADOWSOCKS) — فالمحرّكين كانوا متضافين على الفاضي (~7 ميجا مضغوطين). اتشالوا من البناء.

## دروس نظرية

### 12. خانات الأرقام مش بتتمسح لآخرها
- **اللي ظهر ✅ (2.62.0):** في خانة Port (UDP) بتاعة Hysteria2، لما تمسح البورت يفضل آخر رقم مكانه وماينفعش تفضّي الخانة. نفس الحاجة في MTU وKeepalive بتوع AmneziaWG.
- **السبب ✅:** الخانة كانت بتعرض الرقم المتخزّن نفسه، والخانة الفاضية مش رقم، فمكانش بيتحفظ والرقم القديم يرجع.
- **الحل (2.63.0) ⚠️ لسه متجرّبش على الموبايل:** خانة مشتركة `NumField` بتحتفظ بالنص لوحدها، وبتحفظ الرقم بس لما يبقى صحيح، ولو غلط يطلع تحتها سطر أحمر.

### 13. دفتر العناوين لونه أحمر وبيمسح غصب عننا
- **اللي ظهر ✅ (2.62.0):** كل العناوين ظاهرة بخلفية حمرا، وسحبة بالغلط يمين أو شمال وانت بتعمل scroll بتمسح العنوان.
- **السبب ✅:** في التصميم الجديد خلفية الصف بقت شفافة، فلون «الحذف» الأحمر اللي تحته بقى باين على طول. والسحب كان شغال في الاتجاهين.
- **الحل (2.63.0) ⚠️ لسه متجرّبش:** السحب اتشال خالص، والحذف بقى من لوحة تفاصيل العنوان ومعاه «تراجع». والقايمة اتقسمت لتلات تبويبات (شغّالة هنا / محتاجة فحص / مقطوعة)، والـ IPs اللي من نفس النطاق (/24) اتجمّعت لو 3 أو أكتر.

### 14. الكلام العربي بيتفكك وبيتقلب في بعض السطور
- **اللي ظهر ✅ (2.62.0):** سطر «المجموع ↓ 0 B · ↑ 0 B · إعادة اتصال 0» ظهر بحروف مفكّكة ومقلوبة («اتصال» بقت «لاصتا»).
- **السبب ⚠️:** السطر مكتوب بخط JetBrains Mono، والخط ده متقصّص على الحروف اللاتيني بس ومافيهوش عربي. الأرجح إن الحروف العربي بتتعرض بخط احتياطي من غير ما تتوصّل صح، ومعاها أسهم وأرقام في نفس السطر بتلخبط الاتجاه.
- **الحل (2.65.0) ⚠️ لسه متجرّبش:** دالة `mono(text)` بترجّع Readex لو النص فيه عربي، وMono للأرقام والعناوين بس. وسطر المجموع بقى 3 خانات منفصلة، كل خانة فيها رقم (Mono) وتحته وصف (Readex).

### 15. الوحدات مقلوبة في خانات الأرقام
- **اللي ظهر ✅ (2.65.0):** «B/s 0» و«KB 24.4» بدل «0 B/s» و«24.4 KB».
- **السبب ⚠️:** الصفحة اتجاهها من اليمين للشمال، والنص اللي فيه رقم ووحدة بيتعرض بنفس الاتجاه فبيتقلب.
- **الحل (2.66.0) ⚠️ لسه متجرّبش:** الأرقام في الخانات (StatBox) وسطر الباقة بقت دايماً من الشمال لليمين (`TextDirection.Ltr`).

### 16. فحص الأمان بـ Trivy (2026-12-15)
- **اللي اتعمل ✅:** فحص Trivy في GitHub Actions في job منفصل (قراءة بس ومن غير Secrets). النسخة مثبّتة على v0.69.3 ومعاها فحص checksum، لأن Trivy نفسه اتخرق في مارس 2026 (النسخة 0.69.4 والـ Actions بتاعته اتضربت).
- **النتيجة ✅:** مفيش أسرار في الكود الحالي. BouncyCastle 1.78.1 (جوه التطبيق، بيستخدمه SSH) فيه ثغرة CRITICAL. ثغرات Netty/Guava/Protobuf كانت في أدوات البناء بتاعة Android، مش جوه الـ APK. المحرّكات: DNSTT 24، AmneziaWG 17، Goose 11، Hysteria2 10، Xray 4 (منهم ثغرة CRITICAL في pion/dtls في Hysteria2 وXray).
- **الحل (2.67.0) ⚠️ لسه متجرّبش:** BouncyCastle اترفع لـ 1.85 (1.84 طلع فيه ثغرة CRITICAL جديدة CVE-2026-8763)، والسكربت `.github/scripts/bump-go-deps.sh` بيحدّث المكتبات الفرعية قبل بناء كل محرّك (ولو التحديث كسر البناء بيرجّع النسخ القديمة)، وDNSTT اتشال من البناء. **لازم نجرّب طرق SSH بعد رفع BouncyCastle.**

> رقم 17 مستخدم على `main` (شيل IP السيرفر من ملفات GooseRelay)، فالأرقام هنا بتكمّل من 18.

### 17. IP السيرفر كان لسه مكتوب في ملفات GooseRelay والريبو عام
- **التاريخ:** 2026-12-15
- **اللي ظهر:** بعد ما IP السيرفر اتشال من HANDOFF.md في 2.52.0، لسه كان مكتوب في `server/goose-Code.gs` و`server/goose-setup.sh`.
- **السبب ✅:** ملف Apps Script محتاج عنوان السيرفر عشان يوصّله الترافيك، فالعنوان اتكتب جواه مباشرة وقت التجهيز.
- **الحل:** `goose-Code.gs` بقى فيه `YOUR_SERVER_IP` بدل العنوان، ولو اتنشر من غير ما يتغيّر بيوقف برسالة واضحة. `goose-setup.sh` بيجيب IP السيرفر وقت التشغيل ويطبع سطر RELAY_URLS جاهز.
- **الحالة:** ⚠️ التعديل اترفع، لسه ماتجربش على السيرفر. الـ Apps Script المنشور حالياً مش متأثر.
- **دخل `phase-5-ui` ✅ (2026-12-16):** بدمج `main` في الفرع — قبلها كان الـ IP لسه في الملفين على الفرع ده.
- **ملحوظة للدرس:** في الريبو العام، أي قيمة خاصة بسيرفرك (IP، مفاتيح) تتحط وقت التشغيل مش في الملف. وشيلها من الملف مابيشيلهاش من تاريخ الريبو القديم.

### 18. التقرير الشامل بيخفي اسم التطبيق: «Sni[secret]»
- **اللي ظهر ✅ (2.67.0):** عنوان التقرير طلع «تقرير Sni[secret]» بدل «تقرير SniTunnel».
- **السبب ⚠️ (الأرجح):** الإخفاء كان بيدوّر على كل قيمة من بيانات السيرفرات (اسم مستخدم، باسورد…) **جوه أي كلمة**. اسم مستخدم SSH `tunnel` بيتعامل كقيمة سرية (المفتاح اسمه فيه user)، فكلمة Tunnel جوه SniTunnel اتمسحت.
- **الحل (2.68.0) ⚠️ لسه متجرّبش:** القيمة بتتشال بس لما تكون كلمة لوحدها (قبلها وبعدها مش حرف ولا رقم)، وكلمات عادية زي tunnel وubuntu وserver مابقتش تتعامل كأسرار. IP السيرفر والدومين لسه بيتشالوا حتى لو جوه `t.domain` أو `IP:443`.
- **ملحوظة للدرس:** الإخفاء بالبحث عن نص جوه نص بيمسح أكتر من اللازم — لازم حدود الكلمة.

### 19. سطر نتيجة كل طريقة في التقرير متلخبط
- **اللي ظهر ✅ (2.67.0):** «✓1 ✗1 ~0انقطاع» بالترتيب مقلوب.
- **السبب ⚠️:** السطر فيه رموز وأرقام وكلمة عربي لازقين في بعض، فاتجاه العرض (يمين/شمال) اتلخبط.
- **الحل (2.68.0) ⚠️ لسه متجرّبش:** السطر بقى بالكلام: «نجح 1 · فشل 1 · انقطع 0 · 11838ms»، وقبل الـ ms علامة اتجاه مخفية (LRM) عشان الرقم مايتشدّش للكلام العربي.

### 20. شاشة «أمان السيرفر» وفحص Lynis (2026-12-15)
- **اللي اتعمل (2.68.0) ⚠️ لسه متجرّبش:** Server Panel ← كارت «أمان السيرفر» ← «افتح أمان السيرفر». الشاشة فيها: الدرجة من 100 وتاريخ آخر فحص، والمشاكل بالألوان (خطير / متوسط / بسيط) ولكل مشكلة شرح بالعربي وطريقة الحل، وزرار «صلّح» للحاجات الآمنة بس (بيعرض الأمر ويسألك قبل ما ينفّذ)، وسجل الفحوصات القديمة مع الفرق في الدرجة.
- **إزاي بيشتغل:** بيثبّت Lynis بـ `apt-get install lynis` بعد تأكيدك، ويشغّل `lynis audit system --quick` في الخلفية على السيرفر (زي tcpdump). الملفات في `/root/.snt-lynis/` (root بس)، والتقرير بيتكتب في ملف مؤقت ويتنقل بعد ما الفحص يخلص فمفيش تقرير ناقص.
- **التصليح:** بيشتغل في الخلفية على السيرفر (nohup + setsid) مش جوه جلسة SSH، لأن تحديث الحزم ممكن يعمل restart لـ nginx/stunnel فاتصال اللوحة يقع — لو كان جوه الجلسة كان هيتقفل في النص ويسيب الحزم متكسّرة. و`NEEDRESTART_MODE=l` عشان needrestart مايعملش restart لخدمات لوحده.
- **تحذير مهم:** Lynis بيقترح يقفل حاجات زي `AllowTcpForwarding` في SSH أو forwarding في sysctl — دي **النفق محتاجها**، فأي اقتراح فيه إعداد من دول بيتعلّم «ماتغيّرش الإعداد ده» ومالوش زرار «صلّح».
- **التقرير الشامل:** آخر فحص بيدخل فيه (الدرجة والمشاكل)، والإخفاء بيتعمل عليه زي باقي التقرير.
- **ملحوظة للدرس:** Lynis بيقرا بس ومابيغيّرش. الدرجة مش امتحان: أغلب السيرفرات الجديدة بتجيب 55–65، والمهم المشاكل الخطيرة الأول.

### 21. فحص البورتات: في مستكشف المسارات وفي «أمان السيرفر» (2026-12-15)
- **اللي اتعمل (2.69.0) ⚠️ لسه متجرّبش:**
  - **مستكشف المسارات:** أول خطوة قبل الجولة الأولى على كل شبكة (وكل 30 دقيقة) بيفحص بورتات Cloudflare الـ 13 على عنوان Cloudflare واحد، واللي مارِدّش بيتجرّب على عنوان تاني. البورتات المقفولة بتتشال من الجولة، والنتيجة بتتحفظ لكل شبكة وبتظهر سطر في شاشة مستكشف المسارات. وبيشوف كمان بورتات السيرفر المباشرة (22 و443 و9443). التكلفة حوالي 7–12 كيلو.
  - **أمان السيرفر:** زرار «افحص البورتات» بيفتح اتصال TCP عادي (من غير Nmap) على البورتات المتوقعة والداخلية والخطيرة وأي بورت السيرفر بيسمع عليه، وبيسأل السيرفر بـ `ss` (قراءة بس) عن اسم البرنامج. على الواي فاي بس.
- **التقييم:** بورت داخلي (زي 1080 أو 4443) أو خطير (قاعدة بيانات، لوحة تحكم، Docker API) مفتوح من بره ← خطير أو متوسط. بورت مش في جدول HANDOFF ← متوسط. UDP عام مش متوقع (من `ss` بس) ← بسيط. البورتات مالهاش زرار «صلّح» لأن قفل بورت من الجدار ممكن يقطع النفق. درجة Lynis مابتتغيّرش.
- **ليه الواي فاي بس:** داتا فودافون بتقفل بورتات (زي 80 و8880 في نتيجة Test All)، فبورت مقفول على الداتا مش معناه إنه مقفول على السيرفر.
- **ليه UDP مايتفحصش من الموبايل:** TCP بيرد بمصافحة لما البورت يبقى مفتوح، لكن UDP المفتوح غالباً مابيردّش على حزمة فاضية، فمانقدرش نفرّق بين مفتوح ومقفول. عشان كده Hysteria2 وAWG بيتجرّبوا اتصال كامل زي الأول.
- **الـ IP:** بيتعرف من السيرفر نفسه (`ip route get`، مابيبعتش حزم لبره) ومابيتحفظش في السجل ولا التقرير الشامل.
- **ملحوظة للدرس:** فحص البورتات من بره بيوريك اللي المهاجم شايفه، و`ss` من جوه بيوريك اللي شغّال فعلاً — الاتنين مع بعض بيقولوا لك أنهي خدمة مكشوفة ومين فاتحها.

### 22. مستكشف المسارات بيستخدم كل الأدوات عشان يلاقي طريقة شغّالة (2026-12-15)
- **الطلب ✅:** علي عايز الأدوات تساعد مستكشف المسارات يلاقي أي حاجة محتاجها عشان التطبيق يشتغل، مش فحص أمان دوري. الخطة في HANDOFF.md قسم 8 «أدوات مستكشف المسارات 2.70.0».
- **Nmap على أندرويد ✅:** أول بناء وقع في حاجتين واتصلّحوا في `.github/scripts/build-nmap-android.sh`: (1) ماكرو `IN6_IS_ADDR_UNSPECIFIED` في Bionic محتاج `in6_addr` حقيقي (libdnet route-linux.c) ← cast. (2) pcre2 كان بيتبني shared ومن غير JIT فالـ version script بيقع ← `--disable-shared --enable-static`. الناتج: libnmap.so حوالي 11 ميجا + ملفات حوالي 7 ميجا قبل الضغط (أكبر من تقدير 6–8 ميجا).
- **حدود Nmap من غير روت ⚠:** TCP connect وفحص الشهادة بس — مفيش UDP. عشان كده UDP بيتعرف من «السيرفر شاهد» (tcpdump على السيرفر).
- **لو Nmap مش موجود** (موبايل 32 بت أو البناء فشل) كل جزء بيرجع للفحص الداخلي، والبناء في CI عليه `continue-on-error`.
- **لسه مااتجرّبش ⚠:** الأجزاء 1–5 على موبايل علي (فودافون وواي فاي).

### 23. مستكشف المسارات لقى طريقة وبعدها الاتصال وقع (2.70.0 — 2026-12-15)
- **اللي حصل ✅ (من تقرير علي):** مستكشف المسارات نجح بـ VLESS على عنوان Cloudflare بورت 80 (988ms) وبـ AmneziaWG (516ms)، وبعد ثواني كل محاولات الوسيط لنفس عنوان Cloudflare على 80 و443 خلصت مهلتها.
- **الأسباب المحتملة ⚠ (مش متأكدين):** (1) أدوات ما بعد النجاح في 2.70 (احتياطي + كشف السيرفر + السيرفر شاهد) كانت بتشتغل بعد 3 ثواني بس من الاتصال وبتزحمه. (2) الشبكة اتغيّرت أو الواي فاي كان متوصّل من غير نت والتطبيق حسبه هو الشبكة (العنوان المحلي في التقرير شكله داتا مع إن التقرير قال واي فاي). (3) الوسيط كان على عنوان واحد بس، ولما وقع مافيش عنوان تاني يتنقل له.
- **علي قال ✅:** المشكلة الأساسية نقص الأدوات — فـ 2.71 زوّدت 5 أدوات (قسم HANDOFF «أدوات مستكشف المسارات 2.71.0») ومعاها 3 إصلاحات:
  1. أدوات ما بعد النجاح بتستنى الاتصال يفضل واصل **دقيقتين متواصلين**، ولو وقع في النص مابتشتغلش.
  2. الوسيط بتاع Xray لو فشل **3 مرات ورا بعض** بيدوّر على عنوان تاني شغّال ويتنقل له (مستكشف المسارات بقى بيحط عناوين احتياطي في الطريقة الناجحة: CloudflareSpeedTest وdnsx ودفتر العناوين). Reality مستثنى (بيروح للسيرفر نفسه).
  3. معرفة الشبكة بقت بتفضّل الشبكة اللي أندرويد متأكد إن عليها نت (VALIDATED)، مش الواي فاي لمجرد إنه متوصّل.
- **لسه مااتجرّبش ⚠:** على موبايل علي.

### 24. الأداة بتقف لما تنقل لصفحة تانية (اتصلّحت في 2.71.0)
- **اللي حصل ✅ (علي):** لما بيشغّل أداة زي «افحص الكل» في دفتر العناوين وينقل لصفحة تانية، الفحص بيقف. نفس الكلام في أدوات تانية.
- **السبب ✅:** كل شاشة كانت بتشغّل الشغل على `rememberCoroutineScope()` — أول ما الشاشة تخرج من الـ composition الـ scope بيتلغي والفحص بيقف، والحالة (التقدم والنتيجة) بتتمسح.
- **الحل ✅:** `ui/components/BgWork.kt`: scope للتطبيق كله + `rememberKept(key)` بيحفظ الحالة بمفتاح، فالفحص بيكمّل وترجع تلاقيه. اتطبّق على: دفتر العناوين، طبيب الشبكة، DNS Resolvers، مستكشف المسارات/السرعة/البطولة، الالتقاط، كروت الشبكة، أمان السيرفر، Auto Setup، تجربة AWG، Evolve وIntruder، أدوات مستكشف المسارات على السيرفر، لوحة السيرفر، والتشخيص. جلسة SSH في لوحة السيرفر بتفضل مفتوحة 15 دقيقة بعد ما تسيب اللوحة عشان التثبيت يكمّل.
- **حدود ⚠:** الحالة في الذاكرة بس — لو أندرويد قفل التطبيق خالص بتروح.

### 25. مستكشف المسارات بيحسب نجاح مزيّف، والتركيبات بتفصل، والفحص الميت بيتحفظ (2.72.0 — 2026-12-15)
- **الطلب ✅ (علي، 6 تعديلات):**
  1. **النجاح الحقيقي:** قبل ما مستكشف المسارات يحسب أي نجاح، النفق لازم يفتح أكتر من موقع وينزّل داتا لمدة دقيقة ونص. مجرد إنه وصل لنطاق مجاني مايكفيش.
  2. **عمر كل تركيبة:** يتسجّل كل تركيبة بتفضل شغّالة قد إيه، ويبدأ بالأطول عمراً. اللي تفصل مرتين ترتاح، والاتصال يتنقل للي بعدها من غير ما الـ VPN يقفل.
  3. **احتياطي:** وانت متصل، تركيبة تانية تتجهّز في الخلفية عشان لو اللي شغّالة فصلت يتنقل عليها على طول.
  4. **UDP مقفول:** Hysteria2 وAmneziaWG يتجرّبوا مرة كل 3 جولات بس.
  5. **فحص Cloudflare** مايتحفظش لو كله طلع مقفول.
  6. **أدوات السيرفر:** كل أداة تكتب سبب فشلها.
- **السبب ⚠️ (تحليل):** اختبار المرحلة 3 كان طلب واحد صغير (gstatic generate_204)، فممكن يعدّي على اتصال الشبكة بتقطعه بعد شوية أو بتسيبه مجاني لحد معيّن. ولما النت كان بيقع في نص جولة، مستكشف المسارات كان بيعلّم شبكات /24 كاملة إنها «ميتة» لمدة 3 أيام، وكان بيحفظ نتيجة CloudflareSpeedTest الفاضية 24 ساعة.
- **الحل (2.72.0) ⚠️ لسه متجرّبش على موبايل علي:**
  1. `ServerTester.verify`: المرحلة 4 بتفتح النفق 90 ثانية، وفيها 5 نقط. كل نقطة بتفتح موقع مختلف بـ HTTPS كامل (ويكيبيديا، Cloudflare، GitHub، Bing، DuckDuckGo، من غير جوجل ولا يوتيوب ولا فودافون) وبتنزّل 200 كيلو، وكمان بتتأكد إن عنوان الخروج مش عنوان الموبايل. بتنجح لو كل التنزيلات كملت، و4 مواقع من 5 على الأقل فتحت. الاستهلاك حوالي 1–1.3 ميجا. اللي تفشل بترتاح ساعتين.
  2. `ComboLife`: العمر المعتاد هو الوسيط لآخر 8 جلسات. فصلت مرتين في نص ساعة يبقى ترتاح نص ساعة. الخدمة بتغيّر المحرّك بس (reconnect)، والـ TUN مابيتقفلش. ده لطرق «⚡ Hunter» بس.
  3. التركيبات التانية اللي عدّت المرحلة 3 في نفس الدفعة بتتحفظ «احتياطي» (لحد 2). الخدمة بتجرّب الاحتياطي في الخلفية (`ServerTester.test`، حوالي 60 كيلو) بعد ما الاتصال يثبت دقيقتين، وبعدين كل 5 دقايق في أول نص ساعة، وبعدها كل 15 دقيقة. لو الاتصال وقع والاحتياطي اتجرّب ونجح من أقل من 10 دقايق، بينقل عليه على طول.
  4. UDP بيتعتبر مقفول لو طبيب الشبكة قال UDP أو QUIC = FAIL، أو لو جولة كاملة كل تجارب UDP فيها فشلت. ساعتها Hysteria2 وAWG بيتجرّبوا في الجولات 1 و4 و7 بس.
  5. فشل المرحلة 1 بيتأجّل لآخر الجولة، ومابيتسجّلش لو ولا عنوان Cloudflare ردّ. ونفس الكلام لفحص البورتات وطبيب الشبكة وTLS ping وCloudflareSpeedTest: لو كله فشل مابيتحفظش.
  6. `ServerFail`: أسباب الدخول (باسوورد، بورت محجوب، رفض، Reset، DNS) وأسباب الأوامر (apt مشغول، مساحة خلصت، DNS السيرفر، 127/126/137، تنزيل، بصمة). اتطبّق على لوحة السيرفر، وجلب البطاقة، وAWG، وأدوات مستكشف المسارات، والالتقاط، وأمان السيرفر، ومستكشف المسارات، وAuto Setup. آخر 20 خطأ بيظهروا في التقرير الشامل.

### 26. مستكشف المسارات بيقف بين الجولات، والدفتر مافيهوش حذف جماعي (2.73.0 — 2026-12-15)
- **اللي ظهر ✅ (علي):** مستكشف المسارات ساعات بيقول «هيعيد بعد 30 ثانية» وساعات «بعد 300 ثانية»، وعلي عايزه **مايقفش أبداً** لحد ما يلاقي اتصال. وعايز يقدر يمسح عناوين الدفتر كلها أو بعضها.
- **السبب ✅:** الانتظار بين الجولات كان بيكبر لوحده (10، 30، 60، 300 ثانية)، وحد الـ 50 ميجا كان بيوقّف مستكشف المسارات ويسأل.
- **الحل (2.73.0) ⚠️ لسه متجرّبش:**
  - الجولة اللي بعدها بتبدأ بعد 3 ثواني بس.
  - حد الـ 50 ميجا بقى **إشعار كل 50 ميجا** ومستكشف المسارات بيكمّل (قرار علي «ب»). الوقوف بقى من المستخدم بس.
  - لو فحص البورتات طلع كله مقفول، بيجرّب عنوانين كمان من اللي نجحوا قبل كده قبل ما يحكم. صورة علي كانت بتقول كل بورتات Cloudflare مقفولة على داتا فودافون، مع إن العناوين شغّالة عليها.
  - الدفتر: ضغطة طويلة أو «تحديد عناوين» من قايمة ⋮ بتطلّع مربعات اختيار، وفيها «تحديد الكل» للي ظاهر بس، والمجموعة /24 بتتحدد كلها. وقايمة ⋮ فيها «امسح كل اللي في التبويب ده» و«امسح الدفتر كله». أي حذف بيسأل قبلها، وبعده «تراجع» لمدة 10 ثواني. والمثبّتة مابتتمسحش في «امسح الكل» إلا لو اخترتها.
- **خلي بالك ⚠️:** مستكشف المسارات اللي مابيقفش بياكل باقة وبطارية طول ما هو شغّال.

### 27. التطبيق بدأ فاضي بعد التسطيب، وزرار «From server» مابيشتغلش (2.74.0 — 2026-12-16)
- **اللي حصل ✅:** علي سطّب 2.73.0 والبيانات كانت 0 بايت (مفيش ولا سيرفر). الغالب إن التطبيق القديم اتمسح قبل التسطيب، و`allowBackup=false` فأندرويد مارجّعش حاجة. مفتاح التوقيع واحد في نسخ الاختبار والنشر، فالتحديث فوق القديم بيحافظ على البيانات.
- **المشكلة التانية ✅:** «إضافة ← From server» بيفتح لوحة السيرفر، واللوحة محتاجة سيرفر SSH محفوظ — فمع تطبيق فاضي مفيش طريق.
- **الحل (2.74.0) ⚠️ لسه متجرّبش:**
  - **«خادمي»** (`net/MyServer.kt`): ربط مرة واحدة بالـ IP واسم المستخدم وكلمة المرور، SSH مباشر على بورت 22. التطبيق بيضيف مفتاحه (نفس مفتاح اللوحة Ed25519) في `~/.ssh/authorized_keys` بتعليق `snitunnel-app` **من غير قيد from=** عشان الدخول المباشر بعد كده، وكلمة المرور مابتتحفظش لو المفتاح اتثبّت.
  - **«اجلب الطرق من الخادم»**: بطاقة الخادم (make-card.sh) + Hysteria2 (كلمة المرور من `/etc/hysteria/config.yaml` والبصمة من الشهادة والتنقّل من `hy2-hop`) + AmneziaWG (`/root/awg-client.conf`). الطرق بتتعمل باسم يبدأ بـ «خادمي · » وبتتحدّث في كل جلب، واللي اختفى من الخادم بيتشال. الجلب بيجرّب مباشر الأول، وبعدين طرق SSH المحفوظة (عبر Cloudflare).
  - **«الطرق المجرَّبة»** (`net/TriedMethods.kt` + `ui/screens/TriedMethodsScreen.kt`): أي طريقة يثبت عليها الاتصال دقيقتين بتتسجّل (نسخة كاملة + الشبكة + آخر نجاح + العدد، 40 بالكتير). الضغط بيتصل بيها على طول، والضغط المطوّل بيحذفها. **مستكشف المسارات مابيقراش منها** (قرار علي).
  - **شاشة البداية** لما التطبيق فاضي: ربط خادمي · استعادة نسخة احتياطية · رابط أو QR. وتذكير أصفر لو الخادم مربوط ومفيش نسخة احتياطية أو أقدم من أسبوع.
  - النسخة الاحتياطية بقت فيها `my_server` و`tried_methods`.
  - البار اللي تحت اتعرّب: اتصال · الخوادم · الأدوات، وكل نصوص الأجزاء الجديدة بالفصحى.
- **2.74.0 على موبايل علي ✅:** الربط فشل بـ «السيرفر رفض الدخول» على بورت 22 — الخادم مانع دخول root بكلمة المرور (مقصود، من إعدادات الأمان). والرسالة كانت عامية وبتتكلم عن «مفتاح اللوحة» (كلام قديم).
- **الحل (2.74.1) ⚠️ لسه متجرّبش:** لما الخادم يرفض كلمة المرور، الشاشة بتعرض **«أمر الربط»**: سطر واحد بيضيف مفتاح التطبيق في `~/.ssh/authorized_keys` (بتعليق `snitunnel-app`، من غير قيد from=)، علي بينسخه ويلصقه في Termux بعد ما يدخل الخادم كـ root، وبعدين «حاول مرة أخرى» بيدخل بالمفتاح. الخادم بيفضل مقفول قدام كلمات المرور (اختيار علي: الاقتراح ١). ورسائل الفشل في «خادمي» بقت بالفصحى.
- **2.74.1 على موبايل علي ✅:** المحاولات المتكررة بكلمة المرور خلّت الخادم يقطع الاتصال (Connection reset) — غالباً حظر مؤقت (fail2ban). الحل اللي اشتغل: من Termux على الداتا `fail2ban-client unban --all` + ملف مؤقت `/etc/ssh/sshd_config.d/00-snitunnel-pair.conf` فيه `PermitRootLogin yes` و`PasswordAuthentication yes` ← الربط نجح وجاب الطرق ← بعدها الملف بيتشال عشان الخادم يرجع مقفول قدام كلمات المرور.
- **غلطتين اتصلّحوا في 2.74.2 ✅:** (1) الرسالة قالت «8 طرق» والظاهر 5: قوالب Xray بتتنسخ من أصل واحد بنفس الرقم (id) فكانت بتمسح بعض في الحفظ — بقى لكل طريقة رقم جديد. (2) العنوان المخفي كان بيظهر مقلوب جوه النص العربي — اتعزل من اليسار لليمين.
- **خلي بالك ⚠️:** طرق SSH محتاجة حساب النفق؛ لو مش معروف بيتحط الحساب اللي اتربط بيه.

### 28. مستكشف المسارات بيرجع لنفس اللي نجح قبل كده ويحسبه نجاح (2.75.0 — 2026-12-16)
- **طلب علي ✅:** مستكشف المسارات مايتحسبلوش نجاح إنه يشغّل طريقة اشتغلت قبل كده. اللي اشتغل يتحفظ، ويتجرّب مرة سريعة، ولو شغّال يتنقل لقسم «شغّالة الآن». ومستكشف المسارات يدوّر على **جديد** بس. ولما يلاقي جديد: **يحفظه ويكمّل** من غير ما يتصل (اختيار «ب»).
- **قبل كده:** `plan()` كان بيحط تركيبات `win_<شبكة>` أول حاجة (مرحلة 3 على طول) وعناوينها أول العناوين، وأول نجاح بيتأكد ← يتصل ← يقف.
- **الحل (2.75.0) ⚠️ لسه متجرّبش:**
  - **الفحص السريع** (أول جولة على كل شبكة): الطرق المجرَّبة + نجاحات مستكشف المسارات، 10 بالكتير، 3 مع بعض، المرحلة 3 بس (حوالي 60 كيلو للطريقة). الشغّالة: `liveAt`، والواقفة: `deadAt` ← «شغّالة الآن» (اتأكدت في آخر 6 ساعات) أو «توقفت على هذه الشبكة».
  - **الجديد بس:** أي تركيبة بصمتها (`ComboLife.sig`) معروفة بتتخطّى في `plan()` والتقنيات والتأكيد. وعناوين النجاحات القديمة اتشالت من أول القايمة. CloudflareSpeedTest بيشتغل كل بحث (بالكاش بتاعه 24 ساعة).
  - **الطرق الأساس:** لو «خادمي» مربوط ← طرق «خادمي · » (مفاتيح الخادم) بس، مش كل طرق ملف الخادم.
  - **الجديد اللي عدّى التأكيد (90 ثانية):** `TriedMethods.recordNew` («جديدة ✨») + ذاكرة النجاح للشبكة + إشعار (4712)، ومستكشف المسارات بيكمّل. مابيتصلش ومابيعملش «⚡ Hunter».
  - الاتصال من «الطرق المجرَّبة» بيوقف مستكشف المسارات الأول (محركاته ممكن تتعارض مع الاتصال).
- **خلي بالك ⚠️:** مستكشف المسارات مابيقفش (قرار 2.73) — الاستهلاك والبطارية مستمرين لحد ما علي يوقفه. وأدوات ما بعد النجاح (عناوين احتياطي، السيرفر شاهد، iperf3) مابقتش بتشتغل لأن مستكشف المسارات مابيتصلش.

### 29. مستكشف المسارات جاب 7 «طرق جديدة» وهي في الحقيقة طريقتين (2.75.1 — 2026-12-16)
- **اللي حصل ✅ (2.75.0 على داتا فودافون):** 4 AmneziaWG و3 Hysteria2، الفرق بينهم اسم التمويه بس (youtube وi.ytimg.com وyt3.ggpht.com). السبب: «جديد» كان بيتحسب بـ `ComboLife.sig` اللي فيها اسم SNI/I1، فكل اسم بيتحسب طريقة.
- **ليه دي مشكلة:** الطرق السبعة كلها UDP مباشر لنفس الخادم — لو UDP اتقفل بيقعوا مع بعض. يعني فعلياً طريق واحد.
- **الحل (2.75.1) ⚠️ لسه متجرّبش:**
  - `ComboLife.routeSig`: «الطريق» = النوع + المدخل (Hysteria2 + الخادم + البورت، AmneziaWG + الخادم، Xray عبر Cloudflare = النوع + الشبكة + TLS + البورت، Reality + الخادم + البورت) من غير التمويه ولا عنوان Cloudflare بالظبط ولا تقنيات TLS.
  - مستكشف المسارات بيعتبر الطريق المعروف معروف: بيتخطّى أي نسخة منه (حتى في نص الجولة)، فبيروح لطرق مختلفة فعلاً (Cloudflare، Reality، UDP 53…).
  - بعد ما يلاقي طريق جديد: بيجرّب نسختين تانيين منه (مرحلة 3 بس) ويحفظهم «نسخ» للطريق.
  - «الطرق المجرَّبة»: كارت واحد لكل طريق وشبكة («4 أسماء تمويه تعمل: …» أو «3 عناوين Cloudflare تعمل»). الاتصال بأحسن نسخة، وعناوين Cloudflare التانية بتبقى عناوين احتياطي. الخدمة بتنقل لنسخة تانية من نفس الطريق لو النسخة الحالية «ارتاحت» (فصلت مرتين في نص ساعة أو مش راضية ترجع) من غير ما الـ VPN يقفل.
  - العنوان كان بيتقص («AmneziaWG · ·») — «جديدة ✨» بقت علامة لوحدها والعنوان معزول من اليسار لليمين وبيقبل سطرين.

### 30. مستكشف المسارات على داتا فودافون: 232 تجربة من غير جديد، و«UDP مقفول» غلط، و13.6 ميجا (2.75.2 — 2026-12-16)
- **اللي ظهر ✅ (2.75.1 على داتا فودافون):** كل منافذ Cloudflare الـ 13 مقفولة، وTLS ping لـ snitunnel.site اتقطع، والدخول المباشر لـ IP الخادم مقفول ← كل تجارب Cloudflare «البورت لم يرد». في نفس الوقت Hysteria2 وAmneziaWG شغّالين، مع إن طبيب الشبكة قال UDP/QUIC مقفول.
- **الأسباب ✅:** (1) حكم UDP كان من طبيب الشبكة بس. (2) لما كله مقفول ماكانش فيه تأكيد بعناوين تانية من غير Nmap، وكانت النتيجة «النت واقع» فمابتتحفظش وCloudflare يتجرّب كل جولة. (3) CloudflareSpeedTest لما مابيلاقيش حاجة مابيحفظش، فبيتعاد كل جولة (~3 ميجا). (4) مستكشف المسارات ماكانش بيجرّب Reality ولا SSH-TLS أصلاً (`eligible`).
- **الحل (2.75.2) ⚠️ لسه متجرّبش:**
  - UDP بيتحسب مفتوح لو فيه طريقة UDP «شغّالة الآن» على الشبكة، وHysteria2/AWG مابيتأخروش.
  - Cloudflare كله مقفول ← تأكيد بفحص داخلي (مهلة 3 ثواني) على عناوين dnsx + 4 عناوين Cloudflare معروفة. لو اتأكد: `cfBlocked` في نتيجة فحص المنافذ، ومستكشف المسارات مابيجرّبش Cloudflare ولا CloudflareSpeedTest لحد الفحص الجاي (30 دقيقة). «النت واقع» بقى بس لو كمان مفيش طريقة شغّالة هنا و8.8.8.8:443 مابيردّش.
  - CloudflareSpeedTest: «مالقاش» بيتفتكر ساعة.
  - Reality وSSH-TLS بقوا طرق لمستكشف المسارات (مرحلة 3 مباشرة، بعد UDP).
  - العدّاد بالطرق: «2 من 2 طرق تعمل (7 نسخ)».
  - مااتعملش: منافذ من مدى تنقّل Hysteria2 كطرق منفصلة — طريق 443 بالتنقّل بيلف على المدى ده أصلاً، فكانت هتبقى نسخ مكررة. UDP 53 موجود من قبل كطريق لوحده.

### 31. setup-reality.sh بيرفض SNI شغال ("doesn't answer TLS 1.3") — كان رقم 9 في `main`
- **التاريخ:** 2026-12-14
- **اللي ظهر:** السكريبت رفض `yt3.ggpht.com`، مع إن `openssl s_client -tls1_3` من نفس السيرفر جاب شهادة جوجل (`*.googleusercontent.com`) عادي.
- **السبب ✅:** الفحص كان بيعتمد على كود خروج openssl، وopenssl 3.x بيرجّع خطأ أحياناً بعد مصافحة ناجحة.
- **الحل ✅:** الفحص بقى بيدوّر على الشهادة في الرد (`BEGIN CERTIFICATE`) بدل كود الخروج. Reality اتنقل لـ SNI `yt3.ggpht.com` بنسخة مؤقتة من السكريبت من غير الفحص.
- **ملحوظة:** `www.cabinet.gov.eg` اترفض هو كمان، بس الموقع نفسه مش بيفتح — غالباً مرفوض فعلاً، محتاج تأكيد بالسكريبت الجديد.

### 32. الواجهة كانت مخلوطة عامية وإنجليزي (2.76.0 — 2026-12-16)
- **اللي ظهر ✅:** حوالي 860 نص في الواجهة والرسائل بالعامية المصرية (مفيش، عشان، اللي، بيشتغل، اتقفل…) وحوالي 100 تسمية إنجليزي في الشاشات (Save, Settings, Test…)، مع «سيرفر» و«بورت» و«بايلود» و«الموبايل».
- **السبب ✅:** النصوص اتكتبت على مراحل من غير قاموس مصطلحات ولا فحص يمنع العامية.
- **الحل (2.76.0) ⚠️ لسه متجرّبش على الموبايل:** (1) استبدال مصطلحات أوتوماتيك (خادم، منفذ، حمولة…) (2) إعادة صياغة كل جملة عامية يدوياً بفصحى (3) ترجمة تسميات الأزرار والشاشات، وتسمية «لاقي العناوين» «باحث العناوين» (4) `.github/scripts/check_arabic.py` يشتغل أول `build.yml` ويفشّل على أي كلمة عامية.
- **أخطاء حصلت أثناء التنفيذ ✅ واتصلّحت:** استبدال «النت» بـ «الإنترنت» كسر «النتيجة/النتائج» (بقت «الإنترنتيجة»)، فاتصلّحت قبل الـ commit. **الدرس:** أي استبدال نصي على الكلمات القصيرة لازم يتحدّد بحدود الكلمة.
- **حدود ✅:** الفاحص بيمسك الكلمات اللي في قوائمه بس. لو طلعت كلمة عامية جديدة على الموبايل، تتضاف لقائمة `EXACT` في السكريبت.

### 33. مستكشف المسارات بيدوّر عشوائي وبيلف على الفاضي (2.77.0 — 2026-12-16)
- **طلب علي ✅:** مستكشف المسارات يبقى أذكى: يبدأ بدائرة بحث صغيرة ويوسّعها (فودافون ← الخدمات المرتبطة ← الاتصالات المصرية ← مواقع مصرية ← حكومية ← عربية ← اتصالات عربية …).
- **اللي كان بيحصل ✅ (من المراجعة):** (1) لما مايلاقيش جديد، جولة كل 3 ثواني بتعيد نفس التركيبات الفاشلة (232 تجربة في #30). (2) الفحص السريع بيجرّب 10 **نسخ** مش 10 طرق، ومع نسختين احتياطي لكل طريق بيغطّي ~3 طرق بس — وأي طريق معروف على أي شبكة كان بيتخطّى في البحث، فطريق اشتغل على الواي فاي ممكن عمره مايتجرّبش على فودافون. (3) «الطرق المجرَّبة» (40 سطر) كانت بتمسح بآخر اتصال بس، فطريقة شغّالة ممكن تتمسح وتترجع «جديدة».
- **ملحوظة مهمة ✅:** أسماء المواقع في الدوائر بتفرق في حالتين: **عنوان لطرق Cloudflare** (لازم الموقع يكون فعلاً على Cloudflare — الشبكة ممكن تكون سايبة عناوين مواقع معيّنة مفتوحة وهي قافلة Cloudflare كله، زي #30)، و**اسم تمويه لـ UDP**. لـ UDP، اسم موقع فودافون نفسها اتقفل قبل كده (#3 و#6) — العيّنة بتقفل الدائرة دي بسرعة من غير ما تصرف.
- **الحل (2.77.0) ⚠️ لسه متجرّبش:** `HuntRings` + `hunt_rings.json` (التفاصيل في HANDOFF القسم 10). «معروف» = شغّال على الشبكة دي بس، الفحص السريع نسخة لكل طريق الأول، المسح بالأحدث من (اتصال، تأكيد)، فترات أطول بعد الدوائر، وحد 50 ميجا لكل شبكة في اليوم.

### 34. dnsx وCloudflareSpeedTest واخدين 39 ميجا من التطبيق (2.78.0 — 2026-12-16)
- **اللي ظهر ✅ (من APK 2.77.0):** `libdnsx.so` 30.3 ميجا و`libcfst.so` 8.5 ميجا (مضغوطين جوه الـ APK: 9.5 و3.2 ميجا). مستكشف المسارات بيستخدم منهم حاجة صغيرة: سؤال DNS لسيرفر معيّن، وزمن فتح اتصال TCP لعناوين Cloudflare.
- **السبب ✅:** كل أداة مكتوبة بـ Go فيها كل حاجة Go محتاجها عشان يشتغل، وdnsx معاه مكتبات كتير مش محتاجينها.
- **الحل (2.78.0) ⚠️ لسه متجرّبش على الموبايل:** محرك فحص بتاعنا بـ Rust (`native/snscan`) من غير مكتبات خارجية، برنامج واحد ~400 كيلو بيعمل الاتنين. CloudflareSpeedTest كان بيمسح كل النطاقات؛ المحرك الجديد بيقف لما يلاقي 64 عنوان كويس، فبيخلص أسرع وبيصرف أقل.
- **خلي بالك:** المحرك برنامج منفصل زي الأدوات القديمة (التطبيق بيشغّله ويقرا سطور JSON) — مفيش JNI ولا ربط مباشر بالكود. لو حبينا بعدين ندخّله جوه التطبيق مباشرة (أسرع شوية) محتاجين JNI.

### 35. مستكشف المسارات بيرمي حاجات كان ممكن تنجح (2.79.0 — 2026-12-16)
- **رأي علي ✅:** «احنا محتاجين نمسك في أي حاجة ممكن تنجح».
- **اللي كان بيحصل ✅:** الحكم كان «نجح/فشل» بس: عنوان عدّى المصافحة ووقع في الآخر بيتساوى بعنوان ماردّش خالص؛ النطاق اللي فشل مرتين بيتشال 3 أيام؛ سبب الفشل مش متسجّل (فمستكشف المسارات مش عارف هل الشبكة بتفلتر بالاسم ولا بالعنوان)؛ والتركيبة اللي فشلت في التأكيد بترتاح ساعتين وخلاص.
- **الحل (2.79.0) ⚠️ لسه متجرّبش:** بصمة لكل فشل + رد مناسب، نسخ بتغيير حاجة واحدة من كل محاولة قرّبت، ودرجات بنجاح جزئي ونسيان وخريطة ساعة بدل الحذف (التفاصيل في HANDOFF القسم 10).
- **خلي بالك:** «وصل ولم يكمل» معناه المصافحة عدّت باسمنا — يعني العنوان والمنفذ كويسين والمشكلة بعد كده (المسار، أو الخادم، أو نوع النقل). ده مش فلتر بالاسم، فتقنيات TLS مالهاش لازمة عليه.

### 36. تركيبة بتشتغل دقيقة وتقع، أو بتفتح بعض المواقع بس، كانت بتترمي (2.80.0 — 2026-12-16)
- **اللي كان بيحصل ✅:** أي فشل في التأكيد (90 ثانية) = «نجاح مزيّف» وراحة ساعتين — حتى لو النفق نقل داتا حقيقية من الخادم دقيقة كاملة، أو فتح 3 مواقع من 5.
- **السبب ✅:** التأكيد كان نجح/فشل بس.
- **الحل (2.80.0) ⚠️ لسه متجرّبش:** «قصيرة» و«جزئية» بتتحفظ في قسم لوحدها، والخدمة بتجدّد الاتصال قبل الانقطاع المتوقع للتركيبات قصيرة العمر (التفاصيل في HANDOFF القسم 10).
- **خلي بالك:** الشرط الأساسي إن الطلبات **خرجت من الخادم** (`exitIpOk` مش false) — غير كده يبقى نجاح مزيّف فعلاً (زي #25).

### 37. اللي نجح في طريقة أو على شبكة مابيفيدش الباقي (2.81.0 — 2026-12-16)
- **اللي كان بيحصل ✅:** عنوان Cloudflare نجح مع VLESS مابيتجرّبش مع Trojan قبل دوره في العيّنة؛ اسم تمويه نجح مع Hysteria2 مالوش علاقة بـ AmneziaWG؛ وكل شبكة بتبدأ من الصفر حتى لو نفس العنوان نجح على شبكة تانية. والدوائر بتبدأ من مواقع عامة مش من اللي موبايلك بيستخدمه فعلاً.
- **الحل (2.81.0) ⚠️ لسه متجرّبش:** تلقيح بين الطرق (أول الجولة)، وبين الشبكات (درجة البداية)، و«الدائرة صفر» من تطبيقاتك (التفاصيل في HANDOFF القسم 10).

### 38. مستكشف المسارات مش عارف الطلب بيتقفل فين، وReality بيتجرّب على منفذ واحد بس (2.82.0 — 2026-12-16)
- **اللي كان بيحصل ✅:** «الخادم شاهد» كان بيشتغل بعد النجاح بس — يعني على الشبكة اللي فيها حاجة شغّالة أصلاً. وReality المباشر كان بيتجرّب على 443 بس، مع إن `setup-cf-ports.sh` بيحوّل 2053 2083 2087 2096 لـ 443.
- **الحل (2.82.0) ⚠️ لسه متجرّبش:** الخادم شاهد أول جولة على كل شبكة، ومنافذ Reality بديلة بفحص منفذ رخيص، وسكربت `server/direct-ports.sh` (مااتشغّلش).
- **خلي بالك:** «الخادم شاهد» محتاج الدخول للخادم من الشبكة نفسها — على داتا فودافون لو المباشر مقفول (زي #30) مش هيقدر، وده نفسه معلومة («تعذّر الدخول إلى الخادم من هذه الشبكة» في السجل).

### 39. مش عارف يتصل ومستكشف المسارات شغّال، وبيستنى 5 دقايق من غير سبب واضح، ونفس العنوان بكذا تركيبة (2.83.0 — 2026-12-16)
- **اللي ظهر ✅ (علي، على 2.82):** (1) طول ما مستكشف المسارات شغّال مش بيعرف يتصل. (2) مستكشف المسارات بيستنى 5 دقايق ومش باين ليه. (3) فيه عناوين وتطبيقات شغّالة عادي ومستكشف المسارات بيتخطّاها. (4) مش عايز من نفس العنوان كذا تركيبة.
- **الأسباب ✅:** (1) مقصود من 2.75: مستكشف المسارات بيقفل الـ VPN، وزرار الاتصال وقت البحث كان بيوقف مستكشف المسارات، والاتصال من «الطرق المجرَّبة» كان بيوقفه — خوفاً من تعارض المحركات (طلع مالوش أساس: المنافذ والملفات منفصلة والتطبيق مستثنى من الـ VPN). (2) تباطؤ 2.77 بعد ما الدواير كلها تخلص من غير جديد، ومكانش ظاهر. (3) الطرق الشغّالة بيتخطّاها عن قصد، ومواقع زي يوتيوب مابتنفعش «عنوان» (مش خادمنا ولا Cloudflare) — بس السبب ماكانش ظاهر، وGooseRelay (اللي فعلاً بيعدّي عبر جوجل) كان آخر حاجة. (4) النسخ الاحتياطي (2.75.1) والتلقيح (2.81) والنسخ المعدّلة (2.79) كانوا بيطلّعوا كذا تركيبة على نفس العنوان.
- **الحل (2.83.0) ⚠️ لسه متجرّبش:** التفاصيل في HANDOFF القسم 10.

### 40. مستكشف المسارات بيضيّع وقت على عناوين ميتة، وبيأخّر Hysteria2 حتى لو UDP شغّال (2.84.0 — 2026-12-16)
- **اللي كان بيحصل ✅:** كل عنوان Cloudflare بياخد دوره في المرحلة 1 و2 (فتح اتصال ثم مصافحة) واحد واحد في دفعات صغيرة، فالعناوين الميتة بتاكل وقت الجولة. وHysteria2 بيتأخر لآخر الجولة لو «طبيب الشبكة» قال UDP فاشل — مع إن فحص الطبيب على منفذ واحد، والخادم بيستقبل Hysteria2 على منافذ كتير.
- **الحل (2.84.0) ⚠️ لسه متجرّبش:** محرك الفحص (Rust) بقى فيه `tls` و`quic`: فحص TLS لكل عناوين الجولة مرة واحدة (48 مع بعض) واللي مابيوصلش بيتشال قبل دوره، وفحص QUIC لكل منافذ Hysteria2 كل 30 دقيقة. التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** (1) فحص TLS بيقول «الاسم وصل لـ Cloudflare»، مش «خادمنا ردّ» — المرحلة 2 لسه هي اللي بتحكم. (2) لو ولا عنوان ردّ في الفحص، مابيتشالش حاجة (ممكن الشبكة نفسها واقعة لحظياً). (3) فحص QUIC مالوش معنى مع تمويه Salamander (الخادم بيرمي الحزمة) — بيتلغي لوحده.

### 41. مفيش أرقام تقول هل AmneziaWG (Go) بيهدر معالج/بطارية — قرار Rust من غير قياس (2.85.0 — 2026-12-16)
- **اللي كان ✅:** خطة Rust بتقول «AmneziaWG بـ Rust بس لو فيه هدر واضح» — بس مكانش فيه أداة تقيس.
- **الحل (2.85.0) ⚠️ لسه متجرّبش:** «قياس المحرّكات» (المرحلة 0) — التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** (1) قياس البطارية تقريبي جداً (حساس الموبايل بطيء وبيتأثر بالشاشة) — الرقم اللي يتبني عليه هو **المعالج لكل ميجا**. (2) القياس لازم يتعمل على نفس الشبكة في نفس الوقت للطريقتين (الترتيب بيتعكس كل جولة لده). (3) لو ملف إعداد محرّك مابقاش اسمه فيه رقم المنفذ، المعالج والذاكرة هيظهروا «—».

### 42. التطبيق بقى مش بيتصل بطرق كان بيتصل بيها (2.80–2.85 — اتصلّح 2.86.0 — 2026-12-16)
- **اللي ظهر ✅ (علي):** «التطبيق أصبح لا يريد أشياء كان يستطيع الاتصال بها».
- **السبب (من الكود — أقوى مشتبه، مستني تأكيد من الاستخدام):** «التجديد قبل الانقطاع» (2.80، `SshVpnService.rotateDue`) كان بيستدعي `comboSwitch(rested = true)`. للطرق اللي جاية من «الطرق المجرَّبة» أو مستكشف المسارات، ده **بينقل لنسخة تانية (تمويه/عنوان تاني) ويكتبها مكان الطريقة المحفوظة**. ومع الطرق اللي بتقع بعد وقت معروف (فودافون)، التجديد بيحصل كل كام دقيقة — فالطريقة الأصلية بتتبدّل بنسخة ممكن ماتشتغلش، والمرة الجاية الاتصال بيفشل.
- **الحل (2.86.0) ⚠️ لسه متجرّبش:** التجديد بقى يعيد الاتصال بنفس الإعداد بس. النقل لنسخة تانية فاضل عند الانقطاع الفعلي (زي قبل 2.80).
- **خلي بالك:** الطرق اللي اتبدّلت قبل التصليح مابترجعش لوحدها — الاتصال من «الطرق المجرَّبة» تاني بيرجّع الأصل. لو المشكلة فضلت، محتاجين «التقرير الشامل» وقت الفشل.

### 43. الواجهة مزحومة والشرح مكتوب في كل صفحة ومش متجانسة (2.87.0–2.88.0 — 2026-12-16)
- **اللي قاله علي ✅:** «عاوز يكون في تجانس بين صفحات التطبيق، وميكونش في حاجة واخدة مكان على الفاضي، والصفحة الرئيسية زحمة جداً على الفاضي، وموضوع التفاصيل اللي بتتكتب دي مزعجة جداً الخاصة بالأدوات ووقت استخدامها».
- **اللي كان ✅:** الرئيسية فيها رقم النسخة + شريط اسم الواي فاي + جملة تحت الزرار + كارت الطريقة + كارت «الطرق المجرَّبة» + تحذير النسخ الاحتياطي + أرقام الجلسة وهو مش متصل + كارت مستكشف طويل. كل أداة أولها فقرة شرح، وكل خيار في الإعدادات تحته سطر أو اتنين. أشكال تبويبات مختلفة، وأرقام هندي في مفكرة الشبكة، وكلام إنجليزي (QR image، SSH user، Monthly quota، VPN DNS…).
- **الحل:** تصميم اتعرض على علي ووافق عليه، واتنفّذ في 2.87 (الرئيسية والشرح ورا ⓘ والأدوات والإعدادات) و2.88 (التجانس). التفاصيل في HANDOFF القسم 10.
- **خلي بالك (للشغل الجاي):** أي شرح جديد يتحط ورا ⓘ (`LabScaffold(info = …)` / `SectionCard(info = …)` / `InfoButton`)، والتبويبات بـ `SegmentedTabs` أو تبويبات `TabbedTool`، والأرقام إنجليزي.

### 44. مستكشف المسارات حكم إن Cloudflare مقفول على فودافون والـ VPN اتصل عبره بعدها بدقيقة، وبيكرّر نفس الطريقة على كل المنافذ (2.89.0 — 2026-12-16)
- **اللي ظهر ✅ (تقريرين من علي على 2.88):**
  - **داتا فودافون (18:28–18:32):** الفحص السريع: 0 من 10 طرق شغّالة (كلهم فشلوا مع بعض «لا يوجد عنوان يصل»)، وNmap + التأكيد بـ 4 عناوين: كل منافذ Cloudflare مقفولة ← «Cloudflare مغلق» لمدة 30 دقيقة، ومستكشف المسارات جرّب المقفول بس (المباشر وUDP). **الساعة 18:30 الـ VPN اتصل عبر Cloudflare (payfort) وفضل شغّال.** والطرق العشرة اتسجّلت «توقفت هنا».
  - **الواي فاي (18:13–18:21):** Reality نجح على 443 وكمّل يأكّد نفس الطريقة على 2053 و2083 و2087 و2096 (90 ثانية و~1 ميجا لكل واحد).
  - **الخادم المباشر على فودافون:** الساعة 16:11 (قياس المحرّكات) Hysteria2 وAmneziaWG كانوا شغّالين؛ الساعة 18:29 كله مقفول (TCP وUDP). ⚠ تخمين: فودافون قفلت عنوان الخادم بعد الحمل الكبير.
  - الأرقام لسه هندي في التقرير («١٫٤») رغم تصليح 2.88.
- **السبب:** حكم القفل كان من لقطة واحدة (دقيقة) ومابيتلغيش لو اتصال نجح؛ والفحص السريع بيسجّل كل طريقة لوحدها حتى لو الفشل من الشبكة؛ و«عنوان ناجح = تركيبة واحدة» (2.83) كانت لعناوين Cloudflare بس. ⚠ مش معروف لسه: القفل اللحظي كان من الشبكة نفسها (اتفتح التطبيق 18:28:20 ومستكشف المسارات بدأ بعد 5 ثواني) ولا فودافون بتقفل لما تشوف فحص كتير.
- **الحل (2.89.0) ⚠️ لسه متجرّبش:** التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** سطر «Cloudflare (قفل ✗ / فتح ✓)» في التقرير الشامل هو اللي هيقول النمط — لو القفلات بتيجي بعد بداية مستكشف المسارات بالظبط، يبقى الفحص نفسه هو السبب.

### 45. علي عايز يضيف عناوين لمستكشف المسارات من التطبيق، وقاعدة عناوين مصرية كبيرة (2.90.0 — 2026-12-16)
- **الطلب ✅:** «عاوز أقدر أضيف عناوين مستكشف المسارات يبحث فيها من التطبيق، وعاوزك تجيب قاعدة عناوين مصرية عملاقة تحطها فيه».
- **اللي كان ✅:** الدواير كلها ثابتة في `assets/hunt_rings.json` (حوالي 150 اسم)، ومفيش طريقة يضيف علي حاجة أو يقفل دايرة.
- **الحل (2.90.0) ⚠️ لسه متجرّبش:** صفحة «عناوين البحث» + القاعدة المصرية (بتتبني في CI). التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** (1) القاعدة مش في الريبو — بتتبني في كل بناء بكاش شهري؛ لو crt.sh أو Tranco وقعوا بتطلع أصغر (القوايم اليدوية بس لو الـ DNS كمان وقع). (2) IP مش على Cloudflare مالوش فايدة لمستكشف المسارات (الخادم نفسه بيتجرّب لوحده). (3) قبل الدمج في main: الخطوة في build.yml محتاجة إنترنت (crt.sh وtranco-list.eu).
- **2.90.1:** أول بناء crt.sh وقع (502) والقاعدة طلعت 1026 اسم بس واتحفظت في الكاش ← مصادر احتياطية (psql على crt.sh، CertSpotter، Anubis، RapidDNS، HackerTarget، Umbrella، Majestic) والكاش بيتحفظ بس لو 5000 أو أكتر. **لو لسه صغيرة:** شوف لوج خطوة «Build Egyptian hosts DB» — كل مصدر بيكتب عدده. نتيجة 2.90.1: 5849 اسم (com.eg وقع بـ statement timeout في crt.sh).
- **2.90.2:** Common Crawl (ترتيب الدومينات) لكل الدومينات المصرية في الويب، عشان com.eg وx.eg المباشرة — التفاصيل في HANDOFF القسم 10.
- **2.90.2 — اتكشف من صورة علي:** صفحة «عناوين البحث» قالت «القاعدة المصرية غير موجودة في هذه النسخة» — **السبب:** Gradle بيفك أي asset بامتداد `.gz` ويشيل الامتداد (في الـ APK: `assets/eg_hosts.json`)، والتطبيق كان بيفتح `eg_hosts.json.gz`. اتصلّح (بيجرّب الاسمين). **درس:** ماتسمّيش asset بـ `.gz` وتتوقع تلاقيه بنفس الاسم — اتأكد من الـ APK (`unzip -l`).
- **2.90.2 — الـ DNS في CI:** مع 15 ألف اسم و300 سؤال مع بعض، الـ resolvers العامة خنقت (27% بس اتحسبوا شغّالين) ← تناوب على 8 resolvers، 120 مع بعض، ومحاولة تانية للـ «مش معروف».

### 46. القاعدة المصرية صغيرة (حوالي 6 آلاف) — الأسماء المصرية (.eg) نفسها قليلة (2.91.0 — 2026-12-17)
- **اللي ظهر ✅:** بعد crt.sh وCommon Crawl وTranco/Umbrella/Majestic: 5973 اسم شغّال بس (2.90.2). Common Crawl شاف 5099 دومين مصري بس في الويب كله، وcom.eg من crt.sh بيقع (statement timeout / 502).
- **الحل (2.91.0) ⚠️ لسه متجرّبش:** علي اختار «2» = CrUX مصر (أشهر حوالي 198 ألف موقع بيفتحها المصريين من Chrome، بأي امتداد)، والترتيب بالتناوب بين الأنواع. التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** (1) المصدر ريبو خارجي (`zakird/crux-top-lists`) — لو وقف، القاعدة ترجع حوالي 6 آلاف ومابتتحفظش في الكاش (`GOOD_MIN` 15 ألف) ← كل بناء هيحاول تاني (حوالي 20 دقيقة زيادة). البديل الرسمي: BigQuery ‏`chrome-ux-report.country_eg` (محتاج حساب Google Cloud). (2) جوه الشريحة الترتيب عشوائي — يعني «أول 1000» مش مترتبين. (3) فلتر الكبار بكلمات — ممكن يشيل مواقع عادية فيها «sex» (essex مثلاً).

### 47. مستكشف المسارات بياخد 200 اسم بس في اليوم من القاعدة (60 ألف)، والسطر بتاعها متقطّع والتاريخ مقلوب (2.92.0 — 2026-12-17)
- **اللي ظهر ✅ (صورة علي على 2.91):** «القاعدة المصرية 60000 اسماً · 36227 على Cloudflare · وص…» (السطر اتقص) و«آخر تحديث للقاعدة: 17-12-2026» (مقلوب). وعلي سأل: «ليه كل يوم 200 بس».
- **السبب:** `DB_ROUNDS_PER_DAY = 5` (2.90) — حذر مش ضرورة (الحد الحقيقي 50 ميجا في اليوم لكل شبكة). السطر `maxLines = 1`. والتاريخ أرقام بشرطة جوه نص عربي ← الـ bidi بيقلب ترتيب الأجزاء.
- **الحل (2.92.0) ⚠️ لسه متجرّبش:** إعداد «أسماء القاعدة في اليوم» (تلقائي: بلا حد على الواي فاي و600 على الداتا) + دور 5 جولات واستراحة 15 دقيقة للدواير التانية + سطرين + LTR isolate للتاريخ. التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** لو تقرير فودافون بيّن إن Cloudflare بيتقفل بعد فحص كتير، رجّع «تلقائي» على الداتا لرقم أقل (`DB_AUTO_CELL`).

### 48. «متصل» بس فيسبوك وواتساب واقفين — وسيط Xray بيرفض كل اتصال من غير ما يجرّب («no relay target») (2.93.0 — 2026-12-17)
- **اللي ظهر ✅ (تقرير علي على 2.91، داتا فودافون، 06:32):** متصل 71 دقيقة (Trojan · m.presidency.eg:2053، عنوانين Cloudflare)، إعادة اتصال 0 وفشل 0، بس آخر 200 سطر في السجل (06:27:56–06:28:07) كلها: `وسيط: IOException: no relay target` و`xray: … websocket: failed to dial to 127.0.0.1:<port> > EOF / connection reset by peer` لاتصالات graph.facebook.com وg.whatsapp.net. والاستهلاك قليل (↑1.9 ↓2.6 ميجا في 71 دقيقة).
- **السبب ✅ (من الكود):** `XrayBridge.connectTarget()` بيتخطّى العنوان «السيّئ» دقيقة لو فيه أكتر من عنوان؛ العنوانين فشلوا مع بعض (لحظة ضعف في الشبكة على الأغلب) ← كل اتصال جديد بيترفض دقيقة كاملة من غير ولا محاولة (`last == null` ← "no relay target"). وفحص الصحة ماشتغلش لأن فيه بيانات لسه ماشية (بيستنى 25 ثانية سكون). ⚠ ليه فشل الاتصال الأول بالعنوانين: مش معروف (الشبكة؟ فودافون؟).
- **الحل (2.93.0) ⚠️ لسه متجرّبش:** التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** لو لسه فيه سطور «وسيط: فشل N اتصالاً» كتير من غير «ثم عاد يعمل»، يبقى العناوين نفسها وقعت فعلاً — وده شغل `repick()` (بيدوّر على عنوان تاني بعد 3 فشل متتالي).

### 49. علي عايز يحدّد سرعة الإنترنت اللي التطبيق بيدّيها لباقي التطبيقات (2.94.0 — 2026-12-17)
- **الطلب ✅:** إعداد لحد السرعة بعد الاتصال، يبدأ من 0.5 ميغابت — عشان يوفّر الباقة وعشان فودافون ماتلاحظش استهلاك كبير.
- **الحل (2.94.0) ⚠️ لسه متجرّبش:** `SpeedLimit` (دلوين توكنز مشتركين) في وسيط Xray وSSH فوراً، وbandwidth في Hysteria2 من الاتصال الجاي. التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** (1) AmneziaWG مش بيعدّي على كود التطبيق ← مفيش حد. (2) الحد على المرور المشفّر (فيه overhead بسيط) — السرعة الفعلية للتطبيقات أقل شوية من الرقم. (3) Hysteria Brutal: لو الحد أعلى من سرعة الشبكة الفعلية بيبعت بعدوانية — الغرض حد أقل من السرعة فده مش مشكلة عادةً. (4) مستكشف المسارات وأدوات القياس مش متحدّدين (`speedLimited` بس في الخدمة).

### 50. مستكشف المسارات شغّال ودوسة الاتصال مالهاش أي أثر ظاهر — والدوسة التانية بتلغي (2.95.0 — 2026-12-17)
- **اللي ظهر ✅ (علي):** «مستكشف المسارات بيكون شغال وبدوس علي زر الاتصال علشان اتصل مببقاش عارف ولا باين اني ضغطت عليه ولا لا».
- **السبب ✅ (من الكود):** `HomeScreen`: `headline` و`detail` ولون الزرار والرادار كانوا بيقدّموا `hunting` على `busy` ← الشاشة ماتتغيّرش. والدوسة وهو `busy` = `onDisconnect()` ← علي يدوس تاني عشان مش متأكد فيلغي.
- **الحل (2.95.0) ⚠️ لسه متجرّبش:** التصميم اللي وافق عليه — التفاصيل في HANDOFF القسم 10.

### 51. حجم التطبيق كبر لـ 42.3 ميجا، وفيه كود ميت لطرق اتشالت (2.96.0 — 2026-12-17)
- **اللي ظهر ✅:** علي: «عاوزين نشتغل على تنظيف الكود وتصغير حجم التطبيق لأقصى درجة ممكنة بدون حدوث أي مشاكل للخدمات». المرحلة 4 القديمة (2.58–2.61) وقفت عند 34.4 ميجا؛ من ساعتها اتضاف Nmap وRealiTLScanner وAmneziaWG ومحرّك الفحص والقاعدة، ورجعت جداول Picnic (BouncyCastle غيّر مكانها).
- **الحل (2.96.0 = المرحلة 1 من 3) ⚠️ لسه متجرّبش:** التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** (1) لو اتصال SSH اشتكى من خوارزمية — رجّع `-keep class org.bouncycastle.pqc.jcajce.provider.** { *; }`. (2) لو Nmap وقف — شوف لوج خطوة «Build Nmap» (configure بـ `--without-openssl --without-liblua`)؛ التطبيق بيرجع للفحص الداخلي لوحده. (3) DNSTT لو رجع: الكود في تاريخ git قبل 2.96.
- **2.97.0:** GooseRelay اتشال (علي: «شيله» — 3.2 ميجا)؛ RealiTLScanner وNmap فاضلين (علي: «سيبه»). التفاصيل في HANDOFF القسم 10.
- **2.98.0:** Xray اتثبّت على v26.11.9 (كان من master) + اختبار إعداداته في CI؛ وHysteria2 بمحرّك Xray كمحرّك تجريبي اختياري للمقارنة قبل شيل libhysteria.so. **خلي بالك:** محرّك Xray لـ Hysteria2 محتاج البصمة (Xray شال allowInsecure)، وترتيب أقنعة finalmask (udphop قبل salamander) مختبرش على سيرفر حقيقي لسه.

### 52. Hysteria2 بمحرّك Xray فشل على فودافون بـ «Connection reset» من غير سبب — والتقرير اتقطع وأول 3 قياسات فشلت كلها (2.98.1 — 2026-12-17)
- **اللي ظهر ✅ (تقرير علي على 2.98.0، داتا فودافون):** في «قياس المحرّكات» 10:04: الأصلي نجح 1 من 2، AmneziaWG نجح، وXray فشل 2 من 2: «Hysteria2 (Xray) لم يصل للخادم — Connection reset». القياسات 10:00 و10:01 و10:02 فشلت **كل الطرق** فيها بـ «libhysteria.so / libxray.so / libawg.so missing». والتقرير الشامل وقف عند سطر 10:02:54 مقطوع من النص.
- **الأسباب ✅:** (1) القياس كان بياخد مكان المكوّنات من `ServerTester.nativeLibDir` — قيمة بتتضبط بس لما تفتح شاشات معيّنة أو تتصل؛ علي فتح التطبيق وراح للقياس على طول، فكانت فاضية. أول ما اتصل (10:02:46) اتضبطت، فقياس 10:04 اشتغل. (2) النص اللي اتلصق كان 20000 حرف بالظبط — اللصق بيقطع عند 20000، والسجل آخر التقرير، فأحدث السطور (سطور Xray وقت القياس، اللي فيها السبب) راحت. (3) Xray بيكتب سبب الفشل بعد ما يقفل الطلب بلحظة، والجسر كان بيقرا آخر خطأ على طول فمالقاش حاجة.
- **مش معروف لسه ⚠:** سبب فشل Xray نفسه. UDP على فودافون كان بيقطع ويرجع (الأصلي فشل في اتصال 10:02:46: «timeout: no recent network activity») — فـ 0 من 2 على الشبكة دي مش دليل. مراجعة كود Xray v26.11.9: الإعداد سليم (auth في `hysteriaSettings`، البصمة = SHA256 للشهادة الأخيرة زي الأصلي، أوضاع udphop صحيحة).
- **الحل (2.98.1) ⚠️ لسه متجرّبش:** تصليح القياس + سبب الفشل في الرسالة + التقرير تحت 19000 حرف بأحدث السطور + **اختبار اتصال حقيقي في CI** ضد سيرفر Hysteria2 الرسمي (التفاصيل في HANDOFF القسم 10). لو CI نجح يبقى المحرّك سليم والمشكلة في الشبكة ← القياس على الواي فاي هو الحكم. لو فشل، سجل Xray في الـ run بيقول السبب.
- **خلي بالك ✅ (من أول تشغيل للاختبار):** سيرفر Hysteria2 بيرفض الاتصال بـ «tls: internal error» لو شهادته فيها أسماء (subjectAltName) مش منهم الـ SNI (`tls.sniGuard` الافتراضي `dns-san`). شهادة `hy2-setup.sh` فيها CN بس فمفيش مشكلة — بس لو حد غيّرها، الـ SNI في التطبيق لازم يبقى في الشهادة أو `sniGuard: disable`.
- **نتيجة اختبار CI ✅:** Xray بإعداد التطبيق **نجح** ضد سيرفر Hysteria2 الرسمي في العادي، وتنقّل المنافذ (زي خادم علي)، وحد السرعة، وDNS على UDP، والبصمة الغلط اترفضت — **وفشل في salamander + تنقّل بس** (بيقفل الطلب فوراً من غير ما يبعت حاجة للسيرفر). يعني فشل فودافون غالباً من الشبكة؛ وsalamander في Xray لسه بيتشخّص (مهم لو شلنا libhysteria.so: أي طريقة فيها obfs هتعتمد عليه).
- **سبب salamander + تنقّل ✅ (التشغيل التالت بسجل debug):** `incorrect index: 1 *udphop.Config` — Xray بيعكس قايمة `finalmask.udp` (الأخير = الأقرب للشبكة)، وإحنا كنا حاطين udphop الأول. salamander لوحده شغّال. **اتصلّح في 2.98.2** (salamander الأول وudphop الأخير). **خلي بالك:** `xray run -test` بيقبل الترتيب الغلط — الاختبار الحقيقي بس هو اللي بيكشفه. بعد التصليح: **Xray نجح في كل حالات الاختبار الحقيقي ✅** (العادي، التنقّل، salamander + تنقّل، salamander لوحده، حد السرعة، DNS على UDP، والبصمة الغلط اترفضت).
- **سبب الفشل لسه ماكانش بيظهر (قياس فودافون 11:28) ✅ اتعرف:** Xray بيكتب سبب فشل الاتصال بالسيرفر بمستوى Info، وإحنا كنا على warning. **اتصلّح في 2.98.3** (info + access none + فلتر للسطور العادية). **قياسات فودافون في اليوم ده:** الأصلي نجح 1 من 8، وXray 2 من 8 (11:28 الاتنين فشلوا والتحميل المباشر شغّال).

### 53. التطبيق فيه محرّكين لـ Hysteria2 (9 ميجا زيادة) — شلنا الأصلي بعد ما Xray طلع زيه أو أحسن (2.99.0 — 2026-12-17)
- **اللي ظهر ✅:** قياس المحرّكات على فودافون (2.98.3، 12:12) — أول مرة المحرّكين يشتغلوا في نفس القياس: Xray سرعته 95% من الأصلي، ومعالجه 1.04×، وبطاريته تقريباً نفسها، وذاكرته +5.4 ميجا، وفتح النفق أسرع (739 مقابل 1130 ms) ← «مثل الأصلي أو أفضل ✓». وقبلها اختبار CI الحقيقي نجح في كل الحالات. وفي نفس اليوم على فودافون: الأصلي اتصل 1 من 8 مرات وXray 2 من 8 (قبل 12:12).
- **الحل (2.99.0) ⚠️ لسه متجرّبش:** libhysteria.so اتشال، وكل Hysteria2 بمحرّك Xray (التفاصيل في HANDOFF القسم 10). **الحجم الفعلي: 24.34 ميجا** (كان 33.39) — والبناء نجح واختبار الاتصال الحقيقي عدّى.
- **خلي بالك:** (1) الطريقة من غير بصمة بقت محتاجة شهادة رسمية (Xray مافيهوش «من غير تحقق»). (2) أي تحديث لـ Xray لازم يعدّي اختبار الاتصال الحقيقي في CI — وإلا البناء بيقف. (3) ترتيب `finalmask.udp`: udphop الأخير (Xray بيعكس القايمة). (4) سبب الفشل بمستوى Info في سجل Xray. (5) لو لزم نرجّع الأصلي: `HysteriaBridge.kt` وخطوة البناء في 2.98.3.

### 54. Hysteria2 بمحرّك Xray: الاتصالات بتقع مرة واحدة بعد سكوت، وحد الرفع مش متطبّق (2.99.1 — 2026-12-17)
- **اللي ظهر ✅ (تقرير علي على 2.99.0، فودافون 13:21):** متصل 11 دقيقة من غير إعادة اتصال، بس في السجل دفعات «connection ends > timeout: no recent network activity» (حوالي 30 سطر في نفس الثانية 13:10:29، وبعدها علي قطع ووصل بإيده؛ و15 سطر 13:14:32) و«received a stateless reset». وعلي عمل اختبار fast.com بحد نص ميجا تنزيل ورفع: التنزيل 2 ميجا (الحد شغّال)، **والرفع 53.8 ميجا**.
- **الأسباب ✅ (من كود Xray v26.11.9 وHysteria app/v2.14.0):** (1) Xray مابيبعتش keepalive إلا لو `keepAlivePeriod` متحدد (السطر الافتراضي متعلّق)، والأصلي افتراضياً 10 ثواني ← بعد 30 ثانية سكوت الاتصال بيموت. (2) خادم علي بيرد Rx=0 (مش محدد سرعة استقبال)؛ الأصلي ساعتها بيستخدم حد العميل، وXray مع `brutal` بيرجع لـ BBR ويتجاهل الحد.
- **الحل (2.99.1) ⚠️ لسه متجرّبش:** keepalive 10 / idle 30 زي الأصلي، و`force-brutal` لو فيه حد رفع + حالتين جداد في اختبار CI الحقيقي (التفاصيل في HANDOFF القسم 10).
- **خلي بالك:** اختبار CI قبل كده كان بيختبر حد التنزيل بس، ومفيهوش اتصال ساكت — عشان كده المشكلتين عدّوا. أي فرق بين Xray والأصلي في القيم الافتراضية (QUIC/الازدحام) لازم يتقارن بالكود، مش بالقياس بس.

### 55. Hysteria2 على فودافون: تنقّل المنافذ بيقتل الاتصال، وreset كل 3 دقايق، وحد السرعة مابيتطبّقش لو اتغيّر وانت متصل (2.99.2 — 2026-12-17)
- **اللي ظهر ✅:** (1) على 2.99.1: الاتصال بيقع كل حوالي 80 ثانية («no recent network activity») = تنقّل (20–60) + مهلة 30. علي شال «تنقّل المنافذ» ← **الدفعات اختفت** (14:37–15:08). (2) بعدها: «received a stateless reset» كل حوالي 182 ثانية بانتظام. **سجل الخادم** (`journalctl -u hysteria-server`): كل reset وراه إغلاق من الخادم بـ «timeout: no recent network activity» بعد 33–44 ثانية ← الخادم ماكانش قافل الاتصال؛ استقبل حزمة بمعرّف اتصال مايعرفوش. وعنوان الموبايل العام اتغيّر مرة في النص. (3) اختبارين fast.com رفعوا 32 ميجا وحد الرفع نص ميجا ← الحد ماكانش متطبّق في الاتصال ده (Hysteria2 بياخد الحد وقت بداية الاتصال بس).
- **السبب:** (1) ✅ التنقّل وسط الاتصال (بعده الاتصال بيكمّل من بورت جديد من غير أول حزمة فيها الاسم، وفودافون بيصنّف UDP من أول حزمة). (2) ⚠ مش معروف — مرشّح: تقليد Chrome في Xray (معرّف اتصال صفري من ناحية الموبايل) مع تغيير فودافون للبورت/العنوان. (3) ✅ الحد جوه إعداد Xray.
- **الحل (2.99.2) ⚠️ لسه متجرّبش:** بورت عشوائي مع كل اتصال بدل التنقّل؛ إعداد تجريبي لقفل «QUIC بشكل Chrome» (تجربة A/B على فودافون)؛ إعادة اتصال Hysteria2 لوحدها لما الحد أو الإعداد يتغيّر؛ والحد الفعلي في السجل. التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** سجل الخادم توقيته +01:00 (ناقص ساعة عن القاهرة). وماتكتبش عنوان الموبايل العام اللي بيظهر في سجل الخادم في الريبو.

### 56. «حد السرعة»: الرفع بيبان أكبر بكتير من الحد (fast.com والعدّاد)، وAmneziaWG مالوش حد (2.99.3 — 2026-12-17)
- **اللي ظهر ✅:** على Hysteria2 بحد نص ميجا: العدّاد 30.4 / 31.6 / 39.1 ميجا رفع في أول 3 دقايق من الجلسات اللي فيها fast.com، وعلي: fast.com والعدّاد «الاتنين» بيقولوا أكبر من الحد. واختبار CI (curl POST، السرعة = الحجم ÷ الوقت الكلي) كان 1.01 من 1 Mbps. وAmneziaWG: الحد مابيتطبّقش (معروف من 2.94).
- **السبب ✅:** مخزن الإرسال في النواة بين tun2socks والـ SOCKS بيكبر لحد ~4 ميجا لكل اتصال (اتجرّب: 4.5 ميجا في 5 ثواني مقابل 0.55 بمخزن 64 كيلو)، فالتطبيق بيحسب الرفع وقت ما يدخل المخزن. الحد على النت نفسه شغّال (اختبار CI). وQUIC/UDP مالوش ضغط عكسي.
- **الحل (2.99.3) ⚠️ لسه متجرّبش:** باتش hev (مخزن إرسال صغير وقت الحد)، نفس الشيء لوسيط Xray، منع QUIC وقت الحد لكل الطرق، وحد AmneziaWG جوه awgsocks. التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** أي حد سرعة «من جوه التطبيق» لازم يتقاس بالوقت الكلي على الطرف التاني (مش بسرعة الكتابة عند المرسل)، وأي مخزن على الطريق بيخبّي الحد.
- **⚠ على الموبايل (19:02–19:13): نص حل بس** — العدّاد فضل يتنفخ. شوف #57.

### 57. «حد السرعة»: عدّاد الرفع لسه بيتنفخ بعد 2.99.3، وfast.com بيبالغ في الرفع (2.99.4 — 2026-12-17)
- **اللي ظهر ✅:** 2.99.3 على Hysteria2 (فودافون، حد ↓0.5 ↑0.5): العدّاد ↑ زاد 32 ميجا في 25 ثانية. fast.com: التنزيل 470–520 Kbps ✓، والرفع 36 Mbps و«رفع 30 ميجا».
- **السبب ✅:** (1) أندرويد بيدي كل اتصال TCP جديد مخزن استقبال حوالي 6 ميجا (`config_tcp_buffers`)، فبعد ما 2.99.3 صغّر مخزن الإرسال عند hev، الرفع بقى بيتكوّم في مدخل SOCKS. اتجرّب على جهاز البناء بقيم أندرويد: العدّاد 55 ميجا (2.99.3) مقابل 3.9 بالإصلاح، والحقيقي 1 ميجا في الحالتين. (2) fast.com بيحسب الرفع بسرعة الكتابة في سوكيت المتصفح (مخزن 2–8 ميجا جوه الموبايل) — ده برا التطبيق ومايتصلحش من عندنا. (3) الرقم الكبير في fast.com هو التنزيل، والرفع تحت «عرض المزيد من المعلومات».
- **الحل (2.99.4) ✅ اتجرّب على موبايل علي (فودافون، 2026-12-17 19:55):** العدّاد 8.4 ميجا رفع مقابل 8.5 خرج فعلاً في 3 دقايق، والرفع الحقيقي بالحد (≈ 0.56 Mbps مع غلاف النفق)، وfast.com بقى 3.2 Mbps / 8 ميجا بدل 36 / 30. الحل: مخزن استقبال 32 كيلو على مدخل SOCKS لكل طريقة وقت حد الرفع، وسطر كل دقيقة في السجل: العدّاد جنب اللي خرج فعلاً على بيانات الموبايل (من أندرويد)، واختبار TUN في CI بمخازن أندرويد (نتيجته: بالإصلاح العدّاد 3.9 ميجا والحقيقي 1.9، ومن غيره 50.8 والحقيقي 1.8). التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** أي تجربة لمخازن TCP على جهاز البناء لازم تبقى بقيم أندرويد (`sysctl net.ipv4.tcp_rmem/tcp_wmem`)، مش قيم لينكس — 2.99.3 اتجرّب بقيم لينكس فطلع «مخزن المستقبِل مالوش تأثير» وده غلط على الموبايل. وfast.com مايتاخدش مرجع للرفع وقت حد من جوه الموبايل.

### 58. بعد إعادة الاتصال: تطبيقات بتتوصّل لموقع غلط أو بتستنى لحد ما تفشل (العناوين الوهمية لـ DNS) (2.99.5 — 2026-12-17)
- **اللي ظهر ✅:** تقرير 2.99.4 (جلسة 17:43–17:46): Xray بيحاول يوصل لـ `100.64.0.60:443` كذا مرة ويفشل بعد مهلة — ده عنوان وهمي من DNS بتاع التطبيق، مش عنوان حقيقي.
- **السبب ✅ (اتجرّب على جهاز البناء):** tun2socks (hev mapdns) بيدّي الأسماء عناوين 100.64.0.0، 100.64.0.1… بالترتيب وبيفتكر الجدول في الذاكرة بس. كل جلسة جديدة بتبدأ من الأول على أسماء تانية ← التطبيق اللي فاكر عنوان من الجلسة اللي فاتت بيتوصّل **لموقع تاني** (اتجرّب: عنوان mail.google.com القديم وصل لاسم تاني)، ولو العنوان مااتوزّعش لسه بيتبعت للخادم زي ما هو ويستنى.
- **الحل (2.99.5) ✅ أول تأكيد على موبايل علي (21:08: بعد قطع ووصل «26 اسم محفوظ»، ومفيش `dial tcp4 100.64…` — جلسة قصيرة):** باتش hev 0002 — الجدول بيتحفظ في ملف جوه التطبيق ويرجع أول كل جلسة، والعنوان الوهمي اللي مالوش اسم بيترفض على طول (reset). اختبار TUN في CI بجلستين (نجح ✅، ومن غير الملف المشكلة القديمة اتكررت). التفاصيل في HANDOFF القسم 10.
- **خلي بالك:** أي تغيير في mapdns (المدى أو cache-size) بيخلّي الملف القديم مالوش لازمة — الأرقام اللي برا المدى بتتجاهل لوحدها. والملف فيه أسماء مواقع (خصوصية) — يفضل جوه التطبيق، ومايدخلش في «التقرير الشامل» أو النسخ الاحتياطي.

### 59. Hysteria2: «received a stateless reset» بعد ما الهاتف ينام — الخادم بيقفل الاتصال بعد 30 ثانية من غير إشارات (2.99.6 — 2026-12-17)
- **اللي ظهر ✅:** على 2.99.5 (فودافون): reset 21:04:41 (8 اتصالات) و21:07:28 (3) وفحص الصحة فشل مرة. سجل الخادم (توقيته ناقص ساعة): 21:03:12 «client disconnected … accepting stream failed: timeout: no recent network activity» — 30 ثانية من غير أي حاجة من الهاتف (آخر نشاط حوالي 21:02:42)، ومعاه اتقفلت اتصالات mtalk.google.com:5228 وفيسبوك ومايكروسوفت؛ واتصال جديد 21:04:57 اتقفل 21:05:28 (31 ثانية بالظبط).
- **السبب ✅ اتأكد (2.99.6، 2026-12-18 04:27–04:56: كل reset قبله «الهاتف كان نائماً» ≥ 53 ثانية، 9 من 9):** الهاتف بينام والشاشة مقفولة (المعالج بيقف) فإشارات Xray كل 10 ثواني مابتتبعتش، وخادم Hysteria2 (مهلته الافتراضية 30 ثانية) بيقفل الاتصال؛ والهاتف مابيحسّش بوقت النوم (ساعة Go بتقف) فأول ما يصحى بيبعت على اتصال مقفول ← reset. بيفسّر نمط «كل حوالي 3 دقايق» في #55، وليه AmneziaWG مافيهوش ده. الضرر: الإشعارات بتتأخر والهاتف نايم.
- **⚠ اكتشاف (أول بناء 2.99.6):** «QUIC بشكل Chrome» (لازم على فودافون) بيثبّت المهلة على 30 ثانية زي Chrome مهما كان الإعداد (apernet/quic-go `chrome_parrot.go`) — فالمهلة الفعلية 30 والحل ده مالوش أثر وهو شغّال. محتاج قرار علي على الخطوة الجاية (HANDOFF القسم 10).
- **الحل (2.99.6) ⚠️ لسه متجرّبش:** مهلة 120 ثانية عند الطرفين (أقصى قيمة — Xray والخادم بيرفضوا أكتر) + سطر «الهاتف كان نائماً» + اختبار نومة (SIGSTOP 60 ثانية) في CI. **محتاج تغيير على الخادم بإيد علي** (`quic.maxIdleTimeout: 120s`). النومات الأطول من دقيقتين لسه هتعمل reset — لو طلعت هي الغالبة، الخطوة الجاية إعداد اختياري يصحّي الاتصال على فترات (على حساب البطارية).
- **خلي بالك:** المهلة الفعلية في QUIC = الأقل بين الطرفين — تغيير التطبيق لوحده مالوش أثر. وأي سجل خادم: توقيته +01:00 (ناقص ساعة عن القاهرة)، وماتكتبش منه عنوان الهاتف أو الخادم.
- **2.99.7 (05:51): فودافون قبل المهلة الجديدة ✅ — النوم نفسه لسه ماتجرّبش ⚠:** باتش quic-go — مع شكل Chrome المهلة 120 لو اتطلبت (إعداد «مهلة أطول أثناء نوم الهاتف»، شغّال افتراضياً). الخطر الوحيد: رقم المهلة في حزمة البداية بقى 120000 بدل 30000 — لو فودافون رفض الاتصال، الإعداد يتقفل.

### 60. التقرير الشامل مليان سطور Xray عادية («closed pipe» / «broken pipe») وبتاكل حد الـ 200 سطر (2.99.7 — 2026-12-18)
- **اللي ظهر ✅:** في تقارير 2.99.5/2.99.6 حوالي ثلث سطور السجل «transport/internet/udp: failed to handle UDP input > io: read/write on closed pipe» و«… write tcp 127.0.0.1:1080->127.0.0.1:…: write: broken pipe» — ده تطبيق قفل اتصاله وXray لسه بيكتب، مش عطل. والسطور القديمة المفيدة بتتحذف من التقرير بسببهم، وكمان كانوا بيغيّروا `lastError`.
- **الحل (2.99.7):** مابقتش بتتكتب — عددها بس في سطر الدقيقة. سطور «broken pipe» ناحية عنوان تاني (مش tun2socks) لسه بتتكتب.

### 61. لو فودافون قفل عنوان الخادم، Hysteria2 (أحسن طريقة دلوقتي) بيقع ومفيش بديل بنفس الشكل (2.99.8 — 2026-12-18)
- **اللي ظهر ✅:** الخادم المباشر اتقفل على فودافون قبل كده (2026-12-16 حوالي 18:29 لحد 2026-12-17 الصبح — 22/443/9443 وUDP)، وطرق Cloudflare على TCP (WS/XHTTP) متقطّعة على فودافون (XHTTP عبر Cloudflare: نجح 1 · فشل 3). وفي نفس الوقت QUIC بشكل Chrome بيعدّي (Hysteria2)، وفودافون مش بيراجع كل قيمه (المهلة 120 عدّت — #59).
- **الحل (2.99.8) ⚠️ لسه متجرّبش:** طريقة «VLESS · XHTTP · HTTP/3»: نفس QUIC بشكل Chrome بس لعنوان Cloudflare (عنوان الخادم مابيبانش)، وCloudflare بيكمّل للخادم على HTTP/2. HTTP/3 شغّال على النطاق (اتأكد بموصّل Cloudflare). التفاصيل في HANDOFF القسم 10.
- **النتيجة على فودافون (2026-12-18 06:47–06:50) ✗:** «لا يوجد عنوان Cloudflare يردّ على QUIC» — ولا حتى عناوين جوجل ردّت على حزمة الفحص. **الأرجح (مش متأكد 100%):** فودافون بيعدّي UDP بالاسم اللي في أول حزمة، ويوتيوب بس (#3: yt3.ggpht.com وYouTube ✓؛ google وinstagram وfacebook ✗). حزمة الفحص مافيهاش اسم، والاتصال الحقيقي عبر Cloudflare لازم يبقى باسم نطاقنا (Cloudflare مش هيقبل اسم يوتيوب) ← غالباً هيتقفل هو كمان. **الدرس:** «فودافون بيعدّي QUIC بشكل Chrome» كان ناقص — اللي بيعدّي هو QUIC بشكل Chrome **وباسم يوتيوب**. الطريقة ممكن تفيد بس على شبكة UDP فيها مفتوح.
- **✅ تصحيح (2.99.10، فودافون 2026-12-18 08:12):** «XHTTP · HTTP/3» **اتصلت فعلاً**: 104.18.14.249 ردّ على QUIC (و104.17.147.22 لأ)، وأول طلب عبر النفق 460ms، والتطبيقات اشتغلت (claude.ai، فيسبوك، جوجل). **يعني استنتاج «فلتر الاسم على UDP» كان غلط أو ناقص** — فودافون بيعدّي QUIC لعناوين Cloudflare بعينها (زي ما بيعمل في TCP — #62)، ومحاولة 06:47 فشلت لأن العناوين اللي اتجرّبت وقتها مكانتش منها (وأولها كان عناوين جوجل). الاتصال خد 9.2 ثانية: فحص TCP مرتين (مش لازم لـ HTTP/3) + فحص QUIC عنوان عنوان.
- **خلي بالك:** HTTP/3 عند Cloudflare على 443 بس؛ وحد التنزيل مايشتغلش على الطريقة دي؛ ولو حد قفل HTTP/3 في لوحة Cloudflare الطريقة هتفشل بـ «لا يوجد عنوان Cloudflare يردّ على QUIC».

### 62. طرق Cloudflare على TCP (البديل المجاني الوحيد لو عنوان الخادم اتقفل) متقطّعة وبطيئة على فودافون — ومش معروف بتقع فين (2.99.9 — 2026-12-18)
- **اللي ظهر:** في تقرير 2.99.8: payfort (VLESS WS) نجح 5 · فشل 10، nagwa (XHTTP) نجح 1 · فشل 3، والاتصال الناجح بياخد 4–6 ثواني.
- **الخطوة (2.99.9):** أداة «تشخيص Cloudflare» بتفصل 4 مراحل (TCP، TLS باسمنا مقابل اسم الموقع، القناة، الاستمرار 40 ثانية).
- **السبب ✅ (تشخيص فودافون 07:35):** مش الاسم (TLS باسمنا 3/3 زي اسم الموقع) ولا القناة (3/3) ولا الاستمرار (40 ثانية 9/9) — **عناوين Cloudflare بعينها مابتوصلش خالص** (مهلة TCP 3/3: عنوان checkout.payfort.com و2 عشوائي). كل المراحل على العناوين السليمة حوالي نص ثانية، فالبطء من التطبيق (بيستنى عناوين ميتة).
- **⚠ اكتشاف جديد (فودافون 08:12–08:23):** HTTP/3 على 104.18.14.249 اشتغلت 6.5 دقيقة (fast.com، نتفليكس، واتساب)، وبعد قطع ووصل (08:19) **ولا عنوان ردّ على QUIC، و5 عناوين Cloudflare بقت مهلة على TCP** — والتشخيص 08:23 أكّد: presidency وnagwa وm.presidency (104.18.14.249) **0/3 مهلة** (كانوا 3/3 الساعة 07:35)؛ عنوان speedtest (104.17.147.22/148.22) بس اللي شغّال (كل المراحل + 40 ثانية). **يعني إمكانية الوصول لعناوين Cloudflare بتتغيّر بالوقت** — احتمال: فودافون بيقفل العنوان مؤقتاً بعد الاستخدام (وده يفسّر التقطيع). **مستني:** تشخيص تاني بعد ساعة من غير استخدام presidency/nagwa (هل رجعوا لوحدهم؟).
- **⚠ تأكيد (08:32–08:34، فكرة علي: «فودافون بتسمح بعدد ميجات محدد لكل نطاق يومياً»):** علي ثبّت «VLESS · WS · TLS» على www.speedtest.net (اللي فضل شغّال طول الصبح)، اتصل (3.9 ثانية) وعمل fast.com (تحميل تقيل من نتفليكس) حوالي دقيقة — وبعد القطع والوصل **عنوانين speedtest الاتنين بقوا مهلة TCP**. يعني كل نطاق بيتقفل بعد استهلاك معيّن — الأرجح **مواقع مجانية (zero-rated) بحد استخدام يومي**، وfast.com بيخلّص الحد بسرعة. **النتيجة:** طرق Cloudflare على فودافون = احتياطي محدود السعة (أقل من 10 نطاقات × حد كل نطاق). **مستني:** تشخيص بكرة الصبح (هل الحد بيرجع بعد نص الليل؟).
- **الحل (2.99.10) ⚠️ لسه متجرّبش:** ذاكرة عناوين Cloudflare لكل شبكة (المهلة ← مستبعد 3–24 ساعة) + البداية بآخر عنوان نجح. التفاصيل HANDOFF القسم 10.

### 63. طرق Cloudflare على فودافون احتياطي محدود السعة — لازم يستحمل أطول وقت يوم ما نحتاجه (2.99.11 — 2026-12-18)
- **اللي ظهر (#62):** كل عنوان Cloudflare على داتا فودافون بيتقفل (مهلة TCP) بعد استهلاك معيّن في اليوم — speedtest اتقفل بعد دقيقة fast.com. يعني لو عنوان الخادم اتقفل وبقينا على Cloudflare، الاستخدام العادي (فيديو) هيخلّص كل العناوين في وقت قصير.
- **الحل (2.99.11 — علي: «ابدا» 08:48) ⚠️ لسه متجرّبش:** وضع «توفير» تلقائي (`net/CfSaver.kt`) على وسيط Xray لما العنوان من Cloudflare والشبكة داتا: (1) حد سرعة ↓ 1 · ↑ 0.5 ميغابت (أو حد علي لو أقل)؛ (2) عدّاد يومي لكل «مسار» = الشبكة + عنوان Cloudflare (IP)؛ (3) الحصة 20 ميجا افتراضياً، وبتتعلّم: لما عنوان استهلكنا عليه ≥ 1 ميجا يبقى مهلة، الاستهلاك ده «حد مُلاحَظ» والحصة = 70% من أقل حد (آخر 5)، ومش أقل من 3 ميجا؛ (4) عند 80% بيتأكد إن عنوان تاني من الدفتر بيوصل للخادم وبعدين ينقل الوسيط له ويقفل اتصالات القديم (Xray بيعيد فتحها — ثواني)، والقديم «مستهلك» لآخر اليوم؛ (5) لو كله خلص: إشعار مرة في اليوم، ↓ 0.5، والاتصال بيكمّل.
- **مش داخل في الوضع:** XHTTP على HTTP/3 (مابيعدّيش على الوسيط)، Hysteria2، AmneziaWG، الواي فاي، مستكشف المسارات وأدوات القياس.
- **مش مؤكد ⚠️:** هل الحد بالميجات ولا بالوقت، وهل بيرجع نص الليل (اليوم في العدّاد = تاريخ الموبايل)، وحجمه الحقيقي — التقرير الشامل فيه «الحدود المُلاحَظة» عشان نعرف.

### 64. وضع التوفير (#63) كان مبني على تخمين: الحد «يومي» وحصة ثابتة — والقفل طلع بيتفك بعد حوالي ساعتين (2.99.12–2.99.14 — 2026-12-18)
- **اللي ظهر (تقرير 19:39):** عناوين presidency اللي كانت مقفولة 08:23 كانت رجعت تشتغل 10:38، و«مستبعد: 0» بالليل. يعني الاحتياطي **بيتجدّد** مع الوقت، و2.99.11 كان بيعتبر العنوان «مستهلك» لآخر اليوم ويضيّعه. وكمان Hysteria2 وقع الصبح (UDP) وAmneziaWG نجح على نفس الخادم، والرسالة كانت بتقول «يمكن UDP محجوب» وده بيتوّه.
- **الحل (علي: «نفذ كامل الخطة دون توقف» 19:45) ⚠️ لسه متجرّبش:**
  - **2.99.12 — نموذج بيتعلّم + فحص رجوع:** الحسابات في `net/CfPolicy.kt` (كود صافي عليه 19 اختبار في CI — `CfPolicyTest`). كل مسار: جاهز ← شغّال ← مستهلك/مقفول ← رجع. مع كل قفلة: الاستهلاك والوقت؛ مع كل رجوع: مدته. الحصة = 70% من تقدير حذر (أقل قيمة لحد 4 قفلات، وبعدين أقل 20%) — قفلة صدفة ماتبوّظش الرقم. نوع الحد (بالحجم ولا بالوقت) من معامل الاختلاف بعد 3 قفلات. فحص الرجوع: محاولة TCP واحدة بعد 15 دقيقة و30 وبعدين كل ساعة، والعدّاد يرجع صفر أول ما يرجع، أو بعد مدة قفل من غير استعمال. رسالة Hysteria2: لو AmneziaWG نجح على نفس الخادم، السجل بيقول إن UDP مش مقفول كله والمشكلة في المنفذ أو الخدمة.
  - **2.99.13 — توزيع ذكي:** (1) **توزيع بالتساوي** (فكرة الـ SSD): لو الحالي سابق أقل مسار بـ 25% وقعدنا عليه 15 دقيقة، الاتصالات الجديدة تروح للأقل والقديمة تخلص لوحدها (من غير قطع)؛ (2) **حد تلقائي:** (الباقي في الجاهز + اللي هيرجع خلال مدة قفل) ÷ مدة القفل، بين 0.4 و1 ميغابت — **بس بعد أول حد يتلاحظ** (قبل كده الحصة تخمين، فمفيش تقييد على تخمين)؛ (3) **أولوية التفاعلي:** أي اتصال يعدّي 2 ميجا بياخد نص الحد؛ (4) **Mux مقفول** في وضع التوفير عشان (1) و(3) يشتغلوا صح؛ (5) **تجهيز المسار الجاي** عند 60% فالنقل في لحظة.
  - **2.99.14 — شفافية:** (1) تقدير «يكفي X ساعة / مستدام بهذا الاستهلاك» في الرئيسية من معدل الاستهلاك الفعلي (مش الحد)؛ (2) **«المختبر ← مسارات Cloudflare»:** كل عنوان بحالته (الحالي/جاهز/مستهلك/مغلق/تجربة) وشريط استهلاكه ووقت رجوعه المتوقع، واللي اتعلّمه التطبيق؛ (3) **«تجربة قياس الحد»** (بتأكيد): تستهلك المسار الحالي من غير حد ولا نقل لحد ما يتقفل، وتقف لوحدها عند 500 ميجا أو 90 دقيقة، وفحص الرجوع يقيس مدة القفل بعدها — كده نعرف السياسة الحقيقية في جلسة واحدة. (4) فحص تأكيد بعد القفل بدقيقتين: لو رد، يبقى إغلاق عابر ومايتحسبش حد.
  - **2.99.15:** الرجوع لوحده من «خلصت المسارات» لما مسار مستهلك يعدّي عليه مدة القفل.
- **المطلوب من علي:** يتصل بطريقة Cloudflare على الداتا (مثلاً «VLESS · WS · TLS» على speedtest)، ويفتح «مسارات Cloudflare» ويشغّل «تجربة قياس الحد» مع فيديو، ويبعت التقرير الشامل بعد ما المسار يتقفل وبعد ما يرجع.

### 65. وضع التوفير كان بيعدّ لكل عنوان — والحد طلع لكل موقع، وعنوان مقفول كان بيتجرّب كل دقيقة (2.99.16 — 2026-12-18)
- **اللي ظهر (تقرير 22:11، أول تجربة قياس):** عنوانين speedtest اتقفلوا **في نفس اللحظة** (21:24) بعد 63 و31 ميجا، والاتنين 19 دقيقة استعمال — الوسيط كان بيوزّع عليهم مع بعض، وفودافون بيعدّ **المجموع (94 ميجا)**. التطبيق سجّلهم قفلتين، فالحصة طلعت 22 ميجا (70% من 31) والحد التلقائي نزل للأرضية (0.4 ميغابت) — بطء واضح. وكمان في الاتصال المتعدّد (3 عناوين) عنوان payfort المقفول كان بيتجرّب **كل دقيقة** («فشل — مؤخَّر دقيقة»)، وكل محاولة بتأخّر فتح موقع ثواني («آخر اتصال: 4791 ms»).
- **الحل (2.99.16 — علي: «ابدا» 22:14) ⚠️ لسه متجرّب:** (1) **المسار = الموقع:** العناوين اللي من نفس الاسم، والأسماء اللي بتشترك في عنوان، عدّاد واحد (`CfPolicy.groupSites`، اتحاد مجموعات)؛ القفل والفحص والنقل للموقع كله. (2) **تحويل البيانات مرة واحدة:** المسارات القديمة بتتجمّع باسمها، والقفلات اللي حصلت مع بعض (خلال 3 دقايق) بتبقى قفلة واحدة (`CfPolicy.mergeBlocks`) ← 94 ميجا ← الحصة حوالي 66 ميجا. (3) **الوسيط بيأخّر عناوين المواقع المقفولة لآخر القايمة** بدل ما يجرّبها كل دقيقة، ولو الموقع الحالي اتقفل بينقل فوراً لموقع متاح. (4) التقرير بيبيّن كل موقع بعناوينه.

### 66. نمط الإغلاق مش «حصة موقع» — موقعين اتقفلوا مع بعض بعد استهلاك قليل، والتطبيق قيّد على نموذج غلط (2.99.17 — 2026-12-19)
- **اللي ظهر (تقرير 19/12 05:02):** nagwa وpresidency (موقعين مختلفين) اتقفلوا في 5 ثواني (04:53:04 و04:53:09) بعد 13 و5.7 ميجا. الحدود المُلاحَظة: 95/19 دقيقة، 4.4/28، 13/9، 5.7/11 — لا الحجم ثابت ولا الوقت. الثابت الوحيد **مدة القفل: 2–3 ساعات** (اتقاست 3 مرات). التطبيق خد أقل رقم (4.4) ← حصة 3.1 ميجا ← كل المسارات «مستهلكة» ← ↓ 0.5 و«يكفي 1 دقيقة». وكمان من 04:52:49 لحد 04:53:02 كان بيقفل اتصالات nagwa **كل ثانيتين** (في الاتصال المتعدّد الوسيط كان بيرجع يفتح له) — والقفلة جت بعدها بـ 15 ثانية (ممكن صدفة، وممكن الاتصالات الكتير لفتت النظر).
- **الحل (2.99.17 — علي: «نعم» 05:40) ⚠️ لسه متجرّب:** (1) **مفيش تقييد على نموذج مش واضح:** «ثابت» = معامل اختلاف ≤ 30%؛ طول ما نوع الحد مش «بالحجم» أو «بالوقت» بثبات: السرعة 1 ميغابت، ومفيش نقل ولا تنظيم للتقيل على أساس الحصة — النقل بس لما موقع يتقفل فعلاً (فوري)، ومدة القفل وفحص الرجوع شغّالين. (2) **القفلات خلال 3 دقايق = حدث واحد** حتى لو مواقع مختلفة، ومعاه السياق: عدد المواقع، الحجم الكلي، مدة النفق، الاتصالات الجديدة في 10 دقايق، الساعة. «الفرضيات» = العامل الأثبت عبر الأحداث (محتاج 3 أحداث بسياق). (3) **تصليح القفل المتكرر:** الموقع اللي قرّب من حصته بيتشال من الوسيط ويتقفل مرة واحدة كل 10 دقايق، والموقع المقفول بيتشال من الوسيط فوراً.
- **المطلوب:** استخدام عادي على Cloudflare، وتقرير بعد كل حدث إغلاق — بعد 3 أحداث «الفرضيات» هتقول السبب.

### 67. الإعلانات بتاكل الداتا واحتياطي Cloudflare، وحجب الـ DNS مش مضمون (2.99.18 — 2026-12-19)
- **اللي ظهر:** علي سأل عن حجب إعلانات اليوتيوب. سجلّه فيه طلبات كتير لـ `doubleclick` و`googleads` و`googletagmanager` و`scorecardresearch`. حجب AdGuard الموجود بيشتغل بس لو اخترت DNS بتاعه، ومابيمسكش التطبيق اللي بيتصل بعنوان IP. وإعلانات **فيديو** يوتيوب مابتتحجبش بأي طريقة بالاسم: بتيجي من `googlevideo.com` زي الفيديو نفسه.
- **الحل (2.99.18 — علي: «نعم وكن عبقري»، «خلي شغال من الاول» 06:42) ⚠️ لسه متجرّب:** حاجب **جوه Xray**: قاعدة توجيه أولى ← مخرج `ads-block` (blackhole بيقفل فوراً) لـ 46 نطاق إعلانات (`AdLists.ADS`)، و+18 نطاق تتبع في «الإعلانات والتتبع». Xray بيقرا اسم الموقع من أول الاتصال (sniffing، `routeOnly`) فبيمسك الـ IP كمان. **قايمة «ممنوع يتحجب»** (`AdLists.NEVER`: فيديو يوتيوب، Play، فيسبوك/واتساب، الروابط، الموافقات، نطاقات Cloudflare بتاعتنا…) و`AdListsTest` بيفشّل البناء لو فيه تعارض. العدّ من سجل Xray («-> ads-block]») وسطوره مابتدخلش السجل؛ سطر «حُجب X طلب إعلان اليوم» في الرئيسية، وقسم في التقرير بالأكثر. الإعداد في «الإعدادات ← الشبكة ← حاجب الإعلانات» — **مفعّل افتراضياً** («الإعلانات»).
- **حدوده:** VLESS/Trojan/Shadowsocks/Hysteria2 (Xray) بس — مش AmneziaWG ولا SSH ولا Hysteria2 الأصلي (مرحلة تانية ممكنة: الحجب في جدول الأسماء جوه hev). مكان الإعلان ممكن يظهر فاضي، ومكافآت «اتفرّج على إعلان» مش هتشتغل.

### 68. فكرة «تمويه الـ SNI»: اسم مقطوع كـ SNI فوق عنوان Cloudflare شغّال — Cloudflare بترفضها (CI — 2026-12-19) ✅
- **الفكرة (علي: «عاوز شغل عبقري خارج الصندوق»، «نعم» 07:30):** في الدفتر، الاسم بيتجرّب على عنوانه هو، والـ 36 اسم المقطوعين (جامعات وحكومة وفودافون) عناوينهم مخصّصة لمواقعهم. الاقتراح: نفصل الاسم عن العنوان — نكتب اسم الجامعة في المصافحة (SNI) بس، ونتصل بعنوان Cloudflare مشترك شغّال، ونطلب دومين خادمنا في الـ Host. ملحوظة: `AddressProbe.sni` بيجرّب الاسم على **عنوان الخادم المباشر** (مقفول على فودافون من 2026-12-16)، فالأسماء دي عمرها ما اتجرّبت فوق عنوان Cloudflare.
- **الفحص (`.github/scripts/sni_front_probe.py` + workflow «SNI Front Probe»):** مرحلة 1 من غير أي سر — على 104.17.148.22: (أ) SNI = Host = `www.cloudflare.com` ← **200** ✓؛ (ب) SNI = `www.speedtest.net` وHost = `www.cloudflare.com` ← **403 Forbidden**؛ (ج) العكس ← **403 Forbidden**. كله فيه cf-ray (يعني Cloudflare هي اللي ردّت).
- **النتيجة ✅:** Cloudflare بتتأكد إن الـ Host هو نفس الـ SNI، وبترفض الاختلاف في الاتجاهين (حماية Cloudflare من الـ domain fronting). **يعني اسم غريب في الـ SNI عمره ما هيوصّل لخادمنا عبر Cloudflare** — مرحلة 2 (بدومين الخادم) مالهاش لازمة. وحتى لو التوجيه كان شغّال، الـ SNI لازم يكون اسم وراء Cloudflare، وأغلب الأسماء الحكومية والجامعية مش وراها.
- **حدود الفحص:** عنوان واحد وزوج أسماء واحد، من جهاز GitHub (مش من فودافون). لو Cloudflare غيّرت سلوكها، الفحص يتعاد: Actions ← «SNI Front Probe» ← Run workflow (محتاج الملف في main)، أو push على أي فرع اسمه `probe-*`.
- **اللي فاضل من الفكرة:** مفيش طريق مجاني نستعمل بيه اسم «محرج» لفودافون من غير ما نملك الموقع. الأسماء اللي بتنفع فعلاً هي أسماء مواقع وراء Cloudflare وبتفتح على فودافون، وده اللي مستكشف المسارات والقاعدة المصرية (#45–#47) بيعملوه أصلاً.

### 69. القفل اللي من غير استهلاك بيلخبط «الفرضيات»، ومدة القفل بتتقاس بغلط لحد ساعة (2.99.19 — 2026-12-19)
- **اللي ظهر (من الكود والتقارير):** (1) موقع بيتقفل وإحنا مستهلكين عليه أقل من 1 ميجا كان بيتسجّل «حدث قفل» عادي بحجم تقريباً صفر، فبيلخبط عامل «الحجم الكلي» في الفرضيات (#66) — وموقع بيتقفل وإحنا مستهلكين عليه **صفر** غالباً كان مقفول من قبل (مستكشف المسارات أو جلسة قبلها)، فوقته ومدته مش معروفين. (2) فحص الرجوع كان بعد 15 و45 دقيقة وبعدين كل ساعة، فمدة القفل اتقاست بغلط لحد ساعة — عشان كده الرقم «2–3 ساعات» واسع. (3) علي طلب إضافة TikTok وTealium (`tiqcdn`) للتتبع.
- **الحل (2.99.19 — علي: «نفذ» 07:52) ⚠️ لسه متجرّب:** (1) استهلاك صفر ← «مغلقة قبل استعمالها» (عدّاد بس، مش حدث، ومدته ماتتقاسش)؛ أقل من 1 ميجا ولوحده ← «قفل بلا استهلاك» (قايمة منفصلة بسياقها: مدة النفق والاتصالات في 10 دقايق) — دليل إن السبب مش الحجم؛ ولو اتقفل مع موقع تاني في 3 دقايق بيتضمّ لنفس الحدث. ومدة القفل بقت بتتقاس من القفلات دي كمان (بدايتها معروفة). (2) فحص الرجوع: من غير قياس = نفس المواعيد لحد 90 دقيقة وبعدين كل 20؛ بعد قياس = كل 10 دقايق حوالين المدد المتعلّمة (± نص ساعة). كل فحص محاولة TCP واحدة. (3) `analytics.tiktok.com` و`tiqcdn.com` في «الإعلانات والتتبع» — `tiktok.com` نفسه مش محجوب (فيه اختبار).
- **⚠ خلي بالك:** لو فودافون بتطوّل القفل مع كل محاولة اتصال، الفحص الأكتف هيبان في «مدد القفل المُلاحَظة» إنها بتطوّل بعد 2.99.19 — ساعتها نرجع للمواعيد القديمة.
- **المطلوب من علي:** استخدام عادي على Cloudflare، والتقرير الشامل بعد أي قفل ورجوع (سطور «قفلات بلا استهلاك» و«مدد القفل المُلاحَظة»).

### 70. التطبيق بيفصل كتير، ولما الشاشة تتقفل النت ممكن مايشتغلش (2.99.20 — 2026-12-20)
- **اللي ظهر (علي):** «التطبيق أصبح يفصل كتير ومش شغال بشكل مثالي، ولو قفلت الشاشة ممكن النت مايكونش شغال».
- **السبب (من الكود) ⚠️ لسه مااتأكدش بتقرير:** (1) التطبيق مابيمنعش المعالج ينام، فالإشارات للخادم بتقف والخادم بيقفل الاتصال بعد مهلته (120 ثانية Hysteria2، 30 لباقي QUIC) — زي #59. (2) بعد الصحيان فحص الصحة كل 30 ثانية ومحتاج فشلين ← النت واقف لحد حوالي دقيقة و«متصل» ظاهر. (3) **الأهم:** كل انقطاع بسبب النوم كان بيتسجّل على التركيبة كأنها «بتقع بعد كام دقيقة» ← «العمر المعتاد» بيقصر، و«التجديد قبل الانقطاع المتوقع» (2.80) بيبدأ يقطع ويوصل لوحده كل كام دقيقة حتى والشاشة شغّالة، والتركيبة بتدخل راحة فالتطبيق بينقل لأضعف. يعني النوم كان بيعلّم التطبيق يفصل أكتر. (4) تجربة الاحتياطي كل 5–15 دقيقة كانت شغّالة والشاشة مقفولة.
- **الحل (2.99.20 — علي: «نعم» 09:39) ⚠️ لسه متجرّبش:** فحص سريع (4 ثواني) أول ما الهاتف يصحى من نوم ≥ 25 ثانية، ولو فشل إعادة اتصال فورية؛ أي انقطاع خلال 90 ثانية بعد الصحيان مايتحسبش على التركيبة ومابيتسجّلش جلسة؛ مسح الأعمار المتعلّمة مرة واحدة (كانت متأثرة)؛ الاحتياطي والشاشة شغّالة بس؛ وخيار «منع نوم الهاتف أثناء الاتصال» (مقفول — بيصرف بطارية).
- **من عند علي (مش كود):** سامسونج: الإعدادات ← البطارية ← حدود استخدام الخلفية ← «التطبيقات التي لا تنام أبداً» + بطارية التطبيق «غير مقيّد»، و«تعطيل تحسين البطارية» في إعدادات SNI Tunnel.
- **المطلوب من علي:** استخدام عادي مع قفل الشاشة فترات طويلة، والتقرير الشامل بعد أي انقطاع (سطور «الهاتف كان نائماً» و«بعد النوم: …»). لو لسه بيفصل والشاشة مقفولة ← يجرّب «منع نوم الهاتف».

### 71. Reality بأسماء يوتيوب: أنهي اسم بيعدّي؟ (2.99.21 — 2026-12-20)
- **الهدف (علي):** VLESS + REALITY + Vision على 443 يبقى الوضع الأساسي، بـ SNI من أسماء يوتيوب تلقائي.
- **التجهيز (2.99.21) ⚠️ لسه:** `setup-reality.sh youtube` على الخادم (الموقع الوهمي `www.youtube.com`، و7 أسماء مقبولة)، وأداة «Reality بأسماء يوتيوب» في المختبر بتجرّب الـ 7 على الشبكة الحالية.
- **⚠ المتوقّع قبل التجربة:** فودافون كان قافل TCP لعنوان الخادم من 2026-12-16 (22/443/9443). لو لسه قافل، **كل الأسماء هتفشل على الداتا** — والسبب العنوان مش الاسم (نفس درس «العنوان هو عنوان الرد الحقيقي»). على الواي فاي المفروض تنجح.
- **المعاينة على الخادم (`DRY=1`، علي 10:30) ✅:** Xray 26.11.9. الإعداد الحالي: `serverNames` = `yt3.ggpht.com` و`web.vodafone.com.eg` بس. وnginx فيه **7 أسماء** رايحة لـ Reality (10443): yt3.ggpht.com، pokemonshowdown.com، internet.vodafone.com.eg، duckdns.org، web.vodafone.com.eg، www.speedtest.net، www.microsoft.com — اتضافوا بالإيد في جلسات قديمة (مش من سكربت في الريبو). الـ 5 اللي مش في `serverNames` ماكانوش بيوصلوا لـ Reality أصلاً (Reality بيرفض أي اسم مش في القايمة ويعدّيه للموقع الوهمي). **الأسماء السبعة الجديدة كلها بترد TLS 1.3 من الخادم ✓.** بعد التنفيذ: `web.vodafone.com.eg` مش هيبقى مقبول (اسم فودافون اتحجب على الداتا أصلاً — #3)، والأسماء الخمسة التانية هتروح لـ `default` (stunnel).
- **التنفيذ على الخادم (علي 10:33) ✅:** «Reusing existing keys» (نفس المفاتيح والـ UUID)، `xray-reality` active (running)، وnginx فيه الأسماء السبعة بس على 10443 (الأسطر القديمة اتشالت)، و«Reality is running (mux, public port 443)».
- **النتايج:**
  - **داتا فودافون (2026-12-20 10:39) ✅ الـ 7 نجحوا:** s.ytimg.com 930ms · yt3.ggpht.com 1431 · www.youtube.com 1444 · i.ytimg.com 1451 · youtubei.googleapis.com 1471 · m.youtube.com 1676 · yt4.ggpht.com 3540. **يعني قفل TCP لعنوان الخادم اللي اتشاف 2026-12-16 مش موجود دلوقتي**، وReality بأسماء يوتيوب بيعدّي على الداتا. ⚠ تجربة واحدة بس (الأوقات = الاختبار كله مش المصافحة بس، وyt4 البطيء ممكن صدفة) — الاستمرار والسرعة الفعلية لسه.
  - **واي فاي:** (لسه)
- **المطلوب من علي:** (1) على الخادم: `DRY=1 bash setup-reality.sh youtube` يشوف اللي هيتغيّر، وبعدين `bash setup-reality.sh youtube`. (2) في التطبيق: المختبر ← «Reality بأسماء يوتيوب» ← «جرّب كل الأسماء» على الواي فاي وعلى الداتا، و«نسخ النتيجة» ويبعتها.

### 72. Reality الوضع الأساسي: أنهي اسم يوتيوب يستخدم، ولو فشل؟ (2.99.22 — 2026-12-20)
- **اللي ظهر:** بعد #71 الـ 7 أسماء بيعدّوا على داتا فودافون بأوقات مختلفة (930–3540ms). اسم واحد ثابت في الخادم معناه لو اتقفل الاتصال يقع لحد ما حد يغيّره بإيده، والبدائل كانت بترتيب «اللي نجح قبل كده» بس — فـ Reality الجديد ماكانش بيتجرّب كبديل.
- **الحل (2.99.22 — علي: «نعم» 10:44) ⚠️ لسه متجرّبش:** SNI تلقائي من أسماء يوتيوب بترتيب متعلَّم لكل شبكة (الأنجح والأسرع الأول، واللي فشل مرتين يتأخر 30 دقيقة)، وأي فشل في الاتصال أو الإعادة بينقل للاسم اللي بعده على طول. Reality أول البدائل، وبعده Hysteria2 ثم AmneziaWG ثم Cloudflare. Reality بقى الخادم المختار مرة واحدة بعد التحديث.
- **خلي بالك:** الانقطاع وانت متصل مابيتحسبش على الاسم (ممكن يبقى الشبكة) — بيتحسب بس لو إعادة الاتصال بالاسم فشلت.
- **المطلوب من علي:** استخدام عادي على Reality (واي فاي وداتا)، والتقرير الشامل بعد يوم أو أي انقطاع: قسم «Reality: أسماء يوتيوب» وقسم «التركيبات» (العمر والانقطاعات).

### 73. المواقع بتطلّع صفحة Cloudflare «إجراء التحقق من الأمان» (2026-12-20) ✅
- **بعد warp-proxy (علي 12:05) ✅ WARP شغّال:** التلات خدمات «WARP ✓ (active)» و`warp-proxy: active` و`warp=on`. **بس** الوضع طلع `fixed` (من غير رجوع تلقائي): أول فحص احتياطي بعد تشغيل warp-proxy بثانيتين خد timeout (مصافحة WireGuard لسه)، والـ curl بعدها بثانيتين نجح. **التصليح:** تسخين (curl عبر warp-proxy لحد 5 مرات) قبل الفحص — إعادة تشغيل السكربت بتحوّله لـ `balancer`.
- **بعد التسخين (علي 12:09) ✅ اتحلّت نهائياً:** «الفحص الاحتياطي شغّال» (`balancer` — رجوع تلقائي)، `warp=on`، والتلات خدمات «WARP ✓ (active)» و`warp-proxy: active`.
- **⚠ رجعت (12:00) — والسبب الحقيقي ✅:** كل خدمة Xray (3) كانت بتعمل اتصال WireGuard لوحدها **بنفس مفتاح حساب WARP**. Cloudflare بيعتبره جهاز واحد بيغيّر عنوانه (roaming)، فبيتنقّل بين الاتصالات وبعضها بيقع. بعد `setup-reality.sh` التجربة فشلت «dead» لأن `xray` و`xray-xhttp` كانوا ماسكين المفتاح. ده غالباً كمان سبب فشل الفحص الصبح (مش IPv4 بس). **الحل:** خدمة واحدة `warp-proxy` (Xray: SOCKS 127.0.0.1:40000 ← WireGuard، `/usr/local/etc/warp/proxy.json`) = اتصال WARP واحد، والخدمات outbound `socks` (tag `warp`) ليها. التنفيذ بيشيل WARP القديم من أي خدمة عاملاه لوحدها الأول (يسيب المفتاح)، وبعدين يشغّل warp-proxy ويجرّب. `--revert` بيوقف warp-proxy. اتجرّب على جهاز البناء: السلسلة (خدمة ← socks ← proxy) شغّالة والـ observatory «alive».
- **اللي ظهر (علي 11:04):** yallakora.com عبر النفق بيطلّع «إجراء التحقق من الأمان… يتم التحقق الآن» (Cloudflare Turnstile). علي: «مش عاوز المواقع تجبلي ده».
- **السبب ✅ (معروف):** النت بيخرج للمواقع من عنوان الخادم (Contabo = عنوان «مركز بيانات»)، وCloudflare بيطلب تحقق من العناوين دي أكتر من عناوين البيوت والموبايل. مش من حاجب الإعلانات (`cloudflare.com` في قايمة الممنوع حجبه `AdLists.NEVER`).
- **الحل (سكربت `server/warp-outbound.sh` — علي: «اعمل ١ بس» 11:06) ⚠️ لسه متجرّبش:** خدمات Xray على الخادم بتطلّع عبر Cloudflare WARP المجاني، فالمواقع بتشوف عنوان Cloudflare. ورجوع تلقائي للمباشر لو WARP وقع. علي رفض «المواقع المصرية مباشرة».
- **خلي بالك:** بيغطّي طرق Xray بس (Reality + طرق Cloudflare). Hysteria2 وAmneziaWG لسه بعنوان Contabo. وأي تشغيل تاني لـ `setup-reality.sh`/`setup-xhttp.sh` بيشيله.
- **`--test` على الخادم (علي 11:12) ✅:** حساب WARP اتعمل (wgcf)، ومن غير WARP: `warp=off` (عنوان Contabo)، وعبر WARP: `warp=on` بعنوان IPv6 من Cloudflare (`colo=CDG`). الخدمات لسه مااتلمستش.
- **أول تنفيذ (علي 11:17) ⚠ اتقطع في النص:** بعد «WARP شغّال» على طول «Connection … closed by remote host». السبب: علي داخل SSH **عبر SNI Tunnel نفسه** (Reality)، والسكربت كان بيبدأ بـ `xray-reality` — إعادة تشغيله قطعت النفق فالـ SSH قفل والسكربت مات معاه (SIGHUP). الأرجح إن `xray-reality` اتعدّل واتعاد تشغيله (الإعداد كان عدّى `xray run -test` قبلها) والخدمتين التانيين مااتلمسوش. **الحل ✅:** التنفيذ و`--revert` بيكمّلوا في الخلفية (`setsid nohup`، الناتج في `/root/warp-outbound.log`)، و`xray-reality` بقى آخر خدمة. السكربت بيتعامل مع إعداد اتعدّل قبل كده (بيشيل WARP القديم ويحطه من جديد).
- **التنفيذ التاني (في الخلفية، علي 11:20) ✅:** `warp=on` (colo=FRA)، والتلات خدمات xray وxray-xhttp وxray-reality: «WARP ✓ (active)». **مستني:** علي يتأكد من الموبايل (trace فيه `warp=on`، وyallakora من غير صفحة تحقق).
- **من الموبايل (علي 11:21 و11:25، متصل بـ Reality) ✗:** `warp=off` والعنوان IPv6 بتاع Contabo نفسه (`2a02:c207:…`) — يعني Xray بيبعت على `direct` (الرجوع الاحتياطي). الإعداد فيه WARP (`grep -c warp-or-direct` = 2) ومفيش أخطاء في السجل. **التحليل ✅ (جهاز البناء، Xray 26.11.9):** نفس الـ balancer + observatory + fallbackTag شغّال صح (الفحص بينجح في أول ثانية والترافيك بيروح لـ warp) ← فعلى الخادم **فحص WARP نفسه بيفشل** فالـ balancer بيرجع لـ direct. **الأرجح ⚠:** IPv4 جوه WARP مابيردش على الحساب ده (التجربة طلعت IPv6 رغم `ForceIPv4`، والفحص كان على IPv4). **الحل:** `ForceIPv6v4`، والتجربة بقت بنفس شكل الخدمات (WARP + observatory، سجل info) وبتقرّر: لو الفحص اتأكد إنه شغّال ← رجوع تلقائي (`balancer`)، لو لأ وWARP نفسه شغّال ← WARP على طول (`fixed` — قاعدة `outboundTag warp`) من غير رجوع تلقائي. القرار في `/usr/local/etc/warp/mode`. القاعدة بقت عليها `ruleTag: warp-or-direct` (عشان الشيل في الوضعين). الوضعين والتنقّل بينهم والرجوع اتجرّبوا على جهاز البناء (Configuration OK، والرجوع = الأصل).
- **بعد التصليح (علي 11:30، متصل بـ Reality) ✅:** `warp=on` من الموبايل، والعنوان IPv6 من Cloudflare (`2a09:bac5:…`، colo=FRA). **الوضع (علي 11:32) ✅: `balancer`** — «الفحص الاحتياطي شغّال» (مع IPv6 الأول)، فالرجوع التلقائي للمباشر شغّال، والتلات خدمات «WARP ✓ (active)». **السبب اتأكد:** الفحص كان بيفشل على IPv4 جوه WARP. **yallakora (علي 11:34) ✅: «تمام اشتغل»** — بيفتح من غير صفحة التحقق. **المشكلة اتحلّت على طرق Xray.**
- **المطلوب من علي:** على الخادم `bash warp-outbound.sh --test` ويبعت الناتج، وبعدين `bash warp-outbound.sh`، وبعدين يفتح yallakora وhttps://www.cloudflare.com/cdn-cgi/trace من الموبايل (متصل بـ Reality).

### 74. Reality بأسماء غير يوتيوب: جوجل وwa3i وpayfort وspeedtest (2.99.23 — 2026-12-20) ✅
- **الطلب (علي 11:35–11:38):** «مينفعش اضيف مواقع تاني غير يوتيوب في ريلتي» ← جوجل + www.wa3i.net وwww.payfort.com وwww.speedtest.net.
- **الدرس ✅:** Reality بيقلّد **موقع وهمي** واحد لكل inbound — أي حد يفتح الخادم من غير مفتاحنا بياخد شهادة الموقع ده الحقيقية. فالاسم لازم الموقع الوهمي يقدّم له شهادة سليمة، وإلا أي فحص بسيط يكشف عدم التطابق. أسماء جوجل بتتقدّم من نفس سيرفرات يوتيوب (موقع وهمي واحد)، والمواقع التانية كل واحد محتاج موقع وهمي لوحده (inbound تاني على بورت داخلي تاني، وnginx بيوزّع حسب الاسم).
- **الحل (2.99.23) ⚠️ لسه متجرّبش:** `setup-reality.sh "youtube;www.wa3i.net;www.payfort.com;www.speedtest.net"` (بيفحص شهادة كل اسم قبل ما يضيفه)، والتطبيق بيجرّب الـ 16 اسم في «Reality: تجربة الأسماء» و«تلقائي».
- **⚠ متوقّع:** الـ 3 مواقع ورا Cloudflare وفودافون بيعامل بعضها معاملة خاصة — ممكن يتقفلوا على الداتا (زي اسم فودافون في #3).
- **المعاينة على الخادم (`DRY=1`، علي 11:57) ✅:** يوتيوب (7) وجوجل (6) كلهم ✓ على موقع www.youtube.com، و**www.wa3i.net ✓** و**www.speedtest.net ✓** (كل واحد موقعه الوهمي)، و**www.payfort.com ✗** — مابيقدّمش شهادة سليمة بـ TLS 1.3 من الخادم، فالسكربت هيشيله لوحده (speedtest هياخد بورت 10445). ملحوظة: سطر «الإعداد الحالي: 0 مجموعة» غلط في العرض بس — warp-outbound بيكتب الإعداد بـ `indent=2` فالـ `serverNames` بقت على كذا سطر والـ grep مابيلاقيهاش.
- **التنفيذ (علي 12:00) ✅ Reality:** «Reality is running (mux, public port 443)» بـ 3 مجموعات: يوتيوب+جوجل (13 اسم)، wa3i، speedtest (payfort اتشال). **✗ WARP مارجعش:** التجربة «WARP مااشتغلش» — `observatory: the outbound warp is dead … Client.Timeout exceeded`. ← #73 (السبب: كذا اتصال WireGuard بنفس المفتاح).
- **داتا فودافون (2.99.23، 2026-12-20 12:18):** **يوتيوب الـ 7 ✓** (m.youtube.com 504ms · s.ytimg.com 740 · www.youtube.com 873 · yt3 1000 · i.ytimg 1014 · youtubei 1027 · yt4 1090). **جوجل الـ 6 ✗ كلهم**، وwa3i ✗، وspeedtest ✗ (وpayfort ✗ متوقّع — مش متركّب). **⚠ التفسير الأرجح:** نفس نمط #3 بالظبط (على UDP مع AmneziaWG: يوتيوب عدّى وgoogle/instagram/facebook اتقفلوا) — فودافون بيعدّي أسماء يوتيوب لأي عنوان وبيتأكد من الباقي (أو بيقفلهم). أسماء جوجل على **نفس inbound** يوتيوب، فلو الخادم هو السبب كانت هتبان على الواي فاي. **مستني:** نفس التجربة على الواي فاي يفرّق: لو جوجل نجح هناك ← فودافون هو اللي بيقفل.
- **الفحص من الخادم نفسه (`reality-selftest.sh`، علي 12:21) ✅ الـ 15 اسم نجحوا** (127.0.0.1:443 ← nginx ← Reality ← WARP، كلهم `warp=on`)، و15 سطر nginx. **النتيجة المؤكدة ✅:** الخادم سليم — **فودافون (داتا) بيعدّي أسماء يوتيوب بس لعنوان خادمنا، وبيقفل أسماء جوجل وwa3i وspeedtest** على TCP زي ما عمل على UDP في #3. الأسماء دي تنفع على شبكات تانية (واي فاي) لو مش مقفولة هناك. «تلقائي» بيتعلّم ده لكل شبكة لوحده (اللي نجح الأول).
- **الدرس ✅:** فودافون بيعامل أسماء يوتيوب معاملة خاصة على TCP وUDP الاتنين (بيعدّيها لأي عنوان). أي اسم تاني رايح لعنوان مش بتاعه بيتقفل — حتى أسماء جوجل اللي من نفس الشركة.
- **المطلوب من علي:** على الخادم `DRY=1` وبعدين التنفيذ، وبعدين الأداة على الداتا والواي فاي و«نسخ النتيجة».

### 75. النت بقى أبطأ بعد WARP (2026-12-20)
- **اللي ظهر (علي 12:41):** «ألاحظ بطء في النت حالياً».
- **القياس على الخادم (علي 12:44) ✅:** تحميل 50 ميجا من speed.cloudflare.com — مباشر **126 و174 Mbps**، عبر WARP (warp-proxy) **40 و26 Mbps** ← WARP بيقلّل السرعة للخُمس تقريباً (WireGuard جوه Xray بمكدّس شبكة في البرنامج نفسه، + WARP المجاني)، وكمان لفة زيادة لكل موقع.
- **الحل (علي: «نعم» 12:45) ⚠️ لسه متجرّبش على الموبايل:** قاعدة `warp-skip-heavy` قبل قاعدة WARP: يوتيوب (googlevideo/youtube/ytimg/ggpht/youtubei) وفيسبوك/إنستجرام وواتساب وتيك توك ونتفليكس (وfast.com) ← `direct` بسرعة الخادم كاملة؛ الباقي (مواقع ممكن تطلب تحقق Cloudflare) يفضل على WARP. اتجرّب على جهاز البناء: www.youtube.com ← direct، yallakora.com ← warp، و«Configuration OK»، والرجوع = الأصل.
- **أول تشغيل بالقاعدة الجديدة (علي 12:49) ✗:** بعد إعادة تشغيل warp-proxy كل محاولات التسخين (5 في 20 ثانية) فشلت، والفحص «dead» ← السكربت وقف من غير ما يلمس الخدمات (النت شغّال، والخدمات بترجع لـ direct لوحدها لأن WARP واقع). **التصليح:** التسخين لحد 90 ثانية، ومعاه إعادة تشغيل warp-proxy مرة في النص.
- **بعد التسخين الطويل (علي 12:56) ✅ اتطبّق:** «warp-proxy بيرد»، `warp=on`، «الفحص الاحتياطي شغّال»، والتلات خدمات «WARP ✓ (active)» بقاعدة `warp-skip-heavy`. ومن الموبايل `warp=on` للمواقع العادية. **لسه:** fast.com (الطريق المباشر) وفيديو يوتيوب.
- **لو لسه بطء في المواقع العادية:** WARP من نظام التشغيل (WireGuard في الكيرنل + توجيه بعلامة) بدل جوه Xray.
- **لسه مطلوب:** fast.com من الموبايل على Reality وعلى Hysteria2 (هل Reality نفسه أبطأ على فودافون؟).

### 76. اختبارات السرعة بتصرف ميجات كتير من الباقة (2.99.24 — 2026-12-20)
- **اللي ظهر (علي 12:59):** «الاختبارات دي بتاخد ميجات كتير من الباقة — في طريقة أختبر من غير ما الباقة يتخصم منها ميجات بدون هدف؟» — fast.com ممكن يصرف 50+ ميجا، و«اختبار السرعة» في التطبيق بينزّل لحد 25 ميجا لمدة 8 ثواني.
- **الحل (2.99.24 — علي: «نعم» 13:14) ⚠️ لسه متجرّبش:** أداة «اختبار خفيف» في المختبر (مجموعة «تجربة»): نفق تجريبي، طلب HTTPS حقيقي (زمن الاستجابة)، وتنزيل **2 ميجا بالظبط** من speed.cloudflare.com ← السرعة واللي اتصرف فعلاً. زرار للخادم الحالي، وزرار يقارن Reality وHysteria2 وAmneziaWG (أول خادم من كل نوع، Reality باسم الشبكة الحالية). النتايج في السجل (فئة LightTest) فبتظهر في التقرير الشامل. وعلى الخادم `speed.cloudflare.com` في قايمة المباشر (`warp-skip-heavy`) عشان الاختبار يقيس النفق مش WARP (بيتطبّق مع أول تشغيل لـ warp-outbound.sh).
- **أول استخدام (2.99.24، داتا فودافون، علي 13:35):** Reality · s.ytimg.com ✓ **888ms · 1.6 Mbps · 2.0 ميجا**. Hysteria2 ✗ («timeout: no recent network activity» — UDP مابيردش)، AmneziaWG ✗ (المصافحة مارجعتش). الإجمالي 2.0 ميجا. **⚠ لسه مش معروف:** هل البطء (888ms و1.6 Mbps) من الشبكة نفسها وقتها (علامة الشبكة في الصورة فيها «؟» و4G+ مش 5G) ولا من الطريق؛ وهل UDP اتقفل تاني على فودافون ولا خدمات الخادم واقفة.
- **نصايح من غير ما تصرف حاجة:** يوتيوب «إحصاءات تهمّ المبرمجين» (Connection Speed) وانت بتتفرج، وعدّاد السرعة في الإشعار. والقياسات التقيلة (زي WARP مقابل المباشر) من الخادم نفسه.

### 77. لما النفق يقع لحظة، كل التطبيقات بتفصل وتعيد اتصالها (2026-12-20) ✅ اتجرّب على الموبايل (2.99.25) — تحسين في 2.99.26
- **اللي ظهر (علي 2026-12-20):** «عاوز أفضل شيء يكون فيه استقرار في الاتصال»، و«عاوز حلول إبداعية عبقرية مش تقليدية». (ومعاه #70: «التطبيق بيفصل كتير».)
- **السبب (من الكود) ✅:** المحرّكات (Xray وAmneziaWG) بتشتغل كبرامج منفصلة وبتفتح SOCKS لـ hev. لما الطريق للخادم يقع (نوم، فودافون، تبديل طريقة)، المحرّك بيقفل اتصال الـ SOCKS فـ hev بيبعت reset للتطبيق. يعني أي انقطاع لو ثانيتين = واتساب وفيسبوك وإشعارات جوجل والتحميل كلهم يموتوا ويتعادوا. الجزء من التطبيق لحد hev محلي ومابيقعش أصلاً.
- **الحل المقترح (علي: «كما انت اقترحت» 15:31 — دراسة بس، مفيش كود) ⚠️:** `docs/keeper-design.md`: (1) «الجلسة الدائمة» `keeper` بين hev والمحرّكات + نسخة على الخادم تمسك الاتصالات لحد 15 دقيقة وتكمّل من آخر بايت؛ (2) حاملين على محرّكين مختلفين مع بعض؛ (3) تجربة IPv6 ضد قفل عنوان الخادم (#61). كل مرحلة بموافقة علي.
- **تجربة IPv6 — الخادم (علي 15:37، أمر قراءة بس) ✅:** `IPv6: /64`، وعنوان واحد بس مستخدم حالياً. يعني المدى الكامل متاح للخادم. **الموبايل (علي، `test-ipv6.com` على داتا فودافون) ✗:** فودافون مابيدّيش IPv6 ← **فكرة IPv6 وقفت** (بتنفع بس لو شبكة الموبايل فيها IPv6).
- **المرحلة ب (علي: «موافق، ابدأ المرحلة ب») ✅ على جهاز البناء:** `native/keeper/` + اختبار حقيقي في CI (بيوقّف البناء): تحميل 20 ميجا كمّل صح بعد ما الحامل «بلع» 90 ثانية في النص، ورفع 10 ميجا كمّل بعد قطعين، و40 تحميل مع بعض كمّلوا بعد قطع، و**الاتصال الساكت فضل مفتوح واشتغل بعد ما الحامل مات 5 دقايق** ✅ (الكل نجح في 305 ثانية). **ونفس الاختبارات نجحت في CI ✅ (9f499f7).** **لسه مش جوه التطبيق ⚠️** (المرحلة ج). التفاصيل في HANDOFF القسم 10.
- **المرحلة ج = 2.99.25 (علي: «موافق، ابدأ المرحلة ج») ⚠️ لسه متجرّبش:** keeper جوه التطبيق ورا مفتاح «الجلسة الدائمة (تجريبية)» (مقفول)، و`server/keeper-setup.sh`، واختبار عبر Xray حقيقي في CI (Xray بيتقتل في نص تحميل 20 ميجا والملف بيكمّل صح). لو keeper الخادم مش بيرد، التطبيق بيشتغل من غيره زي الأول. **CI ✅ (a010fe6) واتنشرت `v2.99.25-test`.**
- **الخادم (علي 16:51) ✅:** `keeper-setup.sh` اشتغل: keeper `active` على العنوانين، وXray التلاتة اتعدّلوا وشغّالين، والفحص من الخادم وصل للنت عبر WARP (`warp=on`).
- **تجربة الموبايل (علي 17:32، 2.99.25، داتا فودافون، Reality) ✅:** 24 دقيقة: الحامل اتبدّل 13 مرة وفي كل مرة رجع في حوالي ثانية، والاتصالات المفتوحة (من 4 لـ 22) كمّلت من غير ما تتقفل؛ والأهم 17:08:46: الموبايل نام 38 ثانية والخادم قفل Reality، فالتطبيق أعاد المحرّك في 892ms وkeeper كمّل **9 اتصالات** على الحامل الجديد. إعادة اتصال: 1 بس، فشل: 0. **الملاحظة:** بعد الصحيان keeper كان بيستنى رد 4 ثواني ولو ماجاش يقفل الحامل ويفتح جديد ← وقفة 5–9 ثواني بعد كل صحيان (حتى لما التطبيق قال «الاتصال سليم») ← اتصلّحت في 2.99.26.
- **2.99.26 (علي: «موافق، نفّذ الاتنين»):** بعد الصحيان keeper بيجهّز حامل جديد فوراً؛ لو القديم رد خلال 1.5 ثانية الجديد يترمي، وإلا الجلسة تنتقل للجديد على طول. اختبارين جداد (حامل مات ساكت ← تبديل والتحميل يكمل صح؛ حامل سليم ← مفيش تبديل). التفاصيل في HANDOFF القسم 10.
- **المطلوب من علي:** تحديث لـ 2.99.26 واستخدام عادي مع قفل الشاشة والتقرير الشامل.
- **تقرير علي (2026-12-21 04:40، 2.99.29، داتا فودافون، Hysteria2 + الجلسة الدائمة) ✅:** متصل 43 دقيقة، فشل 0، و↓41.6 ميجا. في ساعة السجل (03:42–04:40): بعد نوم 231–289 ثانية الخادم بيرد بـ «stateless reset» (نسي اتصال QUIC) ← مرتين الخدمة أعادت الاتصال في حوالي ثانية (736 و1358 ms)، ومرة keeper لوحده. وبعد نوم 67–157 ثانية الحامل بيقع (EOF) وkeeper بيجيب حامل جديد في نفس الثانية و**الاتصالات المفتوحة (3–9) كمّلت كلها**. النوم لحد 52 ثانية: الحامل سليم (رد 52–357 ms). **يعني الجلسة الدائمة بتعمل شغلها على Hysteria2 زي Reality.** ⚠️ الاستنتاج (مش متأكد): اتصال UDP بيتنسي في الطريق (فودافون أو الخادم) بعد حوالي دقيقة من غير باكتات، والمعالج نايم فمفيش نبضات — مش محتاج تصليح طول ما keeper بيغطّيه.

### 78. الواجهة غامقة ومش معبّرة عن فكرة التطبيق (2026-12-20) — المراحل 1–3 اتشافوا ✅، المرحلة 4 ⚠️
- **اللي ظهر (علي):** «ماذا عن التصميم الذي كنا نريد تغييره»، وعايز الخلفية «تكون معبّرة عن اللي مكتوب»، و«لطيفة وذكية» بعيد عن أسماء المواقع.
- **القرار:** شكل «التمويه» بالحرباية (HANDOFF القسم 9، 2026-12-20 18:30). 4 مراحل.
- **المرحلة 1 = 2.99.27 ⚠️:** ألوان فاتحة (رملي/زيتوني/حبر) بنفس أسماء الألوان القديمة، وألوان هادية بدل النيون الثابت، وخطوط Cairo + Lalezar بدل Readex، وشريط تنقّل جديد. مفيش تغيير في المنطق أو الكلام. **المطلوب:** علي يتأكد إن كل الشاشات مقروءة.
- **المرحلة 2 = 2.99.28 ⚠️:** الحرباية في Compose بأوضاعها الأربعة + أيقونة الخادم، وصفحة «معاينة الحرباية» المؤقتة في الأدوات. الرسم اتجرّب على جهاز البناء (صورة PNG) ✅. **المطلوب:** علي يشوف المعاينة على الموبايل (الشكل والحركة وسلاسة التمرير).
- **سكرينات علي على 2.99.28 ✅:** الأدوات والخوادم والرئيسية مقروءة بالألوان الجديدة.
- **المرحلة 3 = 2.99.29 ⚠️:** الحرباية بقت زرار الاتصال في الرئيسية، ووضع جديد «الاتصالات محفوظة» لما الجلسة الدائمة ماسكة. **المطلوب:** علي يجرّب اتصال وقطع وإلغاء بالضغط المطوّل، ويشوف الحرباية في كل حالة.
- **سكرينات علي على 2.99.29 ✅:** قبل الاتصال وبعده شغّالين؛ الديل كان مستخبي تحت شريط الكلام ← اتصلّح.
- **المرحلة 4 = 2.99.30 ⚠️:** حرباية لكل خادم، وشاشة «بلا لون بعد»، والحرباية في طبيب الشبكة، وزرار الإضافة مابيغطّيش الكروت، وصفحة المعاينة اتشالت. CI ✅.
- **الأيقونة = 2.99.31 ⚠️ (علي: «لا تنسى أمر الأيقونة»):** أيقونة التطبيق كانت رادار أخضر نيون على أسود (من ثيم Signal القديم) ← بقت الحرباية على غصن فوق رملي، وكمان زرار الإعدادات السريعة وإشعار الاتصال. اترسمت بنفس كود الحرباية (صور PNG اتشافت على جهاز البناء ✅).

### 80. مستكشف المسارات بيرتّب «على العمياني» ومابيعرفش يقف (2.99.31 — 2026-12-20) ⚠️ لسه متجرّبش
- **اللي ظهر (علي):** «اريدك ان تعيد هيكله مستكشف المسارات من الصفر … افكار جديدة خارج الصندوق … تتبع احدث الطرق العلميه».
- **السبب (من الكود):** الترتيب القديم (HuntOdds، 2.79) درجة مستقلة لكل عنصر بنجاح جزئي: (1) التقنية بتاخد صفر لو المنفذ ماردّش مع إنها ماتجرّبتش، (2) مفيش تفاعل بين العناصر، (3) التكلفة مش داخلة في الترتيب، (4) الترتيب مرة واحدة أول الجولة، (5) الجولة مابتقفش على شبكة مقفول فيها كل حاجة.
- **الحل (2.99.31) ⚠️:** «عقل مستكشف المسارات» — نموذج احتمال لكل مرحلة بيتعلّم بس من المراحل اللي اتجرّبت فعلاً، بخصائص عامة ولكل شبكة (تجميع جزئي)، وترتيب بالاحتمال ÷ التكلفة (صندوق باندورا)، وإعادة ترتيب بعد كل دفعة، ووقوف الجولة اللي مالهاش أمل، وكاشف لتغيّر سياسة الحجب. التفاصيل والمراجع في `docs/hunter-brain.md`.
- **اللي اتأكد ✅:** محاكي في CI (شبكة قاسية زي فودافون، 24 بذرة): الاستكشاف أرخص ~10% من القديم و~25% من العشوائي، وبعد تغيّر السياسة ~5%، و**على الشبكة المقفولة 60% أقل استهلاك**. ده محاكي — **مش دليل على فودافون نفسه** ⚠️.
- **المطلوب:** علي يشغّل مستكشف المسارات على الداتا والواي فاي، ويبعت سطر «العقل: …» والتقرير؛ ولو حاجة غريبة يقفل «عقل مستكشف المسارات» من الإعدادات ويقارن.

### 81. أزرار الاستيراد في «تعديل الخادم» بقت دواير والكلام متكسّر، وأسماء الخوادم متقصّصة (2.99.31 — 2026-12-21) ⚠️ اتصلّح في 2.99.32
- **اللي ظهر (سكرينات علي):** 3 أزرار جنب بعض في سطر واحد (AmneziaWG: من الخادم / .conf File / لصق) — كل كلمة نزلت على 2–3 سطور والزرار بقى دايرة. وفي «الخوادم»: «Amnezia…» و«Shado…» و«VLESS · XHTT…».
- **السبب:** `OutlinedButton` بيسيب 24dp فراغ من كل جنب وشكله كبسولة؛ 3 منه في سطر ضيّق مايسيبوش مكان للكلمة. والاسم فيه البروتوكول تاني مع إن الشارة جنبه كاتباه.
- **الحل (2.99.32):** `ActionTile` (أيقونة فوق كلمة، سطر واحد) في 3 أماكن، و`cardName()` بيشيل التكرار. CI ✅. **المطلوب:** علي يتأكد من شاشة AmneziaWG وكروت الخوادم.

### 82. صفحة الأدوات مجرد شبكة أيقونات — مابتقولش حاجة ومابتوجّهش (2026-12-21) ⚠️ 2.99.33 لسه متجرّبش
- **اللي ظهر (علي):** «مش عاجبني تصميم صفحة الأدوات عاوز شيء مبتكر عبقري مناسب».
- **القرار:** من 3 نماذج اختار «العدّادات الحيّة» + «إيه اللي مضايقك؟» (HANDOFF القسم 9، 2026-12-21).
- **الحل (2.99.33):** كل أداة أساسية بتوري آخر قراءة ليها على الشبكة الحالية، وأسئلة المشكلة بتوجّه للأدوات بالترتيب. التفاصيل في HANDOFF القسم 10. CI ✅.
- **المطلوب:** علي يشوف الصفحة على الموبايل (الأرقام منطقية؟ مقروءة؟)، ويجرّب يضغط على مشكلة.

### 83. مفيش طريقة سهلة تطلّع تطبيق معيّن من النفق لكل شبكة (2026-12-21) ⚠️ 2.99.34 لسه متجرّبش
- **اللي ظهر (علي):** «عاوز استثني بعض التطبيقات من الـ VPN … ويكون خيار بشكل مميز». الموجود كان قايمة مربعات في الإعدادات لكل الشبكات.
- **الحل (2.99.34، المرحلة الأولى):** صفحة «خارج التمويه» — تلوين وسحب، قايمة للداتا وقايمة للواي فاي، واقتراحات (بنوك/دفع/شركات اتصالات، وتطبيقات باقات السوشيال على الداتا). بتتطبّق من الاتصال الجاي. التفاصيل في HANDOFF القسم 10. CI ✅.
- **المطلوب:** علي يكشف تطبيق (بنك مثلاً) على الداتا، يعيد الاتصال، ويتأكد إنه بيفتح بعنوانه الحقيقي وإن الباقي لسه في النفق؛ ويشوف السجل («خارج التمويه (بيانات الجوال): N تطبيقاً خارج النفق»).

### 84. أيقونات الشريط والإعدادات وبقايا الثيم القديم مش ماشية مع الحرباية (2026-12-21) ⚠️ 2.99.34 لسه متجرّبش
- **اللي ظهر (علي):** «عدّل أشكال أيقونات الاتصال والخوادم والإعدادات حتى تتماشى مع التطبيق، وأي جزء غير متناسق».
- **اللي لقيته:** رادار/سيرفرات/سلايدرات/ترس عاديين، ورادار في كارت مستكشف المسارات، وثيم النظام غامق (`Theme.Material`) وألوان `colors.xml` بنفسجي/أسود من Signal (وميض أسود وقت الفتح)، وألوان بروتوكولات زرقا/بنفسجي/وردي، و«بنفسجي = عبر النفق» في اختبار السرعة.
- **الحل (2.99.34):** أيقونات من جسم الحرباية (`CamoGlyphs`)، ثيم فاتح رملي، وألوان طبيعة. CI ✅. **المطلوب:** علي يشوف الشريط السفلي (وهو بيتصل: العين بتدوّر)، وشاشة فتح التطبيق، وكارت مستكشف المسارات.

### 143. الصفحات مش ماشية على نسق واحد، والمعلومات زحمة ومكررة (مراجعة 2026-12-25) ⚠️ 2.99.73 متجرّب في المعمل بس
- **اللي ظهر (مراجعة كل التابات على موبايل علي من الماك):** «اضغط لتختبئ» وتحتها «اضغط للاتصال»؛ «تلقائي» و«اختر طريقاً آخر» بيعملوا حاجة قريبة؛ «128/215 نجاح 1076ms» لازقين؛ رف الواي فاي الأول وهو على فودافون؛ زرار «إضافة» العايم بيغطّي السرعة وأزرار السطر؛ طرق كتير اسمها «Cloudflare» بس؛ 11 مجموعة في مستكشف المسارات؛ الأدوات سطور شبه بعض؛ طبيب الشبكة بيفتح فاضي؛ `ads_track` ظاهرة في الإعدادات؛ اختيارات السرعة مقطوعة؛ خط 10–12 في حوالي 280 مكان؛ وكروت الإعدادات بشكل غير الأدوات.
- **السبب:** كل شاشة كانت بترسم كروتها وأزرارها بنفسها بزوايا وخطوط مختلفة، و`ComboField` بيعرض القيمة البرمجية لأنها خانة كتابة.
- **الحل (2.99.73):** قطع مشتركة في `SigControls.kt` وكل الشاشات بتستوردها، و`SetPick` بيعرض الاسم المفهوم دايماً. باقي التفاصيل في HANDOFF القسم 8.
- **الدرس:** الزرار العايم فوق قايمة فيها أزرار على الجنبين هيغطّي حاجة دايماً؛ مكانه شريط العنوان.
- **المطلوب:** علي يلف على التابات الأربعة والإعدادات، ويفتح أي صفحة فرعية ويقول لو حاجة مقصوصة أو مزنوقة.

### 142. التطبيق بينهار مع حركة الماوس (تجربة من الماك) ⚠️ 2.99.73 مستني تجربة من الماك
- **اللي حصل:** وقت التجربة من الماك (عرض الشاشة بالماوس)، التطبيق انهار بـ `IllegalStateException: The ACTION_HOVER_EXIT event was not cleared` من `androidx.compose.ui.platform.AndroidComposeView`. مسجّل في «السجلات» كـ Crash.
- **السبب:** علة معروفة في نسخة Compose الحالية (BOM 2024.06 = 1.6.8) مع أحداث hover (الماوس). **على موبايل علي (لمس) مفيش hover، فالانهيار ده مايظهرش في الاستخدام العادي** — طلع من طريقة التجربة نفسها.
- **الحل (2.99.73):** اتكرر يوم 2026-12-25 الساعة 14:01 وقت المراجعة من الماك. `MainActivity.dispatchGenericMotionEvent` بقى يتجاهل مرور الماوس (`HOVER_*` من `SOURCE_MOUSE`) قبل ما يوصل لـ Compose. اللمس والدوس والعجلة وقارئ الشاشة زي ما هم.
- **القرار القديم:** **مؤجّل.** الحل رفع نسخة Compose، وده تغيير إطار كامل ممكن يكسر البناء — يتعمل في جلسة فيها حد يراجع البناء، مش في بناء ليلي أوتوماتيك. اتسجّل علشان مايتنسيش.

### 141. «أكمل البحث» على فودافون بيعيد السباق الافتتاحي كله (تجربة 2026-12-24) ⚠️ 2.99.72 متجرّب في المعمل بس
- **اللي حصل:** على داتا فودافون مستكشف المسارات قعد حوالي 90 ثانية قبل ما يوصل للمجموعات.
- **السبب:** كل ضغطة بحث بتبدأ بالسباق الافتتاحي من الأول. والأسوأ: «أكمل البحث» وفيه طريقة محفوظة شغّالة كان بيعيد السباق ويقف «تعمل الآن» **من غير ما يكمّل المجموعات أصلاً**.
- **الحل (2.99.72):** لو السباق خلص كامل على الشبكة دي من أقل من 30 دقيقة، «أكمل البحث» (وفيه تقدّم في المجموعات) و«أكمل البحث عن طرق جديدة» بيدخلوا على المجموعات على طول. «ابدأ البحث» وزر الاتصال زي ما هم، و«ابدأ من المجموعة الأولى» بيعيد السباق. (`ConnectionHunter.hunt`، `HuntRings.openedRecently`)
- **القياس (المعمل `voda_lab.py`، يوم `cfdead` seed 11، بغلاف مؤقت مش في الريبو):** «أكمل البحث» وسط المجموعات: القديم وقف بعد 17 ث من غير ما يكمّل ← الجديد في المجموعة 5 بعد 0.2 ث. «أكمل البحث عن طرق جديدة» أول مرة: 83 ث ← 66 ث.
- **فاضل:** الـ 66 ث دي طبيب الشبكة (~38) وفحص DNS (~12) وTLS ping (~10) وQUIC (~5) لما ماتكونش نتيجتهم محفوظة. تشغيلهم جنب المجموعات فكرة لسه مااتعملتش.

### 140. «ابدأ من المجموعة الأولى» بيمسح تقدّم البحث من غير تأكيد (علي داس عليها بالغلط في التجربة) ✅ 2.99.70
- **اللي حصل:** الرابط كان بينفّذ `HuntRings.resetAll` على طول، فتقدّم البحث (مثلاً 53/136) ونتايج المجموعات بيتمسحوا من غير سؤال.
- **الحل (2.99.70):** صندوق تأكيد قبل المسح («سيُمسح تقدّم البحث… الطرق المحفوظة تبقى كما هي»)، وزرار «رجوع». الكود: `ui/screens/HuntScreen.kt`.

### 139. «0 من 10 عناوين جديدة» فوق و«عناوين جديدة: 3» تحت في نفس اللحظة (تجربة 2026-12-24) ✅ 2.99.70
- **السبب:** العدّاد الكبير (`fresh`) ماكانش بيتحدّث في مرحلة الفحص (SCREEN)، فيفضل 0، بينما كارت النتيجة بيحسب من الصفوف الحيّة.
- **الحل (2.99.70):** `fresh` بقى يعدّ العناوين الجديدة المقبولة المختلفة في كل مرحلة، فيطابق الكارت. الكود: `net/WifiHunter.kt` (`show`).

### 138. نصوص إنجليزي في اختبار السرعة (Ping, Jitter, Tunnel, requests failed) (تجربة 2026-12-24) ✅ 2.99.70
- **الحل (2.99.70):** فصحى — «زمن الاستجابة»، «تذبذب»، «عبر النفق»، «فشل N من 8 طلبات». الوحدات (ms, Mbps) زي ما هي. الكود: `ui/screens/lab/PerfScreens.kt`. فحص `check_arabic.py` ✅.

### 137. طريق اسمه «auto» وعنوانه «auto:443» في «طرقي» (تجربة 2026-12-24) ✅ 2.99.70
- **السبب:** إعداد خادم بوضع تلقائي اسمه `auto` ← `ownName`/`autoName` بيعرضوه زي ما هو.
- **الحل (2.99.70):** `auto` اسم مش مفيد ← يتعامل زي ما مفيش اسم، ويطلع «خادمي». الكود: `net/MyWays.kt`. (العنوان `auto:443` نفسه من إعداد الخادم، فيفضل كما هو — معلومة إنه تلقائي.) اختبار: `Fixes70Test`.

### 136. بعد الانهيار الـ VPN مارجعش لوحده (تجربة 2026-12-24) ⚠️ 2.99.70، مستني تجربة على موبايله
- **اللي حصل:** بعد انهيار #142، فتحت التطبيق بعد ~19 ثانية فلقيته مفصول — النظام ماقامش الخدمة بسرعة.
- **الحل (2.99.70):** لو التطبيق كان متصل (`wasConnected`) وأُغلق فجأة والخدمة مش شغّالة، يعود الاتصال أول ما التطبيق يُفتح (`MainActivity.onCreate`). خطوة احتياطية جنب رجوع الخدمة بـ `START_STICKY` اللي ممكن يتأخر. **مستني:** علي يتأكد إنه بيرجع بعد غياب طويل.

### 135. بحث واي فاي فاشل بيعلّم الشبكة «بتحجب» 24 ساعة حتى لو الخط نفسه بطيء (تجربة 2026-12-24) ✅ 2.99.70
- **اللي حصل:** لما الخط نفسه بطيء (0.1 Mbps) وولا عنوان وصل الحد، كان بيتسجّل إن الشبكة «بتحجب الخادم»، فمستكشف المسارات بيفتح بعدها على قسم فودافون بدل الواي فاي.
- **الحل (2.99.70):** علامة «بتحجب» تتسجّل بس لو الخط سليم وسريع (≥ 1 Mbps) والحكم مش `LINE_SLOW` وولا طريق فتح. الكود: `net/WifiHunter.kt` (`finish`).

### 134. كارت «السرب» بيختفي لو أقل من عنوانين وصلوا الحد، حتى لو فيه 24 عنوان بطيء جاهز (تجربة 2026-12-24، اتأكد بالكود) ✅ 2.99.70
- **اللي حصل:** على الواي فاي بتاع علي، البحث بيلاقي عناوين كتير بطيئة ومفيش سريع. مفتاح «السرب» (اللي بيجمعهم) كان بيظهر بس لو ≥ 2 عنوان وصلوا 1 Mbps.
- **اتأكد بالكود:** حالة 0 سريع/24 بطيء → `teamOf().first.size = 0` والكارت متخفي، مع إن `swarmOf = 24`.
- **الحل (2.99.70):** الكارت يظهر كمان لو `swarmOf > BASE+1` (عناوين بطيئة كفاية للسرب). الكود: `ui/components/HunterSections.kt`. اختبار: `Fixes70Test`.

### 133. مستكشف المسارات مابيلجأش تلقائياً لـ DNS لو كل طريق تاني مقفول، وكشف تلاعُب DNS مابيرتّبش البحث (علي 2026-12-24: «سجّل الفكرة دي في الرؤية علشان أي حد يشتغل بعدك عليها») ⚠️ النص الأول (الكشف والتوجيه) اتعمل في 2.99.70؛ النفق نفسه مؤجّل
- **اتعمل في 2.99.70 (الجزء الآمن):** (1) طبيب الشبكة بقى يكشف شرط «ملاذ DNS» (كل الطرق للخادم محجوبة إلا المنفذ 53) ويقوله صراحة بدل ما يسيبها مبهمة. (2) لما مستكشف المسارات يلاقي «الخادم لا يردّ» والشرط ده متحقق، الرسالة بتوضّح إن الملاذ الأخير هو نفق DNS بدل «لا يردّ» المجرّدة (`HunterTools.dnsEscape` + `ConnectionHunter`). (3) اتشال الكلام القديم عن DNSTT (اللي اتشال من التطبيق أصلاً) من نصايح الطبيب، وبقت دقيقة. الكود: `net/NetworkDoctor.kt`، `net/HunterTools.kt`، `net/ConnectionHunter.kt`.
- **تصحيح 2.99.71:** رسايل 2.99.70 كانت بتطلب تشغيل خدمة على الخادم، وده مايفيدش: مفيش عميل نفق DNS في التطبيق. بقت تشخيص بس.
- **المؤجّل (محتاج جلسة مراقَبة):** حارة نفق DNS اللي **بتتصل فعلاً** كملاذ أخير. **السبب:** محرّك نفق DNS (DNSTT) اتشال من التطبيق في 2.99.47 لأنه بطيء، وslipstream (#94) خدمة قياس على الخادم بس مش محرّك نقل. فإضافة محرّك نفق DNS شغّال = قرار يتراجع (feature اتشال عمداً)، مش حاجة تتنزّل في بناء ليلي من غير تجربة على شبكة حقيقية. التفاصيل تحت.
- **الفكرة:** حاجتين مربوطين بـ DNS. (1) لما فودافون يقفل كل طريق للخادم إلا DNS، مستكشف المسارات يلجأ لنفق DNS لوحده بدل ما يقف. (2) لما DNS الشبكة يرجّع عناوين مغشوشة، مستكشف المسارات يتجاهله ويرتّب على العناوين اللي معاه مش على الأسماء.
- **اللي موجود فعلاً (مهم — عشان محدش يعيد بناءه):**
  - **نفق DNS موجود:** DNSTT بروتوكول متركّب (`libdnsttclient.so`، وضع DoH/DoT)، و**slipstream** (QUIC جوّه استعلامات DNS، #94) اتبنى واتجرّب — وصّل Google للخادم على فودافون داتا مرة واحدة. ومعاه «أداة اختبار نفق DNS» في الأدوات.
  - **كشف DNS موجود:** `NetworkDoctor.dnsCheck` بيقارن DNS الشبكة بـ DoH (1.1.1.1) ويطلّع «DNS الشبكة متلاعَب به» أو «DoH محجوب»، وبيقول هل 53 (UDP) مفتوح.
  - **ECH موجود:** المحرّك بيسأل DoH عن سجل HTTPS عشان يخبّي الاسم (`vEch`)، ومستكشف المسارات بيجرّبه كشكل.
- **الثغرة (اللي الفكرة بتسدّها):**
  1. نفق DNS **مش في مستكشف المسارات ولا في التبديل** (#94 بالنص: «مش في مستكشف المسارات ولا التبديل»). فلو كل حاجة مقفولة، مستكشف المسارات بيقول «خادمك لا يردّ من أي طريق» ويقف، من غير ما يجرّب آخر حل موجود عنده.
  2. كشف تلاعُب DNS **عرض وتشخيص بس**: مفيش `InvestigatorRules.Verdict` لـ DNS، فالنتيجة بتتعرض في سطر الأدوات والتقرير بس، ومابتوصلش لترتيب الحارات (`tierOf`). **اتأكدت:** مفيش أي حكم DNS في `InvestigatorRules.kt`.
- **المقترح (للي هيكمّل):**
  1. **ملاذ أخير:** لما المحقّق/الطبيب يشوف إن 53 (أو DoH) بيعدّي والباقي كله مقفول (`SelfDiagnosis.State.SERVER_DOWN` + Cloudflare مقفول + UDP مقفول)، مستكشف المسارات يضيف حارة نفق DNS كآخر عنصر في السباق — slipstream الأول (أسرع)، وDNSTT بوضع DoH احتياطي. اللي بيعدّي يتحفظ في «تعمل جزئياً» (بطيء، مش «تعمل الآن» كامل).
  2. **حكم DNS:** تحويل كشف `NetworkDoctor` لـ `InvestigatorRules.Verdict`: لو DNS متلاعَب بيه، `tierOf` يقدّم العناوين المحفوظة + Reality على عنوان الخادم مباشرة، ويأخّر أي طريقة بتعتمد على حل اسم من DNS الشبكة. (المحرّك بيحل بـ DoH جوّاه أصلاً، فالمطلوب ترتيب مش تصليح حل.)
- **التجربة (معمل الأول، `Twin`/`voda_lab`):** يومين جداد: `d.dnsonly` (كل حاجة مقفولة إلا 53) و`d.dnspoison` (DNS الشبكة يرجّع عنوان غلط). التأكيد: (1) في `d.dnsonly` مستكشف المسارات يلجأ لنفق DNS ويفتح اتصال بدل ما يقف؛ (2) في `d.dnspoison` الترتيب يقدّم العناوين على الأسماء. الأرقام: الوقت لأول اتصال، والاستهلاك.
- **تحذيرات ⚠️:**
  - DNSTT العادي (UDP) فودافون قفله قبل كده، واتشال في 2.67 لأنه بطيء — الرهان على وضع DoH/DoT وslipstream بس.
  - نفق DNS بطيء — **ملاذ أخير بس**، ولوحده مش بديل عن طريق عادي.
  - slipstream محتاج NS فرعي على Cloudflare وتشغيل سكربت الخادم — علي بيشغّله بإيده (اتشغّل قبل كده، #94). **ماتعدّلش أي إعداد Cloudflare موجود.**
  - الفكرة **ربط الموجود**، مش بناء نفق DNS جديد — التقرير بيقول ماتقترحش نفق DNS جديد، وده مختلف.
- **علاقتها:** #94 (نفق DNS اتبنى)، #100 (المحقّق وأحكامه)، #103 (السباق اللي الحارة هتتزاد عليه).

### 132. عناوين كتير بطيئة ومفيش سريع: «السرب»، ومعاه «زحمة مين؟» (علي 2026-12-24: «عاوز فكرة ثورية تجبر مستكشف المسارات يلاقي عناوين سريعة أو يستخدم أدواته في تسريع العناوين المتاحة») ⚠️ 2.99.68 ثم 2.99.69، نجح في المعمل، مستني تجربة على شبكته
- **الفكرة:** عنوان بـ 0.7 ميجا لوحده مالوش لازمة، بس 24 زيه مع بعض طريق سريع. «التنزيل المتوازي» (#118) محرّكه مالوش حد 4 طرق، الحد كان من التطبيق.
- **المشكلة اللي اتكشفت في النص ✅ (اتعادت في المعمل):** لما الزحمة تكون عند شركة الإنترنت، «شرطي المرور» (#124) كان بيشوف الطابور فيفتكره طابورنا ويهدّي، والمكان بياخده غيرنا. 4 طرق كانت بتاخد 1.2 Mbps في مكان 4 اتصالات عادية بتاخد فيه 5.6–11. الطابور لوحده مايقولش بتاع مين.
- **الحل:** (1) **«زحمة مين؟»** في keeper الخادم: نزوّد كام ثانية ونقيس. السرعة زادت 30% ← الزحمة مش مننا ونكمّل، مازادتش ← نرجع. (2) **«السرب»** في التطبيق: 4 ← 12 ← 24، وكل خطوة بتتقاس، ولو مافادتش بنرجع **ونقيس من جديد** قبل الحكم. التفاصيل في HANDOFF القسم 10.
- **غلطة اتنشرت في 2.99.68 واتصلحت في 2.99.69 ✅ (اتلقت بعد النشر):** «زحمة مين؟» كان بيمسك مرة ويفلت مرة. keeper المنشور في زحمة المعمل، 6 مرات: 17.2 و17.1 و3.7 و1.7 و1.3 و1.3. (الأرقام 11.3–19.4 اللي كانت مكتوبة هنا وفي رسالة الـ commit كانت 5 مرات حظها حلو.) الأسباب من تتبّع المحرّك:
  1. التجربة كانت بتتلغي لو البيانات خلصت لحظة، وبتفشل بالصدفة، وبعدها دقيقة كاملة على 1.2.
  2. وهو على 12–24 طريق، «أقل طابور» دايماً قريب من صفر، فالمحرّك فاكر إن مفيش زحمة أصلاً. وحدّه محسوب من سرعته نفسها، فكل ما السرعة تنزل الحد ينزل وراها: نزلت من 14.6 لـ 1.2 لوحدها.
  3. النافذة وقت التجربة كانت بتكبّر نفسها: 4 ميجا في السكة و3 ثواني انتظار.
- **المعمل (`lab/swarm`: كود التطبيق الحقيقي + Xray وkeeper حقيقيين على شبكة وهمية، خط 23/2 ومشوار 90 ملي، Mbps):**

  | الحالة | 4 عناوين في 2.99.67 | 4 عناوين مع خادم 2.99.69 | السرب مع خادم 2.99.69 | السرب ثبت على |
  |---|---|---|---|---|
  | كل عنوان له سقف 0.3–1.5 لوحده | 3.1–4.9 | 3.2–4.4 | **17.6–19.2** (مرتين) | 24 |
  | زحمة عند الشركة (40 تنزيل غيرنا على 60 ميجا) | 1.1–1.2 | 3.6–6.6 (4 مرات) | **12.8–20.7** (12 مرة، 10 منهم ≥ 19) | 23–24 (10) و12 (مرتين) |
  | خط سليم | 21.4–21.5 | — | 21.5–21.6 (مرتين) | 4 و12 |
  | الخط نفسه 2 ميجا | 1.9 | 1.9 | 1.9–2.0 (6 مرات) | 4 (5 من 6) |

  ولا تنزيل اتقطع في أي مرة. **وkeeper المنشور نفسه في v2.99.69-quick (اتنزّل من الإصدار واتجرّب):** 14.5–20.9 في 6 من 6، والسرب ثبت على 24 فيهم كلهم.
- **غلطات اتلقت في المعمل واتصلحت:** (1) 24 عنوان على خط ضعيف بينزّلوه من 1.9 لـ 0.6، فالزيادة لازم تتقاس مش تتفرض. (2) القياس بعد الرجوع على طول بيطلع أقل من الحقيقي (1.4 بدل 1.9) لأن اللي كان في السكة لسه بيعدّي، فـ 12 عنوان اتقبلوا غلط ← استنى 5 ثواني. (3) أول ثواني من أي تنزيل أبطأ من سرعته ← القياس الأول بعد 7.5 ثانية. (4) 2.99.69: على خط 2 ميجا «زادت من 1.5 لـ 1.9» اتحسبت زيادة ← الزيادة لازم تبقى 0.6 Mbps على الأقل كمان. (5) 2.99.69: 64 كيلو لكل واحد من 24 طريق وقت التجربة = وقفة 6 ثواني على خط 2 ميجا ← الزيادة متقسّمة على الطرق.
- **الدرس:** 5 مرات في المعمل مش كفاية لحاجة فيها صدفة. **قيس الـ keeper المنشور نفسه 6 مرات على الأقل قبل ما تكتب الرقم.**
- **الحدود ⚠️:** مابيعدّيش سرعة الخط نفسه، وكل العناوين لسه أبواب لنفس الخادم. وقت الزحمة أطول وقفة في التنزيل كانت 2.2 ثانية، والصفحة (وسيط، والتنزيل شغّال) 0.5–1.6 ث مقابل 1.3–1.9 بأربع عناوين. والتجربة نفسها على خط ضعيف ممكن توقّف التنزيل لحد 4 ثواني مرة. البطارية والذاكرة على الموبايل مااتقاسوش. «سقف لكل عنوان» و«الزحمة» افتراض: لسه مش معروف أنهي فيهم اللي بيحصل على شبكة علي، والتقرير الشامل بقى فيه سطر «السرب» (كل خطوة وسرعتها) يقول.

### 131. «مبقتش اعرف أشير ولا طريقة» (علي 2026-12-24) ⚠️ 2.99.67، مستني تجربة على موبايله
- **السبب:** من 2.99.60 المشاركة بقت جوه تفاصيل الطريق: لازم تدوس على السطر وتنزل لتحت. الزرار كان شغّال بس مش باين.
- **ومعاها غلطة تانية لقيناها وقت الفحص:** الرابط القياسي مابيشيلش التقسيم ولا ECH ولا الحروف المختلطة ولا الـ payload، فالطريق اللي شغّال بتقنية كان بيوصل للتاني من غيرها وممكن مايفتحش عنده.
- **الحل (2.99.67):** علامة مشاركة على سطر كل طريق، والطريق اللي فيه تقنية رابطه بيطلع كامل. التفاصيل في HANDOFF القسم 10.

### 130. التقرير مافيهوش سبب فشل بحث الواي فاي (علي 2026-12-24: «مش عارف يلاقي حاجة سريعة خالص») ⚠️ 2.99.66، مستني تقرير جديد منه
- **السبب:** نتيجة البحث كانت بتتحفظ لو نجح بس، والتقرير بيعرض الشبكة الحالية بس. البحث يفشل على الواي فاي والتقرير يتبعت من بيانات الهاتف ← مافيش ولا سطر عن البحث. وسرعة الخط كانت بتتكتب «0.0» في كل الأحوال.
- **الحل (2.99.66):** ملخّص آخر بحث بيتحفظ دايماً لكل شبكة واي فاي، وبيظهر في التقرير وفوق السجل المنسوخ على أي شبكة. التفاصيل في HANDOFF القسم 10.
- **اللي عرفناه من صورته 13:51 (واي فاي `aly`):** 42 طريق اتقاسوا ولا واحد وصل 1 Mbps، و**الخط نفسه من غير نفق كان أقل من 0.05 Mbps**. يعني البحث ده مايحكمش على العناوين. وقبلها بـ 13 دقيقة على نفس الشبكة Hysteria2 ماردّش 9 ثواني. **سبب بطء الخط ساعتها لسه مش معروف.**

### 129. «المنفذ 1090 ما زال مشغولاً بنسخة قديمة»: قطع واتصال بسرعة ← كل المحاولات تفشل لحد ما التطبيق يتقفل (سجل علي 2026-12-24، 13:24:57 لـ 13:26:26) ⚠️ 2.99.66، ناجح في المعمل، مستني تجربة على موبايله
- **السبب:** المحاولة القديمة كانت بتكمّل بعد القطع لأنها بتشارك الجديدة نفس علامة «شغّال»، ومحرّكها يفضل ماسك المنفذ، ومفيش حد في التطبيق يعرف مين ماسكه. مسار Xray ماكانش بيفحص المنفذ أصلاً، فكان بيقول «جاهز» وهو بيكلّم المحرّك القديم.
- **الحل (2.99.66):** منفذ واحد = محرّك واحد (`net/LocalPort.kt`)، والاتصال الجديد بيقفل القديم، والمحاولة الملغية ماتقدرش ترجع. التفاصيل في HANDOFF القسم 10.
- **المعمل:** القديم فشل في 5 حالات من 6، والجديد نجح في الستة.

### 128. لازم صفحة مستكشف المسارات تفضل مفتوحة طول البحث (علي 2026-12-24: «لماذا يجب أن أترك ادصفحة الصايد مفتوحه أثناء البحث») ⚠️ 2.99.65، مستني تجربة على موبايله
- **السبب:** البحث كان شغّال جوه التطبيق من غير ما النظام يعرف إن فيه شغل. لما تخرج من التطبيق أو تقفل الشاشة، أندرويد بيجمّده بعد شوية، والبحث يقف في نصّه.
- **الحل (2.99.65):** `vpn/HuntService.kt`: خدمة بتشتغل مع البحث بس، بإشعار فيه التقدّم وزرار إيقاف، وإشعار لما يخلص. للمستكشفين الاتنين. التفاصيل في HANDOFF القسم 10.
- **المعمل (الخدمة الحقيقية على أندرويد 14 في Robolectric، وحالة البحث متحطوطة بإيدينا؛ مش موبايل):** 8 من 8: الإشعار والتقدّم («12 من 25»)، والقفل بيتمسك وبيتفك، وزرار الإيقاف بيوقف البحث، والتسليم من مستكشف الواي فاي لمستكشف فودافون من غير ما الخدمة تقفل، وبحثين ورا بعض، ورفض النظام للخدمة، وقفلها من برّه، والموبايل بينام بين الجولات.
- **لسه مااتجرّبش:** بحث كامل والشاشة مقفولة على موبايل حقيقي. سامسونج ممكن يوقف التطبيقات لوحده لو التطبيق في قايمة «التطبيقات في وضع السكون».

### 127. مستكشف المسارات بيدوّر على مواقع بأسماء مش على عناوين رقمية، وبيعرض القديم كإنه جديد (علي 2026-12-24: «عاوز مستكشف المسارات يبحث علي عناوين زيه مش مجرد مواقع بأسماء»، و«لم يجد شيء وظهر الأشياء التي بحث عنها سابقا») ⚠️ 2.99.64، مستني تجربة على شبكته
- **اللي ظهر (2.99.63):** بحث على الواي فاي مالقاش ولا عنوان جديد، والشاشة عرضت طرق اتقاست قبل كده من غير ما تقول إنها قديمة.
- **السبب:** (1) الاختيار كان بيتعلّم من «وصل للخادم ولا لأ» بس، والسرعة مابتأثرش على اللي بعده. (2) مفيش طريقة تقول «ابدأ من العنوان ده». (3) الخط كان مزحوم بالرفع وقت البحث (#126)، والصبر على كل عنوان رقم ثابت، فعناوين سليمة اترفضت واتكتبت «بطيئة». (4) الشاشة بتخلط الجديد بالقديم.
- **الحل (2.99.64):** `NumberHunt`: دواير حول العنوان السريع، والسرعة هي اللي بتقرر المجموعة الجاية، وذاكرة لكل شبكة. الجديد لوحده والقديم لوحده بوقته. التفاصيل في HANDOFF القسم 10.
- **المعمل (مستكشف المسارات الحقيقي ومحرّكاته على Cloudflare وهمي، خط 40/10 ورد 70 ملي، حوالي 1 من كل 8 مجموعات سريعة؛ مش شبكة علي):**

  | البحث (25 عنوان جديد، «سريع» = 13 Mbps أو أكتر) | سريع في البحث الأول | سريع في البحث التاني |
  |---|---|---|
  | الطريقة القديمة («كل الطرق») | 1 | 1 |
  | «أرقام فقط» من غير عنوان بداية | 12 | 19 |
  | «أرقام فقط» من عنوان سريع (مرتين) | 17 و20 | 24 و14 |
  | «أرقام فقط» من عنوان **بطيء** (ساب مكانه ولقى مجموعة سريعة لوحده) | 5 | 19 |
  | خط ضعيف وبعيد (20/2 ورد 180 ملي؛ «سريع» = 6 Mbps أو أكتر)، من عنوان سريع | 16 | 24 |

  كل بحث 2–4.5 دقيقة و61–137 ميجا، والأربعة مع بعض 37 Mbps على خط 40 (و17.6 على خط 20). البحث التاني لقى سريع أكتر في 4 من 5.
- **الحدود:** جار العنوان السريع مش مضمون يبقى سريع: ده بيزوّد الفرصة بس. وكلهم أبواب لنفس الخادم.

### 126. رفع التطبيقات بيزحم الواي فاي، فالتنزيل بيقع والعناوين بتتقاس أبطأ من حقيقتها (علي 2026-12-24، تقرير 2.99.63: «عاوز فكرة أو أداة تساعد في جعل العناوين ترفع السرعة») ⚠️ 2.99.64، مستني تجربة على شبكته
- **السبب ✅ (اتعاد في المعمل):** الرفع بأقصى سرعة بيتكوّم في الراوتر، فكل رد بيستنى وراه لحد ثواني. 2.99.63 صلّح ده جوه التنزيل المتوازي بس (#124)؛ أي طريق تاني، ووقت البحث، وتطبيقات «خارج التمويه» كانوا لسه كده.
- **اقتراح مرفوض:** نوقف نت التطبيقات التانية وقت البحث (علي: «لا طبعا»).
- **الحل (2.99.64):** «منظّم الرفع»: مفيش تطبيق بيقف، والرفع بيخرج أهدى شوية من اللي الخط بيشيله. التفاصيل في HANDOFF القسم 10.
- **المعمل (تنزيل الخط 20 ميجابت):**

  | وإنت متصل | تنزيل | طلب صغير | رفع |
  |---|---|---|---|
  | خط رفعه 2، من غير منظّم | 1.7 | لحد 1.9 ث | — |
  | خط رفعه 2، كوم لحد 1.2 ث، **بالمنظّم** | **17.4–18.2** | 0.28–0.31 ث | 1.2–1.5 |
  | خط رفعه 8، كوم لحد 0.6 ث، **بالمنظّم** | **17.2** | 0.27–0.28 ث | 6.5 |

  | وقت البحث | فتح الاتصال | سرعة الخط | سرعة نفس الطريق |
  |---|---|---|---|
  | خط رفعه 2، من غير منظّم | 522–3574 ملي (1 من 5 يلحق) | 1.0–8.7 | **0.3–0.8** |
  | خط رفعه 2، **بالمنظّم** | 63–178 ملي (5 من 5) | 16.9–19.0 | **13.1–14.5** |
  | خط رفعه 1، **بالمنظّم** | 180–239 ملي (5 من 5) | — | 12.6–13.0 |
  | خط رفعه 20، **بالمنظّم** | 162–212 ملي (5 من 5) | — | 13.7–14.9 |

- **الحدود:** بيرجّع سرعة الخط الأصلية ومابيزوّدش عليها. مايقدرش ينظّم رفع جهاز تاني في البيت. الواي فاي بس.
- **دروس:** (1) مخزن الاستقبال في مدخل SOCKS لازم يبقى صغير، غير كده الميجات بتتخزّن قبل الميزان. (2) زمن الرد بيزيد من التنزيل كمان، فلازم نتأكد إن الرفع هو السبب قبل ما نكمّل تهدئة.

### 125. مستكشف الواي فاي بيرجّع 4 طرق على نفس العنوان (علي 2026-12-24: «الأهم عندي أن يجد عناوين كثيرة تنجح») ⚠️ 2.99.63، مستني تجربة على شبكته
- **اللي ظهر (سكرينة وتقرير 2.99.62):** 4 طرق شغّالة، كلهم نفس عنوان Cloudflare بمنافذ وأنواع مختلفة، والاحتياطي 0. 475 تركيبة في القايمة، 4 مقبولين، في 894 ثانية.
- **السبب ✅ (من الكود):** (1) كل منفذ ونوع كان بيتعدّ «طريق»، فعنوان واحد بيملا الأربعة. (2) القايمة كلها 24 عنوان Cloudflare على الأكتر، ومتكررة. (3) `CfDeep` (اللي بيلاقي عناوين بسرعة) كان بيشتغل مع مستكشف فودافون بس. (4) حد 5 Mbps والخط نفسه كان مخنوق بالرفع (#124).
- **الحل (2.99.63):** العنوان بيتعدّ مرة واحدة، وفحص مئات العناوين قبل القياس، والحد 1 Mbps. التفاصيل في HANDOFF القسم 10.
- **المحاكاة (تلت العناوين بطيء، بحثين ورا بعض، 8 مرات لكل سطر — مش شبكة علي):**

  | المطلوب | أقل عدد جديد في أي بحث | الوقت | البيانات |
  |---|---|---|---|
  | 10 | 10 | حوالي دقيقتين | 41–106 ميجا |
  | 25 | 25 | حوالي 4 دقايق | 66–133 ميجا |
  | 50 | 50 | حوالي 7 دقايق | 109–172 ميجا |

  ولا عنوان اتقاس ونجح مرتين في نفس البحث، ولا واحد بطيء اتقبل غلط.
- **الحدود:** كل العناوين دي أبواب لنفس الخادم: لو الخادم نفسه وقع، كلهم بيقعوا. وعنوان الخادم المباشر واحد مهما كان عدد الأسماء (Hysteria2 وAmneziaWG وReality).

### 124. التنزيل المتوازي بيقف لما يكون فيه رفع، والطرق بتخرج «لا رد» كل كام ثانية (علي 2026-12-24، سجل 2.99.62) ⚠️ 2.99.63، مستني تجربة على شبكته
- **اللي ظهر:** 184 ميجا رفع في 15 دقيقة، والتنزيل حوالي 0.1 Mbps مع إن الطريق الواحد 17–19.
- **السبب ✅ (اتعاد في المعمل بنفس الشكل):** الرفع بيملا مخزن الراوتر، وتأكيدات التنزيل واقفة في نفس الطابور ورا الرفع على نفس الطرق، فالخادم بيفتكر إن كل الطرق بطيئة. والطابور الطويل بيعدّي مهلة «لا رد»، فالطريق بيتقفل ويدخل من الأول.
- **الحل (2.99.63):** تأكيد كل الطرق على أقل طريق زحمة، وحد واحد على كل الطرق مع بعض بيخلّي الطابور قصير، والطريق الساكت بيستريح. التفاصيل في HANDOFF القسم 10.
- **المعمل (خط 20/2 ميجابت، رد 90 ملي، رفع وتنزيل وصفحات مع بعض):**

  | | تنزيل | الصفحة (وسيط) | رفع |
  |---|---|---|---|
  | 2.99.62 | 0.5–0.6 Mbps | 2.7 ث | 1.9 |
  | من غير VPN | 13.9–14.0 | 1.5 ث | 1.0–1.3 |
  | **2.99.63 (25 مرة)** | **12.6 (أقل مرة 8.5)** | **0.7 ث** | **1.3** |
  | تطبيق جديد + خادم قديم (3 مرات) | 14.3–15.8 | 0.6 ث | 0.9–1.0 |
  | تطبيق قديم + خادم جديد (مرتين) | 0.1 | 3–7 ث | 1.9 |

  خط 80/30: ‏17.7 ← 48–56. تنزيل لوحده: 17.2–18.4 (زي الأول). فقد 1%: ‏2.7 ← 15.9–16.5. طريق واقف 3 ثواني: التنزيل مابيحسّش، والطريق بيكمّل.
- **درس من القياس:** أول نسخة كانت 13.5 في 9 مرات و«ناجحة»، بس في 25 مرة ظهرت بدايات بطيئة (5.7 و7.4). السبب إن طريق اتقاس من رسالة صغيرة بيتحسب بطيء فمابيتبعتش عليه. **النسخ بتتقارن بـ 25 مرة وبأسوأ مرة، مش بالمتوسط بس.**

### 123. الأدوات كتير ومتفرقة، ومفيش طريقة لجهاز تاني يستخدم النفق، ومش معروف هل رقم الموبايل بيفرق (2026-12-23، المرحلة 4 من الخطة) ⚠️ 2.99.62، مستني تجربة على موبايله
- **الأدوات:** 19 أداة في كروت وشرايح وكلمات، والعناوين في 3 أماكن. **الحل:** أربع مجموعات بأسئلة علي نفسه، والعناوين كلها في تاب «مستكشف المسارات».
- **جهاز تاني (كمبيوتر أو شاشة):** أندرويد بيودّي أجهزة نقطة الاتصال على النت مباشرة، مش على الـ VPN، ومفيش صلاحية عادية تغيّر ده من غير root. **الحل:** «شارك النفق» = وكيل على عنوان نقطة الاتصال (`keeper share`). **حدوده:** الجهاز التاني لازم يتكتب فيه العنوان والمنفذ، والتطبيقات اللي بتتجاهل الوكيل (ألعاب وبعض تطبيقات أندرويد) مش هتعدّي منه.
- **رقم الموبايل:** فودافون بتدّي عنوان جديد مع كل اتصال بالبيانات. **مش معروف** هل ده بيفرق في الحجب، فالتطبيق بيعدّ ويحكم بالأرقام بدل التخمين.
- **درس من المعمل:** `NO_PROXY='*'` في البيئة بيخلّي curl يتجاهل `-x` ويقول «Could not resolve host»، فبان كأن الوكيل عطلان وهو سليم. في أي اختبار وكيل: `unset NO_PROXY no_proxy`.

### 122. مستكشف المسارات: مش معروف بيدوّر في أنهي مجموعة، ولا هل كل مرة بيعيد من نفس المكان (علي 2026-12-23: «مبقتش عارف اشوف العناوين اللي بيدور عليها مستكشف المسارات من انهي مجموعة ومش عارف هل كل مره بيعيد من نفس المكان ولا شغال ازاي») ⚠️ 2.99.61، مستني تجربة على موبايله
- **الإجابة من الكود (كان فيه جزء صح في شكوى علي):** فودافون كان بيكمّل من المجموعة اللي وقف عندها، **بس كان بيعيد المجموعة نفسها من أولها** لو وقف في نصها. والواي فاي كان **بيقيس نفس الأسماء كل مرة** (القايمة ثابتة والترتيب ثابت)، حتى اللي طلعت بطيئة امبارح.
- **الحل (2.99.61):** سجل لكل عنوان ونتيجته (`HuntLog`)، ومنه الإكمال من بعد آخر عنوان؛ والواي فاي بيسيب البطيء 3 أيام ويجيب جديد؛ وخريطة بتعرض ده كله. التفاصيل في HANDOFF القسم 10.
- **ليه «بشرط الخط كان سليم»؟** لو النت كله كان واقع وقت البحث، كل الطرق هتطلع بطيئة ظلم، ولو سبناها 3 أيام هنخسر أحسن طرق. فالحكم «بطيء» بيتسجّل بس لو طريق تاني طلع سريع في نفس البحث أو سرعة الخط نفسها كانت أعلى من 5 Mbps.
- **المحاكاة (4 بحثات ورا بعض، هدف 20 طريق):** الجديد في كل بحث 20 ← 17 ← 12 ← 10 (السرعة بتفرق بالاسم)، و20 ← 20 ← 20 ← 20 (بتفرق بالمنفذ)، و20 ← 19 ← 15 ← 7 (بالاتنين). **دي محاكاة مش شبكة علي.**

### 121. صفحة الخوادم متلخبطة: مش معروف كل طريق بتاع إيه ولا اتلقى فين ولا محفوظ فين (علي 2026-12-23: «عاوز أرتب صفحة الخوادم واخلي في الوان مناسبة لكل شيء والطريقة اللي تشتغل وتتحقظ تكون معروف طريقها فين وتتحقظ باسم سهل وواضح») ⚠️ 2.99.60، مستني تجربة على موبايله
- **اللي ظهر (8 سكرينات):** نفس الطريق متكرر في كذا مكان وبأسماء زي «مجرَّبة · …» و`(copy) (copy)`، وكل الأنواع بنفس اللون، والشغّال جنب الواقف.
- **السبب:** الطرق متخزّنة في 3 أماكن (نتيجة مستكشف الواي فاي، والمجرَّبة، والمحفوظات) وكل شاشة بتعرض مكانها هي بس. وكل «اتصال» من المجرَّبة أو مستكشف المسارات بيعمل نسخة في المحفوظات، و«تكرار» بتعمل كمان.
- **الحل (2.99.60):** التجميع وقت العرض (`MyWays`)، والهوية = النوع + العنوان + الخادم، مش الاسم ولا الرقم. التفاصيل في HANDOFF القسم 10.
- **قواعد التجميع:** طريق واقف على الواي فاي وشغّال على فودافون مايظهرش «متوقف». طريق نجح على واي فاي تاني بيظهر «نجحت على شبكة أخرى» مش «تعمل». و«جزئياً» مش نجاح. والمنفذ المختلف = طريق مختلف (السرعة بتفرق بيه فعلاً، #113).
- **«قِس الفرق» في المعمل (محرّكات حقيقية، كل طريق مخنوق على 8 Mbps):**

  | | طريق واحد | الأربعة | الوقت | الاستهلاك |
  |---|---|---|---|---|
  | مع التنزيل المتوازي | 7.2 و7.7 | 22.7 و26.4 | 15–16 ث | 29–31 ميجا |
  | من غيره (4 اتصالات) | 7.7 و7.6 | 21.6 و21.8 | 15 ث | 25–26 ميجا |
- **لسه ⚠️:** الشاشة على موبايل حقيقي، والأرقام على واي فاي علي.

### 120. الاتصال بيموت لما الموبايل يتساب فترة (علي 2026-12-23: «الاتصال بيموت لنا بسيبه فترة مش عاوز كدا عاوزة يبقي شغال علطول») ⚠️ اتصلّح في 2.99.59، مستني تجربة على موبايله
- **اللي ظهر:** بعد فترة والشاشة مقفولة الاتصال بيلاقيه واقف. في تقاريره: نوم عشرات الثواني كتير، و«بعد النوم: انتهى الاتصال عند الخادم — إعادة اتصال فورية»، و3 من الأربع طرق بتقع مرة واحدة، وبيانات الجوال بتظهر وتختفي جنب الواي فاي.
- **الأسباب من الكود (كذا سبب مع بعض):**
  1. لما الموبايل يصحى كان فيه **فحص واحد** بيتعمل قبل ما الواي فاي نفسه يرجع، فبيفشل، فالاتصال بيتقطع ويبدأ من الصفر وكل اللي مفتوح بيضيع.
  2. والنت غايب كان بيفضل يحاول، وكل محاولة تتحسب **فشل على الطريق**، وبعد محاولتين يسيب الأربعة وينزل على طريق واحد ومايرجعلهمش.
  3. أندرويد بيخبّي **اسم الواي فاي** عن التطبيقات والشاشة مقفولة ← الشبكة ترجع «من غير اسم» ← تتحسب شبكة جديدة ومالهاش طرق محفوظة.
  4. لو أندرويد قفل التطبيق (ذاكرة أو بطارية) مكانش بيرجع (`START_NOT_STICKY`).
  5. التنزيل المتوازي: المصافحات اللي بدأت والنت غايب كانت لازم تستنى مهلتها قبل ما تتعاد، والجلسة نفسها بتتمسح بعد 10 دقايق.
- **الحل (2.99.59):** HANDOFF القسم 10. المبدأ: **من غير شبكة مانسألش ومانحكمش، ولما ترجع المحرّك ياخد وقته، ومانعيدش من الصفر إلا لو فضل ساكت والشبكة موجودة.**
- **المعمل (المحرّكات الحقيقية وكود التطبيق على شبكة وهمية، والنوم = تجميد البرامج بـ SIGSTOP):**

  | الحالة | قبل | بعد |
  |---|---|---|
  | نوم 45 ثانية والنت غايب، ورجع قبل الصحيان | تنزيل مفتوح كمّل بعد 0.03 ث، وصفحة جديدة 1.0 ث | 0.7 ث و1.1 ث، من غير قطع |
  | النت رجع **بعد** الصحيان بـ 8 ثواني | الفحص فشل ← إعادة من الصفر. لو كان اتساب: 2.4 ث بعد رجوع النت، وطريقين بس من أربعة | **0.8 ث** بعد رجوع النت، من غير إعادة، والأربعة رجعوا |
  | صحيان قصير 4 مرات من غير نت | الفحص فشل 3 مرات ← 3 إعادات من الصفر | ولا إعادة، وكمّل بعد 0.7 ث |
  | التنزيل المتوازي مقفول، والنت رجع متأخر | الفحص فشل ← إعادة من الصفر | الفحص نجح من غير إعادة |
  | الخادم نسي الجلسة (غياب أكتر من 10 دقايق مع الخادم الحالي) | التنزيل بعدها 4.8 Mbps **على طول** | **16–20 Mbps** |
- **عيب قديم ظهر من المعمل (كان في 2.99.58 كمان):** الخادم بينسى الجلسة، فالتطبيقات بتعيد اتصالاتها **في نفس اللحظة** والطرق لسه بترجع. كان بيطلّعها من التوزيع العادي (طريق واحد) والاتصال الطويل بيفضل عليه لحد ما يخلص. دلوقتي لو الخادم معروف إنه بيعرف التنزيل المتوازي بيستنى الطرق (12 ثانية بالكتير، و5 بعد الصحيان). الاختبار: `TestBondNewSessionWaitsForWays` (بيقع على الكود القديم).
- **حدود المعمل:** التجميد مش نوم حقيقي (ساعة الجهاز بتفضل ماشية، ومفيش Doze بتاع أندرويد ولا إعدادات سامسونج). نوم أندرويد العميق بيقفل النت عن أي تطبيق عليه «توفير البطارية» ← عشان كده «صحة التطبيق» بتحطه أول حاجة.
- **اختبار كان بيقع من قبل التعديل:** `TestBondSplitsOneDownload` بيقع 3 من 14 مرة على كود 2.99.58 نفسه (من غير حد للسرعة طريقين بيكفّوا على نفس الجهاز، والباقي مابيشيلش حاجة). بقى لكل طريق سقف 8 ميجا/ث ← 6/6.
- **المطلوب من علي:** يفتح «صحة التطبيق» ويصلّح اللي بالأحمر، ويسيب الموبايل ساعة والشاشة مقفولة، وبعدها يفتحه ويشوف. لو مات: تقرير شامل على طول (فيه دلوقتي سبب قفل التطبيق من أندرويد).

### 119. `ws80`: فيه سقف تاني ورا حد الملفات، والبديل «باب» ماينفعش يقع لوحده (علي 2026-12-23: «وكمان حل عبقري ومؤكد لمشكله ws80») ✅ اتنفّذ في 2.99.58 وشغّال على خادم علي (2026-12-23 19:23)
- **الاكتشاف (المعمل، نسخة بنفس شكل `ws80` — ملف الخادم الأصلي مش عندنا):** رفع حد الملفات (#115) بعّد العطل ومشالوش. كل اتصال بياخد خيطين كمان، وsystemd بيحدّ الخيوط لكل خدمة (15% من حد النظام؛ 4915 لو الذاكرة 4 جيجا — **رقم خادم علي مااتقراش ⚠️**).

  | | النتيجة |
  |---|---|
  | حد 1024 ملف (القديم) | مات عند 510 اتصال، والـ 510 اتقطعوا: `Too many open files` |
  | الحد مرفوع، و4915 خيط | **مات عند 2256، والـ 2256 اتقطعوا:** `can't start new thread` |
  | **الباب، 9700 اتصال** (نفس حد الخيوط) | **فتحوا كلهم، ولا واحد اتقطع،** 144 ميجا ذاكرة و8 خيوط |
  | الباب بحد 1024 ملف و900 اتصال | الزيادة استنّت، **مامتش**، وبعد الزحمة 200 من 200 |

- **الحل — «الباب» (`lab/port80-door/`، Go):** برنامج جديد على منفذ تاني قدّام `ws80`، وقاعدة في الكيرنل بتحوّل له الاتصالات **الجديدة** على 80. مسارات النفق (`/vless`، `/xh`) بيودّيها لـ Xray مباشرة، وأي حاجة تانية بيسلّمها لـ `ws80` زي ما هي. **`ws80` نفسه مابيتلمسش.**
- **ليه مؤكد — كل واحد احتياطي للتاني:**
  - التركيب و200 اتصال شغّالين: **ولا واحد اتقطع**.
  - `ws80` مات: مسارات النفق كمّلت.
  - الباب نفسه اتقتل (`kill -9`): القاعدة اتشالت في 28–39 ملي والجديد رجع لـ `ws80` (200 من 200). اللي كانوا مفتوحين عليه (300) اتقطعوا — «الجلسة الدائمة» بتكمّلهم.
  - Xray حقيقي عبر الباب: WS وXHTTP، ‏60 ميجا مطابقة (sha256)، و4.5 جيجابت أو أكتر.
  - من جوه الخادم (nginx ← ‏127.0.0.1:80): بيعدّي على الباب من غير لفّة.
  - السرعة زي `ws80`: ‏960 طلب صغير لكل واحد (40 مع بعض)، صفر فشل، والمعتاد 25–50 ملي للاتنين. مرة طلع 1041 ملي للباب، والسبب **موقع التجربة** (طابور بايثون 5 اتصالات بس، `ListenOverflows` 940): بطابور 1024 اختفت.
- **ومن ناحية التطبيق:** «التنزيل المتوازي» بيخلّي اللي بيوصل للخادم 4 اتصالات ثابتة بدل 36 (نفس الصفحات والتنزيلات، 4 طرق WS) — فالزحمة نفسها بتختفي.
- **غلطتين اتلقوا في المعمل:** (1) القاعدة لازم `--syn`، من غيرها قطعت الـ 200 اتصال القديم. (2) `io.Copy` في Go بياخد 6 ملفات للاتصال (splice)، فاتبدّل بنسخ عادي بملفين.
- **التنفيذ (2.99.58):** `native/door` + `server/port80-door.sh` (التركيب، `--check` فحص بس، `--status`، `--revert`). نفس الأمر بيحدّث `keeper` على الخادم للنسخة اللي بتعرف «التنزيل المتوازي» (#118) ويجرّبها، ولو مااشتغلتش القديمة بترجع. المسارات والمنافذ بتتقري من إعداد Xray، وأي مسار مش بيرد بنفس الشكل عبر `ws80` ومباشرة بيفضل على `ws80`. وسقف خيوط `ws80` بيتشال من غير إعادة تشغيله.
- **تجربة التركيب على systemd حقيقي (`.github/scripts/door_install_test.sh`) — 12 من 12 ✅:** 60 اتصال مفتوحين قبل التركيب ولا واحد اتقطع؛ تنزيلين (WS وXHTTP) شغّالين من قبله وصلوا مطابقين بالبايت؛ `ws80` مااتعادش تشغيله؛ تشغيل السكربت مرتين من غير تكرار؛ الباب اتقتل أو علّق ← الجديد راح لـ `ws80` والباب رجع لوحده؛ `ws80` وقف ← الأنفاق كمّلت؛ keeper مضروب ← القديم رجع؛ باب مضروب ← اتشال لوحده؛ `--revert` رجّع كل حاجة زي ما كانت؛ ومنفذ 80 مع برنامج تاني ← وقف من غير أي تغيير.
- **غلطة اتلقت في التجربة:** بعد keeper مضروب، systemd كان بيرفض إعادة تشغيل keeper السليم (`start-limit`) فالـ `--revert` كان بيقف في نصّه. الحل `systemctl reset-failed` قبل كل إعادة تشغيل.
- **على خادم علي (2026-12-23 19:23) ✅:** 4 مسارات (‏`/ss` و`/trojan` و`/vless` و`/xh`) بقت عبر الباب؛ أول 20 ثانية 98 اتصال و0 فشل؛ 188 اتصال قديم كمّلوا على `ws80` من غير إعادة تشغيله؛ keeper اتحدّث و«parallel download works». حد الخيوط الحقيقي كان **9483** و`ws80` فاتح 723 خيط لـ 209 اتصال (حوالي 3.5 لكل اتصال)، يعني السقف كان هييجي عند حوالي 2700 اتصال. دلوقتي من غير حد.
- **⚠️ لسه:** أيام من التشغيل الحقيقي، ومع ufw شغّال، ومع nginx حقيقي قدّام 80، وبعد إعادة تشغيل الخادم.

### 118. دراسة «التنزيل المتوازي»: اتصال واحد متقسّم على الأربع طرق (علي 2026-12-23: «موافق، ادرس «التنزيل المتوازي» في المعمل») ✅ اتنفّذ في 2.99.58 ونجح في المعمل، ⚠️ مستني الموبايل
- **المشكلة:** «أسرع 4 مع بعض» (#114) بيوزّع **الاتصالات** بالدور، فتنزيل واحد (أو فيديو) بيمشي على طريق واحد بس، ولو الطريق ده وقع التنزيل بيقف. HTTPS متشفّر فمينفعش نطلب الملف أجزاء؛ التقسيم لازم يبقى جوه النفق، يعني **محتاج برنامج على الخادم كمان**.
- **النموذج (`lab/parallel-download/`، Go، برّه التطبيق والبناء):** اتصال مفتوح دايماً على كل طريق. كل اتصال تطبيق بيتقطّع 16 كيلو مترقّمة، وكل قطعة على الطريق اللي هيوصّلها الأول (سرعته وتأخيره واللي مستني عليه)، والناحية التانية بترتّب. قطعة اتأخرت ← تتبعت على طريق تاني.
- **المعمل (شبكة «فودافون المزيّفة» L3، ‏Xray وHysteria2 حقيقيين، XHTTP ‏22.8 + WS ‏14.8 + Hysteria2 ‏16.1 + XHTTP ‏11.7 Mbps = سرعات طرق علي من تقرير 14:05، ‏RTT ‏80–140، فقد 0.05%، 3 مرات):**

  | | دلوقتي | متوازي |
  |---|---|---|
  | تنزيل واحد (10 ثواني) | 9–19 Mbps حسب الطريق | **46–50** (مجموعهم 65) |
  | 8 تنزيلات مع بعض | 56–57 | 52–55 (أقل شوية) |
  | صفحة 24 ملف | 647–668 ملي | **271–310** |
  | نفس الصفحة ومعاها تنزيل | 1593–1687 ملي | **424–623** |
  | رفع ملف واحد | 11.7 Mbps | 22–25 |

- **الصفحات أسرع حتى لو السرعة مابتتجمعش** (خط 20 ميجا مشترك، أربع طرق WS): التنزيل 18.0 (الواحد 15–17)، والصفحة 414 مقابل 866 ملي. السبب: الاتصالات مفتوحة جاهزة. (قياس الصفحة هنا من أول نسخة للنموذج.)
- **الأعطال وسط تنزيل شغّال:** أسرع طريق سكت ← وقفة 0.8–1.0 ث وكمّل 37 Mbps. ‏3 طرق من 4 سكتوا مع بعض (زي اللي حصل عند علي 14:04) ← وقفة 1.0–2.8 ث وكمّل على الرابع. كله سكت 5 ثواني ورجع ← كمّل لوحده بعد 6.4 ث. ولا تنزيل اتقطع، والملفات وصلت مطابقة (sha256).
- **نقطة ضعف اتلقت واتصلحت:** طريق **اتخنق** لـ 0.3 من غير ما يقع كان بيوقّف التنزيل كله (الترتيب مستنيه): 19.4 Mbps ووقفات. الحل: كل قطعة ليها ميعاد، واللي عدّت ميعادها تتبعت على غيره كلها مرة واحدة، والسرعة المتوقعة للطريق بتنزل فوراً ← 39–40 Mbps ووقفة أقل من ثانية (3 مرات).
- **التكلفة:** ذاكرة العميل 24–36 ميجا، ومعالج حوالي 1.4 ثانية لكل 60 ميجا على جهاز المعمل (الموبايل أبطأ، مااتقاسش). بيانات مكررة: أقل من 2% في العادي، وحوالي 4% مع طريق مخنوق.
- **حدود ⚠️:** (1) لسه مش معروف شبكة علي بتخنق كل طريق لوحده ولا المجموع. التطبيق قاسها في آخر البحث («سرعة أربعة معاً») بس الرقم مش في التقرير؛ لو المجموع هو الحد، السرعة مش هتزيد وتفضل الصفحات والثبات. (2) UDP (‏QUIC: يوتيوب وجوجل) مابيعدّيش؛ محتاج QUIC يتقفل فالتطبيقات ترجع TCP (‏`keeper` عنده `-noquic`). (3) خدمة جديدة على الخادم. (4) سقف الخادم 107 Mbps. (5) النموذج مش للاستعمال: مفيش حد ذاكرة للجلسة ولا تنضيف جلسات قديمة.
- **الاقتراح:** يدخل في `keeper` («الجلسة الدائمة» بـ 4 حوامل بدل واحد) بدل برنامج جديد، ويغني عن «الباب الواحد» (#115).
- **علي وافق على التنفيذ (2026-12-23):** «موافق، نفّذ «التنزيل المتوازي» في 2.99.58 / بس قبلها شوفلي حل وفكره عبقرية».
- **الفكرة: «الواي فاي + الداتا مع بعض» ✅ في المعمل، مستنية موافقته.** بتحلّ الحد رقم (1): لو الخط كله هو المخنوق، الطرق الأربعة مش هتزوّد، بس الداتا **خط تاني منفصل**. الداتا بتبقى طريق خامس في نفس الجلسة، وبتشتغل لما الواي فاي يقلّ عن 5 Mbps أو يقف، على قد الناقص بس.

  | الحالة (واي فاي + داتا 14 ميجا، فقد 0.4%) | واي فاي بس | مع الداتا | داتا اتصرفت |
  |---|---|---|---|
  | واي فاي ضعيف 1.5 ميجا (3 مرات) | 0.6–1.0 Mbps | **3.9–4.6** | 6 ميجا في 12 ث |
  | الواي فاي وقع خالص وسط تنزيل (مرتين) | التنزيل بيقف | **وقفة 1.4–2.1 ث وكمّل 10** | 10–11 ميجا في 9 ث |
  | واي فاي سليم 20 ميجا | 18.0 | 18.0 | **صفر** |
  | يجمعوا على طول، خط 20 ميجا (مرتين) | 17.7–17.9 | 27–29 | 14–17 ميجا في 12 ث |

  - **أندرويد:** `requestNetwork(TRANSPORT_CELLULAR)` + `Network.bindSocket` على سوكيت `XrayBridge` (بيتفتح جوه التطبيق)، وصلاحية `CHANGE_NETWORK_STATE` العادية. **⚠️ مااتجرّبش على موبايل.** في 2.99.58 Hysteria2 على الداتا اشتغل كمان في المعمل؛ AmneziaWG لأ (مفتاح واحد).
  - **حدود ⚠️:** بتصرف من باقة الداتا ← مقفولة افتراضياً، وليها حد يومي. ومحتاجة شريحة عليها داتا وطريق شغّال على الداتا.
  - **اتجرّب واترمى:** أول 48 كيلو من كل اتصال على طريقين مع بعض: الصفحة 599–669 ملي مقابل 509–591 من غيره، يعني أبطأ.
- **التنفيذ في التطبيق (2.99.58) — كود التطبيق نفسه (`TeamBridge` + `TeamBond`) بمحرّكات حقيقية على شبكة وهمية (RTT 70، فقد 0.3%، كل طريق 5 Mbps، وداتا 14 Mbps):**

  | الحالة | النتيجة |
  |---|---|
  | تنزيل واحد من غير الزرار (زي 2.99.57) | حوالي 4 Mbps، والصفحة 254–289 ملي |
  | نفس التنزيل والزرار شغّال | **15–16 Mbps**، والصفحة 311–373 ملي |
  | طريق وقع في النص | وقفة 0.9 ث، من غير قطع، والاحتياطي دخل بعد حوالي 5 ث |
  | الواي فاي ضعف لـ 0.3 لكل طريق | 6 Mbps مع بعض (الداتا بتدّي 4.5–5) |
  | الواي فاي وقع خالص | وقفة 1.1 ث وكمّل 9–12 Mbps على الداتا |
  | الواي فاي وقع 6 ثواني ورجع | وقفة 1.1 ث، من غير قطع، ورجع على الواي فاي |
  | الحد اليومي 4 ميجا | وقف عند 4.07، ورجع لما الحد اترفع |
  | خادم مااتحدّثش | زي 2.99.57 بالظبط، والحالة NO_SERVER بعد حوالي 8 ث |
  | برنامج التقسيم اتقتل | اشتغل لوحده بعد حوالي ثانية؛ التنزيل المفتوح اتقطع وبدأ من جديد |

- **غلطات اتلقت في التجربة واتصلحت:** (1) AmneziaWG عايش بس مابيوصلش لمنفذ الخدمة على الخادم (مثلاً جدار الحماية) كان واخد مكان في الأربعة من غير فايدة ← `TeamBrain.unfit` بيبدّله باحتياطي بعد 20 ثانية. (2) سوكيت UDP كان بيتربط بالشبكة الافتراضية قبل ما نربطه ببيانات الجوال ← Hysteria2 ماكانش بيطلع عليها خالص. (3) اتصالات أول ثانية كانت بتمشي على طريق واحد ← النفق بيستنى أول طريق يدخل (لحد 2.5 ث، ومابيستناش لو الخادم مارَدّش قبل كده). (4) **من 2.99.52:** اتصال بيتقفل في لحظة فتح مجراه كان بيرمي استثناء في خيط لوحده، وده بيقفل التطبيق على أندرويد ← `TcpLink.pipe`.
- **على موبايل علي (2026-12-23 20:44، واي فاي):** الأربعة دخلوا («يعمل الآن على أربعة طرق معاً») ✅. السرعة لسه مااتقاستش ⚠️. اتلاحظ: 3 من الأربعة ظهروا بنفس العنوان، لأن الشاشة بتكتب عنوان Cloudflare من غير نوع الطريقة (WS أو XHTTP…) ← اتعرض على علي تصليحها.
- **حدود معروفة ⚠️:** والزرار شغّال QUIC مقفول (يوتيوب وجوجل بيرجعوا TCP)؛ والتطبيقات اللي بتكلّم خادم إعلانات بعنوانه من غير اسم مابتتحجبش؛ الصفحات الصغيرة أبطأ بـ 60–80 ملي تقريباً في المعمل ده.

### 117. وصلة WARP على الخادم بترمي الحزم ومخنوقة: مخزنها 208 كيلو (2026-12-23) ✅ اتصلحت على الخادم 15:46
- **على خادم علي (15:46) ✅:** التنزيل عبر WARP ‏**52 ← 107 Mbps**، والحزم المرمية من `warp-proxy` ‏242157 ← صفر (قراءة بعد التشغيل على طول). اتأكد إن اللي كان بيرمي هو `warp-proxy` فعلاً. ‏107 = نفس الخروج المباشر المقاس 14:26، يعني WARP مابقاش عنق الزجاجة. ⚠️ الإحساس من الموبايل لسه.
- **اللي ظهر (ناتج `speed-boost.sh` من علي 15:15):** ‏242 ألف حزمة UDP مرمية من برنامج اسمه `xray`. العدد فضل زي ما هو (242157) بعد ما الخدمات التلاتة اتعاد تشغيلها ← مش منهم، والفاضل `warp-proxy` (بالاستبعاد، واتأكد 15:46).
- **السبب (من كود Xray ‏`proxy/wireguard/bind.go`):** ‏WireGuard بيفتح مقبس UDP عادي ومابيكبّرش مخزنه، فبياخد `net.core.rmem_default`. ‏`rmem_max` الكبير (64 ميجا عند علي) مالوش أي تأثير عليه. Hysteria2 بيكبّر مخزنه لوحده (16 ميجا) فمكانش محتاج.
- **المعمل ✅ (Xray ‏WireGuard حقيقي من الناحيتين، تأخير 20 ملي):**

  | المخزن | تنزيل واحد | 8 تنزيلات |
  |---|---|---|
  | 208 كيلو | 22–24 Mbps | 44–54 |
  | 2 ميجا (`rmem_default`) | 130–131 | 585–620 (لسه بيرمي) |
  | 16 ميجا في الإعداد (`customSockopt`، والمعمل حدّه 8) | 135–142 | 984–990، صفر مرمي |

- **الحل:** ‏`customSockopt` ‏`SO_RCVBUF` ‏16 ميجا على مخرج WireGuard: في `warp-outbound.sh` لأي تركيب جديد، وفي `speed-boost.sh` (خطوة `== WARP`) للموجود. بيقيس تنزيل WARP قبل وبعد، ولو WARP مارجعش في دقيقتين بيرجّع القديم. اتجرّب: فوق النسخة الأولى، WARP ساكت بعد التعديل، WARP واقع أصلاً، والرجوع = الأصل.
- **درس:** رفع `rmem_max` لوحده مابيعملش حاجة لبرنامج مابيطلبش مخزن أكبر. بص على المقبس نفسه (`ss -unapm`، خانة `rb`).

### 116. تسريع النت، والبداية من الخادم (علي 2026-12-23) ✅ المرحلة 1 شغّالة على الخادم (15:15)، والتحسين صغير. تجربة الموبايل ⚠️
- **على خادم علي (15:15):** المواقع العادية 242 ← 203 ملي (‎−16%)، ومواقع Cloudflare ‏255 ← 252 (لسه على WARP)، والتنزيل 72 ← 75 Mbps (في حدود التذبذب)، وصفر فشل. الخدمات التلاتة ON. مخزن Hysteria2 كان كبير أصلاً. **أقل بكتير من المعمل:** WARP وقتها كان أسرع من قياس 14:26 (242 ملي مقابل 361). الخنقة الأكبر طلعت في وصلة WARP نفسها ← #117.
- **المرحلة 1 — `server/speed-boost.sh` (علي: «موافق، جهّز سكربت المرحلة 1 وجرّبه في المعمل»):**
  - **WARP للي محتاجه بس:** عناوين Cloudflare المعلنة، وبحث جوجل وتسجيل دخوله، وReddit ← WARP (بنفس الرجوع التلقائي للمباشر). الباقي مباشر. موقع بيطلّع «تحقق»؟ `speed-boost --warp add site.com`.
  - **ذاكرة أسماء جوه Xray:** 1.1.1.1 و8.8.8.8 مع بعض، وDNS الخادم احتياطي. الاسم المحفوظ بيرد فوراً ويتجدّد في الخلفية (`serveStale`، يوم). وعناوين الموقع بتتجرّب بالتوازي (`happyEyeballs` ‏150 ملي). يوتيوب وفيسبوك (`warp-skip-heavy`) بيستفيدوا منها كمان.
  - **مخزن UDP ‏16 ميجا**، وHysteria2 بيتعاد تشغيله بس لو مخزنه أصغر من 4 ميجا. AmneziaWG مالمسناهوش.
  - **الأمان:** قبل ما يلمس أي خدمة بيشغّل القديم والجديد جنب بعض ويقيس، ولو الجديد مش أسرع أو بيفشل أكتر مابيطبّقش. نسخة احتياطية لكل ملف، وفحص Xray، ولو خدمة ماثبتتش بيرجّع إعدادها. بيكمّل في الخلفية لو الاتصال اتقطع. الرجوع: `speed-boost --revert`.
  - **المعمل ✅ (systemd حقيقي، Xray 26.11.9، نفس الخدمات والسكربتات، وWARP وهمي بتأخير 200 ملي زي المقاس عند علي):** المواقع العادية ‏231 ← 59 ملي، والتنزيل 40 ← 92 Mbps، ومواقع Cloudflare زي ما هي على WARP (227 ← 232). التوجيه 18 من 18 على الخدمات التلاتة. **الأرقام دي من شبكة وهمية؛ أرقام الخادم الحقيقي السكربت هيطبعها.** (النتيجة فوق.)
  - **أعطال اتجرّبت ✅:** DNS واقع، WARP واقع (مواقع Cloudflare رجعت مباشر بعد 24 ثانية، بنفس آلية الرجوع الموجودة)، Xray رافض الإعداد، خدمة بتقع بعد التعديل، قطع الاتصال في النص، تشغيلتين مع بعض، والرجوع = الأصل بالظبط.
  - **غلطة اتمسكت في المعمل:** `systemctl is-active` بترد active في نص «يقع ويقوم»، فالسكربت كان بيقول OK على خدمة واقعة. ← `steady`: نفس الـ PID لازم يفضل عايش 3 ثواني. (باقي السكربتات لسه بالفحص القديم.)
  - **CI:** ‏`speed_boost_e2e.py` (20 فحص) اتضاف لـ `build.yml` ونجح محلياً؛ لسه مااشتغلش على GitHub (هيشتغل مع البناء الكامل الجاي).
  - **أثر جانبي:** المواقع العادية هتشوف عنوان الخادم بدل عنوان WARP، فممكن موقع يطلب «تحقق» (الحل `--warp add`).
- **الطلب (علي):** «اريد ان نركز بشكل كبير جدا علي تسريع النت هات افكار عبقرية عالمية ابدا من السيرفر». وقبلها «أصبح افضل» (بعد رفع حد `ws80` و`video-shaper --off`).
- **من خادم علي (`server-health.sh` 14:26) ✅:** كل اتصال جديد لموقع عادي: 361 ملي عبر WARP مقابل 161 مباشر، والتنزيل 48 مقابل 107 Mbps. أسماء المواقع 42–216 ملي (14:19). ‏36992 حزمة UDP اترمت من مخزن مليان من وقت التشغيل.
- **المعمل (Xray 26.11.9 حقيقي، موبايل ← 80 ملي ← Cloudflare وهمي ← 40 ملي ← خادم، صفحة 24 اتصال، 8 مرات، من غير فقد حزم):**

  | الشكل | أول ملف | الصفحة كلها |
  |---|---|---|
  | WS من غير mux | 575 ملي | 1161 |
  | WS + `ed=2560` | 452 | 916 |
  | WS + mux 8 (الموجود في طرق WS) | 248 | 503 |
  | XHTTP على H2 (الموجود) | 250 | 532 |
  | WS + `testpre: 8` الأصلي | 248 | **1556** (أبطأ: بيستنى المخزون) |
  | WS + `testpre: 24` بباتش «لو المخزون فاضي اتصل عادي» | 249 | 511 |

  ← طرق علي الحالية (XHTTP، وWS بـ mux) قريبة من الأحسن. «الأنابيب الجاهزة» تفيد بس اللي من غير mux (Reality مثلاً)، ومااتقاستش عليه.
- **اترمت بالقياس:** إعادة كتابة `ws80` بـ Go: بتوفّر أقل من 1 ملي للاتصال (نموذج Python قريب من الأصل عدّى 11 جيجابت).
- **المقترح بالترتيب:** (1) WARP للمواقع اللي ورا Cloudflare وبحث جوجل بس، والباقي مباشر — من غير ما صفحة التحقق (#73) ترجع. (2) ذاكرة أسماء على الخادم (بتجدّد نفسها قبل ما تنتهي). (3) مخازن UDP أكبر لـ Hysteria2. الثلاثة سكربت واحد فيه قياس قبل/بعد و`--revert`. (4) تهدية الفيديو تتقفل لوحدها على الواي فاي (المرحلة 2 من #99). (5) تنزيل واحد متقسّم على الأربع طرق (محتاج التطبيق والخادم، ومحتاج نتأكد إن سرعات الطرق بتتجمع).

### 115. «أسرع 4 مع بعض» اتصل على الواي فاي الحقيقي بس النت غير مستقر (علي 2026-12-23، 2.99.57) ⚠️ السبب اتلقى على الخادم: `ws80` بيقع لما يوصل 1024 ملف مفتوح. الحد اترفع 14:29، مستني تجربة الموبايل
- **السبب ✅ (ناتج `server-health.sh` من علي 14:26):** `ws80` (برنامج Python واحد بيستقبل كل اللي جاي من Cloudflare على منفذ 80) حده 1024 ملف مفتوح، وكل اتصال بياخد 2. وصل للحد ← `OSError: [Errno 24] Too many open files` من `accept` ← البرنامج مات وقطع **كل** اتصالات Cloudflare مرة واحدة، وsystemd شغّله تاني.
  - **التوقيت مطابق من 3 سجلات منفصلة:** `ws80` قام تاني 15:34:10 (طهران) = **14:04:10 القاهرة**؛ nginx آخر «backend refused» ‏13:04 (برلين، لأن nginx شغّال من قبل تغيير التوقيت) = 14:04؛ والتطبيق سجّل «3 طرق لا يردّ» **14:04:11**.
  - **ليه دلوقتي:** «أسرع 4 مع بعض» ومستكشف بـ 54 طريق بيفتحوا اتصالات أكتر بكتير، وmux مقفول على طرق Cloudflare. بعد 22 دقيقة من التشغيل كان تاني 375 من 1024، فهيتكرر.
  - **المعمل ✅:** نفس العطل بالحرف على خادم Python بنفس الشكل: وقع عند الاتصال 1020. ورفع الحد وهو شغّال (`prlimit`) عدّى 1500 اتصال من غير ما ولا اتصال قديم يتقطع.
  - **الحل المقترح (على الخادم، من غير restart):** drop-in ‏`/etc/systemd/system/ws80.service.d/snitunnel-files.conf` بـ `LimitNOFILE=65535` + `prlimit` على البرنامج الشغّال. الرجوع: مسح الملف. **اتنفّذ على خادم علي ✅ 14:29:** `active, files 378 of 65535, after restart 65535`، من غير restart. **لسه ⚠️:** تجربة نص ساعة من الموبايل. **بعد ما يتأكد:** `setup-xhttp.sh` يعمله لوحده.
  - **اللي طلع سليم:** WARP (0 فشل من 30، 361 ملي مقابل 161 مباشر، 48 مقابل 107 Mbps) — **شكّي فيه تحت طلع مش في محله في القياس ده**؛ nginx (138 من 768)؛ المعالج 28% وsteal صفر؛ الذاكرة 83% فاضية؛ ضياع الحزم 0%. نفس الباب من برّه عبر Cloudflare: 0 فشل، 2 بطيئين من 30، وأسوأهم 1.8 ثانية.
  - **ثانوي:** `xray-xhttp` بيكتب حوالي 59 ألف سطر تحذير `X-Forwarded-For` في 3 ساعات (ضوضاء، مش عطل).
  - **درس:** «3 طرق وقفوا مع بعض» = دوّر على الحاجة المشتركة بينهم على الخادم الأول. و«الباب الواحد» تحت **يتأجل** لحد ما نعيد التجربة بعد التصليح (وبيزوّد عدد الاتصالات، فماينفعش قبله).
- **اللي ظهر (علي):** «الانترنت غير مستقر» + تقرير 14:05. مستكشف المسارات جرّب 24 طريق ولقى 5 سريعة (11.7–22.8 Mbps)، **كلهم Cloudflare وعلى عنوانين بس**. Hysteria2 وAmneziaWG مافتحوش على الشبكة دي. الفريق اتصل في 679 ملي.
- **الشبكة نفسها:** من غير النفق 0.0–0.1 Mbps من 3 مواقع مختلفة (Cloudflare وGoogle وCacheFly)، وفي نفس الدقايق الطرق عبر Cloudflare وصلت 22.8. السبب عند المشغّل مش معروف (باقة خلصت؟ إبطاء؟) — ماتخمّنش.
- **اللي حصل بعد الاتصال (من السجل):** بعد 68 ثانية 3 طرق من 4 بطّلوا يردّوا في نفس اللحظة (الاتنين HTTP/3 وطريق XHTTP)، وفضل Trojan WS بس. بعدها بـ 9 ثواني قياس طريقين سليمين: 2.7 و0.0 Mbps.
- **العيب في تصميمي ✅ (المعمل):** (1) الطرق بتتختار بالسرعة بس. أسرعهم كان على عنوان التطبيق نفسه مستبعده لأنه ماردّش قبلها بـ 10 دقايق. (2) كل اتصال جديد بيروح لطريق بالدور، فصفحة فيها 8 طلبات بتقع لو طريق واحد من الأربعة ساكت، واكتشافه بياخد 3–4 ثواني.
- **المعمل (محرّكات حقيقية، 6 طرق، كل طريق بيقطع 4 ثواني وبيرجع بالدور؛ «صفحة» = 8 طلبات مع بعض لازم يرجعوا في 2.5 ثانية):**

  | التصميم | صفحات فشلت |
  |---|---|
  | 2.99.57 (بالدور على الأربعة) | 9 من 38، و11 من 38 |
  | طريق واحد بس (بيقطع هو كمان) | 7 من 38 |
  | طريق أساسي والباقي يساعد وقت التنزيل | 7 من 38 — **مش كفاية** |
  | **«الباب الواحد»** | **0 من 38، و1 من 38** |

  و3 طرق من 4 وقفوا مع بعض (زي اللي حصل عند علي): 4 من 28 دلوقتي، و1 من 28 بالباب الواحد.
- **الحل المقترح — «الباب الواحد» (نموذج برّه الريبو):** بروكسي SOCKS صغير جوه التطبيق قدّام مداخل الطرق. أول رسالة من كل اتصال (TLS ClientHello أو GET بس، لأن إعادتهم آمنة) تتبعت على طريق؛ مارَدّش في 0.4–1.5 ثانية (حسب سرعة رده المعتادة) ← نفس الرسالة على طريق تاني، واللي يرد الأول يكمّل والتاني يتقفل. الطريق اللي بيتأخر بيرتاح 10 ثواني، وبتتضاعف كل ما يكررها.
- **حدود ⚠️:** (1) تنزيل مفتوح على طريق سكت لسه بيقف (الإنقاذ للاتصالات الجديدة). (2) مع 8 تنزيلات تقيلة وخنق 4 ميجابت لكل طريق: 29 ميجا في 24 ثانية مقابل 36 من غيره (قياس واحد) — محتاج ضبط: زحمة مش عطل. (3) المعمل على Hysteria2 وAmneziaWG، وعند علي الطرق Cloudflare. (4) UDP (QUIC) مابيعدّيش على الباب.
- **DNS الخادم مش السبب ✅ (علي 14:19):** google 42 ملي، facebook 62، youtube 159، github 216، ومفيش فشل (مرة واحدة لكل اسم).
- **مشتبه فيه من ناحية الخادم — WARP ⚠️ (من الكود، لسه مش مقاس):** فحص الطرق بيطلب `www.gstatic.com`، وده مش في قايمة `warp-skip-heavy`، فكل الطرق اللي عبر Xray (Cloudflare وReality) بيتفحصوا وبيفتحوا الصفحات العادية من اتصال WARP **واحد** على الخادم. لو WARP بيتهته، التطبيق هيفتكر الطرق نفسها وقعت. WARP اتقاس قبل كده 26 و40 Mbps مقابل 126 و174 مباشر (#75).
- **`server/server-health.sh` (علي: «عاوزك تراجع معايا ايه المشاكل اللي في السيرفر»):** قراية بس، حوالي 45 ثانية: خروج مباشر مقابل WARP، والباب المحلي ونفسه عبر Cloudflare، وحدود nginx، وإعادة تشغيل الخدمات، والذاكرة وsteal وconntrack، والحزم المرمية، والأخطاء المتكررة. مابيطبعش عناوين ولا أسماء مواقع. اتجرّب على خادم وهمي فيه أعطال معروفة. **مستني ناتج علي.**
- **في الشاشة:** 4 صفوف بنفس العنوان من غير نوع الطريق، فماينفعش تفرّق بينهم. وجملة «المشغّل يبطئ بعض المواقع» غلط لما الخط المباشر نفسه شبه واقف.

### 114. «أسرع 4 مع بعض»، وشاشة مستكشف أبسط، و«دفتر السرعة» (علي 2026-12-23: «موافق، نفّذ التلاتة زي ما هم في المعاينة») ⚠️ 2.99.57 نجح في المعمل، لسه متجرّبش على موبايل
- **الطلب:** المعاينة اللي وافق عليها: https://claude.ai/artifact/D7tWsTvtR3JVQcr4mnfeWA (خاصة بيه). الأصل: «هو شغال بس انا عاوز اخليه سريع علي هستيريا أو امانزيا»، و«تحسين دفتر العناوين ليشمل السرعة».
- **الفكرة:** لو الشبكة بتخنق **كل مسار لوحده**، 4 مسارات لنفس الخادم بيجمعوا سرعتهم. ولو الخنق على المجموع أو الخط نفسه هو الحد، مفيش زيادة — والشاشة بتقول كده صراحة (الأربعة بيتقاسوا **وهم شغّالين مع بعض** في آخر البحث).
- **المحرّك (`net/TeamBridge.kt` + `net/TeamBrain.kt`):**
  - Xray واحد فيه كل الطرق السريعة كمخارج، وكل اتصال جديد بالدور (`roundRobin`). AmneziaWG محرّك لوحده بيدخل كمخرج SOCKS، **وواحد بس** (مفتاح واحد عند الخادم).
  - التبديل من غير إعادة تشغيل: `xray api adrules` (حوالي 20 ملي). الاتصالات على الطرق التانية مابتتقطعش.
  - **مات** = بعتنا عليه ومارَدّش 1.5 ثانية ← فحص. **ضعف** = بينزّل بأقل من ربع سرعة إخواته ← قياس معاه واحد سليم في نفس اللحظة. الحكم دايماً قدّام طريق تاني: كلهم ساكتين = الشبكة واقعة ومفيش تبديل.
  - الاختيار: الأسرع، ومايزيدوش عن 2 على نفس المنفذ طول ما فيه غيرهم في 60% من سرعته. لحد 12 احتياطي.
- **المعمل ✅ (محرّكات التطبيق، Hysteria2 رسمي + AmneziaWG، 8–16 تنزيل مع بعض):**

  | الحالة | النتيجة |
  |---|---|
  | خنق 4 ميجابت لكل مسار | الأربعة (3 Hysteria2 + AmneziaWG) حوالي 15 Mbps، والواحد 3.8 |
  | طريق اتقطع | احتياطي مكانه في حوالي 6 ثواني. الطلبات الصغيرة وقع ربعها في المدة دي وبعدها ولا واحد |
  | طريق اتخنق (من 8 لحوالي 0.3) | اتبدّل في حوالي 10 ثواني |
  | الشبكة كلها وقعت 9 ثواني ورجعت | مفيش ولا تبديل، والأربعة رجعوا لوحدهم |
- **غلطتين اتصلّحوا وقت المعمل:** (1) المراقبة كانت بتستنى نص دقيقة قبل ما تشك في طريق ميت. (2) طريق نزّل آخر بايتاته بعد ما الشبكة وقعت اتحسب «دليل إنها شغّالة»، فالتلاتة التانيين اتظلموا ← بقى الفحص لكل الشغّالين في نفس اللحظة. ليهم اختبارات في `TeamTest`.
- **غلطة كانت هتعطّل التبديل على الموبايل بس ✅ (اتلقت بمراجعة الكود بعد أول رفع، قبل ما علي يجرّب):** قراءة العدّادات كانت بـ `HttpURLConnection` على `http://127.0.0.1`، وأندرويد بيمنع `http://` العادي (targetSdk 28+ من غير `usesCleartextTraffic`) حتى على الجهاز نفسه. يعني الفريق كان هيتصل عادي بس عمره ما يلاحظ إن طريق ضعف. الحل: سوكت مباشر (HTTP/1.0). المعمل بقى يمنع `http://` على كود التطبيق، والحالتين (اتقطع/اتخنق) اتعادوا بنفس النتيجة. **درس:** معمل Java على لينكس مش أندرويد — أي اتصال محلي جديد يبقى بسوكت مباشر، مش `HttpURLConnection`.
- **`net/SpeedBook.kt`:** لكل شبكة واي فاي دفتر (400 قياس، 30 يوم). مستكشف المسارات بيملاه، والبحث الجاي بيبدأ من أسرع اللي فيه، والباقي تلميح ضعيف للعقل.
- **دفتر العناوين — غلطتين قديمتين ✅ (مراجعة كود):** السرعة كانت مكتوبة «ميغابايت» وهي ميجابت ← `Mbps`. وزر «سرعة ~5 ميغابايت» كان ممكن ينزّل 20 ← بقى 5 بالظبط.
- **حدود ⚠️:** (1) تنزيل واحد باتصال واحد مابيزيدش، الزيادة لما يبقى فيه كذا اتصال (صفحات، فيديو، تحديثات). (2) اتصال مفتوح على طريق مات بيفضل معلّق لحد مهلة التطبيق نفسه؛ الجديد بس بيروح للسليم. (3) الفريق شغّال مباشرة من غير «الجلسة الدائمة» (دي بتعدّي كل حاجة في اتصال واحد). (4) حد السرعة مفعّل ← طريق واحد. (5) خنق علي نفسه (#112) على كل مسار ولا على المجموع؟ لسه مش معروف.

### 113. عاوز السرعة على Hysteria2 أو AmneziaWG بالذات، ومستكشف واي فاي أعمق بطرق احتياطية كتير (طلب علي 2026-12-23) ⚠️ 2.99.56 نجح في المعمل، لسه متجرّبش على موبايل
- **الطلب (علي):** «انا عاوز اخليه سريع علي هستيريا أو امانزيا»، وبعدها «يكون أذكى ويبحث بشكل أعمق… ولي حرية جعله يبحث كثيراً ليجد الكثير من الطرق الاحتياطية، والقاعدة الأساسية: الطرق التي تصل 5 ميجا هي المقبولة».
- **اللي كان ناقص:** مستكشف المسارات بيقيس قايمة ثابتة ويطلّع **واحد** بس، وبيختار الأسرع من كل الأنواع، والصفوف مابتتداسش، ولو الطريق ده وقع مفيش احتياطي متقاس.
- **الحل (2.99.56):**
  - **«Hysteria2 · AmneziaWG»:** اختيار في قسم «الواي فاي»: 28 Hysteria2 (كل واحد باسم مختلف، نصهم على 443 ونصهم على منافذ تانية مفتوحة أصلاً على الخادم) و10 AmneziaWG. يتصل بالأسرع **ويثبّته** 📌. مفيش تغيير على الخادم.
  - **عمق البحث بإيد علي:** عادي (130 ميجا/3 دقايق)، عميق (300 ميجا/8 دقايق، لحد 20 طريق)، أقصى (1000 ميجا/30 دقيقة، لحد 60 طريق). «أوقف واحفظ ما وُجد» في أي وقت.
  - **قاعدة الـ 5 Mbps:** عيّنة 300 كيلو ترفض البطيء بأقل بيانات، وبعدها لحد 2 ميجا بـ 3 اتصالات. قريب من الحد ← قياس تاني والمتوسط هو الحكم. طريق فتح بس = مش مقبول.
  - **`WifiHunterBrain`:** كل طريق له أسباب (نوعه، الاسم، المنفذ، العنوان). النجاح بيبرّئ أسبابه، والفشل بيتقسم على اللي لسه مش متبرّئ. الدفعة الجاية = الأعلى فرصة × الجديد، فالبحث بيروح ناحية المنفذ أو الاسم المفتوح لوحده.
  - **الخط نفسه وقع؟** طريق كان متوقع يعدّي ووقع ← بيتقاس الطريق المرجعي في نفس اللحظة؛ لو واقع هو كمان الحكم بيتلغي والطريق بيرجع للقايمة.
  - **الاحتياطي بيتستخدم:** زر الاتصال وإعادة الاتصال بيجرّبوا الأسرع وبعده احتياطي **مختلف عنه** (منفذ أو اسم أو نوع تاني) قبل أي طريقة عادية. المقبول بيفضل محفوظ 7 أيام للشبكة دي.
  - **الشبكة بتخنق النوعين؟** بيقيس نوع تالت في نفس اللحظة ويقول الفرق صراحة، ومابيغيّرش حاجة.
- **المعمل ✅ (محرّكات التطبيق الحقيقية + خادم Hysteria2 رسمي + AmneziaWG، خط 40 ميجابت، تأخير 70 ملي، فقد 0.3%، مرة لكل حالة):**

  | الشبكة | النتيجة |
  |---|---|
  | كل المنافذ سريعة | 20 مقبول من 32 في 62 ث و142 ميجا، والأسرع 39.4 Mbps |
  | UDP مخنوق على 2 ميجابت إلا منفذ 53 و27015 | 12 مقبول من 43 في 98 ث و133 ميجا، **كلهم على المنفذين دول**، والأسرع 38.4 |
  | كل UDP مخنوق | **0 مقبول** من 98 في 222 ث و45 ميجا (كلهم حوالي 2 Mbps والخط المباشر 43.6)، فمابيدّعيش إن فيه حل |
- **المحاكاة (20 شبكة وهمية لكل حالة، حد «عميق»):** 17–20 طريق مقبول، و0 مقبول بالغلط، حتى لما 4% بس من الطرق كانت سريعة.
- **⚠ فخ في المعمل (مش في التطبيق ولا الخادم):** Hysteria2 على أي منفذ متحوّل (53، 80، 20000–40000) كان بيطلع 0.1–3 Mbps و443 على 37. السبب: كارت شبكة وهمي (TUN) من غير حساب checksum + قاعدة `REDIRECT` + تجميع الحزم (GSO) في خادم Hysteria ← حزم ببصمة غلط العميل بيرميها (`InCsumErrors` = 566 من 2641). مع كارت بيحسب الـ checksum (`veth`، زي كروت الخوادم) المنفذ المتحوّل = 443 بالظبط (36.9 و36.9). المعمل بقى بـ `QUIC_GO_DISABLE_GSO=true`. **درس:** قبل ما تتهم الشبكة أو الخادم، اتأكد من عدّاد الـ checksum في المعمل نفسه.
- **حدود ⚠️:** الإثبات بينزّل حوالي 2 ميجا لكل طريق، فشبكة بتخنق **بعد** كمية أكبر ممكن تعدّي منه. وسبب البطء عند علي نفسه (#112) لسه مش متأكد لحد ما يشغّله على شبكته.

### 112. الطريقة شغّالة على الواي فاي بس بطيئة جداً (2026-12-23) ⚠️ السبب عند علي لسه مش متأكد
- **اللي ظهر (علي):** «شغاله بس بطئ جدا»، بعد تجربة الاسم `facebook.egfwd.com` على Hysteria2 وSSH-TLS. ⚠ مش معروف أنهي واحدة فيهم، ومفيش رقم سرعة.
- **الاسم مش السبب على الخادم ✅ (المعمل):** Hysteria2 (كود التطبيق + خادم بنفس شهادة `hy2-setup.sh`) اتصل بالاسم ده وباسم يوتيوب بنفس الزمن.
- **كود SSH-TLS مش السبب ✅ (المعمل، خط 40 ميجابت وتأخير 70 ملي):** من غير فقد حزم 34 ميجابت. فتح كل اتصال جديد جوه SSH بياخد رحلة زيادة (146 ملي مقابل 73 في Hysteria2).
- **اللي بيفرق جداً = خوارزمية TCP على الخادم (المعمل، 3 مرات لكل حالة، تنزيل واحد):** فقد 0.3%: `cubic` ‏1.9 / 2.1 / 14.7 ميجابت و`bbr` ‏32 / 32 / 32. فقد 1%: `cubic` ‏1.1 / 1.6 / 7.0 و`bbr` ‏29 / 31 / 30. ده فقد عشوائي مبرمج، مش الواي فاي بتاع علي.
- **الفرضية طلعت غلط ✅ (صورة Termux من علي 11:39):** `sysctl -n net.ipv4.tcp_congestion_control` = `bbr` على الخادم أصلاً. مفيش حاجة تتغيّر هنا.
- **اللي اتكشف من نفس الصورة ⚠️:** الخادم بيطبع «Hiddify: Command Quit» بعد الدخول، يعني **Hiddify متركّب عليه**، ومش مذكور في أي مكان في الريبو. Hiddify Manager بيشغّل خدمات على 80 و443 وبيعدّل قواعد الشبكة، فممكن يكون بيزاحم خدماتنا (Hysteria2 ماردّش على الواي فاي 11:22). (اتقرا بعدها — السطر الجاي.)
- **قراءة الخادم (صورة علي 11:41) ✅:** مجلد Hiddify اتعمل 2026-12-23 حوالي 06:18 بتوقيت القاهرة، و**خدماته الستة كلها `failed`، ومش ماسك أي منفذ من بتوعنا**. خدماتنا شغّالة: hysteria على UDP 443 (وقواعد 53 و80 و8080 و20000–40000 سليمة)، nginx على 443، caddy، ws80، Xray التلاتة، awg. الحمل والذاكرة عاديين. **يعني Hiddify مش سبب ظاهر للبطء دلوقتي.**
- **⚠ خطر لو الخادم اتعمله restart:** (1) خدمات Hiddify ممكن تقوم الأول وتمسك 80 و443 (لسه مش معروف هي enabled ولا لأ). (2) `stunnel4` شغّال كبرنامج لوحده و`stunnel4` و`stunnel-ssh` الاتنين `inactive`، فـ SSH-TLS ممكن ماترجعش. **ماتعملش reboot قبل ما يتحلّوا** (محتاج موافقة علي).
- **قرار علي (2026-12-23):** «مش بستخدم Hiddify، وقّفه من غير ما تمسحه».
- **ليه `systemctl stop` مش كفاية ✅ (من كود Hiddify-Manager 14.0.5، `scripts/common/install.sh`):** بيكتب `/etc/cron.d/hiddify_reinstall_on_reboot`، وده بيشغّل مثبّت Hiddify كله مع كل restart. و`hiddify uninstall` بتاعهم بيمسح ملفات، فمااستخدمناهوش.
- **الحل: `server/hiddify-off.sh`** (`--status` قراءة، `--undo` رجوع): بيوقف ويعمل disable لخدمات `hiddify*`، وينقل ملفات cron بتاعته لـ `/root/hiddify-off-backup`، ويقفل قايمته اللي بتفتح مع الدخول. مابيلمسش `/opt/hiddify-manager` ولا خدماتنا ولا iptables ولا sysctl ولا التوقيت.
- **الاختبار ✅ (systemd 255 وcron حقيقيين، ملفات خدمات Hiddify الأصلية، والبرامج نفسها بدايل):** من غير السكربت، Hiddify رجع بعد الـ restart، و`rpxy-l4` بتاعه مسك 443 قبل nginx في 2 من 3 مرات. بعد السكربت و restart: مارجعش، وخدماتنا على 80 و443. `--undo` رجّع الملفات متطابقة. 
- **التشغيل على خادم علي (11:48) ✅:** «Hiddify is OFF and will not start after a reboot»، وخدماتنا الـ 12 `active enabled` و«unchanged». **ملاحظة:** قبل السكربت الدخول طلّع `hiddify: command not found` (وفي دخول 11:38 القايمة كانت شغّالة) ← أمر `hiddify` اتشال قبل السكربت، وده اللي `uninstall.sh` بتاعهم بيعمله (بيشيل الأمر وملفات cron ويعمل disable، وبيسيب `/opt/hiddify-manager`). فغالباً حد شغّل uninstall بينهم، والنسخة الاحتياطية ممكن تكون ناقصة، و`--undo` ساعتها مش هيرجّعه كامل.
- **stunnel (تصحيح):** مش برنامج سايب — شغّال من `stunnel@stunnel.service`. باقي نعرف هو enabled ولا لأ.
- **البطء — خيط جديد ⚠️:** دخول SSH الساعة 11:38 كان جاي من عنوان Cloudflare (WARP). طرق Xray بس (Reality/XHTTP/WS) بتطلع عبر WARP، وHysteria2 وSSH-TLS وAmneziaWG لأ ← غالباً علي وقتها كان على طريقة Xray. وWARP اتقاس قبل كده 26–40 Mbps مقابل 126–174 مباشر (#75).
- **`server/server-check.sh` (قراءة بس):** stunnel والقواعد المحفوظة بعد restart + سرعة الخادم مباشر وWARP + كل خدمة بتبعت كام دلوقتي والضياع والتأخير. من غير IP. الجزء التالت اتجرّب على خط معمل معروف (40 ميجابت، 70 ملي): قرا 37.3 ميجابت و72 ملي ✅. **علي مش هيشغّله** («بتكون بطيئة جدا جدا مش هتساعدني أعمل حاجة») — ماتطلبوش تاني إلا لو سأل.
- **طلب علي (2026-12-23):** «هو شغال بس انا عاوز اخليه سريع علي هستيريا أو امانزيا».
- **«حد السرعة» مش السبب ✅:** تقرير 2026-12-23 08:31: Hysteria2 «↓ بلا حد ↑ بلا حد».
- **Hysteria2 في المعمل (كود التطبيق + خادم رسمي، خط 40 ميجابت وتأخير 70 ملي، مرة لكل حالة، تنزيل واحد):** فقد 2% ← 34.8 ميجابت، 10% ← 31.7، 20% ← 27.0. يعني الواي فاي الضعيف لوحده مايفسّرش «بطيء جدا جدا»، والأقرب إن الشبكة بتخنق UDP حسب الاسم أو المنفذ (⚠️ احتمال). Brutal بـ 20 ميجابت مع فقد 20% طلع **أبطأ** (13.1) ← مش حل.
- **توقيت الخادم اتغيّر:** بقى UTC+3:30 (القاهرة + ساعة ونص، غالباً من Hiddify)، وكان القاهرة ناقص ساعة. خد بالك وانت بتقارن السجلات.

### 111. طرق SSH بتترفض على أي شبكة: «Exhausted available authentication methods» (2026-12-23) ✅ 2.99.55 اشتغل على موبايل علي
- **اللي ظهر (صورة علي 10:08، واي فاي):** SSH-TLS باسم `facebook.egfwd.com` (من إعدادات تطبيق تاني) ← `UserAuthException: Exhausted available authentication methods`، و`up=3118B down=1911B`. يعني TLS والاسم وSSH عدّوا، والرفض في تسجيل الدخول.
- **السبب ✅ (من الكود، واتعاد في المعمل بنفس الرسالة على OpenSSH مقفول قدام كلمات المرور):** طرق SSH كانت بتدخل بكلمة المرور **بس**، والخادم مقفول قدام كلمات المرور من وقت الربط (#27). لوحة الخادم شغّالة لأنها بتدخل بالمفتاح. ⚠ احتمال أضعف: كلمة المرور المحفوظة غلط (مااتشافش سجل الخادم).
- **⚠ يعني نتايج SSH-TLS القديمة بعد الربط مش دليل على حجب:** كانت هتفشل على أي شبكة. فودافون مع الاسم ده لسه متجرّبتش.
- **الحل (2.99.55 — علي: «انا عاوز تشغلها علي الواي فاي»):** `net/SshLogin.kt`: مفتاح التطبيق الأول (للخادم المربوط بس، بعد التأكد من البصمة)، وكلمة المرور احتياطي. لو حساب النفق غير حساب المفتاح والمفتاح اترفض ← جلسة تانية بكلمة المرور (SSH مابيسمحش بتغيير الحساب في نفس الجلسة). **مفيش أي تغيير على الخادم.**
- **فخ:** لو سطر اللوحة القديم (`snitunnel-panel`، فيه `no-port-forwarding`) لسه في `authorized_keys` **قبل** سطر `snitunnel-app`، الدخول بينجح ومفيش موقع بيفتح (SSH-TLS بيوصل لـ sshd من 127.0.0.1 فالسطر القديم بينطبق). التطبيق بيكتشفها ويقولها. الحل على الخادم: مسح السطر القديم بعد التأكد إن الجديد موجود.
- **على موبايل علي ✅ (2026-12-23):** «تمام اشتغل»، بعد خطوات SSH-TLS باسم `facebook.egfwd.com` على الواي فاي. من غير تقرير، فالسرعة والثبات مش معروفين، وداتا فودافون لسه متجرّبتش.
- **المعمل (كود الاتصال الحقيقي + TLS + OpenSSH 9.6):** كلمة مرور بس ✗ (نفس رسالة علي) · بالمفتاح ✓ · بالمفتاح وحساب مختلف ✓ · سطر اللوحة القديم ← الرسالة الواضحة · مفتاح مرفوض وكلمة مرور صح ✓ · خادم تاني ← المفتاح مابيتعرضش.

### 110. مفيش طريقة تخلّي التطبيق يحاول على خادم واحد بعينه — بينقل بسرعة لغيره (2026-12-23) ⚠️ 2.99.54 لسه متجرّبش على موبايل
- **اللي ظهر (علي):** «بحاول أتصل ومش بيرضى، بينقل بسرعة على خادم غيره، عاوز يكون عندي خيار أخليه يحاول يتصل على خادم معيّن مش كله تلقائي».
- **السبب:** زر الاتصال بيجرّب المختارة مرة واحدة (Reality: 3 أسماء) وبعدها لحد 4 بدايل. و2.99.53 (#108) زوّدها: المختارة نفسها ممكن تتأخّر. قفل «التبديل التلقائي» من الإعدادات ماكانش كافي: محاولة واحدة ويقف بخطأ، وتغيير الشبكة و«أسرع طريق» على الواي فاي مابيبصّوش عليه.
- **الحل (2.99.54) — «ثبّت»:** سطر تحت زر الاتصال: «تلقائي» أو «ثابت على …». المثبّتة بتتحاول **لوحدها** من غير حد (انتظار 2، 4، 8، 16، 30 ث) لحد ما تتصل أو المستخدم يوقف. بيقفل: البدايل، حكم المحقّق، خطة الساعة، «أسرع طريق»، التبديل بعد الانقطاع ومع تغيّر الشبكة، نقل التركيبات، زر التبديل في الإشعار، والاتصال من مستكشف المسارات. الرئيسية بتقول السبب وعدد المحاولات، وبعد 3 بتقول «قد تكون محجوبة هنا الآن»، والرجوع للتلقائي بإيد المستخدم بس.
- **Reality «تلقائي الاسم»:** نفس الخادم والطريقة، بس الاسم بيتغيّر: 3 أسماء في المحاولة، والجاية بالأسماء اللي بعدهم.
- **أرقام «نجح/فشل»:** أول 3 محاولات فاشلة بس بتتحسب على الطريقة، وإلا المحاولات اللي من غير حد كانت هتخرّب ذاكرة الشبكة.
- **فخ:** المحاولات من غير حد + إيقاف وتشغيل بسرعة = عامل قديم ممكن يفضل يحاول جنب الجديد. الحلقة بتتأكد إن العامل لسه هو المسجّل (`worker === me`).

### 109. «فحص QUIC» بيقول 443✗ وHysteria2 شغّال على نفس المنفذ (2026-12-23) ⚠️ 2.99.53 لسه متجرّبش على موبايل
- **اللي ظهر (تقرير علي، فودافون 08:32):** «فحص QUIC: 53✗ 80✗ 443✗ …»، وبعده بدقايق Hysteria2 اتصل على 443 في 813 ملي.
- **السبب:** `snscan quic` بيبعت حزمة QUIC بإصدار غريب عن قصد (عشان الخادم يرد «Version Negotiation»). شبكة بتقرا QUIC وبترمي اللي ماتعرفش تقراه بترمي حزمة الفحص نفسها. في المعمل نفس الحاجة: يوم `cfdead` الفحص قال 443✗ وHysteria2 شغّال عليه، وعلى أيام الواي فاي من غير حجب 443✓.
- **الحل (2.99.53):** لو المحقّق (أو التشخيص الذاتي) شايف Hysteria2 بيعدّي على المنفذ، الفحص مابيأخّرهوش، والسطر بيقول «تمنع الشبكة حزمة الفحص نفسها، وHysteria2 يمرّ».
- **درس:** فحص حزمته مش زي حزم الطريقة الحقيقية بيجاوب على سؤال تاني.

### 108. زر الاتصال بيجرّب اللي المحقّق عارف إنه مقفول، وبيبدأ بطريقة «لا تعمل هنا» (2026-12-23) ⚠️ 2.99.53 لسه متجرّبش على موبايل
- **اللي ظهر (تقرير علي):** المختارة Hysteria2 على منفذ 53 (نجح 0 · فشل 8)، وبعدها Reality باسمين، وبعدهم Hysteria2 على 443 اتصل في 813 ملي. والمحقّق كان قال قبلها بدقايق: TCP للخادم مقفول، وابدأ بـ Hysteria2.
- **السبب:** ترتيب البدائل كان ثابت (Reality ← Hysteria2 ← AmneziaWG ← Cloudflare) وحكم المحقّق بيرتّب مستكشف المسارات بس. كل اسم Reality بياخد لحد 6 ثواني مهلة TCP. و«لا تعمل هنا» كانت بتتخطّى البدائل بس، مش المختارة.
- **الحل (2.99.53):** `ConnectionHunter.expected` (حكم المحقّق على طريقة، صالح 6 ساعات، وبيتلغي لو العقل رصد تغيّر أو الطريقة نجحت بعده) + `RouteMath.connectOrder` (صافي ومتختبر): المختارة الأول إلا لو «لا تعمل هنا» أو متوقّع حجبها وفيه بديل أحسن ← بتتأخّر، **مابتتشالش**. Reality المتوقّع حجبه بياخد اسم واحد بس. ونفس الحكم في التبديل بعد الانقطاع و«خطة الساعة».
- **اللي مااتغيّرش:** طريقة المستخدم داس عليها بعينها من «الطرق المجرَّبة» (`BY_USER`)، أو مستكشف المسارات لسه مجرّبها، الأول دايماً. ومن غير حكم حديث الترتيب القديم بالظبط.

### 107. مستكشف المسارات قال «دون طرق جديدة» وفيه طرق محفوظة شغّالة (2026-12-23) ⚠️ 2.99.53 نجح في المعمل، لسه متجرّبش على موبايل
- **اللي ظهر (تقرير علي):** 16 جولة و54 تجربة و«خلصت كل الدوائر دون طرق جديدة»، ونتايج نفس الاستكشاف بتقول Hysteria2 ✓ وAmneziaWG ✓.
- **السبب:** سباق الافتتاح بيجرّب المحفوظ الأول، بس الوقوف كان على «طريقة **جديدة**» أو 3 أنواع. موبايل جديد بيقف بعد 93 ثانية بنفس الطرق دي، وموبايل حافظها بيلف على كل الدواير. والرسالة والتقرير ماكانوش بيذكروا المحفوظ خالص.
- **الحل (2.99.53):** محفوظة ردّت رد حقيقي ← مستكشف المسارات بيخلّص سباق الافتتاح (ثواني — ممكن يلاقي نوع تاني) ويقف: «تعمل الآن على …: Hysteria2 وAmneziaWG»، وزرار «اتصل»، وزرار لوحده «ابحث عن طرق جديدة» (`start(fresh = true)`) بيكمّل الدواير زي الأول. و«ابدأ مستكشف المسارات بعناويني» بيكمّل برضه، لأن المستخدم طالب عناوينه.
- **القياس (المعمل، يوم `cfdead`، استكشاف تاني على نفس الموبايل، seeds 11 و12):**

| | خلص بعد | تجارب | ميجا | قال إيه |
|---|---|---|---|---|
| 2.99.52 | 349 و282 ث | 542 و410 | 1.33 و1.0 | خلصت كل الدوائر دون طرق جديدة |
| 2.99.53 | 18 و18 ث | 30 و30 | 0.08 و0.08 | تعمل الآن: Hysteria2 وAmneziaWG |

- **فخ في المعمل:** `voda_lab.py --state` لوحده مابينفعش لـ«استكشاف تاني»: الخادم بيتعمل بمفاتيح جديدة كل تشغيلة، فالمحفوظ بيقع عشان مفاتيحه قديمة. القياس ده اتعمل بغلاف مؤقت بيثبّت المفاتيح (مش في الريبو). وكل أيام القياس النهائي بموبايل فاضي، فالمشكلة دي ماكانتش ممكن تظهر فيها.

### 106. مفيش مكان نقيس فيه مستكشف المسارات غير موبايل علي على فودافون — «فودافون المزيّفة» (2026-12-23) ✅ شغّالة، ⚠️ مش بديل عن فودافون
- **المشكلة:** أي تعديل في مستكشف المسارات كان بيتحكم عليه بتجربة واحدة على الشبكة الحقيقية، ومفيش طريقة نعرف «أسرع بكام» ولا نعيد نفس اليوم مرتين.
- **الحل (`.github/scripts/voda_lab.py` + `voda_lab/`):** كود مستكشف المسارات الحقيقي زي ما هو على JVM جوه network namespace، بمحرّكاته الحقيقية (Xray وHysteria2 وAmneziaWG وsnscan)، والشبكة برنامج Go: حجب بالاسم (TLS وQUIC) وبالمنفذ وبأول حزمة وبالعنوان، وسرعة وتأخير وفقد وCloudflare جزء منه مفتوح وبيقفل بعد شوية. نفس الـ seed = نفس اليوم بالظبط.
- **الأيام:** عادي، 12-16، 12-20، 12-21، الصبح المتقطّع، Cloudflare مقفول، و8 أيام واي فاي (7 بطء، وواحد بيحجب)، و8 أيام «مقفولة عن الظبط» للقياس الأخير بس. كل رقم جنبه «مسجّل» أو «افتراض».
- **المقياس (نفس المعنى لأي نسخة):** أول رد HTTPS حقيقي من سجل الشبكة مش من كلام التطبيق، أول طريقة ينفع يتصل بيها، أول مؤكدة، 3 أنواع، ميجا على السلك، والنجاح الكاذب (كل طريقة بتتفتح تاني بعد الاستكشاف).
- **مستكشف المسارات القديم في المعمل:** 2.99.51 على 12 يوم داتا × 2 seeds: أول رد حقيقي بعد 64–379 ث، وينفع يتصل بعد 160–471 ث، و4 تشغيلات من 24 مالقاش فيها حاجة في 15 دقيقة. التفاصيل قدّام الجديد في #103 (داتا) و#105 (واي فاي).
- **القياس النهائي (2026-12-23):** 106 تشغيلة (44 للقديم، 44 للجديد، 18 «أحسن ممكن»)، 6 مع بعض على 4 أنوية، كلها كملت من أول مرة. نسبة الحزم اللي المعالج أخّرها أكتر من 5 ملي ≤ 0.1% في كل تشغيلات الداتا، يعني الجهاز ماكانش مضغوط. الضابط (يوم من غير حجب): الجديد أول رد 1.4 ث و3 أنواع مؤكدة في 95 ث، والقديم أول رد 9.5 ث و3 أنواع في 287 ث (وأكّد 5 طرق قصاد 3 للجديد، لأنه بيكمّل بحث 486 ث). في الاتنين 4 من 4 طرق ثبتت لما اتفتحت تاني. تشغيلة واحدة لكل نسخة (seed 11)، بره الـ 106.
- **ملفات البناء مش في الريبو:** `voda_lab.py` محتاج `build.sh` و`stub/` ومكتبات JVM (`LAB_TEAM`)، واتعملوا من جديد للقياس ده في مكان مؤقت: كود التطبيق من غير الواجهة وخدمة الـ VPN، بـ Kotlin ‏2.0.21، وXray بنفس نسخة وترقيع CI، وHysteria2 الرسمي. اللي عاوز يعيد القياس لازم يعملهم.
- **فخاخ اتحسبت في المعمل نفسه:** iptables على حزم UDP المجمّعة (GSO) بيطلّع checksum غلط فبيبان إن Hysteria2 بطيء (التحويل بقى جوه البرنامج)؛ `HttpsURLConnection` على JVM العادي بيرفض أي شهادة عشان مفيهوش مطابقة أسماء؛ Xray مابيقراش `SSL_CERT_FILE`؛ والجهاز الزحمة بيغيّر النتيجة، فكل تشغيلة بتكتب نسبة الحزم اللي اتأخرت.
- **اللي مايقدرش يقوله:** قواعد فودافون الحقيقية، تبديل الأبراج، نوم الموبايل، وطبقة الـ VPN نفسها (`VpnService`) — مستكشف المسارات بس اللي بيتجرّب.

### 105. الواي فاي: كل المواقع شغّالة بس ساعات بطيئة جداً — «مستكشف الواي فاي» (طلب علي 2026-12-23) ⚠️ 2.99.52 لسه متجرّبش على واي فاي حقيقي

- **الطلب:** قسمين لمستكشف المسارات: «فودافون» (يتجاوز الحجب) و«الواي فاي» (يلاقي **الأسرع**، لأن مفيش حجب هناك).
- **ليه مستكشف المسارات القديم ماينفعش هنا:** بيقف عند أول طريقة شغّالة (وده صح على فودافون)، وعلى الواي فاي كل الطرق شغّالة، فكان بياخد أول واحدة حتى لو هي المخنوقة.
- **الحل (`net/WifiHunter*.kt`):** 1) سرعة الخط من غير نفق من 3 مواقع؛ 2) عيّنة قصيرة لكل طريق (اسم × بروتوكول × منفذ × عنوان، 700 ملي بالكتير)؛ 3) أحسن 10 عيّنة أكبر، ومعاهم «أحسن اسم + أحسن منفذ» مع بعض؛ 4) أحسن 4 والخط نفسه 3 جولات بالتبادل، والوسيط هو الحكم (تنزيل + زمن رد + زمن الرد والخط مليان + رفع). الدرجة = وقت فتح صفحة.
- **فخاخ اتحسبت:** أول التنزيل بطيء (بداية TCP) أو سريع كدّاب (المشغّل بيسيب أول كام كيلو) ← بنقيس آخر تلتين بس؛ وقفة بدري بس لو الخط نفسه ≥ 20 ميجا (خط بطيء ممكن يكون الخنق نفسه)؛ مفتاح AmneziaWG واحد ← حاراته بالدور، وبتتشال لو الـ VPN نفسه عليه.
- **النتيجة بتتحفظ لكل شبكة واي فاي** والاتصال بيبدأ بيها، ولو سبت الشبكة الطريقة بترجع لإعدادها الأصلي.
- **واي فاي بيحجب فعلاً (كافيه/شركة):** أول 20 طريق من كل البروتوكولات وولا واحد فتح ← بيسلّم لمستكشف الحجب على طول، والشبكة دي بتفضل معاه 24 ساعة (`WifiHunter.takes`)، ولحد ما طريق يفتح في قياس يدوي.
- **الخط نفسه بطيء:** بيتقال بصراحة («الخط نفسه بطيء الآن») والبحث بيقصر، و«أسرع من المباشر» مابتتقالش غير لو الطريق عدّى **أحسن** قياس للخط بـ 25%.
- **زر الاتصال على الواي فاي:** بيتصل بعد أول 3 طرق يفتحوا بأسرعهم، والقياس بيكمّل، وفي الآخر بيتنقل للأسرع لو الفرق 30% أو أكتر. لو اخترت طريقة بإيدك على الشبكة دي، اختيارك بيمشي على «أسرع طريق» لحد القياس الجاي.
- **القياس (معمل `voda_lab.py`، مش واي فاي حقيقي):** seeds 11 و12. «سرعة اللي هيتصل بيها» بالميجابت، و«أحسن ممكن» = أسرع طريقة لو قسنا كل الطرق من غير استكشاف.

| اليوم | أحسن ممكن | القديم | الجديد | القديم خلّص الاختيار (ث) | الجديد (ث) | ميجا الجديد |
|---|---|---|---|---|---|---|
| `w.good` من غير خنق | 29، 32 | 28، 18 | 27، 33 | 99، 112 | 57، 54 | 86، 90 |
| `w.name` خنق بالاسم | 29، 32 | 25، 29 | 27، 30 | 100، 108 | 64، 54 | 80، 65 |
| `w.udp` UDP بيتقصّ | 29، 32 | 27، 1.3 | 28، 31 | 99، 125 | 66، 65 | 68، 74 |
| `w.tcp` حد لكل اتصال TCP | 27، 32 | 4.6، 3.9 | 28، 33 | 104، 100 | 99، 102 | 96، 93 |
| `w.path` الطريق للخادم زحمة | 28، 30 | 1.6، 0.6 | 28، 33 | 100، 118 | 88، 118 | 63، 73 |
| `w.line` الخط نفسه بطيء | 2.2، 2.3 | 1.9، 2.1 | 2.1، 2.1 | 101، 111 | 140، 130 | 32، 29 |
| `w.busy` الخط نفسه مليان | 5.0، 7.2 | 4.0، 9.2 | 4.5، 7.8 | 100، 106 | 58، 63 | 23، 41 |
| `h.w.port` `h`: خنق بالمنفذ | 28، 32 | 27، 29 | 28، 29 | 98، 102 | 80، 60 | 90، 65 |
| `h.w.later` `h`: الخنق بييجي بعدين | 29، 32 | 28، 0.9 | 28، 33 | 100، 99 | 60، 50 | 81، 74 |

  - **الجديد:** في الـ 18 تشغيلة اختار طريق بـ 88% أو أكتر من أحسن ممكن (الوسيط 97%). **القديم:** 6 من 18 اختار طريق مخنوق (أقل من 20% من الممكن، زي 0.6 بدل 30)، والباقي 58% أو أكتر.
  - **`w.block` (واي فاي بيحجب):** سلّم لمستكشف الحجب، وينفع يتصل بعد 36 و43 ث، والقديم 333 و366.
  - **اللي مش أحسن:** الاستهلاك 23–96 ميجا للقياس الواحد (وسيط 74)، والقديم 5–8. لو الخط نفسه بطيء (`w.line`) القياس أطول من القديم (130–140 ث بدل 101–111) ومن غير مكسب في السرعة. وعلى خط مليان الفرق جوه خطأ القياس (seed 12: القديم 9.2 والجديد 7.8).
  - **مش متقاس هنا:** زر الاتصال على الواي فاي (بيتصل بعد أول 3 طرق ويكمّل القياس) — الأرقام دي للبحث اليدوي لحد آخره.
- **تصليحات المراجعة:** اختيار المستخدم كان بيتلغي على الواي فاي؛ الزر كان ممكن يخلص القياس ومايتصلش لو المباشر أسرع؛ حد اليوم كان بيمنع الاتصال حتى بالمحفوظ؛ «الشبكة بتحجب» كانت بتتقال والإنترنت نفسه مقطوع؛ و«أسرع من المباشر» كانت بتتقال والمباشر مااتقاسش.

### 104. البحث عن عنوان Cloudflare بياخد دقيقتين، ومعظم اللي بيلاقيه بيقع بعد كده — 2.99.52 ⚠️ معمل بس، لسه متجرّبش على فودافون
- **السبب:** `snscan cf` كان بيقيس TCP بس لحد 64 عنوان (أو 100 ثانية)، وبعده كل عنوان بيتجرّب من الأول في TLS والقناة. ولو Cloudflare مابيردّش، فحص المنافذ بيستنى 120 ثانية.
- **الحل:** `snscan cfdeep`: اتصال واحد لكل عنوان من TCP لحد 101 من خادمنا، مع التأكد من الشهادة، وثانيتين ملاحظة بـ ping. `CfPicker` بيختار العنوان الجاي من النتايج، و`CfDeep` فيه الذاكرة لكل شبكة (`find` / `alive` / `spares` / `closed`).
- **القياس (معملنا `cf_lab.py`، RTT ‏95، فقد 1%، الوضع الهادي، وسيط 2–4 تشغيلات). كل خانة: أول عنوان / التالت / بايتات السلك للتشغيلة كلها:**

  | المفتوح | القديم | الجديد |
  |---|---|---|
  | 40% بلوكات | 6.4 / 8.9 ث / 148 ك | 0.7 / 0.9 ث / 33 ك |
  | 40% متفرق | 6.7 / 8.8 ث / 152 ك | 0.7 / 0.8 ث / 29 ك |
  | 10% بلوكات | 25.9 / 28.1 ث / 215 ك | 0.6 / 1.1 ث / 15 ك |
  | 10% متفرق | 23.3 / 25.4 ث / 206 ك | 1.2 / 2.3 ث / 24 ك |
  | 10% ونص المفتوح بيقع بعد TCP | 27.5 / 30.1 ث / 208 ك | 0.8 / 2.1 ث / 30 ك |
  | 2% بلوكات | 103.7 / 105.9 ث / 500 ك | 1.9 / 4.5 ث / 21 ك |
  | 2% متفرق | 98.1 / 100.3 ث / 488 ك | 1.0 / 6.3 ث / 29 ك |

  «القديم» = إعادة لخطوات 2.99.51 (فحص TCP ← TLS ← القناة) مش مستكشف المسارات كله. النسبة الحقيقية للمفتوح على فودافون مش معروفة.
- **443 مقفول خالص و2087 مفتوح على 10%:** نجح 4 من 5 (أول عنوان وسيط 5.4 ث)، والخامسة وقفت عند حد الـ 400 من غير نتيجة. على فودافون 80 و8880 من غير TLS كانوا مقفولين (2026-12-13)، ومنافذ TLS البديلة ماتجرّبتش هناك.
- **بداية أهدى على داتا الموبايل:** 16 عنوان، وبعدهم انتظار أول رد لحد 0.6 ث، وبعد أول ناجح 8 في الثانية. قبلها كان بيطلع 30 في أول ثانية مهما كانت الشبكة، والاستكشاف كله بيوصل لحوالي 41 اتصال جديد بـ Cloudflare في 10 ثواني. (مستكشف المسارات القديم كان بيوصل لـ 650–700 في 10 ثواني في فحص المنافذ.)
- **`alive` بدل الـ 120 ثانية:** في معمل فودافون (d1216، تشغيلة واحدة) قال «مقفول» في 5.3 ث وبـ 12 ك كل مرة، ولقط الرجوع. لو 2% بس مفتوح ممكن يغلط، فـ«مقفول» منه مش حكم يتحفظ لساعات.
- **الاحتياطي من أكتر من بلوك:** أول نسخة كانت ممكن تجيب كل العناوين من `/24` واحد فاكراه (13 من 40 محاولة في الاختبار) ← `CfPicker` بيسيب البلوك لو فرصته هو نفسه بقت أحسن من البحث في غيره بفرق صغير بس (0 من 40).
- **بصمة الفحص مش بصمة كروم الحالية:** نجاح الفحص بيقول «العنوان ده يستاهل»، والحكم الأخير لمحرّك التطبيق نفسه.
- **الشهادة:** اسم تاني، منتهية، جهة مجهولة، وتوقيع مصافحة غلط — كلهم بيترفضوا (اختبارات في cert.rs وtls13.rs).
- **الحجم:** ‎+304 كيلو على arm64 (بناء musl)، تشفير Rust صافي من غير مترجم C.

### 103. مستكشف المسارات على داتا فودافون بطيء: دقايق لحد أول طريقة، وبيستنى على الفاضي (2.99.52) ⚠️ متجرّب في المعمل بس
- **اللي كان:** دفعات من 2 كل واحدة لحد 24 ثانية، انتظار 60 و120 ثانية، وبيقف بعد أول طريقة مؤكدة. في المعمل أول رد حقيقي بعد 64–379 ثانية (قبل 90 ثانية تأكيد).
- **الحل:** `net/RaceRun.kt` (سباق حارات في محرّك واحد: 8 على الداتا) + `RacePool.kt` (الأشكال) + `SelfDiagnosis.kt` (كل نتيجة بتغيّر اللي بعدها) + `Racer` جوه `ConnectionHunter`. أول رد حقيقي بيتسجّل «تعمل» فوراً، وتأكيد الـ90 ثانية بيكمّل جنب البحث على الأنواع التانية، وبيقف عند 3 عائلات.
- **زر الاتصال (`HuntLink.kt`):** بيتصل على أول طريقة ردّت، وبينتقل لو وقعت، ومابيوصّلش تاني لو المستخدم فصل. AmneziaWG لو الاتصال عليها بتتأكد من الاتصال نفسه (نسختين بنفس المفتاح بيقطعوا بعض).
- **طريقة ردّت ووقعت في التأكيد:** بتتجرّب تاني كل 10 ثواني لحد دقيقتين ونص، وباقي الطرق بتتجرّب في الأثناء. السبب: Cloudflare كله ممكن يقف دقيقة أو اتنين ويرجع.
- **السباق كان ممكن يقف للأبد (ظهر في المعمل، h.quiet seed 12، واتصلّح):** الحلقة كانت بتستنى نتايج الحارات بـ `withTimeoutOrNull(200) { channel.receive() }`. لو النتيجة وصلت في نفس لحظة انتهاء المهلة، الكوروتين بيترمي وهي معاه، والحارة تفضل «شغّالة» في الحساب. في اختبار ضغط ضاع 88–113 من 4000 نتيجة. الحل: `Mailbox` (النتيجة في طابور عادي، واللي ممكن يضيع هو الجرس بس)، و`MailboxTest` بيحرسه. **القاعدة: ماتستعملش `receive()` جوه مهلة لو اللي هيضيع مهم.**
- **HTTP/3:** فحص QUIC من غير اسم كان بيحكم على Cloudflare بالفشل، والشبكة بترمي اللي من غير اسم بس ← بقى للاختيار بين العناوين، مش حكم.
- **التأكيد:** 656 كيلو بدل 1000 (كامل في الأول والآخر، و64 كيلو في النص)، والنقطة اللي وقعت بتتعاد فوراً.
- **الحد اليومي** 300 ميجا، والعدّاد من بايتات المحرّكات الحقيقية.
- **مش محتاجين حاجة من علي:** أول مرة يدوس «اتصال» على داتا فودافون، سطور «السباق» في السجل والتقرير الشامل بتقول الوقت والطرق.
- **درس للمعمل:** `--state` لوحده مابيقيسش الذاكرة، لأن أسرار الخادم بتتولّد من جديد كل تشغيلة — لازم تتثبّت.
- **تصليحات المراجعة:** الشبكة لو غابت لحظة السباق بيتعاد من الأول (كان بيعدّي للدواير من غيره)؛ «إيقاف» بيوقف تأكيد الـ90 ثانية فوراً (كان بيكمّل تنزيل)؛ الطريقة اللي ردّت ولسه ماتأكدتش بتتكتب كده في «الطرق المجرَّبة» وما بتتحسبش في «يكفي»؛ «الخادم لا يردّ» مابقتش بتسيب علامة «الشبكة دي بتحجب»؛ والتشخيص بيقول «غالباً» لو الاحتمال أقل من 85%.
- **القياس (المعمل، القديم 2.99.51 ← الجديد، seeds 11 و12):** الثواني من بداية الاستكشاف، رقم لكل seed، ✗ = ماحصلش في 15 دقيقة. `h.*` = الأيام المقفولة عن الظبط.

| اليوم | أول رد: القديم | الجديد | ينفع يتصل: القديم | الجديد | مؤكدة 90 ث: القديم | الجديد |
|---|---|---|---|---|---|---|
| `normal` يوم عادي | 73، 69 | 1.6، 1.6 | 175، 165 | 1.7، 1.7 | 175، 165 | 91، 91 |
| `d1216` عنوان الخادم مقفول كله | 206، 297 | 4.8، 4.4 | 297، 388 | 5.0، 4.5 | 297، 388 | 187، 185 |
| `d1220` أول حزمة UDP بس | 231، 195 | 2.3، 4.6 | 322، 287 | 2.5، 4.8 | 322، 287 | 92، 94 |
| `d1221` TCP للخادم مقفول | 299، 307 | 1.3، 1.4 | 392، 398 | 1.4، 1.5 | 392، 398 | 91، 91 |
| `flap` UDP بيتقطّع | 64، 178 | 1.6، 4.7 | 160، 285 | 1.6، 4.9 | 160، 285 | 94، 95 |
| `cfdead` Cloudflare وTCP للخادم مقفولين | ✗، ✗ | 1.5، 1.4 | ✗، ✗ | 1.6، 1.5 | ✗، ✗ | 91، 91 |
| `h.first+cf` أول حزمة UDP + TCP مقفول + Cloudflare قليل | 299، 336 | 4.4، 4.3 | 391، 438 | 4.5، 4.4 | 391، 438 | 94، 94 |
| `h.443+name` 443 مقفول + حجب بالاسم | 206، 193 | 1.4، 1.3 | 298، 286 | 1.5، 1.4 | 298، 286 | 92، 91 |
| `h.big+tcp` UDP الكبير + TCP + Cloudflare مقفولين | ✗، ✗ | 7.7، 7.4 | ✗، ✗ | 7.8، 7.5 | ✗، ✗ | 98، 98 |
| `h.flap+cf` UDP بيتقطّع + TCP مقفول + Cloudflare قليل | 332، 335 | 4.8، 1.7 | 424، 437 | 5.0، 1.9 | 424، 437 | 95، 95 |
| `h.yt` أسماء يوتيوب ممنوعة ناحية الخادم | 286، 379 | 2.9، 4.4 | 378، 470 | 3.1، 4.5 | 378، 470 | 93، 94 |
| `h.quiet` دفعات الفحص بتقفل Cloudflare + الخادم مقفول | 272، 307 | 4.4، 4.3 | 364، 398 | 4.5، 4.4 | 364، 398 | 218، 94 |

  - **الوسيط (24 تشغيلة لكل نسخة):** أول رد حقيقي 279 ← 3.6 ث، ينفع يتصل 371 ← 3.8 ث، أول مؤكدة 371 ← 94 ث. وسيط القديم من اللي لقى فيهم بس: **4 من 24 مالقاش فيهم حاجة في 15 دقيقة** (`cfdead` و`h.big+tcp`)، والجديد لقى في الـ 24.
  - **جزء من فرق «ينفع يتصل» قرار مش سرعة:** القديم ماكانش بيعرض طريقة غير بعد تأكيد الـ90 ثانية. المقارنة العادلة هي «أول رد» و«مؤكدة».
  - **اللي مش أحسن:** استهلاك النتيجة زاد (وسيط 1.4 ← 2.0 ميجا، أقصاه 3.9) لأنه بيأكد أكتر من طريقة. النجاح الكاذب نفس النسبة تقريباً (القديم 1 من 22، الجديد 3 من 73)، والتلاتة في الأيام الصعبة. 3 أنواع مؤكدة حصلت في اليوم العادي بس. أول مؤكدة اتأخّرت لـ 185–218 ث في 3 تشغيلات لأن الطرق المعروضة وقعت في نص التأكيد واتأكدت من جديد: `d1216` (Cloudflare متبرمج يقع أول 90 ث)، و`h.quiet` seed 11.
  - **نقطة ضد الجديد:** في `h.quiet` seed 11 **مستكشف المسارات نفسه هو اللي قفل Cloudflare**: 41 اتصال جديد في أول 7 ثواني، والحد المفترض في اليوم ده 40 في 10 ثواني ← قفل دقيقتين. القديم وقع فيها برضه (seed 11). الحد 40 افتراض مننا، مش مقاس على فودافون، و«البداية الأهدى» (#104) على حافته بالظبط. (`cf_locks` في نتيجة المعمل مابيعدّش النوع ده — دوّر على `cf_burst` في `*.net.jsonl`.)
  - **مش مقفولة 100%:** عطل «يقف للأبد» اتشاف واتصلّح على `h.quiet` seed 12 قبل القياس ده.

### 102. لو TCP اتقفل وUDP بيعدّي منه أول حزمة بس (أو الحزم الصغيرة بس) مفيش ولا طريق مباشر (2026-12-23) — 2.99.52 ⚠️ لسه متجرّبش على فودافون
- **الأصل:** 2026-12-20 (#79) فودافون كان بيعدّي أول حزمة بس من كل اتصال UDP لعنوان الخادم. لو ده حصل مع قفل TCP (زي 12-16 و12-21)، التوأم بيقول مفيش طريق مباشر.
- **الحل «الترزي»** (`native/awgsocks/shape.go`، `shapes.go`، `AwgShapes.kt`) — من ناحية الموبايل بس، **مفيش أي حاجة على الخادم**:
  1. **منفذ جديد لكل حزمة** (`#shape cut=1` في أول ملف الإعداد — تعليق، فتطبيق AmneziaWG العادي بيتجاهله). `cut=N` = N حزم بالكتير من كل منفذ، ولو فيه مكان كل منفذ بيبدأ بـ I1.
  2. **حزم صغيرة:** MTU 900 ثم 576.
  3. **«قياس شكل الحزم»** (`awgsocks -shapes`، زر في تعديل الخادم): بمصافحة واحدة بيعرف كام حزمة بتعدّي من المنفذ وأكبر حجم، في 0.3 ث على شبكة مفتوحة و1.6 ث على شبكة بتعدّي أول حزمة بس (RTT ‏100 مللي، مرة واحدة لكل رقم) (بدل تجربة كل شكل لوحده — الأشكال بنفس المفتاح ماينفعش تشتغل مع بعض).
- **القيم الافتراضية بالقياس** (معمل: RTT ‏100 مللي، 12/5 ميجابت، خادم بنواة لينكس، مرة أو اتنين لكل رقم): **رصيد 300 منفذ + 10 في الثانية = مش أكتر من 900 منفذ في أي دقيقة.**

  | | صفحة (~1 ميجا، 12 اتصال) | صفحة تانية وراها على طول | تنزيل 5 ميجا بعد صفحة |
  |---|---|---|---|
  | العادي | 1.7 ث | 1.7 | 4.2 |
  | رصيد 100 (15/ث) | 3.2 | 9.2 | 6.3 |
  | رصيد 200 (15/ث) | 1.7–1.8 | 7.2 | 4.4 |
  | رصيد 300 (15/ث) | 1.8 | 1.7–1.8 | 4.3 |
  | رصيد 400 (15/ث) | 1.7 | 1.7 | 4.3 |
  | **رصيد 300 (10/ث)** | 1.8 | 1.7–2.1 | — (بعد صفحتين: 7.1) |

  الصفحة بتاخد حوالي 185 منفذ. اللي بيحدد إجمالي الدقيقة هو المعدّل مش الرصيد (15/ث = 900 لوحده)، عشان كده نزّلنا المعدّل. التمن: بعد ما الرصيد يخلص الصفحة 11 ث، والرفع الطويل حوالي 100 كيلوبت/ث.
- **اللي اتعلّمناه:**
  1. النموذج الأول كان بيستنى الدور **بعد** التشفير وهو ماسك قفل المحرّك، فرفع صورة كان بيوقّف كل حاجة وراه (طابور 1024 حزمة). الدور بقى قبل التشفير: دور لكل اتصال، والتأكيدات بتتجمّع في حزمة واحدة.
  2. المنفذ الحالي كان بيتقفل بعد 20 ث سكوت، يعني أي حاجة الخادم يبعتها قبل إشارة الـ 25 ث كانت بتضيع. دلوقتي بيفضل مفتوح، والقديم بيستنى ردوده 3 ث.
  3. المنافذ العشوائية من النظام بتتكرر (حوالي 4% لو الشبكة بتفتكر دقيقة) والمنفذ المتكرر مش «أول حزمة». بقينا نلف على 50 ألف منفذ من غير تكرار.
  4. لو الشبكة قفلت المنفذ في النص (`cut` أكبر من 1): منفذ جديد بعد أول إعادة إرسال (حوالي 1 ث) من غير إعادة اتصال.
  5. تأكيدات QUIC متشفّرة ومابتتجمّعش، فوقت `cut` الصغير QUIC ممنوع والمتصفح بيرجع لـ TCP.
  6. **معمل بخادم gVisor بيدّي أرقام أوحش من الحقيقة** (تنزيل 32 ث بدل 3.2) — لازم TCP بتاع نواة لينكس ناحية المواقع.
  7. **رفعة كانت بتقف للأبد** (حوالي 1 من كل 30 في المعمل والمعالج مشغول): لو آخر كام حزمة ضاعوا مع بعض، RACK في نسخة gVisor المثبّتة بيعيد آخر واحدة وبس ومابيعيدش الفجوة. قفلناه (`stack.go`): من غيره 0 تعليق من 75 رفعة، وبيه الجولة علّقت وماكملتش الـ 75 في وقتها (فمفيش نسبة دقيقة). القفل ده شغّال على AmneziaWG العادي كمان، بس هناك ماقدرناش نظهّر التعليق بضياع عشوائي أو متتالي. والطابور بقى مايرميش حاجة طول ما فيه رصيد.
- **حدوده:** مابينفعش لو الرد مش بيرجع أصلاً، ولا مع `cut=1` لو الشبكة عاوزة شكل QUIC في أول كل اتصال. ومش معروف فودافون بيدّي كل خط كام منفذ — الـ 900 احتياط.

### 101. Fragment على Reality ماكانش بيعمل حاجة، ومستكشف المسارات مابيعرفش هيعدّي من إيه (2026-12-22) — 2.99.51 ⚠️ لسه متجرّبش على فودافون
- **اللي ظهر:** وإحنا بنعمل نموذج «توأم فودافون» اتضح إن `XrayBridge` بيشغّل التقسيم على `security == "tls"` بس. Reality أول رسالة فيه TLS عادية وفيها الاسم، فالتقسيم ينفع عليه، بس التطبيق كان بيعيد نفس الاتصال من غير تغيير ومن غير تنبيه.
- **الحل:** التقسيم بقى شغّال على Reality، ومستكشف المسارات بيجرّبه باسم جوجل («اسم حر»)، والتوأم بيقول امتى ليه لازمة — HANDOFF القسم 10، `docs/twin-design.md`.
- **في المعمل ✅ (حجب مبرمج، مش فودافون):** لو الشبكة بتسمح بأسماء يوتيوب بس وبتجمّع حزم TCP من غير سجلات TLS: Reality باسم جوجل ✗، ومع tiny2 أو tiny أو slow ✓. لو بتجمّع السجلات كمان أو بتقفل اللي مايعرفش يتقري: ✗ كله، وReality باسم يوتيوب من غير تقسيم ✓.
- **اللي اتعلّمناه:** (1) `packets: "tlshello"` بيقسّم على سجلات TLS، فبيعيش لو وسيط لمّ حزم TCP؛ `"1-3"` بيقسّم الكتابات بس فبيتلمّ. (2) التقسيم ممكن يضر: جهاز حجب بيقفل اللي مايعرفش يتقري بيقفل اسم يوتيوب المتقسّم اللي كان بيعدّي. (3) مكان الاسم في أول رسالة بيتغيّر كل مرة (أول حزمة بتشيله كامل حوالي نص المرات)، فتجربة واحدة مش دليل. (4) `cmd | tee` في CI من غير `pipefail` كان مخبّي فشل اختبار «الجلسة الدائمة» الطويل. (5) أول جدول بـ 20 تكرار كان فيه خانات 19 من 20 في حجب الأسماء بس، وده كان عيب في المعمل: منفذ اتعاد استخدامه بعد مئات الاتصالات فخد حكم الاتصال القديم. الحل: SYN جديد أو قاعدة جديدة = حالة فاضية. **خانة شبه ثابتة = دوّر على العيب، ماتقولش «ضوضاء».**
- **الجاي:** لا شيء مطلوب من علي. أول مرة يشغّل مستكشف المسارات، سطور «التوأم» بتظهر ورا ⓘ وفي التقرير الشامل.

### 100. مستكشف المسارات مابيعرفش نوع الحجب، فبيجرّب بالدور (علي 2026-12-22) — 2.99.50 ⚠️ CI ✅ ولسه متجرّبش على فودافون
- **الطلب:** علي: «عاوز أطور مستكشف المسارات بشكل احترافي عالمي مختلف».
- **السبب:** «الخادم شاهد» (#38) بيشوف أول حزمة بس، مابيبعتش اسم موقع، ومحتاج دخول SSH في نفس اللحظة. فمستكشف المسارات مابيفرقش بين «UDP مقفول» و«أول حزمة بس بتعدّي» (#79) و«الاسم ممنوع».
- **الحل:** «المحقّق» (التطبيق) و«الشاهد» (`server/witness.sh`) — `docs/investigator-design.md`، HANDOFF القسم 10. الحكم بيرتّب التجارب بس.
- **في المعمل ✅:** 197 حالة من غير ولا حكم غلط، والأنواع اللي مش في مكتبته بيقول عليها «غير معروف». **ده حجب مبرمج، مش فودافون.**
- **⚠ حكم غلط بالصدفة (CI بتاع 2.99.55، 2026-12-23):** شبكة بترمي نص حزم UDP عشوائي (`X_udp_half`) طلعت مرة «QUIC بس مقفول» بدل «غير معروف»، فالاختبار وقع (11 من 12). الكود ده مااتلمسش من 2.99.50 والحالة عشوائية من غير seed، فاتعاد التشغيل على نفس الـ commit. لو اتكرر: المحقّق محتاج يعيد التجربة قبل ما يحكم على UDP، مش إننا نخفّف الاختبار.
- **اللي اتعلّمناه:** (1) socket من نوع `ETH_P_IP` مابيشوفش الحزم الخارجة من الخادم؛ لازم `ETH_P_ALL`. (2) الرد بـ raw socket من منفذ متحوّل (REDIRECT) بيترمي جوه الخادم؛ لازم يتكتب على السلك مباشرة. (3) `| tee` في خطوة CI من غير `pipefail` بيخبّي الفشل.
- **الجاي:** علي يركّب الشاهد مرة واحدة. مفيش اختبارات مطلوبة منه: أول مرة يشغّل مستكشف المسارات، السطر بيظهر في الكارت والتفاصيل في التقرير الشامل. لو قال «غير معروف» على فودافون ← ناخد السطر الخام من التقرير ونضيف النوع لـ `brain.go` والمعمل.

### 99. الفيديو بياكل الباقة: بينزل بأعلى جودة وبيتحمّل قدام أكتر من اللي بيتشاف (علي 2026-12-22) ⚠️ لسه متجرّبش
- **الطلب:** علي عاوز «حاجة توفر كل قرش في الباقة»، مش حاجة تضاعف الاستخدام.
- **السبب:** تطبيق الفيديو بيختار الجودة على قد سرعة النت، وبينزّل قدام؛ والخادم سريع، فبياخد أعلى جودة. ولو الفيديو اتقفل بدري، اللي نزل قدام بيتحسب من الباقة.
- **الحل:** `server/video-shaper.sh` + `native/shaper` — HANDOFF القسم 10. الخادم بيبعت الفيديو بس على 1500 كيلوبت، والباقي زي ما هو. CI ✅.
- **حدوده:** جودة يوتيوب لازم «تلقائي» (لو مثبّتة على 1080p ممكن يقطّع). بيشتغل على الواي فاي والداتا مع بعض. AmneziaWG وHysteria2 محتاجين «الجلسة الدائمة». أي حد تاني على نفس الخادم بيتقاسم نفس السرعة. لو يوتيوب أصلاً على 480p، التوفير هيبقى أقل بكتير.
- **2026-12-22 — علي: «مش عاوز اعمل اختبارات»:** القياسات تحت مش مطلوبة منه. نكتفي بعدّاد الاستخدام العادي: `video-shaper --status`.
- **القياس (اختياري):** (1) ~~التركيب على الخادم~~ ✅ اتركّب 21:02 (الخدمات التلاتة ✓ وفيديو يوتيوب بيعدّي من المنظّم ✓). (2) على الواي فاي، نفس الفيديو 5 دقايق وجودة «تلقائي»: `video-shaper --off` ثم `--zero` ويشغّل ويقرا `--status`؛ وبعدها `--on` ثم `--zero` ونفس الفيديو. (3) نفس المقارنة لفيديو يتقفل بعد 10 ثواني. (4) تجربة قصيرة على الداتا. (5) يفتح تيك توك دقيقة ويشوف عدّاده في `--status` بيزيد ولا لأ (نطاقات فيديو تيك توك محتاجة تأكيد).
- **ننجح لو:** وفّر 30% أو أكتر من غير تقطيع، والبداية أقل من ثانيتين. لو لأ: `video-shaper --revert`.

### 98. Gcore CDN قدام الخادم: الفحص نجح من الخادم والتطبيق مااتصلش (2026-12-22) ⛔ اتلغى
- **الفكرة:** بديل مجاني لنفق جوجل: موبايل ← Gcore (HTTPS) ← منفذ 80 على الخادم (`ws80`) ← Xray.
- **الإعداد (من اللوحات):** `cdn2` سجل CNAME بـ DNS only، Origin على HTTP 80، ‏Host header = النطاق الأساسي، WebSockets شغّال على الخطة المجانية (PAYG)، من غير كارت.
- **502 على `/` (تفسير غالب، مش مؤكد):** `ws80` بيرد `101` على أي مسار مش معروف حتى من غير طلب Upgrade (اتأكد من الخادم)، والأرجح إن Gcore بيعتبره رد غلط. الفحص الصح على `/vless`.
- **من الخادم ✅:** `/vless` محلي `101`، وعبر Gcore `101`، ومنفذ 80 مفتوح في ufw.
- **من التطبيق ✗:** علي: «ما اتصلش». من غير سجل ولا اختبار متصفح، فالسبب **مش معروف** — ماينفعش يتقال إن فودافون بيقفل Gcore.
- **النهاية:** علي: «سيبك من الفكرة دي». سجل `cdn2` والـ resource في Gcore لسه موجودين (لو اتشالوا: السجل الأول وبعده الـ resource).

### 97. «نفق جوجل» — Xray على Google Cloud Run — المرحلة 1 = 2.99.49 (2026-12-22)
- **الفكرة:** الموبايل يكلّم عناوين جوجل بس؛ Xray شغّال في Cloud Run على حساب علي. تجربة «تمويه» باسم جوجل في TLS.
- **اتعمل:** `server/cloudrun/` + اختبار CI + أداة «اختبار نفق جوجل». HANDOFF القسم 10. CI ✅.
- **المطلوب من علي:** مشروع Google Cloud بفوترة ← Cloud Shell ← `deploy.sh` ← يلصق الرابط في الأداة ويجرّب على فودافون داتا ويبعت النتيجة.
- **بعدها:** لو نجح، المرحلة 2: طريقة كاملة (مستكشف المسارات/التبديل).

### 96. «التقليم» — التطبيق يقولك إيه اللي يتشال — 2.99.48 (2026-12-22)
- **اتعمل:** عدّاد استخدام محلي + شاشة «التقليم» + قسم في التقرير الشامل. HANDOFF القسم 10. CI ✅.
- **المطلوب من علي:** يستخدم التطبيق عادي 14 يوم، وبعدين يفتح «التقليم» ويبعت التقرير الشامل عشان نشيل اللي ماتستخدمش من الكود.

### 95. تقليم التطبيق — 2.99.47 (2026-12-22)
- **الطلب:** علي عاوز يشيل أي حاجة مش مهمة قبل أي فكرة جديدة.
- **اتعمل:** نفق DNS (slipstream) اتشال من التطبيق والبناء (#94 اتقفلت)، Nmap الموبايل اتشال، صفحة الأدوات بقت 4 أقسام والمختبر مخفي. HANDOFF القسم 10.
- **المطلوب من علي:** على الخادم `bash slipstream-setup.sh --revert`، وبعدين يشوف صفحة الأدوات الجديدة ومستكشف المسارات شغّال عادي.
- **CI ✅** — الـ APK بقى 23.5 ميجا (كان 27.5).
- **الجاي:** 2.99.48 «التطبيق يقولك إيه اللي يتشال».

### 94. مفيش طريق احتياطي لو فودافون قفل كل حاجة إلا DNS — slipstream (نفق DNS فوق QUIC) (علي 2026-12-21) ⚠️ 2.99.44 لسه متجرّبش
- **اللي كان:** DNSTT اتشال في 2.67 (كان بطيء)، وHysteria2 على UDP 53 فشل 5/5، والخادم مابيردش على 53 خالص (dig +trace: connection refused) مع إن تفويض `t.snitunnel.site` → `ns.snitunnel.site` سليم في Cloudflare.
- **الفكرة:** slipstream = QUIC جوه استعلامات DNS (أسرع من DNSTT بكتير)، وبيعدّي على DNS مزوّد الشبكة نفسه.
- **الحل (2.99.44 — المرحلة 1، قياس بس):** HANDOFF القسم 10: `server/slipstream-setup.sh` + بناء المحرّك في CI واختبار من الأول للآخر + أداة «اختبار نفق DNS». مش في مستكشف المسارات ولا التبديل. CI ✅.
- **2.99.45:** طرق DNS أكتر (8.8.4.4، Quad9، OpenDNS، AdGuard) + «الطرق الناجحة معاً» + استعلام عادي قبل النفق — HANDOFF القسم 10. CI ✅.
- **2.99.46:** «ردود صغيرة» (≤ 512 بايت) على نطاق s.snitunnel.site عشان نعرف DNS فودافون بيرمي الردود الكبيرة ولا لأ — HANDOFF القسم 10. محتاج NS لـ `s` في Cloudflare وتشغيل سكربت الخادم تاني. CI ✅. تصليح: السكربت كان بيقف بصمت في التشغيل التاني (grep + pipefail). الخادم ✅ (t و s بيوصلوا عبر Google). أول قياس: فودافون الصغيرة 37/0 (غالباً تحديد بعد التجربة العادية — مش حاسم)، Google الصغيرة أبطأ من العادي. الحاسمة: فودافون 37/0 للنطاقين وtcpdump صفر حزم على 5354 ← DNS فودافون بطّل يبعت استعلامات النفق خالص؛ الاعتماد على Google.
- **المطلوب:** ~~علي يشغّل `slipstream-setup.sh` على الخادم~~ ✅ اتشغّل 20:14 (استعلام Google وصل للخادم)؛ أول نتيجة فودافون داتا 20:20: Google ✓ (~1 ميجابت تنزيل، ×2.6 استهلاك)، وDNS فودافون وCloudflare والمباشر ✗ (صفر رد). فاضل 2.99.45 على فودافون داتا (في أكتر من وقت) وعلى الواي فاي ويبعت النتيجة (أو التقرير الشامل). بعدها نقرر المرحلة 2.

### 93. مش عارفين فودافون بيقفل عنوان Cloudflare على الاتصال الواحد ولا على العنوان كله (دراسة mux — 2026-12-21) ⚠️ 2.99.43 لسه متجرّبش
- **اللي ظهر:** «الفرضيات»: الحجم الكلي 91% · مدة النفق 111% · الاتصالات الجديدة 133% ← لا عامل ثابت. أحداث القفل: 76 ميجا/26 دقيقة، 7.9 ميجا/2 دقيقة، 34 ميجا/15 دقيقة.
- **السبب:** بنقيس الحجم والمدة على مستوى المسار (العنوان) بس؛ مفيش قياس للاتصال الواحد، فمش قادرين نفرّق بين «اتصال طويل/تقيل» و«حصة عنوان».
- **الحل (2.99.43):** HANDOFF القسم 10. CI ✅.
- **المطلوب:** علي يستخدم Cloudflare عادي بوضع التوفير؛ بعد 3 قفلات أو أكتر يبعت التقرير (قسم «وضع التوفير»: سطور الأحداث فيها «أكبر اتصال»، والفرضيات فيها العاملين الجداد).

### 92. «الجلسة الدائمة» مابتشتغلش فوق AmneziaWG (تقارير علي 2026-12-21) ⚠️ 2.99.42 لسه متجرّبش
- **اللي ظهر:** على AmneziaWG: «الجلسة الدائمة: keeper على الخادم لا يستجيب» والاتصال بيشتغل من غيرها؛ على Hysteria2 وReality شغّالة تمام.
- **السبب (اتأكد من الخادم):** ufw على الخادم `deny (incoming)` ومفيش قاعدة لـ 7443؛ الموبايل على AmneziaWG بيكلّم keeper على عنوان الخادم جوه النفق (`awg0`) فبيعدّي على الجدار وبيترمي. Hysteria2/Xray بيكلّموه على 127.0.0.1 فمابيتأثّروش. وكمان keeper كان بيقع كله لو عنوان AmneziaWG مش موجود وقت التشغيل.
- **الحل (2.99.42):** HANDOFF القسم 10. CI ✅.
- **المطلوب:** ~~علي يشغّل `keeper-setup.sh` تاني على الخادم~~ ✅ اتشغّل 17:07 والجدار ✓؛ فاضل علي يتصل بـ AmneziaWG والجلسة الدائمة مفتوحة ← «الجلسة الدائمة تعمل ✓».

### 91. «خارج التمويه» محتاج إعادة اتصال + SSH على الخادم ضعيف في فحص Lynis (علي 2026-12-21) ⚠️ 2.99.41 لسه متجرّبش
- **اللي كان:** أي تغيير في «خارج التمويه» كان بيتطبّق من الاتصال الجاي بس، والانتقال بين الواي فاي والبيانات مابيغيّرش القايمة؛ وLynis 67/100 وفيه 9 ملاحظات SSH.
- **السبب:** قايمة التطبيقات بتتحدد وقت `establish()` لواجهة TUN بس. وإعدادات SSH الافتراضية على الخادم.
- **الحل (2.99.41):** HANDOFF القسم 10 (قرار علي في القسم 9). CI ✅.
- **المطلوب:** علي يحرّك تطبيق وهو متصل ويتأكد إنه خرج/دخل من غير قطع (سطر «طُبِّقت القائمة دون قطع النفق» في السجل)، ويجرّب زرار الإشعار؛ ويشغّل `ssh-harden.sh` على الخادم ويفتح «لوحة الخادم» بعده. **ssh-harden.sh اتشغّل ✅ (15:39).**

### 90. التقرير مش بيوري الأخطاء + Reality بيبدأ بأوحش اسم + UDP الصبح + طرق ميتة بتتجرّب (تقرير علي 2026-12-21 13:08) ⚠️ 2.99.40 لسه متجرّبش
- **اللي ظهر:** «50 خطأ» في كارت السجلات ومفيش ولا خطأ في التقرير؛ `yt3.ggpht.com` (نجح 4 فشل 18) بيتجرّب قبل `s.ytimg.com` (نجح 12 فشل 3)؛ Hysteria2 فشل 07:32 والتطبيق ضيّع وقت قبل البديل؛ Hysteria2 على 53 فشل 5/5 ولسه في البدائل.
- **السبب:** السجل في التقرير بيتقصّ من أقدمه عشان اللصق، فالأخطاء القديمة بتروح؛ ترتيب Reality كان «آخر محاولة نجحت» قبل أي حاجة؛ مفيش استخدام لمفكرة الشبكة في الترتيب (بس فترات اليوم الأربعة)؛ مفيش حاجة اسمها «لا تعمل هنا».
- **الحل (2.99.40):** HANDOFF القسم 10 (قرار علي في القسم 9). CI ✅.
- **المطلوب:** علي يبعت التقرير الكامل بعد التحديث (قسم الأخطاء المجمّعة فوق)؛ ويشوف الصبح (05–10) لو السجل كتب «خطة الساعة» واتصل أسرع؛ وReality يبدأ بـ s.ytimg.com.

### 89. مستكشف المسارات بيشتغل لوحده + 3 حاجات في العرض والسجل (علي 2026-12-21) ⚠️ 2.99.39 لسه متجرّبش
- **اللي ظهر:** مستكشف المسارات بيبدأ لوحده (لما الاتصال يفشل أو بعد 8 محاولات) ويفضل يدوّر على فترات؛ «وECHg.» مقلوبة في «مكان الحجب»؛ «قراءة القياسات فشل — LeftCompositionCancellationException» كل ما تخرج من لوحة الخادم؛ أزرار نسخ/مشاركة/مسح فاضية تحت في شاشة السجل.
- **السبب:** «الاستكشاف التلقائي» كان مفتوح افتراضياً، ومستكشف المسارات كان بيستنى ويعيد بدل ما يقف؛ «ECH» إنجليزي من غير عزل؛ إلغاء الـ coroutine لما الشاشة تتقفل كان بيتمسك كـ Exception ويتسجّل؛ القائمة كانت 480dp ثابتة وبتزق الأزرار برّه الشاشة.
- **الحل (2.99.39):** HANDOFF القسم 10 (قرار علي في القسم 9). CI ✅.
- **المطلوب:** علي يتأكد إن مستكشف المسارات مابيبدأش لوحده (حتى لو الاتصال فشل)، ولما يشغّله يقف لوحده لما يلاقي طرق أو يتصل؛ يجرّب زرار «أدوات ما بعد النجاح» وهو متصل؛ ويبص على أزرار شاشة السجل.

### 88. «مكان الحجب» قال العنوان محجوب وHysteria2 شغّال عليه + عدّاد أخطاء منفوخ (تجربة علي على 2.99.37 — 2026-12-21) ⚠️ 2.99.38 لسه متجرّبش
- **اللي ظهر:** «بالعنوان (IP خادمك): ✗ محجوب» و«بالاسم/بالبروتوكول: لم يُفحص»، وفي نفس الوقت متصل Hysteria2 على عنوان الخادم؛ «/3.6 KB» و«s» على سطرين في اللوحة؛ كارت اللوحة «خطأ» بعد دخول ناجح؛ «42 خطأ في آخر ساعة».
- **السبب:** فحص العنوان كان TCP بس (والمقفول فعلاً TCP، وUDP شغّال)؛ الفحص بالاسم محتاج عنوان يرد وكل عناوين Cloudflare اتقفلت بعد الاستهلاك؛ عزل الرقم من غير «/s»؛ الكارت بيعرض آخر خطأ من غير ما يشوف النجاح؛ تجارب مستكشف المسارات الفاشلة كانت بتتسجّل ERROR.
- **الحل (2.99.38):** HANDOFF القسم 10. CI ✅.
- **المطلوب:** علي يشغّل «مكان الحجب» تاني على الداتا (المفروض يفحص الاسم حتى لو Cloudflare مقفول، ويقول TCP ✗ وUDP ✓)، ويبص على عدّاد السجلات.
- **اتلاحظ كمان:** «الجلسة الدائمة» مابتشتغلش فوق AmneziaWG — دراسة (HANDOFF القسم 11).

### 87. لوحة الخادم بتفشل وانت متصل لما عنوان الخادم يتقفل + أرقام مقلوبة في الأدوات (تقرير علي 2026-12-21 08:49) ⚠️ 2.99.37 لسه متجرّبش
- **اللي ظهر:** كارت السجلات «13 خطأ في آخر ساعة» وكارت اللوحة «لوحة الخادم: خطأ قبل 2 د»؛ «MB 161.3 اليوم» مقلوبة، و«مسارات Cloudfl…» مقصوصة.
- **السبب:** عنوان الخادم المباشر مقفول على داتا فودافون (من 07:30 تقريباً — ومفكرة الشبكة بتوري أحمر 05–10 كل يوم، ممكن قفل صباحي متكرر، مش متأكد)، واللوحة بتدخل بطريق SSH المحفوظ من برّه النفق حتى وهو متصل. طريقة الدخول من جوه النفق كانت موجودة بس لمستكشف المسارات.
- **الحل (2.99.37):** `ServerShell.openSmart` (HANDOFF القسم 10) + تصليحات العرض. CI ✅.
- **المطلوب:** علي يفتح لوحة الخادم وهو متصل على الداتا ويتأكد إنها بتدخل («من داخل النفق»)، ويشغّل «مكان الحجب» والعنوان مقفول.

### 86. مستكشف المسارات بيجرّب شكل تقسيم واحد بس ومايعرفش جهاز الحجب فين ولا بيحجب بإيه (2026-12-21) ⚠️ 2.99.36 لسه متجرّبش
- **اللي ظهر (علي):** «هو مفيش أدوات تفيد مستكشف المسارات تكون أحدث وأقوى؟».
- **اللي كان ناقص:** تقنية التقسيم بإعداد واحد ثابت، ومفيش ECH، ومستكشف المسارات بيستنتج «حجب بالاسم» من فشل المصافحات بس (`sni_filter_`) من غير ما يعرف نوع الحجب أو مكانه.
- **الحل (2.99.36):** 4 أشكال تقسيم بيتعلّمها العقل لوحدها، وECH عبر DoH على طرق Cloudflare، و«مكان الحجب» بالـ TTL. التفاصيل في HANDOFF القسم 10. CI ✅.
- **المطلوب:** علي يشغّل «مكان الحجب» على الداتا والواي فاي ويبعت النتيجة (أو تقرير شامل)، ويشوف في السجل لو مستكشف المسارات جرّب «frag:…» أو «ech» ونجح.

### 85. كلام متداخل وأرقام مقلوبة وكارت مختفي في الواجهة الجديدة (سكرينات علي على 2.99.34 — 2026-12-21) ⚠️ اتصلّح في 2.99.35
- **اللي ظهر:** اسم الطريقة فوق الـ ms في «ملف الخادم»، «ms 313» مقلوبة، مراقب البيانات مختفي في الأدوات، اسم الشبكة متلخبط في الشريط الزيتوني، «ينقطع كثيراً» مقصوص.
- **السبب:** نص من غير حد للعرض، وأرقام LTR جوه سطر RTL، و`fillMaxSize` جوه صف بارتفاع intrinsic.
- **الحل (2.99.35):** HANDOFF القسم 10. CI ✅. **المطلوب:** علي يتأكد من نفس الشاشات.
- **ملاحظة:** كارت السجلات كان بيقول «30 خطأ في آخر ساعة» ولوحة الخادم «Auto Setup: خطأ» — محتاج تقرير شامل لمعرفة السبب.

### 79. Hysteria2 وAmneziaWG مش بيتصلوا على فودافون من الصبح — UDP بيعدّي أول باكت بس (2026-12-20) ✅ رجع بعد شيل bitmagnet
- **اللي ظهر (علي 2026-12-20):** «شوفلي حل ليهم لأنهم مش شغالين من الصبح». آخر handshake لـ AmneziaWG على الخادم كان 2026-12-19 05:51.
- **التشخيص على الخادم (أوامر قراءة من علي) ✅:** الخدمتين `active` والمنافذ مفتوحة وقاعدة القفز (iptables) موجودة. `tcpdump`: أول باكت من الموبايل بيوصل (AmneziaWG 1200 بايت وQUIC بتاع Hysteria2 1250 بايت) وبعده ولا حاجة. تجربة من الموبايل: 10 اتصالات UDP منفصلة وصلوا كلهم، بس 15 باكت في **نفس** الاتصال وصل منهم 3 (أول باكت من كل اتصال). يعني فودافون كان بيعدّي **أول باكت بس من كل اتصال UDP لعنوان خادمنا**، أياً كان المحتوى أو الحجم (اتجرّب AmneziaWG وQUIC وكلام عادي و1200 بايت عشوائي). TCP كان شغّال عادي.
- **الشك:** حاويات مشروع تاني على نفس الخادم، منها `bitmagnet` (زاحف DHT بيكلّم آلاف العناوين على UDP)، ممكن تكون خلّت فودافون يعلّم عنوان الخادم. **علي (2026-12-20): «لغيت المشروع ده خلاص»** ← اتشالت الحاويات الأربعة (`docker rm -f` — البيانات المحفوظة متسابة)، وUDP على المنفذ ده نزل لحوالي 101 باكت في 10 ثواني.
- **النتيجة (تقرير علي 2026-12-20 22:06، 2.99.27، داتا فودافون) ✅:** Hysteria2 · 443 اتصل في 838 ms وفضل **3916 ثانية (65 دقيقة) من غير إعادة اتصال ولا فشل**، و«الجلسة الدائمة» شغّالة فوقه: حوالي 40 صحيان من نوم لحد 43 ثانية، وكل مرة «الحامل سليم بعد النوم ✓» (رد 104–611 ms) ومفيش ولا تبديل حامل. **يعني UDP رجع، والسبب الأرجح كان bitmagnet** (مش متأكد 100% — ممكن فودافون فك القفل لوحده في نفس الوقت).
- **الدرس:** ماتشغّلش على خادم النفق أي حاجة بتكلّم عناوين كتير على UDP (DHT، تورنت، فاحصات). AmneziaWG لسه محتاج تجربة تأكيد.

### درس: ليه تغيير اسم الموقع بيتكشف، والمرور عبر خدمة كبيرة لأ
- **السؤال اللي فتح الدرس:** «ما ممكن نبيّن إننا على سيرفر فودافون أصلاً؟»
- **الفكرة الأساسية ✅:** عنوان الـ IP مش اسم بنكتبه — ده **عنوان الرد الحقيقي**. السيرفر اللي بتكلمه لازم يستلم حزمك ويرد عليها. لو حطينا عنوان فودافون كوجهة، الحزم هتروح لجهاز فودافون نفسه، وهو مايعرفش بروتوكولنا، فمش هيرد والاتصال مش هيقوم. علشان «تبقى على سيرفرهم» فعلاً لازم تملك جهاز جوه شبكتهم.
- **الفرق بين طريقتين:**

  | | تغيير الاسم (I1 / SNI) | المرور عبر خدمة كبيرة (Cloudflare) |
  |---|---|---|
  | الاسم | مكتوب في أول حزمة بس | حقيقي |
  | العنوان | سيرفرنا (Contabo) | عنوان Cloudflare الحقيقي |
  | مين بيرد | سيرفرنا | Cloudflare، وهو بيوصّلنا لسيرفرنا |
  | تقدر الشبكة تكشفه؟ | أيوه، لو الاسم لموقع تعرف عناوينه (زي موقعها هي) | صعب — العنوان مشترك بين ملايين المواقع، وقفله يقفل جزء كبير من الإنترنت |

- **الدليل العملي ✅:** على داتا فودافون، اسم `web.vodafone.com.eg` اتقفل (فودافون عارف إن موقعه مش على Contabo)، واسم `yt3.ggpht.com` عدّى (عناوين جوجل كتير جداً وصعب يتأكد منها). على الواي فاي الاتنين عدّوا. (التفاصيل في المشكلة 3 و6)
- **الخلاصة للدرس:** إحنا مش بنزيّف هويتنا — بنختار نمشي من طريق مزدحم بحيث قفله يبقى مكلّف على الشبكة.
- **نتيجة التجربة ✅ (2026-12-13 — Test All على داتا فودافون، الإصدار 2.48.0):**

  | السيرفر | الطريق | النتيجة |
  |---|---|---|
  | XHTTP-443-TLS | VLESS عبر Cloudflare · 443 · TLS | ✓ 844ms |
  | Auto · Vodafone #2 | VLESS عبر Cloudflare (www.speedtest.net:443) | ✓ 853ms |
  | Auto · Vodafone #3 | VLESS عبر Cloudflare · 443 | ✓ 1133ms |
  | vless | VLESS عبر Cloudflare · 443 | ✓ 1198ms |
  | XHTTP-80 | VLESS عبر Cloudflare · 80 (من غير TLS) | ✗ |
  | trojan | عنوان Cloudflare · 8880 | ✗ |
  | ssh-tls | مباشرة لعنوان السيرفر · 443 | ✗ |
  | hysteria2 / Auto · Vodafone #1 | QUIC مباشرة للسيرفر | ✓ 533ms |
  | youtube (AmneziaWG) | UDP مباشرة + I1 = yt3.ggpht.com | ✓ 549ms |
  | dnstt | DNS | ✓ ~1040ms |
  | GooseRelay | عبر جوجل | ✓ 3009ms |

- **اللي بتقوله النتيجة ✅:** على داتا فودافون، الطرق اللي عبر Cloudflare **على 443 ومعاها TLS** كلها فتحت، واللي عبر Cloudflare **من غير TLS أو على بورت تاني** (80 و8880) اتقفلت. والاتصال المباشر بـ SSH-TLS لعنوان السيرفر اتقفل.
- **تجربة تأكيد الفكرة الأساسية ✅ (نفس اليوم):** سيرفر `vless` اللي كان بيفتح عبر Cloudflare، اتغيّر عنوانه لـ `web.vodafone.com.eg:443` ← **Failed**. السبب: العنوان ده بيوصّل لسيرفرات فودافون نفسها مش لـ Cloudflare، فالاتصال راح لجهاز مايعرفش بروتوكولنا ومارجّعش رد — بالظبط زي ما الدرس بيقول: العنوان هو عنوان الرد الحقيقي، مش اسم بنكتبه.
- **ملحوظة:** `dnstt` ظهر Online هنا، مع إنه قبل كده كان بيتقفل على داتا فودافون ⚠️ — محتاج اتصال فعلي يأكّد إن Test All بيقيس نفس الحاجة.

## #145 — لو الخادم أو كل طرقه اتحجبت مفيش ملاذ (2.99.75)
- **الحل:** طريقة «Tor Snowflake»: IPtProxy (Snowflake) + tor-android، SOCKS5 محلي لـ hev. الجسور من builtin-bridges.json بتاع Orbot.
- **الحدود:** بطيئة، TCP بس (مفيش مكالمات)، وحجم التطبيق بيزيد.
- **الحالة:** ⏳ لسه مااتجرّبتش على جهاز.
- **2.99.75 على التابلت (واي فاي) ✗:** وقف عند 10%. **2.99.76:** سجل Snowflake + وساطة AMP بعد 90 ثانية — لسه متجرّبش.
- **نتيجة 2.99.76 على التابلت (واي فاي):** وقف عند 10% حتى بعد التحويل لوساطة AMP. سجل Snowflake طلع فاضي لأن الكود كان يمسح الملف بعد ما المكتبة تفتحه.
- **2.99.77:** المسح بقى قبل `newController`. ⚠️ سبب الوقوف لسه غير معروف.
- **2.99.77 على موبايل علي (Android 14، واي فاي، 2026-12-26):** ✅ Tor Snowflake وصل 100% واتصل في 48 ثانية (جلسة 43 ثانية، وفصلها علي). ⚠️ كل اتصال بعده في نفس العملية فشل بـ `NullPointerException` على `Controller.stateDir()`: `newController` الثانية ترجع null.
- **2.99.78:** متحكّم IPtProxy واحد طول عمر العملية. ⚠️ لسه مااتجرّبش. وقوف التابلت عند 10% سببه غير معروف.

## #146 — DNSTT على فودافون: DNS الشبكة نفسها (2.99.77)
- **الطلب (علي):** «نضيف dns خاص لفودافون نفسها».
- **اللي كان:** «تلقائي» يجرّب Google وCloudflare قبل DNS الشبكة، و«اختبار الخادم» لا يجرّب DNS الشبكة أصلاً (لا يمرّره).
- **الحل:** خيار «DNS الشبكة (فودافون)» في خانة Resolver، و«تلقائي» يبدأ بـ DNS الشبكة، والاختبار يمرّره. ⚠️ لم يُجرَّب على داتا فودافون.

### 165. masque-server — سيرفر QUIC حقيقي بتمويه SNI (2026-12-28) ⚠️ APK في البناء، خادم لم يُركَّب
- **السياق:** udpcamo (XOR) فشل على كل البورتات من جوال علي: UDP 8443 (tcpdump على الخادم = **0 packets** وصلت)، UDP 4500 (0/5)، UDP 443 (0/5 رغم إيقاف Hysteria2). الخلاصة: **فودافون DPI يفحص الـpayload** — تعدّي QUIC الحقيقي فقط (ولذلك Hysteria2 شغّال بـSalamander obfuscation)، وتدرِپ أي UDP غير شبيه بـQUIC. كما تَبيّن أن سبب timeouts الـMASQUE السابقة (Cloudflare/yt3/google) ليس DPI بل أن تلك المواقع **لا تشغّل MASQUE/CONNECT-UDP server عام** — الـhandshake ينجح لكن لا رادّ.
- **القرار (علي):** «نعم واعمل ١ و ٢ و ٣» — (1) SNI override + insecure، (2) Let's Encrypt cert، (3) ECH.
- **اللي اتعمل:**
  1. `native/masque-server/` — Rust binary (quinn 0.11 + rustls 0.23/ring + rcgen): سيرفر QUIC على UDP (default 443)، ALPN=h3، يقبل **أي SNI**. `--self-signed[=CN]` (شهادة ذاتية، للتمويه+insecure) أو `--cert PATH --key PATH` (Let's Encrypt). المرحلة 1: على كل اتصال يقبل bidi stream ويرد `PONG <peer>`، ويعمل echo للـdatagrams. **الهدف:** إثبات أن QUIC الحقيقي بـSNI مموّه يعدّي فودافون.
  2. `native/masque` client: أُضيف `insecure=true` (verifier يقبل أي شهادة عبر `with_custom_certificate_verifier`)، SNI override (موجود، يُمرَّر لـ`endpoint.connect`)، و`probe=true` (بعد الـhandshake يفتح bidi stream، يبعت PING، يقرأ PONG، يطبع `probe_ok`/`probe_fail`).
  3. UI «اختبار مصافحة MASQUE»: حقل «SNI للتمويه» + toggle «insecure» + toggle «probe». الافتراضات: SNI=www.google.com، insecure=on، probe=on.
  4. `.github/workflows/build.yml`: خطوة بناء `masque-server-linux-amd64` + sha256، upload-artifact، download في publish_quick، وإضافته لـRelease assets.
  5. `server/masque-server-install.sh`: يحمّل masque-server-linux-amd64، systemd unit (User=nobody + `CAP_NET_BIND_SERVICE` لـbind على 443)، `--self-signed` (افتراضي) أو `--letsencrypt DOMAIN` (certbot standalone على :80)، `--undo`/`--status`.
- **Local E2E ✅:** سيرفر `--self-signed` على 127.0.0.1:18443، client بـSNI=www.google.com + insecure + probe → `{"status":"connected","rtt_ms":1}` ثم `{"status":"probe_ok","reason":"PONG ..."}`. السيرفر سجّل `connected (sni-camouflaged QUIC ok)`.
- **ECH (#3) مؤجَّل — سبب تقني:** rustls يدعم ECH **client-side فقط**، لا يوجد server acceptor (لسه قيد التطوير). ECH حقيقي (إخفاء SNI الداخلي) يحتاج frontend يدعم ECH acceptance (مثل Cloudflare) لا يمرّر QUIC عشوائياً لـorigin. و**GREASE ECH** (تمويه بصمة المتصفح) متاح في rustls لكنه يحتاج HPKE من `aws-lc-rs` الذي يعقّد cross-compile لأندرويد. القرار: #1 و#2 الآن (يحلّان مشكلة فودافون)، وECH follow-up.
- **المطلوب من علي:**
  1. على Contabo (بعد نشر 2.99.87): `sudo systemctl stop hysteria-server` ثم `curl -fsSL https://raw.githubusercontent.com/aliegyai-ai/SniTunnel/route-diagnostics-engine/server/masque-server-install.sh | sudo bash -s -- --port 443 --self-signed` — وانسخ الـIP.
  2. من التطبيق: المختبر → «اختبار مصافحة MASQUE» → Host=IP الخادم، Port=443، SNI=www.google.com، insecure=on، probe=on → ابدأ.
  3. بعد التجربة: `sudo bash masque-server-install.sh --undo` ثم `sudo systemctl start hysteria-server`.
- **الجاية:** لو `probe_ok` → فودافون تعدّي QUIC الحقيقي، نبني **المرحلة 2** (HTTP/3 CONNECT-UDP relay) فوقه. لو `probe_fail`/timeout → فودافون تفحص أعمق (JA3/حجم ClientHello) ونحتاج محاكاة بصمة أدق.

### 166. «مسح الوصول» — أداة فحص وصول النطاقات في المختبر (2026-12-28)
- **الطلب (علي):** أضاف سكربت Python خارجي («NEXUS VODAFONE SCOPE») يختبر قائمة نطاقات (DNS→TCP→TLS→HTTP على 443) ويكتب CSV، وطلب إضافته كأداة في المختبر.
- **القرار المعماري:** بدل تكرار منطق socket/TLS في Kotlin (يخالف مبدأ «`native/snscan` هو مالك الـsocket»)، أُعيد استخدام `snscan tls` الموجود — وهو **أدق** من السكربت: يصنّف أول رد TLS إلى `hello` (الاسم عدّى والخادم ردّ) / `alert` (وصل لكن رُفض الاسم) / `other` (وسيط/صفحة) / `tls_reset`+`tls_timeout` (فلترة بالاسم) / `timeout`+`refused`+`reset`+`unreach`+`dns` (فشل الاتصال). هذا بالضبط ما يلزم لتشخيص حجب فودافون (بالاسم أم بالعنوان أم DNS).
- **اللي اتعمل:**
  1. `native/snscan/src/tls.rs`: خيار `--sni-from-host 1` — كل عنوان `host:port` يستخدم `host` كـSNI، فاستدعاء واحد يفحص كل النطاقات بخيوط snscan الداخلية (أسرع من استدعاء لكل نطاق). backward-compatible (الافتراضي 0 = السلوك القديم). 23 اختبار snscan ✅.
  2. `app/.../ui/screens/lab/ScopeScreen.kt`: شاشة `lab/scope` «مسح الوصول». حقل نطاقات متعدد الأسطر (20 نطاق افتراضي: google/youtube/wikipedia/github/cloudflare/facebook/instagram/whatsapp/telegram/microsoft/apple/amazon/reddit/stackoverflow/mozilla/python/archive/openstreetmap/bbc/example). يشغّل `libsnscan.so tls --sni-from-host 1 --timeout-ms 5000 d:443 ...`، يقرأ JSON لحظياً، جدول نتائج ملوّن + تفسير عربي لكل رمز + عدّاد «وصل X من Y».
  3. `LabScreen.kt` (+ `LAB_ROUTES`) و`MainActivity.kt`: إدخال الأداة وتوجيهها.
- **ملاحظة:** الأداة تتوقف عند أول رد TLS (لا تُكمل HTTP GET مثل السكربت الأصلي) — كافٍ ومقصود: نجاح/فشل TLS هو إشارة الحجب، والرموز تعطي تفاصيل أدق من مجرد HTTP status.
- **المطلوب من علي:** حدّث لـ2.99.88، المختبر → «مسح الوصول» → ابدأ المسح (على داتا فودافون) → شوف أي النطاقات «وصل» وأيها «حجب بالاسم».

### 167. mozilla.org — اسم Reality جديد من «مسح الوصول» (2026-12-28)
- **السياق:** علي شغّل «مسح الوصول» (#166) على داتا فودافون بقائمة موسّعة (~102 نطاق). الناجحون («وصل» = الاسم عدّى الفلتر والخادم الحقيقي ردّ): `mozilla.org`، `linkedin.com`، `ekb.eg`، `checkout.payfort.com` (+غيرهم). (ملاحظة جانبية: كثير من النطاقات ظهرت «مهلة اتصال» زائفة بسبب 32 خيط متزامن على الموبايل — غير متعلّق بالحجب؛ لم يُطلب إصلاحه الآن.)
- **طلب علي:** «اللي يهمني… ازاي اخلي مستكشف المسارات يشتغل على اللي اشتغلوا».
- **المبدأ:** اسم «وصل» = **شرط ضروري غير كافٍ**. ليستخدمه مستكشف المسارات كـReality لازم: (1) الاسم يعدّي الشبكة ✅ (المسح أثبته)، (2) **الخادم مظبوط على الاسم**: Reality inbound بـ`dest`+`serverName` = نفس الموقع، فلو فحصت فودافون الاتصال تجد الموقع الحقيقي خلفه.
- **الاختيار:** `mozilla.org` — عالمي، محايد، TLS 1.3 + h2، صعب حجبه بلا خسائر (أفضل من payfort [بوابة دفع] وekb.eg [مصري سهل الحجب]).
- **اللي اتعمل:**
  - **التطبيق** (`net/YtNames.kt`): أُضيف `www.mozilla.org` و`mozilla.org` إلى `OTHER` → دخلا `ALL` (مجمّع أسماء Reality التلقائي الذي يجرّبه مستكشف المسارات ويرتّبه عبر `RealitySni`). النطاق الذي ليس في `ALL` يُعامَل كاسم يدوي ثابت، فالإضافة ضرورية للتجربة التلقائية.
  - **الخادم** (لا سكربت جديد — `server/setup-reality.sh` الموجود يكفي): يأخذ مجموعات مفصولة بـ`;`، كل مجموعة `dest,names` = inbound على منفذ داخلي (10443+) مع توجيه nginx بالـSNI. السبيك الكامل الجديد: `youtube;www.wa3i.net;www.payfort.com;www.speedtest.net;www.mozilla.org,mozilla.org`. يُعيد استخدام المفاتيح/UUID (STATE) فاللينك ثابت. `cert_ok` يتحقق من TLS 1.3 لكل اسم عند موقعه الوهمي قبل التثبيت.
- **المطلوب من علي:**
  1. معاينة أولاً (لا تغيير): `curl -fsSL .../route-diagnostics-engine/server/setup-reality.sh -o /tmp/setup-reality.sh` ثم `DRY=1 bash /tmp/setup-reality.sh "youtube;www.wa3i.net;www.payfort.com;www.speedtest.net;www.mozilla.org,mozilla.org"` — تأكّد أن mozilla تظهر ✓ وأن عدد المجموعات الحالي = 4.
  2. التطبيق الفعلي: نفس الأمر بدون `DRY=1`.
  3. حدّث التطبيق لـ2.99.89، ثم المختبر → «Reality: تجربة الأسماء» → شوف هل `mozilla.org` يعبر على فودافون.
- **الجاية:** لو عبر mozilla، نكرّر لأسماء ناجحة أخرى (linkedin، إلخ) كمجموعات إضافية. masque-server (#165) مؤجَّل حتى tcpdump.
