package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import com.redteam.snitunnel.ui.theme.*
import androidx.compose.foundation.lazy.itemsIndexed

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.net.MyWay
import com.redteam.snitunnel.net.MyWays
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.TeamBridge
import com.redteam.snitunnel.net.TeamGain
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.net.WayFamily
import com.redteam.snitunnel.net.WayShelf
import com.redteam.snitunnel.net.WayState
import com.redteam.snitunnel.net.WifiHunter
import com.redteam.snitunnel.quick.VpnControl
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.profile.ShareLink
import com.redteam.snitunnel.profile.withCard
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    onBack: (() -> Unit)? = null,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onOpenServer: (String) -> Unit = {},
    onOpen: (String) -> Unit = {},
    onSettings: () -> Unit = {},
    onHome: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val pinnedId by store.pinnedId.collectAsStateWithLifecycle()
    val results by TestCache.results.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var testingIds by remember { mutableStateOf(setOf<String>()) }
    var pendingDelete by remember { mutableStateOf<MyWay?>(null) }
    var shareTarget by remember { mutableStateOf<ServerProfile?>(null) }
    var addSheet by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    var creds by remember { mutableStateOf(com.redteam.snitunnel.profile.CredentialsRepository(ctx).loadAll()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        creds = com.redteam.snitunnel.profile.CredentialsRepository(ctx).loadAll()
        onPauseOrDispose { }
    }
    // طلب فتح لوحة «+» من شاشة تانية (زي زرار + في Connect)
    LaunchedEffect(AddSheetRequest.pending) {
        if (AddSheetRequest.pending) { addSheet = true; AddSheetRequest.pending = false }
    }

    fun importText(text: String) {
        // نسخة احتياطية كاملة (من Settings ← Backup)
        if (com.redteam.snitunnel.BackupManager.looksLike(text)) {
            if (com.redteam.snitunnel.BackupManager.isEncrypted(text)) {
                scope.launch { snackbar.showSnackbar("نسخة احتياطية مشفّرة — استوردها من الإعدادات ← النسخ الاحتياطي لإدخال كلمة المرور") }
            } else {
                val r = com.redteam.snitunnel.BackupManager.import(ctx, text, null)
                creds = com.redteam.snitunnel.profile.CredentialsRepository(ctx).loadAll()
                scope.launch { snackbar.showSnackbar(r.message) }
            }
            return
        }
        // رابط بطاقة سيرفر (من make-card.sh) → بيتحفظ في Server Profile للمولّد الذكي
        com.redteam.snitunnel.profile.ServerCard.parseLink(text)?.let { card ->
            val repo = com.redteam.snitunnel.profile.CredentialsRepository(ctx)
            val all = repo.loadAll()
            val base = all.firstOrNull { it.domain.equals(card.domain, true) } ?: all.firstOrNull()
                ?: com.redteam.snitunnel.profile.ServerCredentials(name = card.name, domain = card.domain)
            repo.upsert(base.withCard(card))
            creds = repo.loadAll()
            scope.launch { snackbar.showSnackbar("حُفظت بطاقة الخادم: ${card.features().joinToString(" · ")} — شغّل «الإعداد التلقائي» من الأدوات") }
            return
        }
        // ملف AmneziaWG (.conf) — من awg-setup.sh أو تطبيق AmneziaWG
        if (com.redteam.snitunnel.profile.AwgConf.looksLike(text)) {
            val msg = try {
                val p = com.redteam.snitunnel.profile.AwgConf.parse(text)
                store.upsert(p)
                "تم استيراد ${p.name}"
            } catch (e: Exception) { "AmneziaWG: ${e.message}" }
            scope.launch { snackbar.showSnackbar(msg) }
            return
        }
        val results = ShareLink.parseAll(text)
        if (results.isEmpty()) {
            scope.launch { snackbar.showSnackbar("لم يُعثر على رابط صالح") }
            return
        }
        val ok = results.mapNotNull { it.profile }
        ok.forEach { store.upsert(it) }
        val bad = results.mapNotNull { it.error }
        scope.launch {
            val msg = buildString {
                if (ok.isNotEmpty()) append("Imported ${ok.size} server(s) | تم استيراد ${ok.size} خادم")
                if (bad.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append(bad.first())
                    if (bad.size > 1) append(" (+${bad.size - 1})")
                }
            }
            snackbar.showSnackbar(msg)
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { r ->
        r.contents?.let { importText(it) }
    }
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val text = com.redteam.snitunnel.ui.components.QrCode.decode(ctx, uri)
            if (text == null) scope.launch { snackbar.showSnackbar("لا يوجد رمز QR في الصورة") }
            else importText(text)
        }
    }

    val confLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            if (text.isNullOrBlank()) scope.launch { snackbar.showSnackbar("تعذّرت قراءة الملف") }
            else importText(text)
        }
    }

    LaunchedEffect(Unit) {
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        ServerTester.appContext = ctx.applicationContext
    }

    // ---------- 2.99.60 «طرقي» (problems.md #121) ----------
    val net = rememberNetState(notify = false)
    val status by VpnStateHolder.status.collectAsStateWithLifecycle()
    val running by VpnStateHolder.runningKey.collectAsStateWithLifecycle()
    val tried by TriedMethods.entries.collectAsStateWithLifecycle()
    val wifi by WifiHunter.state.collectAsStateWithLifecycle()
    val team by TeamBridge.view.collectAsStateWithLifecycle()
    val bg = rememberBgScope()   // «اتصل بها» بيروح للرئيسية، والاتصال لازم يكمّل
    var turn by remember { mutableIntStateOf(0) }
    var page by rememberKept<MyWays.Page?>("Ways.page") { null }
    val pruned by com.redteam.snitunnel.net.WayPrune.last.collectAsStateWithLifecycle()   // 2.99.91 (#171)
    val lanesNow = team?.lanes?.filter { it.ok }?.map { it.way.id }.orEmpty()
    LaunchedEffect(profiles, tried, wifi.at, wifi.rows.size, net.key, status, running, lanesNow, turn) {
        page = withContext(Dispatchers.IO) { runCatching { MyWays.load(ctx) }.onFailure { com.redteam.snitunnel.AppLog.w("Ways", "طرقي", it) }.getOrNull() } ?: page
    }
    var family by rememberSaveable { mutableStateOf<String?>(null) }
    var openWay by rememberSaveable { mutableStateOf("") }
    val shut = remember { mutableStateMapOf(WayShelf.OFF to true) }
    val full = remember { mutableStateMapOf<WayShelf, Boolean>() }
    var gain by remember(net.key) { mutableStateOf(TeamGain.load(ctx, net.key)) }
    var gainStep by remember { mutableStateOf<Float?>(null) }

    fun test(w: MyWay) {
        testingIds = testingIds + w.key
        scope.launch {
            TestCache.put(w.key, ServerTester.test(w.profile))
            testingIds = testingIds - w.key
        }
    }
    /** يعيد الاتصال بالطريقة النشطة. من غير إذن الـ VPN: الرئيسية بتطلبه */
    fun connectActive() {
        bg.launch {
            if (VpnControl.isActive) { VpnControl.disconnect(ctx); delay(1200) }
            if (!VpnControl.connect(ctx, exact = true)) toast(ctx, ASK_VPN)
        }
    }
    fun connect(w: MyWay) { if (!MyWays.choose(ctx, w)) connectActive(); onHome() }
    fun pin(w: MyWay) {
        if (pinnedId != null && pinnedId in w.profileIds) { store.pin(null); scope.launch { snackbar.showSnackbar("عاد الاتصال إلى التلقائي") }; return }
        MyWays.pin(ctx, w); turn++
        if (VpnControl.isActive && w.state != WayState.ON) connectActive()
        scope.launch { snackbar.showSnackbar("سيحاول التطبيق على «${w.title}» وحدها حتى تلغي التثبيت") }
    }
    fun remove(w: MyWay) { MyWays.delete(ctx, w); openWay = ""; turn++ }
    /** الرابط بيشيل الاسم اللي على السطر، مش اسم التطبيق الداخلي («مجرَّبة · …») */
    fun share(w: MyWay) { shareTarget = w.profile.copy(name = w.name) }

    pendingDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = { Icon(Icons.Filled.Delete, null) },
            title = { Text("حذف هذا الطريق؟") },
            text = { Text("سيُحذف «${d.title}» من كل مكان حُفظ فيه." + (if (d.profileIds.size > 1) " وتُحذف معه ${d.profileIds.size} نسخ متطابقة." else "") +
                if (d.seen.any { it.rank == 4 }) " وهو من الإعداد الأساسي على خادمك، فيعود إذا جلبت الطرق من الخادم مرة أخرى." else "") },
            confirmButton = { TextButton(onClick = { remove(d); pendingDelete = null }) { Text("حذف", color = BrandError) } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("إلغاء") } }
        )
    }

    shareTarget?.let { t -> ShareDialog(t) { shareTarget = null } }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                title = { Text("طرقي", style = MaterialTheme.typography.headlineLarge) },
                navigationIcon = { onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } } },
                actions = {
                    // 2.99.73 (#143): «إضافة» هنا بدل الزرار العايم، كان بيغطّي السرعة وأزرار السطر المفتوح
                    IconButton(onClick = { addSheet = true }) { Icon(Icons.Filled.Add, "إضافة طريق") }
                    IconButton(onClick = onSettings) { com.redteam.snitunnel.ui.components.SettingsGlyph("الإعدادات") }
                }
            )
        },
    ) { pad ->
        if (profiles.isEmpty() && creds.isEmpty()) {
            // 2.99.30 (التمويه): «بلا لون بعد» — حرباية شفافة وزرارين
            Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                com.redteam.snitunnel.ui.components.ChameleonScene(com.redteam.snitunnel.ui.components.ChameleonMood.CLEAR,
                    Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(28.dp))
                        .border(2.dp, SigText, RoundedCornerShape(28.dp)), description = "حرباية بلا لون")
                Text("بلا لون بعد", style = MaterialTheme.typography.headlineSmall)
                Text("أضف أول خادم لتعرف الحرباية كيف تختبئ — من الحافظة أو ملف أو QR أو من الخادم نفسه.",
                    fontSize = 14.sp, color = SigMuted)
                Button(onClick = { onOpen("lab/auto") }, modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(14.dp)) { Text("جهّز خادمي تلقائياً", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
                OutlinedButton(onClick = { addSheet = true }, modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp), border = BorderStroke(2.dp, SigText)) { Text("عندي رابط أو ملف خادم", color = SigText) }
            }
            return@Scaffold
        }
        val groups = remember(profiles, creds) { com.redteam.snitunnel.profile.ServerGroups.group(profiles, creds) }
        val showBackupHint = remember(profiles) { com.redteam.snitunnel.ui.screens.backupDue(ctx) }
        LazyColumn(
            Modifier.padding(pad), state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (showBackupHint) item(key = "backup_hint") {
                Card(onClick = onSettings, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().riseIn(0),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    border = BorderStroke(1.dp, BrandWarn.copy(alpha = 0.7f))) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Backup, null, tint = BrandWarn)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(com.redteam.snitunnel.ui.screens.backupAgeText(ctx), fontSize = 13.sp)
                            Text("أنشئ نسخة احتياطية من الإعدادات ← النسخ الاحتياطي لكي لا تضيع خوادمك.", fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            val pg = page
            if (pg == null) item(key = "wait") { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = SigLime) } }
            else {
                val fam = WayFamily.entries.firstOrNull { it.name == family }
                // 2.99.91 (#171): الطرق اللي اتشالت لوحدها (ما نجحتش أبداً أو توقفت من شهر) ترجع بلمسة لمدة 7 أيام
                if (pruned.undo) item(key = "pruned") {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SigSurface).padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("حُذفت ${pruned.count} طريقة لم تنجح أبداً أو توقفت منذ شهر", fontSize = 13.sp, color = SigMuted, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            scope.launch {
                                val n = withContext(Dispatchers.IO) { com.redteam.snitunnel.net.WayPrune.restore(ctx) }
                                turn++; snackbar.showSnackbar(if (n > 0) "استُرجعت $n طريقة" else "لا يوجد ما يُسترجع")
                            }
                        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("استرجاع") }
                    }
                }
                item(key = "families") {
                    FamilyFilter(WayFamily.entries.associateWith { f -> pg.ways.filter { it.family == f }.distinctBy { it.key }.size }, fam) { family = it?.name }
                }
                // 2.99.73 (#143): رف الشبكة اللي انت عليها الأول
                val shelves = if (pg.nets.now.startsWith("cell")) listOf(WayShelf.CELL, WayShelf.WIFI, WayShelf.OFF) else WayShelf.entries
                shelves.forEach { sh ->
                    val all = pg[sh].filter { fam == null || it.family == fam }
                    val (name, sub) = when (sh) {
                        WayShelf.WIFI -> ("الواي فاي") to pg.nets.wifiLabel + if (WifiHunter.handles(pg.nets.now)) " · الآن" else ""
                        WayShelf.CELL -> pg.nets.cellLabel to if (pg.nets.now.startsWith("cell")) "الآن" else ""
                        WayShelf.OFF -> "متوقفة" to ""
                    }
                    val open = shut[sh] != true
                    if (sh != WayShelf.OFF || all.isNotEmpty()) item(key = "s_$sh") { ShelfHeader(name, sub, all.size, open) { shut[sh] = open } }
                    if (!open) return@forEach
                    if (all.isEmpty()) { if (sh != WayShelf.OFF) item(key = "none_$sh") {
                        Hint(if (fam != null) "لا طرق من ${fam.label} هنا بعد." else if (sh == WayShelf.WIFI) "لا طرق للواي فاي بعد. شغّل البحث من «مستكشف المسارات»." else "لا طرق لبيانات الجوال بعد. شغّل البحث من «مستكشف المسارات» والواي فاي مغلق.")
                    }; return@forEach }
                    val few = if (full[sh] == true || all.size <= FEW + 2) all else all.take(FEW)
                    itemsIndexed(few, key = { _, w -> w.id }) { i, w ->
                        val top = if (i == 0) 20.dp else 0.dp; val bottom = if (i == few.lastIndex) 20.dp else 0.dp
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(SigSurface)) {
                            WayItem(w, openWay == w.id, { openWay = if (openWay == w.id) "" else w.id }, share = { share(w) }) {
                                WayDetails(w, wayFacts(w, pg.nets, name), pinned = pinnedId != null && pinnedId in w.profileIds, busy = status == VpnStatus.CONNECTING,
                                    connect = { connect(w) }, pin = { pin(w) }, rename = { MyWays.rename(ctx, w, it); turn++ }) {
                                    WayMore(w, results[w.key], w.key in testingIds, onTest = { test(w) }, onShare = { share(w) },
                                        onEdit = w.profileIds.firstOrNull()?.let { id -> { onEdit(id) } }, onDelete = { if (AppSettings(ctx).confirmDelete || w.profileIds.size > 1) pendingDelete = w else remove(w) })
                                }
                            }
                            if (i < few.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(SigLimeDim))
                        }
                    }
                    if (few.size < all.size) item(key = "all_$sh") { TextButton(onClick = { full[sh] = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("اعرض الباقي (${all.size - few.size})") } }
                    if (sh == WayShelf.WIFI && fam == null && WifiHunter.handles(pg.nets.now) && (team != null || all.count { it.mbps >= com.redteam.snitunnel.net.WifiHunterMath.GOOD } > 1)) item(key = "gain") {
                        GainCard(gain, gainStep, team = team != null, busy = status == VpnStatus.CONNECTING, ago = gain?.let { ago(it.at) }.orEmpty(), run = {
                            gainStep = 0f
                            scope.launch {
                                val g = runCatching { withContext(Dispatchers.IO) { TeamGain.run(ctx) { gainStep = it } } }.getOrNull()
                                gainStep = null; if (g != null) gain = g else snackbar.showSnackbar("انقطع الاتصال قبل أن يكتمل القياس")
                            }
                        }, connect = { if (!WifiHunter.connectTeam(ctx)) toast(ctx, ASK_VPN) })
                    }
                }
            }
            // كل طرق الخادم وخدماته في ملفه. الطرق نفسها فوق
            item(key = "servers") { Text("خوادمي", fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(start = 4.dp, top = 10.dp)) }
            items(groups, key = { "h_${it.key}" }) { g ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SigSurface).clickable { onOpenServer(g.key) }.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Dns, null, tint = SigLime, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (g.key == com.redteam.snitunnel.profile.ServerGroups.OTHER) "خوادم أخرى" else g.name, fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (g.profiles.isEmpty()) "بلا طرق محفوظة بعد" else "${waysCount(g.profiles.size)} في الحفظ", fontSize = 13.sp, color = SigMuted)
                    }
                    Text("ملف الخادم ›", fontSize = 13.sp, color = SigLime)
                }
            }
        }
    }

    if (addSheet) {
        ModalBottomSheet(onDismissRequest = { addSheet = false }, containerColor = SigSurface2,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("إضافة طريق", fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AddTile("من خادمي", Icons.Filled.Terminal, Modifier.weight(1f).riseIn(0), highlight = true) { addSheet = false; onOpen("tried") }
                    AddTile("الحافظة", Icons.Filled.ContentPaste, Modifier.weight(1f).riseIn(1)) {
                        addSheet = false
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                        if (text.isBlank()) scope.launch { snackbar.showSnackbar("الحافظة فارغة") }
                        else importText(text)
                    }
                    AddTile("ملف", Icons.Filled.FileOpen, Modifier.weight(1f).riseIn(2)) {
                        addSheet = false; confLauncher.launch(arrayOf("*/*"))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AddTile("مسح رمز QR", Icons.Filled.QrCodeScanner, Modifier.weight(1f).riseIn(3)) {
                        addSheet = false
                        scanLauncher.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("مسح رمز QR للخادم").setBeepEnabled(false).setOrientationLocked(false))
                    }
                    AddTile("صورة QR", Icons.Filled.Image, Modifier.weight(1f).riseIn(4)) {
                        addSheet = false; imageLauncher.launch("image/*")
                    }
                    AddTile("يدوي", Icons.Filled.Edit, Modifier.weight(1f).riseIn(5)) { addSheet = false; onAdd() }
                }
            }
        }
    }
}

/** طلب فتح لوحة «+» من خارج الشاشة */
object AddSheetRequest {
    var pending by mutableStateOf(false)
}

@Composable
private fun AddTile(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier,
                    highlight: Boolean = false, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(16.dp), modifier = modifier.heightIn(min = 92.dp),
        colors = CardDefaults.cardColors(containerColor = if (highlight) SigLime else SigSurface,
            contentColor = if (highlight) SigOnLime else SigText),
        border = if (highlight) null else BorderStroke(1.dp, SigLine)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = if (highlight) SigOnLime else SigLime)
            Spacer(Modifier.height(8.dp))
            Text(label, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        }
    }
}

/** كام سطر من الرف يظهر الأول */
private const val FEW = 8

/** حقايق الطريق: حالته وعائلته، ومين لقاه، ومحفوظ فين، وآخر نجاح */
private fun wayFacts(w: MyWay, n: MyWays.Nets, shelf: String): List<Pair<String, String>> = buildList {
    add("الحالة" to when (w.state) {
        WayState.ON -> "متصل بها الآن"
        WayState.OK -> "تعمل على هذه الشبكة"
        WayState.PAST -> if (w.here) "نجحت، ولم تُؤكَّد حديثاً" else "نجحت على شبكة أخرى: ${w.netLabel.ifBlank { "غير معروفة" }}"
        WayState.PART -> w.note.ifBlank { "تعمل جزئياً" }
        WayState.NEW -> "لم تُجرَّب على هذه الشبكة"
        WayState.OFF -> "لا تعمل. آخر محاولة ${ago(w.deadAt)}"
    })
    add("العائلة" to w.family.label)
    add("مصدرها" to w.from)
    add("محفوظة في" to "طرقي، رف $shelf" + if (w.profileIds.size > 1) " (${w.profileIds.size} نسخ متطابقة في سطر واحد)" else "")
    if (w.both) add("تعمل أيضاً" to if (w.shelf == WayShelf.WIFI) "على ${n.cellLabel}" else "على الواي فاي")
    if (w.okAt > 1) add("آخر نجاح" to ago(w.okAt))
}

/** اختبار ومشاركة وتعديل وحذف */
@Composable
private fun WayMore(w: MyWay, result: TestResult?, testing: Boolean, onTest: () -> Unit, onShare: () -> Unit, onEdit: (() -> Unit)?, onDelete: () -> Unit) {
    if (testing) Text("جارٍ الاختبار…", fontSize = 13.sp, color = SigMuted)
    else if (result != null) Text(if (result.ok) "ردّت خلال \u2066${result.totalMs} ms\u2069" else "لم تردّ: ${result.summary}", fontSize = 13.sp, lineHeight = 19.sp, maxLines = 3, color = if (result.ok) SigLime else BrandError)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        @Composable fun act(t: String, c: Color = SigLime, on: Boolean = true, f: () -> Unit) =
            TextButton(onClick = f, enabled = on, contentPadding = PaddingValues(horizontal = 6.dp), modifier = Modifier.heightIn(min = 48.dp)) { Text(t, fontSize = 14.sp, color = if (on) c else SigMuted) }
        act("اختبار", on = !testing, f = onTest)
        act("مشاركة", f = onShare)
        if (onEdit != null) act("تعديل", f = onEdit)
        act("حذف", BrandError, f = onDelete)
    }
}

/** عرض QR + نسخ/مشاركة اللينك. اللينك بيحتوي أسرار السيرفر (UUID/كلمة مرور) فبنحذّر قبل المشاركة */
@Composable
private fun ShareDialog(p: ServerProfile, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    // القياسي بيفتح في التطبيقات التانية، بس لو الطريق فيه تقنية الكامل هو الافتراضي عشان ماتضيعش (2.99.67، problems.md #131)
    val plain = remember(p) { ShareLink.plain(p) }
    var full by remember(p) { mutableStateOf(plain == null || ShareLink.tricky(p)) }
    val link = remember(p, full) { plain?.takeIf { !full } ?: ShareLink.exportFull(p) }
    val qr = remember(link) { com.redteam.snitunnel.ui.components.QrCode.encode(link) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (qr != null) {
                    Image(qr.asImageBitmap(), "QR", Modifier.size(240.dp).clip(RoundedCornerShape(8.dp)))
                } else {
                    Text("الرابط أطول من سعة رمز QR، استخدم النسخ.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (full) "رابط كامل، يفتح في SNI Tunnel فقط" else "رابط قياسي، يفتح في التطبيقات الأخرى أيضاً", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary)
                Text("يحتوي الرابط على بيانات الدخول إلى خادمك، فشاركه مع من تثق به فقط.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (plain != null) TextButton(onClick = { full = !full }) { Text(if (full) "استخدم الرابط القياسي" else "استخدم الرابط الكامل") }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("SNI Tunnel link", link))
                    android.widget.Toast.makeText(ctx, "تم النسخ", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("نسخ") }
                TextButton(onClick = {
                    val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, link) }
                    ctx.startActivity(Intent.createChooser(i, "مشاركة الطريق").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("مشاركة") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }
    )
}
