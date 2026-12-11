package com.redteam.snitunnel.ui.screens.lab

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.redteam.snitunnel.net.AddressBook
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch

/** فتح الدفتر من أي خانة عنوان: بنحط هنا الدالة اللي هتستقبل العنوان المختار */
object AddressBookUi {
    const val MANAGE = "__manage_addresses__"
    val picker = mutableStateOf<((String) -> Unit)?>(null)
}

@Composable
fun AddressBookScreen(onBack: () -> Unit) {
    LabScaffold("Address Book", onBack) { AddressBookContent(pick = null) }
}

/** الدفتر بملء الشاشة — بيتفتح من خانة Address؛ الضغط على عنوان بيختاره */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddressBookDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("دفتر العناوين") },
                navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, null) } })
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AddressBookContent(pick = onPick)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.AddressBookContent(pick: ((String) -> Unit)?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { AddressBook.ensure(ctx) }
    val items by AddressBook.items.collectAsState()
    val (netKey, netName) = remember(items) { AddressBook.net(ctx) }
    var filter by remember { mutableStateOf("all") }       // all | ip | domain
    var showHidden by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(setOf<String>()) }
    var bulk by remember { mutableStateOf<String?>(null) }  // نص التقدم في "افحص الكل"
    var showAdd by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }

    val ranked = remember(items, netKey, showHidden) { AddressBook.ranked(ctx, netKey, includeHidden = showHidden) }
    val list = ranked.filter { when (filter) { "ip" -> it.isIp; "domain" -> !it.isIp; else -> true } }
    val working = items.count { AddressBook.health(it, netKey) == 1 }
    val hidden = items.count { it.hiddenOn(netKey) }

    fun testOne(h: String, speed: Boolean) {
        testing = testing + h
        scope.launch {
            val (ms, mb) = AddressBook.test(ctx, h, speed)
            testing = testing - h
            Toast.makeText(ctx, if (ms != null) "$h: ${ms}ms${mb?.let { " · %.1f ميجا".format(it) } ?: ""}" else "$h: مابيوصلش للسيرفر",
                Toast.LENGTH_SHORT).show()
        }
    }

    // ── الشبكة + الأزرار ──
    SectionCard(netName, Icons.Filled.NetworkCheck,
        subtitle = "شغّال هنا $working · الكل ${items.size}" + (if (hidden > 0) " · مخفي $hidden" else "")) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showAdd = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.width(4.dp)); Text("إضافة")
            }
            OutlinedButton(enabled = bulk == null && list.isNotEmpty(), onClick = {
                val targets = list.take(30).map { it.host }
                bulk = "0/${targets.size}"
                scope.launch {
                    val n = AddressBook.testAll(ctx, targets) { d, t -> bulk = "$d/$t" }
                    bulk = null
                    Toast.makeText(ctx, if (n > 0) "شغّال $n من ${targets.size}" else "ولا عنوان ردّ — غالباً النت واقع، فماسجّلتش فشل", Toast.LENGTH_LONG).show()
                }
            }, modifier = Modifier.weight(1f)) {
                if (bulk != null) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(4.dp)); Text(bulk!!) }
                else { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(4.dp)); Text("افحص الكل") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(filter == "all", { filter = "all" }, { Text("الكل") })
            FilterChip(filter == "ip", { filter = "ip" }, { Text("IP") })
            FilterChip(filter == "domain", { filter = "domain" }, { Text("دومينات") })
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                val n = AddressBook.cleanup(ctx)
                Toast.makeText(ctx, if (n > 0) "اتمسح $n عنوان قديم" else "مفيش حاجة تتمسح", Toast.LENGTH_SHORT).show()
            }) { Text("تنظيف") }
        }
        if (hidden > 0) Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(showHidden, { showHidden = it }); Spacer(Modifier.width(8.dp))
            Text("إظهار اللي فشل 3 مرات على الشبكة دي", fontSize = 12.sp)
        }
        Hint("اسحب العنوان يمين أو شمال عشان تحذفه · ⭐ للتثبيت (مابيتمسحش أبداً) · \"افحص الكل\" بيفحص أول 30 بسرعة من غير تحميل.")
    }

    SnackbarHost(snack)

    if (list.isEmpty()) Hint("الدفتر فاضي على الفلتر ده. اضغط \"إضافة\" والصق عناوين، أو شغّل Cloudflare Hunter.")

    list.forEach { e ->
        key(e.host) {
            val dismiss = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
                if (v != SwipeToDismissBoxValue.Settled) {
                    AddressBook.remove(ctx, e.host)
                    scope.launch {
                        val r = snack.showSnackbar("اتحذف ${e.host}", actionLabel = "تراجع", duration = SnackbarDuration.Short)
                        if (r == SnackbarResult.ActionPerformed) AddressBook.restore(ctx, e)
                    }
                    true
                } else false
            })
            SwipeToDismissBox(dismiss, backgroundContent = {
                Box(Modifier.fillMaxSize().background(BrandError.copy(alpha = 0.25f)).padding(horizontal = 20.dp),
                    contentAlignment = Alignment.CenterEnd) { Icon(Icons.Filled.Delete, null, tint = BrandError) }
            }) {
                AddressRow(e, netKey, testing = e.host in testing,
                    onClick = pick?.let { p -> { p(e.host) } },
                    onPin = { AddressBook.togglePin(ctx, e.host) },
                    onTest = { testOne(e.host, false) },
                    onSpeed = { testOne(e.host, true) },
                    onCopy = { clipboard.setText(AnnotatedString(e.host)); Toast.makeText(ctx, "اتنسخ", Toast.LENGTH_SHORT).show() },
                    onDelete = { AddressBook.remove(ctx, e.host) })
            }
        }
        HorizontalDivider()
    }
    Spacer(Modifier.height(24.dp))

    if (showAdd) AddDialog(onDismiss = { showAdd = false }) { text, test ->
        val hosts = AddressBook.parse(text)
        val n = AddressBook.add(ctx, hosts, "user")
        showAdd = false
        Toast.makeText(ctx, "اتضاف $n جديد${if (hosts.size > n) " (${hosts.size - n} موجودين قبل كده)" else ""}", Toast.LENGTH_SHORT).show()
        if (test && hosts.isNotEmpty()) {
            bulk = "0/${hosts.size}"
            scope.launch { AddressBook.testAll(ctx, hosts) { d, t -> bulk = "$d/$t" }; bulk = null }
        }
    }
}

@Composable
private fun AddressRow(
    e: AddressBook.Entry, netKey: String, testing: Boolean, onClick: (() -> Unit)?,
    onPin: () -> Unit, onTest: () -> Unit, onSpeed: () -> Unit, onCopy: () -> Unit, onDelete: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val h = AddressBook.health(e, netKey)
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(
            when (h) { 1 -> BrandSuccess; -1 -> BrandError; else -> Color.Gray }))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(e.host, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(AddressBook.summary(e, netKey) + (if (e.isIp) "" else " · دومين"),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (testing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        IconButton(onClick = onPin) {
            Icon(if (e.pinned) Icons.Filled.Star else Icons.Filled.StarBorder, "Pin",
                tint = if (e.pinned) Color(0xFFFACC15) else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("افحص دلوقتي") }, { menu = false; onTest() }, leadingIcon = { Icon(Icons.Filled.NetworkPing, null) })
                DropdownMenuItem({ Text("افحص + سرعة (~5 ميجا)") }, { menu = false; onSpeed() }, leadingIcon = { Icon(Icons.Filled.Speed, null) })
                DropdownMenuItem({ Text("نسخ") }, { menu = false; onCopy() }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) })
                DropdownMenuItem({ Text("حذف") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Filled.Delete, null) })
            }
        }
    }
}

@Composable
private fun AddDialog(onDismiss: () -> Unit, onAdd: (String, Boolean) -> Unit) {
    var text by remember { mutableStateOf("") }
    var test by remember { mutableStateOf(true) }
    val n = remember(text) { AddressBook.parse(text).size }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("إضافة عناوين") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 140.dp),
                    placeholder = { Text("104.16.0.1\nwww.example.com\n…") },
                    supportingText = { Text("عنوان في كل سطر أو بينهم فاصلة — البورت بيتشال لوحده · صالح: $n") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(test, { test = it }); Text("افحصهم بعد الإضافة", fontSize = 13.sp)
                }
            }
        },
        confirmButton = { TextButton(enabled = n > 0, onClick = { onAdd(text, test) }) { Text("إضافة $n") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } })
}
