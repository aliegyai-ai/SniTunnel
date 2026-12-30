package com.redteam.snitunnel.ui.screens

import android.os.PowerManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.AdBlock
import com.redteam.snitunnel.net.AdLists
import com.redteam.snitunnel.net.CfPolicy
import com.redteam.snitunnel.net.CfSaver
import com.redteam.snitunnel.net.HyQuic
import com.redteam.snitunnel.net.SpeedLimit
import com.redteam.snitunnel.net.TlsTricks
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*

/**
 * 2.99.73 (علي وافق على المعاينة، problems.md #143): 4 أقسام للحاجات اليومية، والفني كله تحت «متقدم» وهو مقفول.
 * مفيش إعداد اتشال ولا اتغيّرت قيمته الافتراضية: المكان والشكل بس. القيمة بتتعرض باسمها المفهوم (SetPick)، والشرح ورا ⓘ لكل قسم.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: (() -> Unit)? = null, onOpenApps: () -> Unit, onOpenProfiles: () -> Unit = {}, onOpenCamo: () -> Unit = {}, onOpenHealth: () -> Unit = {}, onOpenRde: () -> Unit = {}, onEditWay: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    var advanced by rememberSaveable { mutableStateOf(false) }

    com.redteam.snitunnel.ui.components.ProvideTint(com.redteam.snitunnel.ui.screens.lab.PageTint.of("الإعدادات")) {
    Scaffold { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            com.redteam.snitunnel.ui.components.CamoBand("الإعدادات", onBack, subtitle = "SNI Tunnel v${com.redteam.snitunnel.BuildConfig.VERSION_NAME}")
            ConnectGroup()
            com.redteam.snitunnel.ui.components.DualSettings(remember { com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.value }, onEditWay)
            SpeedGroup()
            AppsGroup(onOpenApps, onOpenCamo)
            CareGroup(onOpenHealth, onOpenProfiles)
            FoldRow("متقدم", "الشبكة، والتجارب، وتقنيات TLS", advanced) { advanced = !advanced }
            if (advanced) { NetGroup(); LabGroup(); TlsGroup(); ResetMemory() }
            // 2.87: رقم النسخة هنا (اتشال من الرئيسية)
            // 2.99.90 (#170): حالة تطوير المكوّنات اتنقلت من المختبر لهنا (صفحة معلومات، مش أداة)
            TextButton(onClick = onOpenRde, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("حالة تطوير المكوّنات", fontSize = 13.sp) }
        }
    }
    }
}

@Composable
private fun ConnectGroup() {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var fb by remember { mutableStateOf(s.autoFallback) }
    var hunt by remember { mutableStateOf(s.autoHunt) }
    var boot by remember { mutableStateOf(s.connectOnBoot) }
    SetGroup("الاتصال", icon = Icons.Outlined.Lan, info = "التبديل التلقائي: إذا فشل الخادم المختار، يجرّب التطبيق أنجح خادمين على الشبكة الحالية. ولا يعمل هذا الإعداد عندما تثبّت طريقاً واحداً من زر «تغيير» في شاشة الاتصال.\n\n" +
        "الاستكشاف التلقائي: إذا فشل الاتصال أو انقطع ولم يرجع، يبحث مستكشف المسارات تلقائياً عن عنوان ومنفذ وطريقة تعمل على الشبكة الحالية (حد ${com.redteam.snitunnel.net.HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت في اليوم لكل شبكة). على الواي فاي يبحث عن أسرع طريق.\n\n" +
        "الاتصال عند تشغيل الهاتف: يتصل تلقائياً بالخادم النشط. يمكنك أيضاً إضافة زر SNI Tunnel إلى الإعدادات السريعة، أو الضغط مطولاً على أيقونة التطبيق للاتصال بلمسة واحدة.") {
        SetSwitch("التبديل التلقائي", fb, "ينتقل إلى طريق آخر إذا فشل الحالي") { fb = it; s.autoFallback = it }
        SetSwitch("الاستكشاف التلقائي", hunt, "يبحث عن طريق جديد إذا فشلت كلها") { hunt = it; s.autoHunt = it }
        SetSwitch("الاتصال عند تشغيل الهاتف", boot) { boot = it; s.connectOnBoot = it }
    }
}

/** 2.94 (طلب علي): حد سرعة الإنترنت لباقي التطبيقات. بيتطبّق فوراً على طرق Xray وSSH؛ Hysteria2 من أول اتصال جديد؛ AmneziaWG لأ. ومعاه التوفير (2.99.11) والباقة */
@Composable
private fun SpeedGroup() {
    val ctx = LocalContext.current
    var down by remember { mutableStateOf(SpeedLimit.downKbps(ctx)) }
    var up by remember { mutableStateOf(SpeedLimit.upKbps(ctx)) }
    var cellOnly by remember { mutableStateOf(SpeedLimit.cellOnly(ctx)) }
    var saver by remember { mutableStateOf(CfSaver.enabled(ctx)) }
    val netKey = remember { com.redteam.snitunnel.NetworkMemory.current(ctx).first }
    SetGroup("السرعة والباقة", icon = Icons.Outlined.Speed, info = "حد السرعة: يحدّ سرعة الإنترنت التي يمر بها التطبيق إلى باقي تطبيقات الهاتف، للتطبيقات كلها معاً. الفيديو (يوتيوب وفيسبوك) يخفض جودته تلقائياً حين تقل السرعة، فيستهلك باقة أقل، ويبقى الاستهلاك هادئاً. أما تنزيل ملف فحجمه لا يتغير، لكنه يأخذ وقتاً أطول.\n\n" +
        "يعمل فوراً ومن دون قطع الاتصال مع طرق VLESS وTrojan وVMess وShadowsocks 2022 وReality وSSH. Hysteria2: من الاتصال التالي (وأقل حد له 0.53 ميغابت/ث). AmneziaWG: لا يمكن تحديد سرعته. مستكشف المسارات وأدوات القياس لا يتأثرون بالحد.\n\n" +
        "توفير Cloudflare: على بيانات الجوال فقط، ولطرق Cloudflare عبر TCP. يتعلّم حدّ كل عنوان ومدة إغلاقه مما يحدث فعلاً، ويوزّع الاستهلاك بين العناوين وينتقل قبل أن تنفد الحصة، ويحدّد السرعة تلقائياً " +
        "(↓ ${SpeedLimit.chip(CfPolicy.FLOOR_KBPS)}–${SpeedLimit.chip(CfPolicy.CEIL_KBPS)} · ↑ ${SpeedLimit.chip(CfPolicy.UP_KBPS)} ميغابت/ث، أو حدّك إن كان أقل) بحيث لا ينفد الاحتياطي، ويقدّم الرسائل والتصفح على الفيديو والتحميل. التفاصيل في «المختبر ← مسارات Cloudflare».\n\n" +
        "الباقة: متابعة باقة بيانات الجوال وتوقّع موعد نفادها (شريط في الرئيسية). يُحسب فقط ما يمر عبر النفق وأنت على بيانات الجوال؛ استخدام الواي فاي والتطبيقات المستثناة لا يُحسب.") {
        SetChips("حد التنزيل (ميغابت/ث)", SpeedLimit.CHOICES_KBPS, down, SpeedLimit::chip) { down = it; SpeedLimit.setDown(ctx, it) }
        SetChips("حد الرفع (ميغابت/ث)", SpeedLimit.CHOICES_KBPS, up, SpeedLimit::chip) { up = it; SpeedLimit.setUp(ctx, it) }
        val set = down > 0 || up > 0; val active = set && (!cellOnly || netKey.startsWith("cell"))
        SetSwitch("الحد على بيانات الجوال فقط", cellOnly, if (!set) null else if (active) "مفعّل الآن: ↓ ${SpeedLimit.mbps(down)} · ↑ ${SpeedLimit.mbps(up)}" else "غير مفعّل على هذه الشبكة (الواي فاي بلا حد)") { cellOnly = it; SpeedLimit.setCellOnly(ctx, it) }
        SetSwitch("توفير Cloudflare", saver, "يوزّع الاستهلاك قبل أن تنفد حصة العنوان") { saver = it; CfSaver.setEnabled(ctx, it) }
        with(com.redteam.snitunnel.DataPlan) {
            var quota by remember { mutableStateOf(ctx.quotaGb.let { if (it <= 0f) "" else if (it % 1f == 0f) it.toInt().toString() else it.toString() }) }
            var day by remember { mutableStateOf(ctx.renewDay) }
            SetPick("الحصة الشهرية", quota, listOf("", "10", "20", "40", "60", "100").let { l -> if (quota in l) l else l + quota }.map { Opt(it, if (it.isEmpty()) "متوقفة" else "$it جيجابايت") },
                custom = true, keyboard = KeyboardType.Decimal, valid = { (it.toFloatOrNull() ?: 0f) > 0f }) { v -> quota = v; ctx.quotaGb = v.toFloatOrNull() ?: 0f }
            if (quota.isNotEmpty()) SetPick("يوم التجديد", "$day", listOf(1, 5, 10, 15, 20, 25).map { Opt("$it") }, custom = true, keyboard = KeyboardType.Number, valid = { it.toIntOrNull() in 1..28 }) { v -> v.toIntOrNull()?.let { day = it; ctx.renewDay = it } }
        }
    }
}

@Composable
private fun AppsGroup(onOpenApps: () -> Unit, onOpenCamo: () -> Unit) {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var ads by remember { mutableStateOf(AdBlock.mode().key) }
    var mode by remember { mutableStateOf(s.perAppMode) }
    val out = remember { val t = CamoApps.type(ctx); s.bypassApps(t).size }
    SetGroup("التطبيقات والإعلانات", icon = Icons.Outlined.Apps, info = "حاجب الإعلانات: يغلق طلبات شبكات الإعلانات المعروفة داخل النفق قبل أن تخرج، فيوفّر البيانات ولا يعتمد على DNS. " +
        "يعمل مع VLESS وTrojan وShadowsocks وHysteria2 (محرّك Xray). لا يزيل إعلانات فيديو يوتيوب لأنها تأتي من خوادم الفيديو نفسها.\n\n" +
        "التطبيقات التي تمر من النفق: كلها، أو المحددة فقط، أو كلها ما عدا المحددة. تُطبَّق التغييرات عند الاتصال التالي.\n\n" +
        "خارج التمويه: تطبيقات تخرج من النفق بعنوانك الحقيقي، ولكل شبكة قائمتها.") {
        // 2.99.18: حاجب الإعلانات جوه النفق (problems.md #67)
        SetPick("حاجب الإعلانات", ads, AdLists.Mode.entries.map { m -> Opt(m.key, m.ar, when (m) {
            AdLists.Mode.OFF -> null
            AdLists.Mode.ADS -> "موصى به، ${AdLists.ADS.size} نطاق"
            AdLists.Mode.ALL -> "يضيف ${AdLists.TRACKING.size} نطاق تتبع"
        }) }) { v -> ads = v; AdBlock.setMode(ctx, AdLists.mode(v)) }
        SetPick("التطبيقات التي تمر من النفق", mode, listOf(Opt("off", "كل التطبيقات"), Opt("include", "التطبيقات المحددة فقط"), Opt("exclude", "كل التطبيقات ما عدا المحددة"))) { mode = it; s.perAppMode = it }
        if (mode != "off") SetLink("اختيار التطبيقات", if (s.perAppList.isEmpty()) "لم تحدد تطبيقات بعد" else appsCount(s.perAppList.size), onClick = onOpenApps)
        SetLink("خارج التمويه", if (out == 0) "تطبيقات لا تمر من النفق، لكل شبكة" else "${appsCount(out)} خارج النفق على هذه الشبكة", onClick = onOpenCamo)   // 2.99.34
    }
}

@Composable
private fun CareGroup(onOpenHealth: () -> Unit, onOpenProfiles: () -> Unit) {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    val batteryOk = remember { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    var confirm by remember { mutableStateOf(s.confirmDelete) }
    SetGroup("النسخ والصحة", icon = Icons.Outlined.Backup, info = "النسخ الاحتياطي: ملف واحد فيه كل الخوادم وطرق الاتصال والإعدادات وذاكرة الشبكات. احتفظ به خارج الهاتف. الاستيراد يدمج ولا يحذف: الموجود يتحدّث والجديد يُضاف.\n\n" +
        "صحة التطبيق: تفحص إعدادات الهاتف التي توقف الاتصال والشاشة مغلقة (البطارية، وVPN الدائم، والخلفية)، وتفتح لك مكان كل إعداد.") {
        BackupBlock()
        // 2.99.59 (problems.md #120): زر البطارية بقى جوه «صحة التطبيق» مع باقي الإعدادات اللي بتقفل الاتصال
        SetLink("صحة التطبيق", if (batteryOk) "البطارية والأذونات والعمل في الخلفية" else "توفير البطارية يوقف الاتصال", bad = !batteryOk, onClick = onOpenHealth)
        SetLink("ملفات الخوادم", onClick = onOpenProfiles)
        SetSwitch("تأكيد قبل حذف خادم", confirm) { confirm = it; s.confirmDelete = it }
    }
}

// ---------- متقدم ----------

@Composable
private fun NetGroup() {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var mtu by remember { mutableStateOf(s.mtu.toString()) }
    var dns by remember { mutableStateOf(s.vpnDns) }
    var lite by remember { mutableStateOf(s.liteMode) }
    var v6 by remember { mutableStateOf(s.blockIpv6) }
    var lan by remember { mutableStateOf(s.bypassLan) }
    SetGroup("الشبكة", icon = Icons.Outlined.Router, info = "MTU: القيمة 1400 مناسبة لمعظم الشبكات. إذا توقفت بعض الصفحات عن التحميل فجرّب 1300.\n\n" +
        "خادم DNS داخل النفق: «تلقائي» يختاره حسب البروتوكول. AdGuard يحجب الإعلانات.\n\n" +
        "الوضع الخفيف: يمنع QUIC ويستخدم DNS يحجب الإعلانات لتوفير سعة الأنفاق الضيقة.\n\n" +
        "حظر IPv6: يمنع تسرّب الاتصالات خارج النفق عبر IPv6.\n\n" +
        "تجاوز الشبكة المحلية: تتصل الأجهزة المحلية (الموجّه وأجهزة المنزل) مباشرةً دون المرور بالنفق.") {
        SetPick("MTU", mtu, listOf("1500", "1400", "1350", "1300", "1280").map { Opt(it, it, if (it == "1400") "موصى به" else null) }, custom = true, keyboard = KeyboardType.Number,
            valid = { it.toIntOrNull() in 1000..1500 }) { v -> v.toIntOrNull()?.let { mtu = v; s.mtu = it } }
        SetPick("خادم DNS داخل النفق", dns, listOf(Opt("", "تلقائي", "حسب البروتوكول"), Opt("1.1.1.1", "Cloudflare", "1.1.1.1"), Opt("8.8.8.8", "Google", "8.8.8.8"), Opt("9.9.9.9", "Quad9", "9.9.9.9"),
            Opt("94.140.14.14", "AdGuard", "94.140.14.14")), custom = true, valid = { v -> v.length >= 3 && v.all { it.isDigit() || it in "abcdefABCDEF.:" } && ('.' in v || ':' in v) }) { dns = it; s.vpnDns = it }
        SetPick("الوضع الخفيف", lite, listOf(Opt("off", "متوقف"), Opt("always", "دائماً"))) { lite = it; s.liteMode = it }
        SetSwitch("حظر IPv6", v6) { v6 = it; s.blockIpv6 = it }
        SetSwitch("تجاوز الشبكة المحلية", lan) { lan = it; s.bypassLan = it }
    }
}

@Composable
private fun LabGroup() {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var brain by remember { mutableStateOf(s.hunterBrain) }
    var multi by remember { mutableStateOf(s.multiAddress) }
    // 2.99.2: تجربة — هل تقليد Chrome هو سبب انقطاع Hysteria2 كل حوالي 3 دقائق على فودافون؟
    var chrome by remember { mutableStateOf(HyQuic.chromeParrot) }
    // 2.99.7: مهلة 120 ثانية — الاتصال لا ينقطع بعد نوم الهاتف (problems.md #59)
    var long by remember { mutableStateOf(HyQuic.longIdle) }
    var keeper by remember { mutableStateOf(s.keeperOn) }
    var awake by remember { mutableStateOf(s.keepAwake) }
    SetGroup("التجارب", icon = Icons.Outlined.Science, info = "عقل مستكشف المسارات: يرتّب مستكشف المسارات التركيبات باحتمال نجاح كل مرحلة (الوصول، ثم الاسم، ثم النفق، ثم الثبات) مقسوماً على تكلفتها، ويتعلّم من كل محاولة على كل شبكة، ويوقف الجولة مبكراً إن لم يبقَ فيها ما يستحق استهلاك البيانات. عند إيقافه يعود الترتيب القديم ويستمر العقل في التعلّم دون أن يتحكم.\n\n" +
        "متعدد العناوين: يوزّع اتصالات VLESS وTrojan وVMess على 3 عناوين Cloudflare بدل عنوان واحد، ويستبعد العنوان المتعطّل تلقائياً. جرّبه وقارن السرعة.\n\n" +
        "Hysteria2 بشكل Chrome: يجعل اتصال Hysteria2 يشبه اتصال متصفح Chrome، وهو الوضع الافتراضي. أوقفه للتجربة إذا كان الاتصال ينقطع كل بضع دقائق. إذا كنت متصلاً بـ Hysteria2 يُعاد الاتصال تلقائياً لتطبيق التغيير.\n\n" +
        "مهلة أطول لـ Hysteria2: يبقي اتصال Hysteria2 حياً حتى دقيقتين أثناء نوم الهاتف بدلاً من 30 ثانية، فلا تنقطع الاتصالات المفتوحة ولا تتأخر الإشعارات. يتطلب ضبط الخادم على 120 ثانية. أوقفه إذا توقف Hysteria2 عن الاتصال على شبكتك.\n\n" +
        "الإعدادان السابقان يُطبَّقان أيضاً على طريقة XHTTP عبر HTTP/3 (Cloudflare)، لأنها تستخدم QUIC مثل Hysteria2.\n\n" +
        "الجلسة الدائمة: إذا انقطع الطريق إلى الخادم (نوم الهاتف، أو حجب من الشبكة، أو تبديل طريقة الاتصال) تبقى اتصالات التطبيقات مفتوحة، ويحتفظ الخادم بها حتى 15 دقيقة ثم تُكمل من حيث توقفت. " +
        "تعمل مع Reality وHysteria2 وAmneziaWG وطرق Xray الأخرى، وتتطلب تثبيت keeper على الخادم (server/keeper-setup.sh). إن لم يستجب الخادم يعمل الاتصال كالمعتاد دونها. تمنع QUIC فتنتقل التطبيقات إلى TCP المحمي. يُطبَّق من الاتصال التالي.\n\n" +
        "منع نوم الهاتف أثناء الاتصال: يُبقي المعالج يعمل طوال الاتصال فلا ينقطع النفق عند إطفاء الشاشة، لكنه يزيد استهلاك البطارية بوضوح. فعّله فقط إذا استمر الانقطاع بعد إطفاء الشاشة. يُطبَّق من الاتصال التالي.") {
        SetSwitch("عقل مستكشف المسارات", brain) { brain = it; s.hunterBrain = it }
        SetSwitch("متعدد العناوين", multi) { multi = it; s.multiAddress = it }
        SetSwitch("Hysteria2 بشكل Chrome", chrome) { chrome = it; HyQuic.set(ctx, it) }
        SetSwitch("مهلة أطول لـ Hysteria2", long, "أثناء نوم الهاتف") { long = it; HyQuic.setLongIdle(ctx, it) }
        SetSwitch("الجلسة الدائمة", keeper) { keeper = it; s.keeperOn = it }
        SetSwitch("منع نوم الهاتف أثناء الاتصال", awake, "يزيد استهلاك البطارية") { awake = it; s.keepAwake = it }
    }
}

/** 2.79: تقنيات TLS (Fragment وحروف SNI) — القيمة مابتتحفظش غير لو المدى صحيح */
@Composable
private fun TlsGroup() {
    val ctx = LocalContext.current
    val T = TlsTricks
    var packets by remember { mutableStateOf(T.fragPackets) }
    var length by remember { mutableStateOf(T.fragLength) }
    var interval by remember { mutableStateOf(T.fragInterval) }
    var mixedAll by remember { mutableStateOf(T.mixedSniAll) }
    val lenOk = T.validRange(length); val intOk = T.validRange(interval)
    fun save() { if (T.validRange(length) && T.validRange(interval)) T.save(ctx, packets, length.trim(), interval.trim(), mixedAll) }
    SetGroup("تقنيات TLS", icon = Icons.Outlined.Lock, info = "إعدادات Fragment تنطبق على أي طريقة TLS مفعّل فيها Fragment. يجرّب مستكشف المسارات Fragment والحروف المختلطة وبصمة TLS مختلفة تلقائياً إن انقطعت المصافحة.\n\n" +
        "طول التجزئة وفاصلها: رقم أو مدى، مثل 10-30 أو 100-200 (بايت)، و2-8 أو 10-20 (ms).\n\n" +
        "SNI بحروف مختلطة للجميع: كل طرق Xray التي تستخدم TLS تكتب اسم الموقع بحروف مختلطة.\n\n" +
        "Xray لا يدعم Padding لأول حزمة TLS؛ البديل: تغيير بصمة TLS (Fingerprint) من إعداد الطريقة — ومستكشف المسارات يجرّبها.") {
        SetChips("حزم التجزئة", T.PACKET_OPTIONS, packets, { it }) { packets = it; save() }
        SetBlock {
            OutlinedTextField(length, { length = it; save() }, label = { Text("طول التجزئة (بايت)") }, singleLine = true, isError = !lenOk,
                supportingText = if (lenOk) null else ({ Text("اكتب رقماً أو مدى مثل 10-30") }), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(interval, { interval = it; save() }, label = { Text("فاصل التجزئة (ms)") }, singleLine = true, isError = !intOk,
                supportingText = if (intOk) null else ({ Text("اكتب رقماً أو مدى مثل 2-8") }), modifier = Modifier.fillMaxWidth())
        }
        SetSwitch("SNI بحروف مختلطة للجميع", mixedAll) { mixedAll = it; save() }
    }
}

/** ذاكرة الشبكة: التطبيق فاكر أي خادم نجح على كل شبكة. المسح بيتأكد الأول (كان بدوسة واحدة) */
@Composable
private fun ResetMemory() {
    val ctx = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    SigOutlinedButton({ ask = true }, Modifier.fillMaxWidth(), enabled = !done, border = androidx.compose.foundation.BorderStroke(2.dp, if (done) SigLimeDim else BrandError)) {
        Text(if (done) "تم مسح ذاكرة الشبكة" else "إعادة ضبط ذاكرة الشبكة", color = if (done) SigMuted else BrandError)
    }
    if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("إعادة ضبط ذاكرة الشبكة؟") },
        text = { Text("يتذكر التطبيق أي خادم نجح على كل شبكة ليرتّب الخوادم ويقترح الأفضل. سيُمسح هذا التاريخ، وتبقى الخوادم والطرق كما هي.") },
        confirmButton = { TextButton(onClick = { com.redteam.snitunnel.NetworkMemory.clear(ctx); done = true; ask = false }) { Text("امسح", color = BrandError) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("رجوع") } })
}
