package com.redteam.snitunnel.ui.theme

import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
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
 * هوية «التمويه» (3.0 — المرحلة 1): ورق رملي فاتح + زيتوني + حبر غامق، ونقطة حمرا للتحذير.
 * الخطوط: Cairo للكلام، وLalezar للعناوين الكبيرة، وJetBrains Mono للأرقام والعناوين التقنية.
 * الأسماء القديمة (Sig…/Brand…) لسه مستخدمة في كل الشاشات، فبقت بتشاور على ألوان التمويه.
 * كل لون كلام اتقاس على الرملي: تباين 4.5 أو أكتر.
 */
val CamoSand = Color(0xFFE6DCC3)       // الخلفية
val CamoPaper = Color(0xFFF7F1E1)      // الكروت
val CamoPaper2 = Color(0xFFEEE5CF)     // كروت أغمق شوية / حقول
val CamoKhaki = Color(0xFFA89B6C)      // الخطوط والحدود
val CamoDivider = Color(0xFFD8CCAE)    // الحدود الهادئة بين الكروت والسطور
val CamoCream = Color(0xFFFFF8E6)      // الكتابة فوق الزيتوني
val CamoOlive = Color(0xFF4B5A2A)      // اللون الأساسي
val CamoOliveDim = Color(0xFFDDD8B3)   // خلفية الحاجة المختارة
val CamoInk = Color(0xFF2B2A1F)        // الكلام
val CamoMuted = Color(0xFF625E36)      // الكلام الثانوي
val CamoRed = Color(0xFFB23A1F)        // خطأ
val CamoAmber = Color(0xFF80550C)      // تحذير
val CamoRust = Color(0xFFA3501A)       // جارٍ الاتصال

/** ألوان الأدوات والبروتوكولات: هادية وواضحة على الرملي (بدل ألوان النيون بتاعة الخلفية السودا) */
object Tone {
    // 2.99.34: كل الألوان من الطبيعة (طحلب، ورق، لحاء، طين) — مفيش أزرق/بنفسجي/وردي صناعي
    val Olive = CamoOlive
    val Green = Color(0xFF3E6B2E)     // ورق أخضر
    val Teal = Color(0xFF3F6B5A)      // طحلب
    val Sea = Color(0xFF45665F)       // أخضر رمادي
    val Blue = Color(0xFF4E6468)      // حجر مبلول
    val Sky = Color(0xFF66746A)       // أشنة
    val Plum = Color(0xFF6B4F35)      // لحاء
    val Magenta = Color(0xFF7A4A2C)   // طين
    val Rose = Color(0xFF8C4A33)      // طوب
    val Rust = CamoRust
    val Amber = CamoAmber
    val Red = CamoRed
    val Slate = Color(0xFF5C5F55)
}

val SigBg = CamoSand
val SigSurface = CamoPaper
val SigSurface2 = CamoPaper2
val SigLine = CamoKhaki
val SigDivider = CamoDivider
val SigText = CamoInk
val SigMuted = CamoMuted
val SigLime = CamoOlive
val SigLimeDim = CamoOliveDim
val SigOnLime = CamoCream

val BrandPrimary = SigLime
val BrandPrimaryDim = SigLimeDim
val BrandBg = SigBg
val BrandSurface = SigSurface
val BrandSurfaceHigh = SigSurface2
val BrandError = CamoRed
val BrandWarn = CamoAmber
/** 2.95: «جارٍ الاتصال» — لون مختلف عن الأساسي */
val SigConnect = CamoRust
val BrandSuccess = SigLime

/** الكلام: Cairo */
val CairoFont = FontFamily(
    Font(R.font.cairo_regular, FontWeight.Normal),
    Font(R.font.cairo_semibold, FontWeight.Medium),
    Font(R.font.cairo_semibold, FontWeight.SemiBold),
    Font(R.font.cairo_bold, FontWeight.Bold)
)
/** العناوين الكبيرة: Lalezar (وزن واحد، هو أصلاً تقيل) */
val TitleFont = FontFamily(Font(R.font.lalezar, FontWeight.Normal))
val MonoFont = FontFamily(
    Font(R.font.jetbrains_mono_medium, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
)

private val SniTunnelColors = lightColorScheme(
    primary = SigLime,
    onPrimary = SigOnLime,
    primaryContainer = SigLimeDim,
    onPrimaryContainer = SigLime,
    secondary = BrandWarn,
    onSecondary = SigOnLime,
    secondaryContainer = SigLimeDim,
    onSecondaryContainer = SigLime,
    tertiary = SigLime,
    // الخلفية شفافة: الرملي بيترسم ورا كل الشاشات (Modifier.camoBackground في الجذر)
    background = Color.Transparent,
    onBackground = SigText,
    surface = SigSurface,
    onSurface = SigText,
    surfaceVariant = SigSurface2,
    onSurfaceVariant = SigMuted,
    surfaceTint = Color.Transparent,
    surfaceBright = SigSurface,
    surfaceDim = SigBg,
    surfaceContainerLowest = SigBg,
    surfaceContainerLow = SigSurface,
    surfaceContainer = SigSurface,
    surfaceContainerHigh = SigSurface2,
    surfaceContainerHighest = CamoOliveDim,
    inverseSurface = SigText,
    inverseOnSurface = SigBg,
    error = BrandError,
    onError = SigOnLime,
    outline = SigLine,
    outlineVariant = SigDivider,
    scrim = Color(0x992B2A1F)
)

private fun TextStyle.r() = copy(fontFamily = CairoFont)
private fun TextStyle.t() = copy(fontFamily = TitleFont, fontWeight = FontWeight.Normal)

private val SniTunnelTypography = Typography().let { b ->
    Typography(
        displayLarge = b.displayLarge.t(), displayMedium = b.displayMedium.t(), displaySmall = b.displaySmall.t(),
        headlineLarge = b.headlineLarge.r().copy(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 36.sp),
        headlineMedium = b.headlineMedium.r().copy(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 34.sp),
        headlineSmall = b.headlineSmall.r().copy(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 32.sp),
        titleLarge = TextStyle(fontFamily = CairoFont, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 34.sp),
        titleMedium = TextStyle(fontFamily = CairoFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 26.sp),
        titleSmall = b.titleSmall.r().copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 23.sp),
        bodyLarge = b.bodyLarge.r().copy(fontSize = 16.sp, lineHeight = 24.sp), bodyMedium = b.bodyMedium.r().copy(fontSize = 15.sp, lineHeight = 22.sp), bodySmall = b.bodySmall.r().copy(fontSize = 13.sp, lineHeight = 19.sp),
        labelLarge = b.labelLarge.r().copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 21.sp), labelMedium = b.labelMedium.r().copy(fontSize = 13.sp, lineHeight = 19.sp),
        labelSmall = TextStyle(fontFamily = MonoFont, fontWeight = FontWeight.Medium, fontSize = 13.sp, letterSpacing = 0.sp)
    )
}

/** نص تقني: أرقام وعناوين ومنافذ */
val MonoStyle = TextStyle(fontFamily = MonoFont, fontWeight = FontWeight.Medium)

fun hasArabic(s: CharSequence) = s.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }

/**
 * خط Mono للأرقام والعناوين بس — لو النص فيه عربي بيرجع Cairo،
 * لأن خط Mono مافيهوش حروف عربي فبتتفكك وبتتقلب (مشكلة 14).
 */
fun mono(text: CharSequence): TextStyle =
    if (hasArabic(text)) TextStyle(fontFamily = CairoFont, fontWeight = FontWeight.Medium) else MonoStyle

private val SniTunnelShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun SniTunnelTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SniTunnelColors, typography = SniTunnelTypography, shapes = SniTunnelShapes, content = content)
}

/** خلفية التمويه: رملي سادة (المشاهد المرسومة بتيجي في المراحل الجاية) */
fun Modifier.camoBackground(): Modifier = drawBehind { drawRect(SigBg) }

/** المستخدم قافل الأنيميشن من إعدادات الموبايل؟ */
@Composable
fun reducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}
