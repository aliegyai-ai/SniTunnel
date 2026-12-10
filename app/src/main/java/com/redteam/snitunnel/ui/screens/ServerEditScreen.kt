package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.HostKeyFetcher
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.net.TlsCertFetcher
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

private val ALT_CF_IPS = listOf(
    "104.16.0.1", "104.17.0.1", "104.18.0.1", "104.19.0.1", "104.20.0.1",
    "104.21.0.1", "104.24.0.1", "172.64.0.1", "172.67.0.1", "188.114.96.1"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditScreen(profileId: String?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    var p by remember { mutableStateOf(profileId?.let { store.get(it) } ?: ServerProfile()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (profileId == null) "سيرفر جديد" else "تعديل السيرفر") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, null) } },
                actions = {
                    TextButton(onClick = { store.upsert(p); onBack() }) { Text("حفظ") }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ProtocolDropdown(p.protocol) { np ->
                // Trojan وVLESS ليهم مسار مختلف على السيرفر
                val path = when {
                    np == ProtocolType.TROJAN && p.vPath == "/vless" -> "/trojan"
                    np == ProtocolType.VLESS && p.vPath == "/trojan" -> "/vless"
                    else -> p.vPath
                }
                p = p.copy(protocol = np, vPath = path)
            }

            OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("Remarks") },
                singleLine = true, modifier = Modifier.fillMaxWidth())

            HorizontalDivider()

            when (p.protocol) {
                ProtocolType.SSH_SNI -> SshSniFields(p) { p = it }
                ProtocolType.SSH_WS -> SshWsFields(p) { p = it }
                ProtocolType.SHADOWSOCKS -> ShadowsocksFields(p) { p = it }
                ProtocolType.VLESS, ProtocolType.TROJAN, ProtocolType.SMART -> VlessFields(p) { p = it }
                ProtocolType.VMESS -> VProtoFields(p) { p = it }
                else -> if (p.protocol.isSshFamily) PayloadFields(p) { p = it }
            }

            HorizontalDivider()
            TestSection(p)

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SshSniFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    OutlinedTextField(p.serverIp, { onChange(p.copy(serverIp = it)) }, label = { Text("Server IP") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.port.toString(), { onChange(p.copy(port = it.toIntOrNull() ?: p.port)) }, label = { Text("Port") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.sniList, { onChange(p.copy(sniList = it)) }, label = { Text("SNIs (مفصولة بفاصلة)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    CredFields(p, onChange, suggestedHost = p.serverIp)
}

@Composable
private fun SshWsFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    OutlinedTextField(p.wsUrl, { onChange(p.copy(wsUrl = it)) }, label = { Text("wss://vpn.domain.com/tun") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.wsIpOverride, { onChange(p.copy(wsIpOverride = it)) },
        label = { Text("IP ثابت بدل DNS (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("جرّب IP بديل:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(ALT_CF_IPS) { ip ->
            AssistChip(onClick = { onChange(p.copy(wsIpOverride = ip)) }, label = { Text(ip, fontSize = 11.sp) })
        }
    }
    OutlinedTextField(p.wsCustomDns, { onChange(p.copy(wsCustomDns = it)) },
        label = { Text("DNS مخصص (اختياري، زي 1.1.1.1)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text("تجزئة TLS (تجريبي)", fontSize = 12.sp)
        Switch(checked = p.wsFragmentTls, onCheckedChange = { onChange(p.copy(wsFragmentTls = it)) })
    }
    CredFields(p, onChange, suggestedHost = wsHost(p.wsUrl))
}

/** زر "اختبار السيرفر" — نفس خطوات الاتصال الحقيقي من غير تسجيل دخول */
@Composable
private fun TestSection(p: ServerProfile) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir; ServerTester.appContext = ctx.applicationContext }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestResult?>(null) }

    Button(enabled = !running && p.protocol.implemented, modifier = Modifier.fillMaxWidth(), onClick = {
        running = true; result = null
        scope.launch { result = ServerTester.test(p); running = false }
    }) {
        if (running) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp))
            Text("جاري الاختبار...")
        } else Text("اختبار السيرفر")
    }
    result?.let { r ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                r.steps.forEach { st ->
                    Text((if (st.ok) "✅ " else "❌ ") + st.text, fontSize = 13.sp,
                        color = if (st.ok) Color.Unspecified else MaterialTheme.colorScheme.error)
                }
                if (r.ok) Text("السيرفر جاهز — ${r.totalMs}ms", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}

/** مسح عناوين Cloudflare كلها في نفس الوقت — وتختار الأسرع بضغطة */
@Composable
private fun CloudflareScan(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Pair<String, TestResult>>>(emptyList()) }

    OutlinedButton(enabled = !running, modifier = Modifier.fillMaxWidth(), onClick = {
        running = true; results = emptyList()
        scope.launch { results = ServerTester.scanCloudflare(p); running = false }
    }) {
        if (running) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("بجرّب ${ServerTester.scanList(p).size} عنوان في نفس الوقت...")
        } else Text("فحص العناوين (${ServerTester.scanList(p).size})")
    }
    if (results.isNotEmpty()) {
        val okCount = results.count { it.second.ok }
        Text(if (okCount > 0) "شغال $okCount من ${results.size} — اضغط على عنوان عشان يتحط في HTTP Proxy"
             else "ولا عنوان اشتغل على الشبكة دي",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SaveWorkingButton(results.filter { it.second.ok }.map { it.first.substringBefore(':') }, p, onChange)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            results.filter { it.second.ok }.forEach { (proxy, r) ->
                val selected = p.plProxy == proxy
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (r.ok) Modifier.clickable { onChange(p.copy(plProxy = proxy)) } else Modifier)
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text((if (r.ok) "✅ " else "❌ ") + proxy, fontSize = 13.sp, modifier = Modifier.weight(1f),
                        color = if (r.ok) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (r.ok) "${r.totalMs}ms" else "فشل", fontSize = 12.sp,
                        color = if (r.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                    if (selected) Text("  ✓", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProtocolDropdown(selected: ProtocolType, onSelect: (ProtocolType) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected.label + if (!selected.implemented) "  (قريباً)" else "",
            onValueChange = {}, readOnly = true, label = { Text("Protocol") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ProtocolType.values().forEach { proto ->
                DropdownMenuItem(
                    text = {
                        Text(proto.label + if (!proto.implemented) "  (قريباً)" else "",
                            color = if (!proto.implemented) MaterialTheme.colorScheme.secondary else Color.Unspecified)
                    },
                    onClick = { onSelect(proto); expanded = false }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimpleDropdown(label: String, value: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value, onValueChange = {}, readOnly = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { o ->
                DropdownMenuItem(text = { Text(o) }, onClick = { onSelect(o); expanded = false })
            }
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, text: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(text, modifier = Modifier.weight(1f))
    }
}

/** SSH-Proxy-Payload / SSH-TLS-Payload — نفس خانات وترتيب NPV Tunnel */
@Composable
private fun PayloadFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    val isTls = p.protocol.usesTls
    val isProxy = p.protocol.usesProxy
    val isPayload = p.protocol.usesPayload

    val isDnstt = p.protocol.isDnstt
    if (!isDnstt) {
        OutlinedTextField(p.plHost, { onChange(p.copy(plHost = it.trim())) }, label = { Text("SSH Host") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(p.plPort.toString(), { onChange(p.copy(plPort = it.toIntOrNull() ?: p.plPort)) },
            label = { Text("SSH Port") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    }
    OutlinedTextField(p.plUdpgwPort.toString(), { onChange(p.copy(plUdpgwPort = it.toIntOrNull() ?: p.plUdpgwPort)) },
        label = { Text("Udpgw Port") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    Text("UDP (مكالمات واتساب والألعاب) بيعدّي عبر badvpn-udpgw على السيرفر — اكتب 0 للطريقة القديمة",
        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    CheckRow(p.plUdpgwDns, "Enable UDPGW transparent DNS. This may override any set custom DNS server.") {
        onChange(p.copy(plUdpgwDns = it))
    }

    OutlinedTextField(p.username, { onChange(p.copy(username = it)) }, label = { Text("SSH Username") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    SimpleDropdown("Authentication", "Password", listOf("Password")) {}
    OutlinedTextField(p.password, { onChange(p.copy(password = it)) }, label = { Text("SSH Password") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())

    if (isDnstt) {
        SimpleDropdown("DNSTT Mode", p.dnsttMode, listOf("UDP", "DoH", "DoT")) { m ->
            // نحط resolver افتراضي مناسب للوضع الجديد
            val r = when (m) { "DoH" -> "https://dns.google/dns-query"; "DoT" -> "dns.google:853"; else -> "auto" }
            onChange(p.copy(dnsttMode = m, dnsttResolver = r))
        }
        OutlinedTextField(p.dnsttResolver, { onChange(p.copy(dnsttResolver = it.trim())) },
            label = { Text("Resolver (e.g 8.8.8.8:53 أو auto)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { AssistChip(onClick = { onChange(p.copy(dnsttMode = "UDP", dnsttResolver = "auto")) },
                label = { Text("DNS الشبكة (تلقائي)", fontSize = 11.sp) }) }
            item { AssistChip(onClick = { onChange(p.copy(dnsttMode = "DoH", dnsttResolver = "https://dns.google/dns-query")) },
                label = { Text("Google DoH", fontSize = 11.sp) }) }
            item { AssistChip(onClick = { onChange(p.copy(dnsttMode = "DoH", dnsttResolver = "https://cloudflare-dns.com/dns-query")) },
                label = { Text("Cloudflare DoH", fontSize = 11.sp) }) }
            item { AssistChip(onClick = { onChange(p.copy(dnsttMode = "DoH", dnsttResolver = "https://dns.quad9.net/dns-query")) },
                label = { Text("Quad9 DoH", fontSize = 11.sp) }) }
        }
        Text("لو الـ Resolver ده ماشتغلش، التطبيق بيجرّب لوحده DNS الشبكة وبعدين Google وCloudflare وQuad9",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(p.dnsttNameserver, { onChange(p.copy(dnsttNameserver = it.trim())) },
            label = { Text("Nameserver") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(p.dnsttPubkey, { onChange(p.copy(dnsttPubkey = it.trim())) },
            label = { Text("Public Key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("DNSTT بطيء (عشرات الكيلوبايت/ث) — للطوارئ لما كل حاجة تانية تبقى مقفولة",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (isProxy) CheckRow(p.plProxyAuth, "Authenticate Proxy") { onChange(p.copy(plProxyAuth = it)) }
    if (isProxy && p.plProxyAuth) {
        OutlinedTextField(p.plProxyUser, { onChange(p.copy(plProxyUser = it)) }, label = { Text("Proxy Username") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(p.plProxyPass, { onChange(p.copy(plProxyPass = it)) }, label = { Text("Proxy Password") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
    }
    if (isProxy) {
        OutlinedTextField(p.plProxy, { onChange(p.copy(plProxy = it.trim())) },
            label = { Text("HTTP Proxy (ip:port or host:port)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        BackupAddressesField(p, onChange)
        CloudflareScan(p, onChange)
    }

    if (isPayload) {
        HorizontalDivider()
        Text("Payload", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        OutlinedTextField(p.plPayload, { onChange(p.copy(plPayload = it)) }, label = { Text("Payload") },
            minLines = 4, modifier = Modifier.fillMaxWidth())
        Text("[host] [port] [host_port] [sni] [crlf] [cr] [lf] [split] [ua]",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (isTls) {
        SimpleDropdown("TLS Version", p.plTlsVersion, listOf("DEFAULT", "TLSv1.2", "TLSv1.3")) {
            onChange(p.copy(plTlsVersion = it))
        }
        OutlinedTextField(p.plSni, { onChange(p.copy(plSni = it.trim())) }, label = { Text("SNI") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
    }

    HorizontalDivider()
    HostKeySection(p, onChange, suggestedHost = "")
}

private fun wsHost(wsUrl: String): String = try {
    URI(wsUrl.replace("wss://", "https://").replace("ws://", "http://")).host ?: ""
} catch (_: Exception) { "" }

@Composable
private fun CredFields(p: ServerProfile, onChange: (ServerProfile) -> Unit, suggestedHost: String = "") {
    OutlinedTextField(p.username, { onChange(p.copy(username = it)) }, label = { Text("Username") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.password, { onChange(p.copy(password = it)) }, label = { Text("Password") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
    HostKeySection(p, onChange, suggestedHost)
}

/** خانة بصمة السيرفر + زر الجلب التلقائي (من السيرفر نفسه على بورت 22، مش من Cloudflare) */
@Composable
private fun HostKeySection(p: ServerProfile, onChange: (ServerProfile) -> Unit, suggestedHost: String) {
    OutlinedTextField(p.hostKeyFingerprint, { onChange(p.copy(hostKeyFingerprint = it.trim())) },
        label = { Text("Host Key (SHA256)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

    var showDialog by remember { mutableStateOf(false) }
    var dialogHost by remember(suggestedHost) { mutableStateOf(suggestedHost) }
    var dialogPort by remember { mutableStateOf("22") }
    var status by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    TextButton(onClick = {
        dialogHost = suggestedHost
        status = null
        showDialog = true
    }) {
        Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
        Text("جيب الـ Host Key تلقائي من السيرفر")
    }
    status?.let {
        Text(it, fontSize = 12.sp,
            color = if (it.startsWith("تم")) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { if (!loading) showDialog = false },
            title = { Text("جيب Host Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("هيتم الاتصال بالسيرفر على المنفذ ده مباشرة (عادةً 22) بس عشان نقرا بصمة المفتاح، من غير تسجيل دخول.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(dialogHost, { dialogHost = it }, label = { Text("Server Host/IP") },
                        singleLine = true, enabled = !loading, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(dialogPort, { dialogPort = it }, label = { Text("Port") },
                        singleLine = true, enabled = !loading,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth())
                    if (loading) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("بيتجلب...", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !loading, onClick = {
                    val host = dialogHost.trim()
                    val port = dialogPort.trim().toIntOrNull() ?: 22
                    if (host.isEmpty()) {
                        status = "اكتب عنوان السيرفر الأول"
                        return@TextButton
                    }
                    loading = true
                    scope.launch {
                        val result = try {
                            val fp = withContext(Dispatchers.IO) { HostKeyFetcher.fetch(host, port) }
                            Result.success(fp)
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        loading = false
                        result.onSuccess { fp ->
                            onChange(p.copy(hostKeyFingerprint = fp))
                            status = "تم ✓ اتسجلت في الخانة فوق"
                            showDialog = false
                        }.onFailure { e ->
                            status = "فشل الاتصال: ${e.message ?: "خطأ غير معروف"}"
                        }
                    }
                }) { Text("جيب") }
            },
            dismissButton = {
                TextButton(enabled = !loading, onClick = { showDialog = false }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun ShadowsocksFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    Text("Shadowsocks ملفوف جوه TLS (v2ray-plugin) — اتصال مباشر بالسيرفر مع اسم SNI تقدر تغيّره.",
        color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp)
    OutlinedTextField(p.ssServer, { onChange(p.copy(ssServer = it)) }, label = { Text("Server IP") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssPort.toString(), { onChange(p.copy(ssPort = it.toIntOrNull() ?: p.ssPort)) }, label = { Text("Port") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssSni, { onChange(p.copy(ssSni = it)) }, label = { Text("SNI (اسم الدومين المزوّر)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssPassword, { onChange(p.copy(ssPassword = it)) }, label = { Text("Password") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssMethod, { onChange(p.copy(ssMethod = it)) }, label = { Text("Method (مثال: aes-256-gcm)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())

    var certStatus by remember { mutableStateOf<String?>(null) }
    var certLoading by remember { mutableStateOf(false) }
    val certScope = rememberCoroutineScope()

    TextButton(enabled = !certLoading, onClick = {
        val host = p.ssServer.trim()
        val port = p.ssPort
        val sni = p.ssSni.trim()
        if (host.isEmpty() || sni.isEmpty()) {
            certStatus = "املأ Server IP والـ SNI الأول"
            return@TextButton
        }
        certLoading = true
        certStatus = null
        certScope.launch {
            val result = try {
                val raw = withContext(Dispatchers.IO) { TlsCertFetcher.fetch(host, port, sni) }
                Result.success(raw)
            } catch (e: Exception) {
                Result.failure(e)
            }
            certLoading = false
            result.onSuccess { raw ->
                onChange(p.copy(ssCertRaw = raw))
                certStatus = "تم ✓ الشهادة اتسجلت"
            }.onFailure { e ->
                certStatus = "فشل: ${e.message ?: "خطأ غير معروف"}"
            }
        }
    }) {
        Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
        Text(if (certLoading) "بيتجلب..." else "جيب شهادة TLS تلقائي من السيرفر")
    }
    certStatus?.let {
        Text(it, fontSize = 12.sp,
            color = if (it.startsWith("تم")) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
    }
    if (p.ssCertRaw.isBlank()) {
        Text("⚠️ لازم تجيب الشهادة قبل ما توصل، وإلا الاتصال هيفشل بصمت",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
    }
}

/** VLESS + WebSocket — نفس سكة SSH-Proxy-Payload (payfort/Cloudflare) بس بمحرّك Xray */
@Composable
private fun VlessFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    val tls = p.vSecurity.equals("tls", true)
    OutlinedTextField(p.vServer, { onChange(p.copy(vServer = it.trim())) },
        label = { Text("Address (زي www.payfort.com أو IP Cloudflare)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.vPort.toString(), { onChange(p.copy(vPort = it.toIntOrNull() ?: p.vPort)) }, label = { Text("Port") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    val smart = p.protocol == ProtocolType.SMART
    if (p.protocol == ProtocolType.VLESS || smart) {
        OutlinedTextField(p.vUuid, { onChange(p.copy(vUuid = it.trim())) }, label = { Text("UUID (VLESS)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    if (p.protocol == ProtocolType.TROJAN || smart) {
        OutlinedTextField(p.vPassword, { onChange(p.copy(vPassword = it.trim())) }, label = { Text("Password (Trojan)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    SimpleDropdown("Transport", "ws", listOf("ws")) {}
    OutlinedTextField(p.vHost, { onChange(p.copy(vHost = it.trim())) }, label = { Text("Host (e.g. snitunnel.site)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.vPath, { onChange(p.copy(vPath = it.trim())) },
        label = { Text(if (smart) "Path (VLESS)" else "Path") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    if (smart) {
        OutlinedTextField(p.vTrojanPath, { onChange(p.copy(vTrojanPath = it.trim())) }, label = { Text("Path (Trojan)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    SimpleDropdown("Security", if (tls) "tls" else "none", listOf("none", "tls")) { sec ->
        val newPort = when {
            sec == "tls" && p.vPort == 80 -> 443
            sec == "none" && p.vPort == 443 -> 80
            else -> p.vPort
        }
        onChange(p.copy(vSecurity = sec, vPort = newPort))
    }
    if (tls) {
        OutlinedTextField(p.vSni, { onChange(p.copy(vSni = it.trim())) }, label = { Text("SNI") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
    }
    CheckRow(p.vMux, "Mux (تجميع الاتصالات — أسرع في فتح الصفحات)") { onChange(p.copy(vMux = it)) }
    OutlinedTextField(p.vPayload, { onChange(p.copy(vPayload = it)) },
        label = { Text("Payload قبل الاتصال (اختياري)") },
        supportingText = { Text("سيبها فاضية عادةً. لو الشبكة بتقفل، حط نفس payload بتاع ssh80 — بيتبعت قبل Xray") },
        minLines = 1, maxLines = 3, modifier = Modifier.fillMaxWidth())
    BackupAddressesField(p, onChange)
    VlessCloudflareScan(p, onChange)
}

/** عناوين احتياطية — تتجرّب كلها بالتوازي مع العنوان الأساسي، والأسرع هو اللي بيتوصل */
@Composable
private fun BackupAddressesField(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    val n = com.redteam.snitunnel.net.AddressPool.parse(p.backupAddresses).size
    OutlinedTextField(p.backupAddresses, { onChange(p.copy(backupAddresses = it)) },
        label = { Text("عناوين احتياطية (سطر لكل عنوان)") },
        supportingText = { Text(if (n == 0) "اختياري — لو فيه عناوين بتتجرّب كلها مع بعض وبيتوصل بالأسرع"
                                else "$n عنوان احتياطي — بيتجرّبوا بالتوازي مع العنوان الأساسي") },
        minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
}

/** زرار: حط كل العناوين اللي اشتغلت في الفحص في خانة العناوين الاحتياطية */
@Composable
private fun SaveWorkingButton(working: List<String>, p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    if (working.isEmpty()) return
    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
        val merged = (com.redteam.snitunnel.net.AddressPool.parse(p.backupAddresses) + working).distinct()
        onChange(p.copy(backupAddresses = merged.joinToString("\n")))
    }) { Text("حط الـ ${working.size} الشغالين في العناوين الاحتياطية") }
}

@Composable
private fun VlessCloudflareScan(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Pair<String, TestResult>>>(emptyList()) }
    OutlinedButton(enabled = !running, modifier = Modifier.fillMaxWidth(), onClick = {
        running = true; results = emptyList()
        scope.launch { results = ServerTester.scanCloudflareVless(p); running = false }
    }) {
        if (running) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("بجرّب ${ServerTester.scanList(p).size} عنوان في نفس الوقت...")
        } else Text("فحص العناوين (${ServerTester.scanList(p).size})")
    }
    if (results.isNotEmpty()) {
        val okCount = results.count { it.second.ok }
        Text(if (okCount > 0) "شغال $okCount من ${results.size} — اضغط على عنوان عشان يتحط في Address"
             else "ولا عنوان اشتغل على الشبكة دي",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SaveWorkingButton(results.filter { it.second.ok }.map { it.first }, p, onChange)
        results.filter { it.second.ok }.forEach { (ip, r) ->
            Row(
                Modifier.fillMaxWidth()
                    .then(if (r.ok) Modifier.clickable { onChange(p.copy(vServer = ip)) } else Modifier)
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text((if (r.ok) "✅ " else "❌ ") + ip, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(if (r.ok) "${r.totalMs}ms" else "فشل", fontSize = 12.sp,
                    color = if (r.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                if (p.vServer == ip) Text("  ✓", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun VProtoFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    Text("البروتوكول ده لسه قيد التفعيل — تقدر تحفظ الإعدادات دلوقتي.",
        color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp)
    OutlinedTextField(p.vServer, { onChange(p.copy(vServer = it)) }, label = { Text("Server") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.vPort.toString(), { onChange(p.copy(vPort = it.toIntOrNull() ?: p.vPort)) }, label = { Text("Port") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.vUuid, { onChange(p.copy(vUuid = it)) }, label = { Text("UUID") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.vPath, { onChange(p.copy(vPath = it)) }, label = { Text("Path") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.vSecurity, { onChange(p.copy(vSecurity = it)) }, label = { Text("Security (tls/none)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
}
