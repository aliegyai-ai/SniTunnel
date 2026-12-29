package com.redteam.snitunnel.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.East
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.ui.theme.*

/*
 * 2.99.93 — «الحرباية حيّة» (اختيار علي بعد المعاينة، problems.md #173): كل صفحة بلونها، وفوقها شريط فيه الحرباية
 * وبقع تمويه بتتحرك، وكل قسم جنبه أيقونة ملوّنة، والكروت ليها ظل خفيف، ونقط الحالة الشغّالة بتنبض.
 * لون الصفحة بيوصل لكل حاجة جوّاها من [ProvideTint] (الأزرار والاختيارات وأيقونات الأقسام والأرقام بلون primary).
 * «تقليل الحركة» في الموبايل بيوقف البقع والنبض.
 */

/** جوه الشريط: الأيقونات بلون الرملي */
val LocalInBand = staticCompositionLocalOf { false }

/** لون الصفحة الحالية */
val LocalPageTint = staticCompositionLocalOf { Tone.Olive }

/** الصفحة كلها بلون [tint]: أي حاجة بلون primary جوّاها بتاخده */
@Composable
fun ProvideTint(tint: Color, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scheme = remember(tint, cs) {
        val soft = lerp(tint, SigBg, 0.78f)
        cs.copy(primary = tint, onPrimaryContainer = tint, primaryContainer = soft, secondaryContainer = soft, onSecondaryContainer = tint, tertiary = tint)
    }
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        CompositionLocalProvider(LocalPageTint provides tint, content = content)
    }
}

/** ظل الكروت: خفيف تحت الكارت عشان يبان إنه مرفوع عن الرملي */
fun Modifier.cardLift(shape: androidx.compose.ui.graphics.Shape = CardShape): Modifier =
    shadow(4.dp, shape, clip = false, ambientColor = SigText.copy(alpha = 0.18f), spotColor = SigText.copy(alpha = 0.28f))

/** أيقونة القسم جوه مربع بلون الصفحة الفاتح */
@Composable
fun SectionBadge(icon: ImageVector) {
    val tint = MaterialTheme.colorScheme.primary
    Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

enum class Dot { OK, WARN, BAD, OFF }

/** نقطة الحالة: الشغّال بينبض، والمقفول أحمر، والتحذير بني، واللي ماتجرّبش دايرة فاضية */
@Composable
fun StatusDot(kind: Dot, modifier: Modifier = Modifier) {
    val still = reducedMotion()
    val pulse = if (kind == Dot.OK && !still) {
        val t = rememberInfiniteTransition(label = "dot")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "pulse")
    } else null
    val c = when (kind) { Dot.OK -> SigLime; Dot.WARN -> BrandWarn; Dot.BAD -> BrandError; Dot.OFF -> SigLine }
    Canvas(modifier.size(20.dp)) {
        val r = 5.dp.toPx()
        pulse?.value?.let { p -> drawCircle(c.copy(alpha = 0.45f * (1f - p)), radius = r + 5.dp.toPx() * p) }
        if (kind == Dot.OFF) drawCircle(c, r - 1.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        else drawCircle(c, r)
    }
}

/** بقعة تمويه ناعمة حوالين [c] بنصف قطر [r] */
private fun DrawScope.blob(c: Offset, r: Float, color: Color) {
    val p = Path().apply {
        moveTo(c.x, c.y - r)
        cubicTo(c.x + r * 0.9f, c.y - r * 1.05f, c.x + r * 1.2f, c.y + r * 0.2f, c.x + r * 0.55f, c.y + r * 0.8f)
        cubicTo(c.x, c.y + r * 1.25f, c.x - r * 1.1f, c.y + r * 0.9f, c.x - r * 1.05f, c.y + r * 0.1f)
        cubicTo(c.x - r * 1f, c.y - r * 0.7f, c.x - r * 0.6f, c.y - r * 0.95f, c.x, c.y - r)
        close()
    }
    drawPath(p, color)
}

/**
 * شريط أول الصفحة: لون الصفحة وبقع تمويه بتتحرك والحرباية قاعدة على فرع في الطرف، والعنوان كبير.
 * [compact]: سطر واحد للصفحات اللي فيها قايمة طويلة (الشريط ثابت فوق).
 */
@Composable
fun CamoBand(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, close: Boolean = false,
             subtitle: String? = null, compact: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    val tint = MaterialTheme.colorScheme.primary
    val light = lerp(tint, SigBg, 0.38f); val dark = lerp(tint, SigText, 0.38f)
    val skin = remember(tint) { ChameleonSkin(light, lerp(tint, SigBg, 0.62f), dark) }
    val still = reducedMotion()
    val drift = if (!still) {
        val t = rememberInfiniteTransition(label = "band")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "drift")
    } else null
    val shape = RoundedCornerShape(if (compact) 24.dp else 28.dp)
    Box(modifier.fillMaxWidth().clip(shape).background(tint).drawBehind {
        val d = drift?.value ?: 0.5f
        val k = 14.dp.toPx()
        blob(Offset(size.width * 0.38f - k * d, size.height * 0.15f + k * 0.6f * d), size.height * 0.42f, dark.copy(alpha = 0.55f))
        blob(Offset(size.width * 0.08f + k * d, size.height * 0.95f - k * 0.5f * d), size.height * 0.45f, light.copy(alpha = 0.35f))
        blob(Offset(size.width * 0.62f + k * 0.7f * d, size.height * 1.05f), size.height * 0.32f, SigLine.copy(alpha = 0.35f))
        blob(Offset(size.width * 0.95f - k * 0.5f * d, size.height * 0.05f), size.height * 0.3f, light.copy(alpha = 0.22f))
    }) {
        // الحرباية في الطرف التاني من العنوان، بصّة ناحيته
        ChameleonIcon(skin, Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 4.dp)
            .size(if (compact) 70.dp else 104.dp, if (compact) 46.dp else 69.dp))
        val onBand = MaterialTheme.colorScheme.copy(primary = CamoPaper)
        MaterialTheme(colorScheme = onBand) { CompositionLocalProvider(LocalContentColor provides SigBg, LocalInBand provides true) {
            if (compact) Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 4.dp, end = 76.dp), verticalAlignment = Alignment.CenterVertically) {
                onBack?.let { BackButton(close, it) }
                Text(title, style = MaterialTheme.typography.titleLarge, color = CamoPaper, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = if (onBack == null) 12.dp else 0.dp))
                actions()
            } else Column(Modifier.fillMaxWidth().heightIn(min = 150.dp).padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    onBack?.let { BackButton(close, it) }
                    Spacer(Modifier.weight(1f))
                    actions()
                }
                Column(Modifier.padding(start = 12.dp, end = 110.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, fontFamily = TitleFont, fontSize = 30.sp, lineHeight = 37.sp, color = CamoPaper)
                    subtitle?.let { Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = SigBg) }
                }
            }
        } }
    }
}

@Composable
private fun BackButton(close: Boolean, onClick: () -> Unit) =
    IconButton(onClick = onClick) {
        if (close) Icon(Icons.Outlined.Close, "إغلاق") else Icon(Icons.Outlined.East, "رجوع")
    }
