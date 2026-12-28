package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.HuntLog
import com.redteam.snitunnel.net.HuntMap
import com.redteam.snitunnel.ui.theme.*

/*
 * 2.99.61 «خريطة مستكشف المسارات» (problems.md #122، زي المعاينة اللي علي وافق عليها): لوح غامق فيه «بيدوّر فين دلوقتي»، وتحته كل مجموعة
 * عناوين محطة على خط واحد: دايرتها بتتملي قد اللي اتجرّب، والدوسة عليها بتفتح عناوينها ونتيجة كل واحد.
 */

/** محطة البحث الحالية: دهبي غامق على رملي */
private val HereArc = Color(0xFFC98A1B)
private val HereSkin = ChameleonSkin(body = Color(0xFFC98A1B), belly = Color(0xFFF0D48A), dark = Color(0xFF8A5A0C))
private val FoundCard = Color(0xFFF0D48A)
private val StopRed = Color(0xFFF0A48C)

/** [links] = أفعال تانية تحت الزرار الأساسي، بخط تحتها */
@Composable
fun HuntBoard(top: String, name: String, host: String, count: String, button: String, stop: Boolean, enabled: Boolean, go: () -> Unit, links: List<Pair<String, () -> Unit>> = emptyList()) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Night).padding(horizontal = 16.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text(top, fontSize = 14.sp, lineHeight = 21.sp, color = SigLimeDim)
            Text(name, style = big(28), color = NightText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (host.isNotBlank() || count.isNotBlank()) Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SiteText(host, 14, Gold, Modifier.weight(1f))
                if (count.isNotBlank()) Text(ltr(count), style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Gold, maxLines = 1)
            }
        }
        Button(onClick = go, enabled = enabled, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (stop) StopRed else Gold, contentColor = SigText, disabledContainerColor = NightTrack, disabledContentColor = SigLimeDim)) {
            Text(button, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
        if (links.isNotEmpty()) Column { links.forEach { (t, f) -> NightLink(t, f) } }
    }

@Composable
private fun NightLink(text: String, go: () -> Unit) =
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = go), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline, textAlign = TextAlign.Center, color = NightText)
    }

/** «وُجد …»: اتحفظ بأنهي اسم وعلى أنهي رف في «طرقي» */
@Composable
fun FoundNote(name: String, shelf: String, open: () -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(FoundCard).clickable(role = Role.Button, onClick = open).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("وُجد \u2068$name\u2069", fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = SigText)
        Text("حُفظ في «طرقي»، على رف $shelf. اضغط لرؤيته.", fontSize = 14.sp, lineHeight = 22.sp, color = SigText)
    }

/** المحطات على خط واحد. [extra] = أزرار المحطة المفتوحة. 2.99.73 (#143): الحالية واللي بعدها بس، والباقي بزرار */
@Composable
fun HuntStops(stops: List<HuntMap.Stop>, open: String, onOpen: (String) -> Unit, extra: @Composable ColumnScope.(HuntMap.Stop) -> Unit) = Column {
    var all by rememberKept("Hunt.all") { false }
    val show = if (all) stops.indices.toList() else HuntMap.first(stops, open)
    show.forEach { i -> val s = stops[i]; key(s.id) { StopRow(s, i + 1, i == show.first(), i == show.last(), open == s.id, { onOpen(if (open == s.id) "" else s.id) }) { extra(s) } } }
    if (all || show.size < stops.size) { if (stops.size > HuntMap.FEW + 2) { Spacer(Modifier.height(8.dp)); StopButton(if (all) "اعرض الحالية فقط" else "كل المجموعات (${stops.size})") { all = !all } } }
}

@Composable
private fun StopRow(s: HuntMap.Stop, n: Int, first: Boolean, last: Boolean, open: Boolean, toggle: () -> Unit, extra: @Composable ColumnScope.() -> Unit) {
    val trail = if (s.st == HuntMap.St.DONE) SigLime else SigLimeDim
    // الخط ماشي ورا الدواير: من نص الأولى لنص الأخيرة
    Column(Modifier.fillMaxWidth().drawBehind {
        val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - 27.dp.toPx() else 27.dp.toPx(); val mid = 35.dp.toPx()
        drawLine(trail, Offset(x, if (first) mid else 0f), Offset(x, if (last) mid else size.height), 4.dp.toPx())
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 70.dp).clip(RoundedCornerShape(27.dp)).clickable(role = Role.Button, onClick = toggle)
            .semantics { stateDescription = if (open) "مفتوحة" else "مغلقة" }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StopDot(s, n)
            Column(Modifier.weight(1f)) {
                Text(s.name, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = if (s.st == HuntMap.St.OFF) SigMuted else SigText)
                Text(s.say, fontSize = 14.sp, lineHeight = 20.sp, color = SigMuted)
            }
            if (s.st == HuntMap.St.HERE) ChameleonIcon(HereSkin, Modifier.size(70.dp, 47.dp).semantics { contentDescription = "البحث هنا" })
        }
        AnimatedVisibility(open) {
            Column(Modifier.fillMaxWidth().padding(start = 66.dp, bottom = 12.dp).clip(RoundedCornerShape(16.dp)).background(SigSurface).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) { Hosts(s); extra() }
        }
    }
}

@Composable
private fun StopDot(s: HuntMap.Stop, n: Int) {
    val here = s.st == HuntMap.St.HERE; val done = s.st == HuntMap.St.DONE; val out = s.st == HuntMap.St.OFF || s.st == HuntMap.St.EMPTY
    val share by animateFloatAsState(if (out) 0f else s.share, if (reducedMotion()) snap() else tween(500), label = "stop")
    Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 6.dp.toPx(); val at = Offset(w / 2, w / 2); val sz = Size(size.width - w, size.height - w)
            drawCircle(when { here -> Gold; done -> SigLime; out -> SigBg; else -> SigSurface }, size.width / 2 - w / 2)
            drawArc(SigLimeDim, 0f, 360f, false, at, sz, style = Stroke(w))
            if (share > 0f) drawArc(if (here) HereArc else SigLime, -90f, -360f * share, false, at, sz, style = Stroke(w, cap = if (share < 1f) StrokeCap.Round else StrokeCap.Butt))
        }
        Text(when { done -> "✓"; s.st == HuntMap.St.EMPTY -> "+"; else -> "$n" }, style = MonoStyle, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = when { done -> SigOnLime; out -> SigMuted; else -> SigText })
    }
}

private const val FIRST = 8
private const val MORE = 40

/** عناوين المحطة ونتيجة كل واحد. اللي اشتغل فوق */
@Composable
private fun Hosts(s: HuntMap.Stop) {
    var shown by remember(s.id) { mutableIntStateOf(FIRST) }
    s.hosts.take(shown).forEach { h ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SiteText(h.name, 13, SigText, Modifier.weight(1f))
            val ok = h.res == HuntLog.Res.OK
            Text(when {
                h.mbps >= 0 && h.res != null -> ltr("${f1(h.mbps)} Mbps")
                ok -> "يعمل"
                h.res == HuntLog.Res.NO -> "لا يعمل"
                h.res == HuntLog.Res.OUT -> "ليس على Cloudflare"
                else -> "لم يُجرَّب"
            }, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, color = when { ok -> SigLime; h.res == HuntLog.Res.NO -> BrandError; else -> SigMuted })
        }
    }
    val left = s.hosts.size - shown
    if (left > 0) TextButton(onClick = { shown += MORE }, modifier = Modifier.heightIn(min = 48.dp)) { Text("عرض المزيد ($left)") }
}

/** زرار جوه المحطة المفتوحة */
@Composable
fun StopButton(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).border(2.dp, SigLime, shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = SigLime, textAlign = TextAlign.Center)
    }
}
