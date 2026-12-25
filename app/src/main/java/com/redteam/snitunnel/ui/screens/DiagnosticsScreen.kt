package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.profile.*
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.style
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class DiagItem(val title: String, val profile: ServerProfile, val speed: Boolean, var result: TestResult? = null)

/**
 * Diagnostics Report: يختبر كل البروتوكولات على منفذ 80 و443 ببيانات Server Profile،
 * ومعاها السيرفرات المحفوظة، ويطلع تقرير نصي يمكن نسخه أو مشاركته.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var items by com.redteam.snitunnel.ui.components.rememberKept<List<DiagItem>>("Diagnostics.items") { emptyList() }
    var running by com.redteam.snitunnel.ui.components.rememberKept("Diagnostics.running") { false }
    var current by com.redteam.snitunnel.ui.components.rememberKept("Diagnostics.current") { -1 }
    var header by com.redteam.snitunnel.ui.components.rememberKept("Diagnostics.header") { "" }

    LaunchedEffect(Unit) {
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        ServerTester.appContext = ctx.applicationContext
    }

    fun run() {
        running = true; items = emptyList()
        header = networkHeader(ctx) + " · selecting address…"
        scope.launch {
            val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { buildMatrix(ctx, store) }
            items = list
            header = networkHeader(ctx) + " · address " + (list.firstOrNull()?.profile?.vServer ?: "-")
            list.forEachIndexed { i, it ->
                current = i
                it.result = ServerTester.test(it.profile, measureSpeed = it.speed)
                items = list.toList()
            }
            current = -1; running = false
        }
    }

    val tabs = com.redteam.snitunnel.ui.screens.lab.LocalToolTabs.current
    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            title = { Text(tabs?.title ?: "التشخيص") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") } },
            actions = {
                // 2.87: الشرح ورا ⓘ
                com.redteam.snitunnel.ui.components.InfoButton("اختبار كل الطرق", "يختبر كل البروتوكولات على هذه الشبكة بنفس طريقة الاتصال الفعلي، ويقيس الزمن والسرعة. يستغرق دقيقة إلى ثلاث دقائق.\n\n• أعد الاختبار على الواي فاي وعلى بيانات الجوال.")
                if (items.isNotEmpty() && !running) {
                    IconButton(onClick = {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("SNI Tunnel report", report(header, items)))
                    }) { Icon(Icons.Filled.ContentCopy, "نسخ") }
                    IconButton(onClick = {
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, report(header, items))
                        }, "مشاركة التقرير"))
                    }) { Icon(Icons.Filled.Share, "مشاركة") }
                }
            }
        )
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tabs != null) com.redteam.snitunnel.ui.screens.lab.ToolTabsRowPublic(tabs)
            Button(enabled = !running, onClick = { run() }, modifier = Modifier.fillMaxWidth()) {
                if (running) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp)); Text("جارٍ الاختبار ${current + 1} / ${items.size}…")
                } else { Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("تشغيل التشخيص") }
            }
            if (header.isNotBlank()) Text(header, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (items.isEmpty() && !running) com.redteam.snitunnel.ui.components.IdleNote("لم تُختبر الطرق بعد", "يجرّب كل بروتوكول على هذه الشبكة بنفس طريقة الاتصال الفعلي، ويقيس زمنه وسرعته. يستغرق دقيقة إلى ثلاث دقائق.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items) { it -> DiagRow(it, items.indexOf(it) == current) }
            }
        }
    }
}

@Composable
private fun DiagRow(d: DiagItem, active: Boolean) {
    val st = d.profile.protocol.style()
    val r = d.result
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(st.icon, null, tint = st.color)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(d.title, style = MaterialTheme.typography.titleSmall)
                val line = when {
                    active -> "جارٍ الاختبار…"
                    r == null -> "في الانتظار"
                    r.ok -> "Online · ${r.latencyMs} ms" + (r.mbps?.let { " · ${String.format(java.util.Locale.US, "%.1f", it)} Mbps" } ?: "")
                    else -> r.steps.lastOrNull()?.text ?: "فشل"
                }
                Text(line, fontSize = 13.sp, maxLines = 3,
                    color = when { r == null -> MaterialTheme.colorScheme.onSurfaceVariant; r.ok -> BrandSuccess; else -> BrandError })
            }
            when {
                active -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                r?.ok == true -> Icon(Icons.Filled.CheckCircle, null, tint = BrandSuccess)
                r != null -> Icon(Icons.Filled.Cancel, null, tint = BrandError)
            }
        }
    }
}

/** مصفوفة الاختبار: كل بروتوكول على 80 و443 + السيرفرات المحفوظة */
private fun buildMatrix(ctx: Context, store: ProfileStore): List<DiagItem> {
    val creds = CredentialsRepository(ctx).let { r -> r.seedFrom(store.profiles.value); r.loadAll() }
    val active = store.active
    val c = creds.firstOrNull { it.id == active?.credId } ?: creds.firstOrNull() ?: ServerCredentials()
    val d = c.domain.ifBlank { "snitunnel.site" }
    // نختار عنوان يوصل فعلاً للسيرفر على الشبكة الحالية (طلب WebSocket يرجع 101)
    val pool = (AppSettings(ctx).workingAddresses + listOfNotNull(active?.vServer) +
        listOf("www.payfort.com", "www.speedtest.net") + ServerTester.CF_IPS).filter { it.isNotBlank() }.distinct()
    val addr = com.redteam.snitunnel.net.AddressPool.fastest(pool, 80, 6000,
        com.redteam.snitunnel.net.AddressPool.wsProbe(d, "/", false, ""))?.substringBeforeLast(':')
        ?: pool.first()
    val base = ServerProfile(name = "", vServer = addr, vHost = d, vSni = d,
        backupAddresses = pool.joinToString("\n")).applyCredentials(c)
    fun x(proto: ProtocolType, tls: Boolean, path: String) = base.copy(
        protocol = proto, vPort = if (tls) 443 else 80, vSecurity = if (tls) "tls" else "none", vPath = path)

    val out = mutableListOf<DiagItem>()
    if (c.vlessUuid.isNotBlank()) {
        out += DiagItem("VLESS · 80 · $addr", x(ProtocolType.VLESS, false, "/vless"), true)
        out += DiagItem("VLESS · 443 TLS · $addr", x(ProtocolType.VLESS, true, "/vless"), true)
    }
    if (c.trojanPass.isNotBlank()) {
        out += DiagItem("Trojan · 80 · $addr", x(ProtocolType.TROJAN, false, "/trojan"), true)
        out += DiagItem("Trojan · 443 TLS · $addr", x(ProtocolType.TROJAN, true, "/trojan"), true)
    }
    if (c.ssKey.isNotBlank()) {
        out += DiagItem("Shadowsocks · 80 · $addr", x(ProtocolType.SHADOWSOCKS, false, "/vless"), true)
        out += DiagItem("Shadowsocks · 443 TLS · $addr", x(ProtocolType.SHADOWSOCKS, true, "/vless"), true)
    }
    if (c.sshUser.isNotBlank() && c.hostKey.isNotBlank()) {
        val sshTemplate = store.profiles.value.firstOrNull { it.protocol.usesProxy && it.protocol.usesPayload }
        val payload = sshTemplate?.plPayload ?: AppSettings.BUILTIN_PAYLOADS.getValue("WebSocket")
        out += DiagItem("SSH-Proxy-Payload · 80 · $addr", base.copy(
            protocol = ProtocolType.SSH_PAYLOAD, plHost = d, plPort = 80, plProxy = "$addr:80", plPayload = payload), true)
        out += DiagItem("SSH-TLS-Payload · 443 · $addr", base.copy(
            protocol = ProtocolType.SSH_TLS_PAYLOAD, plHost = addr, plPort = 443, plSni = d,
            plPayload = "GET / HTTP/1.1[crlf]Host: $d[crlf]Upgrade: websocket[crlf][crlf]"), true)
    }
    store.profiles.value.forEach { p ->
        out += DiagItem("Saved · ${p.name}", p, false)
    }
    return out
}

private fun networkHeader(ctx: Context): String {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    val type = when {
        caps == null -> "لا توجد شبكة"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi (VPN on)"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "بيانات الجوال"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "Other"
    }
    val op = try { ctx.getSystemService(TelephonyManager::class.java).networkOperatorName } catch (_: Exception) { "" }
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
    return "$time · $type" + (if (op.isNotBlank()) " · $op" else "")
}

private fun report(header: String, items: List<DiagItem>): String = buildString {
    val ver = "SNI Tunnel ${com.redteam.snitunnel.BuildConfig.VERSION_NAME}"
    appendLine("$ver — Diagnostics")
    appendLine(header)
    appendLine("────────────────")
    items.forEach { d ->
        val r = d.result
        val line = when {
            r == null -> "⏸ ${d.title} — not run"
            r.ok -> "✅ ${d.title} — ${r.latencyMs} ms" + (r.mbps?.let { " · ${String.format(java.util.Locale.US, "%.1f", it)} Mbps" } ?: "") +
                (if (r.via.isNotBlank()) " · ${r.via}" else "")
            else -> "❌ ${d.title} — ${r.steps.lastOrNull()?.text ?: "فشل"}"
        }
        appendLine(line)
    }
}
