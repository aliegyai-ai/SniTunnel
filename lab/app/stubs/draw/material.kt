package androidx.compose.material3
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
// أسماء موجودة في Material 1.2 (التطبيق) ومش في نسخة الرسم 1.5.12
@Composable fun LinearProgressIndicator(progress: () -> Float, modifier: Modifier = Modifier, color: Color, trackColor: Color) = LinearProgressIndicator(progress(), modifier, color, trackColor)
@Composable fun HorizontalDivider(modifier: Modifier = Modifier, thickness: Dp = DividerDefaults.Thickness, color: Color = DividerDefaults.color) = Divider(modifier, thickness, color)
