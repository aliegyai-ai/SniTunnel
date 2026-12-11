package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.LabConfig
import com.redteam.snitunnel.net.LabResult
import com.redteam.snitunnel.net.PayloadLab
import com.redteam.snitunnel.net.PayloadTokens
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

private val OK = Color(0xFF34D399)
private val BAD = Color(0xFFF87171)
private val WARN = Color(0xFFFBBF24)

private fun labConfigOf(p: ServerProfile) = LabConfig(
    host = p.plHost.trim(), port = p.plPort, proxy = p.plProxy.trim(),
    useProxy = p.protocol.usesProxy, usePayload = p.protocol.usesPayload, useTls = p.protocol.usesTls,
    sni = p.plSni.trim(), tlsVersion = p.plTlsVersion, payload = p.plPayload,
    proxyUser = if (p.plProxyAuth) p.plProxyUser.trim() else "",
    proxyPass = if (p.plProxyAuth) p.plProxyPass.trim() else ""
)

/** صف في جدول المقارنة */
private data class Row(val payloadName: String, val payload: String, val address: String, val port: Int, val r: LabResult)

/**
 * معمل البايلود — شاشة كاملة فوق شاشة تعديل السيرفر.
 * onApply بيرجّع نسخة معدّلة من السيرفر (البايلود + البورت/العنوان اللي اخترته).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PayloadLabDialog(
    profile: ServerProfile,
    library: Map<String, String>,
    working: List<String>,
    onApply: (ServerProfile) -> Unit,
    onLibraryChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val settings = remember { AppSettings(ctx) }
    val scope = rememberCoroutineScope()
    var p by remember { mutableStateOf(profile) }
    var editor by remember { mutableStateOf(TextFieldValue(profile.plPayload)) }
    var result by remember { mutableStateOf<LabResult?>(null) }
    var running by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(true) }
    var saveDialog by remember { mutableStateOf(false) }
    // اسم القالب المختار — الاختيار بالاسم مش بالنص، عشان قالبين بنفس النص مايتعلّموش مع بعض
    val chips = remember(library) {
        val t = PayloadLab.TEMPLATES.map { it.name to it.body }
        t + library.toList().filter { (n, b) -> t.none { it.first == n || it.second == b } }
    }
    var selectedName by remember { mutableStateOf(chips.firstOrNull { it.second == profile.plPayload }?.first) }

    fun setPayload(s: String, name: String? = null) {
        editor = TextFieldValue(s, TextRange(s.length)); p = p.copy(plPayload = s); selectedName = name
    }
    fun insert(token: String) {
        val t = editor.text
        val sel = editor.selection
        val n = t.substring(0, sel.min) + token + t.substring(sel.max)
        editor = TextFieldValue(n, TextRange(sel.min + token.length)); p = p.copy(plPayload = n); selectedName = null
    }

    val cfg = labConfigOf(p)
    val issues = remember(cfg) { PayloadLab.validate(cfg) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Payload Lab") },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") } },
                    actions = { TextButton(onClick = { onApply(p); onDismiss() }) { Text("Apply") } }
                )
            }
        ) { pad ->
            Column(
                Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // ───── الهدف ─────
                SectionCard("Target", Icons.Filled.Lan,
                    subtitle = buildString {
                        append(if (cfg.useProxy) "HTTP Proxy" else "Direct")
                        if (cfg.useTls) append(" · TLS")
                        append(" → ${cfg.target.first}:${cfg.target.second}")
                    }) {
                    ComboField("SSH Host", p.plHost, emptyList(), { p = p.copy(plHost = it.trim()) }, hint = "قيمة [host]")
                    if (cfg.useProxy) {
                        ComboField("HTTP Proxy", p.plProxy, working.map { Opt("$it:80", "$it:80") }, { p = p.copy(plProxy = it.trim()) })
                    } else {
                        NumberComboField("Port", p.plPort,
                            (if (cfg.useTls) PayloadLab.CF_TLS_PORTS else PayloadLab.CF_HTTP_PORTS).map { Opt("$it", "$it") },
                            { p = p.copy(plPort = it) })
                    }
                    if (cfg.useTls) ComboField("SNI", p.plSni, emptyList(), { p = p.copy(plSni = it.trim()) })
                }

                // ───── البايلود ─────
                SectionCard("Payload", Icons.Filled.Code) {
                    Text("Templates", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        chips.forEach { (name, body) ->
                            val sel = name == selectedName && body == editor.text
                            FilterChip(selected = sel, onClick = { setPayload(body, name) }, label = { Text(name) },
                                leadingIcon = if (sel) ({ Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }) else null)
                        }
                        if (selectedName == null || chips.none { it.first == selectedName && it.second == editor.text }) {
                            FilterChip(selected = true, onClick = {}, label = { Text("Custom") },
                                leadingIcon = { Icon(Icons.Filled.Edit, null, Modifier.size(16.dp)) })
                        }
                    }
                    PayloadLab.TEMPLATES.firstOrNull { it.name == selectedName && it.body == editor.text }?.let { Hint(it.desc) }
                    OutlinedTextField(
                        value = editor, onValueChange = { editor = it; p = p.copy(plPayload = it.text) },
                        label = { Text("Payload") }, minLines = 4, maxLines = 10,
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PayloadTokens.KNOWN.keys.forEach { t ->
                            SuggestionChip(onClick = { insert(t) }, label = { Text(t, fontFamily = FontFamily.Monospace, fontSize = 12.sp) })
                        }
                    }
                    // المدقق
                    if (issues.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, null, tint = OK, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp)); Text("لا توجد أخطاء ظاهرة.", fontSize = 12.sp)
                        }
                    } else issues.forEach { i ->
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(when (i.level) {
                                PayloadLab.Level.ERROR -> Icons.Filled.Error
                                PayloadLab.Level.WARN -> Icons.Filled.Warning
                                PayloadLab.Level.INFO -> Icons.Filled.Info
                            }, null, tint = when (i.level) {
                                PayloadLab.Level.ERROR -> BAD; PayloadLab.Level.WARN -> WARN
                                PayloadLab.Level.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                            }, modifier = Modifier.size(16.dp).padding(top = 2.dp))
                            Spacer(Modifier.width(6.dp)); Text(i.text, fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showPreview = !showPreview }) {
                            Text(if (showPreview) "Hide preview" else "Show preview")
                        }
                        TextButton(onClick = { saveDialog = true }, enabled = editor.text.isNotBlank()) {
                            Icon(Icons.Filled.BookmarkAdd, null); Spacer(Modifier.width(4.dp)); Text("Save")
                        }
                    }
                    if (showPreview) PreviewBox(cfg)
                }

                // ───── الاختبار ─────
                Button(
                    onClick = {
                        running = true; result = null
                        scope.launch {
                            result = withContext(Dispatchers.IO) { PayloadLab.run(cfg) }
                            running = false
                        }
                    },
                    enabled = !running && issues.none { it.level == PayloadLab.Level.ERROR },
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    if (running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else { Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Test") }
                }
                result?.let { ResultCard(it) }

                // ───── المقارنة ─────
                CompareCard(p, library, working) { row ->
                    setPayload(row.payload, chips.firstOrNull { it.second == row.payload }?.first)
                    p = if (cfg.useProxy) p.copy(plProxy = "${row.address}:${row.port}") else p.copy(plPort = row.port)
                    result = row.r
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (saveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("Save Payload") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    settings.savedPayloads = settings.savedPayloads + (name.trim() to editor.text)
                    onLibraryChanged(); selectedName = name.trim(); saveDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { saveDialog = false }) { Text("Cancel") } }
        )
    }
}

/** البايلود بعد تبديل الرموز: ⏎ = \r\n، وخط فاصل عند [split] */
@Composable
private fun PreviewBox(cfg: LabConfig) {
    val exp = PayloadTokens.expand(cfg.payload, cfg.host, cfg.port, cfg.sni)
    val shown = exp.replace("[split]", "\n──────── split ────────\n")
        .replace("\r\n", "⏎\n").replace("\r", "␍").replace("\n\n", "\n\n")
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp)) {
        Text(shown.ifBlank { "(empty)" }, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}


@Composable
private fun ResultCard(r: LabResult) {
    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (r.ok) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null, tint = if (r.ok) OK else BAD)
                Spacer(Modifier.width(8.dp))
                Text(if (r.ok) "Works — ${r.totalMs} ms" else "Failed", fontWeight = FontWeight.SemiBold,
                    color = if (r.ok) OK else BAD)
            }
            r.steps.forEach { s ->
                Row(verticalAlignment = Alignment.Top) {
                    Text(if (s.ok) "✓" else "✗", color = if (s.ok) OK else BAD, modifier = Modifier.width(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${s.name} · ${s.ms} ms", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(s.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            r.headers?.let { h ->
                var open by remember { mutableStateOf(false) }
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide response headers" else "Show response headers") }
                if (open) Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp)) {
                    Text(h, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
            if (!r.ok) Hint(hintFor(r))
        }
    }
}

/** شرح مختصر بالفصحى لسبب الفشل الأشهر */
private fun hintFor(r: LabResult): String {
    val failed = r.steps.lastOrNull { !it.ok }
    return when {
        failed == null -> r.error ?: ""
        failed.name == "DNS" -> "تحقق من كتابة العنوان."
        failed.name == "TCP" -> "العنوان أو المنفذ لا يستجيب على هذه الشبكة. جرّب منفذاً أو عنواناً آخر من جدول المقارنة."
        failed.name == "TLS" -> "فشلت مصافحة TLS. تأكد أن المنفذ يدعم TLS وأن SNI صحيح."
        failed.name.endsWith("response") && r.code == 403 -> "رفض Cloudflare الطلب (403). غالباً Host أو SNI لا يخص نطاقك."
        failed.name.endsWith("response") && (r.code == 400 || r.code == 404) -> "وصل الطلب للسيرفر لكنه لم يتعرف عليه. راجع المسار وسطر Upgrade."
        failed.name.endsWith("response") && r.code == 502 -> "Cloudflare لم يصل للسيرفر على هذا المنفذ (502). المنفذ غير مفتوح على السيرفر."
        failed.name.endsWith("response") -> "لم يصل رد صالح. راجع نهاية البايلود ([crlf][crlf])."
        failed.name == "SSH" -> "وصل الطلب لكن ليس إلى خادم SSH — المسار يوجّه لخدمة أخرى."
        else -> r.error ?: ""
    }
}

// ───────────────────────── جدول المقارنة ─────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareCard(p: ServerProfile, library: Map<String, String>, working: List<String>, onPick: (Row) -> Unit) {
    val scope = rememberCoroutineScope()
    val base = labConfigOf(p)
    val allPayloads = remember(library, p.plPayload) {
        (listOf("Current" to p.plPayload) + PayloadLab.TEMPLATES.map { it.name to it.body } + library.toList())
            .distinctBy { it.second }.distinctBy { it.first }.filter { it.second.isNotBlank() }
    }
    val portChoices = if (base.useTls) PayloadLab.CF_TLS_PORTS else PayloadLab.CF_HTTP_PORTS
    var selPayloads by remember { mutableStateOf(setOf(allPayloads.first().second)) }
    var selPorts by remember { mutableStateOf(setOf(if (base.useProxy) base.target.second else base.port)) }
    val addrChoices = remember(working, p.plProxy) {
        if (!base.useProxy) listOf(base.host)
        else (listOf(base.target.first) + working).filter { it.isNotBlank() }.distinct().take(12)
    }
    var selAddrs by remember { mutableStateOf(setOf(addrChoices.first())) }
    var rows by remember { mutableStateOf(emptyList<Row>()) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    SectionCard("Compare", Icons.Filled.TableChart, collapsible = true, initiallyExpanded = false,
        subtitle = "جرّب عدة بايلودات ومنافذ وعناوين دفعة واحدة") {
        Text("Payloads", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            allPayloads.forEach { (n, b) ->
                FilterChip(selected = b in selPayloads, onClick = {
                    selPayloads = if (b in selPayloads) selPayloads - b else selPayloads + b
                }, label = { Text(n) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ports", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = { selPorts = if (selPorts.size == portChoices.size) setOf(portChoices.first()) else portChoices.toSet() }) {
                Text(if (selPorts.size == portChoices.size) "One" else "All ports")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            portChoices.forEach { port ->
                FilterChip(selected = port in selPorts, onClick = {
                    selPorts = if (port in selPorts) selPorts - port else selPorts + port
                }, label = { Text("$port") })
            }
        }
        if (base.useProxy) {
            Text("Addresses", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                addrChoices.forEach { a ->
                    FilterChip(selected = a in selAddrs, onClick = {
                        selAddrs = if (a in selAddrs) selAddrs - a else selAddrs + a
                    }, label = { Text(a, fontSize = 12.sp) })
                }
            }
        } else {
            Hint("في الوضع المباشر يتصل الاختبار بـ ${base.host}. لتجربة عناوين Cloudflare مختلفة استخدم وضع HTTP Proxy.")
        }
        val total = selPayloads.size * selPorts.size * selAddrs.size
        Button(
            enabled = progress == null && total > 0,
            onClick = {
                rows = emptyList()
                val jobs = selPayloads.flatMap { pl -> selPorts.flatMap { port -> selAddrs.map { a -> Triple(pl, port, a) } } }
                progress = 0 to jobs.size
                scope.launch {
                    val sem = Semaphore(4)
                    withContext(Dispatchers.IO) {
                        coroutineScope {
                            jobs.map { (pl, port, a) ->
                                async {
                                    sem.withPermit {
                                        val c = if (base.useProxy) base.copy(payload = pl, proxy = "$a:$port")
                                            else base.copy(payload = pl, port = port)
                                        val r = PayloadLab.run(c)
                                        val name = allPayloads.firstOrNull { it.second == pl }?.first ?: "?"
                                        withContext(Dispatchers.Main) {
                                            rows = (rows + Row(name, pl, a, port, r))
                                                .sortedWith(compareByDescending<Row> { it.r.ok }.thenBy { it.r.totalMs })
                                            progress = progress?.let { (d, t) -> (d + 1) to t }
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                    progress = null
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            val pr = progress
            if (pr != null) Text("Testing ${pr.first}/${pr.second}…") else Text("Run $total test${if (total == 1) "" else "s"}")
        }
        if (rows.isNotEmpty()) {
            val okCount = rows.count { it.r.ok }
            Text("$okCount / ${rows.size} working — tap a row to use it", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            rows.forEach { row ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(row) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(if (row.r.ok) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null,
                        tint = if (row.r.ok) OK else BAD, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${row.payloadName} · ${if (base.useProxy) row.address + ":" else ""}${row.port}", fontSize = 13.sp)
                        Text(
                            if (row.r.ok) "${row.r.status ?: ""} · SSH ✓"
                            else (row.r.steps.lastOrNull { !it.ok }?.let { "${it.name}: ${it.detail}" } ?: row.r.error ?: ""),
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2
                        )
                    }
                    Text("${row.r.totalMs} ms", fontSize = 12.sp)
                }
                HorizontalDivider()
            }
        }
    }
}
