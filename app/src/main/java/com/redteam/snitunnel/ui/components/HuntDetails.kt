package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.ui.theme.*

/** تفاصيل مستكشف فودافون وهو شغّال (2.87، ومن 2.99.61 مشتركة بين «اتصال» و«مستكشف المسارات»). [now] = الساعة، عشان عدّاد الانتظار. [inHunter] = لوح مستكشف المسارات فوق عارض الأزرار والمجموعة خلاص */
@Composable
fun HuntDetails(hunt: ConnectionHunter.State, now: Long, modifier: Modifier = Modifier, inHunter: Boolean = false, onOpenWays: () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!inHunter) {
        HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
        Text("~${"%.1f".format(java.util.Locale.US, hunt.bytes / 1048576.0)} ميغابايت", style = MonoStyle, fontSize = 13.sp, color = SigMuted)
        if (hunt.waitUntil > now && hunt.waitWhy == "budget")
            Text("بلغ البحث حد اليوم على هذه الشبكة", fontSize = 13.sp, color = BrandWarn)
        if (hunt.waitUntil > now && hunt.waitWhy == "enough")
            Text("تعمل هنا 3 أنواع طرق — يكفي؛ يتأكد منها فقط", fontSize = 13.sp, color = SigLime)
        if (hunt.skipped.isNotBlank()) Text(hunt.skipped, fontSize = 13.sp, color = SigMuted, maxLines = 2)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hunt.waitUntil > now && hunt.waitWhy != "budget")
                OutlinedButton(onClick = { ConnectionHunter.searchNow() }, modifier = Modifier.weight(1f)) {
                    Text("ابحث الآن")
                }
            OutlinedButton(onClick = { ConnectionHunter.stop() }, modifier = Modifier.weight(1f)) {
                Text("أوقف البحث", color = BrandError)
            }
        }
        if (hunt.ring.isNotBlank()) Text(hunt.ring, fontSize = 13.sp, color = SigMuted)
        }
        // 2.99.50: المحقّق — نوع الحجب هنا وبأي طرق سيبدأ مستكشف المسارات
        if (hunt.detective.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(hunt.detective, fontSize = 13.sp, lineHeight = 19.sp, color = SigLime, modifier = Modifier.weight(1f))
            InfoButton("المحقّق", hunt.detectiveMore)
        }
        if (hunt.traits.isNotBlank()) Text(hunt.traits, fontSize = 13.sp, color = BrandWarn, maxLines = 3)
        // 2.99.31: عقل مستكشف المسارات — اتعلّم إيه على الشبكة دي
        if (hunt.brain.isNotBlank()) Text(hunt.brain, fontSize = 13.sp, color = Tone.Olive, maxLines = 4)
        if (hunt.nearMiss > 0) Text("${hunt.nearMiss} نسخة معدّلة من محاولات اقتربت من النجاح", fontSize = 13.sp, color = SigMuted)
        if (hunt.checked > 0 || hunt.found.isNotEmpty()) {
            val line = buildString {
                if (hunt.checkedRoutes > 0) append("القديمة: ${hunt.liveRoutes} من ${hunt.checkedRoutes} طرق تعمل (${hunt.liveCount} نسخ)")
                if (hunt.found.isNotEmpty()) { if (isNotEmpty()) append(" · "); append("جديدة ✨: ${hunt.found.size}") }
                if (hunt.cfBlocked) { if (isNotEmpty()) append("\n"); append("Cloudflare مغلق على هذه الشبكة") }
            }
            Text(line, fontSize = 13.sp, color = if (hunt.found.isNotEmpty()) SigLime else SigMuted)
            Text("رؤيتها في «طرقي» ›", fontSize = 13.sp, color = SigLime, modifier = Modifier.clickable { onOpenWays() })
        }
        hunt.verify?.let { VerifyBox(it) }
        if (hunt.udpNote.isNotBlank()) Text(hunt.udpNote, fontSize = 13.sp, color = BrandWarn)
        if (hunt.preCheck.isNotBlank()) Text(hunt.preCheck, fontSize = 13.sp, color = SigMuted, maxLines = 2)
        HunterToolsPanel(running = true)
        if (hunt.tools.isNotBlank()) Text(hunt.tools, fontSize = 13.sp, color = SigMuted, maxLines = 8)
        hunt.recent.take(4).forEach { a ->
            key(a.label + a.stage + a.ok) {
                val line = "${if (a.ok) "✓" else "✗"}  ${a.label}${if (a.note.isNotBlank()) " · " + a.note else ""}"
                Text(line, style = mono(line), fontSize = 13.sp, maxLines = 1, color = if (a.ok) SigLime else SigMuted)
            }
        }
    }
}

/**
 * 2.71: أدوات مستكشف المسارات — الأداة اللي شغّالة دلوقتي + حالة كل أداة (✓ اشتغلت · ✗ فشلت · — مش موجودة · · لسه/اتخطّت)،
 * عشان تتأكد إن كل الأدوات اللي نزلت شغّالة.
 */
@Composable
private fun HunterToolsPanel(running: Boolean) {
    val rows by com.redteam.snitunnel.net.ToolBox.Log.rows.collectAsStateWithLifecycle()
    if (rows.isEmpty()) return
    var open by remember { mutableStateOf(running) }
    val cur = rows.values.filter { it.st == com.redteam.snitunnel.net.ToolBox.St.RUNNING }.maxByOrNull { it.at }
    if (running) Text(
        if (cur != null) "🔧 الأداة العاملة: ${cur.name}" + (if (cur.note.isNotBlank()) " — ${cur.note}" else "")
        else "🔧 الأداة العاملة: — (يجرّب الطرق نفسها)",
        fontSize = 13.sp, color = SigLime, maxLines = 2)
    val ok = rows.values.count { it.st == com.redteam.snitunnel.net.ToolBox.St.OK }
    val bad = rows.values.count { it.st == com.redteam.snitunnel.net.ToolBox.St.FAIL }
    val miss = rows.values.count { it.st == com.redteam.snitunnel.net.ToolBox.St.MISSING }
    Text("الأدوات: ✓ $ok · ✗ $bad · — $miss  ${if (open) "▲" else "▼"}", fontSize = 13.sp, color = SigMuted,
        modifier = Modifier.clickable { open = !open })
    if (open) com.redteam.snitunnel.net.ToolBox.Log.lines().forEach { l ->
        Text(l, fontSize = 13.sp, maxLines = 2,
            color = when (l.firstOrNull()) { '✓' -> SigLime; '✗' -> com.redteam.snitunnel.ui.theme.BrandWarn; else -> SigMuted })
    }
}
