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
import androidx.compose.foundation.border
import com.redteam.snitunnel.net.AddressBook
import com.redteam.snitunnel.net.AddressProbe
import com.redteam.snitunnel.net.AddressPool
import com.redteam.snitunnel.net.SimilarFinder
import com.redteam.snitunnel.ui.components.WifiNamePrompt
import com.redteam.snitunnel.ui.components.rememberNetState
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Job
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
            TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text("دفتر العناوين") },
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
    val netState = rememberNetState()
    val netKey = netState.key
    val netName = netState.label
    var filter by remember { mutableStateOf("all") }       // all | ip | domain
    var showHidden by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(setOf<String>()) }
    var bulk by remember { mutableStateOf<String?>(null) }  // نص التقدم في "افحص الكل"
    var bulkJob by remember { mutableStateOf<Job?>(null) }
    var similar by remember { mutableStateOf<String?>(null) } // العنوان اللي بندوّر على شبيهه
    var ipDownNote by remember { mutableStateOf(false) }      // IP السيرفر كان مش واصل في آخر فحص
    var showAdd by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    // نحدّث الألوان كل دقيقة (الأخضر بيقدم بعد 6 ساعات)
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); tick++ } }

    val ranked = remember(items, netKey, showHidden, tick) { AddressBook.ranked(ctx, netKey, includeHidden = showHidden) }
    val list = ranked.filter { when (filter) { "ip" -> it.isIp; "domain" -> !it.isIp; else -> true } }
        .sortedWith(compareByDescending<AddressBook.Entry> { it.pinned }.thenByDescending { AddressBook.displayHealth(it, netKey).rank })
    val counts = remember(items, netKey, tick) { items.groupingBy { AddressBook.displayHealth(it, netKey) }.eachCount() }
    val excluded = remember(items, netKey) { items.count { it.hiddenOn(netKey) } }

    fun testOne(h: String, speed: Boolean) {
        testing = testing + h
        scope.launch {
            val o = AddressBook.test(ctx, h, speed)
            val r = o.addr; val mb = o.mbps
            testing = testing - h
            val addr = when (r.verdict) {
                AddressProbe.Verdict.SERVER -> "كعنوان: سيرفرك رد ✓ ${r.ms}ms${mb?.let { " · %.1f ميجا".format(it) } ?: ""}"
                AddressProbe.Verdict.CF_ONLY -> "كعنوان: " + (if (r.colo.isNotBlank()) "Cloudflare بيرد بس" else "الموقع رد بس مش هيوصّلك لسيرفرك") + " — ${r.reason}"
                AddressProbe.Verdict.DEAD -> "كعنوان: ${r.reason}"
            }
            val sni = o.sni?.let { sr -> when (sr.state) {
                "ok" -> "\nكـ SNI: ✓ عدّى ووصل لسيرفرك"
                "ipdown" -> "\nكـ SNI: ماتجرّبش — ${sr.reason}"
                else -> "\nكـ SNI: ✗ ${sr.reason}"
            } } ?: if (AddressPool.v4(h) == null && AddressBook.serverIp(ctx).isBlank())
                "\nكـ SNI: ماتجرّبش — حط IP السيرفر في ملف السيرفر (My Server)" else ""
            val msg = "$h\n$addr$sni"
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    fun findSimilar(h: String) {
        similar = h
        scope.launch {
            val o = SimilarFinder.find(ctx, h) { d, t -> similar = "$h ($d/$t)" }
            similar = null
            Toast.makeText(ctx, when {
                o.tried == 0 -> "مالقيتش مرشحين جداد لـ $h"
                o.server.isNotEmpty() -> "لقيت ${o.server.size} شبيه شغّال من ${o.tried}" + (if (o.cf.isNotEmpty()) " · و${o.cf.size} Cloudflare بس" else "")
                o.cf.isNotEmpty() -> "ولا شبيه وصل لسيرفرك · ${o.cf.size} Cloudflare بس (اتضاف منهم أصفر)"
                else -> "جرّبت ${o.tried} شبيه وولا واحد رد على الشبكة دي"
            }, Toast.LENGTH_LONG).show()
        }
    }

    fun testAllNow(targets: List<String>) {
        if (targets.isEmpty()) return
        bulk = "0/${targets.size}"
        bulkJob = scope.launch {
            try {
                val r = AddressBook.testAll(ctx, targets) { d, t -> bulk = "$d/$t" }
                ipDownNote = r.ipDown
                val sniLine = when {
                    r.ipDown -> if (r.viaHysteria) "\nكـ SNI: ماتجرّبش — سيرفرك مش بيرد على Hysteria2 (UDP) دلوقتي"
                        else "\nكـ SNI: ماتجرّبش — IP سيرفرك مش واصل على الشبكة دي دلوقتي"
                    r.noServerIp -> "\nكـ SNI: ماتجرّبش — حط IP السيرفر في ملف السيرفر"
                    r.sniOk + r.sniBad > 0 -> "\nكـ SNI" + (if (r.viaHysteria) " على Hysteria2" else "") + ": ✓ ${r.sniOk} شغّال · ✗ ${r.sniBad} محجوب"
                    else -> ""
                }
                Toast.makeText(ctx, (if (r.server + r.cf + r.sniOk > 0)
                    "كعنوان: 🟢 ${r.server} سيرفرك رد · 🟡 ${r.cf} Cloudflare بس · 🔴 ${r.dead} مابيوصّلش"
                    else "ولا عنوان رد — غالباً النت واقع، فماسجّلتش فشل") + sniLine, Toast.LENGTH_LONG).show()
            } catch (_: kotlinx.coroutines.CancellationException) {
                Toast.makeText(ctx, "اتوقف — اللي اتفحص اتسجّل", Toast.LENGTH_SHORT).show()
            } finally { bulk = null; bulkJob = null }
        }
    }

    WifiNamePrompt(netState)

    // ── الشبكة + الأزرار ──
    SectionCard(netName, Icons.Filled.NetworkCheck,
        subtitle = "🟢 ${counts[AddressBook.Health.GREEN] ?: 0} · 🟡 ${counts[AddressBook.Health.YELLOW] ?: 0} · " +
            "⚪ محتاج فحص ${(counts[AddressBook.Health.STALE] ?: 0) + (counts[AddressBook.Health.UNKNOWN] ?: 0) + (counts[AddressBook.Health.OTHER_NET] ?: 0)} · الكل ${items.size}") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showAdd = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.width(4.dp)); Text("إضافة")
            }
            if (bulk != null) OutlinedButton(onClick = { bulkJob?.cancel() }, modifier = Modifier.weight(1f)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp))
                Text("${bulk!!} · إيقاف")
            } else OutlinedButton(enabled = items.isNotEmpty(), onClick = {
                // الكل فعلاً — والمستبعدين كمان، عشان اللي رجع يشتغل يظهر تاني
                testAllNow(AddressBook.ranked(ctx, netKey, includeHidden = true)
                    .filter { when (filter) { "ip" -> it.isIp; "domain" -> !it.isIp; else -> true } }.map { it.host })
            }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(4.dp)); Text("افحص الكل")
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
        if (excluded > 0) Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showHidden = !showHidden }, modifier = Modifier.weight(1f)) {
                Text(if (showHidden) "إخفاء المستبعدين" else "مستبعد $excluded (فشلوا 3 مرات هنا) — اعرضهم", fontSize = 12.sp)
            }
            TextButton(onClick = {
                val (rm, kept) = AddressBook.removeExcluded(ctx, netKey)
                Toast.makeText(ctx, "اتمسح $rm" + (if (kept > 0) " · سبت $kept لأنهم شغّالين على شبكة تانية" else ""),
                    Toast.LENGTH_LONG).show()
            }) { Text("امسحهم", color = BrandError, fontSize = 12.sp) }
        }
        similar?.let { Hint("بدوّر على شبيه $it…") }
        if (ipDownNote) Text("سيرفرك ماكانش واصل وقت الفحص، فالأسماء ماتجرّبتش كـ SNI (مش ذنبها). " +
            "استخدم Cloudflare أو GooseRelay دلوقتي، وجرّب تاني بعدين.", fontSize = 12.sp, color = BrandWarn)
        Hint("كل دومين بيتجرّب بطريقتين: كعنوان (التطبيق بيتصل بيه) وكـ SNI (التطبيق بيتصل بسيرفرك ويكتب اسمه). " +
            "🟢 سيرفرك رد (آخر 6 ساعات) · 🟡 Cloudflare بيرد بس · 🔴 مابيوصّلش لسيرفرك · ⚪ محتاج فحص. " +
            "\"افحص الكل\" بيبعت طلب حقيقي لسيرفرك من كل عنوان (8 مع بعض). اسحب العنوان عشان تحذفه · ⭐ للتثبيت.")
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
                AddressRow(e, netKey, tick, testing = e.host in testing,
                    onClick = pick?.let { p -> { p(e.host) } },
                    onPin = { AddressBook.togglePin(ctx, e.host) },
                    onTest = { testOne(e.host, false) },
                    onSpeed = { testOne(e.host, true) },
                    onSimilar = if (similar == null) ({ findSimilar(e.host) }) else null,
                    onUseAsSni = if (!e.isIp && e.on(netKey)?.sl == "ok") ({
                        val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
                        val hy = store.profiles.value.filter { it.protocol.isHysteria }
                        if (hy.isEmpty()) Toast.makeText(ctx, "مفيش سيرفر Hysteria2 — اعمل واحد الأول", Toast.LENGTH_SHORT).show()
                        else {
                            hy.forEach { store.upsert(it.copy(hySni = e.host)) }
                            Toast.makeText(ctx, "سيرفرات Hysteria2 بقت بتستخدم ${e.host} كـ SNI", Toast.LENGTH_LONG).show()
                        }
                    }) else null,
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
        if (test && hosts.isNotEmpty() && bulk == null) testAllNow(hosts)
    }
}

/** لون كل حالة */
internal fun healthColor(h: AddressBook.Health): Color = when (h) {
    AddressBook.Health.GREEN -> BrandSuccess
    AddressBook.Health.YELLOW -> BrandWarn
    AddressBook.Health.RED -> BrandError
    else -> Color.Gray
}

@Composable
private fun AddressRow(
    e: AddressBook.Entry, netKey: String, tick: Int, testing: Boolean, onClick: (() -> Unit)?,
    onPin: () -> Unit, onTest: () -> Unit, onSpeed: () -> Unit, onSimilar: (() -> Unit)?, onCopy: () -> Unit, onDelete: () -> Unit,
    onUseAsSni: (() -> Unit)? = null
) {
    var menu by remember { mutableStateOf(false) }
    val h = remember(e, netKey, tick) { AddressBook.displayHealth(e, netKey) }
    val ah = remember(e, netKey, tick) { AddressBook.health(e, netKey) }
    val sh = remember(e, netKey, tick) { AddressBook.sniHealth(e, netKey) }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        val c = healthColor(h)
        if (h == AddressBook.Health.STALE || h == AddressBook.Health.OTHER_NET)
            Box(Modifier.size(10.dp).clip(CircleShape).border(2.dp, c, CircleShape))
        else Box(Modifier.size(10.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(e.host, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text((if (e.isIp) "" else "كعنوان: ") + AddressBook.summary(e, netKey),
                fontSize = 11.sp, color = when (ah) {
                    AddressBook.Health.YELLOW -> BrandWarn
                    AddressBook.Health.GREEN -> BrandSuccess
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                })
            AddressBook.sniSummary(e, netKey)?.let { t ->
                Text(t, fontSize = 11.sp, color = when (sh) {
                    AddressBook.Health.GREEN -> BrandSuccess
                    AddressBook.Health.RED -> BrandError
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                })
            }
            AddressBook.siteSummary(e, netKey)?.let { t ->
                Text(t, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
                if (onUseAsSni != null) DropdownMenuItem({ Text("استخدمه كـ SNI في Hysteria2") }, { menu = false; onUseAsSni() },
                    leadingIcon = { Icon(Icons.Filled.Speed, null) })
                if (onSimilar != null) DropdownMenuItem({ Text("دوّر على شبيه") }, { menu = false; onSimilar() },
                    leadingIcon = { Icon(Icons.Filled.TravelExplore, null) })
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
