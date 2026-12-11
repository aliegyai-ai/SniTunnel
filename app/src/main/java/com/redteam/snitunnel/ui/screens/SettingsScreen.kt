package com.redteam.snitunnel.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: (() -> Unit)? = null, onOpenApps: () -> Unit, onOpenProfiles: () -> Unit = {}) {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var mtu by remember { mutableStateOf(s.mtu.toString()) }
    var dns by remember { mutableStateOf(s.vpnDns) }
    var blockV6 by remember { mutableStateOf(s.blockIpv6) }
    var lan by remember { mutableStateOf(s.bypassLan) }
    var mode by remember { mutableStateOf(s.perAppMode) }
    var confirm by remember { mutableStateOf(s.confirmDelete) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    var batteryOk by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = {
            onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }
        })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {

            Text("الشبكة", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(mtu, { mtu = it; it.toIntOrNull()?.let { v -> s.mtu = v } },
                label = { Text("MTU (1280–1500)") },
                supportingText = { Text("1400 مناسب لأغلب الشبكات. لو صفحات بتعلّق جرّب 1300") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(dns, { dns = it; s.vpnDns = it },
                label = { Text("DNS للـ VPN (اختياري)") },
                supportingText = { Text("فاضي = تلقائي. مثال: 1.1.1.1 أو 8.8.8.8") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Toggle("اقفل IPv6 (يمنع تسريب الاتصال برّه النفق)", blockV6) { blockV6 = it; s.blockIpv6 = it }
            Toggle("استثني الشبكة المحلية (الراوتر والأجهزة في البيت)", lan) { lan = it; s.bypassLan = it }

            HorizontalDivider()
            Text("Lite Mode", style = MaterialTheme.typography.titleMedium)
            Text("يمنع QUIC ويستخدم DNS يحجب الإعلانات، فيوفّر الأنبوبة الضيقة للمراسلة والتصفح.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var lite by remember { mutableStateOf(s.liteMode) }
            listOf("dnstt" to "Auto — مع DNSTT فقط", "always" to "Always — دائماً", "off" to "Off — متوقف").forEach { (k, label) ->
                Row(Modifier.fillMaxWidth().clickable { lite = k; s.liteMode = k }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(lite == k, { lite = k; s.liteMode = k }); Text(label)
                }
            }

            HorizontalDivider()
            Text("التطبيقات (Per-app proxy)", style = MaterialTheme.typography.titleMedium)
            listOf("off" to "كل التطبيقات تعدّي من النفق",
                "include" to "التطبيقات المختارة بس",
                "exclude" to "الكل ما عدا التطبيقات المختارة").forEach { (k, label) ->
                Row(Modifier.fillMaxWidth().clickable { mode = k; s.perAppMode = k },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(mode == k, { mode = k; s.perAppMode = k }); Text(label)
                }
            }
            if (mode != "off") {
                OutlinedButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                    Text("اختار التطبيقات (${s.perAppList.size} مختار)")
                }
            }
            Text("التغييرات دي بتتطبق في الاتصال الجاي", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            Text("عام", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onOpenProfiles, modifier = Modifier.fillMaxWidth()) { Text("Server Profiles") }
            Toggle("اسأل قبل مسح سيرفر", confirm) { confirm = it; s.confirmDelete = it }
            var boot by remember { mutableStateOf(s.connectOnBoot) }
            Toggle("اتصل تلقائياً عند تشغيل الهاتف", boot) { boot = it; s.connectOnBoot = it }
            Text("يمكنك أيضاً إضافة زر SNI Tunnel إلى الإعدادات السريعة، أو الضغط مطولاً على أيقونة التطبيق للاتصال بلمسة.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${ctx.packageName}")))
                } catch (_: Exception) {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }) {
                Text(if (batteryOk) "✅ التطبيق مستثنى من توفير البطارية" else "استثني التطبيق من توفير البطارية (يمنع قفل النفق)")
            }
            LaunchedEffect(Unit) { batteryOk = pm.isIgnoringBatteryOptimizations(ctx.packageName) }
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(value, onChange)
    }
}
