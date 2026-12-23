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
    LabTool("tried", "الطرق المجرَّبة", "خادمي، والطرق التي نجحت سابقاً", Icons.Outlined.History, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/rings", "عناوين البحث", "عناويني والدوائر التي يبحث فيها الصيّاد", Icons.Outlined.TravelExplore, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/book", "دفتر العناوين", "العناوين حسب الشبكة، وباحث العناوين", Icons.Outlined.MenuBook, com.redteam.snitunnel.ui.theme.Tone.Teal),
    LabTool("lab/cflanes", "مسارات Cloudflare", "وضع التوفير: حصة كل عنوان، وما تعلّمه التطبيق، وتجربة قياس الحد", Icons.Outlined.Timeline, com.redteam.snitunnel.ui.theme.Tone.Sea),
    LabTool("lab/panel", "لوحة الخادم", "حالة الخادم وخدماته وسجلاته، وإعادة تشغيل أي خدمة", Icons.Outlined.Terminal, com.redteam.snitunnel.ui.theme.Tone.Amber),
    LabTool("logs", "السجلات", "سجل الأحداث مع فلترة بالمستوى والفئة", Icons.Outlined.ReceiptLong, com.redteam.snitunnel.ui.theme.Tone.Slate),
    LabTool("lab/camo", "خارج التمويه", "تطبيقات تخرج من النفق بعنوانك الحقيقي، لكل شبكة", Icons.Outlined.Visibility, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/data", "مراقب البيانات", "أي تطبيق يستهلك باقتك أكثر", Icons.Outlined.DataUsage, com.redteam.snitunnel.ui.theme.Tone.Rose),
    // معامل
    LabTool("lab/auto", "الإعداد التلقائي", "يعمل الطرق من بطاقة الخادم", Icons.Outlined.AutoFixHigh, com.redteam.snitunnel.ui.theme.Tone.Teal),
    LabTool("lab/payload", "ورشة الحمولات", "Repeater وIntruder وتطوير جيني", Icons.Outlined.Science, com.redteam.snitunnel.ui.theme.Tone.Plum),
    LabTool("lab/awg", "اختبار AmneziaWG", "حزم تمويه AmneziaWG", Icons.Outlined.VpnLock, com.redteam.snitunnel.ui.theme.Tone.Magenta),
    LabTool("lab/light", "اختبار خفيف", "زمن الاستجابة والسرعة بـ 2 ميغابايت فقط", Icons.Outlined.Speed, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/gtun", "اختبار نفق جوجل", "نفق عبر Google Cloud Run على حسابك: هل يصل، وهل يمر التمويه باسم جوجل، وكم سرعته", Icons.Outlined.Cloud, com.redteam.snitunnel.ui.theme.Tone.Sea),   // 2.99.49
    LabTool(PRUNE_ROUTE, "التقليم", "ما لم تستخدمه من الأدوات والطرق، وإخفاؤه", Icons.Outlined.ContentCut, com.redteam.snitunnel.ui.theme.Tone.Slate),   // 2.99.48
    LabTool("lab/reality", "Reality: تجربة الأسماء", "أي اسم (يوتيوب، جوجل، مواقع أخرى) يعبر بـ Reality على هذه الشبكة", Icons.Outlined.NetworkCheck, com.redteam.snitunnel.ui.theme.Tone.Olive),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabScreen(extraTools: List<LabTool> = emptyList(), onOpen: (String) -> Unit) {
    // 2.99.33 (طلب علي: «عاوز شيء مبتكر عبقري مناسب»): الصفحة بقت «لوحة عدّادات حيّة» + «ما الذي يزعجك؟».
    // كل أداة أساسية بتوري آخر قراءة ليها على الشبكة دي، والباقي كلمات صغيرة تحت.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val profiles by com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.collectAsState()
    val hasPayload = profiles.any { it.protocol.usesPayload }
    val hasAwg = profiles.any { it.protocol.isAwg }
    val hidden = remember { com.redteam.snitunnel.UsageMeter.hiddenTools(ctx) }   // 2.99.48: المخفية من «التقليم»
    val all = (LAB_TOOLS + extraTools).filter { t ->
        if (t.route in hidden) return@filter false
        when (t.route) {
            "lab/payload" -> hasPayload
            "lab/awg" -> hasAwg
            else -> true
        }
    }
    val pulse by androidx.compose.runtime.produceState<ToolPulse.Pulse?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { ToolPulse.read(ctx) }.getOrNull() }
    }
    val logs by com.redteam.snitunnel.AppLog.entries.collectAsState()
    val (errs, warns) = remember(logs.size) { ToolPulse.logErrors() }
    var symptom by com.redteam.snitunnel.ui.components.rememberKept<Int?>("Lab.symptom") { null }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth().height(76.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("الأدوات", style = MaterialTheme.typography.headlineSmall)
        }
        pulse?.let { PulseBanner(it) { onOpen("lab/doctor") } }

        // ── ما الذي يزعجك؟ ──
        com.redteam.snitunnel.ui.components.SectionLabel("ما الذي يزعجك؟", Modifier.padding(top = 6.dp))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SYMPTOMS.forEachIndexed { i, s ->
                val on = symptom == i
                Text(s.title, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                    color = if (on) SigOnLime else SigText,
                    modifier = Modifier.clip(RoundedCornerShape(20.dp))
                        .background(if (on) SigLime else SigSurface)
                        .border(1.dp, if (on) SigLime else SigLine, RoundedCornerShape(20.dp))
                        .clickable { symptom = if (on) null else i }
                        .padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
        symptom?.let { si ->
            val s = SYMPTOMS[si]
            com.redteam.snitunnel.ui.components.SigCard(Modifier.fillMaxWidth(), border = SigLime) {
                Text("جرّب بالترتيب", fontSize = 12.sp, color = SigMuted, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp))
                s.steps.forEachIndexed { n, (route, why) ->
                    val t = all.firstOrNull { it.route == route } ?: return@forEachIndexed
                    Row(Modifier.fillMaxWidth().clickable { onOpen(route) }.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${n + 1}", style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 18.sp, color = SigLime,
                            modifier = Modifier.width(26.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(why, fontSize = 12.sp, color = SigMuted, lineHeight = 16.sp)
                        }
                        Icon(Icons.Filled.ChevronLeft, null, tint = SigMuted)
                    }
                }
            }
        }

        // ── 2.99.47 (علي: «موافق» على الدمج): 4 أقسام بدل 19 أداة متفرّقة — والمختبر مخفي ورا زرار ──
        val p = pulse
        var idx = 0
        fun tool(route: String) = all.firstOrNull { it.route == route }
        fun tools(vararg r: String) = r.mapNotNull { tool(it) }

        // 1) لماذا لا يعمل؟
        com.redteam.snitunnel.ui.components.SectionLabel("لماذا لا يعمل؟", Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            tool("lab/doctor")?.let { t ->
                Tile(t, Modifier.weight(1f).fillMaxHeight(), idx++, onOpen) {
                    val d = p?.doctor
                    if (d == null || d.total == 0) {
                        Text("لم تُفحص هذه الشبكة بعد", fontSize = 12.sp, color = SigMuted)
                    } else {
                        Gauge(d.ok, d.total, Modifier.fillMaxWidth().height(70.dp).padding(top = 6.dp))
                        Text("${d.ok} سليم" + (if (d.warn > 0) " · ${d.warn} تحذير" else "") + (if (d.fail > 0) " · ${d.fail} عطل" else ""),
                            fontSize = 12.sp, color = if (d.fail > 0) BrandError else SigMuted, maxLines = 1)
                        Text(ToolPulse.ago(d.at), fontSize = 11.sp, color = SigMuted)
                    }
                }
            }
            tool("logs")?.let { t ->
                Tile(t, Modifier.weight(1f).fillMaxHeight(), idx++, onOpen) {
                    when {
                        errs > 0 -> Dot("$errs خطأ في آخر ساعة", BrandError)
                        warns > 0 -> Dot("$warns تحذير في آخر ساعة", BrandWarn)
                        else -> Dot("هادئ في آخر ساعة", SigLime)
                    }
                }
            }
        }
        tool("lab/diary")?.let { t ->
            Tile(t, Modifier.fillMaxWidth(), idx++, onOpen, sub = "متى تعمل الطرق خلال اليوم") {
                val hours = p?.hours
                if (hours == null || hours.all { it < 0 }) Text("لا اتصالات مسجّلة على هذه الشبكة بعد", fontSize = 12.sp, color = SigMuted)
                else HourStrip(hours)
            }
        }

        ToolChips(tools(HEALTH_ROUTE, "lab/censor", "lab/report"), onOpen)

        // 2) السرعة والباقة
        com.redteam.snitunnel.ui.components.SectionLabel("السرعة والباقة", Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            tool("lab/speed")?.let { t ->
                Tile(t, Modifier.weight(1f).fillMaxHeight(), idx++, onOpen) {
                    val s = p?.speed
                    if (s == null) Text("لم تُقَس بعد", fontSize = 12.sp, color = SigMuted)
                    else {
                        Big(String.format(java.util.Locale.US, "%.1f", s.first), "Mbps")
                        Text((if (s.second) "عبر النفق" else "مباشر") + " · " + ToolPulse.ago(s.third),
                            fontSize = 11.sp, color = SigMuted, maxLines = 1)
                    }
                }
            }
            tool("lab/data")?.let { t ->
                Tile(t, Modifier.weight(1f).fillMaxHeight(), idx++, onOpen) {
                    val pct = p?.planPct
                    if (pct != null) Bar(pct / 100f, if (p?.planWarn == true) BrandError else SigLime)
                    Text("اليوم " + com.redteam.snitunnel.formatBytes(p?.dataToday ?: 0) +
                        (if (pct != null) " · الباقة $pct%" else ""), fontSize = 12.sp, color = SigMuted, maxLines = 1)
                }
            }
        }
        ToolChips(tools("lab/light", "lab/camo"), onOpen)

        // 3) خادمي
        com.redteam.snitunnel.ui.components.SectionLabel("خادمي", Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            tool("lab/panel")?.let { t ->
                Tile(t, Modifier.weight(1f).fillMaxHeight(), idx++, onOpen) {
                    val e = p?.serverErr
                    val okAt = p?.panelOkAt ?: 0L
                    if (e == null && okAt > 0 && System.currentTimeMillis() - okAt < 86_400_000L) Dot("آخر دخول ${ToolPulse.ago(okAt)} ✓", SigLime)
                    else if (e == null) Dot("لا أخطاء في آخر يوم", SigLime)
                    else Dot((if (e.tool == t.title) "" else "${e.tool}: ") + "خطأ ${ToolPulse.ago(e.at)}", BrandError)   // 2.99.37: من غير تكرار اسم الكارت
                }
            }
            tool("lab/book")?.let { t ->
                Tile(t, Modifier.weight(1f).fillMaxHeight(), idx++, onOpen) {
                    if (p == null || p.bookTotal == 0) Text("فارغ", fontSize = 12.sp, color = SigMuted)
                    else Big("${p.bookWorking}", "يعمل من ${p.bookTotal}")
                }
            }
        }
        ToolChips(tools("lab/auto", "lab/rings", "tried"), onOpen)

        // 4) المختبر — تجارب مش يومية، مقفول افتراضياً
        val labTools = tools(*LAB_ROUTES.toTypedArray()) + extraTools.filter { it.route !in LAB_ROUTES }
        var labOpen by com.redteam.snitunnel.ui.components.rememberKept("Lab.experiments") { false }
        if (labTools.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { labOpen = !labOpen }
                .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Science, null, tint = SigMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("المختبر", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("تجارب لا تحتاجها يومياً (\u2066${labTools.size}\u2069)", fontSize = 12.sp, color = SigMuted)
                }
                Icon(if (labOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = SigMuted)
            }
            if (labOpen) ToolChips(labTools, onOpen)
        }

        // 2.99.48: «التقليم» — بعد 14 يوم بيقول عدد اللي ماستخدمتوش
        tool(PRUNE_ROUTE)?.let { t ->
            val ready = remember { com.redteam.snitunnel.UsageMeter.ready(ctx) }
            val unused = remember { all.count { it.route != PRUNE_ROUTE && com.redteam.snitunnel.UsageMeter.toolOpens(ctx, it.route) == 0 } }
            com.redteam.snitunnel.ui.components.SigCard(Modifier.fillMaxWidth().padding(top = 4.dp),
                border = if (ready && unused > 0) SigLime else SigLine, onClick = { onOpen(t.route) }) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(t.icon, null, tint = SigLime, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(if (ready) "أدوات لم تفتحها منذ \u2066${com.redteam.snitunnel.UsageMeter.DAYS}\u2069 يوماً: \u2066$unused\u2069 — راجِعها"
                             else "يجمع استخدامك على هاتفك فقط · اليوم \u2066${com.redteam.snitunnel.UsageMeter.days(ctx)}\u2069 من \u2066${com.redteam.snitunnel.UsageMeter.DAYS}\u2069",
                            fontSize = 12.sp, color = SigMuted)
                    }
                    Icon(Icons.Filled.ChevronLeft, null, tint = SigMuted)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** 2.99.47: «المختبر» — تجارب مش يومية، مخفية ورا زرار */
private val LAB_ROUTES = listOf("lab/gtun", "lab/cflanes", "lab/awg", "lab/reality", "lab/payload")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolChips(list: List<LabTool>, onOpen: (String) -> Unit) {
    if (list.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        list.forEach { t ->
            Row(Modifier.clip(RoundedCornerShape(20.dp)).background(SigSurface)
                .border(1.dp, SigLine, RoundedCornerShape(20.dp)).clickable { onOpen(t.route) }
                .padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(t.icon, null, tint = SigLime, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(t.title, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

private class Symptom(val title: String, val steps: List<Pair<String, String>>)

/** «ما الذي يزعجك؟»: كل مشكلة ← الأدوات بالترتيب اللي يجرّبها علي */
private val SYMPTOMS = listOf(
    Symptom("لا يتصل", listOf(
        "lab/doctor" to "يفحص الشبكة ويجرّب كل الطرق · دقيقة تقريباً",
        "lab/censor" to "يحدّد نوع الحجب ومكانه، ويخبر الصيّاد بأي حيلة يبدأ · 20 ثانية",
        "lab/camo" to "إن كان تطبيق واحد فقط لا يعمل (بنك مثلاً): أخرِجه من النفق",
        "lab/rings" to "إن كانت كل الطرق مغلقة: يبحث الصيّاد عن عنوان جديد",
        "lab/panel" to "يتأكد أن الخدمات تعمل على الخادم",
        "lab/report" to "إن لم يعمل بعد: أرسل التقرير")),
    Symptom("بطيء", listOf(
        "lab/speed" to "يقارن سرعة الشبكة المباشرة بسرعة النفق",
        "lab/light" to "زمن الاستجابة والسرعة بـ 2 ميغابايت فقط",
        "lab/cflanes" to "إن كان البطء بعد استهلاك معيّن: حدّ Cloudflare")),
    Symptom("الباقة تنفد بسرعة", listOf(
        "lab/data" to "أي تطبيق يستهلك الباقة أكثر",
        "lab/camo" to "أخرِج تطبيقات باقة «سوشيال» من النفق لتُحسب من باقتها",
        "lab/cflanes" to "وضع التوفير: حصة كل عنوان")),
    Symptom("ينقطع كثيراً", listOf(
        HEALTH_ROUTE to "إعدادات الهاتف التي توقف الاتصال والشاشة مغلقة",
        "lab/diary" to "هل الانقطاع في ساعات معيّنة من اليوم؟",
        "logs" to "سبب كل انقطاع بالوقت",
        "lab/report" to "أرسل التقرير إن تكرّر")),
)

/** 2.99.35: اسم الشبكة الإنجليزي جوه جملة عربية — يتعزل عشان مايتلخبطش («Mobile data · Vodafone») */
private fun iso(t: String) = "\u2068$t\u2069"

@Composable
private fun PulseBanner(p: ToolPulse.Pulse, onDoctor: () -> Unit) {
    val l = p.last
    val bad = l != null && !l.ok
    val bg = if (bad) com.redteam.snitunnel.ui.theme.CamoRust else SigLime
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(bg)
        .then(if (bad) Modifier.clickable(onClick = onDoctor) else Modifier).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        com.redteam.snitunnel.ui.components.ChameleonIcon(
            com.redteam.snitunnel.ui.components.ChameleonArt.KhakiSkin, Modifier.size(44.dp, 30.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(when {
                l == null -> "لم تتصل على ${iso(p.netLabel)} بعد"
                l.ok -> "آخر اتصال على ${iso(p.netLabel)} نجح"
                else -> "آخر محاولة على ${iso(p.netLabel)} فشلت"
            }, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SigOnLime, maxLines = 2)
            Text((l?.let { "${it.name} · ${ToolPulse.ago(it.at)}" } ?: "اضغط «اتصال» في الشاشة الرئيسية") +
                (if (bad) " · اضغط لفتح طبيب الشبكة" else ""),
                fontSize = 12.sp, color = SigOnLime.copy(alpha = 0.85f), maxLines = 2)
        }
    }
}

/** 2.99.37: أسماء أقصر للكروت الصغيرة («مسارات Cloudfl…» كانت بتتقص) */
private val TILE_SHORT = mapOf("lab/cflanes" to "Cloudflare")

@Composable
private fun Tile(t: LabTool, modifier: Modifier, index: Int, onOpen: (String) -> Unit, sub: String? = null,
                 content: @Composable ColumnScope.() -> Unit) {
    com.redteam.snitunnel.ui.components.SigCard(modifier.heightIn(min = 84.dp).riseIn(index), onClick = { onOpen(t.route) }) {
        // 2.99.35: fillMaxWidth بدل fillMaxSize — كارت السرعة كان بياكل الطول كله ويخفي مراقب البيانات
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(t.icon, null, tint = SigLime, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(TILE_SHORT[t.route] ?: t.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                sub?.let { Text(" — $it", fontSize = 11.sp, color = SigMuted, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
            }
            content()
        }
    }
}

@Composable
private fun Big(value: String, unit: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(value, style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 24.sp, color = SigLime)
        Spacer(Modifier.width(6.dp))
        Text(unit, fontSize = 11.sp, color = SigMuted, modifier = Modifier.padding(bottom = 4.dp))
    }
}

@Composable
private fun Dot(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 12.sp, color = SigMuted, maxLines = 2, lineHeight = 15.sp)
    }
}

@Composable
private fun Bar(f: Float, color: Color) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(SigLimeDim)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(f.coerceIn(0f, 1f)).background(color))
    }
}

/** نصف دايرة: السليم من الكل */
@Composable
private fun Gauge(ok: Int, total: Int, modifier: Modifier) {
    val track = SigLimeDim; val fill = if (ok == total) SigLime else if (ok * 2 >= total) BrandWarn else BrandError
    Box(modifier, contentAlignment = Alignment.BottomCenter) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val sw = 10.dp.toPx()
            val d = minOf(size.width, size.height * 2) - sw
            val tl = androidx.compose.ui.geometry.Offset((size.width - d) / 2, size.height - d / 2 - sw / 2)
            val sz = androidx.compose.ui.geometry.Size(d, d)
            val st = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            drawArc(track, 180f, 180f, false, tl, sz, style = st)
            if (total > 0) drawArc(fill, 180f, 180f * ok / total, false, tl, sz, style = st)
        }
        Text("$ok/$total", style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 18.sp)
    }
}

/** 24 مربع: كل ساعة بلون نسبة النجاح؛ الساعة الحالية ليها إطار */
@Composable
private fun HourStrip(hours: List<Double>) {
    val now = com.redteam.snitunnel.NetDiary.hourNow()
    // RTL: الصف بيبدأ من اليمين — نخلّي الساعات من الشمال لليمين زي الساعة
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        Column {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                hours.forEachIndexed { h, r ->
                    val c = when {
                        r < 0 -> Color.Transparent
                        r >= 0.5 -> SigLime.copy(alpha = (0.35f + 0.65f * r.toFloat()))
                        else -> BrandError.copy(alpha = (0.35f + 0.65f * (1 - r.toFloat())))
                    }
                    Box(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(2.dp)).background(c)
                        .border(if (h == now) 1.5.dp else 0.5.dp, if (h == now) SigText else SigLine, RoundedCornerShape(2.dp)))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                listOf("00", "06", "12", "18", "24").forEachIndexed { i, s ->
                    Text(s, style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 9.sp, color = SigMuted)
                    if (i < 4) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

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
private fun ToolTabsRow(t: ToolTabs) {
    val shape = RoundedCornerShape(6.dp)
    Row(Modifier.fillMaxWidth().clip(shape).border(1.dp, com.redteam.snitunnel.ui.theme.SigLine, shape).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        t.titles.forEachIndexed { i, title ->
            val on = i == t.selected
            Box(Modifier.weight(1f).clip(RoundedCornerShape(4.dp))
                .background(if (on) com.redteam.snitunnel.ui.theme.SigLime else Color.Transparent)
                .clickable { t.onSelect(i) }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                Text(title, fontSize = 13.sp, maxLines = 1,
                    color = if (on) com.redteam.snitunnel.ui.theme.SigOnLime else com.redteam.snitunnel.ui.theme.SigMuted)
            }
        }
    }
}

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
