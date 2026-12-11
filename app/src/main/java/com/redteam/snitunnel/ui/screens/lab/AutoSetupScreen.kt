package com.redteam.snitunnel.ui.screens.lab

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.AutoSetup
import com.redteam.snitunnel.net.AutoSetup.Stage
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.launch
import java.util.Locale

private val STAGES = listOf(
    Stage.DOCTOR to "Network check",
    Stage.HUNT to "Cloudflare addresses",
    Stage.PORTS to "Ports",
    Stage.TEST to "Protocols",
    Stage.SPEED to "Speed",
    Stage.SAVE to "Save best 3"
)

@Composable
fun AutoSetupScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var progress by remember { mutableStateOf<AutoSetup.Progress?>(null) }
    var outcome by remember { mutableStateOf<AutoSetup.Outcome?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val running = progress != null && progress?.stage != Stage.DONE && outcome == null && error == null
    val netLabel = remember(running) { NetworkMemory.current(ctx).second }

    LabScaffold("Auto Setup", onBack) {
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("الشبكة الحالية: $netLabel", fontWeight = FontWeight.SemiBold)
                Text("يفحص الشبكة، ويبحث عن أسرع عناوين Cloudflare، ويجرّب المنافذ وكل أنواع سيرفراتك المحفوظة، " +
                    "ثم يحفظ أفضل 3 إعدادات كسيرفرات جاهزة لهذه الشبكة ويجعل الأول نشطاً. يستغرق 3–5 دقائق.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("شغّله مرة على بيانات الموبايل ومرة على الواي فاي.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(enabled = !running, modifier = Modifier.fillMaxWidth().height(54.dp), onClick = {
            outcome = null; error = null
            progress = AutoSetup.Progress(Stage.DOCTOR, "Starting…", 0f)
            scope.launch {
                try {
                    outcome = AutoSetup.run(ctx) { pr -> main.post { progress = pr } }
                } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            }
        }) {
            if (running) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Working…") }
            else { Icon(Icons.Filled.AutoFixHigh, null); Spacer(Modifier.width(6.dp)); Text(if (outcome == null) "Start Auto Setup" else "Run again") }
        }

        progress?.let { pr ->
            if (outcome == null) {
                LinearProgressIndicator(progress = { pr.fraction }, Modifier.fillMaxWidth())
                Text(pr.text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            SectionCard("Steps", Icons.Filled.Checklist) {
                val cur = STAGES.indexOfFirst { it.first == pr.stage }.let { if (pr.stage == Stage.DONE) STAGES.size else it }
                STAGES.forEachIndexed { i, (_, name) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                        when {
                            i < cur -> Icon(Icons.Filled.CheckCircle, null, tint = BrandSuccess, modifier = Modifier.size(18.dp))
                            i == cur && running -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            else -> Icon(Icons.Filled.RadioButtonUnchecked, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(10.dp)); Text(name, fontSize = 13.sp)
                    }
                }
            }
        }
        error?.let { Hint("تعذّر إكمال الإعداد: $it", error = true) }

        outcome?.let { o ->
            if (o.verdicts.isNotEmpty()) SectionCard("Network", Icons.Filled.MedicalServices) {
                o.verdicts.forEach { Text("• $it", fontSize = 12.sp) }
            }
            if (o.saved.isEmpty()) {
                Hint("لم ينجح أي إعداد على هذه الشبكة. افتح Network Doctor لمعرفة السبب، أو جرّب لاحقاً.", error = true)
            } else {
                SectionCard("Saved for this network", Icons.Filled.EmojiEvents,
                    subtitle = "أُضيفت إلى السيرفرات، والأول أصبح نشطاً") {
                    o.saved.forEachIndexed { i, p ->
                        val c = o.ranked.firstOrNull { it.desc == AutoSetup.describe(p) }
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("#${i + 1}", fontWeight = FontWeight.Bold, color = if (i == 0) BrandWarn else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(34.dp))
                            Column(Modifier.weight(1f)) {
                                Text(AutoSetup.describe(p), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                c?.result?.let { r ->
                                    Text((r.mbps?.let { String.format(Locale.US, "%.1f Mbps · ", it) } ?: "") + "${r.latencyMs} ms",
                                        fontSize = 11.sp, color = BrandSuccess)
                                }
                            }
                            TextButton(onClick = { store.setActive(p.id); Toast.makeText(ctx, "Active: ${p.name}", Toast.LENGTH_SHORT).show() }) {
                                Text("Use")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
            val failed = o.ranked.filter { it.result?.ok != true }
            if (failed.isNotEmpty()) SectionCard("Didn't work here", Icons.Filled.Block, collapsible = true, initiallyExpanded = false) {
                failed.forEach { c ->
                    Text(c.desc, fontSize = 12.sp)
                    Text(c.result?.steps?.lastOrNull { !it.ok }?.text ?: "Failed", fontSize = 11.sp, color = BrandError, maxLines = 2)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
