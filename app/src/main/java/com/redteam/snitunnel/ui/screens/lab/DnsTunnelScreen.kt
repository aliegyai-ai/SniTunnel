package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.DnsTunnelTest
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 2.99.44 (problems.md #94): «اختبار نفق DNS» — slipstream المرحلة 1. قياس بس: وصول وسرعة واستهلاك لكل طريق DNS.
 * مش بيغيّر الاتصال الحالي، ومش في الصيّاد ولا التبديل التلقائي.
 */
@Composable
fun DnsTunnelScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberBgScope()
    val resolvers = remember { DnsTunnelTest.resolvers(ctx) }
    var picked by rememberKept("DnsTun.picked") { resolvers.map { it.key }.toSet() }
    var domain by rememberKept("DnsTun.domain") { DnsTunnelTest.domain(ctx) }
    var running by rememberKept("DnsTun.running") { false }
    // 2.99.46: مقفول افتراضياً — جمع 8.8.8.8 و8.8.4.4 طلع أبطأ من واحد لوحده (فودافون، 10:05)
    var together by rememberKept("DnsTun.together") { false }
    var current by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(emptyList<DnsTunnelTest.Result>()) }
    val missing = remember { DnsTunnelTest.engineMissing(ctx) }

    fun start() {
        DnsTunnelTest.setDomain(ctx, domain)
        running = true; results = emptyList()
        scope.launch {
            val net = NetworkMemory.current(ctx).second
            val out = mutableListOf<DnsTunnelTest.Result>()
            for (r in resolvers.filter { it.key in picked }) {
                current = r.label
                val x = withContext(Dispatchers.IO) { DnsTunnelTest.run(ctx, r) }
                out += x; results = out.toList()
            }
            // 2.99.45: الطرق اللي نجحت مع بعض في نفق واحد (كل resolver مسار)
            val good = out.filter { it.ok && it.downKbps != null && !it.resolver.small }.sortedByDescending { it.downKbps }.map { it.resolver }.take(4)
            if (together && good.size >= 2) {
                current = "الطرق الناجحة معاً"
                val x = withContext(Dispatchers.IO) { DnsTunnelTest.runCombo(ctx, good) }
                out += x; results = out.toList()
            }
            current = null
            withContext(Dispatchers.IO) { DnsTunnelTest.save(ctx, net, out) }
            running = false
        }
    }

    LabScaffold("اختبار نفق DNS", onBack, info = "يجرّب نفق slipstream (بيانات داخل استعلامات DNS) إلى خادمك، عبر أكثر من طريق: " +
        "DNS مزوّد الشبكة، وخوادم DNS عامة (Google وCloudflare وQuad9 وOpenDNS وAdGuard)، ومباشرةً إلى الخادم على المنفذ \u206653\u2069. " +
        "قبل النفق يُرسَل استعلام عادي واحد ليُعرف هل الطريق نفسه محجوب أم أن استعلامات الأنفاق فقط هي التي تُرمى. " +
        "وفي النهاية تُجرَّب الطرق الناجحة معاً في نفق واحد لجمع سرعتها (اختياري). " +
        "«ردود صغيرة»: نفس الطريق لكن كل رد DNS أقل من \u2066512\u2069 بايت، لمعرفة هل يرمي الطريق الردود الكبيرة — " +
        "يحتاج سكربت الخادم من النسخة \u20662.99.46\u2069 أو أحدث وسجل NS للنطاق s في Cloudflare. لكل طريق: هل يصل، وكم سرعته، " +
        "وكم يستهلك من الباقة مقابل كل ميغابايت. القياس داخل SSH على خادمك نفسه، ولا يغيّر اتصالك الحالي. " +
        "يحتاج أن يكون سكربت server/slipstream-setup.sh قد شُغِّل على الخادم.") {
        SectionCard("الطرق", Icons.Outlined.Dns, subtitle = "حوالي \u2066320\u2069 كيلوبايت بيانات لكل طريق، والاستهلاك الفعلي يظهر في النتيجة") {
            if (missing) Hint("مكوّن نفق DNS غير موجود في هذه النسخة — حدّث التطبيق")
            OutlinedTextField(domain, { domain = it.trim() }, label = { Text("نطاق النفق") }, singleLine = true,
                enabled = !running, modifier = Modifier.fillMaxWidth())
            resolvers.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(r.key in picked, { on -> picked = if (on) picked + r.key else picked - r.key }, enabled = !running)
                    Text(r.label + if (r.key == "direct") "" else " \u2066(${r.addr})\u2069", fontSize = 14.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(together, { together = it }, enabled = !running)
                Text("بعدها: جرّب الطرق الناجحة معاً في نفق واحد", fontSize = 14.sp)
            }
            Button(onClick = { start() }, enabled = !running && !missing && picked.isNotEmpty() && domain.contains('.'),
                modifier = Modifier.fillMaxWidth()) { Text("ابدأ الاختبار") }
            if (running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                current?.let { Hint("جارٍ اختبار: $it (حتى \u206690\u2069 ثانية لكل طريق)") }
            }
        }
        if (results.isNotEmpty()) SectionCard("النتيجة", Icons.Filled.CheckCircle) {
            results.forEach { x ->
                Row(verticalAlignment = Alignment.Top) {
                    Icon(if (x.ok) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null,
                        tint = if (x.ok) BrandSuccess else BrandError, modifier = Modifier.size(18.dp).padding(top = 2.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(x.resolver.label, fontSize = 14.sp)
                        Text(detail(x), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!running) {
                val best = results.filter { it.ok && it.downKbps != null }.maxByOrNull { it.downKbps!! }
                Hint(best?.let { "الأسرع: ${it.resolver.label}. النتيجة محفوظة في التقرير الشامل." }
                    ?: "لم ينجح أي طريق. تأكد من تشغيل سكربت الخادم، ثم جرّب مرة أخرى في وقت آخر.")
            }
        }
    }
}

private fun detail(x: DnsTunnelTest.Result): String {
    fun n(d: Double, p: Int = 0) = String.format(Locale.US, "%.${p}f", d)
    val plain = when {
        x.resolver.key == "combo" -> "${x.paths} طرق في نفق واحد\n"
        x.plainMs != null -> "الاستعلام العادي يمر (\u2066${x.plainMs} ms\u2069)\n"
        else -> ""
    }
    val traffic = "\u2066${x.queries}\u2069 استعلام · \u2066${x.answers}\u2069 رد · \u2066${n(x.wireBytes / 1024.0)}\u2069 كيلوبايت على الشبكة"
    if (!x.ok) return plain + "${x.note}\n$traffic"
    return plain + buildString {
        append("يصل خلال \u2066${n((x.sshMs ?: 0) / 1000.0, 1)}\u2069 ثانية")
        x.downKbps?.let { append(" · تنزيل \u2066${n(it)}\u2069 كيلوبت/ث") }
        x.upKbps?.let { append(" · رفع \u2066${n(it)}\u2069 كيلوبت/ث") }
        x.overhead?.let { append("\nكل ميغابايت بيانات يستهلك \u2066${n(it, 1)}\u2069 ميغابايت من الباقة") }
        append("\n$traffic")
        if (x.note.isNotBlank()) append("\n${x.note}")
    }
}
