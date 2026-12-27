package com.redteam.snitunnel.metergate.meter

// Meter v2 — Compose UI screen (Ali's Option B §2 UI spec).
// الواجهة بالفصحى (check_arabic.py).
// metergate exception — observation tool, Stage 0.3, removed at Stage 1b.

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeterScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val meter = remember { DefaultMeter.forProduction(ctx) }

    var state by remember { mutableStateOf(meter.state()) }
    var measurements by remember { mutableStateOf(meter.measurements()) }
    var counters by remember { mutableStateOf(meter.counters()) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        state = meter.state()
        measurements = meter.measurements()
        counters = meter.counters()
    }

    var candidateUrl by rememberSaveable { mutableStateOf("https://web.vodafone.com.eg/en/home") }
    var methodology by remember { mutableStateOf(state.methodology) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Meter v2 — أداة مراقبة") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            StatusBanner(state)
            MeasureSection(
                candidateUrl = candidateUrl, onUrlChange = { candidateUrl = it },
                methodology = methodology,
                onMethodologyChange = {
                    methodology = it
                    meter.setMethodology(it)
                    refresh()
                },
                busy = busy,
                onMeasure = {
                    val url = candidateUrl.trim()
                    if (url.isEmpty()) return@MeasureSection
                    busy = true
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            meter.measureNow(Candidate.fromUrl(url), methodology)
                        }
                        refresh(); busy = false
                    }
                }
            )
            Divider()
            MeasurementsList(
                measurements = measurements,
                onOverride = { m, newV, reason ->
                    meter.overrideVerdict(m.id, newV, reason, by = "user")
                    refresh()
                },
                onClearOverride = { m ->
                    meter.clearOverride(m.id); refresh()
                }
            )
            Divider()
            SimulateSection(
                candidateUrl = candidateUrl,
                methodology = methodology,
                onSimulate = { raw, netK ->
                    val m = meter.simulate(
                        Candidate.fromUrl(candidateUrl.trim().ifEmpty { "https://simulated/" }),
                        methodology,
                        SyntheticInput(raw = raw, netKind = netK)
                    )
                    refresh()
                    Toast.makeText(ctx, "محاكاة: ${m.verdict.name} (ثقة ${"%.2f".format(m.confidence)})", Toast.LENGTH_SHORT).show()
                }
            )
            Divider()
            ConfigSection(
                initial = state.config,
                onSave = { meter.configure(it); refresh() },
                onReset = { meter.resetConfig(); refresh() }
            )
            Divider()
            CountersSection(counters)
            Divider()
            ExportImportSection(
                onExport = {
                    val json = meter.exportMeasurements()
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("meter_v2_export", json))
                    Toast.makeText(ctx, "نُسخ ${state.measurementCount} قياس إلى الحافظة", Toast.LENGTH_SHORT).show()
                },
                onImport = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
                    if (clip.isEmpty()) {
                        Toast.makeText(ctx, "الحافظة فارغة", Toast.LENGTH_SHORT).show()
                    } else {
                        val n = runCatching { meter.importMeasurements(clip) }.getOrDefault(-1)
                        if (n < 0) Toast.makeText(ctx, "JSON غير صالح", Toast.LENGTH_SHORT).show()
                        else {
                            Toast.makeText(ctx, "استُورد $n قياس", Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                    }
                },
                onClear = {
                    meter.measurements().forEach { /* no-op (clear not exposed) */ }
                    // الحذف الكلي عبر history مباشرة — لحماية المستخدم، ما نكشفوش في Meter interface
                }
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ======================================================================
// Sections
// ======================================================================

@Composable
private fun StatusBanner(s: MeterState) {
    Card(colors = CardDefaults.cardColors(
        containerColor = if (s.enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    )) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "meter.enabled=${s.enabled} · billing_manual.enabled=${s.billingManualEnabled}",
                fontSize = 12.sp, fontFamily = FontFamily.Monospace
            )
            Text(
                "المنهجية الحالية: ${s.methodology.name}  ·  قياسات: ${s.measurementCount}",
                fontSize = 13.sp
            )
            s.lastMeasurementAt?.let {
                Text("آخر قياس: $it", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MeasureSection(
    candidateUrl: String,
    onUrlChange: (String) -> Unit,
    methodology: Methodology,
    onMethodologyChange: (Methodology) -> Unit,
    busy: Boolean,
    onMeasure: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("قياس جديد", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = candidateUrl,
            onValueChange = onUrlChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("رابط المرشّح (URL)") },
            singleLine = true,
            enabled = !busy
        )
        Text("المنهجية:", fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Methodology.entries.forEach { m ->
                FilterChip(
                    selected = methodology == m,
                    onClick = { onMethodologyChange(m) },
                    label = { Text(m.name, fontSize = 11.sp) },
                    enabled = !busy
                )
            }
        }
        Button(onClick = onMeasure, enabled = !busy) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("جارٍ القياس…")
            } else {
                Icon(Icons.Outlined.Speed, null); Spacer(Modifier.width(6.dp)); Text("ابدأ القياس")
            }
        }
    }
}

@Composable
private fun MeasurementsList(
    measurements: List<Measurement>,
    onOverride: (Measurement, Verdict, String) -> Unit,
    onClearOverride: (Measurement) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("القياسات الأخيرة (${measurements.size})", fontWeight = FontWeight.SemiBold)
        if (measurements.isEmpty()) {
            Text("لا توجد قياسات بعد. ابدأ قياساً أو محاكاة.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        measurements.forEach { m ->
            MeasurementCard(m, onOverride, onClearOverride)
        }
    }
}

@Composable
private fun MeasurementCard(
    m: Measurement,
    onOverride: (Measurement, Verdict, String) -> Unit,
    onClearOverride: (Measurement) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var overrideOpen by remember { mutableStateOf(false) }

    Card {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VerdictChip(m.verdict, m.verdictSource)
                Spacer(Modifier.width(6.dp))
                Text(m.methodology.name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text("ثقة ${"%.2f".format(m.confidence)}", fontSize = 11.sp)
            }
            Text(m.candidate.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(m.candidate.url, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.timestamp.replace('T', ' ').removeSuffix("Z"),
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(m.netKind.name, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "إخفاء" else "تفاصيل", fontSize = 11.sp)
                }
            }
            if (expanded) {
                m.notes?.let {
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                m.raw.entries.sortedBy { it.key }.forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(k, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        Text(v.toString(), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                m.userOverride?.let { u ->
                    Divider(Modifier.padding(vertical = 4.dp))
                    Text("تجاوز بواسطة ${u.by}: ${u.reason}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.tertiary)
                    Text(u.at, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { overrideOpen = true }) {
                        Icon(Icons.Outlined.Edit, null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تجاوز الحكم", fontSize = 11.sp)
                    }
                    if (m.userOverride != null) {
                        OutlinedButton(onClick = { onClearOverride(m) }) {
                            Icon(Icons.Outlined.Restore, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("إلغاء التجاوز", fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
    if (overrideOpen) {
        OverrideDialog(m, onDismiss = { overrideOpen = false }, onConfirm = { v, reason ->
            onOverride(m, v, reason); overrideOpen = false
        })
    }
}

@Composable
private fun VerdictChip(v: Verdict, src: VerdictSource) {
    val bg = when (v) {
        Verdict.Unmetered -> Color(0xFF2E7D32)
        Verdict.Metered -> Color(0xFFC62828)
        Verdict.UserVerified -> Color(0xFF6A1B9A)
        Verdict.Unknown -> Color(0xFF616161)
    }
    val srcLabel = if (src == VerdictSource.User) " · مستخدم" else ""
    Surface(color = bg, shape = RoundedCornerShape(10.dp)) {
        Text("${v.name}$srcLabel", color = Color.White, fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun OverrideDialog(
    m: Measurement,
    onDismiss: () -> Unit,
    onConfirm: (Verdict, String) -> Unit
) {
    var chosen by remember { mutableStateOf(m.verdict) }
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تجاوز الحكم") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("القياس: ${m.candidate.label}", fontSize = 12.sp)
                Text("الحكم الحالي: ${m.verdict.name}", fontSize = 12.sp)
                Text("الحكم الجديد:", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Verdict.entries.forEach { v ->
                        FilterChip(
                            selected = chosen == v,
                            onClick = { chosen = v },
                            label = { Text(v.name, fontSize = 10.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = reason, onValueChange = { reason = it },
                    label = { Text("السبب") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(chosen, reason.ifBlank { "بدون سبب محدد" }) }) {
                Text("تطبيق")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SimulateSection(
    candidateUrl: String,
    methodology: Methodology,
    onSimulate: (Map<String, Long>, com.redteam.snitunnel.metergate.NetKind) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) {
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            Spacer(Modifier.width(6.dp))
            Text("لوحة المحاكاة (اختبار منطق التصنيف بدون شبكة)", fontWeight = FontWeight.SemiBold)
        }
        if (open) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "أدخل القيم الخامة للمنهجية ${methodology.name}، واضغط «محاكاة» لترى الحكم الذي يصدره الخوارزم دون أي استعلام للشبكة.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SyntheticInputFields(methodology, onSimulate)
            }
        }
    }
}

@Composable
private fun SyntheticInputFields(
    methodology: Methodology,
    onSimulate: (Map<String, Long>, com.redteam.snitunnel.metergate.NetKind) -> Unit
) {
    var netK by remember { mutableStateOf(com.redteam.snitunnel.metergate.NetKind.Cellular) }
    // الحقول حسب المنهجية
    val fields: List<String> = when (methodology) {
        Methodology.KERNEL_BYTES -> listOf("delta.mobile", "noise.mobile", "download.bytes")
        Methodology.REACHABILITY_ONLY -> listOf("http.code", "response.ms")
        Methodology.BILLING_MANUAL -> listOf("billing.before", "billing.after", "billing.delta")
    }
    val values = remember(methodology) {
        mutableStateMapOf<String, String>().apply { fields.forEach { put(it, "") } }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        fields.forEach { k ->
            OutlinedTextField(
                value = values[k] ?: "",
                onValueChange = { values[k] = it.filter { ch -> ch.isDigit() || ch == '-' } },
                label = { Text(k, fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("نوع الشبكة:", fontSize = 11.sp); Spacer(Modifier.width(6.dp))
            com.redteam.snitunnel.metergate.NetKind.entries.forEach { k ->
                FilterChip(
                    selected = netK == k,
                    onClick = { netK = k },
                    label = { Text(k.name, fontSize = 10.sp) }
                )
                Spacer(Modifier.width(4.dp))
            }
        }
        Button(onClick = {
            val raw = values.mapValues { (_, v) -> v.toLongOrNull() ?: 0L }
            onSimulate(raw, netK)
        }) {
            Icon(Icons.Outlined.Science, null); Spacer(Modifier.width(6.dp)); Text("محاكاة")
        }
    }
}

@Composable
private fun ConfigSection(initial: MeterConfig, onSave: (MeterConfig) -> Unit, onReset: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) {
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            Spacer(Modifier.width(6.dp))
            Text("الإعدادات", fontWeight = FontWeight.SemiBold)
        }
        if (open) {
            val edit = remember(initial) { mutableStateOf(initial) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LongField("flushSeconds", edit.value.flushSeconds.toLong()) {
                    edit.value = edit.value.copy(flushSeconds = it.toInt())
                }
                LongField("noiseWindowSeconds", edit.value.noiseWindowSeconds.toLong()) {
                    edit.value = edit.value.copy(noiseWindowSeconds = it.toInt())
                }
                LongField("noiseThresholdBytes", edit.value.noiseThresholdBytes) {
                    edit.value = edit.value.copy(noiseThresholdBytes = it)
                }
                LongField("unmeteredHighConfidenceBytes", edit.value.unmeteredHighConfidenceBytes) {
                    edit.value = edit.value.copy(unmeteredHighConfidenceBytes = it)
                }
                LongField("unmeteredLowConfidenceBytes", edit.value.unmeteredLowConfidenceBytes) {
                    edit.value = edit.value.copy(unmeteredLowConfidenceBytes = it)
                }
                LongField("meteredThresholdBytes", edit.value.meteredThresholdBytes) {
                    edit.value = edit.value.copy(meteredThresholdBytes = it)
                }
                LongField("retryOnceAfterSeconds", edit.value.retryOnceAfterSeconds.toLong()) {
                    edit.value = edit.value.copy(retryOnceAfterSeconds = it.toInt())
                }
                LongField("downloadTargetBytes", edit.value.downloadTargetBytes) {
                    edit.value = edit.value.copy(downloadTargetBytes = it)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onSave(edit.value) }) {
                        Icon(Icons.Outlined.Save, null); Spacer(Modifier.width(4.dp)); Text("حفظ")
                    }
                    OutlinedButton(onClick = {
                        onReset(); edit.value = MeterConfig.DEFAULT
                    }) {
                        Icon(Icons.Outlined.Restore, null); Spacer(Modifier.width(4.dp)); Text("استعادة الافتراضي")
                    }
                }
            }
        }
    }
}

@Composable
private fun LongField(label: String, value: Long, onChange: (Long) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { s ->
            text = s.filter { it.isDigit() }
            text.toLongOrNull()?.let(onChange)
        },
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun CountersSection(counters: Map<String, Long>) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) {
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            Spacer(Modifier.width(6.dp))
            Text("عدّادات حيّة", fontWeight = FontWeight.SemiBold)
        }
        if (open) {
            Column {
                counters.entries.sortedBy { it.key }.forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(k, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        Text(v.toString(), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportImportSection(onExport: () -> Unit, onImport: () -> Unit, onClear: () -> Unit) {
    Column {
        Text("التصدير والاستيراد", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onExport) {
                Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(4.dp))
                Text("نسخ كـJSON", fontSize = 11.sp)
            }
            OutlinedButton(onClick = onImport) {
                Icon(Icons.Outlined.ContentPaste, null); Spacer(Modifier.width(4.dp))
                Text("استيراد من الحافظة", fontSize = 11.sp)
            }
        }
    }
}
