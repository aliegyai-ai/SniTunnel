package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.LynisAudit
import com.redteam.snitunnel.net.ServerShell
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LyState { CHECKING, MISSING, INSTALLING, IDLE, STARTING, RUNNING, LOADING }

/** فحص أمان السيرفر بـ Lynis: زرار واحد يثبّت ويشغّل ويعرض الدرجة من 100 وأهم التحذيرات بالعربي */
@Composable
internal fun LynisCard(sh: ServerShell) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(LyState.CHECKING) }
    var report by remember { mutableStateOf<LynisAudit.Report?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmInstall by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var stage by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }

    suspend fun run(cmd: String, t: Long = 25) = withContext(Dispatchers.IO) { runCatching { sh.execRoot(cmd, t) } }

    suspend fun load() {
        state = LyState.LOADING
        val out = run(LynisAudit.readCmd(), 30).getOrNull()?.out.orEmpty()
        val r = withContext(Dispatchers.Default) { LynisAudit.parse(out) }
        if (r == null) error = "الفحص خلص من غير تقرير." + out.lines().drop(1).joinToString("\n").take(300).let { if (it.isBlank()) "" else "\n$it" }
        report = r
        state = LyState.IDLE
    }

    suspend fun start() {
        error = null; state = LyState.STARTING
        val out = run(LynisAudit.startCmd(), 30).getOrNull()?.out.orEmpty()
        when {
            out.contains("STARTED") || out.contains("ALREADY") -> { startedAt = System.currentTimeMillis(); stage = ""; state = LyState.RUNNING }
            else -> { error = "تعذّر بدء الفحص: ${out.take(300).ifBlank { "مفيش رد" }}"; state = LyState.IDLE }
        }
    }

    // أول ما الكارت يظهر: Lynis موجود؟ فيه فحص شغّال أو تقرير محفوظ؟
    LaunchedEffect(sh) {
        val out = run(LynisAudit.checkCmd()).getOrNull()?.out.orEmpty()
        val st = run(LynisAudit.statusCmd()).getOrNull()?.out.orEmpty()
        when {
            st.lineSequence().firstOrNull()?.trim() == "RUNNING" -> { startedAt = 0L; state = LyState.RUNNING }
            out.contains("REPORT") -> load()
            out.contains("HAVE") -> state = LyState.IDLE
            else -> state = LyState.MISSING
        }
    }
    // متابعة الفحص الشغّال
    LaunchedEffect(state) {
        while (state == LyState.RUNNING && isActive) {
            delay(3000); tick = System.currentTimeMillis()
            val out = run(LynisAudit.statusCmd()).getOrNull()?.out ?: continue
            val l = out.lines()
            l.getOrNull(1)?.removePrefix("[+]")?.trim()?.takeIf { it.isNotBlank() }?.let { stage = it }
            if (l.firstOrNull()?.trim() == "DONE") { scope.launch { load() }; break }
        }
    }

    SectionCard("فحص أمان السيرفر", Icons.Filled.Security, subtitle = "Lynis — درجة من 100 وأهم التحذيرات",
        collapsible = true, initiallyExpanded = false) {
        Hint("Lynis بيقرا إعدادات السيرفر بس ومابيغيّرش أي حاجة. الفحص بياخد من دقيقة لـ 3 دقايق، وينفع تقفل اللوحة وترجع.")
        error?.let { Hint(it, error = true) }
        when (state) {
            LyState.CHECKING, LyState.STARTING, LyState.INSTALLING, LyState.LOADING -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(when (state) {
                    LyState.INSTALLING -> "بيثبّت Lynis… (ممكن ياخد دقيقة)"
                    LyState.STARTING -> "بيبدأ الفحص…"
                    LyState.LOADING -> "بيقرا التقرير…"
                    else -> "بيتأكد…"
                }, fontSize = 13.sp)
            }
            LyState.MISSING -> {
                Hint("Lynis مش متثبّت على السيرفر.", error = true)
                Button(onClick = { confirmInstall = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp)); Text("ثبّت Lynis وافحص")
                }
            }
            LyState.IDLE -> Button(onClick = { scope.launch { start() } }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Security, null); Spacer(Modifier.width(6.dp)); Text(if (report == null) "افحص أمان السيرفر" else "افحص تاني")
            }
            LyState.RUNNING -> {
                val elapsed = if (startedAt > 0) ((tick - startedAt) / 1000).toInt() else -1
                Text(if (elapsed >= 0) "بيفحص… ${elapsed}ث" else "فيه فحص شغّال على السيرفر…", fontWeight = FontWeight.Medium, color = BrandWarn)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stage.isNotBlank()) Text("دلوقتي: $stage", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        report?.let { ReportView(it, showAll) { showAll = !showAll } }
    }

    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("تثبيت Lynis على السيرفر؟") },
        text = { Text("هيتنفّذ على السيرفر: apt-get install lynis (أداة فحص أمان مشهورة ومجانية، بتقرا بس ومابتغيّرش حاجة)، وبعدها الفحص يبدأ على طول.") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; state = LyState.INSTALLING; error = null
            scope.launch {
                val out = run(LynisAudit.installCmd(), 300).getOrNull()?.out.orEmpty()
                when {
                    out.contains("OK") -> start()
                    out.contains("NOAPT") -> { error = "السيرفر مش Debian/Ubuntu (مفيش apt-get) — ثبّت Lynis يدوي."; state = LyState.MISSING }
                    else -> { error = "التثبيت فشل — جرّب على السيرفر: apt-get update && apt-get install -y lynis"; state = LyState.MISSING }
                }
            }
        }) { Text("ثبّت وافحص") } },
        dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("إلغاء") } }
    )
}

@Composable
private fun ReportView(r: LynisAudit.Report, showAll: Boolean, toggle: () -> Unit) {
    HorizontalDivider()
    r.score?.let { s ->
        val c = when { s >= 80 -> BrandSuccess; s >= 50 -> BrandWarn; else -> BrandError }
        Row(verticalAlignment = Alignment.Bottom) {
            Text("$s", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = c)
            Text(" / 100", fontSize = 16.sp, modifier = Modifier.padding(bottom = 6.dp))
            Spacer(Modifier.width(12.dp))
            Text(LynisAudit.scoreLabel(s), fontSize = 13.sp, color = c, modifier = Modifier.padding(bottom = 8.dp))
        }
        LinearProgressIndicator(progress = { s / 100f }, color = c, modifier = Modifier.fillMaxWidth())
    }
    Text(listOfNotNull(
        r.date.takeIf { it.isNotBlank() }?.let { "آخر فحص: $it" },
        r.os.takeIf { it.isNotBlank() },
        r.tests.takeIf { it > 0 }?.let { "$it اختبار" },
        r.version.takeIf { it.isNotBlank() }?.let { "Lynis $it" }
    ).joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

    Text("تحذيرات (${r.warnings.size})", fontWeight = FontWeight.SemiBold)
    if (r.warnings.isEmpty()) Text("مفيش تحذيرات ✓", fontSize = 13.sp, color = BrandSuccess)
    r.warnings.forEach { ItemRow(it, warning = true) }

    if (r.suggestions.isNotEmpty()) {
        Text("اقتراحات (${r.suggestions.size})", fontWeight = FontWeight.SemiBold)
        val shown = if (showAll) r.suggestions else r.suggestions.take(8)
        shown.forEach { ItemRow(it, warning = false) }
        if (r.suggestions.size > 8) TextButton(onClick = toggle) { Text(if (showAll) "اعرض أقل" else "اعرض الكل (${r.suggestions.size})") }
    }
    Hint("الدرجة مش امتحان نجاح وسقوط: أغلب السيرفرات الجديدة بتجيب 55–65. وأي اقتراح بيلمس SSH (زي AllowTcpForwarding) ماتنفّذوش قبل ما تسأل، لأن النفق محتاجه.")
}

@Composable
private fun ItemRow(item: LynisAudit.Item, warning: Boolean) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(if (warning) Icons.Filled.Warning else Icons.Filled.Lightbulb, null,
            tint = if (warning) BrandError else BrandWarn, modifier = Modifier.size(16.dp).padding(top = 2.dp))
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(item.arabic ?: item.text, fontSize = 13.sp)
            val extra = listOfNotNull(item.id.takeIf { s -> s.isNotBlank() }, item.details.takeIf { d -> d.isNotBlank() }).joinToString(" · ")
            if (extra.isNotBlank()) Text(extra, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (item.tunnelRisk) Text("⚠️ ماتغيّرش الإعداد ده — النفق بيستخدمه", fontSize = 11.sp, color = BrandError)
        }
    }
}
