package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.net.AddressPool
import com.redteam.snitunnel.net.BondView
import com.redteam.snitunnel.net.HuntMap
import com.redteam.snitunnel.net.NumberHunt
import com.redteam.snitunnel.net.PhoneCell
import com.redteam.snitunnel.net.SpeedLimit
import com.redteam.snitunnel.net.SwarmBrain
import com.redteam.snitunnel.net.TeamBridge
import com.redteam.snitunnel.net.TeamView
import com.redteam.snitunnel.net.WifiHunter
import com.redteam.snitunnel.net.WifiHunterMath
import com.redteam.snitunnel.net.WifiHunterPlan
import com.redteam.snitunnel.net.WifiHunterRace
import com.redteam.snitunnel.net.WifiWay
import com.redteam.snitunnel.ui.screens.SegmentedTabs
import com.redteam.snitunnel.ui.screens.ago
import com.redteam.snitunnel.ui.theme.*
import com.redteam.snitunnel.vpn.HuntService

/** ألوان اللوح الغامق: زيتوني ليل، والدهبي = طريق سريع */
internal val Night = Color(0xFF2F3A1B)
internal val NightText = Color(0xFFF1EAD3)
internal val NightTrack = Color(0xFF46532B)
private val NightEmpty = Color(0xFF414E27)
internal val Gold = Color(0xFFE9C46A)
private val GoldDim = Color(0xFFA58F4B)
private val SlowDot = Color(0xFF7C7A52)
private val WeakBar = Color(0xFFD0694A)
private val WeakText = Color(0xFFF0A48C)

internal fun f1(x: Double) = (if (x >= 100) "%.0f" else "%.1f").format(java.util.Locale.US, x)
/** الأرقام والوحدات من الشمال لليمين جوه الجملة العربية */
internal fun ltr(s: String) = "\u2066$s\u2069"
internal fun big(size: Int) = TextStyle(fontFamily = TitleFont, fontSize = size.sp, lineHeight = (size * 1.1f).sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))   // Lalezar بيسيب فراغ كبير تحته من غيرها
/** اسم موقع: من الشمال لليمين، ولازق في يمين مكانه زي باقي الشاشة. [lines] = 2 ← العنوان الطويل ينزل سطر عند المنفذ بدل ما يتقصّ */
@Composable
internal fun SiteText(name: String, size: Int, color: Color, modifier: Modifier, lines: Int = 1) =
    Text(if (lines > 1) name.replace(":", "\u200B:").replace("-", "-\u2060") else name, style = mono(name).copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Right), fontSize = size.sp, color = color, maxLines = lines, softWrap = lines > 1, overflow = TextOverflow.Ellipsis, modifier = modifier)

/** زرار الشاشة الأساسي */
@Composable
internal fun BigButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp)) {
        Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }

internal fun toast(ctx: android.content.Context, s: String) = android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_LONG).show()
internal const val ASK_VPN = "اضغط زر الاتصال في الشاشة الرئيسية."

/**
 * قسم «الواي فاي» (2.99.57، زي المعاينة اللي علي وافق عليها، problems.md #114): سؤال واحد، وبعده البحث بنقطه، وبعده الأربعة مع بعض. والكلام
 * كله من اللي اتقاس فعلاً. 2.99.63 (#125): السؤال بقى «كم عنواناً مختلفاً تريد؟»، والنتيجة سطر لكل عنوان ([AddressList]).
 */
@Composable
fun WifiHunterPanel(serverKey: String?, netKey: String, here: Boolean) {
    val ctx = LocalContext.current
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    val team by TeamBridge.view.collectAsStateWithLifecycle()
    val saved = remember(netKey, live.at) { WifiHunter.saved(ctx, netKey) }
    val s = if (live.running || live.netKey == netKey && (live.at > 0 || live.error != null)) live else saved ?: WifiHunter.State()
    /** داس «ابدأ من جديد»: السؤال، لحد ما يبدأ بحث أو يرجع للنتيجة */
    var ask by rememberSaveable(netKey) { mutableStateOf(false) }
    // 2.99.65 (#128): البحث بيكمّل في الخلفية. النظام رفض الخدمة؟ نرجع نخلّي الشاشة منوّرة، عشان مايجمّدش التطبيق في نص البحث
    val refused by HuntService.refused.collectAsStateWithLifecycle()
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(live.running && refused) { view.keepScreenOn = live.running && refused; onDispose { view.keepScreenOn = false } }

    val result = s.at > 0 || team != null
    /** ذاكرة المجموعات (الدواير بتفضل بعد قفل التطبيق) */
    val kept = remember(netKey, live.at, live.running) { WifiHunter.numbers(ctx, netKey).also { h -> (AddressPool.v4(s.center) ?: h.fastest()).takeIf { it > 0 }?.let(h::around) } }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when {
            !here && !live.running -> Hint("هذا القسم يقارن سرعة الطرق على الواي فاي ويختار أسرعها. اتصل بشبكة واي فاي لاستخدامه.")
            s.running -> Searching(s)
            result && !ask -> {
                s.error?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = BrandError) }
                val t = team
                if (t != null) Connected(t, s) else Found(s)
                if (s.numbers) GroupsCard(s.circles.ifEmpty { kept.circles() }, s.groups.ifEmpty { kept.rows() })
                // 2.99.70 (#134): كارت «السرب» يظهر كمان لو فيه عناوين بطيئة كفاية، حتى لو أقل من اتنين وصلوا الحد
                if (t != null || remember(s.rows, s.udpOnly, s.slow) { WifiHunter.teamOf(s).first.size > 1 || WifiHunter.swarmOf(s) > SwarmBrain.BASE + 1 }) ParallelCard(t, s)
                TextButton(onClick = { ask = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("ابدأ من جديد") }
            }
            else -> {
                s.error?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = BrandError) }
                HowMany(serverKey, netKey, live, saved?.takeIf { it.byAddr }?.accepted ?: 0) { ask = false }
                if (result) TextButton(onClick = { ask = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("ارجع إلى آخر نتيجة") }
            }
        }
    }
}

/** السؤال الوحيد: كام طريق؟ والوقت والاستهلاك مكتوبين عليه */
@Composable
private fun HowMany(serverKey: String?, netKey: String, live: WifiHunter.State, saved: Int, started: () -> Unit) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(WifiHunter.mode(ctx)) }
    val udpOnly = mode == WifiHunter.Mode.UDP; val numbers = mode == WifiHunter.Mode.NUMBERS
    var around by rememberSaveable(netKey) { mutableStateOf(WifiHunter.around(ctx, netKey)) }
    val center = remember(around) { NumberHunt.parse(around) }
    var pick by rememberSaveable { mutableIntStateOf(WifiHunter.Depth.DEEP.ordinal) }
    Column {
        Text(if (udpOnly) "كم طريقاً تريد؟" else "كم عنواناً مختلفاً تريد؟", style = big(32))
        Text("يُقبل ${if (udpOnly) "الطريق" else "العنوان"} إذا وصل إلى خادمك بسرعة ${ltr("1 Mbps")} أو أكثر. الوقت والاستهلاك حد أقصى.", fontSize = 14.sp, lineHeight = 22.sp, color = SigMuted)
        if (!udpOnly && saved > 0) Text("المحفوظ الآن ${HuntMap.addresses(saved)}، ويُضاف إليها الجديد.", fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = SigLime)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WifiHunter.Depth.entries.forEach { d ->
            val on = d.ordinal == pick; val shape = RoundedCornerShape(18.dp); val ink = if (on) SigOnLime else SigText
            Column(Modifier.weight(1f).heightIn(min = 124.dp).clip(shape).background(if (on) SigLime else SigSurface).border(2.dp, if (on) SigLime else SigLine, shape)
                .selectable(selected = on, role = Role.RadioButton) { pick = d.ordinal }.padding(vertical = 10.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                Text("${d.goal}", style = big(46), color = ink)
                Text("${d.min} ${if (d.min > 10) "دقيقة" else "دقائق"}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, color = ink)
                Text("${d.bytes / 1_000_000} ميغابايت", fontSize = 13.sp, textAlign = TextAlign.Center, color = ink)
            }
        }
    }
    val shape = RoundedCornerShape(14.dp)
    // 2.99.64 (#127): أرقام بس، أو كل الطرق، أو الاتنين بتوع UDP
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SegmentedTabs(listOf("أرقام فقط", "كل الطرق", "خادمك مباشرة"), mode.ordinal) { mode = WifiHunter.Mode.entries[it]; WifiHunter.setMode(ctx, mode) }
        Text(when (mode) {
            WifiHunter.Mode.NUMBERS -> "يبحث في عناوين Cloudflare الرقمية وحدها، ويبدأ من عنوان سريع ثم يتوسع حوله."
            WifiHunter.Mode.ALL -> "يبحث في كل الأنواع: العناوين الرقمية وأسماء المواقع والمنافذ."
            WifiHunter.Mode.UDP -> "${ltr("Hysteria2")} و${ltr("AmneziaWG")} فقط. كلها على عنوان خادمك نفسه، فتختلف الأسماء والمنافذ لا العناوين."
        }, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
    }
    if (numbers) AroundField(around, center, remember(netKey, live.at) { WifiHunter.numbers(ctx, netKey).fastest().takeIf { it > 0 }?.let { com.redteam.snitunnel.net.CfPicker.str(it) } }) { around = it }
    // 2.99.61 (علي: «هل كل مرة بيعيد من نفس المكان؟»): البطيء اللي اتقاس قريب بيتساب، ومكانه جديد
    var again by rememberSaveable(netKey) { mutableStateOf(false) }
    val skip = remember(netKey, live.at) { WifiHunter.willSkip(ctx, netKey) }
    if (skip > 0 && !numbers) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape).background(SigSurface)
        .toggleable(!again, role = Role.Switch) { again = !it }.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("تخطَّ البطيء المعروف", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(if (again) "سيُعاد القياس من المجموعة الأولى." else "${waysCount(skip)} قيست بطيئة خلال 3 أيام، وتُقاس بدلاً منها طرق جديدة.", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
        }
        Switch(checked = !again, onCheckedChange = null)
    }
    if (udpOnly && remember(live.at, live.running) { WifiHunter.awgInUse() })
        Text("الاتصال الحالي يستخدم ${ltr("AmneziaWG")}، فلن يدخل في القياس. افصل الاتصال أولاً ليُقاس معها.", fontSize = 13.sp, lineHeight = 19.sp, color = BrandWarn)
    BigButton("ابحث الآن", enabled = serverKey != null && !(numbers && around.isNotBlank() && center == null)) { serverKey?.let {
        if (numbers) WifiHunter.setAround(ctx, netKey, center.orEmpty())
        WifiHunter.start(ctx, it, depth = WifiHunter.Depth.entries[pick], udpOnly = udpOnly, again = again, numbers = numbers, center = center); started() } }
}

/** البحث محمي في الخلفية؟ والإشعارات مقفولة ولا لأ */
@Composable
internal fun BackgroundNote() {
    val ctx = LocalContext.current
    val refused by HuntService.refused.collectAsStateWithLifecycle()
    val bell = remember(refused) { runCatching { ctx.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() }.getOrDefault(true) }
    Text(when {
        refused -> "أبقِ هذه الصفحة مفتوحة."
        bell -> "يمكنك قفل الشاشة أو فتح تطبيق آخر. يكمل البحث، ويظهر تقدّمه في الإشعارات."
        else -> "يمكنك قفل الشاشة أو فتح تطبيق آخر. إشعارات التطبيق مقفلة، فلن يظهر التقدّم إلا هنا."
    }, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
}

/** البحث: كام طريق سريع لحد دلوقتي، وكل نقطة طريق اتجرّب */
@Composable
private fun Searching(s: WifiHunter.State) {
    val goal = s.depth?.goal
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val n = if (s.byAddr && s.depth != null) s.fresh else s.accepted
        val what = if (s.byAddr) if (goal == 10) "عناوين جديدة" else "عنواناً جديداً" else if (goal == 10) "طرق" else "طريقاً"
        Text("$n", style = big(72), color = SigLime, modifier = Modifier.alignByBaseline())
        Text(if (goal != null) "من $goal $what" else if (s.byAddr) "حتى الآن من العناوين المختلفة" else "حتى الآن من الطرق", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.alignByBaseline())
    }
    Dots(s.dots, s.now)
    Text((if (s.reached > 0) "وصل إلى خادمك ${HuntMap.addresses(s.reached)}، ويُقاس كل منها. " else "") + "جُرّب ${s.tried}، واستُهلك ${ltr("${s.bytes / 1_000_000}\u00A0MB")}. النقاط المضيئة ناجحة.", fontSize = 14.sp, lineHeight = 22.sp, color = SigMuted)
    if (s.byAddr) AddressList(s, 5)
    if (s.numbers) GroupsCard(s.circles, s.groups, s.center)
    if (s.paced) Text("رفع التطبيقات الأخرى منظَّم الآن، فتُقاس العناوين بسرعتها الحقيقية.", fontSize = 13.sp, lineHeight = 19.sp, color = SigLime)
    if (s.phase != WifiHunterRace.Phase.MORE && s.status.isNotBlank()) Text(s.status, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
    BackgroundNote()
    OutlinedButton(onClick = { WifiHunter.stop() }, enabled = !s.quitting, shape = RoundedCornerShape(16.dp), border = BorderStroke(2.dp, if (s.quitting) SigLine else BrandError),
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        Text(if (s.quitting) "جارٍ الحفظ…" else if (s.accepted > 0) "يكفي، احفظ ما وُجد" else "أوقف البحث", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (s.quitting) SigMuted else BrandError)
    }
}

/** 60 نقطة (10 في الصف). أكتر من كده؟ الصفوف القديمة بتطلع من فوق صف صف */
@Composable
private fun Dots(dots: List<WifiHunter.Dot>, at: WifiWay?) {
    val from = if (dots.size <= 60) 0 else (dots.size - 60 + 9) / 10 * 10
    val fast = dots.count { it == WifiHunter.Dot.FAST }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Night).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (at != null) "يقيس الآن" else "جارٍ التجهيز…", fontSize = 14.sp, color = SigLimeDim)
        SiteText(at?.let(::wayName).orEmpty(), 13, Gold, Modifier.weight(1f))
    }
    BoxWithConstraints(Modifier.fillMaxWidth()
        .semantics { contentDescription = "كل نقطة طريق جُرّب: $fast ناجحة من ${dots.size}" }) {
        val gap = 9.dp; val d = (maxWidth - gap * 9) / 10
        Canvas(Modifier.fillMaxWidth().height(d * 6 + gap * 5)) {
            val r = d.toPx() / 2; val step = (d + gap).toPx()
            for (i in 0 until 60) {
                val c = when (dots.getOrNull(from + i)) { WifiHunter.Dot.FAST -> Gold; WifiHunter.Dot.MAYBE -> GoldDim; WifiHunter.Dot.SLOW -> SlowDot; null -> NightEmpty }
                drawCircle(c, r, Offset(size.width - r - step * (i % 10), r + step * (i / 10)))   // من اليمين زي الكلام
            }
        }
    }
    }
}

/**
 * 2.99.63 (طلب علي): سطر لكل عنوان مختلف بسرعته، الأسرع الأول. أول [few]، والباقي بدوسة. 2.99.64: الجديد لوحده، والمحفوظ من قبل لوحده ومكتوب
 * قدّامه اتقاس إمتى — بحث مالقاش حاجة بيقول كده بصراحة
 */
@Composable
private fun AddressList(s: WifiHunter.State, few: Int = 8) {
    val (new, old) = remember(s.rows, s.had, s.at) { s.fresher to s.older }
    if (new.isEmpty() && old.isEmpty()) return
    if (!s.running && new.isEmpty() && s.at > 0) Text("لم يُعثر على عناوين جديدة في آخر بحث.", fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = CamoRust)
    if (new.isNotEmpty()) AddressCard("عناوين جديدة: ${new.size}", new, few, s, false)
    if (old.isNotEmpty()) AddressCard("محفوظة من قبل: ${old.size}", old, if (new.isEmpty()) few else 3, s, true)
}

@Composable
private fun AddressCard(title: String, l: List<com.redteam.snitunnel.net.WifiScore>, few: Int, s: WifiHunter.State, times: Boolean) {
    var all by rememberSaveable(s.netKey, times) { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("Mbps", fontSize = 13.sp, color = SigMuted)
        }
        (if (all) l else l.take(few)).forEach { r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = if (times) 5.dp else 0.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                KindChip(if (r.way.family == WifiHunterPlan.CF) WifiHunterPlan.kindOf(r.way).substringAfterLast(' ') else r.way.family, com.redteam.snitunnel.net.WayFamily.of(r.way))
                Column(Modifier.weight(1f)) {
                    if (r.way.addr == WifiWay.SERVER) Text("عنوان خادمك المباشر", fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    else SiteText(r.way.site, 13, SigText, Modifier.fillMaxWidth())
                    if (times) Text(if (r.at == 0L || r.at == s.at) "قيس في هذا البحث" else "قيس ${ago(r.at)}", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
                }
                Text(f1(r.mbps), style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (l.size > few) TextButton(onClick = { all = !all }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (all) "أظهر أول $few فقط" else "اعرض الباقي (${l.size - few})") }
    }
}

/** اللوح الغامق: رقم كبير فوق، وتحته كل طريق وشريط بسرعته */
@Composable
private fun LanesPanel(label: String, total: Double, spares: Int, lanes: List<TeamView.Row>, speed: (TeamView.Row) -> Double) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Night).padding(horizontal = 18.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Column {
                Text(label, fontSize = 14.sp, lineHeight = 20.sp, color = SigLimeDim)
                Text(buildAnnotatedString {
                    append(f1(total))
                    withStyle(SpanStyle(fontFamily = MonoFont, fontSize = 15.sp, fontWeight = FontWeight.Bold)) { append(" Mbps") }
                }, style = big(56).copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Right), color = NightText, maxLines = 1, modifier = Modifier.fillMaxWidth())
            }
            Text("احتياطي: $spares", fontSize = 14.sp, color = SigLimeDim, modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 10.dp))
        }
        val top = maxOf(lanes.maxOfOrNull { maxOf(it.rated, speed(it)) } ?: 0.0, 12.0)
        lanes.forEach { LaneBar(it, speed(it), top) }
    }
}

internal fun wayName(w: WifiWay) = (w.site.ifBlank { w.family }) + if (w.port > 0) " :${w.port}" else if (w.site.isNotBlank()) " · ${w.family}" else ""

@Composable
private fun LaneBar(l: TeamView.Row, mbps: Double, top: Double) {
    val w by animateFloatAsState((mbps / top).toFloat().coerceIn(0f, 1f), if (reducedMotion()) snap() else tween(500), label = "lane")
    // المنفذ العادي مابيتكتبش: العنوان كله لازم يبان حتى مع الخط الكبير
    val name = l.way.site.ifBlank { "مباشر" } + if (l.way.port > 0 && l.way.port != 443) " :${l.way.port}" else ""
    val fam = com.redteam.snitunnel.net.WayFamily.of(l.way)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KindChip(l.way.family, fam)
            SiteText(name, 13, NightText, Modifier.weight(1f))
            Text(f1(mbps), style = MonoStyle, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (l.ok) NightText else WeakText)
        }
        Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(NightTrack)) {
            Box(Modifier.fillMaxWidth(w).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(if (l.ok) fam.look().glow else WeakBar))
        }
    }
}

/** كلمة العدد في «سرعة الأربعة معاً» و«اتصل بالأربعة معاً» */
private fun count(n: Int) = when (n) { 2 -> "الاثنين"; 3 -> "الثلاثة"; 4 -> "الأربعة"; else -> "الـ $n" }

@Composable
private fun Note(text: String, warn: Boolean = false) =
    Text(text, fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = if (warn) CamoRust else SigLime)

/** متصل بالفريق: السرعة اللحظية وهو بينزّل، ولو مفيش تنزيل دلوقتي سرعتهم وقت البحث (صفر كان هيبان عطل) */
@Composable
private fun Connected(t: TeamView, s: WifiHunter.State) {
    var usedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(t) { if (t.total > 0.5) usedAt = System.currentTimeMillis() }
    val now = t.total > 0.5 || System.currentTimeMillis() - usedAt < 8_000
    t.swarm?.let { w ->
        SwarmBoard(t, w, now, w.held.takeIf { it > 0 } ?: s.together.takeIf { it > 0 } ?: t.lanes.maxOfOrNull { it.rated } ?: 0.0)
        SwarmSay(w)
        SwarmSteps(w.steps)
        SwarmLanes(t, now)
        return
    }
    if (now) LanesPanel("متصل الآن", t.total, t.spares, t.lanes) { it.mbps }
    else LanesPanel("متصل الآن · سرعتها وقت القياس", s.together.takeIf { it > 0 } ?: t.lanes.maxOfOrNull { it.rated } ?: 0.0, t.spares, t.lanes) { it.rated }
    if (t.note.isNotBlank()) Note(t.note, t.warn)
    if (s.byAddr) AddressList(s)
}

/** مفتاح في كارت: عنوان، وتحته هو بيعمل إيه */
@Composable
private fun CardSwitch(title: String, about: String, on: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = set), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (enabled) SigText else SigMuted)
            Text(about, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
        }
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }

/** 2.99.58 (#118): «التنزيل المتوازي»، وتحته «بيانات الجوال تساعد الواي فاي» بحدها اليومي. الاتنين مقفولين لحد ما المستخدم يفتحهم */
@Composable
private fun ParallelCard(t: TeamView?, s: WifiHunter.State) {
    val ctx = LocalContext.current
    val st = remember { AppSettings(ctx) }
    var on by remember { mutableStateOf(st.parallelOn) }
    var cell by remember { mutableStateOf(st.cellHelpOn) }
    var swarm by remember { mutableStateOf(st.swarmOn) }
    var cap by remember { mutableIntStateOf(st.cellHelpMb) }
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CardSwitch("التنزيل المتوازي", "يقسم كل تنزيل على الطرق كلها معاً، بدلاً من طريق واحد لكل تنزيل.", on) {
            on = it; st.parallelOn = it
            com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = true)
        }
        t?.bond?.takeIf { on }?.let { b -> when (b.st) {
            BondView.St.ON -> Text(if (b.ways == 0) "يعمل الآن عبر بيانات الجوال وحدها." else "يعمل الآن على ${waysWord(b.ways)}.", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SigLime)
            BondView.St.STARTING -> Text("جارٍ التشغيل…", fontSize = 14.sp, color = SigMuted)
            BondView.St.NO_SERVER -> Text("خادمك لم يُحدَّث بعد، فالاتصال يعمل كالمعتاد من دون التنزيل المتوازي. شغّل أمر التحديث على الخادم مرة واحدة.", fontSize = 14.sp, lineHeight = 21.sp, color = BrandWarn)
        } }
        Box(Modifier.fillMaxWidth().height(1.dp).background(SigLine))
        // 2.99.68 (#132): «السرب» بدوسة واحدة، حتى لو «التنزيل المتوازي» مقفول. متصل بيه؟ من غير إعادة اتصال
        CardSwitch("السرب", "يجمع سرعة العناوين البطيئة، حتى ${SwarmBrain.word(SwarmBrain.MAX)} معاً، ويترك ما لا يفيد." + if (on || swarm) "" else " يعمل مع التنزيل المتوازي.", swarm && on) { want ->
            swarm = want; st.swarmOn = want
            val run = TeamBridge.running
            if (!want) run?.swarm(false)
            else if (on && run?.swarm(true) == true) run.build()
            else { if (!on) { on = true; st.parallelOn = true }; TeamBridge.buildNext = run != null; com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = true) }
        }
        if (swarm && on) {
            val w = t?.swarm
            if (w == null) Text(WifiHunter.swarmOf(s).let { n -> if (n > SwarmBrain.BASE + 1) "جاهز له ${SwarmBrain.word(n)} من آخر بحث." else "لا توجد عناوين كافية بعد. ابحث عن عناوين أكثر ليكبر السرب." }, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
            else OutlinedButton(onClick = { TeamBridge.running?.build() }, enabled = !w.building && w.have > SwarmBrain.BASE + 1, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(if (w.building) "يقيس السرعة الآن…" else if (w.steps.isEmpty()) "ابنِ السرب الآن" else "أعد بناء السرب", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(SigLine))
        CardSwitch("مساعدة من بيانات الجوال", "تكمل السرعة حتى ${ltr("5 Mbps")} إذا ضعف الواي فاي، ويكمل عليها ما هو مفتوح إذا انقطع." + if (on) "" else " شغّل التنزيل المتوازي أولاً.",
            cell && on, enabled = on) { cell = it; st.cellHelpOn = it }
        if (cell && on) {
            Text("أقصى استهلاك في اليوم", fontSize = 13.sp, color = SigMuted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PhoneCell.CAPS.forEach { mb ->
                    val me = mb == cap; val s = RoundedCornerShape(12.dp)
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(s).background(if (me) SigLime else SigSurface).border(1.5.dp, if (me) SigLime else SigLine, s)
                        .selectable(selected = me, role = Role.RadioButton) { cap = mb; st.cellHelpMb = mb }, contentAlignment = Alignment.Center) {
                        Text(ltr(if (mb >= 1000) "${mb / 1000} GB" else "$mb MB"), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, color = if (me) SigOnLime else SigText)
                    }
                }
            }
            val c = t?.bond?.takeIf { it.st != BondView.St.NO_SERVER }?.cell
            val used = (c?.used ?: remember(t != null) { PhoneCell.usedToday(ctx) }) / 1_000_000
            val spent = "استُهلك اليوم ${ltr("$used\u00A0MB")} من ${ltr(if (cap >= 1000) "${cap / 1000}\u00A0GB" else "$cap\u00A0MB")}."
            Text(when (c?.st) {
                BondView.CellSt.HELPING -> "تساعد الآن بسرعة ${ltr("${f1(c.mbps)} Mbps")}. $spent"
                BondView.CellSt.READY -> "جاهزة، ولا تُستهلك ما دام الواي فاي سريعاً. $spent"
                BondView.CellSt.ASKING -> "جارٍ تجهيز بيانات الجوال…"
                BondView.CellSt.NO_DATA -> "بيانات الجوال مغلقة في الهاتف أو لا تتوفر الآن."
                BondView.CellSt.SPENT -> "انتهى حد اليوم. تعود غداً، أو الآن إذا رفعت الحد."
                BondView.CellSt.NO_ANSWER -> "لا يردّ خادمك عبر بيانات الجوال الآن. تُعاد المحاولة كل دقيقة."
                null -> spent
            }, fontSize = 14.sp, lineHeight = 21.sp, fontWeight = if (c?.st == BondView.CellSt.HELPING) FontWeight.SemiBold else FontWeight.Normal,
                color = when (c?.st) { BondView.CellSt.HELPING -> SigLime; BondView.CellSt.NO_DATA, BondView.CellSt.SPENT, BondView.CellSt.NO_ANSWER -> BrandWarn; else -> SigMuted })
        }
    }
}
private fun waysWord(n: Int) = when (n) { 1 -> "طريق واحد"; 2 -> "طريقين معاً"; 3 -> "ثلاثة طرق معاً"; 4 -> "أربعة طرق معاً"; else -> "${waysCount(n)} معاً" }

/** نتيجة البحث قبل الاتصال */
@Composable
private fun Found(s: WifiHunter.State) {
    val ctx = LocalContext.current
    val status by VpnStateHolder.status.collectAsStateWithLifecycle()
    val message by VpnStateHolder.message.collectAsStateWithLifecycle()
    val (four, spare) = remember(s.rows, s.udpOnly) { WifiHunter.teamOf(s) }
    val best = four.maxOfOrNull { it.mbps } ?: 0.0
    val busy = status == VpnStatus.CONNECTING
    val limited = SpeedLimit.isActive()
    fun go(ok: Boolean) { if (!ok) toast(ctx, ASK_VPN) }

    if (four.isEmpty()) {
        Text(WifiHunter.headline(s), fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = CamoRust)
        WifiHunter.note(s).takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 14.sp, lineHeight = 22.sp, color = SigMuted) }
        s.best?.let { b ->
            OutlinedButton(onClick = { go(WifiHunter.connect(ctx)) }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text("اتصل بأسرع طريق · ${ltr("${f1(b.mbps)} Mbps")}")
            }
        }
    } else {
        val many = four.size > 1
        val label = if (!many) "أسرع طريق" else if (s.together > 0) "سرعة ${count(four.size)} معاً" else "أسرعها وحده"
        LanesPanel(label, if (many && s.together > 0) s.together else best, spare, four.map { TeamView.Row(it.way, it.mbps, it.mbps) }) { it.rated }
        Note(when {
            !many -> "وُجد طريق واحد مقبول. ابحث عن طرق أكثر لتعمل معاً."
            s.byAddr && s.accepted < four.size -> "وُجد ${HuntMap.addresses(s.accepted)} فقط، والباقي طرق أخرى على ${if (s.accepted == 1) "العنوان نفسه" else "العناوين نفسها"}. ابحث مرة أخرى لإضافة عناوين جديدة."
            limited -> "حد السرعة مفعّل على هذه الشبكة، فسيكون الاتصال بأسرعها وحده."
            s.together > 0 && s.together < best * 1.15 -> "لم يزد جمعها السرعة على هذه الشبكة. فائدتها هنا أن الاتصال يبقى إذا ضعف أحدها."
            s.byAddr && spare == 0 -> "عناوين مختلفة تعمل معاً. ابحث مرة أخرى لإضافة احتياطي لها."
            s.byAddr -> "أربعة عناوين مختلفة تعمل معاً، والباقي احتياطي يحل محل أي عنوان يقف."
            else -> "تتوزع عليها الصفحات والتنزيلات معاً، فتجمع سرعتها إذا كانت الشبكة تبطئ كل طريق وحده."
        })
        if (s.verdict == WifiHunterMath.Verdict.DIRECT || s.verdict == WifiHunterMath.Verdict.LINE_SLOW)
            Text(WifiHunter.say(s.verdict), fontSize = 14.sp, lineHeight = 22.sp, color = BrandWarn)
        BigButton(if (busy) "جارٍ الاتصال…" else if (!many) "اتصل به" else if (limited) "اتصل بأسرعها" else "اتصل ب${count(four.size)} معاً", enabled = !busy) {
            go(if (many && !limited) WifiHunter.connectTeam(ctx) else WifiHunter.connect(ctx, four.first().way.id))
        }
        if (s.byAddr) AddressList(s)
    }
    if (busy || status == VpnStatus.CONNECTED) Text(message, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
}
