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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Info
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

@Composable
fun HomeScreen(onOpenServers: () -> Unit, onOpenLogs: () -> Unit, onOpenSettings: () -> Unit = {}, onAdd: () -> Unit = onOpenServers,
               onOpenTried: () -> Unit = {}, onOpen: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val active = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()

    // 2.99.54 «ثبّت» (#110)
    val pinnedId by store.pinnedId.collectAsStateWithLifecycle()
    val pinned = profiles.firstOrNull { it.id == pinnedId }
    val pinTry by VpnStateHolder.pinTry.collectAsStateWithLifecycle()
    var showPin by remember { mutableStateOf(false) }

    val status by VpnStateHolder.status.collectAsStateWithLifecycle()
    val message by VpnStateHolder.message.collectAsStateWithLifecycle()
    val stats by VpnStateHolder.stats.collectAsStateWithLifecycle()
    // 2.99.29: الجلسة الدائمة ماسكة الاتصالات (بيظهر بس لو استمر أكتر من 1.5 ثانية — التبديل العادي أسرع من كده)
    val heldRaw by VpnStateHolder.held.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(heldRaw) { if (heldRaw) { delay(1500); held = true } else held = false }

    val connected = status == VpnStatus.CONNECTED
    // 2.99.60 (problems.md #121): الطرق الشغّالة دلوقتي بأسمائها وألوان عائلاتها
    val team by com.redteam.snitunnel.net.TeamBridge.view.collectAsStateWithLifecycle()
    val runKey by VpnStateHolder.runningKey.collectAsStateWithLifecycle()
    var ways by rememberKept<com.redteam.snitunnel.net.MyWays.Page?>("Ways.page") { null }
    LaunchedEffect(profiles, status, runKey, team?.lanes?.size) {
        ways = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.redteam.snitunnel.net.MyWays.load(ctx) }.getOrNull() } ?: ways
    }
    fun named(p: com.redteam.snitunnel.profile.ServerProfile) = com.redteam.snitunnel.net.MyWays.nameOf(ctx, p)
    // ذاكرة الشبكة: حالة السيرفر الحالي هنا + أنجح بديل (بتتحدث مع كل تغيّر في الحالة)
    val netInfo = remember(status, activeId, profiles) {
        val (key, label) = com.redteam.snitunnel.NetworkMemory.current(ctx)
        val st = active?.let { com.redteam.snitunnel.NetworkMemory.stat(ctx, it.id, key) }
        val best = com.redteam.snitunnel.NetworkMemory.best(ctx, profiles.map { it.id }, key)
            ?.takeIf { it != active?.id }?.let { id -> profiles.firstOrNull { it.id == id } }?.let { it.copy(name = "${named(it)} · ${com.redteam.snitunnel.net.MyWays.kind(it)}") }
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
        val p = store.active ?: return   // مش [active]: لسه متثبّت حالاً من [PinSheet] والشاشة ماترسمتش من جديد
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

    // 2.99.52: من غير طريقة محفوظة، الزرار بيصطاد ويتصل بأول طريقة تردّ — فإذن الـ VPN الأول. رفض الإذن = صيد وحفظ بس
    fun huntAndConnect() {
        com.redteam.snitunnel.net.ConnectionHunter.firstHuntable(ctx)?.let { com.redteam.snitunnel.net.ConnectionHunter.startAndConnect(ctx, it) }
    }
    val huntPrepareLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { huntAndConnect() }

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
    // 2.99.52: على الواي فاي الصيّاد بيدوّر على الأسرع (WifiHunter)
    val wifiHunt by com.redteam.snitunnel.net.WifiHunter.state.collectAsStateWithLifecycle()
    // 2.95 (علي: «الصياد بيكون شغال وبدوس علي زر الاتصال… مببقاش عارف ولا باين اني ضغطت» — والتصميم اللي وافق عليه):
    // حالة الاتصال بتسبق الصيّاد في الشاشة؛ والضغطة بتغيّر الشكل على طول (قبل ما الخدمة تبلّغ — [pendingAt])؛
    // ودوسة عادية وهو بيتصل ماتلغيش (رسالة)، والإلغاء بدوسة مطوّلة (حلقة حمرا ثانية).
    val view = androidx.compose.ui.platform.LocalView.current
    val scope = rememberCoroutineScope()
    var pendingAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(pendingAt) { if (pendingAt > 0) { delay(6000); pendingAt = 0L } }
    LaunchedEffect(status) { if (status == VpnStatus.CONNECTING || status == VpnStatus.CONNECTED || status == VpnStatus.ERROR) pendingAt = 0L }
    val connecting = !connected && (busy || pendingAt > 0)
    var holdProgress by remember { mutableFloatStateOf(0f) }
    val holding = connecting && holdProgress > 0f
    var hintAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(hintAt) { if (hintAt > 0) { delay(3500); hintAt = 0L } }
    val dotColor = when { connected -> SigLime; connecting -> SigConnect; hunting || wifiHunt.running -> BrandWarn; status == VpnStatus.ERROR -> BrandError; else -> SigMuted }
    val headline = when {
        connected && held -> "الطريق يعود…"
        connected && (team?.lanes?.size ?: 0) > 1 -> "متصل بـ " + when (team!!.lanes.size) { 2 -> "طريقين"; 3 -> "ثلاثة طرق"; 4 -> "أربعة طرق"; else -> "${team!!.lanes.size} طرق" }
        connected -> "متصل"
        holding -> "جارٍ الإلغاء…"
        connecting -> "جارٍ الاتصال…"
        hunting -> "الصيّاد يبحث…"
        wifiHunt.running -> "يبحث عن أسرع طريق…"
        status == VpnStatus.ERROR -> "الاتصال فشل"
        else -> "اضغط للاتصال"
    }
    val headlineColor = when { connected && held -> SigConnect; connected -> SigLime; holding -> BrandError; connecting -> SigConnect; else -> SigText }
    // وهو بيتصل: الطريقة (سطر مونو) + خطوة الخدمة
    val liveNow by com.redteam.snitunnel.net.ComboLife.live.collectAsStateWithLifecycle()
    val connectingWhat = if (!connecting) "" else liveNow.current.takeIf { it.isNotBlank() }
        ?: active?.let { "${it.protocol.label} · ${it.displayAddress()}" }.orEmpty()
    // 2.87 (طلب علي): مفيش جملة تحت «اضغط للاتصال»؛ وهو متصل بيظهر العدّاد
    val detail = when {
        connected && stats.connectedSinceMs > 0 -> formatDuration(now - stats.connectedSinceMs)
        holding -> "استمر في الضغط لإلغاء الاتصال، أو ارفع إصبعك للمتابعة"
        connecting -> if (busy) message else ""
        hunting && !connected -> hunt.status
        wifiHunt.running && !connected -> wifiHunt.status
        status == VpnStatus.ERROR -> message
        else -> ""
    }

    /** الضغطة العادية على الزرار */
    fun orbTap() {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        when {
            // 2.83: من غير طريقة: الزرار بيشغّل الصيّاد أو يوقفه
            active == null && !connected && !busy -> {
                if (hunting) com.redteam.snitunnel.net.ConnectionHunter.stop()
                else if (wifiHunt.running) com.redteam.snitunnel.net.WifiHunter.stop()
                else {
                    val key = com.redteam.snitunnel.net.ConnectionHunter.firstHuntable(ctx)
                    val prep = VpnService.prepare(ctx)
                    if (key == null) onOpenServers() else if (prep != null) huntPrepareLauncher.launch(prep) else huntAndConnect()
                }
            }
            connected -> onDisconnect()
            connecting -> hintAt = System.currentTimeMillis()   // ماتلغيش — الإلغاء بالضغط المطوّل
            else -> { pendingAt = System.currentTimeMillis(); onConnect() }
        }
    }
    val backupDue = remember(profiles.size) { backupReminder(ctx) != null }

    // 2.87: تفاصيل الصيّاد (بتظهر لما تفتح سطر الصيّاد)
    @Composable
    fun HuntDetails() {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider(color = SigLine)
            Text("~${"%.1f".format(java.util.Locale.US, hunt.bytes / 1048576.0)} ميغابايت", style = MonoStyle, fontSize = 11.sp, color = SigMuted)
            if (hunt.waitUntil > now && hunt.waitWhy == "budget")
                Text("بلغ البحث حد اليوم على هذه الشبكة", fontSize = 12.sp, color = BrandWarn)
            if (hunt.waitUntil > now && hunt.waitWhy == "enough")
                Text("تعمل هنا 3 أنواع طرق — يكفي؛ يتأكد منها فقط", fontSize = 12.sp, color = SigLime)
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
            if (hunt.ring.isNotBlank()) Text(hunt.ring, fontSize = 12.sp, color = SigMuted)
            // 2.99.50: المحقّق — نوع الحجب هنا وبأي طرق سيبدأ الصيّاد
            if (hunt.detective.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hunt.detective, fontSize = 12.sp, lineHeight = 17.sp, color = SigLime, modifier = Modifier.weight(1f))
                com.redteam.snitunnel.ui.components.InfoButton("المحقّق", hunt.detectiveMore)
            }
            if (hunt.traits.isNotBlank()) Text(hunt.traits, fontSize = 11.sp, color = BrandWarn, maxLines = 3)
            // 2.99.31: عقل الصيّاد — اتعلّم إيه على الشبكة دي
            if (hunt.brain.isNotBlank()) Text(hunt.brain, fontSize = 11.sp, color = com.redteam.snitunnel.ui.theme.Tone.Olive, maxLines = 4)
            if (hunt.nearMiss > 0) Text("${hunt.nearMiss} نسخة معدّلة من محاولات اقتربت من النجاح", fontSize = 11.sp, color = SigMuted)
            if (hunt.checked > 0 || hunt.found.isNotEmpty()) {
                val line = buildString {
                    if (hunt.checkedRoutes > 0) append("القديمة: ${hunt.liveRoutes} من ${hunt.checkedRoutes} طرق تعمل (${hunt.liveCount} نسخ)")
                    if (hunt.found.isNotEmpty()) { if (isNotEmpty()) append(" · "); append("جديدة ✨: ${hunt.found.size}") }
                    if (hunt.cfBlocked) { if (isNotEmpty()) append("\n"); append("Cloudflare مغلق على هذه الشبكة") }
                }
                Text(line, fontSize = 12.sp, color = if (hunt.found.isNotEmpty()) SigLime else SigMuted)
                Text("تعمل الآن ›", fontSize = 12.sp, color = SigLime, modifier = Modifier.clickable { onOpenTried() })
            }
            hunt.verify?.let { com.redteam.snitunnel.ui.components.VerifyBox(it) }
            if (hunt.udpNote.isNotBlank()) Text(hunt.udpNote, fontSize = 11.sp, color = BrandWarn)
            if (hunt.preCheck.isNotBlank()) Text(hunt.preCheck, fontSize = 11.sp, color = SigMuted, maxLines = 2)
            HunterToolsPanel(running = true)
            if (hunt.tools.isNotBlank()) Text(hunt.tools, fontSize = 11.sp, color = SigMuted, maxLines = 8)
            hunt.recent.take(4).forEach { a ->
                key(a.label + a.stage + a.ok) {
                    val line = "${if (a.ok) "✓" else "✗"}  ${a.label}${if (a.note.isNotBlank()) " · " + a.note else ""}"
                    Text(line, style = mono(line), fontSize = 12.sp, maxLines = 1, color = if (a.ok) SigLime else SigMuted)
                }
            }
        }
    }

    // 2.87: الصيّاد = سطر واحد، والتفاصيل بالضغط عليه
    @Composable
    fun HuntLine() {
        var open by rememberKept("Home.huntOpen") { false }
        SigCard(Modifier.fillMaxWidth(), onClick = { open = !open }) {
            Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                // 2.95: وهو بيتصل الصيّاد بيستنى (ConnectionHunter.yieldToConnect)، وبعد الاتصال بيكمّل في الخلفية
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (connecting) SigMuted.copy(alpha = 0.6f) else BrandWarn))
                Spacer(Modifier.width(10.dp))
                Text(when {
                    connecting -> "الصيّاد متوقف مؤقتاً حتى ينتهي الاتصال"
                    hunt.waitUntil > now && hunt.waitWhy == "enough" -> "الصيّاد: يكفي"
                    connected -> "الصيّاد يكمل في الخلفية"
                    else -> "الصيّاد يبحث"
                }, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1)
                val right = if (connecting) "" else if (hunt.waitUntil > now) {
                    val left = ((hunt.waitUntil - now) / 1000).coerceAtLeast(0)
                    "التالية بعد " + "%d:%02d".format(java.util.Locale.US, left / 60, left % 60)
                } else "جولة ${hunt.round} · ${hunt.tried} تجربة"
                Text(right, fontSize = 13.sp, color = SigMuted, maxLines = 1)
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    if (open) "إخفاء التفاصيل" else "التفاصيل", tint = SigMuted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
            }
            androidx.compose.animation.AnimatedVisibility(open) { HuntDetails() }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ---- الرأس (2.87: رقم النسخة راح للإعدادات، وتنبيه النسخة الاحتياطية بقى نقطة على الترس) ----
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("SNI Tunnel", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, "إضافة خادم") }
            Box {
                IconButton(onClick = onOpenSettings) {
                    com.redteam.snitunnel.ui.components.SettingsGlyph(if (backupDue) "الإعدادات — لم تُحفظ نسخة احتياطية حديثة" else "الإعدادات")
                }
                if (backupDue) Box(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp).size(9.dp)
                    .clip(CircleShape).background(BrandWarn))
            }
        }

        // ---- الشبكة الحالية (2.87: «اسم الواي فاي» جوه ورقتها) ----
        Spacer(Modifier.height(8.dp))
        val netState = com.redteam.snitunnel.ui.components.rememberNetState()
        com.redteam.snitunnel.ui.screens.lab.NetCard(
            net = netState, dotColor = dotColor,
            statLine = netStat?.takeIf { it.tried }?.let { "${it.ok}/${it.ok + it.fail} نجاح" },
            bestHere = bestHere,
            suggest = bestHere != null && !connected && !busy && !hunting &&
                (netStat == null || netStat.ok == 0 || com.redteam.snitunnel.NetworkMemory.stat(ctx, bestHere.id).score > netStat.score + 10),
            onUse = { store.setActive(it); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx) },
            modifier = Modifier.riseIn(0),
            onOpenBook = { onOpen("lab/book") })

        Spacer(Modifier.height(20.dp))

        // 2.99.60: وهي متصلة بتلبس لون عائلة أسرع طريق شغّال، ومن غير اتصال لونها رملي
        val lead = if (!connected) null else team?.lanes?.filter { it.ok }?.maxByOrNull { maxOf(it.mbps, it.rated / 100) }?.let { com.redteam.snitunnel.net.WayFamily.of(it.way) }
            ?: ways?.ways?.firstOrNull { it.key == runKey }?.family
        val skin = com.redteam.snitunnel.ui.components.animatedSkin(lead?.look()?.skin ?: com.redteam.snitunnel.ui.components.ChameleonArt.KhakiSkin)
        // ---- 2.99.29 (التمويه — المرحلة 3): مشهد الحرباية هو زرار الاتصال ----
        // واقفة بلون الخادم ← بتجرّب ألوان (بيتصل/الصيّاد) ← مستخبية (متصل) ← مغمّضة ثابتة (الجلسة الدائمة ماسكة)
        // ← مكشوفة (فشل) ← شفافة (مفيش خوادم). نفس الضغطات: دوسة = اتصال/قطع، ومطوّلة وهو بيتصل = إلغاء.
        val mood = when {
            connected && held -> ChameleonMood.HOLD
            connected -> ChameleonMood.HIDDEN
            connecting -> ChameleonMood.TRYING
            hunting || wifiHunt.running -> ChameleonMood.TRYING
            status == VpnStatus.ERROR -> ChameleonMood.EXPOSED
            active == null && profiles.isEmpty() -> ChameleonMood.CLEAR
            else -> ChameleonMood.IDLE
        }
        val caption = when {
            holding -> "استمر في الضغط للإلغاء"
            mood == ChameleonMood.HOLD -> "الاتصالات محفوظة — الطريق يعود خلال لحظات"
            mood == ChameleonMood.HIDDEN -> if (lead != null) "مختبئة بلون \u2068${lead.label}\u2069" else "هل تجد الحرباية؟ الشبكة لم تجدها"
            connecting && pinned != null -> "تعيد اللون نفسه حتى تختبئ…"
            connecting -> "تجرّب ألواناً حتى تختبئ…"
            mood == ChameleonMood.TRYING -> "يبحث الصيّاد عن لون يناسب هذه الشبكة"
            mood == ChameleonMood.EXPOSED -> "انكشفت! اضغط لتجرّب مرة أخرى"
            mood == ChameleonMood.CLEAR -> "بلا لون بعد — أضف خادماً"
            else -> "اضغط لتختبئ"
        }
        val orbLabel = when { connected -> "قطع الاتصال"; connecting -> "جارٍ الاتصال — اضغط مطوّلاً للإلغاء"; else -> "اتصال" }
        Box(
            Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(28.dp))
                .border(2.dp, SigText, RoundedCornerShape(28.dp))
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "$orbLabel — $caption"
                    onClick { orbTap(); true }
                }
                // 2.95: دوسة قصيرة = orbTap؛ ضغط مطوّل وهو بيتصل = شريط أحمر ثانية ← إلغاء (لو رفع قبلها يكمّل)
                .pointerInput(connecting, connected, active?.id, hunting, wifiHunt.running) {
                    detectTapGestures(
                        onPress = {
                            if (!connecting) return@detectTapGestures
                            val job = scope.launch {
                                delay(150)   // الدوسة القصيرة ماتبيّنش حاجة
                                val t0 = System.currentTimeMillis()
                                while (true) {
                                    holdProgress = ((System.currentTimeMillis() - t0) / 1000f).coerceIn(0.01f, 1f)
                                    if (holdProgress >= 1f) {
                                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                        pendingAt = 0L
                                        onDisconnect()
                                        break
                                    }
                                    delay(16)
                                }
                            }
                            tryAwaitRelease()
                            job.cancel()
                            holdProgress = 0f
                        },
                        onLongPress = { },   // الضغط المطوّل مايبقاش دوسة (الإلغاء بيتعمل فوق)
                        onTap = { orbTap() }
                    )
                }
        ) {
            // focus 0.40: الحرباية فوق الشريط اللي تحت (2.99.30 — كان مغطّي الديل)
            ChameleonScene(mood, Modifier.fillMaxSize(), skin = skin, focus = 0.40f)
            // الكلام اللي تحت المشهد + زرار التشغيل الصغير
            Row(
                Modifier.align(Alignment.BottomCenter).padding(14.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp)).background(SigBg).border(2.dp, SigText, RoundedCornerShape(14.dp))
                    .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(caption, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    color = if (holding) BrandError else SigText, maxLines = 2, modifier = Modifier.weight(1f))
                Box(Modifier.size(40.dp).clip(CircleShape).background(if (connected) SigLime else SigText),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, tint = SigBg, modifier = Modifier.size(22.dp))
                }
            }
            // الإلغاء بالضغط المطوّل: شريط أحمر بيتملي فوق
            if (holding) Box(Modifier.align(Alignment.TopStart).fillMaxWidth(holdProgress).height(6.dp).background(BrandError))
        }

        // ---- 2.99.54 «ثبّت»: تلقائي، أو طريقة واحدة بس ----
        if (profiles.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            PinChip(pinned?.let { "${named(it)} · ${com.redteam.snitunnel.net.MyWays.kind(it)}" }) { showPin = true }
        }

        Spacer(Modifier.height(if (profiles.isNotEmpty()) 16.dp else 24.dp))
        androidx.compose.animation.AnimatedContent(headline, label = "headline") { h ->
            Text(h, fontSize = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = headlineColor)
        }
        if (connectingWhat.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(connectingWhat, style = mono(connectingWhat), fontSize = 13.sp, color = SigMuted, maxLines = 1)
        }
        if (detail.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(detail, fontSize = 13.sp, color = SigMuted, maxLines = 2,
                style = if (connected) MonoStyle else androidx.compose.ui.text.TextStyle.Default,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        // 2.99.54: المثبّتة مابتتصلش ← السبب، والرجوع للتلقائي بإيد المستخدم بس (التطبيق مابينقلش لوحده)
        if (pinned != null && connecting && pinTry.fails > 0) {
            val noNet = pinTry.why == com.redteam.snitunnel.net.PinLoop.NO_NET
            val stuck = !noNet && pinTry.fails >= com.redteam.snitunnel.net.PinLoop.SAY_BLOCKED
            Spacer(Modifier.height(12.dp))
            SigCard(Modifier.fillMaxWidth(), border = if (stuck) BrandWarn else SigLine) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(when {
                        noNet -> "لا توجد شبكة الآن — يحاول التطبيق فور عودتها."
                        stuck -> "لم تتصل «${named(pinned)}» بعد ${pinTry.fails} محاولات على هذه الشبكة، وقد تكون محجوبة هنا الآن. يستمر التطبيق في المحاولة حتى توقفه."
                        else -> "لم تتصل «${named(pinned)}» بعد، ويعيد التطبيق المحاولة عليها وحدها."
                    }, fontSize = 14.sp, lineHeight = 20.sp)
                    if (!noNet && pinTry.why.isNotBlank()) Text("السبب: ${pinTry.why}", fontSize = 12.sp, lineHeight = 17.sp, color = SigMuted, maxLines = 4)
                    OutlinedButton(onClick = { store.pin(null) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text("العودة إلى التلقائي")
                    }
                }
            }
        }
        // 2.95: دوسة عادية وهو بيتصل ← رسالة بدل الإلغاء
        androidx.compose.animation.AnimatedVisibility(hintAt > 0 && connecting) {
            Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SigSurface2)
                .border(1.dp, SigLine, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Info, null, tint = SigConnect, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("ما زال الاتصال جارياً — اضغط مطوّلاً لإلغائه", fontSize = 14.sp, color = SigText)
            }
        }

        Spacer(Modifier.height(24.dp))

        if (status == VpnStatus.ERROR) {
            WhyFailed(udpMethod = active?.protocol?.let { it.isHysteria || it.isAwg } == true)
            Spacer(Modifier.height(10.dp))
            if (active != null && pinned == null && !hunting && !wifiHunt.running) {
                val key = remember(active.id) { com.redteam.snitunnel.net.ConnectionHunter.serverKeyFor(ctx, active.id) }
                if (key != null) {
                    Button(onClick = { com.redteam.snitunnel.net.ConnectionHunter.startAndConnect(ctx, key) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text("ابحث عن طريق يشتغل")
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }

        if (profiles.isEmpty()) {
            // 2.74: شاشة البداية لما التطبيق فاضي
            WelcomeCard(onPair = onOpenTried, onAddLink = onAdd)
        } else {
            // ---- 2.99.60: الطرق الشغّالة بألوانها (problems.md #121). من غير اتصال: الطريقة المختارة ----
            val live by com.redteam.snitunnel.net.ComboLife.live.collectAsStateWithLifecycle()
            val t = team?.takeIf { connected }
            // مفيش تنزيل دلوقتي = صفر، وده كان هيبان عطل: بنعرض سرعتها وقت القياس وبنقول كده
            var usedAt by remember { mutableLongStateOf(0L) }
            LaunchedEffect(t) { if ((t?.total ?: 0.0) > 0.5) usedAt = System.currentTimeMillis() }
            val moving = t != null && (t.total > 0.5 || System.currentTimeMillis() - usedAt < 8_000)
            val lanes = if (t != null) t.lanes.map { r ->
                val w = ways?.ways?.firstOrNull { x -> x.seen.any { it.wifiId == r.way.id } }
                com.redteam.snitunnel.ui.components.LaneShow(w?.name ?: com.redteam.snitunnel.net.WayNames.of(r.way.site).ifBlank { r.way.family }, w?.kind ?: r.way.family, com.redteam.snitunnel.net.WayFamily.of(r.way),
                    w?.addr ?: com.redteam.snitunnel.ui.components.wayName(r.way), if (moving) r.mbps else r.rated, r.ok)
            } else (ways?.ways?.firstOrNull { connected && it.key == runKey }?.let { listOf(com.redteam.snitunnel.ui.components.LaneShow(it.name, it.kind, it.family, it.addr, 0.0)) }
                ?: active?.let { listOf(com.redteam.snitunnel.ui.components.LaneShow(named(it), com.redteam.snitunnel.net.MyWays.kind(it), com.redteam.snitunnel.net.WayFamily.of(it), com.redteam.snitunnel.net.MyWays.addr(it), 0.0)) }).orEmpty()
            Column(Modifier.fillMaxWidth().riseIn(1), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (t != null) Text(if (moving) "السرعة الآن" else "سرعتها وقت القياس", fontSize = 13.sp, color = SigMuted)
                com.redteam.snitunnel.ui.components.LaneList(lanes, bars = t != null)
                // عمر التركيبة لحد دلوقتي مقارنةً بالمعتاد (سطر رفيع)
                if (connected && live.lifeMs > 0 && live.since > 0) {
                    val f = ((now - live.since).toFloat() / live.lifeMs).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(3.dp).background(SigLine)) { Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(if (f >= 0.9f) BrandWarn else SigLime)) }
                }
                OutlinedButton(onClick = onOpenServers, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(2.dp, SigLime), modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                    Text("اختر طريقاً آخر", fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
            }
            // 2.99.34 «خارج التمويه»: كام تطبيق بره النفق على نوع الشبكة ده
            val camoOut = remember(connected) {
                val t = com.redteam.snitunnel.ui.screens.CamoApps.type(ctx)
                t to com.redteam.snitunnel.AppSettings(ctx).bypassApps(t).size
            }
            if (camoOut.second > 0) Text("${camoOut.second} من التطبيقات مكشوفة خارج النفق على " +
                (if (camoOut.first == "wifi") "الواي فاي" else "بيانات الجوال") + " ›",
                fontSize = 12.sp, color = SigMuted,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpen("lab/camo") }.padding(horizontal = 4.dp, vertical = 2.dp))
        }

        // ---- أرقام الجلسة: وهو متصل بس ----
        if (connected) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatBox(formatBytes(stats.rxBytes), "↓ تنزيل", Modifier.weight(1f).riseIn(2), small = true)
                StatBox(formatBytes(stats.txBytes), "↑ رفع", Modifier.weight(1f).riseIn(3), small = true)
                StatBox("${stats.reconnects}", "إعادة اتصال", Modifier.weight(1f).riseIn(4), small = true)
            }
            // 2.94: «حد السرعة» شغّال؟ (بيتحدّث مع الأرقام كل ثانية)
            com.redteam.snitunnel.net.SpeedLimit.homeLine().takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 12.sp, color = SigMuted, modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            // 2.99.18: حاجب الإعلانات — عدد الطلبات المحجوبة اليوم
            com.redteam.snitunnel.net.AdBlock.homeLine().takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 12.sp, color = SigMuted, maxLines = 1, modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            // 2.99.11: وضع التوفير على طرق Cloudflare — المسار الحالي واستهلاكه والمسارات الباقية
            com.redteam.snitunnel.net.CfSaver.homeLine().takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 12.sp, color = SigMuted, maxLines = 2, modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }

        // ---- الواي فاي: أسرع طريق (2.99.52) ----
        if (wifiHunt.running || wifiHunt.best != null) {
            Spacer(Modifier.height(10.dp))
            // 2.99.59 (problems.md #120): طريق شغّال من غير قياس كان بيتكتب «0.0 Mbps»
            val top = wifiHunt.best?.let { " · \u2066${it.way.label}" + (if (it.mbps > 0.05) " · ${"%.1f".format(java.util.Locale.US, it.mbps)} Mbps" else "") + "\u2069" }.orEmpty()
            Text((if (wifiHunt.running) "يقيس أسرع طريق على الواي فاي" else if ((wifiHunt.best?.mbps ?: 0.0) > 0.05) "✓ أسرع طريق على الواي فاي" else "✓ طريق يعمل على الواي فاي") + top, fontSize = 12.sp,
                color = SigLime, maxLines = 2, modifier = Modifier.fillMaxWidth().clickable { onOpenTried() })
        }
        // ---- الصيّاد: سطر واحد ----
        if (hunting) {
            Spacer(Modifier.height(10.dp))
            HuntLine()
        } else if (hunt.winner != null && hunt.serverKey.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text("✓ وجد الصيّاد: ${hunt.winner}", fontSize = 12.sp, color = SigLime, maxLines = 1,
                modifier = Modifier.fillMaxWidth().clickable { onOpenTried() })
        }
        // 2.99.39 (قرار علي): أدوات ما بعد النجاح (عناوين احتياطية/صحة الخادم/الشاهد/iperf) بزرار بس
        if (!hunting && hunt.afterWinReady != null) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = {
                val why = com.redteam.snitunnel.net.ConnectionHunter.runAfterWin(ctx)
                android.widget.Toast.makeText(ctx, why ?: "بدأت أدوات ما بعد النجاح — تابعها في السجل", android.widget.Toast.LENGTH_LONG).show()
            }, modifier = Modifier.fillMaxWidth()) { Text("أدوات ما بعد النجاح", fontSize = 13.sp) }
        }

        // ---- الباقة: شريط بيتملى (لو متحددة في الإعدادات) ----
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
                if (dp.warn) Text("فعّل «الوضع الخفيف» من الإعدادات لتقليل الاستهلاك.", fontSize = 11.sp, color = BrandWarn)
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showPin) PinSheet(onDismiss = { showPin = false }, onConnect = { pendingAt = System.currentTimeMillis(); onConnect() })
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
