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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.vpn.SshVpnService

private const val DEFAULT_FP = "SHA256:5vhD/JbpdV7uoHf5hociI8nVSLpmZXsOBraJUy1ORec"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
    val prefs = remember { ctx.getSharedPreferences("tunnel", Context.MODE_PRIVATE) }
    val status by VpnStateHolder.status.collectAsStateWithLifecycle()
    val message by VpnStateHolder.message.collectAsStateWithLifecycle()

    var ip by remember { mutableStateOf(prefs.getString("ip", "") ?: "") }
    var port by remember { mutableStateOf(prefs.getString("port", "443") ?: "443") }
    var user by remember { mutableStateOf(prefs.getString("user", "") ?: "") }
    var pass by remember { mutableStateOf("") }
    var sni by remember { mutableStateOf(prefs.getString("sni", "www.microsoft.com") ?: "www.microsoft.com") }
    var fp by remember { mutableStateOf(prefs.getString("fp", DEFAULT_FP) ?: DEFAULT_FP) }
    
    // متغيرات وضع WebSocket
    var wsMode by remember { mutableStateOf(prefs.getBoolean("ws_mode", false)) }
    var wsUrl by remember { mutableStateOf(prefs.getString("ws_url", "") ?: "") }

    // متغيرات وضع HTTP Payload (الجديد)
    var httpMode by remember { mutableStateOf(prefs.getBoolean("http_mode", false)) }
    var httpPayload by remember { mutableStateOf(prefs.getString("httpPayload", "CONNECT [host_port] HTTP/1.1[crlf]Host: [custom_host][crlf][crlf]") ?: "") }
    var customHost by remember { mutableStateOf(prefs.getString("customHost", "www.freesite.com") ?: "") }
    var customSni by remember { mutableStateOf(prefs.getString("customSni", "checkout.payfort.com") ?: "") }
    var customPort by remember { mutableStateOf(prefs.getString("customPort", "80") ?: "80") }

    fun buildConnectIntent() = Intent(ctx, SshVpnService::class.java).apply {
        action = SshVpnService.ACTION_CONNECT
        putExtra("ip", ip.trim())
        putExtra("port", port.trim().toIntOrNull() ?: 443)
        putExtra("user", user.trim())
        putExtra("pass", pass)
        putExtra("sni", sni.trim())
        putExtra("fp", fp.trim())
        
        // تحديد وضع الاتصال
        putExtra("transport", when {
            wsMode -> "ws"
            httpMode -> "payload"
            else -> "sni"
        })
        
        putExtra("wsUrl", wsUrl.trim())
        
        // بيانات الـ HTTP Payload
        putExtra("httpPayload", httpPayload)
        putExtra("customHost", customHost.trim())
        putExtra("customSni", customSni.trim())
        putExtra("customPort", customPort.trim().toIntOrNull() ?: 80)
    }

    fun launchService() {
        prefs.edit()
            .putString("ip", ip.trim()).putString("port", port.trim())
            .putString("user", user.trim()).putString("sni", sni.trim())
            .putString("fp", fp.trim())
            .putBoolean("ws_mode", wsMode).putString("ws_url", wsUrl.trim())
            .putBoolean("http_mode", httpMode)
            .putString("httpPayload", httpPayload).putString("customHost", customHost.trim())
            .putString("customSni", customSni.trim()).putString("customPort", customPort.trim())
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

        // اختيار وضع الاتصال
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !wsMode && !httpMode, onClick = { wsMode = false; httpMode = false }, enabled = editable,
                label = { Text("SNI") }, modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = wsMode, onClick = { wsMode = true; httpMode = false }, enabled = editable,
                label = { Text("WS") }, modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = httpMode, onClick = { wsMode = false; httpMode = true }, enabled = editable,
                label = { Text("HTTP") }, modifier = Modifier.weight(1f)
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

        // الحقول اللي بتظهر حسب الوضع المختار
        if (!wsMode && !httpMode) {
            OutlinedTextField(ip, { ip = it }, label = { Text("Server IP") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(port, { port = it }, label = { Text("Port") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(sni, { sni = it }, label = { Text("SNIs (مفصولة بفاصلة)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
        } else if (wsMode) {
            OutlinedTextField(wsUrl, { wsUrl = it }, label = { Text("wss://vpn.domain.com/tun") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
        } else if (httpMode) {
            OutlinedTextField(ip, { ip = it }, label = { Text("Server IP") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(customPort, { customPort = it }, label = { Text("Port (e.g. 80)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(httpPayload, { httpPayload = it }, label = { Text("HTTP Payload") },
                modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(customHost, { customHost = it }, label = { Text("Custom Host") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
            OutlinedTextField(customSni, { customSni = it }, label = { Text("Custom SNI") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = editable)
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
    }
}
