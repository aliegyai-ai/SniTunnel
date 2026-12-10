package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.profile.ProfileStore
import kotlinx.coroutines.launch
import com.redteam.snitunnel.ui.theme.BrandSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(onBack: () -> Unit, onAdd: () -> Unit, onEdit: (String) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    var pendingDelete by remember { mutableStateOf<com.redteam.snitunnel.profile.ServerProfile?>(null) }
    pendingDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("مسح السيرفر؟") },
            text = { Text("هيتمسح «${d.name}» نهائياً.") },
            confirmButton = { TextButton(onClick = { store.delete(d.id); pendingDelete = null }) { Text("امسح") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("إلغاء") } }
        )
    }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir; ServerTester.appContext = ctx.applicationContext }
    var results by remember { mutableStateOf<Map<String, TestResult>>(emptyMap()) }
    var testing by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("السيرفرات") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, null) } },
                actions = {
                    if (testing) {
                        CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                    } else {
                        // اختبار كل السيرفرات في نفس الوقت
                        TextButton(enabled = profiles.isNotEmpty(), onClick = {
                            testing = true
                            results = emptyMap()
                            scope.launch {
                                results = ServerTester.testAll(profiles)
                                testing = false
                            }
                        }) {
                            Icon(Icons.Filled.NetworkCheck, null, modifier = Modifier.padding(end = 4.dp))
                            Text("اختبار الكل")
                        }
                    }
                    IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, null) }
                }
            )
        }
    ) { pad ->
        if (profiles.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("مفيش سيرفرات محفوظة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onAdd) { Text("إضافة سيرفر") }
                }
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(pad).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(profiles, key = { it.id }) { p ->
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = BrandSurface)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { store.setActive(p.id) }) {
                            Icon(
                                if (p.id == activeId) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                contentDescription = "تفعيل",
                                tint = if (p.id == activeId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                p.protocol.label + if (!p.protocol.implemented) " — قريباً" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (!p.protocol.implemented) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val r = results[p.id]
                            when {
                                r != null -> Text(r.summary, style = MaterialTheme.typography.bodySmall,
                                    color = if (r.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                                    maxLines = 2)
                                testing -> Text("جاري الاختبار...", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        IconButton(onClick = { onEdit(p.id) }) { Icon(Icons.Filled.Edit, null) }
                        IconButton(onClick = {
                            if (com.redteam.snitunnel.AppSettings(ctx).confirmDelete) pendingDelete = p
                            else store.delete(p.id)
                        }) { Icon(Icons.Filled.Delete, null) }
                    }
                }
            }
        }
    }
}
