package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.redteam.snitunnel.net.HostKeyFetcher
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerCredentials
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SecretField
import com.redteam.snitunnel.ui.components.SectionCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** قائمة Server Profiles: بيانات السيرفرات الثابتة التي تُستخدم في كل إعدادات الاتصال */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CredentialsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val repo = remember { CredentialsRepository(ctx) }
    val store = remember { ProfileStore.get(ctx) }
    var list by remember { mutableStateOf(emptyList<ServerCredentials>()) }
    var editing by remember { mutableStateOf<ServerCredentials?>(null) }
    var pendingDelete by remember { mutableStateOf<ServerCredentials?>(null) }
    LaunchedEffect(Unit) { repo.seedFrom(store.profiles.value); list = repo.loadAll() }

    editing?.let { c ->
        CredentialEditor(c, onCancel = { editing = null }, onSave = { repo.upsert(it); list = repo.loadAll(); editing = null })
        return
    }

    pendingDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete Server Profile?") },
            text = { Text("سيُحذف «${d.name}». إعدادات الاتصال الحالية تحتفظ بالبيانات المنسوخة إليها.") },
            confirmButton = { TextButton(onClick = { repo.delete(d.id); list = repo.loadAll(); pendingDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text("Server Profiles") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { editing = ServerCredentials(name = "Server ${list.size + 1}") },
                icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add") })
        }
    ) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint("اكتب بيانات السيرفر مرة واحدة هنا، ثم اخترها من قائمة Server Profile عند إنشاء أي إعداد اتصال.")
            if (list.isEmpty()) Hint("لا توجد ملفات بعد. اضغط Add لإنشاء ملف.")
            list.forEach { c ->
                Card(Modifier.fillMaxWidth().clickable { editing = c }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Dns, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleMedium)
                            Text(c.domain.ifBlank { c.serverIp }, fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(listOfNotNull(
                                "SSH".takeIf { c.sshUser.isNotBlank() && c.sshPass.isNotBlank() },
                                "Host Key".takeIf { c.hostKey.isNotBlank() },
                                "VLESS".takeIf { c.vlessUuid.isNotBlank() },
                                "Trojan".takeIf { c.trojanPass.isNotBlank() },
                                "Shadowsocks".takeIf { c.ssKey.isNotBlank() },
                                "DNSTT".takeIf { c.dnsttPubkey.isNotBlank() },
                                "Hysteria2".takeIf { c.hyPassword.isNotBlank() }
                            ).joinToString(" · ").ifBlank { "Empty" }, fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.tertiary)
                        }
                        IconButton(onClick = { pendingDelete = c }) { Icon(Icons.Filled.Delete, null) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CredentialEditor(initial: ServerCredentials, onCancel: () -> Unit, onSave: (ServerCredentials) -> Unit) {
    var c by remember { mutableStateOf(initial) }
    val scope = rememberCoroutineScope()
    var fetching by remember { mutableStateOf(false) }
    var fetchMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text(c.name.ifBlank { "Server Profile" }) },
            navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = { TextButton(onClick = { onSave(c) }) { Text("Save") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Server", Icons.Filled.Dns) {
                Field("Name", c.name) { c = c.copy(name = it) }
                Field("Domain", c.domain, "النطاق المربوط بـ Cloudflare، مثل snitunnel.site") { c = c.copy(domain = it.trim()) }
                Field("Server IP", c.serverIp, "عنوان السيرفر المباشر — يُستخدم لجلب Host Key") { c = c.copy(serverIp = it.trim()) }
            }
            SectionCard("SSH", Icons.Filled.Terminal) {
                Field("Username", c.sshUser) { c = c.copy(sshUser = it.trim()) }
                SecretField("Password", c.sshPass, { c = c.copy(sshPass = it) })
                Field("Host Key (SHA256)", c.hostKey) { c = c.copy(hostKey = it.trim()) }
                OutlinedButton(enabled = !fetching && c.serverIp.isNotBlank(), onClick = {
                    fetching = true; fetchMsg = null
                    scope.launch {
                        fetchMsg = try {
                            val fp = withContext(Dispatchers.IO) { HostKeyFetcher.fetch(c.serverIp, 22) }
                            c = c.copy(hostKey = fp); true to "تم جلب البصمة بنجاح."
                        } catch (e: Exception) { false to "تعذّر الاتصال بالسيرفر: ${e.message ?: ""}" }
                        fetching = false
                    }
                }) {
                    Icon(Icons.Filled.Key, null); Spacer(Modifier.width(8.dp))
                    Text(if (fetching) "Fetching…" else "Fetch Host Key")
                }
                if (c.serverIp.isBlank()) Hint("أدخل Server IP أولاً لجلب البصمة تلقائياً.")
                fetchMsg?.let { (ok, m) -> Hint(m, error = !ok) }
            }
            SectionCard("Xray", Icons.Filled.Bolt) {
                SecretField("VLESS UUID", c.vlessUuid, { c = c.copy(vlessUuid = it.trim()) },
                    hint = "على السيرفر: cat /etc/vless-ws-uuid.txt")
                SecretField("Trojan Password", c.trojanPass, { c = c.copy(trojanPass = it.trim()) },
                    hint = "على السيرفر: cat /etc/trojan-ws-pass.txt")
                SecretField("Shadowsocks 2022 Key", c.ssKey, { c = c.copy(ssKey = it.trim()) },
                    hint = "على السيرفر: cat /etc/ss-ws-key.txt")
            }
            SectionCard("Hysteria2", Icons.Filled.Speed, collapsible = true, initiallyExpanded = c.hyPassword.isBlank()) {
                SecretField("Password", c.hyPassword, { c = c.copy(hyPassword = it.trim()) },
                    hint = "آخر سطور hy2-setup.sh على السيرفر (PASSWORD=…)")
                Field("بصمة الشهادة (pinSHA256)", c.hyPin, "PIN=… من آخر hy2-setup.sh") { c = c.copy(hyPin = it.trim()) }
                Field("تنقّل البورتات", c.hyHop, "HOP=… من آخر hy2-setup.sh (مثلاً 20000-40000)") { c = c.copy(hyHop = it.trim()) }
            }
            SectionCard("DNSTT", Icons.Filled.Public, collapsible = true, initiallyExpanded = false) {
                Field("Nameserver", c.dnsttNameserver, "مثل t.snitunnel.site") { c = c.copy(dnsttNameserver = it.trim()) }
                Field("Public Key", c.dnsttPubkey) { c = c.copy(dnsttPubkey = it.trim()) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Field(label: String, value: String, hint: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true,
        supportingText = hint?.let { { Text(it, fontSize = 11.sp) } }, modifier = Modifier.fillMaxWidth())
}
