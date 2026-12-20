package com.redteam.snitunnel.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.delay

/*
 * مكوّنات هوية Signal المشتركة بين الشاشات.
 * الحركة: العناصر بتطلع ورا بعض (riseIn)، الرادار بيلف وقت الصيد بس، وكله بيقف مع «تقليل الحركة».
 */

/** العنصر بيظهر بطلوع خفيف؛ [index] بيأخّره شوية عشان القايمة تطلع ورا بعض */
fun Modifier.riseIn(index: Int = 0): Modifier = composed {
    val still = reducedMotion()
    val p = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!still) {
            delay((index.coerceAtMost(10) * 45L))
            p.animateTo(1f, tween(420, easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)))
        }
    }
    val dy = with(LocalDensity.current) { 10.dp.toPx() }
    graphicsLayer { alpha = p.value; translationY = (1f - p.value) * dy }
}

/** كارت Signal: سطح غامق + حدود رفيعة + زوايا 6 */
@Composable
fun SigCard(
    modifier: Modifier = Modifier,
    border: Color = SigLine,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(6.dp)
    val m = modifier.then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier)
    Surface(shape = shape, color = SigSurface, border = BorderStroke(1.dp, border), modifier = m) {
        Column(content = content)
    }
}

/** اسم نوع الطريقة بخط تقني جوه برواز صغير (XHTTP / HY2 / AWG…) */
@Composable
fun ProtoTag(text: String, active: Boolean = false, color: Color = if (active) SigLime else SigMuted) {
    Text(
        text.uppercase(), style = mono(text), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp,
        color = color,
        modifier = Modifier.border(1.dp, color, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** عنوان قسم صغير بخط تقني */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = mono(text), fontSize = 11.sp, letterSpacing = if (text.any { it.code in 0x600..0x6FF }) 0.sp else 1.2.sp,
        color = SigMuted, modifier = modifier)
}

/** رقم كبير وتحته وصفه */
@Composable
fun StatBox(value: String, label: String, modifier: Modifier = Modifier, small: Boolean = false) {
    SigCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = if (small) 8.dp else 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            // الرقم والوحدة دايماً من الشمال لليمين («24.4 KB» مش «KB 24.4»)
            Text(value, style = MonoStyle.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                fontWeight = FontWeight.Bold, fontSize = if (small) 15.sp else 18.sp, color = SigText, maxLines = 1)
            Text(label, fontSize = 11.sp, color = SigMuted, maxLines = 1)
        }
    }
}

/** رادار: دواير + مسح بيلف + نقط بتنور (وقت الصيد) */
@Composable
fun Radar(size: Dp, running: Boolean, modifier: Modifier = Modifier, rings: Int = 2) {
    val still = reducedMotion()
    val t = rememberInfiniteTransition(label = "radar")
    val angle by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "a")
    val blip by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "b")
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        val c = center
        for (i in 1..rings) drawCircle(SigLine, r * i / rings, c, style = Stroke(1.dp.toPx()))
        if (running) {
            val a = if (still) 0f else angle
            rotate(a, c) {
                drawCircle(
                    Brush.sweepGradient(0f to SigLime.copy(alpha = 0.5f), 0.25f to Color.Transparent, 1f to Color.Transparent, center = c),
                    r, c
                )
            }
            val on = still || blip in 0.1f..0.5f
            if (on) {
                drawCircle(SigLime, 3.dp.toPx(), Offset(c.x + r * 0.55f, c.y - r * 0.6f))
                drawCircle(SigLime, 2.5.dp.toPx(), Offset(c.x - r * 0.7f, c.y + r * 0.35f))
            }
        }
    }
}

/** 2.95: قوس برتقالي بيلف حوالين زرار الاتصال وهو بيتصل (تصميم علي: «زر الاتصال والصيّاد شغّال») */
@Composable
fun ConnectingArc(size: Dp, modifier: Modifier = Modifier) {
    val still = reducedMotion()
    val t = rememberInfiniteTransition(label = "connecting")
    val angle by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "c")
    Canvas(modifier.size(size)) {
        val w = 5.dp.toPx()
        val inset = w / 2 + 6.dp.toPx()
        val tl = Offset(inset, inset)
        val box = androidx.compose.ui.geometry.Size(this.size.width - inset * 2, this.size.height - inset * 2)
        drawArc(SigConnect.copy(alpha = 0.18f), 0f, 360f, false, tl, box, style = Stroke(w))
        drawArc(SigConnect, (if (still) 0f else angle) - 90f, 92f, false, tl, box,
            style = Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
    }
}

/** 2.95: حلقة حمرا بتتملي مع الضغط المطوّل وهو بيتصل (إلغاء الاتصال) — [progress] من 0 لـ 1 */
@Composable
fun HoldRing(size: Dp, progress: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val w = 7.dp.toPx()
        val inset = w / 2 + 16.dp.toPx()
        val tl = Offset(inset, inset)
        val box = androidx.compose.ui.geometry.Size(this.size.width - inset * 2, this.size.height - inset * 2)
        drawArc(BrandError, -90f, 360f * progress.coerceIn(0f, 1f), false, tl, box,
            style = Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
    }
}

/** برواز متقطّع بيلف ببطء (حوالين زرار الاتصال وهو متصل) */
@Composable
fun DashedOrbit(size: Dp, modifier: Modifier = Modifier) {
    val still = reducedMotion()
    val t = rememberInfiniteTransition(label = "orbit")
    val angle by t.animateFloat(0f, 360f, infiniteRepeatable(tween(12000, easing = LinearEasing)), label = "o")
    Canvas(modifier.size(size)) {
        rotate(if (still) 0f else angle) {
            drawCircle(SigLime, this.size.minDimension / 2 - 1.dp.toPx(),
                style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
        }
    }
}

/** شريط التنقل التحتاني: خط أخضر فوق التاب المفتوح */
/** أيقونات الشريط السفلي — مرسومة بخط رفيع بنفس روح أيقونة التطبيق */
enum class NavGlyph { RADAR, SERVERS, TOOLS }

data class NavItem(val route: String, val label: String, val glyph: NavGlyph)

/**
 * أيقونة مرسومة (24dp، خط 1.75dp).
 * [spin]: الرادار بيلف (وقت الاتصال) · [selected]: بيظهر شعاع المسح ثابت.
 */
@Composable
fun NavIcon(glyph: NavGlyph, color: Color, selected: Boolean, spin: Boolean = false, modifier: Modifier = Modifier) {
    val sweepA by animateFloatAsState(if (selected || spin) 1f else 0f, tween(260), label = "sw")
    val angle = if (spin && !reducedMotion()) {
        val t = rememberInfiniteTransition(label = "spin")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "a").value
    } else 0f
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val sw = Stroke(width = 1.75f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        val c = Offset(12f * u, 12f * u)
        when (glyph) {
            NavGlyph.RADAR -> {
                val r1 = 9f * u; val r2 = 4.6f * u
                if (sweepA > 0f) rotate(angle, c) {
                    drawArc(color.copy(alpha = 0.28f * sweepA), startAngle = -112f, sweepAngle = 64f, useCenter = true,
                        topLeft = Offset(c.x - r1, c.y - r1), size = androidx.compose.ui.geometry.Size(2 * r1, 2 * r1))
                }
                // الحلقة الخارجية بفتحة عند النقطة
                drawArc(color, startAngle = -26f, sweepAngle = 316f, useCenter = false,
                    topLeft = Offset(c.x - r1, c.y - r1), size = androidx.compose.ui.geometry.Size(2 * r1, 2 * r1), style = sw)
                drawCircle(color.copy(alpha = 0.55f), r2, c, style = sw)
                drawCircle(color, 1.7f * u, c)
                val ba = Math.toRadians(-48.0)
                drawCircle(color, 1.9f * u, Offset(c.x + r1 * Math.cos(ba).toFloat(), c.y + r1 * Math.sin(ba).toFloat()))
            }
            NavGlyph.SERVERS -> {
                val rr = androidx.compose.ui.geometry.CornerRadius(2.2f * u)
                listOf(4f, 13.5f).forEach { y ->
                    drawRoundRect(color, Offset(3.5f * u, y * u), androidx.compose.ui.geometry.Size(17f * u, 6.5f * u), rr, style = sw)
                    drawCircle(color, 1.15f * u, Offset(7f * u, (y + 3.25f) * u))
                    drawLine(color.copy(alpha = 0.55f), Offset(11f * u, (y + 3.25f) * u), Offset(16.5f * u, (y + 3.25f) * u),
                        strokeWidth = 1.75f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            NavGlyph.TOOLS -> {
                // تلات منظّمات (سلايدرات)
                listOf(6f to 15.5f, 12f to 8f, 18f to 13f).forEach { (y, k) ->
                    drawLine(color.copy(alpha = 0.55f), Offset(3.5f * u, y * u), Offset(20.5f * u, y * u),
                        strokeWidth = 1.75f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawCircle(SigBg, 2.6f * u, Offset(k * u, y * u))
                    drawCircle(color, 2.4f * u, Offset(k * u, y * u), style = sw)
                }
            }
        }
    }
}

/**
 * الشريط السفلي (3.0 — التمويه): رملي بخط حبر فوقه، واللي مختار حبر وعريض وفوقه شريط زيتوني.
 * [connecting]: رادار «اتصال» بيلف · [connected]: نقطة زيتوني صغيرة على «اتصال».
 */
@Composable
fun SigNavBar(items: List<NavItem>, selected: String?, connecting: Boolean = false, connected: Boolean = false,
              onClick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(SigBg)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(SigText))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp)) {
            items.forEach { item ->
                val on = item.route == selected
                val col by animateColorAsState(if (on) SigText else SigMuted, tween(220), label = "nav")
                val bar by animateDpAsState(if (on) 28.dp else 0.dp, tween(260), label = "bar")
                val scale by animateFloatAsState(if (on) 1.06f else 1f, spring(dampingRatio = 0.55f), label = "sc")
                Column(
                    Modifier.weight(1f).heightIn(min = 62.dp)
                        .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null) { onClick(item.route) },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.width(bar).height(3.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp)).background(SigLime))
                    Spacer(Modifier.height(8.dp))
                    Box {
                        NavIcon(item.glyph, col, selected = on, spin = item.glyph == NavGlyph.RADAR && connecting,
                            modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale })
                        if (item.glyph == NavGlyph.RADAR && connected && !connecting)
                            Box(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp).size(7.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape).background(SigBg).padding(1.5.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape).background(SigLime))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(item.label, style = com.redteam.snitunnel.ui.theme.mono(item.label), fontSize = 13.sp,
                        fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal,
                        letterSpacing = if (com.redteam.snitunnel.ui.theme.hasArabic(item.label)) 0.sp else 0.4.sp, color = col)
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}
