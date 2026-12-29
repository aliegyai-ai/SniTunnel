package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.RealitySni
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 2.99.24 (problems.md #76): «اختبار خفيف» — زمن الاستجابة والسرعة بتنزيل 2 ميجا بس لكل خادم،
 * بدل اختبارات السرعة اللي بتصرف عشرات الميجات من الباقة.
 */
@Composable
fun LightTestScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val scope = rememberBgScope()
    var running by rememberKept("LightTest.running") { false }
    var results by remember { mutableStateOf(emptyList<Pair<String, ServerTester.LightResult>>()) }

    val active = all.firstOrNull { it.id == activeId } ?: all.firstOrNull()
    // للمقارنة: أول خادم من كل نوع من الطرق الأساسية
    val compare = listOfNotNull(
        all.firstOrNull { RealitySni.isReality(it) },
        all.firstOrNull { it.protocol.isHysteria },
        all.firstOrNull { it.protocol.isAwg }
    )

    fun mb(b: Long) = String.format(Locale.US, "%.1f", b / 1_000_000.0)

    fun run(list: List<ServerProfile>) {
        running = true; results = emptyList()
        scope.launch {
            ServerTester.appContext = ctx.applicationContext
            ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
            val net = NetworkMemory.current(ctx).second
            for (p0 in list) {
                val p = RealitySni.pick(ctx, p0, NetworkMemory.current(ctx).first)
                val label = p.name + if (RealitySni.isReality(p)) " · ${p.vSni}" else ""
                val r = ServerTester.lightTest(p)
                results = results + (label to r)
                AppLog.i("LightTest", "$net · $label: " + if (r.ok)
                    "✓ \u2066${r.latencyMs} ms\u2069 · ${String.format(Locale.US, "%.1f", r.mbps ?: 0.0)} Mbps · ${mb(r.bytes)} ميغابايت"
                    else "✗ ${r.note}")
            }
            running = false
        }
    }

    LabScaffold("اختبار خفيف", onBack, info = "يقيس زمن الاستجابة والسرعة عبر تنزيل 2 ميغابايت فقط لكل خادم عبر نفق تجريبي، " +
        "فلا يستهلك الباقة كاختبارات السرعة العادية. النتائج تُكتب في السجل والتقرير الشامل.") {
        SectionCard("القياس", Icons.Outlined.Speed, subtitle = "حوالي 2 ميغابايت لكل خادم") {
            Button(onClick = { active?.let { run(listOf(it)) } }, enabled = !running && active != null,
                modifier = Modifier.fillMaxWidth()) { Text("اختبر الخادم الحالي" + (active?.let { " (${it.name})" } ?: "")) }
            if (compare.size > 1)
                OutlinedButton(onClick = { run(compare) }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                    Text("قارن ${compare.joinToString(" و") { if (RealitySni.isReality(it)) "Reality" else if (it.protocol.isHysteria) "Hysteria2" else "AmneziaWG" }} (حوالي ${compare.size * 2} ميغابايت)")
                }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            results.forEach { (label, r) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (r.ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null,
                        tint = if (r.ok) BrandSuccess else BrandError, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 14.sp)
                        Text(if (r.ok) "زمن الاستجابة \u2066${r.latencyMs} ms\u2069 · السرعة ${String.format(Locale.US, "%.1f", r.mbps ?: 0.0)} Mbps · استُهلك ${mb(r.bytes)} ميغابايت"
                             else r.note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!running && results.isNotEmpty()) {
                val used = results.sumOf { it.second.bytes }
                val best = results.filter { it.second.ok && it.second.mbps != null }.maxByOrNull { it.second.mbps!! }
                Hint("الإجمالي ${mb(used)} ميغابايت" + (best?.let { " · الأسرع: ${it.first}" } ?: ""))
            }
        }
    }
}
