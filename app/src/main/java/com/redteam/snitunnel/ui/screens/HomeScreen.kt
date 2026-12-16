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
import androidx.compose.foundation.clickable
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
import kotlinx.coroutines.launch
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
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(onOpenServers: () -> Unit, onOpenLogs: () -> Unit, onOpenSettings: () -> Unit = {}, onAdd: () -> Unit = onOpenServers,
               onOpenTried: () -> Unit = {}) {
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
    // 2.83: عدّاد انتظار الصيّاد
    LaunchedEffect(hunt.waitUntil) {
        while (hunt.waitUntil > System.currentTimeMillis()) { now = System.currentTimeMillis(); delay(1000) }
        now = System.currentTimeMillis()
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

    val (netLabel, netStat, bestHere) = netInfo
    val hunting = hunt.running
    val orbBg by androidx.compose.animation.animateColorAsState(
        when { connected -> SigLime; hunting || busy -> SigBg; else -> SigSurface }, tween(450), label = "orbBg")
    val orbFg by androidx.compose.animation.animateColorAsState(
        when { connected -> SigOnLime; hunting || busy -> SigLime; status == VpnStatus.ERROR -> BrandError; else -> SigText }, tween(450), label = "orbFg")
    val dotColor = when { connected -> SigLime; hunting || busy -> BrandWarn; status == VpnStatus.ERROR -> BrandError; else -> SigMuted }
    val headline = when {
        connected -> "متصل"
        hunting -> "الصيّاد يبحث…"
        busy -> "جارٍ الاتصال…"
        status == VpnStatus.ERROR -> "الاتصال فشل"
        else -> "اضغط للاتصال"
    }
    val detail = when {
        connected -> active?.protocol?.label.orEmpty()
        hunting -> hunt.status
        busy || status == VpnStatus.ERROR -> message
        else -> "إن كان الطريق مغلقاً فسيجد الصيّاد غيره تلقائياً"
    }

    // 2.83: كارت الصيّاد (بيظهر لوحده، أو تحت أرقام الاتصال لو متصل والصيّاد شغّال في الخلفية)
    @Composable
    fun HuntCard() {
        SigCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("جولة ${hunt.round} · ${hunt.tried} تجربة · ~${"%.1f".format(hunt.bytes / 1048576.0)} ميغابايت",
                    fontSize = 11.sp, color = SigMuted)
                // 2.83: الانتظار + «ابحث الآن» + إيقاف الصيّاد + سبب التخطّي
                if (hunt.waitUntil > now) {
                    val left = ((hunt.waitUntil - now) / 1000).coerceAtLeast(0)
                    val clock = "%d:%02d".format(left / 60, left % 60)
                    Text(if (hunt.waitWhy == "budget") "بلغ البحث حد اليوم على هذه الشبكة — يُستأنف بعد $clock"
                        else "انتهت كل الدوائر دون جديد — الجولة التالية بعد $clock", fontSize = 12.sp, color = BrandWarn)
                }
                if (hunt.skipped.isNotBlank()) Text(hunt.skipped, fontSize = 11.sp, color = SigMuted, maxLines = 2)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hunt.waitUntil > now && hunt.waitWhy != "budget")
                        OutlinedButton(onClick = { com.redteam.snitunnel.net.ConnectionHunter.searchNow() }, modifier = Modifier.weight(1f)) {
                            Text("ابحث الآن")
                        }
                    OutlinedButton(onClick = { com.redteam.snitunnel.net.ConnectionHunter.stop() }, modifier = Modifier.weight(1f)) {
                        Text("أوقف البحث", color = BrandError)
                    }
                }
                // 2.77: الدائرة الحالية
                if (hunt.ring.isNotBlank()) Text(hunt.ring, fontSize = 12.sp, color = SigMuted)
                // 2.79: بصمة الحجب على الشبكة + المحاولات القريبة
                if (hunt.traits.isNotBlank()) Text(hunt.traits, fontSize = 11.sp, color = BrandWarn, maxLines = 3)
                if (hunt.nearMiss > 0) Text("${hunt.nearMiss} نسخة معدّلة من محاولات اقتربت من النجاح", fontSize = 11.sp, color = SigMuted)
                // 2.75: الفحص السريع للقديم + الجديد اللي لقاه
                if (hunt.checked > 0 || hunt.found.isNotEmpty()) {
                    val line = buildString {
                        if (hunt.checkedRoutes > 0) append("القديمة: ${hunt.liveRoutes} من ${hunt.checkedRoutes} طرق تعمل (${hunt.liveCount} نسخ)")
                        if (hunt.found.isNotEmpty()) { if (isNotEmpty()) append(" · "); append("جديدة ✨: ${hunt.found.size}") }
                        if (hunt.cfBlocked) { if (isNotEmpty()) append("\n"); append("Cloudflare مغلق على هذه الشبكة") }
                    }
                    Text(line, fontSize = 12.sp, color = if (hunt.found.isNotEmpty()) SigLime else SigMuted)
                    Text("تعمل الآن ›", fontSize = 12.sp, color = SigLime, modifier = Modifier.clickable { onOpenTried() })
                }
                // 2.72: المرحلة 4 (النجاح الحقيقي) لو شغّالة
                hunt.verify?.let { com.redteam.snitunnel.ui.components.VerifyBox(it) }
                if (hunt.udpNote.isNotBlank()) Text(hunt.udpNote, fontSize = 11.sp, color = BrandWarn)
                if (hunt.preCheck.isNotBlank()) Text(hunt.preCheck, fontSize = 11.sp, color = SigMuted, maxLines = 2)
                HunterToolsPanel(running = true)
                if (hunt.tools.isNotBlank()) Text(hunt.tools, fontSize = 11.sp, color = SigMuted, maxLines = 8)
                hunt.recent.take(4).forEach { a ->
                    key(a.label + a.stage + a.ok) {
                        val line = "${if (a.ok) "✓" else "✗"}  ${a.label}${if (a.note.isNotBlank()) " · " + a.note else ""}"
                        Text(line,
                            style = mono(line), fontSize = 12.sp, maxLines = 1,
                            color = if (a.ok) SigLime else SigMuted, modifier = Modifier.riseIn(0))
                    }
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ---- الرأس ----
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SNI Tunnel", style = MaterialTheme.typography.headlineSmall)
                Text("v${com.redteam.snitunnel.BuildConfig.VERSION_NAME}", style = MonoStyle, fontSize = 12.sp, color = SigMuted)
            }
            IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, "إضافة خادم") }
            IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, "الإعدادات") }
        }

        // ---- الشبكة الحالية ----
        Spacer(Modifier.height(10.dp))
        val netState = com.redteam.snitunnel.ui.components.rememberNetState()
        com.redteam.snitunnel.ui.components.WifiNamePrompt(netState)
        Spacer(Modifier.height(8.dp))
        com.redteam.snitunnel.ui.screens.lab.NetCard(
            net = netState, dotColor = dotColor,
            statLine = netStat?.takeIf { it.tried }?.let { "${it.ok}/${it.ok + it.fail} نجاح" },
            bestHere = bestHere,
            suggest = bestHere != null && !connected && !busy && !hunting &&
                (netStat == null || netStat.ok == 0 || com.redteam.snitunnel.NetworkMemory.stat(ctx, bestHere.id).score > netStat.score + 10),
            onUse = { store.setActive(it) },
            modifier = Modifier.riseIn(0))

        Spacer(Modifier.height(36.dp))

        // ---- زرار الاتصال: رادار وقت الصيد، وبرواز متقطّع بيلف وهو متصل ----
        Box(Modifier.size(232.dp), contentAlignment = Alignment.Center) {
            if (hunting || busy) Radar(232.dp, running = true, rings = 2)
            if (connected) DashedOrbit(222.dp)
            Surface(
                onClick = {
                    // 2.83: الزرار للاتصال وقطعه بس — الصيّاد بيكمّل في الخلفية (إيقافه من الكارت بتاعه)
                    if (active == null) {
                        // مفيش طريقة محددة: لو فيه سيرفر الصيّاد يقدر يشتغل عليه، يدوّر هو
                        if (hunting) com.redteam.snitunnel.net.ConnectionHunter.stop()
                        else {
                            val key = com.redteam.snitunnel.net.ConnectionHunter.firstHuntable(ctx)
                            if (key != null) com.redteam.snitunnel.net.ConnectionHunter.start(ctx, key) else onOpenServers()
                        }
                    }
                    else if (connected || busy) onDisconnect() else onConnect()
                },
                shape = CircleShape,
                color = orbBg,
                border = if (connected) null else androidx.compose.foundation.BorderStroke(1.dp, SigLine),
                modifier = Modifier.size(184.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.PowerSettingsNew, contentDescription = if (connected || busy) "قطع الاتصال" else "اتصال",
                        tint = orbFg, modifier = Modifier.size(52.dp))
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        androidx.compose.animation.AnimatedContent(headline, label = "headline") { h ->
            Text(h, fontSize = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        Text(detail, fontSize = 13.sp, color = SigMuted, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)

        Spacer(Modifier.height(24.dp))

        // ---- الحالة: سجل الصيّاد / الأرقام / السيرفر ----
        when {
            hunting && !connected -> HuntCard()
            connected -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatBox(formatDuration(now - stats.connectedSinceMs), "مدة الاتصال", Modifier.weight(1f).riseIn(0))
                    StatBox("${formatBytes(stats.rxRate)}/s", "↓ تنزيل", Modifier.weight(1f).riseIn(1))
                    StatBox("${formatBytes(stats.txRate)}/s", "↑ رفع", Modifier.weight(1f).riseIn(2))
                }
                // 2.72: عمر التركيبة والاحتياطي (لطرق الصيّاد)
                com.redteam.snitunnel.ui.components.ComboCard(Modifier.riseIn(3))
                // 2.83: الصيّاد شغّال في الخلفية والمستخدم متصل
                if (hunting) HuntCard()
            }
            else -> {
                if (status == VpnStatus.ERROR) {
                    WhyFailed(udpMethod = active?.protocol?.let { it.isHysteria || it.isAwg } == true)
                    Spacer(Modifier.height(10.dp))
                }
                if (status == VpnStatus.ERROR && active != null) {
                    val key = remember(active.id) { com.redteam.snitunnel.net.ConnectionHunter.serverKeyFor(ctx, active.id) }
                    if (key != null) {
                        Button(onClick = { com.redteam.snitunnel.net.ConnectionHunter.start(ctx, key) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                            Text("ابحث عن طريق يشتغل")
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
                if (profiles.isEmpty()) {
                    // 2.74: شاشة البداية لما التطبيق فاضي
                    WelcomeCard(onPair = onOpenTried, onAddLink = onAdd)
                } else {
                    SigCard(Modifier.fillMaxWidth().riseIn(1), onClick = onOpenServers) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(active?.name ?: "لا يوجد خادم — اضغط للإضافة", fontSize = 14.sp,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1)
                                val sub = active?.let { "${it.protocol.label} · ${it.displayAddress()}" } ?: "من الحافظة أو ملف أو رمز QR أو من الخادم"
                                Text(sub,
                                    style = mono(sub), fontSize = 11.sp, color = SigMuted, maxLines = 1)
                            }
                            Text("تغيير ›", color = SigLime, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SigCard(Modifier.fillMaxWidth().riseIn(2), onClick = onOpenTried) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.History, null, tint = SigLime, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text("الطرق المجرَّبة", fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text("›", color = SigLime, fontSize = 14.sp)
                        }
                    }
                    remember(profiles.size) { backupReminder(ctx) }?.let { r ->
                        Spacer(Modifier.height(8.dp))
                        Text(r, fontSize = 12.sp, color = BrandWarn, lineHeight = 16.sp,
                            modifier = Modifier.fillMaxWidth().clickable { onOpenSettings() })
                    }
                }
            }
        }
        if (!hunting && hunt.winner != null && hunt.serverKey.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text("✓ وجد الصيّاد: ${hunt.winner}", fontSize = 12.sp, color = SigLime, maxLines = 1)
            if (hunt.status.isNotBlank() && !hunt.status.startsWith("✅ وجد")) Text(hunt.status, fontSize = 11.sp, color = SigMuted, maxLines = 2)
            if (hunt.tools.isNotBlank()) Text(hunt.tools, fontSize = 11.sp, color = SigMuted, maxLines = 8)
            HunterToolsPanel(running = false)
        }

        // ---- الباقة: شريط بيتملى ----
        com.redteam.snitunnel.DataPlan.status(ctx)?.let { dp ->
            Spacer(Modifier.height(16.dp))
            val fmt = java.text.SimpleDateFormat("d MMM", java.util.Locale.US)
            val barColor = if (dp.warn) BrandWarn else SigLime
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("الباقة", fontSize = 12.sp, color = SigMuted)
                    Spacer(Modifier.weight(1f))
                    Text("${formatBytes(dp.usedBytes)} / ${formatBytes(dp.quotaBytes)}",
                        style = MonoStyle.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr), fontSize = 12.sp)
                    Spacer(Modifier.width(8.dp))
                    Text("${dp.percent}%", style = MonoStyle, fontSize = 12.sp, color = barColor)
                }
                val frac by androidx.compose.animation.core.animateFloatAsState((dp.percent / 100f).coerceIn(0f, 1f), tween(700), label = "plan")
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(barColor))
                }
                dp.runOutAt?.let {
                    Text(if (it < dp.periodEnd) "تنفد حوالي ${fmt.format(java.util.Date(it))}" else "تكفي حتى التجديد",
                        fontSize = 11.sp, color = if (dp.warn) BrandWarn else SigMuted)
                }
                if (dp.warn) Text("فعّل Lite Mode من الإعدادات لتقليل الاستهلاك.", fontSize = 11.sp, color = BrandWarn)
            }
        }

        // ---- الجلسة دي: 3 خانات (بتختفي لو لسه مفيش حاجة) ----
        if (stats.rxBytes > 0 || stats.txBytes > 0 || stats.reconnects > 0) {
            Spacer(Modifier.height(16.dp))
            SectionLabel("هذه الجلسة", Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatBox(formatBytes(stats.rxBytes), "↓ تنزيل", Modifier.weight(1f), small = true)
                StatBox(formatBytes(stats.txBytes), "↑ رفع", Modifier.weight(1f), small = true)
                StatBox("${stats.reconnects}", "إعادة اتصال", Modifier.weight(1f), small = true)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun MiniStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** «اعرف السبب»: فحص سريع بيقول النت واقع، ولا IP السيرفر محجوب، ولا الطريقة بس هي اللي مقفولة */
@Composable
private fun WhyFailed(udpMethod: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var v by remember { mutableStateOf<com.redteam.snitunnel.net.NetworkDoctor.Verdict?>(null) }
    val verdict = v
    if (verdict == null) {
        OutlinedButton(onClick = {
            running = true
            scope.launch {
                v = try { com.redteam.snitunnel.net.NetworkDoctor.quickVerdict(ctx, udpMethod) } catch (_: Exception) { null }
                running = false
            }
        }, enabled = !running, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            if (running) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = SigLime)
                Spacer(Modifier.width(8.dp)); Text("بفحص… (حوالي 10 ثواني)")
            } else Text("اعرف السبب: الخادم محجوب ولا الطريقة؟")
        }
    } else {
        val col = when (verdict.cause) {
            com.redteam.snitunnel.net.NetworkDoctor.Cause.METHOD_BLOCKED -> BrandWarn
            com.redteam.snitunnel.net.NetworkDoctor.Cause.UNKNOWN -> SigMuted
            else -> BrandError
        }
        SigCard(Modifier.fillMaxWidth(), border = col) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(verdict.title, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = col)
                Text(verdict.advice, fontSize = 12.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(2.dp))
                verdict.lines.forEach { Text(it, fontSize = 11.sp, color = SigMuted) }
                TextButton(onClick = { v = null }, contentPadding = PaddingValues(0.dp)) { Text("أعد الفحص", fontSize = 12.sp) }
            }
        }
    }
}


/**
 * 2.71: أدوات الصيّاد — الأداة اللي شغّالة دلوقتي + حالة كل أداة (✓ اشتغلت · ✗ فشلت · — مش موجودة · · لسه/اتخطّت)،
 * عشان تتأكد إن كل الأدوات اللي نزلت شغّالة.
 */
@Composable
private fun HunterToolsPanel(running: Boolean) {
    val rows by com.redteam.snitunnel.net.ToolBox.Log.rows.collectAsStateWithLifecycle()
    if (rows.isEmpty()) return
    var open by remember { mutableStateOf(running) }
    val cur = rows.values.filter { it.st == com.redteam.snitunnel.net.ToolBox.St.RUNNING }.maxByOrNull { it.at }
    if (running) Text(
        if (cur != null) "🔧 الأداة العاملة: ${cur.name}" + (if (cur.note.isNotBlank()) " — ${cur.note}" else "")
        else "🔧 الأداة العاملة: — (يجرّب الطرق نفسها)",
        fontSize = 12.sp, color = SigLime, maxLines = 2)
    val ok = rows.values.count { it.st == com.redteam.snitunnel.net.ToolBox.St.OK }
    val bad = rows.values.count { it.st == com.redteam.snitunnel.net.ToolBox.St.FAIL }
    val miss = rows.values.count { it.st == com.redteam.snitunnel.net.ToolBox.St.MISSING }
    Text("الأدوات: ✓ $ok · ✗ $bad · — $miss  ${if (open) "▲" else "▼"}", fontSize = 11.sp, color = SigMuted,
        modifier = Modifier.clickable { open = !open })
    if (open) com.redteam.snitunnel.net.ToolBox.Log.lines().forEach { l ->
        Text(l, fontSize = 11.sp, maxLines = 2,
            color = when (l.firstOrNull()) { '✓' -> SigLime; '✗' -> com.redteam.snitunnel.ui.theme.BrandWarn; else -> SigMuted })
    }
}
