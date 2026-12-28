package com.redteam.snitunnel.ui.screens.workshop

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.PayloadLab
import com.redteam.snitunnel.net.payload.EngineResult
import com.redteam.snitunnel.net.payload.PayloadScript
import com.redteam.snitunnel.net.payload.WorkshopHistory
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.ComboField
import com.redteam.snitunnel.ui.components.NumberComboField
import com.redteam.snitunnel.ui.components.Opt
import com.redteam.snitunnel.ui.components.SectionCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** السجل محفوظ في prefs منفصلة */
internal object HistoryStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("workshop", Context.MODE_PRIVATE)
    fun load(ctx: Context) = WorkshopHistory.decode(prefs(ctx).getString("history", null))
    fun save(ctx: Context, l: List<WorkshopHistory.Entry>) = prefs(ctx).edit().putString("history", WorkshopHistory.encode(l)).apply()
}

/**
 * ورشة البايلود — شاشة كاملة فوق تعديل السيرفر أو من المختبر.
 * التبويبات: إعادة إرسال · تجربة متعددة · التطوير · السجل · المكتبة.
 * onApply بيرجّع السيرفر بالبايلود والعنوان اللي اخترته.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkshopDialog(
    profile: ServerProfile,
    library: Map<String, String>,
    working: List<String>,
    onApply: (ServerProfile) -> Unit,
    onLibraryChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val settings = remember { AppSettings(ctx) }
    var p by remember { mutableStateOf(profile) }
    var editor by remember { mutableStateOf(TextFieldValue(profile.plPayload)) }
    var result by remember { mutableStateOf<EngineResult?>(null) }
    var resultPayload by remember { mutableStateOf("") }
    var pinned by remember { mutableStateOf<Pair<String, EngineResult>?>(null) }
    var history by remember { mutableStateOf(HistoryStore.load(ctx)) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var lib by remember(library) { mutableStateOf(library) }

    fun setPayload(s: String) { editor = TextFieldValue(s, TextRange(s.length)) }
    fun record(payload: String, r: EngineResult) {
        val cfg = labConfigOf(p, payload)
        history = WorkshopHistory.add(history, WorkshopHistory.Entry(System.currentTimeMillis(), payload, cfg.targetText(),
            cfg.useTls, cfg.sni, r.outcome, r.code, r.totalMs, r.verdict))
        HistoryStore.save(ctx, history)
    }
    /** من أي تبويب: حط البايلود في الـ Repeater (ومعاه نتيجته لو موجودة) */
    fun useInRepeater(payload: String, r: EngineResult?) {
        setPayload(payload); result = r; resultPayload = payload; tab = 0
    }

    val tabs = listOf("إعادة إرسال", "تجربة متعددة", "تطوير", "السجل", "المكتبة")

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        title = { Text("ورشة الحمولة") },
                        navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "إغلاق") } },
                        actions = { TextButton(onClick = { onApply(p.copy(plPayload = editor.text)); onDismiss() }) { Text("تطبيق") } }
                    )
                    ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                        tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (tab) {
                    0 -> RepeaterTab(p, { p = it }, editor, { editor = it }, working, lib, result, resultPayload, pinned,
                        onResult = { pl, r -> result = r; resultPayload = pl; record(pl, r) },
                        onPin = { result?.let { pinned = resultPayload to it } },
                        onUnpin = { pinned = null },
                        onSaveToLibrary = { name ->
                            settings.savedPayloads = settings.savedPayloads + (name to editor.text)
                            lib = settings.savedPayloads; onLibraryChanged()
                        })
                    1 -> IntruderTab(p, editor.text) { pl, r -> useInRepeater(pl, r); r?.let { record(pl, it) } }
                    2 -> EvolveTab(p, editor.text, lib) { pl -> useInRepeater(pl, null) }
                    3 -> HistoryTab(history, onUse = { e -> useInRepeater(e.payload, null) },
                        onClear = { history = emptyList(); HistoryStore.save(ctx, history) })
                    4 -> LibraryTab(editor.text, p.plSni.ifBlank { p.plHost }, lib,
                        onUse = { useInRepeater(it, null) },
                        onLibraryChanged = { lib = settings.savedPayloads; onLibraryChanged() })
                }
            }
        }
    }
}

// ───────────────────────── Repeater ─────────────────────────

@Composable
private fun RepeaterTab(
    p: ServerProfile, setP: (ServerProfile) -> Unit,
    editor: TextFieldValue, setEditor: (TextFieldValue) -> Unit,
    working: List<String>, library: Map<String, String>,
    result: EngineResult?, resultPayload: String, pinned: Pair<String, EngineResult>?,
    onResult: (String, EngineResult) -> Unit, onPin: () -> Unit, onUnpin: () -> Unit,
    onSaveToLibrary: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var saveDialog by remember { mutableStateOf(false) }
    val cfg = labConfigOf(p, editor.text)
    val issues = remember(cfg) { PayloadLab.validate(cfg) }
    val chips = remember(library) {
        val t = PayloadLab.TEMPLATES.map { it.name to it.body }
        t + library.toList().filter { (n, b) -> t.none { it.first == n || it.second == b } }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {

        SectionCard("الهدف", Icons.Filled.Lan, subtitle = cfg.targetText(), collapsible = true, initiallyExpanded = false) {
            ComboField("SSH Host", p.plHost, emptyList(), { setP(p.copy(plHost = it.trim())) }, hint = "قيمة [host]")
            if (cfg.useProxy) ComboField("HTTP Proxy", p.plProxy, working.map { Opt("$it:80", "$it:80") }, { setP(p.copy(plProxy = it.trim())) })
            else NumberComboField("المنفذ", p.plPort,
                (if (cfg.useTls) PayloadLab.CF_TLS_PORTS else PayloadLab.CF_HTTP_PORTS).map { Opt("$it", "$it") }, { setP(p.copy(plPort = it)) })
            if (cfg.useTls) ComboField("SNI", p.plSni, emptyList(), { setP(p.copy(plSni = it.trim())) })
        }

        SectionCard("الحمولة", Icons.Filled.Code) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                chips.forEach { (name, body) ->
                    FilterChip(selected = body == editor.text, onClick = { setEditor(TextFieldValue(body, TextRange(body.length))) },
                        label = { Text(name) })
                }
            }
            PayloadLab.TEMPLATES.firstOrNull { it.body == editor.text }?.let { Hint2(it.desc) }
            PayloadEditor(editor, setEditor)
            TokenBar { t -> setEditor(editor.insert(t)) }
            IssueList(issues)
            Row {
                TextButton(onClick = { showPreview = !showPreview }) { Text(if (showPreview) "إخفاء المعاينة" else "معاينة ما سيُرسَل") }
                TextButton(onClick = { saveDialog = true }, enabled = editor.text.isNotBlank()) {
                    Icon(Icons.Filled.BookmarkAdd, null); Spacer(Modifier.width(4.dp)); Text("حفظ")
                }
            }
            if (showPreview) {
                val prev = runCatching {
                    PayloadScript.preview(PayloadScript.compile(editor.text, PayloadScript.Env(cfg.host, cfg.port, cfg.sni), rotateIndex = 0))
                }.getOrElse { "(تعذّرت المعاينة)" }
                MonoBox(prev, 30)
            }
        }

        Button(
            onClick = {
                running = true
                val payload = editor.text
                scope.launch {
                    val r = withContext(Dispatchers.IO) { PayloadLab.trace(labConfigOf(p, payload)) }
                    onResult(payload, r); running = false
                }
            },
            enabled = !running && issues.none { it.level == PayloadLab.Level.ERROR },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            if (running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else { Icon(Icons.Filled.Send, null); Spacer(Modifier.width(6.dp)); Text("إرسال") }
        }

        result?.let { r ->
            SectionCard("النتيجة", Icons.Filled.Insights) {
                ResultView(r, onPin = if (pinned?.second !== r) onPin else null)
            }
        }
        pinned?.let { pin ->
            val cur = result
            SectionCard("مقارنة", Icons.Filled.CompareArrows,
                subtitle = if (cur == null || cur === pin.second) "عدّل وأعد الإرسال لكي تقارن بالمثبّتة" else null) {
                if (cur != null && cur !== pin.second) CompareView(pin, resultPayload to cur)
                else { Hint2("المثبّتة: ${pin.second.verdict} · ${pin.second.totalMs}ms") }
                TextButton(onClick = onUnpin) { Text("ألغِ التثبيت") }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (saveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("حفظ في المكتبة") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("الاسم") }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSaveToLibrary(name.trim()); saveDialog = false }) { Text("حفظ") } },
            dismissButton = { TextButton(onClick = { saveDialog = false }) { Text("إلغاء") } }
        )
    }
}

// ───────────────────────── السجل ─────────────────────────

@Composable
private fun HistoryTab(history: List<WorkshopHistory.Entry>, onUse: (WorkshopHistory.Entry) -> Unit, onClear: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (history.isEmpty()) { Hint2("لا توجد تجارب بعد. يُسجَّل هنا كل إرسال من «إعادة إرسال» أو «تجربة متعددة»."); return@Column }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("آخر ${history.size} تجربة", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = onClear) { Text("مسح") }
        }
        Hint2("اضغط أي تجربة لتستعيد حمولتها في «إعادة إرسال».")
        history.forEach { e ->
            Card(Modifier.fillMaxWidth().clickable { onUse(e) }) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(e.outcome.icon(), null, tint = e.outcome.color(), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(e.verdict, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = e.outcome.color(),
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${e.ms}ms", fontSize = 13.sp)
                    }
                    Text("${e.target} · ${ago(e.at)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(e.payload, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

internal fun ago(t: Long): String {
    val s = (System.currentTimeMillis() - t) / 1000
    return when { s < 60 -> "الآن"; s < 3600 -> "من ${s / 60} دقيقة"; s < 86400 -> "من ${s / 3600} ساعة"; else -> "من ${s / 86400} يوم" }
}
