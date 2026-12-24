package androidx.lifecycle.compose
import androidx.compose.runtime.*
@Composable fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateWithLifecycle(): State<T> = collectAsState()
class LifecyclePauseOrDisposeEffectResult
class LifecycleResumePauseEffectScope { fun onPauseOrDispose(f: () -> Unit) = LifecyclePauseOrDisposeEffectResult() }
@Composable fun LifecycleResumeEffect(key1: Any?, effects: LifecycleResumePauseEffectScope.() -> LifecyclePauseOrDisposeEffectResult) {}
