package com.redteam.snitunnel.ui.screens.lab

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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

    LabScaffold("Cloudflare Hunter", onBack) {
        com.redteam.snitunnel.ui.components.WifiNamePrompt(netState)
        Text("الشبكة: ${netState.label}", style = MaterialTheme.typography.titleSmall)
        Text("بيدوّر على الشبكة الحالية بس، وبيبني على اللي نجح هنا قبل كده (جيرانه ونطاقه) بدل العشوائي. " +
            "بيفلتر بسرعة، وبعدين بيتأكد إن أحسن العناوين بتوصل لسيرفرك فعلاً، وبيختبر ثباتها 3 مرات.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CloudflareHunter.Mode.values().forEach { m ->
                FilterChip(mode == m, { if (!running) mode = m }, { Text(m.title) })
            }
        }
        Text(mode.desc + if (mode == CloudflareHunter.Mode.QUICK && !hasHistory) " — الشبكة دي جديدة، فهيبدأ بعينة متوازنة" else "",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
            if (running) { job?.cancel(); return@Button }
            job = scope.launch {
                try {
                    val r = CloudflareHunter.hunt(ctx, mode) { p -> main.post { progress = p } }
                    report = r
                    hits = r.hits
                } catch (_: kotlinx.coroutines.CancellationException) {
                    Toast.makeText(ctx, "اتوقف — اللي اتأكّد اتسجّل في الدفتر", Toast.LENGTH_SHORT).show()
                    hits = CloudflareHunter.saved(ctx)
                } finally { job = null }
            }
        }) {
            if (running) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text("${progress.stage} ${progress.done}/${progress.total} · إيقاف")
            } else { Icon(Icons.Filled.TravelExplore, null); Spacer(Modifier.width(6.dp)); Text("ابدأ الصيد") }
        }
        if (running && progress.total > 0) LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, Modifier.fillMaxWidth())

        report?.let { r ->
            SectionCard("ملخّص الشبكة", Icons.Filled.Insights,
                subtitle = "اتجرّب ${r.tried} عنوان على ${r.net}" + if (r.newNetwork) " · شبكة جديدة" else "") {
                r.ranges.take(8).forEach { st ->
                    Text(st.line, fontSize = 12.sp, color = when {
                        st.server > 0 -> BrandSuccess
                        st.tried >= 4 && st.answered == 0 -> BrandError
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    })
                }
            }
        }
        if (hits.isNotEmpty()) {
            SectionCard("أحسن العناوين", Icons.Filled.EmojiEvents, subtitle = "اضغط على عنوان لاستخدامه في سيرفر") {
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
                                    com.redteam.snitunnel.net.AddressProbe.Verdict.SERVER -> if (h.stable > 0) "سيرفرك رد ${h.stable}/3" else "سيرفرك رد"
                                    com.redteam.snitunnel.net.AddressProbe.Verdict.CF_ONLY -> "Cloudflare بس: ${h.reason}"
                                    com.redteam.snitunnel.net.AddressProbe.Verdict.DEAD -> "مقطوع: ${h.reason}"
                                    null -> "مصافحة بس"
                                },
                                h.colo.takeIf { it.isNotBlank() }, h.why.takeIf { it.isNotBlank() }
                            ).joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            if (h.mbps != null) Text(mbps(h.mbps), fontSize = 12.sp, color = BrandSuccess)
                            Text("${h.ms} ms", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider()
                }
                Hint("السرعة هنا سرعة Cloudflare من العنوان ده (مؤشر) — مش سرعة سيرفرك نفسه.")
            }
        } else if (!running) Hint("مفيش عناوين شغّالة متسجّلة على ${netState.label} لسه — ابدأ الصيد.")
        Spacer(Modifier.height(16.dp))
    }

    applyIp?.let { ip ->
        val servers = store.profiles.collectAsStateWithLifecycle().value.filter { it.protocol.isXray || it.protocol.usesProxy }
        AlertDialog(
            onDismissRequest = { applyIp = null },
            title = { Text("Use $ip") },
            text = {
                Column {
                    if (servers.isEmpty()) Text("لا توجد سيرفرات VLESS/Trojan أو SSH-Proxy.")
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
            confirmButton = { TextButton(onClick = { applyIp = null }) { Text("Close") } }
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

    LabScaffold("Speed Test", onBack, actions = {
        if (history.isNotEmpty()) IconButton(onClick = { SpeedLab.clear(ctx); history = emptyList() }) { Icon(Icons.Filled.DeleteSweep, "Clear") }
    }) {
        Text("يقيس الشبكة مباشرة وعبر النفق: زمن الاستجابة، والتذبذب (Jitter)، والطلبات الفاشلة، وسرعة التحميل. " +
            "إن لم تكن متصلاً يختبر النفق بالسيرفر النشط مؤقتاً.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(enabled = !running, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
            running = true
            scope.launch {
                SpeedLab.run(ctx, store.active) { s -> main.post { stage = s } }
                history = SpeedLab.history(ctx); running = false
            }
        }) {
            if (running) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("$stage…") }
            else { Icon(Icons.Filled.Speed, null); Spacer(Modifier.width(6.dp)); Text("Run speed test") }
        }
        history.firstOrNull()?.let { r ->
            Card(shape = RoundedCornerShape(6.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${r.net} · ${fmt.format(Date(r.at))}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("Direct", fontWeight = FontWeight.SemiBold)
                            Text(mbps(r.directMbps), style = MaterialTheme.typography.titleLarge)
                            Text("Ping ${r.directPing ?: "—"} ms · Jitter ${r.directJitter ?: "—"} ms", fontSize = 11.sp)
                            if (r.directFails > 0) Text("${r.directFails}/8 requests failed", fontSize = 11.sp, color = BrandWarn)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Tunnel${if (r.server.isNotBlank()) " · ${r.server}" else ""}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(mbps(r.tunnelMbps), style = MaterialTheme.typography.titleLarge, color = BrandPrimary)
                            Text("Ping ${r.tunnelPing ?: "—"} ms", fontSize = 11.sp)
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
            SectionCard("History", Icons.Filled.ShowChart, subtitle = "رمادي = مباشر · بنفسجي = عبر النفق") {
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
                Text("أعلى قيمة: ${mbps(maxV)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                history.take(12).forEach { r ->
                    Text("${fmt.format(Date(r.at))} · ${r.net} — ${mbps(r.directMbps)} / ${mbps(r.tunnelMbps)}", fontSize = 11.sp)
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

    LabScaffold("Tournament", onBack) {
        Text("يختبر السيرفرات المختارة واحداً تلو الآخر بتحميل حقيقي، ثم يرتّبها. النتائج تُضاف إلى ذاكرة الشبكة الحالية.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionCard("Servers", Icons.Filled.Dns, subtitle = "${selected.size} selected · ~${selected.size * 20}s") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                Text("Testing ${all.firstOrNull { it.id == current }?.name ?: ""}…", maxLines = 1) }
            else { Icon(Icons.Filled.EmojiEvents, null); Spacer(Modifier.width(6.dp)); Text("Start tournament") }
        }

        val rows: List<Pair<ServerProfile, TestResult?>> = ranking?.map { it.profile to it.result }
            ?: all.filter { it.id in results.keys }.map { it to results[it.id] }
        rows.forEachIndexed { i, (p, r) ->
            Card(shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (ranking != null && r?.ok == true) "#${i + 1}" else "", modifier = Modifier.width(34.dp), fontWeight = FontWeight.Bold,
                        color = if (i == 0 && ranking != null) BrandWarn else MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(p.protocol.label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    when {
                        current == p.id -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        r == null -> Text("waiting", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        r.ok -> Column(horizontalAlignment = Alignment.End) {
                            Text(mbps(r.mbps), color = BrandSuccess, fontSize = 13.sp)
                            Text("${r.latencyMs} ms", fontSize = 11.sp)
                        }
                        else -> Text("Failed", color = BrandError, fontSize = 12.sp)
                    }
                }
            }
        }
        ranking?.firstOrNull()?.takeIf { it.result?.ok == true }?.let { w ->
            Button(onClick = { store.setActive(w.profile.id); Toast.makeText(ctx, "Active: ${w.profile.name}", Toast.LENGTH_SHORT).show() },
                modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Check, null); Spacer(Modifier.width(6.dp)); Text("Use winner: ${w.profile.name}")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
