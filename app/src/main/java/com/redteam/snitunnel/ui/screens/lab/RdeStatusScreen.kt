package com.redteam.snitunnel.ui.screens.lab

// RDE Phase scaffold UI — شاشة تعرض حالة محرك تشخيص المسارات ومكوّناته.
// مش بتستدعي أي كود runtime — بس بتعرض ما هو جاهز في الـbranch route-diagnostics-engine.

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class PhaseState { Ready, Scaffold, Contract, Blocked, Pending }

private data class PhaseRow(
    val id: String,
    val title: String,
    val description: String,
    val state: PhaseState,
)

private val PHASES = listOf(
    PhaseRow("0.1", "ملفات الاختبار (fixtures)",
        "problem_30 و problem_69 مكتوبين من docs/problems.md. التقاط الراو الحقيقي من هاتفك مطلوب للمرحلة 1c.",
        PhaseState.Ready),
    PhaseRow("0.2", "اختبارات التصنيف المجمّدة",
        "FixtureParser + 10 اختبارات تقرأ fixtures وتفرّز المدخل→bucket. أي تعديل بدون تحديث يكسرها.",
        PhaseState.Ready),
    PhaseRow("1a", "دمج Meter في عقل الصيّاد",
        "محجوبة إلى أن تؤكّد BILLING_MANUAL أن KERNEL_BYTES يعكس الباقة على شبكتك، أو موافقة صريحة على منهجية أخرى.",
        PhaseState.Blocked),
    PhaseRow("1b.1", "عقد ProbeEngine + بوابة CI",
        "ProbeEngine interface + ci_no_socket.sh (في build.yml). snscan هو المالك الوحيد للسوكيت.",
        PhaseState.Ready),
    PhaseRow("1b.2", "تنفيذ SnscanProbeEngine",
        "dns/cf/tls/quic تعمل عبر subprocess لـlibsnscan.so. speed=0.0 حتى يُضاف snscan v2. 10 unit tests خضراء.",
        PhaseState.Ready),
    PhaseRow("1c", "إصلاح #30 و #69",
        "ينتظر: التقاط الراو الحقيقي من هاتفك (الفحص الذي أعطى UDP_BLOCKED خطأً + سجل تقدير مدة القفل).",
        PhaseState.Pending),
    PhaseRow("2", "عقل واحد (HuntBrain + AddressStore)",
        "عقود موجودة. HunterBrain + HuntOdds + HunterMemory + NumberHunt لم تُدمج بعد.",
        PhaseState.Contract),
    PhaseRow("3", "منفّذ واحد (HuntRunner)",
        "عقد موجود. ConnectionHunter (~2300 سطر) + WifiHunter(+6) لم تُقلّص بعد.",
        PhaseState.Contract),
    PhaseRow("4", "MASQUE (HTTP/3 CONNECT-UDP)",
        "native/masque Rust scaffold يبني (cargo check ✅). H3 CONNECT-UDP + SOCKS5 forwarding في commits لاحقة.",
        PhaseState.Scaffold),
    PhaseRow("4.5", "شبكة اللقاء (Rendezvous)",
        "EnvelopeCodec (Ed25519) + GithubGistSource + DoH3TxtSource (2 من 4). Nostr و WT DHT بعد.",
        PhaseState.Scaffold),
    PhaseRow("5-A", "موزّع المسارات المتوازية",
        "عقد موجود. تشغيل K transports بالتوازي (MPTCP-style scheduler) لم يُنفّذ.",
        PhaseState.Contract),
    PhaseRow("5-B", "قناة تحديثات موقّعة",
        "عقد موجود. Minisign + sigstore. ملفات تعريف transport مع تحديثات منفصلة عن الـAPK.",
        PhaseState.Contract),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RdeStatusScreen(onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("محرك تشخيص المسارات") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "فرع route-diagnostics-engine — إعادة هيكلة الصيّاد وفق docs/redesign.md.",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LegendRow()
            Spacer(Modifier.height(4.dp))
            for (p in PHASES) PhaseCard(p)
            Spacer(Modifier.height(8.dp))
            Text(
                "كل feature flag في config/features.json افتراضيته false. لا شيء من المرحلة مُفعّل تلقائياً.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun LegendRow() {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LegendChip(PhaseState.Ready, "جاهز")
        LegendChip(PhaseState.Scaffold, "هيكل")
        LegendChip(PhaseState.Contract, "عقد")
        LegendChip(PhaseState.Pending, "معلّقة")
        LegendChip(PhaseState.Blocked, "محجوبة")
    }
}

@Composable
private fun LegendChip(state: PhaseState, label: String) {
    val (ic, tint) = iconAndColor(state)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(ic, null, tint = tint, modifier = Modifier.size(14.dp))
        Text(label, fontSize = 12.sp)
    }
}

@Composable
private fun PhaseCard(p: PhaseRow) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (ic, tint) = iconAndColor(p.state)
                Icon(ic, null, tint = tint, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("${p.id} — ${p.title}", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            Text(p.description, fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun iconAndColor(state: PhaseState): Pair<ImageVector, Color> = when (state) {
    PhaseState.Ready    -> Icons.Outlined.CheckCircle to Color(0xFF2E7D32)
    PhaseState.Scaffold -> Icons.Outlined.Construction to Color(0xFFEF6C00)
    PhaseState.Contract -> Icons.Outlined.Description to Color(0xFF1565C0)
    PhaseState.Pending  -> Icons.Outlined.Schedule to Color(0xFF6D4C41)
    PhaseState.Blocked  -> Icons.Outlined.Block to Color(0xFF9E9E9E)
}
