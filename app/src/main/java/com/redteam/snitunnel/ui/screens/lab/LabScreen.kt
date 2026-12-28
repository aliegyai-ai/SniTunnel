package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.riseIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.text.font.FontWeight
import com.redteam.snitunnel.ui.theme.SigLime
import com.redteam.snitunnel.ui.theme.SigLimeDim
import com.redteam.snitunnel.ui.theme.SigLine
import com.redteam.snitunnel.ui.theme.SigMuted
import com.redteam.snitunnel.ui.theme.SigOnLime
import com.redteam.snitunnel.ui.theme.SigSurface
import com.redteam.snitunnel.ui.theme.SigText
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandWarn

/** أداة في المختبر */
data class LabTool(val route: String, val title: String, val desc: String, val icon: ImageVector, val color: Color)

val LAB_TOOLS = listOf(
    // تشخيص
    LabTool("lab/doctor", "طبيب الشبكة", "فحص الشبكة، واختبار كل الطرق، وتشخيص Cloudflare", Icons.Outlined.MedicalServices, com.redteam.snitunnel.ui.theme.Tone.Green),
    LabTool("lab/censor", "محدِّد الرقيب", "أين يقع الحجب بالقفزات، وهل هو بالاسم أم بالعنوان أم بالبروتوكول", Icons.Outlined.MyLocation, com.redteam.snitunnel.ui.theme.Tone.Rose),
    LabTool(HEALTH_ROUTE, "صحة التطبيق", "إعدادات الهاتف التي توقف الاتصال والشاشة مغلقة، ومتى أُغلق التطبيق ولماذا", Icons.Outlined.HealthAndSafety, com.redteam.snitunnel.ui.theme.Tone.Green),   // 2.99.59
    LabTool("lab/diary", "مفكرة الشبكة", "أي طريقة تعمل في أي ساعة", Icons.Outlined.CalendarMonth, com.redteam.snitunnel.ui.theme.Tone.Green),
    LabTool("lab/speed", "اختبار السرعة", "سرعة الشبكة، وترتيب الخوادم، والمحرّكات", Icons.Outlined.Speed, com.redteam.snitunnel.ui.theme.Tone.Sea),
    LabTool("lab/report", "تقرير شامل", "كل شيء في نص واحد، من غير IP وكلمات مرور", Icons.Outlined.Summarize, com.redteam.snitunnel.ui.theme.Tone.Slate),
    // متابعة
    LabTool("tried", "خادمي", "ربط خادمك، وجلب الطرق منه", Icons.Outlined.Dns, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/cflanes", "مسارات Cloudflare", "وضع التوفير: حصة كل عنوان، وما تعلّمه التطبيق، وتجربة قياس الحد", Icons.Outlined.Timeline, com.redteam.snitunnel.ui.theme.Tone.Sea),
    LabTool("lab/panel", "لوحة الخادم", "حالة الخادم وخدماته وسجلاته، وإعادة تشغيل أي خدمة", Icons.Outlined.Terminal, com.redteam.snitunnel.ui.theme.Tone.Amber),
    LabTool("logs", "السجلات", "سجل الأحداث مع فلترة بالمستوى والفئة", Icons.Outlined.ReceiptLong, com.redteam.snitunnel.ui.theme.Tone.Slate),
    LabTool("lab/camo", "خارج التمويه", "تطبيقات تخرج من النفق بعنوانك الحقيقي، لكل شبكة", Icons.Outlined.Visibility, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool(SHARE_ROUTE, "شارك النفق", "حاسوب أو شاشة على نقطة اتصال هاتفك يستخدمان النفق نفسه", Icons.Outlined.WifiTethering, com.redteam.snitunnel.ui.theme.Tone.Sea),   // 2.99.62
    LabTool(NUMBER_ROUTE, "رقمك في فودافون", "هل ينجح الاتصال مع رقم أكثر من رقم", Icons.Outlined.SimCard, com.redteam.snitunnel.ui.theme.Tone.Teal),   // 2.99.62
    LabTool("lab/data", "مراقب البيانات", "أي تطبيق يستهلك باقتك أكثر", Icons.Outlined.DataUsage, com.redteam.snitunnel.ui.theme.Tone.Rose),
    // معامل
    LabTool("lab/auto", "الإعداد التلقائي", "يعمل الطرق من بطاقة الخادم", Icons.Outlined.AutoFixHigh, com.redteam.snitunnel.ui.theme.Tone.Teal),
    LabTool("lab/payload", "ورشة الحمولات", "Repeater وIntruder وتطوير جيني", Icons.Outlined.Science, com.redteam.snitunnel.ui.theme.Tone.Plum),
    LabTool("lab/awg", "اختبار AmneziaWG", "حزم تمويه AmneziaWG", Icons.Outlined.VpnLock, com.redteam.snitunnel.ui.theme.Tone.Magenta),
    LabTool("lab/gtun", "اختبار نفق جوجل", "نفق عبر Google Cloud Run على حسابك: هل يصل، وهل يمر التمويه باسم جوجل، وكم سرعته", Icons.Outlined.Cloud, com.redteam.snitunnel.ui.theme.Tone.Sea),   // 2.99.49
    LabTool(PRUNE_ROUTE, "التقليم", "ما لم تستخدمه من الأدوات والطرق، وإخفاؤه", Icons.Outlined.ContentCut, com.redteam.snitunnel.ui.theme.Tone.Slate),   // 2.99.48
    LabTool("lab/reality", "Reality: تجربة الأسماء", "أي اسم (يوتيوب، جوجل، مواقع أخرى) يعبر بـ Reality على هذه الشبكة", Icons.Outlined.NetworkCheck, com.redteam.snitunnel.ui.theme.Tone.Olive),
    // Stage 0.0 (docs/redesign.md §3.4) — بوابة معايرة Meter. مخفية لو meter_gate.visible=false.
    LabTool("lab/metergate", "بوابة المعايرة (Meter)", "تجربة لمرة واحدة: هل تعكس TrafficStats باقة المشغل؟ (قبل المرحلة 1a)", Icons.Outlined.Science, com.redteam.snitunnel.ui.theme.Tone.Plum),
    // Stage 0.3 (docs/redesign.md §3 v2) — Meter v2 observation tool
    LabTool("lab/meter", "Meter v2", "أداة مراقبة: 3 منهجيات + تاريخ + تجاوز + محاكاة. مخفية لو meter_gate.visible=false.", Icons.Outlined.Insights, com.redteam.snitunnel.ui.theme.Tone.Plum),
    // RDE — route-diagnostics-engine branch status screen
    LabTool("lab/rde", "محرك تشخيص المسارات", "حالة إعادة هيكلة الصيّاد: المراحل الجاهزة، الهياكل، والعقود (فرع route-diagnostics-engine)", Icons.Outlined.Hub, com.redteam.snitunnel.ui.theme.Tone.Teal),
    // RDE Phase 4 — MASQUE handshake test (scaffold)
    LabTool("lab/masque", "اختبار مصافحة MASQUE", "فحص QUIC + ALPN h3 على خادم مستهدف. scaffold — لا يُنشئ نفقاً كاملاً.", Icons.Outlined.NetworkCheck, com.redteam.snitunnel.ui.theme.Tone.Teal),
    // RDE Phase 4 — UDP camouflage probe
    LabTool("lab/udpcamo", "اختبار تمويه UDP", "فحص لو الشبكة تعدّي UDP مموّه XOR. يحتاج خادم udpcamo على Contabo.", Icons.Outlined.Shield, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/scope", "مسح الوصول", "أي المواقع يصل من شبكتك وأيها محجوب، وأين يقع الحجب (الاسم، الاتصال، أم DNS)", Icons.Outlined.Public, com.redteam.snitunnel.ui.theme.Tone.Sea),
)

/** 2.99.62: الأسئلة الأربعة وترتيب أدواتها (زي المعاينة). العناوين كلها مكانها «الصيّاد» */
private val GROUPS = listOf(
    "لا يعمل؟" to listOf("lab/doctor", "logs", HEALTH_ROUTE, "lab/report"),
    "بطيء؟" to listOf("lab/speed", "lab/diary", NUMBER_ROUTE),
    "الباقة والتطبيقات" to listOf("lab/data", "lab/camo", SHARE_ROUTE),
    "خادمي" to listOf("tried", "lab/panel", "lab/auto"))
/** لسه نازلة: الشارة بتختفي بعد أول فتحة */
private val NEW_TOOLS = setOf(HEALTH_ROUTE, NUMBER_ROUTE, SHARE_ROUTE)

/** 2.99.62 (problems.md #123): أربع مجموعات بأسئلة المستخدم، وتحت كل أداة آخر قراءة ليها على الشبكة دي (العدّادات الحية بتاعة 2.99.33) */
@Composable
fun LabScreen(onOpen: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val profiles by com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.collectAsState()
    val hidden = remember { com.redteam.snitunnel.UsageMeter.hiddenTools(ctx) }   // 2.99.48: المخفية من «التقليم»
    val all = LAB_TOOLS.filter { t ->
        t.route !in hidden && when (t.route) {
            "lab/payload" -> profiles.any { it.protocol.usesPayload }
            "lab/awg" -> profiles.any { it.protocol.isAwg }
            "lab/metergate" -> com.redteam.snitunnel.metergate.Features.meterGateVisible(ctx)   // Stage 0.0
            "lab/meter" -> com.redteam.snitunnel.metergate.Features.meterGateVisible(ctx)   // Stage 0.3 — نفس flag
            else -> true
        }
    }.associateBy { it.route }
    val pulse by androidx.compose.runtime.produceState<ToolPulse.Pulse?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { ToolPulse.read(ctx) }.getOrNull() }
    }
    val logs by com.redteam.snitunnel.AppLog.entries.collectAsState()
    val loud = remember(logs.size) { ToolPulse.logErrors() }
    val share by com.redteam.snitunnel.net.TunnelShare.state.collectAsState()
    val opened = remember { NEW_TOOLS.filter { com.redteam.snitunnel.UsageMeter.toolOpens(ctx, it) > 0 }.toSet() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("الأدوات", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(top = 14.dp))
        GROUPS.forEach { (q, routes) ->
            com.redteam.snitunnel.ui.components.ToolGroup(q, routes.mapNotNull { r -> all[r]?.let { row(it, pulse, loud, share, r in NEW_TOOLS && r !in opened) } }, onOpen)
        }
        // تجارب مش يومية: مقفولة لحد ما تتفتح
        val lab = LAB_ROUTES.mapNotNull { all[it] }
        var open by com.redteam.snitunnel.ui.components.rememberKept("Lab.experiments") { false }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (lab.isNotEmpty()) com.redteam.snitunnel.ui.components.FoldRow("المختبر", "${lab.size} تجارب لا تحتاجها يومياً", open) { open = !open }
            if (open) com.redteam.snitunnel.ui.components.ToolGroup("", lab.map { com.redteam.snitunnel.ui.components.ToolRow(it.route, it.title, it.desc, icon = it.icon, tint = it.color) }, onOpen)
        }
        // 2.99.48: «التقليم» — بعد 14 يوم بيقول عدد اللي ماستخدمتوش
        all[PRUNE_ROUTE]?.let { t ->
            val ready = remember { com.redteam.snitunnel.UsageMeter.ready(ctx) }
            val unused = remember { all.keys.count { it != PRUNE_ROUTE && com.redteam.snitunnel.UsageMeter.toolOpens(ctx, it) == 0 } }
            com.redteam.snitunnel.ui.components.ToolGroup("", listOf(com.redteam.snitunnel.ui.components.ToolRow(t.route, t.title,
                if (ready) "أدوات لم تفتحها منذ ${com.redteam.snitunnel.UsageMeter.DAYS} يوماً: $unused" else "يجمع استخدامك على هاتفك فقط. اليوم ${com.redteam.snitunnel.UsageMeter.days(ctx)} من ${com.redteam.snitunnel.UsageMeter.DAYS}", icon = t.icon, tint = t.color,
                mood = if (ready && unused > 0) BrandWarn else null)), onOpen)
        }
        Spacer(Modifier.height(16.dp))
    }
}

private val LAB_ROUTES = listOf("lab/censor", "lab/gtun", "lab/cflanes", "lab/awg", "lab/reality", "lab/payload", "lab/metergate", "lab/meter", "lab/rde", "lab/masque", "lab/udpcamo", "lab/scope")

/** صف الأداة: القراءة لو فيه، وإلا وصف قصير. اللون للحاجة اللي محتاجة نظرة بس */
private fun row(t: LabTool, p: ToolPulse.Pulse?, loud: Pair<Int, Int>, share: com.redteam.snitunnel.net.TunnelShare.State, new: Boolean): com.redteam.snitunnel.ui.components.ToolRow {
    var mood: Color? = null; var extra: (@Composable () -> Unit)? = null
    fun ago(at: Long) = ToolPulse.ago(at)
    val line: String = when (t.route) {
        "lab/doctor" -> { val d = p?.doctor; val l = p?.last
            when {
                l != null && !l.ok && (d == null || d.at < l.at) -> { mood = BrandError; "آخر محاولة على ${iso(p.netLabel)} فشلت، ${ago(l.at)}. افحصها." }
                d == null || d.total == 0 -> "يفحص ويقول السبب"
                else -> { if (d.fail > 0) mood = BrandError else if (d.warn > 0) mood = BrandWarn; "${d.ok} سليم" + (if (d.warn > 0) "، ${d.warn} تحذير" else "") + (if (d.fail > 0) "، ${d.fail} عطل" else "") + " · ${ago(d.at)}" }
            } }
        "logs" -> when { loud.first > 0 -> { mood = BrandError; "${loud.first} خطأ في آخر ساعة" }; loud.second > 0 -> { mood = BrandWarn; "${loud.second} تحذير في آخر ساعة" }; else -> "هادئ في آخر ساعة" }
        HEALTH_ROUTE -> when { p == null || p.healthBad == 0 -> "البطارية والأذونات والذاكرة"; p.healthBad == 1 -> { mood = BrandError; "إعداد واحد في الهاتف يوقف الاتصال" }; else -> { mood = BrandError; "${p.healthBad} إعدادات في الهاتف توقف الاتصال" } }
        "lab/report" -> "ترسله لمن يساعدك"
        "lab/speed" -> p?.speed?.let { "\u2066${String.format(java.util.Locale.US, "%.1f", it.first)} Mbps\u2069 ${if (it.second) "عبر النفق" else "دون النفق"} · ${ago(it.third)}" } ?: "خفيف أو كامل"
        "lab/diary" -> { val h = p?.hours.orEmpty(); if (h.any { it >= 0 }) extra = { com.redteam.snitunnel.ui.components.HourStrip(h) }; "أفضل ساعات اليوم" }
        NUMBER_ROUTE -> p?.number?.let { v -> if (v.say == com.redteam.snitunnel.net.CellNumber.Say.MATTERS) mood = SigLime
            when (v.say) { com.redteam.snitunnel.net.CellNumber.Say.MATTERS -> "الرقم يفرق على شبكتك"; com.redteam.snitunnel.net.CellNumber.Say.SAME -> "لا فرق واضح بين الأرقام"; else -> null } } ?: "أي رقم ينجح أكثر"
        "lab/data" -> { val pct = p?.planPct; if (pct != null) extra = { com.redteam.snitunnel.ui.components.Bar(pct / 100f, if (p.planWarn) BrandError else SigLime) }; if (p?.planWarn == true) mood = BrandError
            "اليوم \u2066${com.redteam.snitunnel.formatBytes(p?.dataToday ?: 0)}\u2069" + (if (pct != null) " · استهلكت $pct% من الباقة" else "") }
        "lab/camo" -> (p?.camoOut ?: 0).let { if (it == 0) "تطبيقات لا تمر من النفق" else "على هذه الشبكة، التطبيقات خارج النفق: $it" }
        SHARE_ROUTE -> if (!share.on || share.addrs.isEmpty()) "لحاسوب أو شاشة" else { mood = SigLime; if (share.devices > 0) "يعمل الآن، الأجهزة: ${share.devices}" else "يعمل الآن، ولا جهاز بعد" }
        "tried" -> "ربط خادمك، وجلب الطرق منه"
        "lab/panel" -> { val e = p?.serverErr; val at = p?.panelOkAt ?: 0L
            if (e != null) { mood = BrandError; (if (e.tool == t.title) "" else "${e.tool}: ") + "خطأ ${ago(e.at)}" } else if (at > 0 && System.currentTimeMillis() - at < 86_400_000L) "آخر دخول ${ago(at)}" else "حالته وخدماته" }
        "lab/auto" -> "يضيف طرق خادمك وحده"
        else -> t.desc
    }
    return com.redteam.snitunnel.ui.components.ToolRow(t.route, t.title, line, mood, new, t.icon, t.color, extra)
}

/** 2.99.35: اسم الشبكة الإنجليزي جوه جملة عربية — يتعزل عشان مايتلخبطش («Mobile data · Vodafone») */
private fun iso(t: String) = "\u2068$t\u2069"

/** تبويبات أداة مدموجة (مثلاً السرعة + ترتيب السيرفرات): LabScaffold بيرسمها تحت العنوان */
class ToolTabs(val title: String, val titles: List<String>, val selected: Int, val onSelect: (Int) -> Unit)
val LocalToolTabs = androidx.compose.runtime.compositionLocalOf<ToolTabs?> { null }

/** بيجمع كذا شاشة في أداة واحدة بتبويبات */
@Composable
fun TabbedTool(title: String, titles: List<String>, vararg screens: @Composable () -> Unit) {
    var sel by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    androidx.compose.runtime.CompositionLocalProvider(LocalToolTabs provides ToolTabs(title, titles, sel) { sel = it }) {
        screens[sel.coerceIn(0, screens.lastIndex)]()
    }
}

@Composable
fun ToolTabsRowPublic(t: ToolTabs) = ToolTabsRow(t)

@Composable
private fun ToolTabsRow(t: ToolTabs) = com.redteam.snitunnel.ui.screens.SegmentedTabs(t.titles, t.selected, t.onSelect)

/** شريط علوي موحّد لشاشات المختبر */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabScaffold(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {},
                info: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val tabs = LocalToolTabs.current
    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text(tabs?.title ?: title) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") } },
            actions = {
                actions()
                // 2.87: شرح الأداة ووقت استخدامها ورا ⓘ بدل فقرة في أول الصفحة
                info?.let { com.redteam.snitunnel.ui.components.InfoButton(title, it) }
            })
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (tabs != null) ToolTabsRow(tabs)
            content()
        }
    }
}
