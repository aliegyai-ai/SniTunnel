package com.redteam.snitunnel.ui.screens.workshop

import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.PayloadLab
import com.redteam.snitunnel.net.payload.EngineResult
import com.redteam.snitunnel.net.payload.Intruder
import com.redteam.snitunnel.net.payload.Outcome
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.SectionCard
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val CUSTOM = "custom"

/** أنسب قايمة جاهزة لمكان حسب قيمته الأصلية */
private fun guessList(original: String): String {
    val o = original.trim()
    return when {
        o.isEmpty() -> "extra"
        o.uppercase() in Intruder.LISTS.first { it.id == "methods" }.values -> "methods"
        o.startsWith("/") -> "paths"
        o.startsWith("HTTP/") || o == "[protocol]" -> "proto"
        o.equals("host", true) -> "hostcase"
        o.equals("websocket", true) -> "upgrade"
        o.equals("upgrade", true) || o.equals("keep-alive", true) -> "connection"
        o == "[ua]" || o.contains("Mozilla") -> "ua"
        o in setOf("[crlf]", "[lf]", "[lfcr]") -> "eol"
        o.startsWith("[split") || o.startsWith("[delay") || o.contains("_split") -> "split"
        else -> CUSTOM
    }
}

private class HitRow(val attempt: Intruder.Attempt, val result: EngineResult)

@Composable
internal fun IntruderTab(p: ServerProfile, basePayload: String, onUse: (String, EngineResult?) -> Unit) {
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var tpl by com.redteam.snitunnel.ui.components.rememberKept("Intruder.${p.id}.tpl") { TextFieldValue(basePayload) }
    val (parsed, parseErr) = remember(tpl.text) { Intruder.parse(tpl.text) }
    // اختيار القايمة لكل مكان (بيتحفظ بالترتيب)، والقيم المخصّصة
    val choice = remember { mutableStateListOf<String>() }
    val custom = remember { mutableStateListOf<String>() }
    LaunchedEffect(parsed?.positions?.size) {
        val n = parsed?.positions?.size ?: 0
        while (choice.size < n) { choice += guessList(parsed!!.positions[choice.size].original); custom += "" }
        while (choice.size > n) { choice.removeAt(choice.lastIndex); custom.removeAt(custom.lastIndex) }
    }
    var mode by com.redteam.snitunnel.ui.components.rememberKept("Intruder.${p.id}.mode") { Intruder.Mode.SNIPER }
    var concurrency by com.redteam.snitunnel.ui.components.rememberKept("Intruder.${p.id}.concurrency") { 2 }
    val results = remember { mutableStateListOf<HitRow>() }
    var job by com.redteam.snitunnel.ui.components.rememberKept<Job?>("Intruder.${p.id}.job") { null }
    var total by com.redteam.snitunnel.ui.components.rememberKept("Intruder.${p.id}.total") { 0 }
    val running = job?.isActive == true

    fun listsNow(): List<List<String>> = parsed?.positions?.indices?.map { i ->
        val c = choice.getOrNull(i) ?: CUSTOM
        if (c == CUSTOM) Intruder.parseCustom(custom.getOrNull(i).orEmpty()).ifEmpty { listOf(parsed.positions[i].original) }
        else Intruder.LISTS.first { it.id == c }.values
    }.orEmpty()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {

        SectionCard("القالب", Icons.Outlined.Edit, subtitle = "حدّد جزءاً من الحمولة واضغط «علّم» — ستجرّب الورشة قيماً مختلفة مكانه") {
            PayloadEditor(tpl, { tpl = it }, label = "الحمولة بالعلامات §")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    val s = tpl.selection
                    val n = Intruder.wrap(tpl.text, s.min, s.max)
                    tpl = TextFieldValue(n, TextRange(s.max + 2))
                }, enabled = !running) { Icon(Icons.Outlined.Bookmark, null); Spacer(Modifier.width(4.dp)); Text("علّم §") }
                OutlinedButton(onClick = { tpl = TextFieldValue(Intruder.strip(tpl.text)) }, enabled = !running) { Text("أزل العلامات") }
                TextButton(onClick = { tpl = TextFieldValue(basePayload) }, enabled = !running) { Text("من «إعادة إرسال»") }
            }
            parseErr?.let { Text(it, fontSize = 13.sp, color = if (tpl.text.contains('§')) BAD else MaterialTheme.colorScheme.onSurfaceVariant) }
        }

        if (parsed != null) {
            SectionCard("القيم", Icons.Outlined.List, subtitle = "${parsed.positions.size} مكان") {
                parsed.positions.forEachIndexed { i, pos ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("§${i + 1}: «${pos.original.ifEmpty { "(فارغ)" }}»", fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        ListPicker(choice.getOrNull(i) ?: CUSTOM) { if (i < choice.size) choice[i] = it }
                        if (choice.getOrNull(i) == CUSTOM) OutlinedTextField(custom.getOrNull(i).orEmpty(), { if (i < custom.size) custom[i] = it },
                            label = { Text("قيمة في كل سطر") }, minLines = 2, maxLines = 6,
                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp), modifier = Modifier.fillMaxWidth())
                        else Hint2(Intruder.LISTS.first { it.id == choice[i] }.values.joinToString(" · ") { it.ifEmpty { "(فارغ)" } })
                    }
                    if (i < parsed.positions.lastIndex) HorizontalDivider()
                }
            }

            SectionCard("التشغيل", Icons.Outlined.Tune) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Intruder.Mode.values().forEach { m -> FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label) }, enabled = !running) }
                }
                Hint2(if (mode == Intruder.Mode.SNIPER) "كل موضع على حدة بكل قيمه، والباقي على قيمته الأصلية — الأسرع لمعرفة أي تغيير يؤثّر."
                      else "كل القيم مع كل القيم — أدق لكن عدد التجارب يزداد بسرعة.")
                val count = Intruder.count(parsed, listsNow(), mode)
                Text("التجارب: ${minOf(count, Intruder.DEFAULT_MAX.toLong())}" + if (count > Intruder.DEFAULT_MAX) " (من $count — الحد ${Intruder.DEFAULT_MAX})" else "",
                    fontSize = 13.sp)
                Text("مع بعض: $concurrency", fontSize = 13.sp)
                Slider(value = concurrency.toFloat(), onValueChange = { concurrency = it.toInt() }, valueRange = 1f..4f, steps = 2, enabled = !running)
                if (!running) Button(onClick = {
                    val attempts = Intruder.build(parsed, listsNow(), mode)
                    results.clear(); total = attempts.size
                    job = scope.launch {
                        Intruder.run(attempts, concurrency, { a -> PayloadLab.trace(labConfigOf(p, a.payload)) }) { a, r ->
                            scope.launch { results += HitRow(a, r) }
                        }
                    }
                }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("ابدأ") }
                else OutlinedButton(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("وقّف (${results.size}/$total)")
                }
                if (running) LinearProgressIndicator(progress = { if (total == 0) 0f else results.size.toFloat() / total }, modifier = Modifier.fillMaxWidth())
            }
        }

        if (results.isNotEmpty()) {
            val sorted = results.sortedByDescending { Intruder.score(it.result) }
            val ok = results.count { it.result.outcome == Outcome.REACHED_SSH }
            SectionCard("النتائج", Icons.Outlined.Leaderboard, subtitle = "نجح $ok من ${results.size} · الأفضل فوق · اضغط لكي تفتحها في «إعادة إرسال»") {
                sorted.take(60).forEach { row ->
                    val r = row.result
                    Column(Modifier.fillMaxWidth().clickable { onUse(row.attempt.payload, r) }.padding(vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(r.outcome.icon(), null, tint = r.outcome.color(), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(row.attempt.changed, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text((r.code?.toString() ?: r.outcome.name.lowercase()) + " · \u2066${r.totalMs} ms\u2069", fontSize = 13.sp)
                        }
                        Text(r.verdict, fontSize = 13.sp, color = r.outcome.color(), modifier = Modifier.padding(start = 22.dp))
                    }
                    HorizontalDivider()
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListPicker(selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val title = if (selected == CUSTOM) "قيم بإيدك" else Intruder.LISTS.first { it.id == selected }.name
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(title, {}, readOnly = true, label = { Text("القايمة") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.menuAnchor().fillMaxWidth())
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Intruder.LISTS.forEach { l ->
                DropdownMenuItem(text = { Column { Text(l.name); Text(l.desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    onClick = { onSelect(l.id); open = false })
            }
            DropdownMenuItem(text = { Text("قيم بإيدك") }, onClick = { onSelect(CUSTOM); open = false })
        }
    }
}
