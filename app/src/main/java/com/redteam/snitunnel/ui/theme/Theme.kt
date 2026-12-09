package com.redteam.snitunnel.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// هوية بصرية موحّدة مع أيقونة التطبيق: بنفسجي-نيلي غامق
val BrandPrimary = Color(0xFFA78BFA)
val BrandPrimaryDim = Color(0xFF7C5CDB)
val BrandBg = Color(0xFF0F0E1A)
val BrandSurface = Color(0xFF1A1830)
val BrandSurfaceHigh = Color(0xFF242044)
val BrandError = Color(0xFFFF6B6B)
val BrandWarn = Color(0xFFFFC857)
val BrandSuccess = Color(0xFF4ADE80)

private val SniTunnelColors = darkColorScheme(
    primary = BrandPrimary,
    onPrimary = Color(0xFF1E1B4B),
    primaryContainer = BrandPrimaryDim,
    onPrimaryContainer = Color.White,
    secondary = BrandWarn,
    background = BrandBg,
    onBackground = Color(0xFFEDEBF7),
    surface = BrandSurface,
    onSurface = Color(0xFFEDEBF7),
    surfaceVariant = BrandSurfaceHigh,
    onSurfaceVariant = Color(0xFFC9C5DD),
    error = BrandError,
    outline = Color(0xFF4A4568)
)

private val SniTunnelTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelSmall = TextStyle(fontSize = 11.sp)
)

@Composable
fun SniTunnelTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SniTunnelColors, typography = SniTunnelTypography, content = content)
}
