@file:Suppress("INVISIBLE_MEMBER")
package androidx.compose.ui.platform
import androidx.compose.runtime.staticCompositionLocalOf
val LocalContext = staticCompositionLocalOf<android.content.Context> { error("ctx") }
class FakeView { var keepScreenOn = false; fun performHapticFeedback(i: Int) = true; val context: android.content.Context get() = error("v") }
val LocalView = staticCompositionLocalOf { FakeView() }
