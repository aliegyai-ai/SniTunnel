package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.ServerCapture
import com.redteam.snitunnel.net.ServerShell
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class CapState { CHECKING, MISSING, INSTALLING, IDLE, STARTING, RUNNING, READY, ANALYZING }

/** التقاط الحركة على السيرفر (tcpdump): يبدأ في الخلفية، تجرّب من الموبايل، وترجع تشوف مين وصل ومين اتقفل */
@Composable
internal fun CaptureCard(sh: ServerShell) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var state by com.redteam.snitunnel.ui.components.rememberKept("Capture.state") { CapState.CHECKING }
    var seconds by com.redteam.snitunnel.ui.components.rememberKept("Capture.seconds") { 60 }
    var startedAt by com.redteam.snitunnel.ui.components.rememberKept("Capture.startedAt") { 0L }
    var size by com.redteam.snitunnel.ui.components.rememberKept("Capture.size") { 0L }
    var summary by com.redteam.snitunnel.ui.components.rememberKept<ServerCapture.Summary?>("Capture.summary") { null }
    var error by com.redteam.snitunnel.ui.components.rememberKept<String?>("Capture.error") { null }
    var confirmInstall by com.redteam.snitunnel.ui.components.rememberKept("Capture.confirmInstall") { false }
    var tick by com.redteam.snitunnel.ui.components.rememberKept("Capture.tick") { System.currentTimeMillis() }

    suspend fun run(cmd: String, t: Long = 25) = withContext(Dispatchers.IO) { runCatching { sh.execRoot(cmd, t) } }
    /** 2.72: سبب الفشل بالكلام + بيتسجّل في Logs والتقرير */
    fun why(step: String, r: Result<com.redteam.snitunnel.net.ServerShell.Exec>, t: Long = 25, fallback: String): String =
        com.redteam.snitunnel.net.ServerFail.record(ctx, "التقاط الحركة", step,
            com.redteam.snitunnel.net.ServerFail.exec(r.getOrNull(), r.exceptionOrNull(), t)
                ?: r.getOrNull()?.out?.let { com.redteam.snitunnel.net.ServerFail.hint(it) } ?: fallback).substringAfter(": ")

    /** حالة الالتقاط على السيرفر: RUNNING/DONE + حجم الملف */
    suspend fun poll(): Pair<Boolean, Long> {
        val out = run(ServerCapture.statusCmd()).getOrNull()?.out.orEmpty().lines()
        return (out.firstOrNull()?.trim() == "RUNNING") to (out.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L)
    }

    // أول ما الكارت يظهر: tcpdump موجود؟ وفيه التقاط شغّال أو محفوظ من قبل؟
    LaunchedEffect(sh) {
        val have = run(ServerCapture.checkCmd()).getOrNull()?.out?.contains("HAVE") == true
        if (!have) { state = CapState.MISSING; return@LaunchedEffect }
        val (running, sz) = poll(); size = sz
        state = when { running -> CapState.RUNNING; sz > 24 -> CapState.READY; else -> CapState.IDLE }
    }
    // متابعة الالتقاط الشغّال
    LaunchedEffect(state) {
        while (state == CapState.RUNNING && isActive) {
            delay(2000); tick = System.currentTimeMillis()
            val (running, sz) = poll(); size = sz
            if (!running) state = if (sz > 24) CapState.READY else CapState.IDLE
        }
    }

    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.tcpdump.pcap")) { uri ->
        if (uri != null) scope.launch {
            val r = run(ServerCapture.downloadCmd(), 90)
            val b64 = r.getOrNull()?.out.orEmpty()
            if (b64.isBlank()) { Toast.makeText(ctx, "تعذّر تنزيل الملف — " + why("تنزيل الملف", r, 90, "الملف فارغ أو محذوف"), Toast.LENGTH_LONG).show(); return@launch }
            val bytes = withContext(Dispatchers.Default) { ServerCapture.decodeBase64(b64) }
            runCatching { withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } } }
                .onSuccess { Toast.makeText(ctx, "حُفظ (${bytes.size / 1024}KB) — افتحه في Wireshark", Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(ctx, "تعذّر الحفظ: ${it.message}", Toast.LENGTH_SHORT).show() }
        }
    }

    SectionCard("التقاط الحركة", Icons.Outlined.NetworkCheck, subtitle = "مثل Wireshark — من وصل إلى الخادم ومن أُغلق", collapsible = true, initiallyExpanded = false) {
        Hint("يلتقط ترويسات حزم فتح الاتصال وإغلاقه وطلبات DNS فقط (بلا محتوى). شغّله ثم جرّب من الجوال " +
            "(اتصل أو شغّل الإعداد التلقائي)، ثم ارجع واعرض النتيجة. يمكنك إغلاق اللوحة، فالالتقاط يعمل على الخادم.")
        error?.let { Hint(it, error = true) }
        when (state) {
            CapState.CHECKING, CapState.STARTING, CapState.ANALYZING, CapState.INSTALLING -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(when (state) { CapState.INSTALLING -> "جارٍ تثبيت tcpdump…"; CapState.STARTING -> "جارٍ البدء…"; CapState.ANALYZING -> "جارٍ التحليل…"; else -> "جارٍ التأكد…" }, fontSize = 13.sp)
            }
            CapState.MISSING -> {
                Hint("tcpdump غير مثبّت على الخادم.", error = true)
                Button(onClick = { confirmInstall = true }) { Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(6.dp)); Text("تثبيت tcpdump") }
            }
            CapState.IDLE, CapState.READY -> {
                Text("المدة", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 120).forEach { s -> FilterChip(selected = seconds == s, onClick = { seconds = s }, label = { Text("${s}ث") }) }
                }
                Button(onClick = {
                    error = null; summary = null; state = CapState.STARTING
                    scope.launch {
                        val r = run(ServerCapture.startCmd(seconds)); val out = r.getOrNull()?.out.orEmpty()
                        if (out.contains("STARTED")) { startedAt = System.currentTimeMillis(); state = CapState.RUNNING }
                        else { error = "تعذّر البدء — " + why("بدء الالتقاط", r, fallback = out.take(200).ifBlank { "لا يوجد رد من الخادم" }); state = CapState.IDLE }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.FiberManualRecord, null); Spacer(Modifier.width(6.dp)); Text("ابدأ الالتقاط") }
                if (state == CapState.READY) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = {
                        state = CapState.ANALYZING
                        scope.launch {
                            val rr = run(ServerCapture.readCmd(), 45); val out = rr.getOrNull()?.out
                            if (out == null) { error = "تعذّرت قراءة الالتقاط — " + why("قراءة الالتقاط", rr, 45, "لا يوجد رد"); state = CapState.READY; return@launch }
                            summary = withContext(Dispatchers.Default) { ServerCapture.summarize(out.lines()) }
                            state = CapState.READY
                        }
                    }) { Icon(Icons.Outlined.Analytics, null); Spacer(Modifier.width(6.dp)); Text("اعرض النتيجة") }
                    OutlinedButton(onClick = { saveFile.launch("snitunnel-capture.pcap") }) {
                        Icon(Icons.Outlined.SaveAlt, null); Spacer(Modifier.width(6.dp)); Text("ملف pcap")
                    }
                }
                if (state == CapState.READY) Text("الالتقاط المحفوظ: ${size / 1024}KB", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            CapState.RUNNING -> {
                val elapsed = if (startedAt > 0) ((tick - startedAt) / 1000).toInt() else 0
                Text(if (startedAt > 0) "جارٍ الالتقاط… ${elapsed}ث من $seconds" else "فيه التقاط يعمل على الخادم", fontWeight = FontWeight.Medium, color = BrandWarn)
                if (startedAt > 0) LinearProgressIndicator(progress = { (elapsed.toFloat() / seconds).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("الحجم حتى الآن: ${size / 1024}KB", fontSize = 13.sp)
                Hint("الآن جرّب من الهاتف: اتصل بالخادم، أو شغّل الإعداد التلقائي أو طبيب الشبكة، ثم ارجع هنا.")
                OutlinedButton(onClick = { scope.launch { run(ServerCapture.stopCmd()); val (_, sz) = poll(); size = sz; state = if (sz > 24) CapState.READY else CapState.IDLE } }) {
                    Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("وقّف الآن")
                }
            }
        }
        summary?.let { SummaryView(it) }
    }

    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("تثبيت tcpdump على الخادم؟") },
        text = { Text("سيُنفَّذ على الخادم: apt-get install tcpdump (أداة التقاط مشهورة، حجمها صغير).") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; state = CapState.INSTALLING
            scope.launch {
                val r = run(ServerCapture.installCmd(), 180); val out = r.getOrNull()?.out.orEmpty()
                state = if (out.contains("OK")) CapState.IDLE else {
                    error = "تثبيت tcpdump فشل — " + why("تثبيت tcpdump", r, 180, com.redteam.snitunnel.net.ServerFail.tail(out).ifBlank { "لا يوجد رد من الخادم" }); CapState.MISSING }
            }
        }) { Text("ثبّت") } },
        dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("إلغاء") } }
    )
}

@Composable
private fun SummaryView(s: ServerCapture.Summary) {
    HorizontalDivider()
    Text("النتيجة: ${s.packets} حزمة في ${"%.0f".format(s.seconds)}ث", fontWeight = FontWeight.SemiBold)
    s.insights.forEach { t ->
        Row(verticalAlignment = Alignment.Top) {
            Icon(if (t.contains("✓")) Icons.Outlined.CheckCircle else Icons.Outlined.Info, null,
                tint = if (t.contains("✓")) BrandSuccess else BrandWarn, modifier = Modifier.size(16.dp).padding(top = 2.dp))
            Spacer(Modifier.width(6.dp)); Text(t, fontSize = 13.sp)
        }
    }
    Spacer(Modifier.height(4.dp))
    Stat2("اتصالات جديدة جت للخادم", "${s.synIn} (Cloudflare ${s.cfSyn} · مباشر ${s.otherSyn})")
    Stat2("الخادم قبل", "${s.synAckOut}")
    Stat2("قفل بـ RST", "من الخادم ${s.rstOut} · من الطرف الآخر ${s.rstIn}")
    Stat2("قفل عادي (FIN)", "من الخادم ${s.finOut} · من الطرف الآخر ${s.finIn}")
    Stat2("طلبات DNS (DNSTT)", "${s.dnsIn}")
    if (s.synByPort.isNotEmpty()) Stat2("حسب المنفذ", s.synByPort.joinToString(" · ") { "${it.first}: ${it.second}" })
    if (s.topSources.isNotEmpty()) {
        Text("أكثر العناوين اتصالاً", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        s.topSources.forEach { (ip, n, cf) ->
            Text("$ip · $n${if (cf) " · Cloudflare" else ""}", fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
    }
    if (s.topResolvers.isNotEmpty()) {
        Text("Resolvers التي أوصلت DNS", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        s.topResolvers.forEach { (ip, n) -> Text("$ip · $n", fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
    }
}

@Composable
private fun Stat2(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
