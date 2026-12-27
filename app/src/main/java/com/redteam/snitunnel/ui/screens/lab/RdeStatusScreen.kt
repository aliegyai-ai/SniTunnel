package com.redteam.snitunnel.ui.screens.lab

// ملخص تطوّر المكوّنات، مستقل عن قياسات الشبكة وحالة البناء.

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class PhaseState(val label: String) {
    Ready("مُعدّ"),
    Scaffold("تنفيذ جزئي"),
    Contract("تصميم فقط"),
    Blocked("معلّق"),
    Pending("بانتظار بيانات")
}

private data class PhaseRow(
    val id: String,
    val title: String,
    val description: String,
    val state: PhaseState,
)

private val PHASES = listOf(
    PhaseRow("0.1", "عيّنات الاختبار",
        "أُعدّت عيّنتان من التقارير المكتوبة. لم تُسجّل الحالتان على الجوال بعد.",
        PhaseState.Ready),
    PhaseRow("0.2", "اختبارات التصنيف",
        "تراجع بنية العيّنات والنتائج المسجّلة فيها. لا تختبر أداء المحرّك على شبكة حقيقية.",
        PhaseState.Ready),
    PhaseRow("1a", "احتساب استهلاك الباقة",
        "لا تُستخدم عدّادات الجوال وحدها لتحديد الخصم من الباقة. يتطلب الدمج موافقتك.",
        PhaseState.Blocked),
    PhaseRow("1b.1", "ضوابط الاتصال",
        "يفحص المشروع الشيفرة للتأكد من عدم فتح اتصالات مباشرة في وحدة القياس.",
        PhaseState.Ready),
    PhaseRow("1b.2", "وحدة القياس",
        "يوجد تنفيذ أولي منفصل عن التطبيق. لا تمثل القيمة الصفرية لاختبار السرعة قياساً فعلياً هنا.",
        PhaseState.Scaffold),
    PhaseRow("1c", "مراجعة الحالتين 30 و69",
        "يلزم سجلّ من الجوال لكل حالة للتحقق من تشخيص الاتصال وتقدير مدة الانقطاع.",
        PhaseState.Pending),
    PhaseRow("2", "توحيد التقييم وسجلّ النتائج",
        "حُدّدت طريقة تبادل النتائج. لم يُنقل السجلّ الحالي إلى المكوّن الجديد.",
        PhaseState.Contract),
    PhaseRow("3", "المنفّذ الموحّد",
        "واجهة التشغيل معرّفة. عند طلب التشغيل تُعرض حالة عدم التوفر دون بدء جلسة.",
        PhaseState.Contract),
    PhaseRow("4", "نقل البيانات عبر MASQUE",
        "أُعدّ جزء من المكوّن. لم يكتمل نقل البيانات عبره في التطبيق.",
        PhaseState.Scaffold),
    PhaseRow("4.5", "التحقق من الرسائل الموقّعة",
        "تُفحص صلاحية الرسالة وتوقيعها. يتطلب التفعيل مفتاح ثقة معتمداً.",
        PhaseState.Scaffold),
    PhaseRow("5-A", "توزيع البيانات على مسارات متوازية",
        "حُدّدت واجهة الموزّع الجديد. لم يبدأ استخدامها لنقل البيانات.",
        PhaseState.Contract),
    PhaseRow("5-B", "تحديث ملفات التعريف",
        "قناة التحديث غير مفعّلة. تبقى الإعدادات الحالية دون تغيير.",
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
                "حالة تطوير المكوّنات في هذا الإصدار. لا تُجري هذه الصفحة أي فحص للشبكة.",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            for (p in PHASES) PhaseCard(p)
            Spacer(Modifier.height(8.dp))
            Text(
                "إعداد المكوّن لا يعني تفعيله أو اكتمال اختباره على الجوال.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PhaseCard(p: PhaseRow) {
    val icon = when (p.state) {
        PhaseState.Ready -> Icons.Outlined.CheckCircle
        PhaseState.Scaffold -> Icons.Outlined.Construction
        PhaseState.Contract -> Icons.Outlined.Description
        PhaseState.Pending -> Icons.Outlined.Schedule
        PhaseState.Blocked -> Icons.Outlined.Block
    }
    val tint = when (p.state) {
        PhaseState.Ready -> MaterialTheme.colorScheme.primary
        PhaseState.Scaffold -> MaterialTheme.colorScheme.tertiary
        PhaseState.Contract -> MaterialTheme.colorScheme.secondary
        PhaseState.Pending -> MaterialTheme.colorScheme.onSurfaceVariant
        PhaseState.Blocked -> MaterialTheme.colorScheme.error
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("المرحلة \u2066${p.id}\u2069 · ${p.state.label}",
                    color = tint, style = MaterialTheme.typography.labelLarge)
            }
            Text(p.title, fontWeight = FontWeight.SemiBold)
            Text(p.description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
