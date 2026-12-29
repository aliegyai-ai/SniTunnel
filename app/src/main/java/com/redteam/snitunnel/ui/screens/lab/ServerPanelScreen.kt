package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.formatBytes
import com.redteam.snitunnel.net.ServerPanel
import com.redteam.snitunnel.net.ServerShell
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ServerPanelScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsStateWithLifecycle()
    // سيرفرات SSH عبر Cloudflare (2.96: DNSTT اتشال)
    val ssh = all.filter { it.protocol.sshMode != null }
    var selId by com.redteam.snitunnel.ui.components.rememberKept("ServerPanel.selId") { ssh.firstOrNull { it.id == store.activeId.value }?.id ?: ssh.firstOrNull()?.id }
    val p = ssh.firstOrNull { it.id == selId }
    val prefs = remember { ctx.getSharedPreferences("server_panel", android.content.Context.MODE_PRIVATE) }
    // root افتراضياً — مستخدم النفق غالباً مالوش صلاحية تنفيذ أوامر
    var user by remember(selId) { mutableStateOf(prefs.getString("user_$selId", null) ?: "root") }
    var pass by remember(selId) { mutableStateOf(prefs.getString("pass_$selId", null) ?: "") }
    var panelKey by com.redteam.snitunnel.ui.components.rememberKept("ServerPanel.panelKey") { com.redteam.snitunnel.net.PanelKey.get(ctx) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current

    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var shell by com.redteam.snitunnel.ui.components.rememberKept<ServerShell?>("ServerPanel.shell") { null }
    var connecting by com.redteam.snitunnel.ui.components.rememberKept("ServerPanel.connecting") { false }
    var error by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerPanel.error") { null }
    var services by com.redteam.snitunnel.ui.components.rememberKept("ServerPanel.services") { emptyList<ServerPanel.Service>() }
    var metrics by com.redteam.snitunnel.ui.components.rememberKept<ServerPanel.Metrics?>("ServerPanel.metrics") { null }
    var prevMetrics by com.redteam.snitunnel.ui.components.rememberKept<ServerPanel.Metrics?>("ServerPanel.prevMetrics") { null }
    var logsFor by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerPanel.logsFor") { null }
    var confirmRestart by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerPanel.confirmRestart") { null }
    var busyUnit by com.redteam.snitunnel.ui.components.rememberKept<String?>("ServerPanel.busyUnit") { null }

    // 2.71: الجلسة بتفضل مفتوحة لما تنقل لصفحة تانية (عشان التثبيت والفحص يكمّلوا)، وبتتقفل لو سبت اللوحة 15 دقيقة
    com.redteam.snitunnel.ui.components.TrackVisible("ServerPanel")
    DisposableEffect(Unit) { onDispose {
        com.redteam.snitunnel.ui.components.BgWork.laterIfHidden("ServerPanel", 15 * 60_000L) {
            val k = com.redteam.snitunnel.ui.components.BgWork.state<ServerShell?>("ServerPanel.shell") { null }
            k.value?.close(); k.value = null
        }
    } }

    suspend fun refreshServices(sh: ServerShell) {
        services = withContext(Dispatchers.IO) { ServerPanel.parseServices(sh.exec(ServerPanel.SERVICES_CMD).out) }
    }

    fun connect() {
        val prof = p ?: return
        connecting = true; error = null
        scope.launch {
            try {
                // "تلقائي" في الـ Proxy/Host → أحسن عنوان في الدفتر للشبكة دي
                val book = com.redteam.snitunnel.net.AddressBook
                val best = book.hosts(ctx, 1).firstOrNull() ?: "www.speedtest.net"
                val resolved = prof.copy(
                    plProxy = if (book.isAuto(prof.plProxy)) "$best:${prof.plProxy.substringAfter(':', "").toIntOrNull() ?: 80}" else prof.plProxy,
                    plHost = if (book.isAuto(prof.plHost)) best else prof.plHost)
                // 2.99.37: لو الطريق المحفوظ فشل والنفق متصل ← بيدخل من جوه النفق لوحده
                val sh = withContext(Dispatchers.IO) { ServerShell.openSmart(ctx, resolved, user.trim(), pass, panelKey, "لوحة الخادم") }
                prefs.edit().putString("user_${prof.id}", user.trim()).putString("pass_${prof.id}", pass).apply()
                shell = sh
                com.redteam.snitunnel.net.ServerFail.ok(ctx, "لوحة الخادم")   // 2.99.38: الكارت يقول «آخر دخول ✓»
                if (!sh.restricted) refreshServices(sh)
            } catch (e: Exception) {
                error = com.redteam.snitunnel.net.ServerFail.record(ctx, "لوحة الخادم", "الدخول للخادم", ServerShell.explain(e, user.trim(), panelKey != null))
                    .removePrefix("الدخول للخادم: ")
            }
            connecting = false
        }
    }

    // تحديث القياسات كل 3 ثواني طول ما اللوحة مفتوحة ومتصلة
    LaunchedEffect(shell) {
        val sh = shell ?: return@LaunchedEffect
        if (sh.restricted) return@LaunchedEffect
        while (isActive && sh.connected) {
            try {
                val m = withContext(Dispatchers.IO) { ServerPanel.parseMetrics(sh.exec(ServerPanel.METRICS_CMD).out) }
                prevMetrics = metrics; metrics = m
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e   // 2.99.39: الخروج من الشاشة مش خطأ
                if (sh.connected) com.redteam.snitunnel.net.ServerFail.record(ctx, "لوحة الخادم", "قراءة القياسات", com.redteam.snitunnel.net.ServerFail.of(e))
                break
            }
            delay(3000)
        }
        if (shell === sh && !sh.connected) {
            error = com.redteam.snitunnel.net.ServerFail.record(ctx, "لوحة الخادم", "الجلسة", "انقطع الاتصال بالخادم — الشبكة قطعت جلسة SSH أو الخادم أعاد التشغيل.")
                .removePrefix("الجلسة: ")
            shell = null
        }
    }

    LabScaffold("لوحة الخادم", onBack, actions = {
        if (shell != null) IconButton(onClick = { scope.launch { shell?.let { refreshServices(it) } } }) { Icon(Icons.Outlined.Refresh, "تحديث") }
    }) {
        if (shell == null) {
            SectionCard("اتصال", Icons.Outlined.Dns, info = "الاتصال يمر بنفس طريق خادم SSH المختار (عبر Cloudflare). إن فشل وكان التطبيق متصلاً، يدخل من داخل النفق تلقائياً، فيعمل حتى لو كان عنوان الخادم محجوباً.\n\n" +
                "لإدارة الخدمات تحتاج المستخدم root، أو مستخدماً لديه sudo بدون كلمة مرور.\n\n" +
                "الدخول بالمفتاح (موصى به): يمنع الخادم دخول root بكلمة المرور. أنشئ مفتاحاً للوحة مرة واحدة وأضِفه إلى الخادم بأمر جاهز.") {
                if (ssh.isEmpty()) Hint("أضف خادماً من نوع SSH (مثل SSH-TLS-Payload) أولاً.", error = true)
                else {
                    ComboField("الخادم", selId ?: "", ssh.map { Opt(it.id, it.name, it.protocol.label) }, { selId = it }, allowCustom = false)
                    ComboField("مستخدم SSH", user, listOf(Opt("root", "root")), { user = it })
                    SecretField(if (panelKey != null) "كلمة مرور SSH (اختيارية مع المفتاح)" else "كلمة مرور SSH", pass, { pass = it })
                    // ── الدخول بالمفتاح ──
                    HorizontalDivider()
                    Text("الدخول بالمفتاح (موصى به)", fontWeight = FontWeight.Medium)
                    if (panelKey == null) {
                        Hint("يمنع الخادم دخول root بكلمة المرور. أنشئ مفتاحاً للوحة مرة واحدة وأضِفه إلى الخادم بأمر جاهز.")
                        OutlinedButton(onClick = { panelKey = com.redteam.snitunnel.net.PanelKey.getOrCreate(ctx) },
                            modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Outlined.VpnKey, null); Spacer(Modifier.width(6.dp)); Text("إنشاء مفتاح اللوحة")
                        }
                    } else {
                        Hint("١) انسخ الأمر  ٢) الصقه في Termux على الخادم (كـ root) مرة واحدة  ٣) اضغط «اتصال».")
                        OutlinedButton(onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(
                                com.redteam.snitunnel.net.PanelKey.setupCommand(panelKey!!)))
                            Toast.makeText(ctx, "نُسخ — الصقه في Termux على الخادم", Toast.LENGTH_LONG).show()
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("نسخ أمر التجهيز")
                        }
                        Hint("يعمل المفتاح من داخل النفق فقط (عبر Cloudflare)، فلا يُستخدم إن حاول أحد استعماله من الخارج.")
                    }
                    Button(onClick = { connect() }, enabled = !connecting && p != null, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                        if (connecting) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("جارٍ الاتصال…") }
                        else { Icon(Icons.Outlined.Login, null); Spacer(Modifier.width(6.dp)); Text("اتصال") }
                    }
                }
                error?.let { Hint(it, error = true) }
            }
        } else {
            val sh = shell!!
            Text("متصل كـ ${sh.whoami}${if (sh.isRoot) " ✓" else ""} · ${if (sh.viaKey) "بالمفتاح" else "بكلمة المرور"}" +
                (if (sh.viaTunnel) " · من داخل النفق" else ""),
                fontSize = 13.sp, color = if (sh.isRoot) BrandSuccess else MaterialTheme.colorScheme.onSurfaceVariant)
            if (sh.restricted) Hint("هذا الحساب (${sh.whoami}) مقبول للنفق فقط ولا يملك صلاحية تنفيذ الأوامر. اضغط «قطع الاتصال» وادخل بـ root بالمفتاح.", error = true)
            else if (!sh.isRoot) Hint("أنت متصل بمستخدم غير root — إعادة تشغيل الخدمات تحتاج sudo بدون كلمة مرور.", error = true)
            error?.let { Hint(it, error = true) }
            MetricsCard(metrics, prevMetrics)
            SectionCard("الخدمات", Icons.Outlined.Memory, subtitle = "${services.count { it.active }}/${services.size} running") {
                if (services.isEmpty()) Hint("لم يُعثر على خدمات معروفة.")
                services.forEach { s ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(if (s.active) BrandSuccess else if (s.state == "failed") BrandError else BrandWarn))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.name, fontWeight = FontWeight.Medium)
                            Text(if (s.active) "active · ${s.since.substringAfter(' ').substringBeforeLast(' ')}" else s.state,
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (busyUnit == s.name) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else {
                            IconButton(onClick = { logsFor = s.name }) { Icon(Icons.Outlined.Article, "السجلات") }
                            IconButton(onClick = { confirmRestart = s.name }) { Icon(Icons.Outlined.RestartAlt, "إعادة التشغيل") }
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (!sh.restricted) ServerCardFetchCard(sh)
            if (!sh.restricted) CaptureCard(sh)
            if (!sh.restricted) ServerSecurityEntry(sh)
            OutlinedButton(onClick = { shell?.close(); shell = null; metrics = null; prevMetrics = null }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Logout, null); Spacer(Modifier.width(6.dp)); Text("قطع الاتصال")
            }
            Text("بصمة الخادم: ${sh.fingerprint ?: "-"}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
    }

    confirmRestart?.let { unit ->
        AlertDialog(
            onDismissRequest = { confirmRestart = null },
            title = { Text("إعادة تشغيل $unit؟") },
            text = {
                Text(if (ServerPanel.disruptive(unit))
                    "هذه الخدمة تحمل اتصالك الحالي — سيُقطع النفق ولوحة التحكم لبضع ثوانٍ ثم يعود الاتصال تلقائياً."
                    else "سيتم إعادة تشغيل الخدمة بعد ثانيتين.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestart = null
                    val sh = shell ?: return@TextButton
                    busyUnit = unit
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { sh.execRoot(ServerPanel.restartCmd(unit)) } }
                        val why = com.redteam.snitunnel.net.ServerFail.check(ctx, "لوحة الخادم", "إعادة تشغيل $unit", r.getOrNull(), r.exceptionOrNull())
                        if (why != null) {
                            error = "تعذّرت إعادة التشغيل — $why"
                            busyUnit = null; return@launch
                        }
                        Toast.makeText(ctx, "Restarting $unit…", Toast.LENGTH_SHORT).show()
                        delay(6000)
                        if (!sh.connected) {
                            // الجلسة اتقطعت مع الخدمة — نعيد الاتصال
                            sh.close(); shell = null
                            busyUnit = null
                            connect()
                        } else {
                            runCatching { refreshServices(sh) }
                            busyUnit = null
                        }
                    }
                }) { Text("إعادة التشغيل") }
            },
            dismissButton = { TextButton(onClick = { confirmRestart = null }) { Text("إلغاء") } }
        )
    }

    logsFor?.let { unit -> LogsDialog(unit, shell, onDismiss = { logsFor = null }) }
}

@Composable
private fun MetricsCard(m: ServerPanel.Metrics?, prev: ServerPanel.Metrics?) {
    SectionCard("الحالة", Icons.Outlined.Speed) {
        if (m == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@SectionCard }
        val cpu = prev?.let { ServerPanel.cpuPercent(it, m) }
        val dt = prev?.let { (m.at - it.at) / 1000.0 }?.takeIf { it > 0 }
        val rxRate = if (prev != null && dt != null && m.rx >= prev.rx) ((m.rx - prev.rx) / dt).toLong() else null
        val txRate = if (prev != null && dt != null && m.tx >= prev.tx) ((m.tx - prev.tx) / dt).toLong() else null
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Stat("CPU", cpu?.let { "$it%" } ?: "…")
            Stat("RAM", if (m.memTotal > 0) "${m.memUsed * 100 / m.memTotal}%" else "-")
            Stat("الاتصالات", "${m.conns}")
        }
        if (cpu != null) LinearProgressIndicator(progress = { cpu / 100f }, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Stat("↓ In", rxRate?.let { com.redteam.snitunnel.formatRate(it) } ?: "…")
            Stat("↑ Out", txRate?.let { com.redteam.snitunnel.formatRate(it) } ?: "…")
        }
        Text("الحِمل ${m.load} · المعالجات ${m.cpus} · الذاكرة \u2066${m.memUsed}/${m.memTotal} MB\u2069 · القرص ${m.disk}", fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("يعمل منذ ${arUptime(m.uptime)}" + (if (m.month.isNotBlank()) " · هذا الشهر \u2066${m.month}\u2069" else ""), fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogsDialog(unit: String, shell: ServerShell?, onDismiss: () -> Unit) {
    var errorsOnly by remember { mutableStateOf(true) }
    var text by remember { mutableStateOf("…") }
    LaunchedEffect(errorsOnly) {
        text = "…"
        text = withContext(Dispatchers.IO) {
            val r = runCatching { shell?.execRoot(ServerPanel.logsCmd(unit, errorsOnly)) }
            r.getOrNull()?.out ?: com.redteam.snitunnel.net.ServerFail.record(null, "لوحة الخادم", "سجل $unit", r.exceptionOrNull()?.let { com.redteam.snitunnel.net.ServerFail.of(it) } ?: "لا يوجد جلسة مع الخادم")
        }.ifBlank { if (errorsOnly) "لا توجد أخطاء أو تحذيرات حديثة." else "(فارغ)" }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            com.redteam.snitunnel.ui.components.CamoBand("سجل $unit", onDismiss, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), close = true, compact = true)
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                FilterChip(selected = errorsOnly, onClick = { errorsOnly = !errorsOnly }, label = { Text("الأخطاء فقط") }, modifier = Modifier.padding(horizontal = 16.dp))
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                }
            }
        }
    }
}


/** «جلب بطاقة السيرفر»: يشغّل make-card.sh على السيرفر ويحفظ البطاقة — بديل Termux */
@Composable
private fun ServerCardFetchCard(sh: ServerShell) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var busy by com.redteam.snitunnel.ui.components.rememberKept("ServerCardFetch.busy") { false }
    var result by com.redteam.snitunnel.ui.components.rememberKept<com.redteam.snitunnel.net.ServerCardFetch.Result?>("ServerCardFetch.result") { null }
    SectionCard("بطاقة الخادم", Icons.Outlined.QrCode2, subtitle = "make-card.sh") {
        Hint("يشغّل make-card.sh على الخادم ويحفظ بطاقته في التطبيق مباشرةً، ثم أنشئ الطرق من الأدوات ← الإعداد التلقائي.")
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !busy,
            onClick = {
                busy = true; result = null
                scope.launch {
                    result = withContext(Dispatchers.IO) {
                        runCatching { com.redteam.snitunnel.net.ServerCardFetch.fetch(ctx, sh) }
                            .getOrElse { com.redteam.snitunnel.net.ServerCardFetch.Result(false,
                                com.redteam.snitunnel.net.ServerFail.record(ctx, "بطاقة الخادم", "جلب البطاقة", com.redteam.snitunnel.net.ServerFail.of(it))) }
                    }
                    busy = false
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("جارٍ الجلب…") }
            else { Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(6.dp)); Text("جلب بطاقة الخادم") }
        }
        result?.let { r ->
            Spacer(Modifier.height(8.dp))
            if (r.ok) Text(r.message, fontSize = 13.sp, color = BrandSuccess) else Hint(r.message, error = true)
        }
    }
}

/** 2.99.93: «12 days, 3 hours» من الخادم بالعربي */
internal fun arUptime(s: String): String {
    val names = mapOf("year" to "سنة", "month" to "شهر", "week" to "أسبوع", "day" to "يوم", "hour" to "ساعة", "minute" to "دقيقة")
    val parts = Regex("(\\d+)\\s+(year|month|week|day|hour|minute)s?").findAll(s).map { "${it.groupValues[1]} ${names[it.groupValues[2]]}" }.toList()
    return if (parts.isEmpty()) s else parts.joinToString("، ")
}
