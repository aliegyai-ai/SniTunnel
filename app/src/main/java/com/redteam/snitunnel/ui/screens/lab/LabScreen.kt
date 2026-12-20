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

/** أداة في المختبر */
data class LabTool(val route: String, val title: String, val desc: String, val icon: ImageVector, val color: Color)

val LAB_TOOLS = listOf(
    // تشخيص
    LabTool("lab/doctor", "طبيب الشبكة", "فحص الشبكة، واختبار كل الطرق، وتشخيص Cloudflare", Icons.Outlined.MedicalServices, com.redteam.snitunnel.ui.theme.Tone.Green),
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
    LabTool("lab/data", "مراقب البيانات", "أي تطبيق يستهلك باقتك أكثر", Icons.Outlined.DataUsage, com.redteam.snitunnel.ui.theme.Tone.Rose),
    // معامل
    LabTool("lab/auto", "الإعداد التلقائي", "يعمل الطرق من بطاقة الخادم", Icons.Outlined.AutoFixHigh, com.redteam.snitunnel.ui.theme.Tone.Teal),
    LabTool("lab/payload", "ورشة الحمولات", "Repeater وIntruder وتطوير جيني", Icons.Outlined.Science, com.redteam.snitunnel.ui.theme.Tone.Plum),
    LabTool("lab/awg", "اختبار AmneziaWG", "حزم تمويه AmneziaWG", Icons.Outlined.VpnLock, com.redteam.snitunnel.ui.theme.Tone.Magenta),
    LabTool("lab/light", "اختبار خفيف", "زمن الاستجابة والسرعة بـ 2 ميغابايت فقط", Icons.Outlined.Speed, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/chameleon", "معاينة الحرباية", "الشكل الجديد: الأوضاع الأربعة وأيقونات الخوادم (مؤقتة)", Icons.Outlined.Palette, com.redteam.snitunnel.ui.theme.Tone.Olive),
    LabTool("lab/reality", "Reality: تجربة الأسماء", "أي اسم (يوتيوب، جوجل، مواقع أخرى) يعبر بـ Reality على هذه الشبكة", Icons.Outlined.NetworkCheck, com.redteam.snitunnel.ui.theme.Tone.Olive),
)

@Composable
fun LabScreen(extraTools: List<LabTool> = emptyList(), onOpen: (String) -> Unit) {
    // 2.87 (طلب علي): كروت أيقونة واسم بس (3 في الصف)، والأدوات اللي مالهاش خادم مناسب بتستخبى،
    // والنادرة تحت «المزيد» مقفولة
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth().height(76.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("الأدوات", style = MaterialTheme.typography.headlineSmall)
        }
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val profiles by com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.collectAsState()
        val hasPayload = profiles.any { it.protocol.usesPayload }
        val hasAwg = profiles.any { it.protocol.isAwg }
        val all = (LAB_TOOLS + extraTools).filter { t ->
            when (t.route) {
                "lab/payload" -> hasPayload
                "lab/awg" -> hasAwg
                else -> true
            }
        }
        var idx = 0
        @Composable
        fun Grid(tools: List<LabTool>) {
            tools.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { t ->
                        val i = idx++
                        com.redteam.snitunnel.ui.components.SigCard(
                            Modifier.weight(1f).height(96.dp).riseIn(i), onClick = { onOpen(t.route) }) {
                            Column(Modifier.fillMaxSize().padding(horizontal = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Icon(t.icon, null, tint = com.redteam.snitunnel.ui.theme.SigLime, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.height(10.dp))
                                Text(t.title, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 2,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 16.sp)
                            }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        TOOL_GROUPS.forEach { (title, routes) ->
            val tools = all.filter { it.route in routes }
            if (tools.isEmpty()) return@forEach
            com.redteam.snitunnel.ui.components.SectionLabel(title, Modifier.padding(top = 6.dp))
            Grid(tools)
        }
        // «المزيد»: كل اللي مش في المجموعات (الإعداد التلقائي، ورشة الحمولات، اختبار AmneziaWG، DNS Resolvers…)
        val more = all.filter { t -> TOOL_GROUPS.none { t.route in it.second } }
        if (more.isNotEmpty()) {
            var open by com.redteam.snitunnel.ui.components.rememberKept("Lab.more") { false }
            com.redteam.snitunnel.ui.components.SigCard(Modifier.fillMaxWidth().padding(top = 8.dp), onClick = { open = !open }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("المزيد · ${more.size}", fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                        if (!open) Text(more.joinToString(" · ") { it.title }, fontSize = 12.sp, maxLines = 1,
                            color = com.redteam.snitunnel.ui.theme.SigMuted, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = com.redteam.snitunnel.ui.theme.SigMuted)
                }
            }
            if (open) Grid(more)
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** ترتيب الأدوات في مجموعات (Tools) */
private val TOOL_GROUPS = listOf(
    "تشخيص" to setOf("lab/doctor", "lab/diary", "lab/speed", "lab/report"),
    "متابعة" to setOf("tried", "lab/rings", "lab/book", "lab/cflanes", "lab/panel", "logs", "lab/data"),
    // 2.99.21: تجربة Reality بأسماء يوتيوب ظاهرة لحد ما Reality يبقى الوضع الأساسي (problems.md #71)
    "تجربة" to setOf("lab/chameleon", "lab/reality", "lab/light")
    // الباقي (الإعداد التلقائي، ورشة الحمولات، اختبار AmneziaWG، DNS Resolvers) تحت «المزيد»
)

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
