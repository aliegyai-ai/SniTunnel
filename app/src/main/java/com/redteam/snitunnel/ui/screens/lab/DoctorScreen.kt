package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.ui.draw.clip
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.NetworkDoctor
import com.redteam.snitunnel.net.NetworkDoctor.State
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.launch

@Composable
fun DoctorScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var checks by com.redteam.snitunnel.ui.components.rememberKept("Doctor.checks") { listOf<NetworkDoctor.Check>() }
    var report by com.redteam.snitunnel.ui.components.rememberKept<NetworkDoctor.Report?>("Doctor.report") { null }
    var running by com.redteam.snitunnel.ui.components.rememberKept("Doctor.running") { false }
    val netLabel = remember(running) { NetworkMemory.current(ctx).second }

    // 2.99.73 (#143): الصفحة بتفتح على آخر نتيجة لنفس الشبكة، بوقتها
    var lastAt by com.redteam.snitunnel.ui.components.rememberKept("Doctor.lastAt") { 0L }
    LaunchedEffect(netLabel) { if (!running && report == null) ToolPulse.lastDoctor(ctx, NetworkMemory.current(ctx).first)?.let { (r, at) -> report = r; checks = r.checks; lastAt = at } }

    fun start() {
        lastAt = 0L; running = true; report = null; checks = emptyList()
        scope.launch {
            val r = NetworkDoctor.run(ctx) { c ->
                main.post { checks = (checks.filter { it.id != c.id } + c) }
            }
            report = r; checks = r.checks; running = false
            com.redteam.snitunnel.FullReport.saveDoctor(ctx, NetworkDoctor.reportText(r, netLabel))
            lastAt = System.currentTimeMillis(); ToolPulse.saveDoctor(ctx, NetworkMemory.current(ctx).first, r)   // 2.99.33: رقم الطبيب في صفحة الأدوات
        }
    }

    LabScaffold("طبيب الشبكة", onBack, info = "فحص الشبكة: يفحص DNS، والوصول إلى Cloudflare على 443 و80، والحجب بالاسم (SNI)، والوصول المباشر إلى عنوان الخادم، وUDP، وQUIC، وIPv6، وأنسب MTU.\n\nالفحص يتم على الشبكة الحقيقية حتى لو كان الـ VPN متصلاً.\n\n• استخدمه حين لا تعمل أي طريقة ولا تعرف السبب، أو على شبكة جديدة.", actions = {
        report?.let { r ->
            IconButton(onClick = {
                val text = NetworkDoctor.reportText(r, netLabel)
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("الطبيب", text))
                Toast.makeText(ctx, "تم النسخ", Toast.LENGTH_SHORT).show()
            }) { Icon(Icons.Outlined.ContentCopy, "نسخ التقرير") }
        }
    }) {
        Button(onClick = { start() }, enabled = !running, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            if (running) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("جارٍ الفحص…") }
            else { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (report == null) "تشغيل الفحوص" else "تشغيل مجدداً") }
        }
        // 2.99.30 (التمويه): وهو بيفحص، الحرباية بتجرّب ألوان
        androidx.compose.animation.AnimatedVisibility(running) {
            com.redteam.snitunnel.ui.components.ChameleonScene(com.redteam.snitunnel.ui.components.ChameleonMood.TRYING,
                androidx.compose.ui.Modifier.fillMaxWidth().height(170.dp)
                    .clip(RoundedCornerShape(20.dp)), description = "الحرباية تجرّب ألواناً — جارٍ الفحص", focus = 0.5f)
        }
        if (!running) Text(if (checks.isEmpty()) "الشبكة الحالية: $netLabel" else "آخر فحص على هذه الشبكة: ${ToolPulse.ago(lastAt)}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (checks.isEmpty() && !running) com.redteam.snitunnel.ui.components.IdleNote("لم تُفحص هذه الشبكة بعد", "يفحص الوصول إلى Cloudflare والخادم، والحجب بالاسم، وUDP وQUIC، ثم يقول السبب والحل.")

        report?.let { r ->
            if (r.verdicts.isNotEmpty()) Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Lightbulb, null, tint = BrandWarn); Spacer(Modifier.width(8.dp))
                        Text("الملخص", fontWeight = FontWeight.SemiBold)
                    }
                    r.verdicts.forEach { Text("• $it", fontSize = 13.sp) }
                    r.mtu?.let { m ->
                        val rec = ((m - 100) / 10 * 10).coerceIn(1280, 1400)
                        val st = remember { AppSettings(ctx) }
                        if (st.mtu != rec) OutlinedButton(onClick = { st.mtu = rec; Toast.makeText(ctx, "MTU = $rec", Toast.LENGTH_SHORT).show() }) {
                            Text("اضبط MTU على $rec")
                        }
                    }
                }
            }
        }

        val order = listOf("dns", "cf443", "cf80", "sni", "direct", "udp", "quic", "ipv6", "mtu")
        checks.sortedBy { order.indexOf(it.id) }.forEach { c ->
            Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    when (c.state) {
                        State.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        State.OK -> Icon(Icons.Outlined.CheckCircle, null, tint = BrandSuccess)
                        State.WARN -> Icon(Icons.Outlined.Warning, null, tint = BrandWarn)
                        State.FAIL -> Icon(Icons.Outlined.Cancel, null, tint = BrandError)
                        State.SKIP -> Icon(Icons.Outlined.RemoveCircleOutline, null, tint = MaterialTheme.colorScheme.outline)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row {
                            Text(c.title, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            if (c.state != State.RUNNING && c.ms > 0) Text("\u2066${c.ms} ms\u2069", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(c.detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
