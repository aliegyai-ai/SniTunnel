package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §6, Ali's reply §4-§8) — شاشة بوابة المعايرة.
// الدخول: Lab → «بوابة المعايرة (Meter)». مخفية لو meter_gate.visible=false.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PREFS_NAME = "metergate"
private const val KEY_FREE_URLS = "free_urls"

private fun prefs(ctx: Context): SharedPreferences =
    ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

private fun loadFreeUrls(ctx: Context): String =
    prefs(ctx).getString(KEY_FREE_URLS, null) ?: CalibrationRunner.DEFAULT_FREE_URLS.joinToString("\n")

private fun saveFreeUrls(ctx: Context, text: String) {
    prefs(ctx).edit().putString(KEY_FREE_URLS, text).apply()
}

private fun parseUrls(text: String): List<String> =
    text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalibrationScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var phase: CalibrationPhase by remember { mutableStateOf(CalibrationPhase.Idle) }
    var running by remember { mutableStateOf(false) }
    var savedFile by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var freeUrlsText by rememberSaveable { mutableStateOf(loadFreeUrls(ctx)) }

    val meterEnabled = remember { Features.meterEnabled(ctx) }

    DisposableEffect(Unit) {
        onDispose { job?.cancel() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("بوابة المعايرة (Meter)") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "تجربة لمرة واحدة تقيس ما إذا كانت TrafficStats تعكس باقة المشغل أم تحسب كل شيء. " +
                "أغلق شبكة الواي فاي، فعّل بيانات فودافون، أغلق أي VPN، وابتعد عن الاستخدام أثناء القياس.",
                fontSize = 14.sp
            )

            if (!meterEnabled) {
                Text(
                    "ملاحظة: meter.enabled=false (الوضع الصحيح للمرحلة 0.0). الشاشة تجري القياس فقط — لا تكتب في Meter الحقيقي.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Divider()

            // قايمة URLs للمرجع المجاني — قابلة للتعديل والحفظ
            FreeUrlsEditor(
                text = freeUrlsText,
                enabled = !running,
                onChange = {
                    freeUrlsText = it
                    saveFreeUrls(ctx, it)
                },
                onReset = {
                    val def = CalibrationRunner.DEFAULT_FREE_URLS.joinToString("\n")
                    freeUrlsText = def
                    saveFreeUrls(ctx, def)
                }
            )

            Divider()

            PhaseCard(phase)

            val done = phase as? CalibrationPhase.Done
            if (done != null) {
                ResultCard(done.result)
                Spacer(Modifier.height(4.dp))
                SaveAndCopyRow(
                    ctx = ctx,
                    result = done.result,
                    savedPath = savedFile,
                    onSaved = { savedFile = it }
                )
                if (done.result.verdict == Verdict.FAIL) {
                    Text(
                        "FAIL = TrafficStats يحسب الحركة غير المحتسبة. تصميم Meter يحتاج إعادة نظر قبل المرحلة 1a — سجّل #148 في problems.md قبل الاستمرار.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (running) return@Button
                        running = true
                        savedFile = null
                        val urls = parseUrls(freeUrlsText)
                        if (urls.isEmpty()) {
                            running = false
                            return@Button
                        }
                        job = scope.launch {
                            val runner = defaultRunner(ctx, urls) { newPhase ->
                                // onPhase بيتندار من coroutine تاني — الـstate update لازم على main
                                scope.launch { phase = newPhase }
                            }
                            withContext(Dispatchers.IO) { runner.run() }
                            running = false
                        }
                    },
                    enabled = !running
                ) {
                    Icon(if (phase is CalibrationPhase.Done) Icons.Outlined.Replay else Icons.Outlined.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(when {
                        running -> "جاري القياس..."
                        phase is CalibrationPhase.Done -> "عاود المعايرة"
                        else -> "ابدأ المعايرة"
                    })
                }
            }
        }
    }
}

@Composable
private fun PhaseCard(p: CalibrationPhase) {
    val title: String
    val subtitle: String
    val showBar: Boolean

    when (p) {
        CalibrationPhase.Idle -> { title = "في انتظار البدء"; subtitle = "اضغط «ابدأ المعايرة»"; showBar = false }
        CalibrationPhase.ValidatingNet -> { title = "التحقق من الشبكة..."; subtitle = ""; showBar = true }
        is CalibrationPhase.MeasuringNoise -> {
            title = "قياس الضوضاء (${p.remainingSec} ثانية)"
            subtitle = "انتظر، دع الهاتف ساكناً — أغلق التطبيقات إن كانت مفتوحة."
            showBar = true
        }
        is CalibrationPhase.FreeRef -> {
            title = "اختبار المرجع المجاني"
            subtitle = "web.vodafone.com.eg · ${fmtKB(p.bytes)} / ~1.1MB"
            showBar = true
        }
        is CalibrationPhase.MeteredRef -> {
            title = "اختبار المرجع المحتسب"
            subtitle = "example.com${if (p.fallbackActive) " (via ${CalibrationRunner.METERED_REF_FALLBACK_IP})" else ""} · ${fmtKB(p.bytes)}"
            showBar = true
        }
        CalibrationPhase.Settling -> { title = "استقرار العدّاد (8 ثواني)"; subtitle = "ثبات meter flush قبل القراءة الثانية."; showBar = true }
        is CalibrationPhase.Done -> { title = "النتيجة"; subtitle = verdictLabel(p.result.verdict); showBar = false }
    }

    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (showBar) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ResultCard(r: CalibrationResult) {
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("الحكم: ${verdictLabel(r.verdict)}", fontWeight = FontWeight.Bold,
                color = when (r.verdict) {
                    Verdict.PASS -> MaterialTheme.colorScheme.primary
                    Verdict.INCONCLUSIVE_FREE_PASS -> MaterialTheme.colorScheme.tertiary
                    Verdict.FAIL, Verdict.ERROR -> MaterialTheme.colorScheme.error
                })
            Spacer(Modifier.height(4.dp))
            Row2("الضوضاء (noise)", fmtKB(r.noiseBytes))
            Row2("الحد (threshold)", fmtKB(r.thresholdBytes))
            Row2("فرق المرجع المجاني", r.freeDeltaBytes?.let { fmtKB(it) } ?: "—")
            Row2("فرق المرجع المحتسب", when {
                r.meteredRefSkipped -> "skipped (الاتصال فشل)"
                r.meteredDeltaBytes == null -> "—"
                else -> fmtKB(r.meteredDeltaBytes)
            })
            r.freeUrlUsed?.let {
                Row2("الرابط الذي نجح", it)
            }
            r.freeDownloadError?.let {
                Spacer(Modifier.height(2.dp))
                Text("تفاصيل فشل المرجع المجاني:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            r.meteredDownloadError?.let {
                Spacer(Modifier.height(2.dp))
                Text("تفاصيل فشل المرجع المحتسب:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            r.error?.let {
                Spacer(Modifier.height(4.dp))
                Text("خطأ: ${errorLabel(it)}", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
            Text("time: ${r.timestampIso}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SaveAndCopyRow(
    ctx: Context,
    result: CalibrationResult,
    savedPath: String?,
    onSaved: (String) -> Unit
) {
    val json = remember(result) { PlanProfileWriter.build(result) }
    val canSave = result.okForGate
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("planprofile", json))
        }) {
            Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("Copy JSON")
        }
        if (canSave) {
            Button(onClick = {
                val f = PlanProfileWriter.write(ctx, result)
                onSaved(f.absolutePath)
            }) {
                Icon(Icons.Outlined.Save, null); Spacer(Modifier.width(6.dp)); Text("احفظ في planprofiles/")
            }
        }
    }
    if (savedPath != null) {
        Text("حُفظ في: $savedPath", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Row2(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

private fun verdictLabel(v: Verdict): String = when (v) {
    Verdict.PASS -> "PASS — المرجع المجاني مجاني والمرجع المحتسب محتسب ✅"
    Verdict.INCONCLUSIVE_FREE_PASS -> "INCONCLUSIVE — المرجع المجاني مرّ، والمحتسب لم يتأكد (نستمر إلى 1a مع ملاحظة)"
    Verdict.FAIL -> "FAIL — TrafficStats يحسب كل شيء، تصميم Meter يحتاج إعادة نظر ⛔"
    Verdict.ERROR -> "ERROR — البوابة لم تستطع العمل"
}

private fun errorLabel(e: CalibrationError): String = when (e) {
    CalibrationError.NotCellular -> "الاتصال ليس خلوياً (واي فاي أو VPN)"
    CalibrationError.CounterUnavailable -> "TrafficStats غير متاح على هذا الجهاز"
    CalibrationError.CounterReset -> "العدّاد أُعيد تعيينه (reset/rollover)"
    CalibrationError.NotOnMobile -> "الحركة تمرّ من واجهة أخرى، لا من الخلوي"
    CalibrationError.DeviceBusy -> "الهاتف غير ساكن — أغلق التطبيقات الخلفية"
    CalibrationError.DownloadFailed -> "فشل تنزيل المرجع المجاني"
    CalibrationError.Inconclusive -> "النتيجة غير حاسمة"
}

private fun fmtKB(n: Long): String = when {
    n < 1024 -> "${n} B"
    n < 1024 * 1024 -> "${n / 1024} KB"
    else -> "%.2f MB".format(n / 1024.0 / 1024.0)
}

/** الـfactory الافتراضي — اختيار الـfallback DNS للـIP بتاع Cloudflare/example.com. */
private fun defaultRunner(ctx: Context, freeUrls: List<String>, onPhase: (CalibrationPhase) -> Unit): CalibrationRunner {
    val primary = OkHttpDownloader()
    val fallback = OkHttpDownloader(
        dnsMap = mapOf("example.com" to CalibrationRunner.METERED_REF_FALLBACK_IP)
    )
    return CalibrationRunner(
        counters = TrafficCounters,
        netKind = AndroidNetworkKind(ctx),
        freeDownloader = primary,
        meteredPrimary = primary,
        meteredFallback = fallback,
        freeUrls = freeUrls,
        onPhase = onPhase
    )
}

@Composable
private fun FreeUrlsEditor(
    text: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
    onReset: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("روابط المرجع المجاني", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = onReset, enabled = enabled) {
                Icon(Icons.Outlined.Restore, null); Spacer(Modifier.width(4.dp)); Text("القيم الافتراضية")
            }
        }
        Text(
            "سطر لكل رابط. سيُجرَّب بالترتيب حتى ينجح أحدها في إرجاع البايتات. الأسطر الفارغة والأسطر التي تبدأ بـ# تُتجاهل.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = text,
            onValueChange = onChange,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 10,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            label = { Text("URLs") }
        )
    }
}

