package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.CfSaver
import com.redteam.snitunnel.net.SpeedLimit
import kotlinx.coroutines.delay

/**
 * 2.99.14 — «مسارات Cloudflare» (problems.md #64): حالة كل عنوان في وضع التوفير، واللي اتعلّمه التطبيق عن الشبكة،
 * و«تجربة قياس الحد».
 */
@Composable
fun CfLanesScreen(onBack: () -> Unit) {
    var v by remember { mutableStateOf(CfSaver.view()) }
    var msg by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { v = CfSaver.view(); delay(2_000) } }

    LabScaffold("مسارات Cloudflare", onBack, info = "كل عنوان Cloudflare («مسار») على بيانات الجوال له حدّ استهلاك مجهول، " +
        "وعندما يبلغه يُغلق مدةً ثم يعود. وضع التوفير يتعلّم الحدّ ومدة الإغلاق مما يحدث فعلاً، ويوزّع الاستهلاك بين المسارات، " +
        "ويحدّد السرعة تلقائياً بحيث لا ينفد الاحتياطي، ويفحص المسارات المغلقة بمحاولة اتصال واحدة صغيرة ليعيدها فور عودتها.\n\n" +
        "«تجربة قياس الحد» تستهلك المسار الحالي حتى يُغلق لتعرف الحد الحقيقي في جلسة واحدة، ثم يقيس الفحص مدة الإغلاق. " +
        "ثمنها أن هذا المسار يبقى مغلقاً حتى يعود.") {
        val x = v
        if (x == null) { Text("لا بيانات بعد.", fontSize = 13.sp); return@LabScaffold }

        Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(when {
                    !x.enabled -> "وضع التوفير متوقف من الإعدادات"
                    x.engaged -> "يعمل الآن"
                    else -> "لا يعمل الآن — يعمل تلقائياً مع طرق Cloudflare على بيانات الجوال"
                }, fontWeight = FontWeight.SemiBold)
                Text("الحصة لكل مسار: ${x.quotaMb} ميغابايت" + (x.timeQuota?.let { " أو $it استعمال" } ?: "") +
                    if (x.blocks == 0) " (تقدير مبدئي)" else " (من ${x.blocks} إغلاق مُلاحَظ)", fontSize = 13.sp)
                Text("نوع الحد: ${x.trigger} · مدة الإغلاق: ${x.cool}" + if (x.coolLearned) "" else " (تقدير مبدئي)", fontSize = 13.sp)
                if (x.engaged) {
                    Text("الحد الآن: ↓ " + (if (x.capKbps > 0) "${SpeedLimit.chip(x.capKbps)} ميغابت/ث" else "بلا حد") +
                        " · الاستهلاك الفعلي: ${SpeedLimit.chip(x.useKbps)} · المستدام: ${SpeedLimit.chip(x.sustainKbps)}", fontSize = 13.sp)
                    x.eta?.let { Text(it, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                    if (x.exhausted) Text("استُهلكت كل المسارات مؤقتاً — ستعود تلقائياً", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                }
                // 2.99.17: النموذج مش واضح ← مفيش تقييد على الحصة
                if (!x.clear) Text("نمط الإغلاق غير واضح بعد، فلا تقييد ولا انتقال على أساس الحصة: السرعة حتى 1 ميغابت/ث، " +
                    "والانتقال فوري عند إغلاق موقع فعلاً.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp))
            }
        }

        // 2.99.17: أحداث الإغلاق بسياقها والفرضيات
        if (x.events.isNotEmpty()) Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("أحداث الإغلاق", fontWeight = FontWeight.SemiBold)
                x.events.forEach { Text(it, fontSize = 13.sp) }
            }
        }

        if (x.experiment) {
            OutlinedButton(onClick = { CfSaver.stopExperiment(); v = CfSaver.view() }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("إيقاف تجربة القياس")
            }
        } else {
            Button(onClick = { confirm = true }, enabled = x.engaged && !x.exhausted, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("تجربة قياس الحد")
            }
            if (!x.engaged) Text("تعمل التجربة وأنت متصل بطريقة Cloudflare على بيانات الجوال.", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        msg?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error) }
        if (x.lastExp.isNotBlank()) Text("آخر تجربة: ${x.lastExp}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (x.lanes.isEmpty()) Text("لا مسارات معروفة على هذه الشبكة بعد.", fontSize = 13.sp)
        x.lanes.forEach { l ->
            Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(l.name, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        Text(l.state.ar, fontSize = 13.sp, color = stateColor(l.state))
                    }
                    LinearProgressIndicator(progress = { l.frac.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(),
                        color = stateColor(l.state))
                    Text("${l.usedMb} ميغابايت · ${l.detail}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("تجربة قياس الحد") },
        text = { Text("سيُستهلك المسار الحالي بلا حد سرعة من وضع التوفير وبلا انتقال حتى يُغلق، لمعرفة الحد الحقيقي. " +
            "بعدها يبقى هذا المسار مغلقاً حتى يعود (نحو ${v?.cool ?: "ساعتين"})، وينتقل الاتصال إلى مسار آخر. " +
            "تتوقف التجربة تلقائياً عند 500 ميغابايت أو بعد 90 دقيقة. شغّل فيديو أو تحميلاً لتسريعها.") },
        confirmButton = { TextButton(onClick = { confirm = false; msg = CfSaver.startExperiment(); v = CfSaver.view() }) { Text("ابدأ") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("إلغاء") } },
    )
}

@Composable
private fun stateColor(s: CfSaver.State): Color = when (s) {
    CfSaver.State.CURRENT -> com.redteam.snitunnel.ui.theme.Tone.Sea
    CfSaver.State.READY -> com.redteam.snitunnel.ui.theme.Tone.Green
    CfSaver.State.SPENT -> com.redteam.snitunnel.ui.theme.Tone.Amber
    CfSaver.State.COOLING -> MaterialTheme.colorScheme.error
    CfSaver.State.EXPERIMENT -> com.redteam.snitunnel.ui.theme.Tone.Plum
}
