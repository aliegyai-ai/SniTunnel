package com.redteam.snitunnel

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.vpn.SshVpnService

private const val DEFAULT_FP = "SHA256:5vhD/JbpdV7uoHf5hociI8nVSLpmZXsOBraJUy1ORec"
private const val DEFAULT_SNI = "www.microsoft.com, zero.facebook.com, m.twitter.com"

/** عناوين Cloudflare edge بديلة — للتجربة لو IP معيّن متحجّب (مش كلهم هيشتغلوا، جرّب لحد ما تلاقي اللي يعدي) */
private val ALT_CF_IPS = listOf(
    "104.16.0.1", "104.17.0.1", "104.18.0.1", "104.19.0.1", "104.20.0.1",
    "104.21.0.1", "104.24.0.1", "172.64.0.1", "172.67.0.1", "188.114.96.1"
)

/** بيقسّم نص الـ SNIs المفصولة بفاصلة، يشيل الفاضي والمسافات، ويرجّعه نص نضيف */
private fun cleanSniCsv(raw: String): String =
    raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        AppLog.i("App", "—— التطبيق اتفتح ——")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { VpnScreen() }
            }
        }
    }
}

@Composable
fun VpnScreen() {
    val ctx = LocalContext.current
    // بنحفظ الإعدادات (ما عدا الباسورد) عشان ما تكتبهاش كل مرة
    val prefs = remember { ctx.getSharedPreferences("tunnel", Context.MODE_PRIVATE) }
    val status by VpnStateHolder.status.collectAsStateWithLifecycle()
    val message by VpnStateHolder.message.collectAsStateWithLifecycle()

    var ip by remember { mutableStateOf(prefs.getString("ip", "") ?: "") }
    var port by remember { mutableStateOf(prefs.getString("port", "443") ?: "443") }
    var user by remember { mutableStateOf(prefs.getString("user", "") ?: "") }
    var pass by remember { mutableStateOf("") }
    var sni by remember { mutableStateOf(prefs.getString("sni", DEFAULT_SNI) ?: DEFAULT_SNI) }
    var fp by remember { mutableStateOf(prefs.getString("fp", DEFAULT_FP) ?: DEFAULT_FP) }
    // false = SNI مباشر، true = WebSocket ورا CDN
    var wsMode by remember { mutableStateOf(prefs.getBoolean("ws_mode", false)) }
    var wsUrl by remember { mutableStateOf(prefs.getString("ws_url", "") ?: "") }
    var wsIp by remember { mutableStateOf(prefs.getString("ws_ip", "") ?: "") }
    var wsDns by remember { mutableStateOf(prefs.getString("ws_dns", "") ?: "") }
    var wsFragment by remember { mutableStateOf(prefs.getBoolean("ws_fragment", false)) }

    fun buildConnectIntent() = Intent(ctx, SshVpnService::class.java).apply {
        action = SshVpnService.ACTION_CONNECT
        putExtra("ip", ip.trim())
        putExtra("port", port.trim().toIntOrNull() ?: 443)
        putExtra("user", user.trim())
        putExtra("pass", pass)
        putExtra("sni", cleanSniCsv(sni))
        putExtra("fp", fp.trim())
        putExtra("transport", if (wsMode) "ws" else "sni")
        putExtra("wsUrl", wsUrl.trim())
        putExtra("wsIp", wsIp.trim())
        putExtra("wsDns", wsDns.trim())
        putExtra("wsFragment", wsFragment)
    }

    fun launchService() {
        prefs.edit()
            .putString("ip", ip.trim()).putString("port", port.trim())
            .putString("user", user.trim()).putString("sni", cleanSniCsv(sni))
            .putString("fp", fp.trim())
            .putBoolean("ws_mode", wsMode).putString("ws_url", wsUrl.trim())
            .putString("ws_ip", wsIp.trim()).putString("ws_dns", wsDns.trim())
            .putBoolean("ws_fragment", wsFragment)
            .apply()
        val i = buildConnectIntent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
        else ctx.startService(i)
    }

    val vpnPrepareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) launchService()
    }

    fun onConnect() {
        val prep = VpnService.prepare(ctx)
        if (prep != null) vpnPrepareLauncher.launch(prep) else launchService()
    }

    fun onDisconnect() {
        ctx.startService(Intent(ctx, SshVpnService::class.java).apply {
            action = SshVpnService.ACTION_DISCONNECT
        })
    }

    val connected = status == VpnStatus.CONNECTED
    val busy = status == VpnStatus.CONNECTING
    val editable = !connected && !busy

    Column(
        Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("SNI Tunnel (SSH/TLS 443)", style = MaterialTheme.typography.headlineSmall)

        val statusColor = when (status) {
            VpnStatus.CONNECTED -> Color(0xFF4CAF50)
            VpnStatus.ERROR -> Color(0xFFE53935)
            VpnStatus.CONNECTING -> Color(0xFFFFB300)
            else -> Color.Gray
        }
        Card {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("● ", color = statusColor)
                Text(message)
            }
        }

        // اختيار طريقة النقل
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !wsMode, onClick = { wsMode = false }, enabled = editable,
                label = { Text("SNI مباشر") }, modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = wsMode, onClick = { wsMode = true }, enabled = editable,
                label = { Text("WebSocket (CDN)") }, modifier = Modifier.weight(1f)
            )
        }

        OutlinedTextField(user, { user = it }, label = { Text("Username") },
            singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
        OutlinedTextField(pass, { pass = it }, label = { Text("Password") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(), enabled = editable)
        OutlinedTextField(fp, { fp = it }, label = { Text("Host Key (SHA256)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)

        if (!wsMode) {
            OutlinedTextField(ip, { ip = it }, label = { Text("Server IP") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(port, { port = it }, label = { Text("Port") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(sni, { sni = it }, label = { Text("SNIs (مفصولة بفاصلة)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
        } else {
            OutlinedTextField(wsUrl, { wsUrl = it }, label = { Text("wss://vpn.domain.com/tun") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)

            OutlinedTextField(wsIp, { wsIp = it },
                label = { Text("IP ثابت بدل DNS (اختياري، مفصول بفاصلة)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)

            // اقتراحات IP بديلة من شبكة Cloudflare — للتجربة لو IP معيّن محجوب
            Text("جرّب IP بديل:", fontSize = 12.sp, color = Color.Gray)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ALT_CF_IPS) { ip ->
                    AssistChip(
                        onClick = { if (editable) wsIp = ip },
                        label = { Text(ip, fontSize = 11.sp) }
                    )
                }
            }

            OutlinedTextField(wsDns, { wsDns = it },
                label = { Text("DNS مخصص (اختياري، زي 1.1.1.1)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("تجزئة TLS (تجريبي، لو الاتصال بيتقطع بعد ما يبدأ)", fontSize = 12.sp)
                Switch(checked = wsFragment, onCheckedChange = { wsFragment = it }, enabled = editable)
            }
        }

        Spacer(Modifier.height(8.dp))

        if (connected || busy) {
            Button(onClick = { onDisconnect() }, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935))) {
                Text(if (busy) "إلغاء" else "قطع الاتصال")
            }
        } else {
            val ready = user.isNotBlank() && pass.isNotEmpty() &&
                if (wsMode) wsUrl.trim().startsWith("wss://") else ip.isNotBlank()
            Button(onClick = { onConnect() }, modifier = Modifier.fillMaxWidth(), enabled = ready) {
                Text("اتصال")
            }
        }

        LogPanel()
    }
}
