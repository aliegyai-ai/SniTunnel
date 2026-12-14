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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** أداة في المختبر */
data class LabTool(val route: String, val title: String, val desc: String, val icon: ImageVector, val color: Color)

val LAB_TOOLS = listOf(
    LabTool("lab/auto", "Auto Setup", "زر واحد: يفحص الشبكة ويجرّب كل شيء ويحفظ أفضل 3 إعدادات لها", Icons.Filled.AutoFixHigh, Color(0xFF34D399)),
    LabTool("lab/doctor", "Network Doctor", "يفحص الشبكة الحالية ويخبرك بما هو محجوب وأي بروتوكول سيعمل", Icons.Filled.MedicalServices, Color(0xFF4ADE80)),
    LabTool("lab/payload", "Payload Workshop", "Repeater وIntruder وتطوير جيني — خط زمني لكل تجربة ويقولك مين قطع الاتصال", Icons.Filled.Science, Color(0xFFA78BFA)),
    LabTool("lab/scanner", "Scanner", "فحص عناوين Cloudflare ومنافذها لأي سيرفر", Icons.Filled.Radar, Color(0xFF60A5FA)),
    LabTool("lab/resolvers", "DNS Resolvers", "يلاقي resolvers على الشبكة دي توصل لسيرفر DNSTT — وDNSTT يبدأ بأسرعهم", Icons.Filled.Dns, Color(0xFFF59E0B)),
    LabTool("lab/book", "Address Book", "دفتر العناوين: كل عنوان بسرعته وزمنه على كل شبكة — حذف وإضافة وتثبيت وفحص", Icons.Filled.Contacts, Color(0xFF2DD4BF)),
    LabTool("lab/hunter", "Cloudflare Hunter", "يوسّع من العناوين اللي نجحت على شبكتك، ويتأكد إنها بتوصل لسيرفرك فعلاً", Icons.Filled.TravelExplore, Color(0xFFF97316)),
    LabTool("lab/speed", "Speed Test", "سرعة الشبكة مباشرة وعبر النفق، مع التذبذب والسجل", Icons.Filled.Speed, Color(0xFF22D3EE)),
    LabTool("lab/tournament", "Tournament", "يختبر كل سيرفراتك بتحميل حقيقي ويرتّبها", Icons.Filled.EmojiEvents, Color(0xFFFACC15)),
    LabTool("lab/awg", "AmneziaWG Test", "يختبر مصافحة AmneziaWG ويقارن حزم التمويه (YouTube / Vodafone / بدون) على الشبكة الحالية", Icons.Filled.VpnLock, Color(0xFFE879F9)),
    LabTool("lab/panel", "Server Panel", "حالة السيرفر وخدماته وسجلاته، وإعادة تشغيل أي خدمة", Icons.Filled.Terminal, Color(0xFFFBBF24)),
    LabTool("logs", "Logs", "سجل الأحداث مع فلترة بالمستوى والفئة، ونسخ ومشاركة — والتشخيص", Icons.Filled.ReceiptLong, Color(0xFF94A3B8)),
    LabTool("lab/data", "Data Monitor", "أي تطبيق يستهلك باقتك أكثر — على الداتا والواي فاي", Icons.Filled.DataUsage, Color(0xFFF472B6)),
)

@Composable
fun LabScreen(extraTools: List<LabTool> = emptyList(), onOpen: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Tools", style = MaterialTheme.typography.headlineSmall)
        Text("أدوات متقدمة · الاستخدام اليومي من Connect", style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val net = com.redteam.snitunnel.ui.components.rememberNetState()
        com.redteam.snitunnel.ui.components.WifiNamePrompt(net)
        NetRecoCard(net)
        val all = LAB_TOOLS + extraTools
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
                                Text(TOOL_SHORT[t.route] ?: t.desc, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2,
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
    "تشخيص" to setOf("logs", "lab/doctor", "lab/data", "lab/panel"),
    "عناوين وشبكة" to setOf("lab/scanner", "lab/book", "lab/hunter", "lab/resolvers", "lab/speed"),
    "معامل" to setOf("lab/auto", "lab/payload", "lab/awg", "lab/tournament")
)

private val TOOL_SHORT = mapOf(
    "logs" to "فلترة بالمستوى والفئة",
    "lab/doctor" to "فحص شامل للشبكة والسيرفر",
    "lab/data" to "مين بيستهلك الباقة",
    "lab/panel" to "خدمات السيرفر وسجلاته",
    "lab/scanner" to "عناوين Cloudflare الشغالة",
    "lab/book" to "العناوين حسب الشبكة",
    "lab/hunter" to "جيران العناوين الناجحة",
    "lab/resolvers" to "سيرفرات DNS الشغالة",
    "lab/speed" to "السرعة مباشرة وعبر النفق",
    "lab/auto" to "يعمل الطرق من البطاقة",
    "lab/payload" to "ابني وجرّب Payloads",
    "lab/awg" to "حزم تمويه AmneziaWG",
    "lab/tournament" to "يرتّب سيرفراتك بتحميل حقيقي"
)

/** شريط علوي موحّد لشاشات المختبر */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabScaffold(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text(title) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = actions)
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content
        )
    }
}
