package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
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
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Info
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
               onOpenTried: () -> Unit = {}, onOpenHunt: () -> Unit = {}, onOpen: (String) -> Unit = {}) {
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
    // 2.83: عدّاد انتظار مستكشف المسارات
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

    // 2.99.52: من غير طريقة محفوظة، الزرار بيصطاد ويتصل بأول طريقة تردّ — فإذن الـ VPN الأول. رفض الإذن = استكشاف وحفظ بس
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
    // 2.99.52: على الواي فاي مستكشف المسارات بيدوّر على الأسرع (WifiHunter)
    val wifiHunt by com.redteam.snitunnel.net.WifiHunter.state.collectAsStateWithLifecycle()
    // 2.95 (علي: «مستكشف المسارات بيكون شغال وبدوس علي زر الاتصال… مببقاش عارف ولا باين اني ضغطت» — والتصميم اللي وافق عليه):
    // حالة الاتصال بتسبق مستكشف المسارات في الشاشة؛ والضغطة بتغيّر الشكل على طول (قبل ما الخدمة تبلّغ — [pendingAt])؛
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
    // 2.99.73 (#143): الحالة في جملة واحدة على شريط الحرباية (كانت مكررة فيه وتحته)
    val headline = when {
        connected && held -> "الطريق يعود…"
        connected && team?.swarm != null && team!!.lanes.size > com.redteam.snitunnel.net.SwarmBrain.BASE -> "متصل بسرب من ${com.redteam.snitunnel.net.SwarmBrain.word(team!!.lanes.size)}"
        connected && (team?.lanes?.size ?: 0) > 1 -> "متصل ب" + when (team!!.lanes.size) { 2 -> "طريقين"; 3 -> "ثلاثة طرق"; 4 -> "أربعة طرق"; else -> com.redteam.snitunnel.ui.components.waysCount(team!!.lanes.size) }
        connected -> "متصل"
        holding -> "جارٍ الإلغاء…"
        connecting -> "جارٍ الاتصال…"
        hunting -> "مستكشف المسارات يبحث…"
        wifiHunt.running -> "يبحث عن الأسرع…"
        status == VpnStatus.ERROR -> "لم يتصل"
        active == null && profiles.isEmpty() -> "أضف خادماً للبدء"
        else -> "اضغط للاتصال"
    }
    val under = when {
        connected && held -> "الاتصالات محفوظة"
        connected && stats.connectedSinceMs > 0 -> formatDuration(now - stats.connectedSinceMs)
        holding -> "استمر في الضغط"
        connecting -> "اضغط مطوّلاً للإلغاء"
        status == VpnStatus.ERROR && !hunting && !wifiHunt.running -> "اضغط لتحاول مرة أخرى"
        else -> ""
    }
    val headlineColor = when { connected && held -> SigConnect; connected -> SigLime; holding -> BrandError; connecting -> SigConnect; else -> SigText }
    // وهو بيتصل: الطريقة (سطر مونو) + خطوة الخدمة
    val liveNow by com.redteam.snitunnel.net.ComboLife.live.collectAsStateWithLifecycle()
    val connectingWhat = if (!connecting) "" else liveNow.current.takeIf { it.isNotBlank() }
        ?: active?.let { "${it.protocol.label} · ${it.displayAddress()}" }.orEmpty()
    // تفاصيل اللي بيحصل دلوقتي، تحت المشهد: بتظهر وهو بيتصل أو بيبحث بس
    val detail = when {
        connecting -> if (busy) message else ""
        hunting && !connected -> hunt.status
        wifiHunt.running && !connected -> wifiHunt.status
        else -> ""
    }

    /** الضغطة العادية على الزرار */
    fun orbTap() {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        when {
            // 2.83: من غير طريقة: الزرار بيشغّل مستكشف المسارات أو يوقفه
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

    // 2.87: مستكشف المسارات = سطر واحد، والتفاصيل بالضغط عليه
    @Composable
    fun HuntLine() {
        var open by rememberKept("Home.huntOpen") { false }
        SigCard(Modifier.fillMaxWidth(), onClick = { open = !open }) {
            Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                // 2.95: وهو بيتصل مستكشف المسارات بيستنى (ConnectionHunter.yieldToConnect)، وبعد الاتصال بيكمّل في الخلفية
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (connecting) SigMuted.copy(alpha = 0.6f) else BrandWarn))
                Spacer(Modifier.width(10.dp))
                Text(when {
                    connecting -> "مستكشف المسارات متوقف مؤقتاً حتى ينتهي الاتصال"
                    hunt.waitUntil > now && hunt.waitWhy == "enough" -> "مستكشف المسارات: يكفي"
                    connected -> "مستكشف المسارات يكمل في الخلفية"
                    else -> "مستكشف المسارات يبحث"
                }, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1)
                val right = if (connecting) "" else if (hunt.waitUntil > now) {
                    val left = ((hunt.waitUntil - now) / 1000).coerceAtLeast(0)
                    "التالية بعد " + "%d:%02d".format(java.util.Locale.US, left / 60, left % 60)
                } else "جولة ${hunt.round} · ${hunt.tried} تجربة"
                Text(right, fontSize = 13.sp, color = SigMuted, maxLines = 1)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    if (open) "إخفاء التفاصيل" else "التفاصيل", tint = SigMuted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
            }
            androidx.compose.animation.AnimatedVisibility(open) { com.redteam.snitunnel.ui.components.HuntDetails(hunt, now, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), onOpenWays = onOpenServers) }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ---- الرأس (2.87: رقم النسخة راح للإعدادات، وتنبيه النسخة الاحتياطية بقى نقطة على الترس) ----
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("SNI Tunnel", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = onAdd) { Icon(Icons.Outlined.Add, "إضافة طريق") }
            Box {
                IconButton(onClick = onOpenSettings) {
                    com.redteam.snitunnel.ui.components.SettingsGlyph(if (backupDue) "الإعدادات — لم تُحفظ نسخة احتياطية حديثة" else "الإعدادات")
                }
                if (backupDue) Box(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp).size(9.dp)
                    .clip(CircleShape).background(BrandWarn))
            }
        }

        // 2.99.60: وهي متصلة بتلبس لون عائلة أسرع طريق شغّال، ومن غير اتصال لونها رملي
        val lead = if (!connected) null else team?.lanes?.filter { it.ok }?.maxByOrNull { maxOf(it.mbps, it.rated / 100) }?.let { com.redteam.snitunnel.net.WayFamily.of(it.way) }
            ?: ways?.ways?.firstOrNull { it.key == runKey }?.family
        val skin = com.redteam.snitunnel.ui.components.animatedSkin(lead?.look()?.skin ?: com.redteam.snitunnel.ui.components.ChameleonArt.KhakiSkin)
        // ---- 2.99.29 (التمويه — المرحلة 3): مشهد الحرباية هو زرار الاتصال ----
        // واقفة بلون الخادم ← بتجرّب ألوان (بيتصل/مستكشف المسارات) ← مستخبية (متصل) ← مغمّضة ثابتة (الجلسة الدائمة ماسكة)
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
        val orbLabel = when { connected -> "قطع الاتصال"; connecting -> "جارٍ الاتصال — اضغط مطوّلاً للإلغاء"; else -> "اتصال" }
        Box(
            Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(28.dp))
                .border(2.dp, SigText, RoundedCornerShape(28.dp))
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "$orbLabel — $headline"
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
            com.redteam.snitunnel.ui.components.ConnectStrip(headline, under, headlineColor, connected, Modifier.align(Alignment.BottomCenter).padding(12.dp),
                clock = connected && !held)
            // الإلغاء بالضغط المطوّل: شريط أحمر بيتملي فوق
            if (holding) Box(Modifier.align(Alignment.TopStart).fillMaxWidth(holdProgress).height(6.dp).background(BrandError))
        }

        if (connectingWhat.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(connectingWhat, style = mono(connectingWhat), fontSize = 13.sp, color = SigMuted, maxLines = 1)
        }
        if (detail.isNotBlank()) {
            Spacer(Modifier.height(if (connectingWhat.isBlank()) 10.dp else 4.dp))
            Text(detail, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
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
                    if (!noNet && pinTry.why.isNotBlank()) Text("السبب: ${pinTry.why}", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted, maxLines = 4)
                    OutlinedButton(onClick = { store.pin(null) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text("العودة إلى التلقائي")
                    }
                }
            }
        }
        // 2.95: دوسة عادية وهو بيتصل ← رسالة بدل الإلغاء
        androidx.compose.animation.AnimatedVisibility(hintAt > 0 && connecting) {
            Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SigSurface2)
                .border(1.dp, SigLine, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Info, null, tint = SigConnect, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("ما زال الاتصال جارياً — اضغط مطوّلاً لإلغائه", fontSize = 14.sp, color = SigText)
            }
        }

        Spacer(Modifier.height(14.dp))
        if (status == VpnStatus.ERROR && !hunting && !wifiHunt.running) {
            SigCard(Modifier.fillMaxWidth(), border = BrandError) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("الاتصال فشل", fontSize = 16.sp, lineHeight = 23.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = BrandError)
                    if (message.isNotBlank()) Text(message, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted, maxLines = 4)
                    if (active != null && pinned == null) {
                        val key = remember(active.id) { com.redteam.snitunnel.net.ConnectionHunter.serverKeyFor(ctx, active.id) }
                        if (key != null) Button(onClick = { com.redteam.snitunnel.net.ConnectionHunter.startAndConnect(ctx, key) }, modifier = Modifier.fillMaxWidth()) { Text("ابحث عن طريق يعمل") }
                    }
                    WhyFailed(udpMethod = active?.protocol?.let { it.isHysteria || it.isAwg } == true)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // ---- الشبكة الحالية: حالها في كلمة، والأرقام جوه ورقتها ----
        com.redteam.snitunnel.ui.screens.lab.NetCard(
            net = com.redteam.snitunnel.ui.components.rememberNetState(), dotColor = dotColor,
            ok = netStat?.ok ?: 0, fail = netStat?.fail ?: 0,
            bestHere = bestHere,
            suggest = bestHere != null && !connected && !busy && !hunting &&
                (netStat == null || netStat.ok == 0 || com.redteam.snitunnel.NetworkMemory.stat(ctx, bestHere.id).score > netStat.score + 10),
            onUse = { store.setActive(it); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx) },
            modifier = Modifier.riseIn(0),
            onOpenBook = { onOpen("lab/book") })
        Spacer(Modifier.height(12.dp))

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
            // 2.99.94 «جلستان معاً» (#174): بدل كارت الطريق الواحد
            val dual by com.redteam.snitunnel.net.DualBridge.view.collectAsStateWithLifecycle()
            val dualSet = remember(status, dual?.mode) { com.redteam.snitunnel.AppSettings(ctx) }
            val dualMode = dual?.mode ?: dualSet.dualMode
            if (dualMode != com.redteam.snitunnel.net.DualMode.OFF) com.redteam.snitunnel.ui.components.DualCard(dual, dualMode, store.get(dualSet.dualOne)?.name ?: "—", store.get(dualSet.dualTwo)?.name ?: "—", dualSet.dualStrict, Modifier.riseIn(1))
            else com.redteam.snitunnel.ui.components.NowCard(pinned != null, Modifier.riseIn(1), change = { showPin = true }) {
                val flock = t?.swarm
                if (t != null && flock != null) {   // 2.99.68: 24 سطر مالهمش مكان هنا
                    com.redteam.snitunnel.ui.components.SwarmBoard(t, flock, moving, flock.held.takeIf { it > 0 } ?: t.lanes.maxOfOrNull { it.rated } ?: 0.0)
                } else if (t != null) {
                    Text(if (moving) "السرعة الآن" else "سرعتها وقت القياس", fontSize = 14.sp, color = SigMuted)
                    com.redteam.snitunnel.ui.components.LaneList(lanes, bars = true)
                } else lanes.firstOrNull()?.let { com.redteam.snitunnel.ui.components.NowWay(it) }
                // عمر التركيبة لحد دلوقتي مقارنةً بالمعتاد (سطر رفيع)
                if (connected && live.lifeMs > 0 && live.since > 0) {
                    val f = ((now - live.since).toFloat() / live.lifeMs).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(3.dp).background(SigLimeDim)) { Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(if (f >= 0.9f) BrandWarn else SigLime)) }
                }
            }
            // 2.99.34 «خارج التمويه»: كام تطبيق بره النفق على نوع الشبكة ده
            val camoOut = remember(connected) {
                val t = com.redteam.snitunnel.ui.screens.CamoApps.type(ctx)
                t to com.redteam.snitunnel.AppSettings(ctx).bypassApps(t).size
            }
            if (camoOut.second > 0) {
                Spacer(Modifier.height(12.dp))
                com.redteam.snitunnel.ui.components.SetGroup("") {
                    com.redteam.snitunnel.ui.components.SetLink("خارج النفق", com.redteam.snitunnel.ui.components.appsCount(camoOut.second) + " على " + if (camoOut.first == "wifi") "الواي فاي" else "بيانات الجوال") { onOpen("lab/camo") }
                }
            }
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
                Text(it, fontSize = 13.sp, color = SigMuted, modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            // 2.99.64: «منظّم الرفع» ماسك رفع التطبيقات دلوقتي (#126)
            com.redteam.snitunnel.net.UploadPacer.homeLine().takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 13.sp, color = SigMuted, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            // 2.99.18: حاجب الإعلانات — عدد الطلبات المحجوبة اليوم
            com.redteam.snitunnel.net.AdBlock.homeLine().takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 13.sp, color = SigMuted, maxLines = 1, modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            // 2.99.11: وضع التوفير على طرق Cloudflare — المسار الحالي واستهلاكه والمسارات الباقية
            com.redteam.snitunnel.net.CfSaver.homeLine().takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 13.sp, color = SigMuted, maxLines = 2, modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }

        // ---- الواي فاي: أسرع طريق (2.99.52) ----
        if (wifiHunt.running || wifiHunt.best != null) {
            Spacer(Modifier.height(10.dp))
            // 2.99.59 (problems.md #120): طريق شغّال من غير قياس كان بيتكتب «0.0 Mbps»
            val top = wifiHunt.best?.let { " · \u2066${it.way.label}" + (if (it.mbps > 0.05) " · ${"%.1f".format(java.util.Locale.US, it.mbps)} Mbps" else "") + "\u2069" }.orEmpty()
            Text((if (wifiHunt.running) "يقيس أسرع طريق على الواي فاي" else if ((wifiHunt.best?.mbps ?: 0.0) > 0.05) "✓ أسرع طريق على الواي فاي" else "✓ طريق يعمل على الواي فاي") + top, fontSize = 13.sp,
                color = SigLime, maxLines = 2, modifier = Modifier.fillMaxWidth().clickable { onOpenHunt() })
        }
        // ---- مستكشف المسارات: سطر واحد ----
        if (hunting) {
            Spacer(Modifier.height(10.dp))
            HuntLine()
        } else if (hunt.winner != null && hunt.serverKey.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text("✓ وجد مستكشف المسارات: ${hunt.winner}", fontSize = 13.sp, color = SigLime, maxLines = 1,
                modifier = Modifier.fillMaxWidth().clickable { onOpenHunt() })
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
            Spacer(Modifier.height(12.dp))
            val fmt = java.text.SimpleDateFormat("d MMM", java.util.Locale.US)
            val barColor = if (dp.warn) BrandWarn else SigLime
            SigCard(Modifier.fillMaxWidth()) { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("الباقة", fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Text("${formatBytes(dp.usedBytes)} / ${formatBytes(dp.quotaBytes)}",
                        style = MonoStyle.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr), fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    Text("${dp.percent}%", style = MonoStyle, fontSize = 13.sp, color = barColor)
                }
                val frac by androidx.compose.animation.core.animateFloatAsState((dp.percent / 100f).coerceIn(0f, 1f), tween(700), label = "plan")
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(barColor))
                }
                dp.runOutAt?.let {
                    Text(if (it < dp.periodEnd) "تنفد حوالي ${fmt.format(java.util.Date(it))}" else "تكفي حتى التجديد",
                        fontSize = 13.sp, color = if (dp.warn) BrandWarn else SigMuted)
                }
                if (dp.warn) Text("فعّل «الوضع الخفيف» من الإعدادات لتقليل الاستهلاك.", fontSize = 13.sp, color = BrandWarn)
            } }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showPin) PinSheet(onAll = { showPin = false; onOpenServers() }, onDismiss = { showPin = false }, onConnect = { pendingAt = System.currentTimeMillis(); onConnect() })
}

@Composable
private fun MiniStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Spacer(Modifier.width(8.dp)); Text("جارٍ الفحص… (حوالي 10 ثوانٍ)")
            } else Text("اعرف السبب")
        }
    } else {
        val col = when (verdict.cause) {
            com.redteam.snitunnel.net.NetworkDoctor.Cause.METHOD_BLOCKED -> BrandWarn
            com.redteam.snitunnel.net.NetworkDoctor.Cause.UNKNOWN -> SigMuted
            else -> BrandError
        }
        SigCard(Modifier.fillMaxWidth(), border = col) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(verdict.title, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = col)
                Text(verdict.advice, fontSize = 13.sp, lineHeight = 19.sp)
                Spacer(Modifier.height(2.dp))
                verdict.lines.forEach { Text(it, fontSize = 13.sp, color = SigMuted) }
                TextButton(onClick = { v = null }, contentPadding = PaddingValues(0.dp)) { Text("أعد الفحص", fontSize = 13.sp) }
            }
        }
    }
}


