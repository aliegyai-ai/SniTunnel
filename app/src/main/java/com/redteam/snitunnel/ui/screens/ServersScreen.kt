package com.redteam.snitunnel.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
fun ServersScreen(onBack: (() -> Unit)? = null, onAdd: () -> Unit, onEdit: (String) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val results by TestCache.results.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var testingIds by remember { mutableStateOf(setOf<String>()) }
    var pendingDelete by remember { mutableStateOf<ServerProfile?>(null) }
    var shareTarget by remember { mutableStateOf<ServerProfile?>(null) }
    var importMenu by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    fun importText(text: String) {
        // رابط بطاقة سيرفر (من make-card.sh) → بيتحفظ في Server Profile للمولّد الذكي
        com.redteam.snitunnel.profile.ServerCard.parseLink(text)?.let { card ->
            val repo = com.redteam.snitunnel.profile.CredentialsRepository(ctx)
            val all = repo.loadAll()
            val base = all.firstOrNull { it.domain.equals(card.domain, true) } ?: all.firstOrNull()
                ?: com.redteam.snitunnel.profile.ServerCredentials(name = card.name, domain = card.domain)
            repo.upsert(base.withCard(card))
            scope.launch { snackbar.showSnackbar("Server card saved | اتحفظت بطاقة السيرفر: ${card.features().joinToString(" · ")} — شغّل Auto Setup من المختبر") }
            return
        }
        // ملف AmneziaWG (.conf) — من awg-setup.sh أو تطبيق AmneziaWG
        if (com.redteam.snitunnel.profile.AwgConf.looksLike(text)) {
            val msg = try {
                val p = com.redteam.snitunnel.profile.AwgConf.parse(text)
                store.upsert(p)
                "Imported AmneziaWG | تم استيراد ${p.name}"
            } catch (e: Exception) { "AmneziaWG: ${e.message}" }
            scope.launch { snackbar.showSnackbar(msg) }
            return
        }
        val results = ShareLink.parseAll(text)
        if (results.isEmpty()) {
            scope.launch { snackbar.showSnackbar("No valid link found | لم يتم العثور على رابط صالح") }
            return
        }
        val ok = results.mapNotNull { it.profile }
        ok.forEach { store.upsert(it) }
        val bad = results.mapNotNull { it.error }
        scope.launch {
            val msg = buildString {
                if (ok.isNotEmpty()) append("Imported ${ok.size} server(s) | تم استيراد ${ok.size} سيرفر")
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
            if (text == null) scope.launch { snackbar.showSnackbar("No QR code found in image | لا يوجد رمز QR في الصورة") }
            else importText(text)
        }
    }

    val confLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            if (text.isNullOrBlank()) scope.launch { snackbar.showSnackbar("Cannot read file | تعذّرت قراءة الملف") }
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
            title = { Text("Delete Server?") },
            text = { Text("سيُحذف «${d.name}» نهائياً.") },
            confirmButton = { TextButton(onClick = { store.delete(d.id); pendingDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }

    shareTarget?.let { t -> ShareDialog(t) { shareTarget = null } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Servers") },
                navigationIcon = { onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } } },
                actions = {
                    Box {
                        IconButton(onClick = { importMenu = true }) { Icon(Icons.Filled.Download, "Import") }
                        DropdownMenu(importMenu, { importMenu = false }) {
                            MenuItem("Import from Clipboard", Icons.Filled.ContentPaste) {
                                importMenu = false
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                if (text.isBlank()) scope.launch { snackbar.showSnackbar("Clipboard is empty | الحافظة فارغة") }
                                else importText(text)
                            }
                            MenuItem("Scan QR Code", Icons.Filled.QrCodeScanner) {
                                importMenu = false
                                scanLauncher.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("Scan a server QR code").setBeepEnabled(false).setOrientationLocked(false))
                            }
                            MenuItem("Import QR from Image", Icons.Filled.Image) {
                                importMenu = false; imageLauncher.launch("image/*")
                            }
                            MenuItem("Import .conf File (AmneziaWG)", Icons.Filled.FileOpen) {
                                importMenu = false; confLauncher.launch(arrayOf("*/*"))
                            }
                        }
                    }
                    TextButton(enabled = profiles.isNotEmpty() && testingIds.isEmpty(), onClick = { test(profiles) }) {
                        Icon(Icons.Filled.NetworkCheck, null); Spacer(Modifier.width(6.dp)); Text("Test All")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add") })
        }
    ) { pad ->
        if (profiles.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Dns, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text("No servers", style = MaterialTheme.typography.titleMedium)
                    Hint("اضغط Add لإضافة أول إعداد اتصال.")
                }
            }
            return@Scaffold
        }
        val grouped = profiles.groupBy { it.protocol.style().group }
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GROUP_ORDER.filter { grouped.containsKey(it) }.forEach { group ->
                item(key = "h_$group") {
                    Text(group.uppercase(), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 10.dp, start = 4.dp))
                }
                items(grouped.getValue(group), key = { it.id }) { p ->
                    ServerCard(
                        p = p,
                        active = p.id == activeId,
                        result = results[p.id],
                        testing = p.id in testingIds,
                        onSelect = { store.setActive(p.id) },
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

@Composable
private fun ServerCard(
    p: ServerProfile, active: Boolean, result: TestResult?, testing: Boolean,
    onSelect: () -> Unit, onEdit: () -> Unit, onShare: () -> Unit, onDuplicate: () -> Unit, onTest: () -> Unit, onDelete: () -> Unit
) {
    val st = p.protocol.style()
    var menu by remember { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(16.dp),
        border = if (active) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onSelect)
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(42.dp).clip(CircleShape).background(st.color.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) { Icon(st.icon, null, tint = st.color) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (active) {
                        Spacer(Modifier.width(6.dp))
                        Chip("Active", MaterialTheme.colorScheme.primary)
                    }
                }
                Text("${st.short} · ${p.displayAddress()}", fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val ctxNet = LocalContext.current
                val mem = remember(p.id, result) { com.redteam.snitunnel.NetworkMemory.stat(ctxNet, p.id) }
                if (mem.tried && result == null && !testing) {
                    Chip(if (mem.ok > 0) "Here: ${mem.ok}/${mem.ok + mem.fail} · score ${mem.score}" else "Here: failed ${mem.fail}×",
                        if (mem.ok > 0) BrandSuccess else BrandError)
                }
                when {
                    testing -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                        Spacer(Modifier.width(6.dp)); Text("Testing…", fontSize = 11.sp)
                    }
                    result?.ok == true -> Chip("Online · ${result.totalMs} ms", BrandSuccess)
                    result != null -> Chip("Failed", BrandError)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                DropdownMenu(menu, { menu = false }) {
                    MenuItem("Edit", Icons.Filled.Edit) { menu = false; onEdit() }
                    MenuItem("Share / QR", Icons.Filled.QrCode2) { menu = false; onShare() }
                    MenuItem("Duplicate", Icons.Filled.ContentCopy) { menu = false; onDuplicate() }
                    MenuItem("Test", Icons.Filled.NetworkCheck) { menu = false; onTest() }
                    HorizontalDivider()
                    MenuItem("Delete", Icons.Filled.Delete, MaterialTheme.colorScheme.error) { menu = false; onDelete() }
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
                Text(if (standard) "Standard link" else "SNI Tunnel full config", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary)
                Text("This link contains the server credentials. Share it only with people you trust. | يحتوي الرابط على بيانات الدخول للسيرفر، شاركه مع من تثق به فقط.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (standard) {
                    TextButton(onClick = { full = true }) { Text("Use full SNI Tunnel config instead") }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("SNI Tunnel link", link))
                    android.widget.Toast.makeText(ctx, "Copied | تم النسخ", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("Copy") }
                TextButton(onClick = {
                    val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, link) }
                    ctx.startActivity(Intent.createChooser(i, "Share server").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Share") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
