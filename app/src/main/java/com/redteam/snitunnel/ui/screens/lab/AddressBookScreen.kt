package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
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
import com.redteam.snitunnel.ui.components.rememberNetState
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Job
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.components.SigCard
import com.redteam.snitunnel.ui.components.SectionLabel
import com.redteam.snitunnel.ui.theme.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch

/** فتح الدفتر من أي خانة عنوان: بنحط هنا الدالة اللي هتستقبل العنوان المختار */
object AddressBookUi {
    const val MANAGE = "__manage_addresses__"
    val picker = mutableStateOf<((String) -> Unit)?>(null)
}

@Composable
fun AddressBookScreen(onBack: () -> Unit, onOpen: (String) -> Unit = {}) {
    LabScaffold("دفتر العناوين", onBack, info = "عناوين Cloudflare حسب الشبكة: العاملة هنا، والتي تحتاج إلى فحص، والمقطوعة.\n\n" +
        "«تنظيف المقطوع» يحذف فقط العناوين التي لم تعمل مطلقاً على أي شبكة وفشلت 3 مرات متتالية. أما المثبّت فلا يُحذف.\n\n" +
        "• اسم الواي فاي يُضبط من شريحة الشبكة في الرئيسية.") { AddressBookContent(pick = null, onFinder = { onOpen("lab/finder") }) }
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
fun ColumnScope.AddressBookContent(pick: ((String) -> Unit)?, onFinder: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { AddressBook.ensure(ctx) }
    val items by AddressBook.items.collectAsState()
    val netState = rememberNetState()
    val netKey = netState.key
    val netName = netState.label
    var filter by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.filter") { "all" }       // all | ip | domain
    var showHidden by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.showHidden") { false }
    var testing by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.testing") { setOf<String>() }
    var bulk by com.redteam.snitunnel.ui.components.rememberKept<String?>("AddressBook.bulk") { null }  // نص التقدم في "افحص الكل"
    var bulkJob by com.redteam.snitunnel.ui.components.rememberKept<Job?>("AddressBook.bulkJob") { null }
    var similar by com.redteam.snitunnel.ui.components.rememberKept<String?>("AddressBook.similar") { null } // العنوان الذي بندوّر على شبيهه
    var ipDownNote by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.ipDownNote") { false }      // IP الخادم كان مش واصل في آخر فحص
    var showAdd by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.showAdd") { false }
    val snack = remember { SnackbarHostState() }
    // نحدّث الألوان كل دقيقة (الأخضر بيقدم بعد 6 ساعات)
    var tick by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.tick") { 0 }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); tick++ } }

    var tab by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.tab") { 0 }                // 0 تعمل · 1 محتاجة فحص · 2 مقطوعة
    var query by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.query") { "" }
    var limit by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.limit") { 60 }
    var expanded by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.expanded") { setOf<String>() }
    var sheetFor by com.redteam.snitunnel.ui.components.rememberKept<String?>("AddressBook.sheetFor") { null }
    var confirmClean by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.confirmClean") { 0 }
    // 2.73: التحديد والحذف الجماعي
    var selecting by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.selecting") { false }
    var selected by com.redteam.snitunnel.ui.components.rememberKept("AddressBook.selected") { setOf<String>() }
    var bookMenu by remember { mutableStateOf(false) }
    /** الحذف المطلوب تأكيده: (العناوين، عنوان الرسالة) */
    var askDelete by remember { mutableStateOf<Pair<List<String>, String>?>(null) }
    var withPinned by remember { mutableStateOf(false) }
    LaunchedEffect(tab, query, filter) { limit = 60 }

    // كل العناوين (بالمستبعدين) مرتّبة للشبكة دي
    val ranked = remember(items, netKey, tick) { AddressBook.ranked(ctx, netKey, includeHidden = true) }
    val matched = ranked.filter { e ->
        (when (filter) { "ip" -> e.isIp; "domain" -> !e.isIp; else -> true }) &&
            (query.isBlank() || e.host.contains(query.trim(), ignoreCase = true))
    }
    fun tabOf(e: AddressBook.Entry): Int = if (e.hiddenOn(netKey)) 2 else when (AddressBook.displayHealth(e, netKey)) {
        AddressBook.Health.GREEN -> 0
        AddressBook.Health.YELLOW, AddressBook.Health.RED -> 2
        else -> 1
    }
    val pinned = matched.filter { it.pinned }
    val byTab = remember(matched, netKey, tick) { matched.filter { !it.pinned }.groupBy { tabOf(it) } }
    val tabCounts = listOf(0, 1, 2).map { byTab[it]?.size ?: 0 }
    val list = byTab[tab].orEmpty()
    val excluded = remember(items, netKey) { items.count { it.hiddenOn(netKey) } }

    fun testOne(h: String, speed: Boolean) {
        testing = testing + h
        scope.launch {
            val o = AddressBook.test(ctx, h, speed)
            val r = o.addr; val mb = o.mbps
            testing = testing - h
            val addr = when (r.verdict) {
                AddressProbe.Verdict.SERVER -> "كعنوان: خادمك رد ✓ ${r.ms}ms${mb?.let { " · %.1f Mbps".format(java.util.Locale.US, it) } ?: ""}"
                AddressProbe.Verdict.CF_ONLY -> "كعنوان: " + (if (r.colo.isNotBlank()) "Cloudflare يردّ فقط" else "ردّ الموقع لكنه لن يوصلك إلى خادمك") + " — ${r.reason}"
                AddressProbe.Verdict.DEAD -> "كعنوان: ${r.reason}"
            }
            val sni = o.sni?.let { sr -> when (sr.state) {
                "ok" -> "\nكـ SNI: ✓ عدّى ووصل لخادمك"
                "ipdown" -> "\nكـ SNI: لم يُجرَّب — ${sr.reason}"
                else -> "\nكـ SNI: ✗ ${sr.reason}"
            } } ?: if (AddressPool.v4(h) == null && AddressBook.serverIp(ctx).isBlank())
                "\nكـ SNI: لم يُجرَّب — أدخل عنوان IP الخادم في ملف الخادم (My Server)" else ""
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
                o.tried == 0 -> "لم أجد مرشّحين جدداً لـ $h"
                o.server.isNotEmpty() -> "وجدتُ ${o.server.size} شبيهاً يعمل من ${o.tried}" + (if (o.cf.isNotEmpty()) " · و${o.cf.size} Cloudflare فقط" else "")
                o.cf.isNotEmpty() -> "لم يصل أي شبيه إلى خادمك · ${o.cf.size} Cloudflare فقط (أُضيف منها الأصفر)"
                else -> "جرّبت ${o.tried} شبيه وولا واحد رد على هذه الشبكة"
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
                    r.ipDown -> if (r.viaHysteria) "\nكـ SNI: لم يُجرَّب — خادمك لا يردّ على Hysteria2 (UDP) الآن"
                        else "\nكـ SNI: لم يُجرَّب — عنوان IP خادمك غير واصل على هذه الشبكة الآن"
                    r.noServerIp -> "\nكـ SNI: لم يُجرَّب — أدخل عنوان IP الخادم في ملف الخادم"
                    r.sniOk + r.sniBad > 0 -> "\nكـ SNI" + (if (r.viaHysteria) " على Hysteria2" else "") + ": ✓ ${r.sniOk} يعمل · ✗ ${r.sniBad} محجوب"
                    else -> ""
                }
                Toast.makeText(ctx, (if (r.server + r.cf + r.sniOk > 0)
                    "كعنوان: 🟢 ${r.server} ردّ خادمك · 🟡 ${r.cf} Cloudflare فقط · 🔴 ${r.dead} لا يصل"
                    else "لم يردّ أي عنوان — غالباً الإنترنت متوقف، لذلك لم أسجّل فشلاً") + sniLine, Toast.LENGTH_LONG).show()
            } catch (_: kotlinx.coroutines.CancellationException) {
                Toast.makeText(ctx, "توقّف — سُجّل ما فُحص", Toast.LENGTH_SHORT).show()
            } finally { bulk = null; bulkJob = null }
        }
    }


    // ── الشبكة + الأزرار ──
    SigCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(SigLime))
                Spacer(Modifier.width(8.dp))
                Text(netName, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("${items.size} عنوان", style = mono("ع"), fontSize = 13.sp, color = SigMuted)
                if (pick == null) Box {
                    IconButton(onClick = { bookMenu = true }, modifier = Modifier.size(36.dp)) { Icon(Icons.Filled.MoreVert, "خيارات الدفتر", tint = SigMuted) }
                    DropdownMenu(bookMenu, { bookMenu = false }) {
                        DropdownMenuItem(text = { Text("تحديد عناوين") }, leadingIcon = { Icon(Icons.Filled.Checklist, null) },
                            onClick = { bookMenu = false; selecting = true; selected = emptySet() })
                        DropdownMenuItem(text = { Text("احذف كل ما في «${listOf("تعمل هنا", "تحتاج فحصاً", "مقطوعة")[tab]}» (${list.size})") },
                            leadingIcon = { Icon(Icons.Filled.DeleteSweep, null) }, enabled = list.isNotEmpty(),
                            onClick = { bookMenu = false; withPinned = false
                                askDelete = list.map { it.host } to "هل تريد مسح كل عناوين «${listOf("تعمل هنا", "تحتاج فحصاً", "مقطوعة")[tab]}»؟" })
                        DropdownMenuItem(text = { Text("امسح الدفتر كله (${items.size})", color = BrandError) },
                            leadingIcon = { Icon(Icons.Filled.DeleteForever, null, tint = BrandError) }, enabled = items.isNotEmpty(),
                            onClick = { bookMenu = false; withPinned = false
                                askDelete = items.map { it.host } to "هل تريد مسح دفتر العناوين كله؟" })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showAdd = true }, modifier = Modifier.weight(1f).heightIn(min = 44.dp)) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("إضافة", fontWeight = FontWeight.Bold)
                }
                if (bulk != null) OutlinedButton(onClick = { bulkJob?.cancel() }, modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BrandError),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandError)) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = BrandError); Spacer(Modifier.width(6.dp))
                    Text("${bulk!!} · إيقاف", style = mono("ع"), fontSize = 13.sp)
                } else OutlinedButton(enabled = items.isNotEmpty(), onClick = {
                    // التبويب الحالي (والمثبّت) بس — أسرع وأوفر في الباقة
                    testAllNow((pinned + list).map { it.host })
                }, modifier = Modifier.weight(1f).heightIn(min = 44.dp)) {
                    Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("افحص هذه")
                }
            }
            if (onFinder != null) OutlinedButton(onClick = onFinder, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                Icon(Icons.Filled.TravelExplore, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text("ابحث عن عناوين جديدة")
            }
            similar?.let { Text("بدوّر على شبيه $it…", style = mono("ع"), fontSize = 13.sp, color = SigLime) }
            if (ipDownNote) Text("لم يكن خادمك واصلاً وقت الفحص، فلم تُجرَّب الأسماء كأسماء SNI.", fontSize = 13.sp, color = BrandWarn)
        }
    }

    // ── بحث + نوع ──
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text("دوّر على عنوان…", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = SigMuted) },
            trailingIcon = if (query.isNotEmpty()) ({ IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, null) } }) else null,
            textStyle = MonoStyle.copy(fontSize = 13.sp))
        val label = when (filter) { "ip" -> "IP"; "domain" -> "نطاق"; else -> "الكل" }
        Box(Modifier.heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
            .border(1.dp, if (filter == "all") SigLine else SigLime, RoundedCornerShape(12.dp))
            .clickable { filter = when (filter) { "all" -> "ip"; "ip" -> "domain"; else -> "all" } }
            .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(label, style = mono(label), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                color = if (filter == "all") SigMuted else SigLime)
        }
    }

    // ── التبويبات ──
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, SigLine, RoundedCornerShape(14.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf("تعمل هنا", "تحتاج فحصاً", "مقطوعة").forEachIndexed { i, t ->
            val sel = tab == i
            val bg by androidx.compose.animation.animateColorAsState(if (sel) SigLime else Color.Transparent, label = "tb")
            val fg by androidx.compose.animation.animateColorAsState(if (sel) SigOnLime else SigMuted, label = "tf")
            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(bg).clickable { tab = i }
                .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${tabCounts[i]}", style = MonoStyle, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = fg)
                Text(t, fontSize = 13.sp, color = fg, maxLines = 1)
            }
        }
    }

    SnackbarHost(snack)

    // ── 2.73: شريط التحديد ──
    val visibleHosts = (pinned + list).map { it.host }
    androidx.compose.animation.AnimatedVisibility(selecting && pick == null) {
        SigCard(Modifier.fillMaxWidth(), border = SigLime) {
            Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} محدد", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                val all = visibleHosts.isNotEmpty() && selected.containsAll(visibleHosts)
                TextButton(onClick = { selected = if (all) selected - visibleHosts.toSet() else selected + visibleHosts }) {
                    Text(if (all) "إلغاء الكل" else "تحديد الكل (${visibleHosts.size})", fontSize = 13.sp)
                }
                IconButton(enabled = selected.isNotEmpty(), onClick = {
                    withPinned = true   // الذي اتحدد بالإيد بيتمسح حتى لو مثبّت
                    askDelete = selected.toList() to "هل تريد مسح ${com.redteam.snitunnel.net.HuntMap.addresses(selected.size)}؟"
                }) { Icon(Icons.Filled.Delete, "حذف", tint = if (selected.isNotEmpty()) BrandError else SigMuted) }
                IconButton(onClick = { selecting = false; selected = emptySet() }) { Icon(Icons.Filled.Close, "إلغاء", tint = SigMuted) }
            }
        }
    }

    fun toggle(h: String) { selected = if (h in selected) selected - h else selected + h }
    fun openRow(e: AddressBook.Entry) {
        when {
            selecting -> toggle(e.host)
            pick != null -> pick(e.host)
            else -> sheetFor = e.host
        }
    }
    fun startSelect(e: AddressBook.Entry) { if (pick == null) { selecting = true; selected = selected + e.host } }

    // ── المثبّتة ──
    if (pinned.isNotEmpty()) {
        SectionLabel("المثبّتة ⭐ ${pinned.size}")
        SigCard(Modifier.fillMaxWidth()) {
            pinned.forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
                AddressRow(e, netKey, tick, e.host in testing, onClick = { openRow(e) }, onMore = { sheetFor = e.host },
                    selecting = selecting, selected = e.host in selected, onLongClick = { startSelect(e) })
            }
        }
    }

    // ── القايمة (مع تجميع العناوين القريبة) ──
    val units = remember(list) { groupUnits(list) }
    if (units.isEmpty()) Hint(when {
        query.isNotBlank() -> "لا يوجد عنوان فيه \"$query\" في هذا التبويب."
        tab == 0 -> "لا توجد عناوين تأكدنا من عملها على هذه الشبكة بعد — افتح «تحتاج فحصاً» واضغط «افحص هذه»."
        tab == 1 -> "فُحصت جميع العناوين على هذه الشبكة ✓"
        else -> "لا يوجد عناوين مقطوعة 👌"
    })
    else SigCard(Modifier.fillMaxWidth()) {
        units.take(limit).forEachIndexed { i, u ->
            if (i > 0) HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
            key(u.key) {
                if (u.members.size == 1) {
                    val e = u.members[0]
                    AddressRow(e, netKey, tick, e.host in testing, onClick = { openRow(e) }, onMore = { sheetFor = e.host },
                    selecting = selecting, selected = e.host in selected, onLongClick = { startSelect(e) })
                } else {
                    val open = u.key in expanded
                    val hosts = u.members.map { it.host }
                    GroupRow(u, netKey, open, selecting = selecting, selCount = hosts.count { it in selected },
                        onSelectAll = { selected = if (selected.containsAll(hosts)) selected - hosts.toSet() else selected + hosts },
                        onLongClick = { if (pick == null) { selecting = true; selected = selected + hosts } }) {
                        expanded = if (open) expanded - u.key else expanded + u.key
                    }
                    androidx.compose.animation.AnimatedVisibility(open) {
                        Column(Modifier.background(SigBg.copy(alpha = 0.5f)).padding(start = 18.dp)) {
                            u.members.forEach { e ->
                                HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
                                AddressRow(e, netKey, tick, e.host in testing, onClick = { openRow(e) }, onMore = { sheetFor = e.host },
                    selecting = selecting, selected = e.host in selected, onLongClick = { startSelect(e) })
                            }
                        }
                    }
                }
            }
        }
    }
    if (units.size > limit) OutlinedButton(onClick = { limit += 60 }, modifier = Modifier.fillMaxWidth()) {
        Text("عرض ${minOf(60, units.size - limit)} أيضاً · فاضل ${units.size - limit}")
    }

    // ── تنضيف (في تبويب المقطوعة) ──
    if (tab == 2) {
        val deadAll = remember(items) { AddressBook.countDeadEverywhere() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = deadAll > 0, onClick = { confirmClean = deadAll }, modifier = Modifier.weight(1f),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (deadAll > 0) BrandError else SigLine),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandError)) {
                Text("نضّف المقطوع ($deadAll)")
            }
            if (excluded > 0) TextButton(onClick = {
                val (rm, kept) = AddressBook.removeExcluded(ctx, netKey)
                Toast.makeText(ctx, "حُذف $rm" + (if (kept > 0) " · أبقيتُ $kept لأنها تعمل على شبكة أخرى" else ""),
                    Toast.LENGTH_LONG).show()
            }, modifier = Modifier.weight(1f)) { Text("امسح مستبعدين هذه الشبكة ($excluded)", fontSize = 13.sp, color = SigMuted) }
        }
    }
    Spacer(Modifier.height(24.dp))

    // 2.73: تأكيد الحذف الجماعي + «تراجع» 10 ثواني
    askDelete?.let { (hosts, title) ->
        val pinnedIn = items.count { it.pinned && it.host in hosts.toSet() }
        val n = if (withPinned) hosts.size else hosts.size - pinnedIn
        AlertDialog(onDismissRequest = { askDelete = null },
            title = { Text(title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سيُحذف $n عنوان من الدفتر. يمكنك استعادتها بـ «تراجع» خلال 10 ثوانٍ بعد الحذف.")
                    if (pinnedIn > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(withPinned, { withPinned = it })
                        Text("وامسح المثبّتة ⭐ أيضاً ($pinnedIn)", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = { TextButton(enabled = n > 0, onClick = {
                val set = hosts.toSet()
                val target = items.filter { it.host in set && (withPinned || !it.pinned) }.map { it.host }
                askDelete = null; selecting = false; selected = emptySet()
                val gone = AddressBook.removeMany(ctx, target)
                scope.launch {
                    val r = snack.showSnackbar("حُذف ${gone.size} عنوان", actionLabel = "تراجع", duration = SnackbarDuration.Long)
                    if (r == SnackbarResult.ActionPerformed) {
                        AddressBook.restoreMany(ctx, gone)
                        Toast.makeText(ctx, "رجعوا ${gone.size} عنوان", Toast.LENGTH_SHORT).show()
                    }
                }
            }) { Text("امسح ($n)", color = BrandError) } },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("إلغاء") } })
    }

    if (confirmClean > 0) AlertDialog(onDismissRequest = { confirmClean = 0 },
        title = { Text("نضّف المقطوع؟") },
        text = { Text("سيُحذف $confirmClean عنوان لم تعمل مطلقاً على أي شبكة. أما المثبّت فلن يُحذف.") },
        confirmButton = { TextButton(onClick = {
            val n = AddressBook.removeDeadEverywhere(ctx); confirmClean = 0
            Toast.makeText(ctx, "حُذف $n عنوان", Toast.LENGTH_SHORT).show()
        }) { Text("امسح", color = BrandError) } },
        dismissButton = { TextButton(onClick = { confirmClean = 0 }) { Text("إلغاء") } })

    // ── لوحة تفاصيل العنوان ──
    sheetFor?.let { host ->
        val e = items.firstOrNull { it.host == host }
        if (e == null) { sheetFor = null; return@let }
        AddressSheet(e, netKey, testing = host in testing, pickMode = pick != null,
            onDismiss = { sheetFor = null },
            onPick = { sheetFor = null; pick?.invoke(host) },
            onTest = { testOne(host, false) },
            onSpeed = { testOne(host, true) },
            onSimilar = if (similar == null) ({ sheetFor = null; findSimilar(host) }) else null,
            onUseAsSni = if (!e.isIp && e.on(netKey)?.sl == "ok") ({
                val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
                val hy = store.profiles.value.filter { it.protocol.isHysteria }
                if (hy.isEmpty()) Toast.makeText(ctx, "لا يوجد خادم Hysteria2 — اعمل واحد الأول", Toast.LENGTH_SHORT).show()
                else {
                    hy.forEach { store.upsert(it.copy(hySni = host)) }
                    Toast.makeText(ctx, "أصبحت خوادم Hysteria2 تستخدم $host كاسم SNI", Toast.LENGTH_LONG).show()
                }
            }) else null,
            onCopy = { clipboard.setText(AnnotatedString(host)); Toast.makeText(ctx, "نُسخ", Toast.LENGTH_SHORT).show() },
            onPin = { AddressBook.togglePin(ctx, host) },
            onDelete = {
                sheetFor = null
                AddressBook.remove(ctx, host)
                scope.launch {
                    val r = snack.showSnackbar("حُذف $host", actionLabel = "تراجع", duration = SnackbarDuration.Short)
                    if (r == SnackbarResult.ActionPerformed) AddressBook.restore(ctx, e)
                }
            })
    }

    if (showAdd) AddDialog(onDismiss = { showAdd = false }) { text, test ->
        val hosts = AddressBook.parse(text)
        val n = AddressBook.add(ctx, hosts, "user")
        showAdd = false
        Toast.makeText(ctx, "أُضيف $n جديد${if (hosts.size > n) " (${hosts.size - n} موجودين من قبل)" else ""}", Toast.LENGTH_SHORT).show()
        if (test && hosts.isNotEmpty() && bulk == null) testAllNow(hosts)
    }
}

/** لون كل حالة */
internal fun healthColor(h: AddressBook.Health): Color = when (h) {
    AddressBook.Health.GREEN -> SigLime
    AddressBook.Health.YELLOW -> BrandWarn
    AddressBook.Health.RED -> BrandError
    else -> SigMuted
}

/** وحدة في القايمة: عنوان لوحده، أو مجموعة IPs من نفس النطاق (/24) */
private class RowUnit(val key: String, val label: String, val members: List<AddressBook.Entry>)

/** بيجمّع الـ IPs اللي من نفس النطاق لو 3 أو أكتر، ومكان المجموعة هو مكان أحسن واحد فيها */
private fun groupUnits(list: List<AddressBook.Entry>): List<RowUnit> {
    fun prefix(e: AddressBook.Entry) = if (e.isIp) e.host.substringBeforeLast('.') else null
    val counts = list.mapNotNull { prefix(it) }.groupingBy { it }.eachCount()
    val out = ArrayList<RowUnit>(); val seen = HashSet<String>()
    for (e in list) {
        val p = prefix(e)
        if (p != null && (counts[p] ?: 0) >= 3) {
            if (seen.add(p)) out += RowUnit("g:$p", "$p.x", list.filter { prefix(it) == p })
        } else out += RowUnit(e.host, e.host, listOf(e))
    }
    return out
}

/** وسم صغير بخط تقني */
@Composable
private fun Tag(text: String, color: Color) {
    Text(text, style = mono(text), fontSize = 13.sp, color = color, maxLines = 1,
        modifier = Modifier.border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
}

@Composable
private fun HealthDot(h: AddressBook.Health) {
    val c = healthColor(h)
    if (h == AddressBook.Health.STALE || h == AddressBook.Health.OTHER_NET)
        Box(Modifier.size(9.dp).clip(CircleShape).border(1.5.dp, c, CircleShape))
    else Box(Modifier.size(9.dp).clip(CircleShape).background(c))
}

/** أحسن زمن معروف للعنوان على الشبكة دي (كعنوان أو كـ SNI) */
private fun bestMs(e: AddressBook.Entry, netKey: String): Long? {
    val s = e.on(netKey) ?: return null
    val a = s.ms.takeIf { it > 0 && s.last == "ok" }
    val b = s.sms.takeIf { it > 0 && s.sl == "ok" }
    return listOfNotNull(a, b).minOrNull()
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun AddressRow(
    e: AddressBook.Entry, netKey: String, tick: Int, testing: Boolean,
    onClick: () -> Unit, onMore: () -> Unit,
    selecting: Boolean = false, selected: Boolean = false, onLongClick: () -> Unit = {}
) {
    val h = remember(e, netKey, tick) { AddressBook.displayHealth(e, netKey) }
    val sh = remember(e, netKey, tick) { AddressBook.sniHealth(e, netKey) }
    val s = e.on(netKey)
    val ms = bestMs(e, netKey)
    Row(Modifier.fillMaxWidth()
        .background(if (selected) SigLimeDim.copy(alpha = 0.45f) else Color.Transparent)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .padding(start = if (selecting) 4.dp else 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (selecting) Checkbox(selected, { onClick() }, colors = CheckboxDefaults.colors(checkedColor = SigLime, checkmarkColor = SigOnLime))
        else { HealthDot(h); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.host, style = MonoStyle, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (e.pinned) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Star, null, Modifier.size(13.dp), tint = BrandWarn) }
            }
            val tags = buildList {
                if (!e.isIp) when (sh) {
                    AddressBook.Health.GREEN, AddressBook.Health.STALE -> add("SNI ✓" to SigLime)
                    AddressBook.Health.RED -> add("SNI ✗" to BrandError)
                    else -> {}
                }
                when (AddressBook.health(e, netKey)) {
                    AddressBook.Health.YELLOW -> add("CF فقط" to BrandWarn)
                    AddressBook.Health.OTHER_NET -> add("شبكة أخرى" to SigMuted)
                    AddressBook.Health.UNKNOWN -> add("جديد" to SigMuted)
                    AddressBook.Health.STALE -> add("قديم" to SigMuted)
                    else -> {}
                }
                s?.colo?.takeIf { it.isNotBlank() }?.let { add(it to SigMuted) }
                if (s?.site == "down") add("الموقع ✗" to SigMuted)
                if (e.hiddenOn(netKey)) add("فشل ${s?.streak ?: 3}×" to BrandError)
            }
            if (tags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { tags.take(4).forEach { (t, c) -> Tag(t, c) } }
        }
        when {
            testing -> CircularProgressIndicator(Modifier.padding(horizontal = 6.dp).size(14.dp), strokeWidth = 1.5.dp, color = SigLime)
            ms != null -> Text("${ms}ms", style = MonoStyle, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                color = if (h == AddressBook.Health.GREEN) SigLime else SigMuted, modifier = Modifier.padding(start = 6.dp))
        }
        if (selecting) Spacer(Modifier.width(12.dp))
        else IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, "تفاصيل", tint = SigMuted) }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun GroupRow(u: RowUnit, netKey: String, open: Boolean,
                     selecting: Boolean = false, selCount: Int = 0, onSelectAll: () -> Unit = {}, onLongClick: () -> Unit = {},
                     onToggle: () -> Unit) {
    val ok = u.members.count { AddressBook.displayHealth(it, netKey) == AddressBook.Health.GREEN }
    val best = u.members.mapNotNull { bestMs(it, netKey) }.minOrNull()
    val h = AddressBook.displayHealth(u.members.first(), netKey)
    val rot by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "rot")
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onToggle, onLongClick = onLongClick)
        .padding(start = if (selecting) 4.dp else 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (selecting) TriStateCheckbox(
            when (selCount) { 0 -> androidx.compose.ui.state.ToggleableState.Off; u.members.size -> androidx.compose.ui.state.ToggleableState.On
                else -> androidx.compose.ui.state.ToggleableState.Indeterminate },
            onClick = onSelectAll, colors = CheckboxDefaults.colors(checkedColor = SigLime, checkmarkColor = SigOnLime))
        else { HealthDot(h); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(u.label, style = MonoStyle, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text("${u.members.size} عناوين" + (if (ok > 0) " · $ok تعمل" else "") +
                (if (selecting && selCount > 0) " · $selCount محدد" else ""), fontSize = 13.sp, color = SigMuted)
        }
        best?.let { Text("${it}ms", style = MonoStyle, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            color = if (ok > 0) SigLime else SigMuted) }
        Icon(Icons.Filled.ExpandMore, null, tint = SigMuted,
            modifier = Modifier.padding(horizontal = 12.dp).graphicsLayer { rotationZ = rot })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddressSheet(
    e: AddressBook.Entry, netKey: String, testing: Boolean, pickMode: Boolean,
    onDismiss: () -> Unit, onPick: () -> Unit, onTest: () -> Unit, onSpeed: () -> Unit,
    onSimilar: (() -> Unit)?, onUseAsSni: (() -> Unit)?, onCopy: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SigSurface2,
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HealthDot(AddressBook.displayHealth(e, netKey))
                Spacer(Modifier.width(10.dp))
                Text(e.host, style = MonoStyle, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = SigLime)
            }
            SigCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DetailLine(if (e.isIp) "الحالة" else "كعنوان", AddressBook.summary(e, netKey),
                        healthColor(AddressBook.health(e, netKey)))
                    AddressBook.sniSummary(e, netKey)?.let { DetailLine("كـ SNI", it.removePrefix("كـ SNI: "),
                        AddressBook.sniHealth(e, netKey)?.let { h -> healthColor(h) } ?: SigMuted) }
                    AddressBook.siteSummary(e, netKey)?.let { DetailLine("الموقع", it.removePrefix("الموقع نفسه "), SigMuted) }
                    val others = e.nets.filter { (k, v) -> k != netKey && v.ok > 0 }.keys
                    if (others.isNotEmpty()) DetailLine("اشتغل على", others.joinToString(" · ") { AddressBook.netLabel(it) }, SigMuted)
                }
            }
            if (pickMode) Button(onClick = onPick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("استخدم هذا العنوان", fontWeight = FontWeight.Bold)
            }
            val actions = buildList {
                add(Triple("افحص", Icons.Filled.NetworkPing, onTest))
                add(Triple("السرعة (5 ميغابايت)", Icons.Filled.Speed, onSpeed))
                onSimilar?.let { add(Triple("دوّر على شبيه", Icons.Filled.TravelExplore, it)) }
                onUseAsSni?.let { add(Triple("SNI في Hysteria2", Icons.Filled.Shield, it)) }
                add(Triple("نسخ", Icons.Filled.ContentCopy, onCopy))
                add(Triple(if (e.pinned) "إلغاء التثبيت" else "تثبيت", if (e.pinned) Icons.Filled.Star else Icons.Filled.StarBorder, onPin))
            }
            actions.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (t, ic, f) ->
                        SigCard(Modifier.weight(1f).heightIn(min = 76.dp), onClick = f) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(ic, null, tint = SigLime, modifier = Modifier.size(20.dp))
                                Text(t, fontSize = 13.sp, maxLines = 1)
                            }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            OutlinedButton(onClick = onDelete, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BrandError),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandError)) {
                Icon(Icons.Filled.Delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("حذف العنوان")
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String, color: Color) {
    Row {
        Text(label, fontSize = 13.sp, color = SigMuted, modifier = Modifier.width(72.dp))
        Text(value, fontSize = 13.sp, color = color, lineHeight = 19.sp)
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
                    supportingText = { Text("عنوان في كل سطر أو بفاصلة بينها — يُحذف المنفذ تلقائياً · الصالح: $n") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(test, { test = it }); Text("افحصهم بعد الإضافة", fontSize = 13.sp)
                }
            }
        },
        confirmButton = { TextButton(enabled = n > 0, onClick = { onAdd(text, test) }) { Text("إضافة $n") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } })
}
