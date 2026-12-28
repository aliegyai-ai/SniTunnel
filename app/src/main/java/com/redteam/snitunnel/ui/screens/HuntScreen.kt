package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.net.HuntLog
import com.redteam.snitunnel.net.HuntMap
import com.redteam.snitunnel.net.HuntRings
import com.redteam.snitunnel.net.MyServer
import com.redteam.snitunnel.net.MyWays
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.net.WifiHunter
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.quick.VpnControl
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import com.redteam.snitunnel.ui.components.BackgroundNote
import com.redteam.snitunnel.vpn.HuntService
import kotlinx.coroutines.withContext

/** «ابحث لهذا الخادم» من ملف خادم: تاب مستكشف المسارات بيشتغل عليه لحد ما التطبيق يقفل */
object HuntTarget { var key by mutableStateOf<String?>(null) }

/**
 * تاب «مستكشف المسارات» (2.99.61، problems.md #122): البحث كله في مكان واحد. «فودافون» = محطات بالترتيب، بيكمّل من مكان ما وقف.
 * «الواي فاي» = مين الأسرع، ومحطاته بتتملي مع بعض. (كان جوه «خادمي ومستكشف المسارات» وفي ملف كل خادم.)
 */
@Composable
fun HuntScreen(onRings: () -> Unit, onBook: () -> Unit, onPair: () -> Unit, onWays: () -> Unit, onHome: () -> Unit) {
    val ctx = LocalContext.current
    val net = rememberNetState(notify = false)
    val wifi by WifiHunter.state.collectAsStateWithLifecycle()
    // الخادم والعناوين ممكن يتغيّروا في صفحة تانية
    var turn by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { turn++; HuntService.seen = true; onPauseOrDispose { HuntService.seen = false } }
    val profiles by ProfileStore.get(ctx).profiles.collectAsStateWithLifecycle()
    val key by produceState<String?>(null, turn, HuntTarget.key, profiles.size) {
        value = withContext(Dispatchers.IO) { MyServer.load(ctx); HuntTarget.key ?: MyServer.credId(ctx)?.takeIf { profiles.any { p -> p.name.startsWith(MyServer.PREFIX) } } ?: ConnectionHunter.firstHuntable(ctx) }
    }
    // واي فاي طلع بيحجب الخادم = شغل القسم الأول، زي بيانات الجوال
    val wifiNow = remember(net.key, wifi.at) { WifiHunter.takes(ctx, net.key) }
    var tab by remember(wifiNow) { mutableIntStateOf(if (wifiNow) 1 else 0) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("مستكشف المسارات", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
            InfoButton("مستكشف المسارات", "يبحث عن طرق جديدة إلى خادمك، ويحفظ كل طريق يعمل في «طرقي».\n\n" +
                "«فودافون»: يبحث عن طريق يتجاوز الحجب على بيانات الجوال. العناوين مقسومة إلى مجموعات، يمر عليها واحدة بعد الأخرى، ويكمل كل مرة من حيث وقف. المجموعة المنتهية تُترك يوماً كاملاً.\n\n" +
                "«الواي فاي»: يبحث عن عناوين رقمية كثيرة تصل إلى خادمك حول عنوان سريع تعرفه، ويتجه إلى المجموعات الأسرع، ويحفظ كل عنوان سرعته ${ltr("1 Mbps")} أو أكثر. أسرع أربعة تعمل معاً، والباقي احتياطي. كل بحث يضيف إلى المحفوظ، ولا يعيد عنواناً قيس خلال 3 أيام.\n\n" +
                "اضغط أي مجموعة لترى عناوينها ونتيجة كل عنوان.")
        }
        if (key == null && turn > 0) SectionCard("يحتاج مستكشف المسارات خادماً", Icons.Filled.Dns, subtitle = "اربط خادمك مرة واحدة، ثم ابحث من هنا.") {
            Button(onClick = onPair, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text("اربط خادمي") }
        }
        SegmentedTabs(listOf("فودافون", "الواي فاي"), tab) { tab = it }
        if (tab == 0) CellHunt(key, wifiNow, onRings, onWays, onHome) else WifiHunt(key, net.key, onRings)
        // 2.99.62: كل العناوين مكانها هنا (كانت متفرقة في الأدوات)
        com.redteam.snitunnel.ui.components.ToolGroup("العناوين", listOf(
            com.redteam.snitunnel.ui.components.ToolRow("rings", "عناويني", "عناوين تضيفها أنت، ويبدأ البحث بها", icon = Icons.Filled.BookmarkBorder, tint = Tone.Amber),
            com.redteam.snitunnel.ui.components.ToolRow("book", "دفتر العناوين", "ما نجح وما فشل على كل شبكة، وسرعته", icon = Icons.Filled.MenuBook, tint = Tone.Teal))) { if (it == "rings") onRings() else onBook() }
        Spacer(Modifier.height(16.dp))
    }
}

/** المحطات بتتقري من الخلفية، وكل ما البحث يتحرّك — بس مش أكتر من مرة في النص ثانية */
@Composable
private fun <T> rememberStops(vararg keys: Any?, moves: Flow<T>, load: () -> List<HuntMap.Stop>): List<HuntMap.Stop>? {
    var out by remember(*keys) { mutableStateOf<List<HuntMap.Stop>?>(null) }
    LaunchedEffect(*keys) { moves.conflate().collect { out = withContext(Dispatchers.IO) { runCatching(load).getOrNull() } ?: out; delay(500) } }
    return out
}

@Composable
private fun CellHunt(key: String?, wifiNow: Boolean, onRings: () -> Unit, onWays: () -> Unit, onHome: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberBgScope()
    val hunt by ConnectionHunter.state.collectAsStateWithLifecycle()
    val live by HuntLog.live.collectAsStateWithLifecycle()
    val pg = rememberNetState(notify = false)
    val netKey = remember(pg.key, hunt.running) { live.net.takeIf { hunt.running && it.isNotBlank() } ?: HuntMap.cellNet(ctx) }
    var turn by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { turn++; onPauseOrDispose { } }
    val stops = rememberStops(netKey, turn, hunt.running, moves = snapshotFlow { live.tick }) { HuntMap.loadCell(ctx, netKey) }.orEmpty()
    val here = stops.firstOrNull { it.st == HuntMap.St.HERE }
    var open by rememberKept("Hunt.open") { "" }
    var askReset by remember { mutableStateOf(false) }   // 2.99.70 (#140): تأكيد قبل مسح تقدّم البحث
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hunt.waitUntil) { while (hunt.waitUntil > System.currentTimeMillis()) { now = System.currentTimeMillis(); delay(1000) }; now = System.currentTimeMillis() }

    fun start(fresh: Boolean) { key?.let { ConnectionHunter.start(ctx, it, fresh = fresh) } }
    fun connect(p: com.redteam.snitunnel.profile.ServerProfile) {
        ProfileStore.get(ctx).setActive(TriedMethods.prepare(ctx, p)); WifiHunter.userPicked(ctx)
        scope.launch {
            if (VpnControl.isActive) { VpnControl.disconnect(ctx); delay(1200) }
            if (!VpnControl.connect(ctx, exact = true)) toast(ctx, ASK_VPN)
            onHome()
        }
    }

    val busy = hunt.running
    val waiting = busy && hunt.waitUntil > now
    val ready = hunt.ready?.takeIf { !busy }
    val began = stops.any { it.done > 0 || it.st == HuntMap.St.DONE }
    val at = stops.indexOfFirst { it.st == HuntMap.St.HERE } + 1
    val clock = ((hunt.waitUntil - now) / 1000).coerceAtLeast(0).let { "%d:%02d".format(java.util.Locale.US, it / 60, it % 60) }
    val opening = busy && live.ring == HuntLog.OPEN
    HuntBoard(
        top = when {
            waiting && hunt.waitWhy == "budget" -> "بلغ البحث حد اليوم على هذه الشبكة. يعود بعد ${ltr(clock)}"
            waiting && hunt.waitWhy == "enough" -> "تعمل هنا 3 أنواع مختلفة، وهذا يكفي. يتأكد منها بعد ${ltr(clock)}"
            waiting -> "انتهت المجموعات كلها. الجولة التالية بعد ${ltr(clock)}"
            busy && live.ring.isBlank() -> hunt.status.ifBlank { "جارٍ التجهيز…" }
            opening -> "يتأكد أولاً من"
            busy -> "يبحث الآن في"
            ready != null -> "طريق يعمل على هذه الشبكة"
            began && here != null -> "وقف عند $at من ${stops.size}، ويكمل من هنا"
            else -> "يبدأ من"
        },
        name = when { opening -> "الطرق التي نجحت من قبل"; ready != null -> "\u2068${MyWays.nameOf(ctx, ready)}\u2069"; else -> here?.name ?: live.name.ifBlank { "المجموعة الأولى" } },
        host = if (busy && !waiting) live.host else "",
        count = if (!opening && ready == null && here != null && here.done > 0 && here.of > 0) "${here.done}/${here.of}" else "",
        button = when { busy -> "أوقف البحث"; ready != null -> "اتصل به"; began -> "أكمل البحث"; else -> "ابدأ البحث" },
        stop = busy, enabled = busy || ready != null || !wifiNow && key != null,
        go = { if (busy) ConnectionHunter.stop() else if (ready != null) connect(ready) else start(false) },
        links = buildList {
            if (waiting && hunt.waitWhy != "budget") add("ابحث الآن" to { ConnectionHunter.searchNow() })
            if (!busy && !wifiNow && key != null) {
                if (ready != null) add("أكمل البحث عن طرق جديدة" to { start(true) })
                if (began) add("ابدأ من المجموعة الأولى" to { askReset = true })
            }
        })
    if (askReset) androidx.compose.material3.AlertDialog(
        onDismissRequest = { askReset = false },
        title = { Text("ابدأ من المجموعة الأولى؟") },
        text = { Text("سيُمسح تقدّم البحث الحالي ونتائج المجموعات على هذه الشبكة، ويبدأ من جديد. الطرق المحفوظة في «طرقي» تبقى كما هي.") },
        confirmButton = { TextButton(onClick = { askReset = false; HuntRings.resetAll(ctx, netKey); start(true) }) { Text("ابدأ من جديد") } },
        dismissButton = { TextButton(onClick = { askReset = false }) { Text("رجوع") } })
    if (busy) BackgroundNote()
    if (wifiNow && !busy) Hint("هذا البحث يعمل على بيانات الجوال. أوقف الواي فاي لتشغيله.")
    if (!busy) hunt.error?.let { Text(it, fontSize = 14.sp, lineHeight = 21.sp, color = BrandError) }
    live.win?.let { FoundNote(MyWays.nameOf(ctx, it), if (netKey.startsWith("wifi")) "الواي فاي" else "فودافون", onWays) }

    if (stops.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
    HuntStops(stops, open, { open = it }) { s ->
        when (s.id) {
            HuntRings.MINE -> StopButton(if (s.st == HuntMap.St.EMPTY) "أضف عناوين" else "أضف أو احذف عناوين", onRings)
            HuntRings.DB -> DbPerDay { turn++ }
            HuntRings.WIDE -> if (s.hosts.isEmpty()) Text("عناوين Cloudflare عشوائية وما في دفتر العناوين. تعمل دائماً بعد المجموعات الأخرى.", fontSize = 13.sp, lineHeight = 20.sp, color = SigMuted)
        }
        if (s.id != HuntRings.WIDE && s.st != HuntMap.St.EMPTY) {
            val off = s.st == HuntMap.St.OFF
            StopButton(if (off) "ابحث في هذه المجموعة" else "تخطَّ هذه المجموعة") { HuntRings.setOn(ctx, s.id, off); turn++ }
        }
    }

    // الأرقام اللي بتشرح البحث لينا لما حاجة تقف: مقفولة، ومش لازم حد يفهمها عشان يستخدم مستكشف المسارات
    if (hunt.serverKey.isNotBlank()) {
        var more by rememberKept("Hunt.more") { false }
        TextButton(onClick = { more = !more }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (more) "أخفِ تفاصيل البحث" else "تفاصيل البحث") }
        if (more) SigCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hunt.status.isNotBlank()) Text(hunt.status, fontSize = 13.sp, lineHeight = 19.sp)
                Text("جُرّب ${hunt.tried} · استهلاك اليوم هنا ${ltr("${HuntRings.spentToday(ctx, netKey) / 1_048_576} MB")} من ${ltr("${HuntRings.DAY_BUDGET / 1_048_576} MB")}", fontSize = 13.sp, color = SigMuted)
                HuntDetails(hunt, now, inHunter = true, onOpenWays = onWays)
            }
        }
    }
}

/** كام اسم من القاعدة المصرية في اليوم (2.92، علي: «ليه كل يوم 200 بس») */
@Composable
internal fun DbPerDay(changed: () -> Unit) {
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(HuntRings.dbPerDay(ctx)) }
    val choices = HuntRings.DB_PER_DAY_CHOICES
    Text("عدد الأسماء في اليوم", fontSize = 14.sp, fontWeight = FontWeight.Bold)
    SegmentedTabs(choices.map { when (it) { HuntRings.DB_AUTO -> "تلقائي"; HuntRings.DB_UNLIMITED -> "بلا حد"; else -> "$it" } }, choices.indexOf(v).coerceAtLeast(0)) { i ->
        v = choices[i]; HuntRings.setDbPerDay(ctx, v); changed()
    }
    Text(when (v) {
        HuntRings.DB_AUTO -> "بلا حد على الواي فاي، و${HuntRings.DB_AUTO_CELL} على بيانات الجوال."
        HuntRings.DB_UNLIMITED -> "بلا حد، حتى ينتهي حد الاستهلاك اليومي."
        else -> "$v اسم في اليوم على كل شبكة."
    }, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
}

@Composable
private fun WifiHunt(key: String?, netKey: String, onRings: () -> Unit) {
    val ctx = LocalContext.current
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    val here = WifiHunter.handles(netKey)
    var turn by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { turn++; onPauseOrDispose { } }
    WifiHunterPanel(key, netKey, here)
    if (!here) return
    PacerCard()
    // «أرقام فقط»: المجموعات الرقمية بتظهر فوق بأرقامها، والمحطات دي للبحث بالأسماء
    if (remember(live.at, live.running, turn) { WifiHunter.mode(ctx) } != WifiHunter.Mode.NUMBERS) WifiStops(key, netKey, live, turn, onRings)
    BookCard(key, netKey, here)
}

@Composable
private fun WifiStops(key: String?, netKey: String, live: WifiHunter.State, turn: Int, onRings: () -> Unit) {
    val ctx = LocalContext.current
    var udpOnly by remember { mutableStateOf(WifiHunter.udpOnly(ctx)) }
    val stops = rememberStops(netKey, key, turn, live.running, moves = snapshotFlow { Triple(live.tried, live.now, live.at) }) { udpOnly = WifiHunter.udpOnly(ctx); HuntMap.loadWifi(ctx, key, netKey, udpOnly) }.orEmpty()
    var open by rememberKept("Hunt.wopen") { "" }
    Column {
        Text("المجموعات", style = big(26))
        Text("تُقاس معاً، ويتجه البحث إلى ما يشبه الناجح منها.", fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
    }
    HuntStops(stops, open, { open = it }) { s ->
        if (s.id == "mine") StopButton(if (s.st == HuntMap.St.EMPTY) "أضف عناوين" else "أضف أو احذف عناوين", onRings)
        else if (s.hosts.isEmpty()) Text(s.say, fontSize = 13.sp, color = SigMuted)
    }
}

/** دفتر السرعة: كل موقع بأسرع قياس ليه، والدوسة = اتصال أو قياس */
@Composable
private fun BookCard(key: String?, netKey: String, here: Boolean) {
    var book by rememberKept("Hunt.book") { false }
    SigCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable { book = !book }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("دفتر السرعة", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("كل المواقع على هذه الشبكة من الأسرع إلى الأبطأ", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
                }
                Icon(if (book) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (book) "أغلق الدفتر" else "افتح الدفتر", tint = SigMuted)
            }
            if (book) { SpeedBookPanel(key, netKey, here) { }; Spacer(Modifier.height(16.dp)) }
        }
    }
}
