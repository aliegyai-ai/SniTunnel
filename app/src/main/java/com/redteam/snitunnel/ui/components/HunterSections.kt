package com.redteam.snitunnel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.ComboLife
import com.redteam.snitunnel.net.WifiHunter
import com.redteam.snitunnel.net.WifiHunterMath
import com.redteam.snitunnel.net.WifiScore
import com.redteam.snitunnel.ui.screens.SegmentedTabs
import com.redteam.snitunnel.ui.theme.*

/**
 * 2.99.52 (طلب علي): الصيّاد قسمين — «فودافون» (بيانات الجوال: يتجاوز الحجب) و«الواي فاي» (يلاقي الأسرع).
 * بيفتح على القسم بتاع الشبكة الحالية. [vodafone] = محتوى القسم الأول، وبياخد
 * «ينفع يبدأ دلوقتي؟» (على الواي فاي لأ: مفيش حجب بيانات جوال يتقاس).
 */
@Composable
fun HunterSections(serverKey: String?, vodafone: @Composable (Boolean) -> Unit) {
    val net = rememberNetState(notify = false)
    val ctx = LocalContext.current
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    // واي فاي طلع بيحجب الخادم = شغل القسم الأول، زي بيانات الجوال
    val wifiNow = remember(net.key, live.at) { WifiHunter.takes(ctx, net.key) }
    var tab by remember(wifiNow) { mutableStateOf(if (wifiNow) 1 else 0) }
    SegmentedTabs(listOf("فودافون", "الواي فاي"), tab) { tab = it }
    if (tab == 1) WifiHunterPanel(serverKey, net.key, WifiHunter.handles(net.key))
    else {
        if (wifiNow) Hint("هذا القسم يبحث عن طريق يتجاوز الحجب على بيانات الجوال. أوقف الواي فاي لاستخدامه.")
        vodafone(!wifiNow)
    }
}

private fun mbps(x: Double) = (if (x >= 100) "%.0f" else "%.1f").format(java.util.Locale.US, x) + " Mbps"
/** الأرقام والوحدات من الشمال لليمين جوه الجملة العربية */
private fun ltr(s: String) = "\u2066$s\u2069"

/**
 * قسم «الواي فاي»: يبدأ/يوقف، والحكم، والطرق مرتّبة بسرعتها قدّام الخط المباشر.
 * 2.99.56 (problems.md #113): أنهي طرق («الكل» أو «Hysteria2 وAmneziaWG فقط»)، وعمق البحث، والطرق المقبولة (5 Mbps فأكثر) — دوسة على أي
 * واحد = اتصال بيه.
 */
@Composable
fun WifiHunterPanel(serverKey: String?, netKey: String, here: Boolean) {
    val ctx = LocalContext.current
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    val saved = remember(netKey, live.at) { WifiHunter.saved(ctx, netKey) }
    val s = if (live.running || live.netKey == netKey && (live.at > 0 || live.error != null)) live else saved ?: WifiHunter.State()
    var auto by remember { mutableStateOf(WifiHunter.auto(ctx)) }
    var udpOnly by remember { mutableStateOf(WifiHunter.udpOnly(ctx)) }
    var depth by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var all by remember(netKey) { mutableStateOf(false) }
    // الشاشة لو اتقفلت النظام ممكن يجمّد التطبيق في نص بحث طويل
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(live.running) { view.keepScreenOn = live.running; onDispose { view.keepScreenOn = false } }
    fun connect(id: String? = null) {
        if (!WifiHunter.connect(ctx, id)) android.widget.Toast.makeText(ctx, "اضغط زر الاتصال في الشاشة الرئيسية.", android.widget.Toast.LENGTH_LONG).show()
    }

    if (!here && !live.running) {
        Hint("هذا القسم يقارن سرعة الطرق على الواي فاي ويختار أسرعها. اتصل بشبكة واي فاي لاستخدامه.")
        return
    }
    if (s.running) {
        Text(s.status, fontSize = 13.sp, lineHeight = 18.sp)
        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
        Text("الاستهلاك: ${com.redteam.snitunnel.formatBytes(s.bytes)} · ${s.sec} ثانية", fontSize = 12.sp, color = SigMuted)
        if (s.accepted > 0) Text("الطرق المقبولة (${ltr("5 Mbps")} فأكثر): ${s.accepted}", fontSize = 12.sp, color = SigLime)
        s.best?.let { Text("الأسرع حتى الآن: ${ltr(it.way.label)} · ${ltr(mbps(it.mbps))}", fontSize = 12.sp, lineHeight = 17.sp, color = SigLime) }
    } else if (s.at > 0) {
        Text(WifiHunter.headline(s), fontSize = 13.sp, lineHeight = 19.sp,
            color = if (s.verdict in setOf(WifiHunterMath.Verdict.FASTER, WifiHunterMath.Verdict.FULL_SPEED, WifiHunterMath.Verdict.ONLY)) SigLime else BrandWarn)
        WifiHunter.note(s).takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = BrandWarn) }
    } else if (s.error == null) {
        Hint("كل المواقع تعمل على الواي فاي لكن سرعتها تختلف. يقيس الصيّاد طرق خادمك بأسماء ومنافذ كثيرة، ثم يستخدم أسرعها.")
    }
    s.error?.let { Text(it, fontSize = 12.sp, color = BrandError) }

    val good = s.rows.count { it.accepted }
    val rows = if (s.running) s.rows.take(4) else if (all) s.rows else s.rows.take(5)
    if (rows.isNotEmpty()) {
        val top = maxOf(rows.maxOf { it.mbps }, s.line?.mbps ?: 0.0)
        s.line?.let { WifiWayRow("الخط المباشر (من دون نفق)", it, top, SigMuted) }
        if (!s.running && good > 0) Text("الطرق المقبولة (${ltr("5 Mbps")} فأكثر): $good. اضغط على أي طريق للاتصال به.", fontSize = 12.sp, lineHeight = 17.sp, color = SigLime)
        rows.forEach { w ->
            val color = if (w.way.id == s.best?.way?.id) SigLime else if (w.accepted || s.running) SigText else SigMuted
            val old = if (!s.running && w.at > 0 && s.at - w.at > 3600_000) " · قبل ${ComboLife.fmt(System.currentTimeMillis() - w.at)}" else ""
            WifiWayRow(w.way.label + old, w, top, color, onClick = if (s.running) null else ({ connect(w.way.id) }))
        }
        if (!s.running && s.rows.size > 5) TextButton(onClick = { all = !all }) { Text(if (all) "عرض أقل" else "عرض كل الطرق (${s.rows.size})") }
    }
    if (!s.running && s.at > 0) {
        val fast = WifiHunterMath.bySite(s.rows.filter { it.accepted }).filter { it.way.site.any(Char::isLetter) }.take(4)
        if (fast.isNotEmpty()) Text("أسرع المواقع هنا: " + fast.joinToString(" · ") { ltr(it.way.site) }, fontSize = 12.sp, lineHeight = 17.sp, color = SigMuted)
        val direct = s.sites.filter { it.second > 0 }
        if (direct.isNotEmpty()) Text("الخط المباشر من: " + direct.joinToString(" · ") { ltr("${it.first} ${mbps(it.second)}") },
            fontSize = 12.sp, lineHeight = 17.sp, color = SigMuted)
        Text("آخر قياس منذ ${ComboLife.fmt(maxOf(System.currentTimeMillis() - s.at, 60_000L))} · ${s.sec} ثانية · ${com.redteam.snitunnel.formatBytes(s.bytes)}",
            fontSize = 12.sp, color = SigMuted)
    }

    if (s.running) OutlinedButton(onClick = { WifiHunter.stop() }, enabled = !s.quitting, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(if (s.quitting) "جارٍ الحفظ…" else if (s.phase == com.redteam.snitunnel.net.WifiHunterRace.Phase.MORE) "أوقف واحفظ ما وُجد" else "أوقف القياس",
            color = if (s.quitting) SigMuted else BrandError)
    } else {
        if (s.best != null) Button(onClick = { connect() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(if (s.udpOnly) Icons.Filled.PushPin else Icons.Filled.Bolt, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text(if (s.udpOnly) "اتصل بأسرع طريق وثبّته" else "اتصل بأسرع طريق")
        }
        Spacer(Modifier.height(4.dp))
        Text("ماذا يقيس؟", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        SegmentedTabs(listOf("كل الطرق", ltr("Hysteria2 · AmneziaWG")), if (udpOnly) 1 else 0) { udpOnly = it == 1; WifiHunter.setUdpOnly(ctx, udpOnly) }
        if (udpOnly) Hint("يقيس Hysteria2 وAmneziaWG فقط بأسماء ومنافذ أكثر، ثم يتصل بأسرعهما ويثبّته. إذا أبطأتهما الشبكة كلها يخبرك بذلك ولا يغيّر شيئاً.")
        if (udpOnly && remember(live.at, live.running) { WifiHunter.awgInUse() })
            Text("الاتصال الحالي عبر AmneziaWG، فلن يدخل في المقارنة. افصل الاتصال أولاً ليُقاس الاثنان.", fontSize = 12.sp, lineHeight = 17.sp, color = BrandWarn)
        Text("عمق البحث", fontSize = 13.sp, fontWeight = FontWeight.Medium)
        val d = WifiHunter.Depth.entries[depth.coerceIn(0, WifiHunter.Depth.entries.lastIndex)]
        SegmentedTabs(listOf("عادي", "عميق", "أقصى"), d.ordinal) { depth = it }
        Hint("حتى ${d.min} ${if (d.min > 10) "دقيقة" else "دقائق"} و${d.bytes / 1_000_000} ميغابايت. يجمع حتى ${d.goal} ${if (d.goal > 10) "طريقاً احتياطياً" else "طرق احتياطية"}، ولا يقبل إلا ما يصل إلى ${ltr("5 Mbps")} فعلاً." +
            if (d == WifiHunter.Depth.NORMAL) "" else " تظهر النتائج أثناء البحث، ويمكنك إيقافه في أي وقت مع حفظ ما وُجد. أبقِ هذه الصفحة مفتوحة.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.best != null) OutlinedButton(onClick = { serverKey?.let { WifiHunter.start(ctx, it, quick = true, udpOnly = udpOnly) } }, enabled = serverKey != null,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("فحص سريع") }
            Button(onClick = { all = false; serverKey?.let { WifiHunter.start(ctx, it, depth = d, udpOnly = udpOnly) } }, enabled = serverKey != null,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(if (s.best != null) "ابحث من جديد" else "ابحث عن أسرع طريق") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("استخدم أسرع طريق تلقائياً على هذه الشبكة", fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(checked = auto, onCheckedChange = { auto = it; WifiHunter.setAuto(ctx, it) })
        }
    }
}

/** طريق واحد: اسمه وسرعته وزمن رده، وشريط بطول سرعته قدّام الأسرع */
@Composable
private fun WifiWayRow(name: String, w: WifiScore, top: Double, color: Color, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().let { if (onClick == null) it else it.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "اتصل بهذا الطريق", onClick = onClick).padding(vertical = 10.dp) },
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = mono(name), fontSize = 12.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(mbps(w.mbps) + if (w.stage >= 3 && w.respMs > 0) " · ${w.respMs.toInt()} ms" else "",
                style = MonoStyle.copy(textDirection = TextDirection.Ltr), fontWeight = FontWeight.Bold, fontSize = 12.sp, color = color, maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
            Box(Modifier.fillMaxWidth((w.mbps / maxOf(top, 0.1)).toFloat().coerceIn(0.01f, 1f)).fillMaxHeight().background(color))
        }
    }
}
