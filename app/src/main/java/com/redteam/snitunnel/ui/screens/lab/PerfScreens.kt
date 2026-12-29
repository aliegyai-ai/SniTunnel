package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.CloudflareHunter
import com.redteam.snitunnel.net.SpeedLab
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.net.Tournament
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandPrimary
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun mbps(v: Double?) = v?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "—"

/** 2.87: شرح التبويبات الثلاثة (ورا ⓘ) */
private const val SPEED_INFO = "سرعة الشبكة: زمن الاستجابة والتذبذب (Jitter) والطلبات الفاشلة وسرعة التحميل، مباشرةً وعبر النفق. إن لم تكن متصلاً يختبر النفق بالخادم النشط مؤقتاً.\n\n" +
    "ترتيب الخوادم: يختبر الخوادم المختارة واحداً بعد الآخر بتحميل حقيقي ثم يرتّبها. النتائج تُضاف إلى ذاكرة الشبكة الحالية.\n\n" +
    "المحرّكات: يقارن المحرّكات على هذه الشبكة: زمن فتح النفق والاستجابة والسرعة ووقت المعالج لكل ميغابايت والذاكرة والبطارية التقريبية — لمعرفة هل يستحق AmneziaWG محرّكاً بـ Rust.\n\n" +
    "• حين يبطؤ الاتصال ولا تعرف السبب.\n\n• لاختيار أسرع طريقة على شبكة جديدة."

// ───────────────────────── Cloudflare Hunter ─────────────────────────

@Composable
fun HunterScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    val netState = com.redteam.snitunnel.ui.components.rememberNetState()
    var hits by remember(netState.key) { mutableStateOf(CloudflareHunter.saved(ctx)) }
    var report by remember(netState.key) { mutableStateOf<CloudflareHunter.Report?>(null) }
    var job by com.redteam.snitunnel.ui.components.rememberKept<kotlinx.coroutines.Job?>("PerfHunter.job") { null }
    var progress by com.redteam.snitunnel.ui.components.rememberKept("PerfHunter.progress") { CloudflareHunter.Progress(0, 0, "") }
    val hasHistory = remember(netState.key, hits) { hits.isNotEmpty() }
    var mode by remember(netState.key) { mutableStateOf(if (hasHistory) CloudflareHunter.Mode.QUICK else CloudflareHunter.Mode.NORMAL) }
    var applyIp by com.redteam.snitunnel.ui.components.rememberKept<String?>("PerfHunter.applyIp") { null }
    val running = job != null

    LabScaffold("مستكشف Cloudflare", onBack, info = "يبحث على الشبكة الحالية فقط، ويبني على ما نجح هنا من قبل (جيرانه ونطاقه) بدل العشوائي. يرشّح بسرعة، ثم يتأكد أن أفضل العناوين تصل إلى خادمك فعلاً، ويختبر ثباتها 3 مرات.") {
        Text("الشبكة: ${netState.label}", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CloudflareHunter.Mode.values().forEach { m ->
                FilterChip(mode == m, { if (!running) mode = m }, { Text(m.title) })
            }
        }
        Text(mode.desc + if (mode == CloudflareHunter.Mode.QUICK && !hasHistory) " — هذه الشبكة جديدة، لذا سيبدأ بعيّنة متوازنة" else "",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
            if (running) { job?.cancel(); return@Button }
            job = scope.launch {
                try {
                    val r = CloudflareHunter.hunt(ctx, mode) { p -> main.post { progress = p } }
                    report = r
                    hits = r.hits
                } catch (_: kotlinx.coroutines.CancellationException) {
                    Toast.makeText(ctx, "توقّف — سُجّل في الدفتر ما تأكّد منه", Toast.LENGTH_SHORT).show()
                    hits = CloudflareHunter.saved(ctx)
                } finally { job = null }
            }
        }) {
            if (running) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text("${progress.stage} ${progress.done}/${progress.total} · إيقاف")
            } else { Icon(Icons.Outlined.TravelExplore, null); Spacer(Modifier.width(6.dp)); Text("ابدأ الاستكشاف") }
        }
        if (running && progress.total > 0) LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, Modifier.fillMaxWidth())

        report?.let { r ->
            SectionCard("ملخّص الشبكة", Icons.Outlined.Insights,
                subtitle = "جُرِّب ${r.tried} عنوان على ${r.net}" + if (r.newNetwork) " · شبكة جديدة" else "") {
                r.ranges.take(8).forEach { st ->
                    Text(st.line, fontSize = 13.sp, color = when {
                        st.server > 0 -> BrandSuccess
                        st.tried >= 4 && st.answered == 0 -> BrandError
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    })
                }
            }
        }
        if (hits.isNotEmpty()) {
            SectionCard("أفضل العناوين", Icons.Outlined.EmojiEvents, subtitle = "اضغط على عنوان لاستخدامه في خادم") {
                hits.take(20).forEachIndexed { i, h ->
                    val color = when (h.verdict) {
                        com.redteam.snitunnel.net.AddressProbe.Verdict.SERVER -> BrandSuccess
                        com.redteam.snitunnel.net.AddressProbe.Verdict.CF_ONLY -> BrandWarn
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(Modifier.fillMaxWidth().clickable { applyIp = h.ip }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", modifier = Modifier.width(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text(h.ip, fontWeight = if (i < 3) FontWeight.SemiBold else FontWeight.Normal, color = color)
                            Text(listOfNotNull(
                                when (h.verdict) {
                                    com.redteam.snitunnel.net.AddressProbe.Verdict.SERVER -> if (h.stable > 0) "خادمك رد ${h.stable}/3" else "خادمك رد"
                                    com.redteam.snitunnel.net.AddressProbe.Verdict.CF_ONLY -> "Cloudflare فقط: ${h.reason}"
                                    com.redteam.snitunnel.net.AddressProbe.Verdict.DEAD -> "مقطوع: ${h.reason}"
                                    null -> "مصافحة فقط"
                                },
                                h.colo.takeIf { it.isNotBlank() }, h.why.takeIf { it.isNotBlank() }
                            ).joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            if (h.mbps != null) Text(mbps(h.mbps), fontSize = 13.sp, color = BrandSuccess)
                            Text("\u2066${h.ms} ms\u2069", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider()
                }
                Hint("السرعة هنا هي سرعة Cloudflare من هذا العنوان (مؤشر) — وليست سرعة خادمك نفسه.")
            }
        } else if (!running) Hint("لا توجد عناوين عاملة مسجّلة على ${netState.label} بعد — ابدأ الاستكشاف.")
        Spacer(Modifier.height(16.dp))
    }

    applyIp?.let { ip ->
        val servers = store.profiles.collectAsStateWithLifecycle().value.filter { it.protocol.isXray || it.protocol.usesProxy }
        AlertDialog(
            onDismissRequest = { applyIp = null },
            title = { Text("استخدام $ip") },
            text = {
                Column {
                    if (servers.isEmpty()) Text("لا توجد خوادم VLESS/Trojan أو SSH-Proxy.")
                    servers.forEach { s ->
                        Text(s.name, Modifier.fillMaxWidth().clickable {
                            store.upsert(if (s.protocol.isXray) s.copy(vServer = ip)
                                else s.copy(plProxy = "$ip:${s.plProxy.substringAfterLast(':', "80")}"))
                            Toast.makeText(ctx, "$ip → ${s.name}", Toast.LENGTH_SHORT).show()
                            applyIp = null
                        }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { applyIp = null }) { Text("إغلاق") } }
        )
    }
}

// ───────────────────────── Speed Test ─────────────────────────

@Composable
fun SpeedScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var history by com.redteam.snitunnel.ui.components.rememberKept("Speed.history") { SpeedLab.history(ctx) }
    var running by com.redteam.snitunnel.ui.components.rememberKept("Speed.running") { false }
    var stage by com.redteam.snitunnel.ui.components.rememberKept("Speed.stage") { "" }
    val fmt = remember { SimpleDateFormat("d MMM HH:mm", Locale.US) }

    LabScaffold("اختبار السرعة", onBack, info = SPEED_INFO, actions = {
        if (history.isNotEmpty()) IconButton(onClick = { SpeedLab.clear(ctx); history = emptyList() }) { Icon(Icons.Outlined.DeleteSweep, "مسح") }
    }) {
        Button(enabled = !running, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
            running = true
            scope.launch {
                SpeedLab.run(ctx, store.active) { s -> main.post { stage = s } }
                history = SpeedLab.history(ctx); running = false
            }
        }) {
            if (running) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("$stage…") }
            else { Icon(Icons.Outlined.Speed, null); Spacer(Modifier.width(6.dp)); Text("تشغيل اختبار السرعة") }
        }
        history.firstOrNull()?.let { r ->
            Card(shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${r.net} · ${fmt.format(Date(r.at))}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("مباشر", fontWeight = FontWeight.SemiBold)
                            Text(mbps(r.directMbps), style = MaterialTheme.typography.titleLarge)
                            // 2.99.70 (#138): نصوص فصحى بدل الإنجليزي
                            Text("زمن الاستجابة ${r.directPing ?: "—"} ms · تذبذب ${r.directJitter ?: "—"} ms", fontSize = 13.sp)
                            if (r.directFails > 0) Text("فشل ${r.directFails} من 8 طلبات", fontSize = 13.sp, color = BrandWarn)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("عبر النفق${if (r.server.isNotBlank()) " · ${r.server}" else ""}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(mbps(r.tunnelMbps), style = MaterialTheme.typography.titleLarge, color = BrandPrimary)
                            Text("زمن الاستجابة ${r.tunnelPing ?: "—"} ms", fontSize = 13.sp)
                        }
                    }
                    if (r.directMbps != null && r.tunnelMbps != null && r.directMbps > 0) {
                        val pct = (r.tunnelMbps / r.directMbps * 100).toInt()
                        Text("النفق يعطيك $pct% من سرعة الشبكة المباشرة.", fontSize = 13.sp,
                            color = if (pct >= 70) BrandSuccess else if (pct >= 40) BrandWarn else BrandError)
                    }
                }
            }
        }
        if (history.size > 1) {
            SectionCard("السجل التاريخي", Icons.Outlined.ShowChart, subtitle = "رمادي = مباشر · زيتوني = عبر النفق") {
                val items = history.take(12).reversed()
                val maxV = (items.flatMap { listOfNotNull(it.directMbps, it.tunnelMbps) }.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
                val grey = MaterialTheme.colorScheme.outline
                Canvas(Modifier.fillMaxWidth().height(140.dp)) {
                    val slot = size.width / items.size
                    val bw = slot * 0.32f
                    items.forEachIndexed { i, r ->
                        val x = i * slot + slot * 0.15f
                        r.directMbps?.let { v -> val h = (v / maxV * size.height).toFloat()
                            drawRoundRect(grey, Offset(x, size.height - h), Size(bw, h), CornerRadius(4f)) }
                        r.tunnelMbps?.let { v -> val h = (v / maxV * size.height).toFloat()
                            drawRoundRect(BrandPrimary, Offset(x + bw + 3f, size.height - h), Size(bw, h), CornerRadius(4f)) }
                    }
                }
                Text("أعلى قيمة: ${mbps(maxV)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                history.take(12).forEach { r ->
                    Text("${fmt.format(Date(r.at))} · ${r.net} — ${mbps(r.directMbps)} / ${mbps(r.tunnelMbps)}", fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

// ───────────────────────── Tournament ─────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TournamentScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all = store.profiles.collectAsStateWithLifecycle().value.filter { it.protocol.implemented }
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var selected by com.redteam.snitunnel.ui.components.rememberKept("Tournament.selected") { all.map { it.id }.toSet() }
    var results by com.redteam.snitunnel.ui.components.rememberKept("Tournament.results") { mapOf<String, TestResult?>() }
    var current by com.redteam.snitunnel.ui.components.rememberKept<String?>("Tournament.current") { null }
    var ranking by com.redteam.snitunnel.ui.components.rememberKept<List<Tournament.Entry>?>("Tournament.ranking") { null }
    val running = current != null || (results.isNotEmpty() && ranking == null)

    LabScaffold("البطولة", onBack, info = SPEED_INFO) {
        SectionCard("الخوادم", Icons.Outlined.Dns, subtitle = "${selected.size} مختارة · حوالي ${selected.size * 20} ثانية") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                all.forEach { p ->
                    FilterChip(selected = p.id in selected, enabled = !running, onClick = {
                        selected = if (p.id in selected) selected - p.id else selected + p.id
                    }, label = { Text(p.name, maxLines = 1) })
                }
            }
        }
        Button(enabled = !running && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
            results = selected.associateWith { null }; ranking = null
            scope.launch {
                val list = all.filter { it.id in selected }
                ranking = Tournament.run(ctx, list) { p, r -> main.post { current = if (r == null) p.id else null; if (r != null) results = results + (p.id to r) } }
                current = null
            }
        }) {
            if (running) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text("جارٍ اختبار ${all.firstOrNull { it.id == current }?.name ?: ""}…", maxLines = 1) }
            else { Icon(Icons.Outlined.EmojiEvents, null); Spacer(Modifier.width(6.dp)); Text("بدء البطولة") }
        }

        val rows: List<Pair<ServerProfile, TestResult?>> = ranking?.map { it.profile to it.result }
            ?: all.filter { it.id in results.keys }.map { it to results[it.id] }
        rows.forEachIndexed { i, (p, r) ->
            Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (ranking != null && r?.ok == true) "#${i + 1}" else "", modifier = Modifier.width(34.dp), fontWeight = FontWeight.Bold,
                        color = if (i == 0 && ranking != null) BrandWarn else MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(p.protocol.label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    when {
                        current == p.id -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        r == null -> Text("في الانتظار", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        r.ok -> Column(horizontalAlignment = Alignment.End) {
                            Text(mbps(r.mbps), color = BrandSuccess, fontSize = 13.sp)
                            Text("\u2066${r.latencyMs} ms\u2069", fontSize = 13.sp)
                        }
                        else -> Text("فشل", color = BrandError, fontSize = 13.sp)
                    }
                }
            }
        }
        ranking?.firstOrNull()?.takeIf { it.result?.ok == true }?.let { w ->
            Button(onClick = { store.setActive(w.profile.id); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx); Toast.makeText(ctx, "النشط الآن: ${w.profile.name}", Toast.LENGTH_SHORT).show() },
                modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Check, null); Spacer(Modifier.width(6.dp)); Text("استخدم الفائز: ${w.profile.name}")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

// ───────────────────────── 2.85: قياس المحرّكات (المرحلة 0 من خطة Rust) ─────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EngineBenchScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all = store.profiles.collectAsStateWithLifecycle().value.filter { it.protocol.implemented }
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val hunt by com.redteam.snitunnel.net.ConnectionHunter.state.collectAsStateWithLifecycle()
    val vpn by com.redteam.snitunnel.VpnStateHolder.status.collectAsStateWithLifecycle()
    var selected by com.redteam.snitunnel.ui.components.rememberKept("Bench.selected") {
        val awg = all.firstOrNull { it.protocol.isAwg }; val hy = all.firstOrNull { it.protocol.isHysteria }
        listOfNotNull(awg?.id, hy?.id).toSet()
    }
    var rounds by com.redteam.snitunnel.ui.components.rememberKept("Bench.rounds") { 2 }
    var size by com.redteam.snitunnel.ui.components.rememberKept("Bench.mb") { 10 }
    var stepLine by com.redteam.snitunnel.ui.components.rememberKept("Bench.step") { "" }
    var running by com.redteam.snitunnel.ui.components.rememberKept("Bench.running") { false }
    var history by com.redteam.snitunnel.ui.components.rememberKept("Bench.history") { com.redteam.snitunnel.net.EngineBench.history(ctx) }
    val hunting = hunt.running

    LabScaffold("قياس المحرّكات", onBack, info = SPEED_INFO) {
        if (hunting) Text("مستكشف المسارات يعمل الآن — أوقفه أولاً حتى لا تختلط تجاربه بالقياس.", fontSize = 13.sp, color = BrandWarn)
        else if (vpn == com.redteam.snitunnel.VpnStatus.CONNECTED)
            Text("للدقة: افصل الـ VPN أثناء القياس (حركة التطبيقات الأخرى تشارك الخط).", fontSize = 13.sp, color = BrandWarn)
        SectionCard("الطرق", Icons.Outlined.Dns, subtitle = "${selected.size} مختارة") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                all.forEach { p ->
                    FilterChip(selected = p.id in selected, enabled = !running, onClick = {
                        selected = if (p.id in selected) selected - p.id else selected + p.id
                    }, label = { Text("${p.name} · ${p.protocol.label}", maxLines = 1) })
                }
            }
        }
        SectionCard("الإعدادات", Icons.Outlined.Tune) {
            Text("عدد الجولات", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3).forEach { n -> FilterChip(selected = rounds == n, enabled = !running, onClick = { rounds = n }, label = { Text("$n") }) }
            }
            Text("التحميل لكل تجربة", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 10, 25).forEach { n -> FilterChip(selected = size == n, enabled = !running, onClick = { size = n }, label = { Text("$n ميغابايت") }) }
            }
            Text("الاستهلاك حتى ${com.redteam.snitunnel.net.EngineBench.estimateMb(selected.size, rounds, size)} ميغابايت تقريباً " +
                "(كل تحميل يتوقف بعد 10 ثوانٍ).", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(enabled = !running && !hunting && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
            running = true; stepLine = "جارٍ البدء…"
            scope.launch {
                val list = all.filter { it.id in selected }
                val r = runCatching { com.redteam.snitunnel.net.EngineBench.run(ctx, list, rounds, size) { s -> main.post { stepLine = s } } }.getOrNull()
                main.post {
                    running = false
                    stepLine = if (r == null) "لم يكتمل القياس" else ""
                    history = com.redteam.snitunnel.net.EngineBench.history(ctx)
                }
            }
        }) {
            if (running) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(stepLine, maxLines = 1) }
            else { Icon(Icons.Outlined.Speed, null); Spacer(Modifier.width(6.dp)); Text("ابدأ القياس") }
        }
        if (!running && stepLine.isNotBlank()) Text(stepLine, fontSize = 13.sp, color = BrandError)

        history.forEachIndexed { i, rep ->
            SectionCard(if (i == 0) "آخر قياس" else "قياس سابق", Icons.Outlined.Assessment,
                subtitle = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(rep.at)) + " · " + rep.net,
                collapsible = true, initiallyExpanded = i == 0) {
                Text("المباشر من غير نفق: ${mbps(rep.directMbps)}" + (if (rep.charging) " · الشاحن متصل (لا قياس للبطارية)" else ""),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                rep.rows.forEach { w ->
                    Text(com.redteam.snitunnel.net.EngineBench.rowLine(w), fontSize = 13.sp,
                        color = if (w.ok > 0) MaterialTheme.colorScheme.onSurface else BrandError)
                }
                Text(rep.verdict, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = BrandSuccess)
                OutlinedButton(onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(com.redteam.snitunnel.net.EngineBench.text(rep)))
                    Toast.makeText(ctx, "نُسخت النتيجة", Toast.LENGTH_SHORT).show()
                }) { Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("نسخ النتيجة") }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
