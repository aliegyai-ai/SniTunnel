package com.redteam.snitunnel.ui.screens.workshop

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.PayloadLab
import com.redteam.snitunnel.net.payload.EvolveMemory
import com.redteam.snitunnel.net.payload.Evolver
import com.redteam.snitunnel.net.payload.Outcome
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.components.SwitchRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun EvolveTab(p: ServerProfile, basePayload: String, library: Map<String, String>, onUse: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val memory = remember { EvolveMemory(ctx) }
    val (netKey, netLabel) = remember { NetworkMemory.current(ctx) }
    val tls = p.protocol.usesTls
    val remembered = remember { memory.load(netKey, tls) }

    var useCurrent by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.useCurrent") { true }
    var useLibrary by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.useLibrary") { true }
    var useTemplates by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.useTemplates") { true }
    var useMemory by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.useMemory") { true }
    var population by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.population") { 10 }
    var generations by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.generations") { 4 }

    var job by com.redteam.snitunnel.ui.components.rememberKept<Job?>("Evolve.${p.id}.job") { null }
    val gens = remember { mutableStateListOf<Evolver.Generation>() }
    var final by com.redteam.snitunnel.ui.components.rememberKept<List<Evolver.Scored>>("Evolve.${p.id}.final") { emptyList() }
    var tried by com.redteam.snitunnel.ui.components.rememberKept("Evolve.${p.id}.tried") { 0 }
    val running = job?.isActive == true

    fun seeds(): List<String> = buildList {
        if (useMemory) addAll(remembered.map { it.payload })
        if (useCurrent && basePayload.isNotBlank()) add(basePayload)
        if (useLibrary) addAll(library.values)
        if (useTemplates) addAll(PayloadLab.TEMPLATES.map { it.body }.filter { p.protocol.usesProxy || !it.startsWith("CONNECT") })
    }.filter { it.isNotBlank() }.distinct()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {

        SectionCard("كيف يعمل", Icons.Outlined.Biotech) {
            Hint2("يجرّب مجموعة حمولات على خادمك، ويمزج أنجحها ويجري عليها تعديلات صغيرة " +
                "(ترويسة إضافية، ترتيب، مسار، تقسيم وانتظار…) جيلاً بعد جيل. يُعاد اختبار الأفضل في كل جيل، " +
                "فالدرجة تقيس الثبات لا الحظ. وفي النهاية تُحفظ أفضل النتائج لهذه الشبكة.")
            Text("الشبكة: $netLabel · ${if (tls) "TLS" else "HTTP"}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard("نقطة البداية", Icons.Outlined.Grass, subtitle = "${seeds().size} حمولة") {
            SwitchRow("المحفوظ لهذه الشبكة", useMemory, if (remembered.isEmpty()) "لا يوجد محفوظ بعد" else "${remembered.size} نجحوا من قبل هنا") { useMemory = it }
            SwitchRow("الحمولة الحالي", useCurrent) { useCurrent = it }
            SwitchRow("المكتبة", useLibrary, "${library.size} محفوظ") { useLibrary = it }
            SwitchRow("القوالب الجاهزة", useTemplates) { useTemplates = it }
        }

        SectionCard("الحجم", Icons.Outlined.Tune) {
            Text("في كل جيل: $population حمولة", fontSize = 13.sp)
            Slider(population.toFloat(), { population = it.toInt() }, valueRange = 6f..16f, steps = 9, enabled = !running)
            Text("عدد الأجيال: $generations", fontSize = 13.sp)
            Slider(generations.toFloat(), { generations = it.toInt() }, valueRange = 2f..8f, steps = 5, enabled = !running)
            Hint2("تقريباً ${seeds().size + population * generations + 3 * generations} تجربة — كل تجربة بين ثانية و10 ثواني.")
        }

        if (!running) Button(onClick = {
            gens.clear(); final = emptyList(); tried = 0
            val s = seeds()
            job = scope.launch {
                val ev = Evolver(Evolver.Config(population = population, generations = generations, elites = 3, concurrency = 3))
                val res = ev.evolve(s, onGeneration = { g -> scope.launch { gens += g; tried = g.tried } }) { pl ->
                    val r = PayloadLab.trace(labConfigOf(p, pl))
                    Evolver.Trial(r.outcome, r.totalMs)
                }
                final = res
                memory.save(netKey, tls, res)
            }
        }, enabled = seeds().isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Outlined.AutoAwesome, null); Spacer(Modifier.width(6.dp)); Text("ابدأ التطوير")
        }
        else OutlinedButton(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("وقّف (جرّب $tried)")
        }
        if (running) LinearProgressIndicator(progress = { (gens.size.toFloat() / (generations + 1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())

        if (gens.isNotEmpty()) SectionCard("الأجيال", Icons.Outlined.Timeline) {
            gens.forEach { g ->
                val b = g.best.firstOrNull()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (g.index == 0) "البداية" else "جيل ${g.index}", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.width(72.dp))
                    if (b == null) Text("—", fontSize = 13.sp)
                    else Text("أفضل: نجاح ${(b.okRate * 100).toInt()}% · \u2066${b.avgMs} ms\u2069 · ${b.trials.size} تجربة", fontSize = 13.sp,
                        color = if (b.okRate > 0) GOOD else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        if (final.isNotEmpty()) {
            val good = final.filter { it.okRate > 0 }
            SectionCard("النتيجة", Icons.Outlined.EmojiEvents,
                subtitle = if (good.isEmpty()) "ولا حمولة وصل SSH" else "${good.size} نجح · اضغط لكي تفتحه في «إعادة إرسال»") {
                if (good.isEmpty()) Hint2(noSuccessHint(final))
                (good.ifEmpty { final }).take(10).forEachIndexed { i, sc ->
                    Column(Modifier.fillMaxWidth().clickable { onUse(sc.payload) }.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("#${i + 1}", fontWeight = FontWeight.Bold, color = if (sc.okRate > 0) GOOD else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(32.dp))
                            Text("نجاح ${(sc.okRate * 100).toInt()}% من ${sc.trials.size}" + if (sc.okRate > 0) " · \u2066${sc.avgMs} ms\u2069" else "", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        }
                        Text(sc.payload, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    HorizontalDivider()
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** لو ولا حاجة نجحت: إيه أكتر نتيجة اتكررت ومعناها */
private fun noSuccessHint(all: List<Evolver.Scored>): String {
    val most = all.flatMap { it.trials }.groupingBy { it.outcome }.eachCount().maxByOrNull { it.value }?.key
    return when (most) {
        Outcome.RESET, Outcome.TIMEOUT -> "انقطعت أغلب التجارب أو لم يصلها ردّ — الشبكة تمنع العنوان/هذا المنفذ. غيّر المنفذ أو العنوان من تبويب «إعادة إرسال» وأعد المحاولة."
        Outcome.CF_ERROR -> "Cloudflare لا يصل إلى خادمك — المشكلة في الخادم لا في الحمولة (انظر لوحة الخادم)."
        Outcome.REJECTED -> "الطلبات تصل لكنها تُرفض — راجع Host وSNI."
        Outcome.TLS_FAIL -> "مصافحة TLS تفشل — غيّر SNI."
        else -> "لم تصل أي تجربة إلى SSH. جرّب عنواناً أو منفذاً آخر."
    }
}
