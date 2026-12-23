package com.redteam.snitunnel.ui.screens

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
import com.redteam.snitunnel.net.ServerTester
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
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    onBack: (() -> Unit)? = null,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onOpenServer: (String) -> Unit = {},
    onOpen: (String) -> Unit = {},
    onSettings: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val results by TestCache.results.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var testingIds by remember { mutableStateOf(setOf<String>()) }
    var pendingDelete by remember { mutableStateOf<ServerProfile?>(null) }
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

    fun test(list: List<ServerProfile>) {
        testingIds = testingIds + list.map { it.id }
        list.forEach { p ->
            scope.launch {
                val r = ServerTester.test(p)
                TestCache.put(p.id, r)
                testingIds = testingIds - p.id
            }
        }
    }

    pendingDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = { Icon(Icons.Filled.Delete, null) },
            title = { Text("حذف الخادم؟") },
            text = { Text("سيُحذف «${d.name}» نهائياً.") },
            confirmButton = { TextButton(onClick = { store.delete(d.id); pendingDelete = null }) { Text("حذف") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("إلغاء") } }
        )
    }

    shareTarget?.let { t -> ShareDialog(t) { shareTarget = null } }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // زرار «إضافة» بيصغر لـ «+» بس وانت بتنزل في القايمة، عشان مايغطيش ⋮ بتاع الكروت
    val fabExpanded by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 40 } }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                title = { Text("الخوادم") },
                navigationIcon = { onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } } },
                actions = {
                    TextButton(enabled = profiles.isNotEmpty() && testingIds.isEmpty(), onClick = { test(profiles) }) {
                        Icon(Icons.Filled.NetworkCheck, null); Spacer(Modifier.width(6.dp)); Text("اختبار الكل")
                    }
                    IconButton(onClick = onSettings) { com.redteam.snitunnel.ui.components.SettingsGlyph("الإعدادات") }
                }
            )
        },
        floatingActionButton = {
            // 2.99.30: الزرار بيستخبى وإنت بتمرّر (كان بيغطّي الكروت)، وبيرجع لما تقف
            androidx.compose.animation.AnimatedVisibility(!listState.isScrollInProgress || fabExpanded,
                enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(),
                exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut()) {
                ExtendedFloatingActionButton(onClick = { addSheet = true }, icon = { Icon(Icons.Filled.Add, "إضافة") },
                    text = { Text("إضافة", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) },
                    expanded = fabExpanded,
                    shape = RoundedCornerShape(14.dp), containerColor = SigLime, contentColor = SigOnLime)
            }
        }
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
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (showBackupHint) item(key = "backup_hint") {
                Card(onClick = onSettings, shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth().riseIn(0),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    border = BorderStroke(1.dp, BrandWarn.copy(alpha = 0.7f))) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Backup, null, tint = BrandWarn)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(com.redteam.snitunnel.ui.screens.backupAgeText(ctx), fontSize = 13.sp)
                            Text("أنشئ نسخة احتياطية من الإعدادات ← النسخ الاحتياطي لكي لا تضيع خوادمك.", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            groups.forEach { g ->
                item(key = "h_${g.key}") {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(6.dp))
                            .clickable { onOpenServer(g.key) }.padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Dns, null, tint = SigLime, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(g.name, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(g.domain, "${g.profiles.size} طرق").filter { it.isNotBlank() }.joinToString(" · "),
                                style = mono("ع"), fontSize = 11.sp, color = SigMuted)
                        }
                        Text("ملف الخادم ›", fontSize = 12.sp, color = SigLime)
                    }
                }
                if (g.profiles.isEmpty()) item(key = "e_${g.key}") {
                    Hint("لا توجد طرق اتصال لهذا الخادم بعد — افتح ملفه وشغّل Auto Setup.")
                }
                itemsIndexed(g.profiles, key = { _, it -> it.id }) { i, p ->
                    Box(Modifier.riseIn(i + 1)) {
                    ServerCard(
                        p = p,
                        active = p.id == activeId,
                        result = results[p.id],
                        testing = p.id in testingIds,
                        onSelect = { store.setActive(p.id); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx) },
                        onEdit = { onEdit(p.id) },
                        onShare = { shareTarget = p },
                        onDuplicate = { store.upsert(p.copy(id = UUID.randomUUID().toString(), name = p.name + " (copy)")) },
                        onTest = { test(listOf(p)) },
                        onDelete = { if (AppSettings(ctx).confirmDelete) pendingDelete = p else store.delete(p.id) }
                    )
                    }
                }
            }
        }
    }

    if (addSheet) {
        ModalBottomSheet(onDismissRequest = { addSheet = false }, containerColor = SigSurface2,
            shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("إضافة خادم", fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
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
    Card(onClick = onClick, shape = RoundedCornerShape(6.dp), modifier = modifier.heightIn(min = 92.dp),
        colors = CardDefaults.cardColors(containerColor = if (highlight) SigLime else SigSurface,
            contentColor = if (highlight) SigOnLime else SigText),
        border = if (highlight) null else BorderStroke(1.dp, SigLine)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = if (highlight) SigOnLime else SigLime)
            Spacer(Modifier.height(8.dp))
            Text(label, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        }
    }
}

@Composable
private fun ServerCard(
    p: ServerProfile, active: Boolean, result: TestResult?, testing: Boolean,
    onSelect: () -> Unit, onEdit: () -> Unit, onShare: () -> Unit, onDuplicate: () -> Unit, onTest: () -> Unit, onDelete: () -> Unit
) {
    val st = p.protocol.style()
    var menu by remember { mutableStateOf(false) }
    val border by androidx.compose.animation.animateColorAsState(if (active) SigLime else SigLine, label = "b")
    Card(
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, border),
        colors = CardDefaults.cardColors(containerColor = SigSurface),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onSelect)
    ) {
        // 2.99.30 (التمويه): كل خادم = لون الحرباية بتتلوّن بيه؛ المقفول هنا باهت ومتقطّع
        val ctxIcon = LocalContext.current
        val memIcon = remember(p.id, result) { com.redteam.snitunnel.NetworkMemory.stat(ctxIcon, p.id) }
        val blockedHere = result?.ok == false || (memIcon.tried && memIcon.ok == 0 && memIcon.fail >= 2)
        Row(Modifier.padding(start = 10.dp, end = 2.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            com.redteam.snitunnel.ui.components.ChameleonIcon(
                if (blockedHere) com.redteam.snitunnel.ui.components.ChameleonArt.ClearSkin
                else com.redteam.snitunnel.ui.components.ChameleonArt.skinFor(p.id),
                Modifier.size(56.dp, 38.dp), dashed = blockedHere)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProtoTag(st.short, active)
                    Spacer(Modifier.width(8.dp))
                    Text(p.cardName(), fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
                Text(p.displayAddress(), style = MonoStyle, fontSize = 11.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = SigMuted)
                if (active) Text("ترتديه الحرباية الآن", fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    color = SigOnLime, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(SigLime).padding(horizontal = 8.dp, vertical = 1.dp))
                val ctxNet = LocalContext.current
                val mem = remember(p.id, result) { com.redteam.snitunnel.NetworkMemory.stat(ctxNet, p.id) }
                if (mem.tried && result == null && !testing) {
                    Text(if (mem.ok > 0) "هنا: ${mem.ok}/${mem.ok + mem.fail} نجاح" else "هنا: فشل ${mem.fail}×",
                        style = mono("ع"), fontSize = 10.sp, color = if (mem.ok > 0) SigLime else BrandError)
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                testing -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = SigLime)
                result?.ok == true -> Text("\u2066${result.totalMs} ms\u2069", style = MonoStyle, fontSize = 12.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = SigLime)
                result != null -> Text("✗", style = MonoStyle, fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = BrandError)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "القائمة", tint = SigMuted) }
                DropdownMenu(menu, { menu = false }) {
                    MenuItem("تعديل", Icons.Filled.Edit) { menu = false; onEdit() }
                    MenuItem("Share / QR", Icons.Filled.QrCode2) { menu = false; onShare() }
                    MenuItem("تكرار", Icons.Filled.ContentCopy) { menu = false; onDuplicate() }
                    MenuItem("اختبار", Icons.Filled.NetworkCheck) { menu = false; onTest() }
                    HorizontalDivider()
                    MenuItem("حذف", Icons.Filled.Delete, MaterialTheme.colorScheme.error) { menu = false; onDelete() }
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, color: Color) {
    Text(text, fontSize = 11.sp, color = color,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 2.dp))
}

@Composable
private fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                     tint: Color = Color.Unspecified, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text, color = tint) },
        leadingIcon = { Icon(icon, null, tint = if (tint == Color.Unspecified) LocalContentColor.current else tint) },
        onClick = onClick)
}

/** عرض QR + نسخ/مشاركة اللينك. اللينك بيحتوي أسرار السيرفر (UUID/كلمة مرور) فبنحذّر قبل المشاركة */
@Composable
private fun ShareDialog(p: ServerProfile, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var full by remember { mutableStateOf(false) }
    val link = remember(p, full) { if (full) ShareLink.exportFull(p) else ShareLink.export(p) }
    val standard = !link.startsWith(ShareLink.APP_SCHEME)
    val qr = remember(link) { com.redteam.snitunnel.ui.components.QrCode.encode(link) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (qr != null) {
                    Image(qr.asImageBitmap(), "QR", Modifier.size(240.dp).clip(RoundedCornerShape(8.dp)))
                } else {
                    Text("Link too long for a QR code — use Copy | الرابط أطول من سعة QR، استخدم النسخ.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (standard) "رابط قياسي" else "SNI Tunnel full config", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary)
                Text("This link contains the server credentials. Share it only with people you trust. | يحتوي الرابط على بيانات الدخول للخادم، شاركه مع من تثق به فقط.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (standard) {
                    TextButton(onClick = { full = true }) { Text("استخدام إعداد SNI Tunnel الكامل بدلاً من ذلك") }
                }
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
                    ctx.startActivity(Intent.createChooser(i, "مشاركة الخادم").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("مشاركة") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }
    )
}
