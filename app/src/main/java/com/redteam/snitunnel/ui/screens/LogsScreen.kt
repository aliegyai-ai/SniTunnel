package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Analytics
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
            TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                title = { Text("Logs") },
                navigationIcon = { onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.Filled.ArrowBack, null) } } },
                actions = {
                    TextButton(onClick = onOpenDiagnostics) {
                        Icon(androidx.compose.material.icons.Icons.Filled.Analytics, null)
                        Spacer(Modifier.width(6.dp)); Text("Diagnostics")
                    }
                }
            )
        }
    ) { pad ->
        Box(Modifier.padding(pad).padding(12.dp)) { LogPanel(startExpanded = true, showTitle = false) }
    }
}
