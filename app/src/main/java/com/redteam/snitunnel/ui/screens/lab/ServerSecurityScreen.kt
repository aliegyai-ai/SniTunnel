package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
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
import com.redteam.snitunnel.net.PortAudit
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

private fun sevColor(s: Severity): Color = when (s) { Severity.HIGH -> BrandError; Severity.MEDIUM -> BrandWarn; Severity.LOW -> com.redteam.snitunnel.ui.theme.Tone.Sky }
private fun scoreColor(s: Int): Color = when { s >= 80 -> BrandSuccess; s >= 50 -> BrandWarn; else -> BrandError }

/** الكارت اللي في لوحة السيرفر: آخر درجة + زرار يفتح شاشة «أمان السيرفر» */
@Composable
internal fun ServerSecurityEntry(sh: ServerShell) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf(SecurityHistory.lastLynis(ctx)) }
    var lastPorts by remember { mutableStateOf(SecurityHistory.lastPorts(ctx)) }
    SectionCard("أمان الخادم", Icons.Filled.Security, subtitle = "Lynis والمنافذ — درجة من 100 والمشاكل بالعربي") {
        last?.let { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                e.score?.let { Text("$it / 100", fontWeight = FontWeight.Bold, color = scoreColor(it)); Spacer(Modifier.width(10.dp)) }
                Text("آخر فحص ${e.date} · خطير ${e.high} · متوسط ${e.medium}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } ?: Hint("لم يُجرَ فحص بعد.")
        lastPorts?.let { r ->
            Text("المنافذ (${r.date}): خطير ${r.count(Severity.HIGH)} · متوسط ${r.count(Severity.MEDIUM)}", fontSize = 13.sp,
                color = if (r.count(Severity.HIGH) > 0) BrandError else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Security, null); Spacer(Modifier.width(6.dp)); Text("افتح أمان الخادم")
        }
    }
    if (open) ServerSecurityDialog(sh) { open = false; last = SecurityHistory.lastLynis(ctx); lastPorts = SecurityHistory.lastPorts(ctx) }
}

private enum class LyState { CHECKING, MISSING, INSTALLING, IDLE, STARTING, RUNNING, LOADING }

/** شاشة «أمان السيرفر»: الدرجة، والمشاكل بالألوان مع الشرح والحل، وزرار «صلّح» للحاجات الآمنة، وسجل الفحوصات */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerSecurityDialog(sh: ServerShell, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var state by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.state") { LyState.CHECKING }
    var report by com.redteam.snitunnel.ui.components.rememberKept<LynisAudit.Report?>("ServerSecurity.report") { null }
    var history by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.history") { SecurityHistory.all(ctx) }
    var error by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerSecurity.error") { null }
    var confirmInstall by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.confirmInstall") { false }
    var startedAt by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.startedAt") { 0L }
    var tick by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.tick") { System.currentTimeMillis() }
    var stage by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.stage") { "" }
    var showLow by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.showLow") { false }
    var fixFor by com.redteam.snitunnel.ui.components.rememberKept<LynisAudit.Item?>("ServerSecurity.fixFor") { null }
    var fixing by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerSecurity.fixing") { null }          // رقم الاختبار الذي بيتصلّح الآن
    var fixResult by com.redteam.snitunnel.ui.components.rememberKept<Pair<String, String>?>("ServerSecurity.fixResult") { null } // رقم الاختبار ← النتيجة
    // فحص المنافذ من الموبايل
    var ports by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.ports") { SecurityHistory.lastPorts(ctx) }
    var portsTotal by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.portsTotal") { 0 }
    var portsDone by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.portsDone") { 0 }
    var portsRunning by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.portsRunning") { false }
    var portsError by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerSecurity.portsError") { null }
    var showPortsLow by com.redteam.snitunnel.ui.components.rememberKept("ServerSecurity.showPortsLow") { false }

    suspend fun sx(cmd: String, t: Long = 25) = withContext(Dispatchers.IO) { runCatching { sh.execRoot(cmd, t) } }
    /** 2.72: سبب الفشل بالكلام + بيتسجّل في Logs والتقرير */
    fun why(step: String, r: Result<com.redteam.snitunnel.net.ServerShell.Exec>?, t: Long = 25, fallback: String): String =
        com.redteam.snitunnel.net.ServerFail.record(ctx, "أمان الخادم", step,
            r?.let { com.redteam.snitunnel.net.ServerFail.exec(it.getOrNull(), it.exceptionOrNull(), t) ?: it.getOrNull()?.out?.let { o -> com.redteam.snitunnel.net.ServerFail.hint(o) } } ?: fallback)
            .substringAfter(": ")

    /** الفحص بيتحسب على الواي فاي بس: داتا الموبايل ساعات بتقفل منافذ فالنتيجة تطلع غلط */
    fun onWifi() = com.redteam.snitunnel.NetworkMemory.current(ctx).first.let { it.startsWith("wifi") || it == "eth" }

    suspend fun scanPorts() {
        portsError = null; portsRunning = true; portsDone = 0; portsTotal = 0
        try {
            // من السيرفر (قراءة بس): عنوانه العام + المنافذ اللي بيسمع عليها وأسماء البرامج
            val lr = sx(PortAudit.listenCmd(), 30)
            val out = lr.getOrNull()?.out
            val server = out?.let { withContext(Dispatchers.Default) { PortAudit.parseServer(it) } }
            val ip = server?.ip
            if (ip == null) { portsError = why("فحص المنافذ", lr.takeIf { it.isFailure }, 30, "تعذّر معرفة عنوان الخادم العام منه (ip route)."); return }
            val v = com.redteam.snitunnel.net.AddressPool.v4(ip)!!
            val isPrivate = (v shr 24) == 10L || (v shr 20) == 0xAC1L || (v shr 16) == 0xC0A8L || (v shr 24) == 127L
            if (isPrivate) { portsError = why("فحص المنافذ", null, fallback = "الخادم خلف NAT (عنوانه الداخلي خاص) — الفحص من الخارج يحتاج العنوان العام."); return }
            val list = PortAudit.portsToScan(server)
            portsTotal = list.size
            val open = PortAudit.scan(ip, list) { portsDone = it }
            val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())
            val r = withContext(Dispatchers.Default) { PortAudit.analyze(date, list, open, server) }
            if (open.isEmpty()) portsError = why("فحص المنافذ", null, fallback = "لم يردّ أي منفذ — غالباً هذه الشبكة تغلق الاتصال بالخادم. لم تُسجَّل النتيجة.")
            else { SecurityHistory.recordPorts(ctx, r); ports = r; history = SecurityHistory.all(ctx) }
        } finally { portsRunning = false }
    }

    suspend fun load() {
        state = LyState.LOADING
        val rr = sx(LynisAudit.readCmd(), 30)
        val out = rr.getOrNull()?.out.orEmpty()
        val r = withContext(Dispatchers.Default) { LynisAudit.parse(out) }
        if (r == null) error = "الفحص خلص من غير تقرير — " + why("قراءة تقرير Lynis", rr, 30,
            out.lines().drop(1).joinToString(" ").take(200).ifBlank { "الملف فارغ (غالباً انقطع الفحص)" })
        else { SecurityHistory.record(ctx, r); history = SecurityHistory.all(ctx) }
        report = r
        state = LyState.IDLE
    }

    suspend fun start() {
        error = null; fixResult = null; state = LyState.STARTING
        val sr = sx(LynisAudit.startCmd(), 30)
        val out = sr.getOrNull()?.out.orEmpty()
        if (out.contains("STARTED") || out.contains("ALREADY")) { startedAt = System.currentTimeMillis(); stage = ""; state = LyState.RUNNING }
        else { error = "تعذّر بدء الفحص — " + why("بدء Lynis", sr, 30, out.take(200).ifBlank { "لا يوجد رد من الخادم" }); state = LyState.IDLE }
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
            TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent), title = { Text("أمان الخادم") },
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
                            .joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Severity.values().sortedByDescending { it.rank }.forEach { s -> SevChip(s, r.count(s)) }
                        }
                    } else if (state != LyState.RUNNING) Hint("لا يوجد تقرير بعد. اضغط الزر لتبدأ الفحص.")
                    Hint("يقرأ Lynis إعدادات الخادم فقط ولا يغيّر شيئاً. يستغرق من دقيقة إلى 3 دقائق، ويمكنك إغلاق الشاشة والعودة.")
                    error?.let { Hint(it, error = true) }
                    when (state) {
                        LyState.CHECKING, LyState.STARTING, LyState.INSTALLING, LyState.LOADING -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                            Text(when (state) {
                                LyState.INSTALLING -> "جارٍ تثبيت Lynis… (قد يستغرق دقيقة)"
                                LyState.STARTING -> "جارٍ بدء الفحص…"
                                LyState.LOADING -> "جارٍ قراءة التقرير…"
                                else -> "جارٍ التأكد…"
                            }, fontSize = 13.sp)
                        }
                        LyState.MISSING -> {
                            Hint("Lynis غير مثبّت على الخادم.", error = true)
                            Button(onClick = { confirmInstall = true }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp)); Text("ثبّت Lynis وافحص")
                            }
                        }
                        LyState.IDLE -> Button(onClick = { scope.launch { start() } }, enabled = fixing == null, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Security, null); Spacer(Modifier.width(6.dp)); Text(if (report == null) "افحص أمان الخادم" else "أعد الفحص")
                        }
                        LyState.RUNNING -> {
                            val elapsed = if (startedAt > 0) ((tick - startedAt) / 1000).toInt() else -1
                            Text(if (elapsed >= 0) "جارٍ الفحص… ${elapsed}ث" else "فيه فحص يعمل على الخادم…", fontWeight = FontWeight.Medium, color = BrandWarn)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (stage.isNotBlank()) Text("الآن: $stage", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                // ── المشاكل ──
                report?.let { r ->
                    val main = r.items.filter { it.severity != Severity.LOW }
                    val low = r.items.filter { it.severity == Severity.LOW }
                    SectionCard("المشاكل", Icons.Filled.ReportProblem, subtitle = "${r.items.size} — الأخطر الأول") {
                        if (r.items.isEmpty()) Text("لا يوجد مشاكل ✓", color = BrandSuccess)
                        main.forEach { FindingRow(it, fixing, fixResult) { fixFor = it } }
                        if (low.isNotEmpty()) {
                            TextButton(onClick = { showLow = !showLow }) { Text(if (showLow) "اخفي البسيطة" else "اعرض البسيطة (${low.size})") }
                            if (showLow) low.forEach { FindingRow(it, fixing, fixResult) { fixFor = it } }
                        }
                        Hint("الدرجة ليست امتحاناً: أغلب الخوادم الجديدة تحصل على 55–65. يظهر زر «إصلاح» للأمور الآمنة فقط، ويسألك قبل التنفيذ. وأي إعداد يمسّ SSH أو forwarding لا زر له لأن النفق يحتاجه.")
                    }
                }

                // ── المنافذ ──
                SectionCard("المنافذ", Icons.Filled.Router, subtitle = "فحص من الجوال — أي المنافذ مفتوحة على الخادم من الخارج") {
                    val r = ports
                    if (r != null) {
                        Text("آخر فحص: ${r.date} · ${r.scanned} منفذ", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("مفتوحة: ${r.open.joinToString(" · ").ifBlank { "-" }}", fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                        if (r.expectedClosed.isNotEmpty())
                            Text("تعمل على الخادم ولا تردّ من الخارج: ${r.expectedClosed.joinToString(" · ")}", fontSize = 13.sp, color = BrandWarn)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Severity.values().sortedByDescending { it.rank }.forEach { s -> SevChip(s, r.count(s)) }
                        }
                        if (r.findings.isEmpty()) Text("لا يوجد منافذ مفتوحة زيادة ✓", color = BrandSuccess)
                        r.findings.filter { it.sev != Severity.LOW }.forEach { PortFindingRow(it) }
                        val low = r.findings.filter { it.sev == Severity.LOW }
                        if (low.isNotEmpty()) {
                            TextButton(onClick = { showPortsLow = !showPortsLow }) { Text(if (showPortsLow) "اخفي البسيطة" else "اعرض البسيطة (${low.size})") }
                            if (showPortsLow) low.forEach { PortFindingRow(it) }
                        }
                    } else Hint("لم يُجرَ فحص المنافذ بعد.")
                    Hint("يفتح اتصالاً عادياً على كل منفذ (بدون Nmap) ويسأل الخادم بأمر قراءة فقط (ss) عن البرنامج الذي فتحه. " +
                        "لا يوجد زر «إصلاح» للمنافذ لأن إغلاق منفذ من الجدار قد يقطع النفق.")
                    val wifi = onWifi()
                    if (!wifi) Hint("أنت على بيانات الجوال — بدّل إلى الواي فاي. فقد تغلق بيانات الجوال بعض المنافذ فتخرج النتيجة خاطئة.", error = true)
                    portsError?.let { Hint(it, error = true) }
                    if (portsRunning) {
                        Text("جارٍ الفحص… $portsDone / $portsTotal", fontWeight = FontWeight.Medium, color = BrandWarn)
                        LinearProgressIndicator(progress = { if (portsTotal > 0) portsDone / portsTotal.toFloat() else 0f }, modifier = Modifier.fillMaxWidth())
                    } else Button(onClick = { scope.launch { scanPorts() } }, enabled = wifi, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Router, null); Spacer(Modifier.width(6.dp)); Text(if (ports == null) "افحص المنافذ" else "أعد فحص المنافذ")
                    }
                }

                // ── السجل ──
                if (history.isNotEmpty()) SectionCard("سجل الفحوصات", Icons.Filled.History, subtitle = "${history.size} فحص") {
                    val rev = history.asReversed()
                    rev.forEachIndexed { i, e ->
                        // الفرق في الدرجة بيتحسب من فحص Lynis اللي قبله (فحص المنافذ مالوش درجة)
                        val prev = rev.drop(i + 1).firstOrNull { it.kind == e.kind }?.score
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(e.date, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(if (e.kind == SecurityHistory.PORTS) "منافذ · " else "Lynis · ", fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("خطير ${e.high} · متوسط ${e.medium}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            e.score?.let { s ->
                                Text("$s", fontWeight = FontWeight.Bold, color = scoreColor(s))
                                if (prev != null && prev != s) Text(if (s > prev) " ▲${s - prev}" else " ▼${prev - s}", fontSize = 13.sp,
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
        title = { Text("تثبيت Lynis على الخادم؟") },
        text = { Text("سيُنفَّذ على الخادم: apt-get install lynis (أداة فحص أمان مشهورة ومجانية، تقرأ فقط ولا تغيّر شيئاً)، ثم يبدأ الفحص فوراً.") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; state = LyState.INSTALLING; error = null
            scope.launch {
                val ir = sx(LynisAudit.installCmd(), 300)
                val out = ir.getOrNull()?.out.orEmpty()
                when {
                    out.contains("OK") -> start()
                    out.contains("NOAPT") -> { error = why("تثبيت Lynis", null, fallback = "الخادم ليس Debian/Ubuntu (لا يوجد apt-get) — ثبّت Lynis يدوياً."); state = LyState.MISSING }
                    else -> { error = "تثبيت Lynis فشل — " + why("تثبيت Lynis", ir, 300,
                        com.redteam.snitunnel.net.ServerFail.tail(out).ifBlank { "لا يوجد رد من الخادم" }); state = LyState.MISSING }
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
                    Text("سيُنفَّذ على الخادم:", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                }
            },
            confirmButton = { TextButton(onClick = {
                fixFor = null; fixing = item.id; fixResult = null
                scope.launch {
                    // التصليح بيشتغل في الخلفية على السيرفر، واحنا بنتابعه كل 3 ثواني (لحد 15 دقيقة)
                    val fr = sx(LynisAudit.fixStartCmd(cmd), 30)
                    val started = fr.getOrNull()?.out.orEmpty().contains("STARTED")
                    var result: String? = if (started) null else "✗ تعذّر بدء الإصلاح على الخادم — " +
                        why("بدء التصليح", fr, 30, fr.getOrNull()?.out?.take(200)?.ifBlank { null } ?: "لا يوجد رد")
                    val until = System.currentTimeMillis() + 15 * 60_000
                    while (result == null && System.currentTimeMillis() < until) {
                        delay(3000)
                        if (!sh.connected) { result = "✗ انقطع الاتصال باللوحة، لكن الإصلاح ما زال يعمل على الخادم. ادخل مجدداً ونفّذ «أعد الفحص»."; break }
                        val out = sx(LynisAudit.fixStatusCmd()).getOrNull()?.out ?: continue
                        val first = out.lineSequence().firstOrNull()?.trim().orEmpty()
                        if (first.startsWith("RC ")) result =
                            if (first == "RC 0") "✓ تم الإصلاح. نفّذ «أعد الفحص» لتتحدّث الدرجة."
                            else ("✗ لم يُصلَح (${first.removePrefix("RC ")}) — " + why("التصليح", null,
                                fallback = com.redteam.snitunnel.net.ServerFail.hint(out, first.removePrefix("RC ").toIntOrNull()) ?: "انظر المخرجات أدناه") +
                                ":\n" + out.lines().drop(1).joinToString("\n").trim().takeLast(400))
                    }
                    fixResult = item.id to (result ?: "⚠️ الإصلاح ما زال يعمل على الخادم — عد لاحقاً ونفّذ «أعد الفحص».")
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
        Text("${s.label} $n", fontSize = 13.sp, color = sevColor(s), fontWeight = FontWeight.Medium)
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
                Text(item.severity.label, fontSize = 13.sp, color = c, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                Text(item.arabic ?: item.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            val extra = listOfNotNull(item.id.takeIf { it.isNotBlank() }, item.details.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (extra.isNotBlank()) Text(extra, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            item.fix?.let { Text("الحل: $it", fontSize = 13.sp) }
            if (item.tunnelRisk) Text("⚠️ لا تغيّر هذا الإعداد — يستخدمه النفق", fontSize = 13.sp, color = BrandError)
            if (fixResult != null && fixResult.first == item.id) Text(fixResult.second, fontSize = 13.sp,
                color = if (fixResult.second.startsWith("✓")) BrandSuccess else BrandError)
            if (item.safeFixCmd != null) {
                if (fixing == item.id) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)); Text("جارٍ الإصلاح…", fontSize = 13.sp)
                } else OutlinedButton(onClick = onFix, enabled = fixing == null, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                    Icon(Icons.Filled.Build, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("صلّح", fontSize = 13.sp)
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun PortFindingRow(f: PortAudit.Finding) {
    val c = sevColor(f.sev)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 4.dp).size(width = 4.dp, height = 36.dp).background(c, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.sev.label, fontSize = 13.sp, color = c, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                Text(f.title, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            Text(listOfNotNull("${if (f.udp) "UDP" else "TCP"} ${f.port}", f.proc.takeIf { it.isNotBlank() }?.let { "البرنامج: $it" })
                .joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(f.why, fontSize = 13.sp)
            Text("الحل: ${f.fix}", fontSize = 13.sp)
        }
    }
    HorizontalDivider()
}
