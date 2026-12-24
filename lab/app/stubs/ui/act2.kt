package androidx.activity.compose
import androidx.compose.runtime.*
import androidx.activity.result.contract.*
fun androidx.activity.ComponentActivity.setContent(content: @Composable () -> Unit) {}
class ManagedActivityResultLauncher<I, O> { fun launch(i: I) {} }
@Composable fun <I, O> rememberLauncherForActivityResult(contract: ActivityResultContract<I, O>, onResult: (O) -> Unit): ManagedActivityResultLauncher<I, O> = remember { ManagedActivityResultLauncher() }
@Composable fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {}
