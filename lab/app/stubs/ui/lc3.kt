package androidx.compose.ui.platform
val LocalLifecycleOwner = androidx.compose.runtime.staticCompositionLocalOf<androidx.lifecycle.LifecycleOwner> { error("lc") }
