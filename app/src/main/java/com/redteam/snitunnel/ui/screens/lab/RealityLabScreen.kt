package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.YtNames
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch

/**
 * 2.99.21 (problems.md #71): يجرّب خادم Reality بكل اسم من أسماء يوتيوب على الشبكة الحالية،
 * عشان نعرف أنهي اسم بيعدّي (واي فاي / داتا فودافون) قبل ما Reality يبقى الوضع الأساسي.
 */
@Composable
fun RealityLabScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsStateWithLifecycle()
    val reality = all.filter { it.protocol.isXray && it.vSecurity == "reality" }
    var selId by remember { mutableStateOf(reality.firstOrNull { it.id == store.activeId.value }?.id ?: reality.firstOrNull()?.id) }
    val p = reality.firstOrNull { it.id == selId }
    val scope = rememberBgScope()
    var running by rememberKept("RealityLab.running") { false }
    var results by remember { mutableStateOf(emptyList<Pair<String, com.redteam.snitunnel.net.TestResult>>()) }
    var netLabel by remember { mutableStateOf("") }
    val clip = LocalClipboardManager.current

    LabScaffold("Reality: تجربة الأسماء", onBack, info = "يختبر خادم Reality بكل اسم (SNI): يوتيوب وجوجل ومواقع أخرى، على الشبكة الحالية، " +
        "من غير تشغيل الـ VPN. شغّله على الواي فاي ثم على بيانات الجوال، وانسخ النتيجة. " +
        "يجب أن يكون الخادم مضبوطاً على هذه الأسماء (setup-reality.sh)، وأي اسم غير مضبوط عليه يفشل.") {
        SectionCard("الخادم", Icons.Outlined.VpnLock) {
            if (reality.isEmpty()) Hint("لا يوجد خادم Reality بعد — استورد رابط Reality من الخادم (Servers ← استيراد).", error = true)
            else ComboField("خادم Reality", selId ?: "", reality.map { Opt(it.id, it.name, "SNI: ${it.vSni}") },
                { selId = it }, allowCustom = false)
        }
        p?.let { prof ->
            SectionCard("تجربة الأسماء", Icons.Outlined.NetworkCheck, subtitle = "${YtNames.ALL.size} أسماء — كل اسم اتصال حقيقي عبر النفق") {
                Button(onClick = {
                    running = true; results = emptyList()
                    netLabel = NetworkMemory.current(ctx).second
                    scope.launch {
                        ServerTester.appContext = ctx.applicationContext
                        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
                        AppLog.i("RealityLab", "بدء تجربة ${YtNames.ALL.size} أسماء على $netLabel")
                        for (n in YtNames.ALL) {
                            val r = ServerTester.test(prof.copy(vSni = n, vSniMixed = false))
                            results = results + (n to r)
                            val net = NetworkMemory.current(ctx).first
                            if (r.ok) com.redteam.snitunnel.net.RealitySni.ok(ctx, net, n, r.totalMs)
                            else com.redteam.snitunnel.net.RealitySni.fail(ctx, net, n)
                            AppLog.i("RealityLab", "$n: ${if (r.ok) "✓ \u2066${r.totalMs} ms\u2069" else "✗ ${r.summary}"}")
                        }
                        running = false
                    }
                }, enabled = !running, modifier = Modifier.fillMaxWidth()) { Text("جرّب كل الأسماء") }
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                results.forEach { (n, r) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (r.ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null,
                            tint = if (r.ok) BrandSuccess else BrandError, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(n + if (r.ok) " — \u2066${r.totalMs} ms\u2069" else "", fontSize = 14.sp)
                            if (!r.ok) Text(r.summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (r.ok && n != prof.vSni)
                            TextButton(onClick = { store.upsert(prof.copy(vSni = n)) }) { Text("استخدام") }
                    }
                }
                if (!running && results.isNotEmpty()) {
                    val ok = results.filter { it.second.ok }
                    val best = ok.minByOrNull { it.second.totalMs }
                    Hint(best?.let { "نجح ${ok.size} من ${results.size} على $netLabel — الأسرع: ${it.first} (\u2066${it.second.totalMs} ms\u2069)" }
                        ?: "لم ينجح أي اسم على $netLabel — غالباً عنوان الخادم مغلق على TCP في هذه الشبكة، وليس الاسم.",
                        error = best == null)
                    OutlinedButton(onClick = {
                        val txt = buildString {
                            appendLine("Reality: تجربة الأسماء — $netLabel — ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())}")
                            results.forEach { (n, r) -> appendLine("$n: ${if (r.ok) "✓ \u2066${r.totalMs} ms\u2069" else "✗ ${r.summary}"}") }
                        }
                        clip.setText(AnnotatedString(txt))
                    }, modifier = Modifier.fillMaxWidth()) { Text("نسخ النتيجة") }
                }
            }
        }
    }
}
