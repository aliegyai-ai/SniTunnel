package com.redteam.snitunnel.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.formatBytes
import com.redteam.snitunnel.formatDuration
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandSurface
import com.redteam.snitunnel.ui.theme.BrandWarn
import com.redteam.snitunnel.vpn.SshVpnService
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(onOpenServers: () -> Unit, onOpenLogs: () -> Unit, onOpenSettings: () -> Unit = {}, onAdd: () -> Unit = onOpenServers) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val active = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()

    val status by VpnStateHolder.status.collectAsStateWithLifecycle()
    val message by VpnStateHolder.message.collectAsStateWithLifecycle()
    val stats by VpnStateHolder.stats.collectAsStateWithLifecycle()

    val connected = status == VpnStatus.CONNECTED
    // ذاكرة الشبكة: حالة السيرفر الحالي هنا + أنجح بديل (بتتحدث مع كل تغيّر في الحالة)
    val netInfo = remember(status, activeId, profiles) {
        val (key, label) = com.redteam.snitunnel.NetworkMemory.current(ctx)
        val st = active?.let { com.redteam.snitunnel.NetworkMemory.stat(ctx, it.id, key) }
        val best = com.redteam.snitunnel.NetworkMemory.best(ctx, profiles.map { it.id }, key)
            ?.takeIf { it != active?.id }?.let { id -> profiles.firstOrNull { it.id == id } }
        Triple(label, st, best)
    }
    val busy = status == VpnStatus.CONNECTING
    val hunt by com.redteam.snitunnel.net.ConnectionHunter.state.collectAsStateWithLifecycle()

    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(stats.connectedSinceMs) {
        while (stats.connectedSinceMs > 0) { now = System.currentTimeMillis(); delay(1000) }
    }

    fun launchService() {
        val p = active ?: return
        val i = Intent(ctx, SshVpnService::class.java).apply {
            action = SshVpnService.ACTION_CONNECT
            putExtra("profileJson", p.toJson().toString())
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) ctx.startForegroundService(i)
        else ctx.startService(i)
    }

    val vpnPrepareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> if (result.resultCode == Activity.RESULT_OK) launchService() }

    fun onConnect() {
        val prep = VpnService.prepare(ctx)
        if (prep != null) vpnPrepareLauncher.launch(prep) else launchService()
    }

    fun onDisconnect() {
        ctx.startService(Intent(ctx, SshVpnService::class.java).apply { action = SshVpnService.ACTION_DISCONNECT })
    }

    val statusColor = when (status) {
        VpnStatus.CONNECTED -> BrandSuccess
        VpnStatus.ERROR -> BrandError
        VpnStatus.CONNECTING -> BrandWarn
        else -> Color.Gray
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("SNI Tunnel", style = MaterialTheme.typography.headlineSmall)
            Row {
                IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add server") }
                IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, "Settings") }
            }
        }

        Spacer(Modifier.height(8.dp))

        // بطاقة السيرفر الحالي
        Card(
            onClick = onOpenServers,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
            colors = CardDefaults.cardColors(containerColor = BrandSurface)
        ) {
            Row(Modifier.padding(16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(active?.name ?: "No server — tap to add", style = MaterialTheme.typography.titleMedium)
                    Text(
                        active?.protocol?.label ?: "اضغط لإضافة سيرفر",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text("تغيير ›", color = MaterialTheme.colorScheme.primary)
            }
        }

        // الشبكة الحالية + اقتراح أنجح سيرفر عليها
        Spacer(Modifier.height(8.dp))
        val (netLabel, netStat, bestHere) = netInfo
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.NetworkCheck, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(buildString {
                append(netLabel)
                if (netStat != null && netStat.tried) append(" · ${netStat.ok}/${netStat.ok + netStat.fail} نجاح")
            }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (bestHere != null && !connected && !busy &&
            (netStat == null || netStat.ok == 0 || com.redteam.snitunnel.NetworkMemory.stat(ctx, bestHere.id).score > netStat.score + 10)) {
            Spacer(Modifier.height(6.dp))
            AssistChip(
                onClick = { store.setActive(bestHere.id) },
                label = { Text("الأفضل على هذه الشبكة: ${bestHere.name}", maxLines = 1) },
                leadingIcon = { Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp)) }
            )
        }

        Spacer(Modifier.weight(1f))

        // زرار الاتصال الدائري الكبير
        val pulse = rememberInfiniteTransition(label = "pulse")
        val scale by pulse.animateFloat(
            initialValue = 1f, targetValue = if (busy) 1.08f else 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "scale"
        )
        Box(
            Modifier
                .size(220.dp)
                .background(
                    Brush.radialGradient(listOf(statusColor.copy(alpha = 0.25f), Color.Transparent)),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                onClick = {
                    if (hunt.running) com.redteam.snitunnel.net.ConnectionHunter.stop()
                    else if (active == null) {
                        // مفيش طريقة محددة: لو فيه سيرفر الصيّاد يقدر يشتغل عليه، يدوّر هو
                        val key = com.redteam.snitunnel.net.ConnectionHunter.firstHuntable(ctx)
                        if (key != null) com.redteam.snitunnel.net.ConnectionHunter.start(ctx, key) else onOpenServers()
                    }
                    else if (connected || busy) onDisconnect() else onConnect()
                },
                shape = CircleShape,
                color = BrandSurface,
                border = androidx.compose.foundation.BorderStroke(3.dp, statusColor),
                modifier = Modifier.size(170.dp * (if (busy) scale else 1f))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (busy) {
                        CircularProgressIndicator(color = statusColor, strokeWidth = 3.dp, modifier = Modifier.size(48.dp))
                    } else {
                        Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, tint = statusColor, modifier = Modifier.size(56.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(message, color = statusColor, style = MaterialTheme.typography.titleMedium)
        if (hunt.running) {
            Text("⚡ الصيّاد: ${hunt.status}", fontSize = 12.sp, color = BrandWarn, maxLines = 2)
            Text("${hunt.tried} تجربة · ~${"%.1f".format(hunt.bytes / 1048576.0)} ميجا · اضغط الزرار للإيقاف",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (status == VpnStatus.ERROR && active != null) {
            val key = remember(active.id) { com.redteam.snitunnel.net.ConnectionHunter.serverKeyFor(ctx, active.id) }
            if (key != null) {
                Spacer(Modifier.height(6.dp))
                AssistChip(onClick = { com.redteam.snitunnel.net.ConnectionHunter.start(ctx, key) },
                    label = { Text("ابحث عن طريق يشتغل (Hunter)") },
                    leadingIcon = { Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp)) })
            }
        }
        if (!hunt.running && hunt.winner != null && hunt.serverKey.isNotBlank()) {
            Text("✅ ${hunt.winner}", fontSize = 11.sp, color = BrandSuccess, maxLines = 1)
        }
        if (connected) {
            Text(formatDuration(now - stats.connectedSinceMs), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(Modifier.height(20.dp))

        // إحصائيات سريعة
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            MiniStat("↓ تنزيل", if (connected) "${formatBytes(stats.rxRate)}/s" else "—")
            MiniStat("↑ رفع", if (connected) "${formatBytes(stats.txRate)}/s" else "—")
        }
        com.redteam.snitunnel.DataPlan.status(ctx)?.let { dp ->
            Spacer(Modifier.height(10.dp))
            val fmt = java.text.SimpleDateFormat("d MMM", java.util.Locale.US)
            Text(buildString {
                append("الباقة: ${formatBytes(dp.usedBytes)} / ${formatBytes(dp.quotaBytes)} (${dp.percent}%)")
                dp.runOutAt?.let { if (it < dp.periodEnd) append(" · تنفد حوالي ${fmt.format(java.util.Date(it))}") else append(" · تكفي حتى التجديد") }
            }, fontSize = 12.sp, color = if (dp.warn) BrandWarn else MaterialTheme.colorScheme.onSurfaceVariant)
            if (dp.warn) Text("فعّل Lite Mode من الإعدادات لتقليل الاستهلاك.", fontSize = 11.sp, color = BrandWarn)
        }
        Spacer(Modifier.height(10.dp))
        Text("المجموع ↓ ${formatBytes(stats.rxBytes)} · ↑ ${formatBytes(stats.txBytes)} · إعادة اتصال ${stats.reconnects}",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun MiniStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
