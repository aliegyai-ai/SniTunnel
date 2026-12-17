package com.redteam.snitunnel.ui.theme

import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.R

/*
 * هوية «Signal» (3.0): أسود دافي + أخضر ليموني + شبكة خطوط رفيعة، وخط Readex Pro للعربي،
 * وJetBrains Mono للأرقام والعناوين والأسماء التقنية. الأخضر للحاجات المهمة بس:
 * الطريقة النشطة، والزرار الأساسي، والتاب المفتوح.
 */
val SigBg = Color(0xFF0B0C0A)
val SigSurface = Color(0xFF16180F)
val SigSurface2 = Color(0xFF1E2115)
val SigLine = Color(0xFF2C3020)
val SigText = Color(0xFFF1F5E8)
val SigMuted = Color(0xFFA9B191)
val SigLime = Color(0xFFC6F432)
val SigLimeDim = Color(0xFF2E3A10)
val SigOnLime = Color(0xFF0B0C0A)

// الأسماء القديمة لسه مستخدمة في الشاشات — بقت بتشاور على ألوان Signal
val BrandPrimary = SigLime
val BrandPrimaryDim = SigLimeDim
val BrandBg = SigBg
val BrandSurface = SigSurface
val BrandSurfaceHigh = SigSurface2
val BrandError = Color(0xFFFF6B5A)
val BrandWarn = Color(0xFFF4C430)
/** 2.95: «جارٍ الاتصال» (برتقالي — مختلف عن رادار الصيّاد الأخضر ونقطته الصفرا) */
val SigConnect = Color(0xFFFF9F45)
val BrandSuccess = SigLime

val ReadexFont = FontFamily(
    Font(R.font.readex_regular, FontWeight.Normal),
    Font(R.font.readex_medium, FontWeight.Medium),
    Font(R.font.readex_medium, FontWeight.SemiBold),
    Font(R.font.readex_bold, FontWeight.Bold)
)
val MonoFont = FontFamily(
    Font(R.font.jetbrains_mono_medium, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
)

private val SniTunnelColors = darkColorScheme(
    primary = SigLime,
    onPrimary = SigOnLime,
    primaryContainer = SigLimeDim,
    onPrimaryContainer = SigLime,
    secondary = BrandWarn,
    onSecondary = SigOnLime,
    secondaryContainer = SigLimeDim,
    onSecondaryContainer = SigLime,
    tertiary = SigLime,
    // الخلفية شفافة: الشبكة بتترسم ورا كل الشاشات (Modifier.signalGrid في الجذر)
    background = Color.Transparent,
    onBackground = SigText,
    surface = SigSurface,
    onSurface = SigText,
    surfaceVariant = SigSurface2,
    onSurfaceVariant = SigMuted,
    surfaceTint = Color.Transparent,
    surfaceBright = SigSurface2,
    surfaceDim = SigBg,
    surfaceContainerLowest = SigBg,
    surfaceContainerLow = SigSurface,
    surfaceContainer = SigSurface,
    surfaceContainerHigh = SigSurface2,
    surfaceContainerHighest = Color(0xFF262A1B),
    inverseSurface = SigText,
    inverseOnSurface = SigBg,
    error = BrandError,
    onError = SigOnLime,
    outline = SigLine,
    outlineVariant = SigLine,
    scrim = Color(0xCC0B0C0A)
)

private fun TextStyle.r() = copy(fontFamily = ReadexFont)

private val SniTunnelTypography = Typography().let { b ->
    Typography(
        displayLarge = b.displayLarge.r(), displayMedium = b.displayMedium.r(), displaySmall = b.displaySmall.r(),
        headlineLarge = b.headlineLarge.r(), headlineMedium = b.headlineMedium.r(),
        headlineSmall = TextStyle(fontFamily = ReadexFont, fontWeight = FontWeight.Bold, fontSize = 24.sp, letterSpacing = (-0.2).sp),
        titleLarge = b.titleLarge.r().copy(fontWeight = FontWeight.Bold),
        titleMedium = TextStyle(fontFamily = ReadexFont, fontWeight = FontWeight.Bold, fontSize = 15.sp),
        titleSmall = b.titleSmall.r().copy(fontWeight = FontWeight.Bold),
        bodyLarge = b.bodyLarge.r(), bodyMedium = b.bodyMedium.r().copy(fontSize = 14.sp), bodySmall = b.bodySmall.r(),
        labelLarge = b.labelLarge.r().copy(fontWeight = FontWeight.Bold), labelMedium = b.labelMedium.r(),
        labelSmall = TextStyle(fontFamily = MonoFont, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.6.sp)
    )
}

/** نص تقني: أرقام وعناوين ومنافذ */
val MonoStyle = TextStyle(fontFamily = MonoFont, fontWeight = FontWeight.Medium)

fun hasArabic(s: CharSequence) = s.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }

/**
 * خط Mono للأرقام والعناوين بس — لو النص فيه عربي بيرجع Readex،
 * لأن خط Mono مافيهوش حروف عربي فبتتفكك وبتتقلب (مشكلة 14).
 */
fun mono(text: CharSequence): TextStyle =
    if (hasArabic(text)) TextStyle(fontFamily = ReadexFont, fontWeight = FontWeight.Medium) else MonoStyle

private val SniTunnelShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(6.dp)
)

@Composable
fun SniTunnelTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SniTunnelColors, typography = SniTunnelTypography, shapes = SniTunnelShapes, content = content)
}

/** خلفية Signal: أسود + شبكة خطوط خضرا شفافة كل 24dp */
fun Modifier.signalGrid(): Modifier = drawBehind {
    drawRect(SigBg)
    val step = 24.dp.toPx()
    val c = SigLime.copy(alpha = 0.035f)
    var x = 0f
    while (x < size.width) { drawLine(c, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
    var y = 0f
    while (y < size.height) { drawLine(c, Offset(0f, y), Offset(size.width, y), 1f); y += step }
}

/** المستخدم قافل الأنيميشن من إعدادات الموبايل؟ */
@Composable
fun reducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}
