package com.redteam.snitunnel.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.SwarmBrain
import com.redteam.snitunnel.net.SwarmView
import com.redteam.snitunnel.net.TeamView
import com.redteam.snitunnel.net.WayFamily
import com.redteam.snitunnel.ui.theme.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/*
 * 2.99.68 «السرب» (problems.md #132): كل طائر عنوان. حجمه = سرعته وقت البحث، ولونه = عائلته، وجناحه بيرفرف على قد اللي بينزّله دلوقتي.
 * اللي بيتجرّب مفرّغ، واللي مادخلش باهت، واللي خرج بيطير لفوق ويختفي. الأسرع في رأس التشكيل.
 */

/** طائر على الشاشة: [size] و[live] من 0 لـ 1 */
data class Bird(val size: Float, val live: Float, val color: Color, val ok: Boolean = true)

private val Asleep = Color(0xFF46532B)
private val Lost = Color(0xFFD0694A)
private const val COLS = 8
/** أماكن الصف من النص لبرّه: الأول والتاني هم راس الحرف V */
private val SEAT = intArrayOf(3, 4, 2, 5, 1, 6, 0, 7)

/** طائر جوه مستطيل 24×14. [flap] من −1 (الجناح فوق) لـ 1 (تحت) */
private fun birdPath(p: Path, x: Float, y: Float, u: Float, flap: Float) = p.apply {
    val t = 5.2f + flap * 4.2f; val c = 0.6f + flap * 2.4f; val b = 5.4f + flap * 2f   // طرف الجناح، وكوعه، وبطنه
    reset()
    moveTo(x + 0.8f * u, y + t * u)
    quadraticBezierTo(x + 6.6f * u, y + c * u, x + 10.4f * u, y + 5.4f * u)
    lineTo(x + 12f * u, y + 3.4f * u); lineTo(x + 13.6f * u, y + 5.4f * u)
    quadraticBezierTo(x + 17.4f * u, y + c * u, x + 23.2f * u, y + t * u)
    quadraticBezierTo(x + 17f * u, y + b * u, x + 12f * u, y + 13f * u)
    quadraticBezierTo(x + 7f * u, y + b * u, x + 0.8f * u, y + t * u)
    close()
}

/** السرب كله بالترتيب: الأول في راس التشكيل. [trying] = كام طائر بيتجرّب بعد الموجودين */
@Composable
fun Flock(birds: List<Bird>, trying: Int, modifier: Modifier = Modifier, label: String = "") {
    val still = reducedMotion()
    val n = SwarmBrain.MAX
    // كل مكان له حضوره: بيدخل بالراحة، وبيخرج طاير
    val here = List(n) { i -> animateFloatAsState(if (i < birds.size) 1f else 0f, if (still) snap() else tween(700, delayMillis = if (i < birds.size) (i % COLS) * 45 else 0, easing = FastOutSlowInEasing), label = "bird") }
    val test = List(n) { i -> animateFloatAsState(if (i >= birds.size && i < trying) 1f else 0f, if (still) snap() else tween(350, delayMillis = if (trying > 0) (i % COLS) * 30 else 0), label = "try") }
    // آخر شكل لكل مكان: اللي بيطير يفضل بلونه وهو خارج
    val last = remember { arrayOfNulls<Bird>(n) }
    birds.take(n).forEachIndexed { i, b -> last[i] = b }
    val moving = !still && (trying > birds.size || birds.any { it.live > 0.02f })
    var clock by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) { if (moving) { var from = 0L; val base = clock; while (true) withFrameNanos { if (from == 0L) from = it; clock = base + (it - from) / 1e9f } } }
    val path = remember { Path() }
    Canvas(modifier.fillMaxWidth().height(132.dp).clipToBounds().semantics { contentDescription = label }) {
        val step = size.width / COLS; val rowH = 37.dp.toPx(); val drop = 6.5.dp.toPx(); val full = minOf(step * 0.86f, 40.dp.toPx())
        for (i in 0 until n) {
            val row = i / COLS; val col = SEAT[i % COLS]
            val cx = step * (col + 0.5f); val cy = 16.dp.toPx() + row * rowH + abs(col - 3.5f) * drop
            val b = last[i]; val p = here[i].value; val t = test[i].value
            bird(path, cx, cy, full * 0.62f, 0f, Asleep, 1f - p)
            if (t > 0.01f) bird(path, cx, cy, full * (0.55f + 0.2f * t), if (still) 0f else sin(clock * 11f + i), Gold, t * (1 - p), hollow = 1.4.dp.toPx())
            if (b != null && p > 0.01f) {
                val gone = i >= birds.size
                // بينزّل = بيرفرف أسرع وأوسع. ساكت = بيسبح
                val f = if (still || !moving) 0f else sin(clock * (4f + 8f * b.live) + i * 0.9f) * (0.12f + 0.75f * b.live)
                val bob = if (still || !moving) 0f else sin(clock * 1.7f + i * 0.6f) * 1.6.dp.toPx()
                bird(path, cx + (if (gone) (col - 3.5f) * 9.dp.toPx() * (1 - p) else 0f), cy + bob - (if (gone) 46.dp.toPx() * (1 - p) else -14.dp.toPx() * (1 - p)),
                    full * (0.5f + 0.5f * b.size), f, if (b.ok) b.color else Lost, p)
            }
        }
    }
}

private fun DrawScope.bird(path: Path, cx: Float, cy: Float, w: Float, flap: Float, color: Color, alpha: Float, hollow: Float = 0f) {
    if (alpha < 0.02f) return
    val u = w / 24f
    drawPath(birdPath(path, cx - w / 2, cy - 7f * u, u, flap), color, alpha = alpha.coerceIn(0f, 1f), style = if (hollow > 0) Stroke(hollow, join = StrokeJoin.Round) else Fill)
}

/** اللوح الغامق للسرب: السرعة، والعدد، والطيور. [moving] = فيه تنزيل دلوقتي ([usual] = الرقم اللي يبان وهو ساكت) */
@Composable
fun SwarmBoard(t: TeamView, s: SwarmView, moving: Boolean, usual: Double) {
    val top = maxOf(t.lanes.maxOfOrNull { it.rated } ?: 0.0, 1.0)
    val live = maxOf(t.lanes.maxOfOrNull { it.mbps } ?: 0.0, 1.0)
    // الأسرع في الراس
    val birds = t.lanes.sortedByDescending { it.rated }.map { Bird((it.rated / top).toFloat().coerceIn(0.15f, 1f), if (moving) (it.mbps / live).toFloat().coerceIn(0f, 1f) else 0f, WayFamily.of(it.way).look().glow, it.ok) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Night).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Column {
                Text(if (moving) "السرب يعمل الآن" else "السرب متصل · آخر سرعة مقيسة", fontSize = 14.sp, lineHeight = 20.sp, color = SigLimeDim)
                Text(buildAnnotatedString {
                    append(f1(if (moving) s.mbps else usual))
                    withStyle(SpanStyle(fontFamily = MonoFont, fontSize = 15.sp, fontWeight = FontWeight.Bold)) { append(" Mbps") }
                }, style = big(56).copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Right), color = NightText, maxLines = 1, modifier = Modifier.fillMaxWidth())
            }
            Text("${t.lanes.count { it.ok }} من ${SwarmBrain.word(maxOf(s.have, t.lanes.size))}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Gold, modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 10.dp))
        }
        Flock(birds, s.trying, label = "السرب: ${SwarmBrain.word(t.lanes.size)} تعمل معاً" + if (s.trying > 0) "، ويجرّب ${SwarmBrain.more(s.trying - s.size)}" else "")
        Text("كل طائر عنوان: الأكبر أسرع، والأنشط ينزّل أكثر.", fontSize = 13.sp, lineHeight = 18.sp, color = SigLimeDim)
    }
}

/** الجملة اللي تحت اللوح، وتنبيه لو برنامج الخادم أقدم */
@Composable
fun SwarmSay(s: SwarmView) {
    Text(if (s.building && s.trying == 0 && s.steps.isEmpty()) "يقيس سرعة أسرع أربعة عناوين أولاً." else s.text(), fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold,
        color = if (s.warn) CamoRust else SigLime, modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).semantics { liveRegion = LiveRegionMode.Polite })
    if (s.oldServer == true) Text("برنامج خادمك أقدم من التطبيق. حدّثه مرة واحدة ليبقى التنزيل سريعاً وقت الازدحام.", fontSize = 13.sp, lineHeight = 19.sp, color = BrandWarn)
}

/** «كيف كبر السرب»: كل خطوة وسرعتها، واللي مانفعتش مفرّغة */
@Composable
fun SwarmSteps(steps: List<SwarmBrain.Step>) {
    if (steps.isEmpty()) return
    val shape = RoundedCornerShape(18.dp); val still = reducedMotion()
    val top = steps.maxOf { it.mbps }.coerceAtLeast(0.1) * 1.05
    Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).border(1.dp, SigLine, shape).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("كيف كبر السرب", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("Mbps", fontSize = 12.sp, color = SigMuted)
        }
        steps.forEach { x -> key(x.n) {
            var shown by remember { mutableStateOf(still) }; LaunchedEffect(Unit) { shown = true }
            val w by animateFloatAsState(if (shown) (x.mbps / top).toFloat().coerceIn(0.03f, 1f) else 0f, if (still) snap() else tween(700, easing = FastOutSlowInEasing), label = "step")
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(SwarmBrain.word(x.n), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.widthIn(min = 78.dp))
                    Box(Modifier.weight(1f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(SigSurface2)) {
                        Box(Modifier.fillMaxWidth(w).fillMaxHeight().clip(RoundedCornerShape(7.dp)).then(if (x.ok) Modifier.background(SigLime) else Modifier.border(2.dp, CamoRust, RoundedCornerShape(7.dp))))
                    }
                    Text(f1(x.mbps), style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Left, modifier = Modifier.widthIn(min = 38.dp))
                }
                if (!x.ok) Text("لم تفد، فخرجت من السرب", fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = CamoRust, modifier = Modifier.padding(start = 88.dp))
            }
        } }
    }
}

/** عناوين السرب بسرعتها: مقفولة لحد ما المستخدم يفتحها، عشان 24 سطر مايزحموش الشاشة */
@Composable
fun SwarmLanes(t: TeamView, moving: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) {
        val shape = RoundedCornerShape(18.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).border(1.dp, SigLine, shape).padding(horizontal = 16.dp, vertical = 10.dp)) {
            t.lanes.sortedByDescending { if (moving) it.mbps else it.rated }.forEach { r -> key(r.way.id) {
                Row(Modifier.fillMaxWidth().heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KindChip(r.way.family, WayFamily.of(r.way))
                    SiteText(wayName(r.way), 13, SigText, Modifier.weight(1f))
                    Text(f1(if (moving) r.mbps else r.rated), style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (r.ok) SigText else CamoRust)
                }
            } }
        }
    }
    TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (open) "أخفِ العناوين" else "اعرض عناوين السرب (${t.lanes.size})") }
}
