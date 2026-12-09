package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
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
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile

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
            OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("اسم البروفايل") },
                singleLine = true, modifier = Modifier.fillMaxWidth())

            Text("البروتوكول", style = MaterialTheme.typography.titleMedium)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ProtocolType.values().forEach { proto ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = p.protocol == proto, onClick = { p = p.copy(protocol = proto) })
                        Text(proto.label + if (!proto.implemented) "  (قريباً)" else "",
                            color = if (!proto.implemented) MaterialTheme.colorScheme.secondary else Color.Unspecified)
                    }
                }
            }

            HorizontalDivider()

            when (p.protocol) {
                ProtocolType.SSH_SNI -> SshSniFields(p) { p = it }
                ProtocolType.SSH_WS -> SshWsFields(p) { p = it }
                ProtocolType.SHADOWSOCKS -> ShadowsocksFields(p) { p = it }
                ProtocolType.VLESS, ProtocolType.VMESS -> VProtoFields(p) { p = it }
            }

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
    CredFields(p, onChange)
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
    CredFields(p, onChange)
}

@Composable
private fun CredFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    OutlinedTextField(p.username, { onChange(p.copy(username = it)) }, label = { Text("Username") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.password, { onChange(p.copy(password = it)) }, label = { Text("Password") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.hostKeyFingerprint, { onChange(p.copy(hostKeyFingerprint = it)) },
        label = { Text("Host Key (SHA256)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun ShadowsocksFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    Text("البروتوكول ده لسه قيد التفعيل — تقدر تحفظ الإعدادات دلوقتي.",
        color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp)
    OutlinedTextField(p.ssServer, { onChange(p.copy(ssServer = it)) }, label = { Text("Server") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssPort.toString(), { onChange(p.copy(ssPort = it.toIntOrNull() ?: p.ssPort)) }, label = { Text("Port") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssPassword, { onChange(p.copy(ssPassword = it)) }, label = { Text("Password") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(p.ssMethod, { onChange(p.copy(ssMethod = it)) }, label = { Text("Method (مثال: aes-256-gcm)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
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
