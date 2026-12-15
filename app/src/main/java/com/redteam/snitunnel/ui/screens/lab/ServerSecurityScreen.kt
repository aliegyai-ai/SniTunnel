package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.redteam.snitunnel.net.LynisAudit
import com.redteam.snitunnel.net.LynisAudit.Severity
import com.redteam.snitunnel.net.SecurityHistory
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

private fun sevColor(s: Severity): Color = when (s) { Severity.HIGH -> BrandError; Severity.MEDIUM -> BrandWarn; Severity.LOW -> Color(0xFF7FA7C9) }
private fun scoreColor(s: Int): Color = when { s >= 80 -> BrandSuccess; s >= 50 -> BrandWarn; else -> BrandError }

/** الكارت اللي في لوحة السيرفر: آخر درجة + زرار يفتح شاشة «أمان السيرفر» */
@Composable
internal fun ServerSecurityEntry(sh: ServerShell) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf(SecurityHistory.all(ctx).lastOrNull()) }
    SectionCard("أمان السيرفر", Icons.Filled.Security, subtitle = "فحص Lynis — درجة من 100 والمشاكل بالعربي") {
        last?.let { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                e.score?.let { Text("$it / 100", fontWeight = FontWeight.Bold, color = scoreColor(it)); Spacer(Modifier.width(10.dp)) }
                Text("آخر فحص ${e.date} · خطير ${e.high} · متوسط ${e.medium}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } ?: Hint("لسه مااتعملش فحص.")
        Button(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Security, null); Spacer(Modifier.width(6.dp)); Text("افتح أمان السيرفر")
        }
    }
    if (open) ServerSecurityDialog(sh) { open = false; last = SecurityHistory.all(ctx).lastOrNull() }
}

private enum class LyState { CHECKING, MISSING, INSTALLING, IDLE, STARTING, RUNNING, LOADING }

/** شاشة «أمان السيرفر»: الدرجة، والمشاكل بالألوان مع الشرح والحل، وزرار «صلّح» للحاجات الآمنة، وسجل الفحوصات */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerSecurityDialog(sh: ServerShell, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(LyState.CHECKING) }
    var report by remember { mutableStateOf<LynisAudit.Report?>(null) }
    var history by remember { mutableStateOf(SecurityHistory.all(ctx)) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmInstall by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var stage by remember { mutableStateOf("") }
    var showLow by remember { mutableStateOf(false) }
    var fixFor by remember { mutableStateOf<LynisAudit.Item?>(null) }
    var fixing by remember { mutableStateOf<String?>(null) }          // رقم الاختبار اللي بيتصلّح دلوقتي
    var fixResult by remember { mutableStateOf<Pair<String, String>?>(null) } // رقم الاختبار ← النتيجة

    suspend fun sx(cmd: String, t: Long = 25) = withContext(Dispatchers.IO) { runCatching { sh.execRoot(cmd, t) } }

    suspend fun load() {
        state = LyState.LOADING
        val out = sx(LynisAudit.readCmd(), 30).getOrNull()?.out.orEmpty()
        val r = withContext(Dispatchers.Default) { LynisAudit.parse(out) }
        if (r == null) error = "الفحص خلص من غير تقرير." + out.lines().drop(1).joinToString("\n").take(300).let { if (it.isBlank()) "" else "\n$it" }
        else { SecurityHistory.record(ctx, r); history = SecurityHistory.all(ctx) }
        report = r
        state = LyState.IDLE
    }

    suspend fun start() {
        error = null; fixResult = null; state = LyState.STARTING
        val out = sx(LynisAudit.startCmd(), 30).getOrNull()?.out.orEmpty()
        if (out.contains("STARTED") || out.contains("ALREADY")) { startedAt = System.currentTimeMillis(); stage = ""; state = LyState.RUNNING }
        else { error = "تعذّر بدء الفحص: ${out.take(300).ifBlank { "مفيش رد" }}"; state = LyState.IDLE }
    }

    // أول ما الشاشة تتفتح: Lynis موجود؟ فيه فحص شغّال أو تقرير محفوظ؟
    LaunchedEffect(Unit) {
        val out = sx(LynisAudit.checkCmd()).getOrNull()?.out.orEmpty()
        val st = sx(LynisAudit.statusCmd()).getOrNull()?.out.orEmpty()
        when {
            st.lineSequence().firstOrNull()?.trim() == "RUNNING" -> { startedAt = 0L; state = LyState.RUNNING }
            out.contains("REPORT") -> load()
            out.contains("HAVE") -> state = LyState.IDLE
            else -> state = LyState.MISSING
        }
    }
    // متابعة الفحص الشغّال (التحميل بيتعمل بره الحلقة عشان تغيير الحالة مايلغيهوش)
    LaunchedEffect(state) {
        while (state == LyState.RUNNING && isActive) {
            delay(3000); tick = System.currentTimeMillis()
            val l = sx(LynisAudit.statusCmd()).getOrNull()?.out?.lines() ?: continue
            l.getOrNull(1)?.removePrefix("[+]")?.trim()?.takeIf { it.isNotBlank() }?.let { stage = it }
            if (l.firstOrNull()?.trim() == "DONE") { scope.launch { load() }; break }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent), title = { Text("أمان السيرفر") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, null) } })
        }) { pad ->
            Column(
                Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // ── الدرجة والفحص ──
                SectionCard("الدرجة", Icons.Filled.Shield) {
                    val r = report
                    val score = r?.score
                    if (r != null && score != null) {
                        val c = scoreColor(score)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("$score", fontSize = 44.sp, fontWeight = FontWeight.Bold, color = c)
                            Text(" / 100", fontSize = 16.sp, modifier = Modifier.padding(bottom = 8.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(LynisAudit.scoreLabel(score), fontSize = 13.sp, color = c, modifier = Modifier.padding(bottom = 10.dp))
                        }
                        LinearProgressIndicator(progress = { score / 100f }, color = c, modifier = Modifier.fillMaxWidth())
                        Text(listOfNotNull("آخر فحص: ${r.date}", r.os.takeIf { it.isNotBlank() }, r.tests.takeIf { it > 0 }?.let { "$it اختبار" })
                            .joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Severity.values().sortedByDescending { it.rank }.forEach { s -> SevChip(s, r.count(s)) }
                        }
                    } else if (state != LyState.RUNNING) Hint("لسه مفيش تقرير. اضغط الزرار عشان تفحص.")
                    Hint("Lynis بيقرا إعدادات السيرفر بس ومابيغيّرش حاجة. بياخد من دقيقة لـ 3 دقايق، وينفع تقفل الشاشة وترجع.")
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
                        LyState.IDLE -> Button(onClick = { scope.launch { start() } }, enabled = fixing == null, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Security, null); Spacer(Modifier.width(6.dp)); Text(if (report == null) "افحص أمان السيرفر" else "افحص تاني")
                        }
                        LyState.RUNNING -> {
                            val elapsed = if (startedAt > 0) ((tick - startedAt) / 1000).toInt() else -1
                            Text(if (elapsed >= 0) "بيفحص… ${elapsed}ث" else "فيه فحص شغّال على السيرفر…", fontWeight = FontWeight.Medium, color = BrandWarn)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (stage.isNotBlank()) Text("دلوقتي: $stage", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                // ── المشاكل ──
                report?.let { r ->
                    val main = r.items.filter { it.severity != Severity.LOW }
                    val low = r.items.filter { it.severity == Severity.LOW }
                    SectionCard("المشاكل", Icons.Filled.ReportProblem, subtitle = "${r.items.size} — الأخطر الأول") {
                        if (r.items.isEmpty()) Text("مفيش مشاكل ✓", color = BrandSuccess)
                        main.forEach { FindingRow(it, fixing, fixResult) { fixFor = it } }
                        if (low.isNotEmpty()) {
                            TextButton(onClick = { showLow = !showLow }) { Text(if (showLow) "اخفي البسيطة" else "اعرض البسيطة (${low.size})") }
                            if (showLow) low.forEach { FindingRow(it, fixing, fixResult) { fixFor = it } }
                        }
                        Hint("الدرجة مش امتحان: أغلب السيرفرات الجديدة بتجيب 55–65. زرار «صلّح» بيظهر للحاجات الآمنة بس، وبيسألك قبل ما ينفّذ. وأي حاجة بتلمس SSH أو forwarding مالهاش زرار لأن النفق محتاجها.")
                    }
                }

                // ── السجل ──
                if (history.isNotEmpty()) SectionCard("سجل الفحوصات", Icons.Filled.History, subtitle = "${history.size} فحص") {
                    val rev = history.asReversed()
                    rev.forEachIndexed { i, e ->
                        val prev = rev.getOrNull(i + 1)?.score
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(e.date, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text("خطير ${e.high} · متوسط ${e.medium}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            e.score?.let { s ->
                                Text("$s", fontWeight = FontWeight.Bold, color = scoreColor(s))
                                if (prev != null && prev != s) Text(if (s > prev) " ▲${s - prev}" else " ▼${prev - s}", fontSize = 11.sp,
                                    color = if (s > prev) BrandSuccess else BrandError)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("تثبيت Lynis على السيرفر؟") },
        text = { Text("هيتنفّذ على السيرفر: apt-get install lynis (أداة فحص أمان مشهورة ومجانية، بتقرا بس ومابتغيّرش حاجة)، وبعدها الفحص يبدأ على طول.") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; state = LyState.INSTALLING; error = null
            scope.launch {
                val out = sx(LynisAudit.installCmd(), 300).getOrNull()?.out.orEmpty()
                when {
                    out.contains("OK") -> start()
                    out.contains("NOAPT") -> { error = "السيرفر مش Debian/Ubuntu (مفيش apt-get) — ثبّت Lynis يدوي."; state = LyState.MISSING }
                    else -> { error = "التثبيت فشل — جرّب على السيرفر: apt-get update && apt-get install -y lynis"; state = LyState.MISSING }
                }
            }
        }) { Text("ثبّت وافحص") } },
        dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("إلغاء") } }
    )

    fixFor?.let { item ->
        val cmd = item.safeFixCmd
        if (cmd != null) AlertDialog(
            onDismissRequest = { fixFor = null },
            title = { Text("صلّح: ${item.arabic ?: item.id}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item.fix?.let { Text(it, fontSize = 13.sp) }
                    Text("هيتنفّذ على السيرفر:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            },
            confirmButton = { TextButton(onClick = {
                fixFor = null; fixing = item.id; fixResult = null
                scope.launch {
                    // التصليح بيشتغل في الخلفية على السيرفر، واحنا بنتابعه كل 3 ثواني (لحد 15 دقيقة)
                    val started = sx(LynisAudit.fixStartCmd(cmd), 30).getOrNull()?.out.orEmpty().contains("STARTED")
                    var result: String? = if (started) null else "✗ ماقدرناش نبدأ التصليح على السيرفر."
                    val until = System.currentTimeMillis() + 15 * 60_000
                    while (result == null && System.currentTimeMillis() < until) {
                        delay(3000)
                        if (!sh.connected) { result = "✗ الاتصال باللوحة وقع، بس التصليح لسه شغّال على السيرفر. ادخل تاني واعمل «افحص تاني»."; break }
                        val out = sx(LynisAudit.fixStatusCmd()).getOrNull()?.out ?: continue
                        val first = out.lineSequence().firstOrNull()?.trim().orEmpty()
                        if (first.startsWith("RC ")) result =
                            if (first == "RC 0") "✓ اتصلّح. اعمل «افحص تاني» عشان الدرجة تتحدث."
                            else "✗ ماتصلّحش (${first.removePrefix("RC ")}):\n" + out.lines().drop(1).joinToString("\n").trim().takeLast(400)
                    }
                    fixResult = item.id to (result ?: "⚠️ التصليح لسه شغّال على السيرفر — ارجع بعدين واعمل «افحص تاني».")
                    fixing = null
                }
            }) { Text("نفّذ") } },
            dismissButton = { TextButton(onClick = { fixFor = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun SevChip(s: Severity, n: Int) {
    Box(Modifier.background(sevColor(s).copy(alpha = 0.18f), RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
        Text("${s.label} $n", fontSize = 12.sp, color = sevColor(s), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun FindingRow(item: LynisAudit.Item, fixing: String?, fixResult: Pair<String, String>?, onFix: () -> Unit) {
    val c = sevColor(item.severity)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 4.dp).size(width = 4.dp, height = 36.dp).background(c, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.severity.label, fontSize = 11.sp, color = c, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                Text(item.arabic ?: item.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            val extra = listOfNotNull(item.id.takeIf { it.isNotBlank() }, item.details.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (extra.isNotBlank()) Text(extra, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            item.fix?.let { Text("الحل: $it", fontSize = 12.sp) }
            if (item.tunnelRisk) Text("⚠️ ماتغيّرش الإعداد ده — النفق بيستخدمه", fontSize = 11.sp, color = BrandError)
            if (fixResult != null && fixResult.first == item.id) Text(fixResult.second, fontSize = 12.sp,
                color = if (fixResult.second.startsWith("✓")) BrandSuccess else BrandError)
            if (item.safeFixCmd != null) {
                if (fixing == item.id) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)); Text("بيصلّح…", fontSize = 12.sp)
                } else OutlinedButton(onClick = onFix, enabled = fixing == null, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                    Icon(Icons.Filled.Build, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("صلّح", fontSize = 13.sp)
                }
            }
        }
    }
    HorizontalDivider()
}
