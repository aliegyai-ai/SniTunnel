package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.redteam.snitunnel.LogPanel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(onBack: (() -> Unit)? = null, onOpenDiagnostics: () -> Unit = {}) {
    Scaffold(
        topBar = {
            com.redteam.snitunnel.ui.components.CamoBand("السجلات", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), close = false, compact = true, actions = { IconButton(onClick = onOpenDiagnostics) { Icon(androidx.compose.material.icons.Icons.Outlined.Analytics, "التشخيص") } })
        }
    ) { pad ->
        Box(Modifier.padding(pad).padding(12.dp).fillMaxSize()) { LogPanel(startExpanded = true, showTitle = false) }
    }
}
