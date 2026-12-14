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
        text.uppercase(), style = MonoStyle, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp,
        color = color,
        modifier = Modifier.border(1.dp, color, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** عنوان قسم صغير بخط تقني */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MonoStyle, fontSize = 11.sp, letterSpacing = 1.2.sp, color = SigMuted, modifier = modifier)
}

/** رقم كبير وتحته وصفه */
@Composable
fun StatBox(value: String, label: String, modifier: Modifier = Modifier, small: Boolean = false) {
    SigCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = if (small) 8.dp else 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(value, style = MonoStyle, fontWeight = FontWeight.Bold, fontSize = if (small) 15.sp else 18.sp, color = SigText)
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
@Composable
fun SigNavBar(items: List<Triple<String, String, ImageVector>>, selected: String?, onClick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(SigBg)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(SigLine))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp)) {
            items.forEach { (route, label, icon) ->
                val on = route == selected
                val col by animateColorAsState(if (on) SigLime else SigMuted, label = "nav")
                val bar by animateDpAsState(if (on) 28.dp else 0.dp, label = "bar")
                Column(
                    Modifier.weight(1f).heightIn(min = 60.dp).clickable { onClick(route) },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.width(bar).height(2.dp).background(SigLime))
                    Spacer(Modifier.height(8.dp))
                    Icon(icon, label, tint = col)
                    Spacer(Modifier.height(3.dp))
                    Text(label, fontSize = 12.sp, color = col)
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}
