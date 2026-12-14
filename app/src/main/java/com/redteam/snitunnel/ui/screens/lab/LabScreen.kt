package com.redteam.snitunnel.ui.screens.lab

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
        Text("أدوات متقدمة لفحص الشبكة والسيرفر — الاستخدام اليومي من Connect وServers.", fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val net = com.redteam.snitunnel.ui.components.rememberNetState()
        com.redteam.snitunnel.ui.components.WifiNamePrompt(net)
        NetRecoCard(net)
        (LAB_TOOLS + extraTools).forEach { t ->
            Card(onClick = { onOpen(t.route) }, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(12.dp), color = t.color.copy(alpha = 0.18f), modifier = Modifier.size(46.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(t.icon, null, tint = t.color) }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = MaterialTheme.typography.titleMedium)
                        Text(t.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** شريط علوي موحّد لشاشات المختبر */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabScaffold(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text(title) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = actions)
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content
        )
    }
}
