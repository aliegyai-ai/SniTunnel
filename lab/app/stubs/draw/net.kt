package com.redteam.snitunnel.ui.components
class NetState(val key: String)
@androidx.compose.runtime.Composable fun rememberNetState(notify: Boolean = true) = NetState("wifi:demo")
