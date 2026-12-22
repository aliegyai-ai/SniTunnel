package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.UsageMeter
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*

/** 2.99.48: «التقليم» — اللي ماستخدمتوش من [UsageMeter]: أدوات (إخفاء) وطرق (حذف بتأكيد) */
@Composable
fun PruneScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    val days = remember { UsageMeter.days(ctx) }
    val ready = days >= UsageMeter.DAYS
    val hidden = remember(tick) { UsageMeter.hiddenTools(ctx) }
    // نفس فلتر صفحة الأدوات: ورشة الحمولات وAmneziaWG بيظهروا بس لو فيه طريقة من نوعهم
    val tools = LAB_TOOLS.filter { t ->
        t.route != PRUNE_ROUTE && when (t.route) {
            "lab/payload" -> profiles.any { it.protocol.usesPayload }
            "lab/awg" -> profiles.any { it.protocol.isAwg }
            else -> true
        }
    }
    val unusedTools = remember(tick, tools) { tools.filter { it.route !in hidden && UsageMeter.toolOpens(ctx, it.route) == 0 } }
    val stats = remember(tick, profiles) { profiles.associate { it.id to UsageMeter.methodStat(ctx, it.id) } }
    val failed = profiles.filter { stats[it.id]?.let { s -> s.first > 0 && s.second == 0 } == true }
    val untried = profiles.filter { stats[it.id]?.first == 0 }
    var confirm by remember { mutableStateOf<ServerProfile?>(null) }

    LabScaffold("التقليم", onBack, info = "يعدّ التطبيق على هاتفك فقط — دون إرسال أي شيء — كم مرة فتحت كل أداة، وكم مرة جُرِّبت كل طريقة ونجحت. " +
        "بعد \u2066${UsageMeter.DAYS}\u2069 يوماً تظهر هنا الأشياء التي لم تستخدمها. إخفاء الأداة لا يحذفها من التطبيق، ويمكن إرجاعها من هنا، " +
        "وتظهر القائمة في التقرير الشامل لتُحذف من التطبيق في نسخة قادمة.") {
        SectionCard("حالة العدّاد", Icons.Outlined.ContentCut,
            subtitle = if (ready) "اكتمل الجمع (\u2066$days\u2069 يوماً)" else "اليوم \u2066$days\u2069 من \u2066${UsageMeter.DAYS}\u2069") {
            LinearProgressIndicator(progress = { (days.toFloat() / UsageMeter.DAYS).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Hint(if (ready) "هذه اقتراحات مبنية على استخدامك الفعلي."
                 else "ما زال الجمع مستمراً — الاقتراحات أدناه مبكرة وقد تتغيّر.")
        }

        SectionCard("أدوات لم تفتحها", Icons.Outlined.VisibilityOff, subtitle = "\u2066${unusedTools.size}\u2069 من \u2066${tools.size}\u2069") {
            if (unusedTools.isEmpty()) Hint("فتحت كل الأدوات مرة واحدة على الأقل.")
            unusedTools.forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, fontSize = 14.sp)
                        Text(t.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                    TextButton(onClick = { UsageMeter.setHidden(ctx, t.route, true); tick++ }) { Text("أخفِها") }
                }
            }
        }

        SectionCard("طرق لم تنجح ولا مرة", Icons.Outlined.Delete, subtitle = "جُرِّبت ولم تتصل أبداً") {
            if (failed.isEmpty()) Hint("لا توجد — كل طريقة جُرِّبت نجحت مرة على الأقل.")
            failed.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontSize = 14.sp)
                        Text("جُرِّبت \u2066${stats[p.id]?.first ?: 0}\u2069 مرة · نجحت \u20660\u2069", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { confirm = p }) { Text("احذفها") }
                }
            }
            if (untried.isNotEmpty()) Hint("لم تُجرَّب بعد: " + untried.joinToString("، ") { it.name })
        }

        val hiddenTools = tools.filter { it.route in hidden }
        if (hiddenTools.isNotEmpty()) SectionCard("أدوات مخفية", Icons.Outlined.Visibility) {
            hiddenTools.forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.title, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { UsageMeter.setHidden(ctx, t.route, false); tick++ }) { Text("أرجِعها") }
                }
            }
        }
    }

    confirm?.let { p ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("حذف «${p.name}»؟") },
            text = { Text("جُرِّبت \u2066${stats[p.id]?.first ?: 0}\u2069 مرة ولم تنجح. ستُحذف من قائمة الخوادم، ويمكن إضافتها لاحقاً من «الإعداد التلقائي».") },
            confirmButton = { TextButton(onClick = {
                UsageMeter.noteDeleted(ctx, p.name); store.delete(p.id); confirm = null; tick++
            }) { Text("احذف") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("إلغاء") } })
    }
}

const val PRUNE_ROUTE = "lab/prune"
