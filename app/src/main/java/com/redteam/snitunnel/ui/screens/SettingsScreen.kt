package com.redteam.snitunnel.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import androidx.compose.material.icons.filled.*
import com.redteam.snitunnel.ui.components.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: (() -> Unit)? = null, onOpenApps: () -> Unit, onOpenProfiles: () -> Unit = {}, onOpenCamo: () -> Unit = {}) {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var mtu by remember { mutableStateOf(s.mtu.toString()) }
    var dns by remember { mutableStateOf(s.vpnDns) }
    var blockV6 by remember { mutableStateOf(s.blockIpv6) }
    var lan by remember { mutableStateOf(s.bypassLan) }
    var mode by remember { mutableStateOf(s.perAppMode) }
    var confirm by remember { mutableStateOf(s.confirmDelete) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    var batteryOk by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }

    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text("الإعدادات") }, navigationIcon = {
            onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }
        })
    }) { pad ->
        // 2.87 (طلب علي): مفيش سطور شرح تحت كل خيار — شرح كل قسم ورا ⓘ جنب عنوانه
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {

            BackupSection()

            SectionCard("الاتصال", Icons.Filled.Bolt, info = "التبديل التلقائي: إذا فشل الخادم المختار، يجرّب التطبيق أنجح خادمين على الشبكة الحالية. ولا يعمل هذا الإعداد عندما تثبّت طريقة واحدة من السطر الذي تحت زر الاتصال.\n\n" +
                "الصيد التلقائي: إذا فشل الاتصال أو انقطع ولم يرجع، يبحث الصيّاد تلقائياً عن عنوان ومنفذ وطريقة تعمل على الشبكة الحالية (حد ${com.redteam.snitunnel.net.HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت في اليوم لكل شبكة). على الواي فاي يبحث عن أسرع طريق.\n\n" +
                "عقل الصيّاد: يرتّب الصيّاد التركيبات باحتمال نجاح كل مرحلة (الوصول، ثم الاسم، ثم النفق، ثم الثبات) مقسوماً على تكلفتها، ويتعلّم من كل محاولة على كل شبكة، ويعيد الترتيب بعد كل دفعة، ويوقف الجولة مبكراً إن لم يبقَ فيها ما يستحق استهلاك البيانات. عند إيقافه يعود الترتيب القديم ويستمر العقل في التعلّم دون أن يتحكم.\n\n" +
                "متعدد العناوين: يوزّع اتصالات VLESS وTrojan وVMess على 3 عناوين Cloudflare بدل عنوان واحد، ويستبعد العنوان المتعطّل تلقائياً. جرّبه وقارن السرعة.\n\n" +
                "الاتصال عند تشغيل الهاتف: يتصل تلقائياً بالخادم النشط. يمكنك أيضاً إضافة زر SNI Tunnel إلى الإعدادات السريعة، أو الضغط مطولاً على أيقونة التطبيق للاتصال بلمسة واحدة.\n\n" +
                "Hysteria2: اتصال QUIC بشكل Chrome (تجريبي): يجعل اتصال Hysteria2 يشبه اتصال متصفح Chrome، وهو الوضع الافتراضي. أوقفه للتجربة إذا كان الاتصال ينقطع كل بضع دقائق. إذا كنت متصلاً بـ Hysteria2 يُعاد الاتصال تلقائياً لتطبيق التغيير.\n\n" +
                "Hysteria2: مهلة أطول أثناء نوم الهاتف (تجريبي): يبقي اتصال Hysteria2 حياً حتى دقيقتين أثناء نوم الهاتف بدلاً من 30 ثانية، فلا تنقطع الاتصالات المفتوحة ولا تتأخر الإشعارات. يتطلب ضبط الخادم على 120 ثانية. أوقفه إذا توقف Hysteria2 عن الاتصال على شبكتك.\n\n" +
                "الإعدادان السابقان يُطبَّقان أيضاً على طريقة XHTTP عبر HTTP/3 (Cloudflare)، لأنها تستخدم QUIC مثل Hysteria2.") {
                var fb by remember { mutableStateOf(s.autoFallback) }
                SwitchRow("التبديل التلقائي", fb) { fb = it; s.autoFallback = it }
                var hunt by remember { mutableStateOf(s.autoHunt) }
                SwitchRow("الصيد التلقائي", hunt) { hunt = it; s.autoHunt = it }
                var brain by remember { mutableStateOf(s.hunterBrain) }
                SwitchRow("عقل الصيّاد", brain) { brain = it; s.hunterBrain = it }
                var multi by remember { mutableStateOf(s.multiAddress) }
                SwitchRow("متعدد العناوين · تجريبي", multi) { multi = it; s.multiAddress = it }
                var boot by remember { mutableStateOf(s.connectOnBoot) }
                SwitchRow("الاتصال عند تشغيل الهاتف", boot) { boot = it; s.connectOnBoot = it }
                // 2.99.2: تجربة — هل تقليد Chrome هو سبب انقطاع Hysteria2 كل حوالي 3 دقائق على فودافون؟
                val qCtx = LocalContext.current
                var chromeQuic by remember { mutableStateOf(com.redteam.snitunnel.net.HyQuic.chromeParrot) }
                SwitchRow("Hysteria2: اتصال QUIC بشكل Chrome · تجريبي", chromeQuic) {
                    chromeQuic = it; com.redteam.snitunnel.net.HyQuic.set(qCtx, it)
                }
                // 2.99.7: مهلة 120 ثانية — الاتصال لا ينقطع بعد نوم الهاتف (problems.md #59)
                var longIdle by remember { mutableStateOf(com.redteam.snitunnel.net.HyQuic.longIdle) }
                SwitchRow("Hysteria2: مهلة أطول أثناء نوم الهاتف · تجريبي", longIdle) {
                    longIdle = it; com.redteam.snitunnel.net.HyQuic.setLongIdle(qCtx, it)
                }
            }

            SpeedLimitSection()

            SectionCard("الشبكة", Icons.Filled.Lan, info = "MTU: القيمة 1400 مناسبة لمعظم الشبكات. إذا توقفت بعض الصفحات عن التحميل فجرّب 1300.\n\n" +
                "خادم DNS داخل النفق: «تلقائي» يختاره حسب البروتوكول. AdGuard يحجب الإعلانات.\n\n" +
                "حاجب الإعلانات: يغلق طلبات شبكات الإعلانات المعروفة داخل النفق قبل أن تخرج، فيوفّر البيانات ولا يعتمد على DNS. " +
                "يعمل مع VLESS وTrojan وShadowsocks وHysteria2 (محرّك Xray). لا يزيل إعلانات فيديو يوتيوب لأنها تأتي من خوادم الفيديو نفسها.\n\n" +
                "حظر IPv6: يمنع تسرّب الاتصالات خارج النفق عبر IPv6.\n\n" +
                "تجاوز الشبكة المحلية: تتصل الأجهزة المحلية (الموجّه وأجهزة المنزل) مباشرةً دون المرور بالنفق.\n\n" +
                "الوضع الخفيف: يمنع QUIC ويستخدم DNS يحجب الإعلانات لتوفير سعة الأنفاق الضيقة.") {
                ComboField("MTU", mtu, listOf("1500", "1400", "1350", "1300", "1280").map {
                    Opt(it, it, if (it == "1400") "موصى به" else null)
                }, { v -> mtu = v; v.toIntOrNull()?.let { s.mtu = it } }, keyboard = KeyboardType.Number)
                ComboField("خادم DNS داخل النفق", dns, listOf(
                    Opt("", "تلقائي", "حسب البروتوكول"),
                    Opt("1.1.1.1", "Cloudflare", "1.1.1.1"),
                    Opt("8.8.8.8", "Google", "8.8.8.8"),
                    Opt("9.9.9.9", "Quad9", "9.9.9.9"),
                    Opt("94.140.14.14", "AdGuard", "94.140.14.14 — يحجب الإعلانات")
                ), { v -> dns = v; s.vpnDns = v })
                // 2.99.18: حاجب الإعلانات جوه النفق (problems.md #67)
                val ab = com.redteam.snitunnel.net.AdBlock
                var adMode by remember { mutableStateOf(ab.mode().key) }
                ComboField("حاجب الإعلانات", adMode, com.redteam.snitunnel.net.AdLists.Mode.entries.map { m ->
                    Opt(m.key, m.ar, when (m) {
                        com.redteam.snitunnel.net.AdLists.Mode.OFF -> null
                        com.redteam.snitunnel.net.AdLists.Mode.ADS -> "موصى به — ${com.redteam.snitunnel.net.AdLists.ADS.size} نطاق"
                        com.redteam.snitunnel.net.AdLists.Mode.ALL -> "+ ${com.redteam.snitunnel.net.AdLists.TRACKING.size} نطاق تتبع"
                    })
                }, { v -> adMode = v; ab.setMode(ctx, com.redteam.snitunnel.net.AdLists.mode(v)) })
                SwitchRow("حظر IPv6", blockV6) { blockV6 = it; s.blockIpv6 = it }
                SwitchRow("تجاوز الشبكة المحلية", lan) { lan = it; s.bypassLan = it }
                var lite by remember { mutableStateOf(s.liteMode) }
                ComboField("الوضع الخفيف", lite, listOf(
                    Opt("always", "دائماً", "دائماً"),
                    Opt("off", "متوقف", "متوقف")
                ), { lite = it; s.liteMode = it }, allowCustom = false)
            }

            TlsTricksSection()

            SectionCard("باقة البيانات", Icons.Filled.DataUsage, info = "متابعة باقة بيانات الجوال وتوقّع موعد نفادها (شريط في الرئيسية).\n\n" +
                "يُحسب فقط ما يمر عبر النفق وأنت على بيانات الجوال؛ استخدام الواي فاي والتطبيقات المستثناة لا يُحسب.\n\n" +
                "يوم التجديد: يوم تجديد الباقة في الشهر (1–28).") {
                with(com.redteam.snitunnel.DataPlan) {
                    var quota by remember { mutableStateOf(ctx.quotaGb.let { if (it <= 0f) "" else if (it % 1f == 0f) it.toInt().toString() else it.toString() }) }
                    ComboField("الحصة الشهرية (جيجابايت)", quota, listOf("", "10", "20", "40", "60", "100").map {
                        Opt(it, if (it.isEmpty()) "متوقفة" else "$it جيجابايت")
                    }, { v -> quota = v.filter { it.isDigit() || it == '.' }; ctx.quotaGb = quota.toFloatOrNull() ?: 0f },
                        keyboard = KeyboardType.Decimal)
                    NumberComboField("يوم التجديد", ctx.renewDay, listOf(1, 5, 10, 15, 20, 25).map { Opt("$it", "$it") },
                        { ctx.renewDay = it })
                }
            }

            SectionCard("وكيل لكل تطبيق", Icons.Filled.Apps, info = "كل التطبيقات: تمر كلها عبر النفق.\n\nالتطبيقات المحددة فقط: المختارة فقط تمر عبر النفق.\n\n" +
                "تجاوز التطبيقات المحددة: كل التطبيقات ما عدا المختارة.\n\nتُطبَّق التغييرات عند الاتصال التالي.") {
                ComboField("الوضع", mode, listOf(
                    Opt("off", "كل التطبيقات", "تمر كل التطبيقات عبر النفق"),
                    Opt("include", "التطبيقات المحددة فقط", "التطبيقات المختارة فقط"),
                    Opt("exclude", "تجاوز التطبيقات المحددة", "كل التطبيقات ما عدا المختارة")
                ), { mode = it; s.perAppMode = it }, allowCustom = false)
                if (mode != "off") {
                    OutlinedButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                        Text("اختيار التطبيقات (${s.perAppList.size})")
                    }
                }
                // 2.99.34
                OutlinedButton(onClick = onOpenCamo, modifier = Modifier.fillMaxWidth()) {
                    Text("خارج التمويه — قائمة لكل شبكة ›")
                }
            }

            SectionCard("عام", Icons.Filled.Tune, info = "ذاكرة الشبكة: يتذكر التطبيق أي خادم نجح على كل شبكة (Wi-Fi وبيانات كل مشغّل) ليرتّب الخوادم ويقترح الأفضل. إعادة ضبطها تمسح هذا التاريخ.\n\n" +
                "تحسين البطارية: استثناء التطبيق من توفير البطارية يمنع النظام من إيقاف النفق في الخلفية. في هواتف سامسونج أضف التطبيق أيضاً إلى «التطبيقات التي لا تنام أبداً» (الإعدادات ← البطارية ← حدود استخدام الخلفية).\n\n" +
                "منع نوم الهاتف أثناء الاتصال: يُبقي المعالج يعمل طوال الاتصال فلا ينقطع النفق عند إطفاء الشاشة، لكنه يزيد استهلاك البطارية بوضوح. فعّله فقط إذا استمر الانقطاع بعد إطفاء الشاشة. يُطبَّق من الاتصال التالي.\n\n" +
                "الجلسة الدائمة (تجريبية): إذا انقطع الطريق إلى الخادم (نوم الهاتف، أو حجب من الشبكة، أو تبديل طريقة الاتصال) تبقى اتصالات التطبيقات مفتوحة، ويحتفظ الخادم بها حتى 15 دقيقة ثم تُكمل من حيث توقفت. " +
                "تعمل مع Reality وHysteria2 وAmneziaWG وطرق Xray الأخرى، وتتطلب تثبيت keeper على الخادم (server/keeper-setup.sh). إن لم يستجب الخادم يعمل الاتصال كالمعتاد دونها. تمنع QUIC فتنتقل التطبيقات إلى TCP المحمي. يُطبَّق من الاتصال التالي.") {
                OutlinedButton(onClick = onOpenProfiles, modifier = Modifier.fillMaxWidth()) { Text("ملفات الخوادم") }
                SwitchRow("تأكيد قبل حذف خادم", confirm) { confirm = it; s.confirmDelete = it }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    try {
                        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${ctx.packageName}")))
                    } catch (_: Exception) {
                        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }) {
                    Text(if (batteryOk) "✓ تحسين البطارية معطّل" else "تعطيل تحسين البطارية")
                }
                var awake by remember { mutableStateOf(s.keepAwake) }
                SwitchRow("منع نوم الهاتف أثناء الاتصال", awake) { awake = it; s.keepAwake = it }
                var keeper by remember { mutableStateOf(s.keeperOn) }
                SwitchRow("الجلسة الدائمة (تجريبية)", keeper) { keeper = it; s.keeperOn = it }
                var memCleared by remember { mutableStateOf(false) }
                TextButton(onClick = { com.redteam.snitunnel.NetworkMemory.clear(ctx); memCleared = true },
                    modifier = Modifier.fillMaxWidth(), enabled = !memCleared) {
                    Text(if (memCleared) "تم مسح ذاكرة الشبكة" else "إعادة ضبط ذاكرة الشبكة",
                        color = if (memCleared) com.redteam.snitunnel.ui.theme.SigMuted else com.redteam.snitunnel.ui.theme.BrandError)
                }
            }
            LaunchedEffect(Unit) { batteryOk = pm.isIgnoringBatteryOptimizations(ctx.packageName) }

            // 2.87: رقم النسخة هنا (اتشال من الرئيسية)
            Text("SNI Tunnel  v${com.redteam.snitunnel.BuildConfig.VERSION_NAME}", style = com.redteam.snitunnel.ui.theme.MonoStyle,
                fontSize = 12.sp, color = com.redteam.snitunnel.ui.theme.SigMuted,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}


/** حيل TLS العامة لطرق Xray — الصيّاد بيجرّبها لوحده، والقسم ده للي عايز يتحكم بإيده */
@Composable
private fun TlsTricksSection() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val T = com.redteam.snitunnel.net.TlsTricks
    var packets by remember { mutableStateOf(T.fragPackets) }
    var length by remember { mutableStateOf(T.fragLength) }
    var interval by remember { mutableStateOf(T.fragInterval) }
    var mixedAll by remember { mutableStateOf(T.mixedSniAll) }
    val lenOk = T.validRange(length); val intOk = T.validRange(interval)
    fun save() { if (lenOk && intOk) T.save(ctx, packets, length.trim(), interval.trim(), mixedAll) }
    SectionCard("حيل TLS", Icons.Filled.ContentCut, info = "إعدادات Fragment تنطبق على أي طريقة TLS مفعّل فيها Fragment. يجرّب الصيّاد Fragment والحروف المختلطة وبصمة TLS مختلفة تلقائياً إن انقطعت المصافحة.\n\n" +
        "طول التجزئة وفاصلها: رقم أو مدى، مثل 10-30 أو 100-200 (بايت)، و2-8 أو 10-20 (ms).\n\n" +
        "SNI بحروف مختلطة للجميع: كل طرق Xray التي تستخدم TLS تكتب اسم الموقع بحروف مختلطة.\n\n" +
        "Xray لا يدعم Padding لأول حزمة TLS؛ البديل: تغيير بصمة TLS (Fingerprint) من إعداد الطريقة — والصيّاد يجرّبها.") {
        Text("حزم التجزئة", fontSize = 13.sp)
        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T.PACKET_OPTIONS.forEach { o -> FilterChip(selected = packets == o, onClick = { packets = o; save() }, label = { Text(o) }) }
        }
        OutlinedTextField(length, { length = it; save() }, label = { Text("طول التجزئة (بايت)") }, singleLine = true,
            isError = !lenOk, supportingText = if (lenOk) null else ({ Text("اكتب رقماً أو مدى مثل 10-30") }),
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(interval, { interval = it; save() }, label = { Text("فاصل التجزئة (ms)") }, singleLine = true,
            isError = !intOk, supportingText = if (intOk) null else ({ Text("اكتب رقماً أو مدى مثل 2-8") }),
            modifier = Modifier.fillMaxWidth())
        SwitchRow("SNI بحروف مختلطة للجميع", mixedAll) { mixedAll = it; save() }
    }
}

/**
 * 2.94 (طلب علي): حد سرعة الإنترنت لباقي التطبيقات — توفير الباقة + استهلاك هادي مايلفتش النظر.
 * بيتطبّق فوراً (من غير قطع) على طرق Xray وSSH؛ Hysteria2 من أول اتصال جديد؛ AmneziaWG لأ.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedLimitSection() {
    val ctx = LocalContext.current
    val sl = com.redteam.snitunnel.net.SpeedLimit
    var down by remember { mutableStateOf(sl.downKbps(ctx)) }
    var up by remember { mutableStateOf(sl.upKbps(ctx)) }
    var cellOnly by remember { mutableStateOf(sl.cellOnly(ctx)) }
    val netKey = remember { com.redteam.snitunnel.NetworkMemory.current(ctx).first }
    SectionCard("حد السرعة", Icons.Filled.Speed, info = "يحدّ سرعة الإنترنت التي يمر بها التطبيق إلى باقي تطبيقات الهاتف، للتطبيقات كلها معاً.\n\n" +
        "لماذا: الفيديو (يوتيوب وفيسبوك) يخفض جودته تلقائياً حين تقل السرعة، فيستهلك باقة أقل، ويبقى الاستهلاك هادئاً. أما تنزيل ملف فحجمه لا يتغير، لكنه يأخذ وقتاً أطول.\n\n" +
        "يعمل فوراً ومن دون قطع الاتصال مع طرق VLESS وTrojan وVMess وShadowsocks 2022 وReality وSSH. Hysteria2: من الاتصال التالي (وأقل حد له 0.53 ميغابت/ث). " +
        "AmneziaWG: لا يمكن تحديد سرعته.\n\n" +
        "الصيّاد وأدوات القياس لا يتأثرون بالحد.") {
        Text("التنزيل (ميغابت/ث)", fontSize = 14.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            sl.CHOICES_KBPS.forEach { k ->
                FilterChip(selected = down == k, onClick = { down = k; sl.setDown(ctx, k) }, label = { Text(sl.chip(k)) })
            }
        }
        Text("الرفع (ميغابت/ث)", fontSize = 14.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            sl.CHOICES_KBPS.forEach { k ->
                FilterChip(selected = up == k, onClick = { up = k; sl.setUp(ctx, k) }, label = { Text(sl.chip(k)) })
            }
        }
        SwitchRow("على بيانات الجوال فقط", cellOnly) { cellOnly = it; sl.setCellOnly(ctx, it) }
        val active = (down > 0 || up > 0) && (!cellOnly || netKey.startsWith("cell"))
        Text(when {
            down == 0 && up == 0 -> "بلا حد"
            !active -> "غير مفعّل على هذه الشبكة (الواي فاي بلا حد)"
            else -> "مفعّل الآن: ↓ ${sl.mbps(down)} · ↑ ${sl.mbps(up)}"
        }, fontSize = 12.sp, color = com.redteam.snitunnel.ui.theme.SigMuted)
        // 2.99.11: وضع التوفير على طرق Cloudflare (problems.md #63)
        val cs = com.redteam.snitunnel.net.CfSaver
        var saver by remember { mutableStateOf(cs.enabled(ctx)) }
        SwitchRow("وضع التوفير على طرق Cloudflare", saver) { saver = it; cs.setEnabled(ctx, it) }
        val cp = com.redteam.snitunnel.net.CfPolicy
        Text("على بيانات الجوال فقط، ولطرق Cloudflare عبر TCP: يتعلّم حدّ كل عنوان ومدة إغلاقه مما يحدث فعلاً، ويوزّع الاستهلاك " +
            "بين العناوين وينتقل قبل أن تنفد الحصة، ويحدّد السرعة تلقائياً (↓ ${sl.chip(cp.FLOOR_KBPS)}–${sl.chip(cp.CEIL_KBPS)} · ↑ ${sl.chip(cp.UP_KBPS)} ميغابت/ث، " +
            "أو حدّك إن كان أقل) بحيث لا ينفد الاحتياطي، ويقدّم الرسائل والتصفح على الفيديو والتحميل. التفاصيل في «المختبر ← مسارات Cloudflare».",
            fontSize = 12.sp, color = com.redteam.snitunnel.ui.theme.SigMuted)
    }
}

