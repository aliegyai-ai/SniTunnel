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
    LabTool("lab/doctor", "طبيب الشبكة", "فحص الشبكة، واختبار كل الطرق في تقرير واحد", Icons.Outlined.MedicalServices, Color(0xFF4ADE80)),
    LabTool("lab/diary", "مفكرة الشبكة", "أي طريقة تعمل في أي ساعة", Icons.Outlined.CalendarMonth, Color(0xFF4ADE80)),
    LabTool("lab/speed", "اختبار السرعة", "سرعة الشبكة، وترتيب الخوادم، وقياس المحرّكات", Icons.Outlined.Speed, Color(0xFF22D3EE)),
    LabTool("lab/report", "تقرير شامل", "كل شيء في نص واحد، من غير IP وكلمات مرور", Icons.Outlined.Summarize, Color(0xFF94A3B8)),
    // متابعة
    LabTool("tried", "الطرق المجرَّبة", "خادمي، والطرق التي نجحت سابقاً", Icons.Outlined.History, Color(0xFFC6F432)),
    LabTool("lab/book", "دفتر العناوين", "العناوين حسب الشبكة، وباحث العناوين", Icons.Outlined.MenuBook, Color(0xFF2DD4BF)),
    LabTool("lab/panel", "لوحة الخادم", "حالة الخادم وخدماته وسجلاته، وإعادة تشغيل أي خدمة", Icons.Outlined.Terminal, Color(0xFFFBBF24)),
    LabTool("logs", "السجلات", "سجل الأحداث مع فلترة بالمستوى والفئة", Icons.Outlined.ReceiptLong, Color(0xFF94A3B8)),
    LabTool("lab/data", "مراقب البيانات", "أي تطبيق يستهلك باقتك أكثر", Icons.Outlined.DataUsage, Color(0xFFF472B6)),
    // معامل
    LabTool("lab/auto", "الإعداد التلقائي", "يعمل الطرق من بطاقة الخادم", Icons.Outlined.AutoFixHigh, Color(0xFF34D399)),
    LabTool("lab/payload", "ورشة الحمولات", "Repeater وIntruder وتطوير جيني", Icons.Outlined.Science, Color(0xFFA78BFA)),
    LabTool("lab/awg", "AmneziaWG Test", "حزم تمويه AmneziaWG", Icons.Outlined.VpnLock, Color(0xFFE879F9)),
    LabTool("lab/resolvers", "DNS Resolvers", "خوادم DNS التي تصل إلى DNSTT", Icons.Outlined.Dns, Color(0xFFF59E0B)),
)

@Composable
fun LabScreen(extraTools: List<LabTool> = emptyList(), onOpen: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("الأدوات", style = MaterialTheme.typography.headlineSmall)
        Text("أدوات متقدمة · الاستخدام اليومي من «اتصال»", fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val profiles by com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.collectAsState()
        // DNS Resolvers بيظهر بس لو في طريقة DNSTT (DNSTT واقف من 2.57)
        val hasDnstt = profiles.any { it.protocol.isDnstt }
        val all = (LAB_TOOLS + extraTools).filter { it.route != "lab/resolvers" || (hasDnstt && com.redteam.snitunnel.profile.ProtocolType.SSH_DNSTT.implemented) }
        var idx = 0
        TOOL_GROUPS.forEachIndexed { gi, (title, routes) ->
            val tools = all.filter { it.route in routes } + if (gi == TOOL_GROUPS.lastIndex) all.filter { t -> TOOL_GROUPS.none { t.route in it.second } } else emptyList()
            if (tools.isEmpty()) return@forEachIndexed
            com.redteam.snitunnel.ui.components.SectionLabel(title, Modifier.padding(top = 6.dp))
            tools.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { t ->
                        val i = idx++
                        com.redteam.snitunnel.ui.components.SigCard(
                            Modifier.weight(1f).heightIn(min = 104.dp).riseIn(i), onClick = { onOpen(t.route) }) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(t.icon, null, tint = com.redteam.snitunnel.ui.theme.SigLime, modifier = Modifier.size(22.dp))
                                Text(t.title, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1)
                                Text(t.desc, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** ترتيب الأدوات في مجموعات (Tools) */
private val TOOL_GROUPS = listOf(
    "تشخيص" to setOf("lab/doctor", "lab/diary", "lab/speed", "lab/report"),
    "متابعة" to setOf("tried", "lab/book", "lab/panel", "logs", "lab/data"),
    "معامل" to setOf("lab/auto", "lab/payload", "lab/awg", "lab/resolvers")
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
fun LabScaffold(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    val tabs = LocalToolTabs.current
    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text(tabs?.title ?: title) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = actions)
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
