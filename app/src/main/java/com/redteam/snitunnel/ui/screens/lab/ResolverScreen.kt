package com.redteam.snitunnel.ui.screens.lab

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.ResolverScanner
import com.redteam.snitunnel.net.ResolverScanner.Verdict
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch

/** باحث الـ resolvers لـ DNSTT */
@Composable
fun ResolverScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val netLabel = remember { NetworkMemory.current(ctx).second }
    var domain by com.redteam.snitunnel.ui.components.rememberKept("Resolver.domain") { ResolverScanner.tunnelDomain(ctx).orEmpty() }
    var custom by com.redteam.snitunnel.ui.components.rememberKept("Resolver.custom") { ResolverScanner.customList(ctx).joinToString("\n") }
    var results by com.redteam.snitunnel.ui.components.rememberKept("Resolver.results") { ResolverScanner.saved(ctx) }
    var progress by com.redteam.snitunnel.ui.components.rememberKept<String?>("Resolver.progress") { null }

    LabScaffold("DNS Resolvers", onBack) {
        Text("الشبكة الحالية: $netLabel", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Hint("يبحث عن resolvers على هذه الشبكة تستطيع الوصول إلى خادم DNSTT الخاص بك. ويبدأ DNSTT بأسرعها تلقائياً " +
            "(لما Resolver = Auto). مفيد جداً لما Google DNS يبقى بطيء أو محجوب.")
        SectionCard("الإعداد", Icons.Filled.Dns) {
            OutlinedTextField(domain, { domain = it.trim() }, Modifier.fillMaxWidth(), label = { Text("نطاق النفق") },
                placeholder = { Text("t.snitunnel.site") }, singleLine = true)
            OutlinedTextField(custom, { custom = it }, Modifier.fillMaxWidth().heightIn(min = 90.dp),
                label = { Text("resolvers إضافية (اختياري)") },
                placeholder = { Text("IP في كل سطر — مثلاً DNS مزوّد الخدمة") },
                supportingText = { Text("تُفحص مع DNS الشبكة و${ResolverScanner.PUBLIC.size} resolver عاماً") })
            Button(enabled = progress == null && domain.contains('.'), modifier = Modifier.fillMaxWidth(), onClick = {
                ResolverScanner.setCustom(ctx, custom)
                progress = "…"
                scope.launch {
                    results = ResolverScanner.scan(ctx, domain) { d, t, _ -> progress = "$d/$t" }
                    progress = null
                }
            }) {
                if (progress != null) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("جارٍ فحص $progress") }
                else { Icon(Icons.Filled.Search, null); Spacer(Modifier.width(6.dp)); Text("افحص") }
            }
        }
        if (results.isNotEmpty()) {
            val ok = results.count { it.usable }
            SectionCard("النتيجة", Icons.Filled.Checklist, subtitle = "يعمل $ok من ${results.size} · الأسرع فوق") {
                if (ok == 0) Hint("لم يصل أي resolver إلى خادم DNSTT. تأكد أن DNSTT يعمل على الخادم وأن سجلّات NS مضبوطة.", error = true)
                results.forEach { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (r.usable) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null,
                            tint = if (r.usable) BrandSuccess else if (r.verdict == Verdict.SHORT_ONLY) MaterialTheme.colorScheme.tertiary else BrandError,
                            modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(r.ip, fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(when (r.verdict) {
                            Verdict.OK -> "${r.ms}ms"
                            Verdict.SHORT_ONLY -> "يرفض الأسماء الطويلة"
                            Verdict.SERVFAIL -> "لا يصل إلى الخادم"
                            Verdict.TIMEOUT -> "لا يوجد رد"
                            Verdict.ERROR -> "خطأ"
                        }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
