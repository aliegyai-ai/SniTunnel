package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.font.FontWeight
import com.redteam.snitunnel.ui.theme.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerCard
import com.redteam.snitunnel.profile.ServerGroups
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch

/**
 * ملف السيرفر: كل حاجة تخص سيرفر حقيقي واحد في مكان واحد —
 * بياناته، وطرق الاتصال التابعة له، ولوحته، وبطاقته.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ServerFileScreen(
    serverKey: String,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
    onHunt: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    val results by TestCache.results.collectAsStateWithLifecycle()
    var creds by remember { mutableStateOf(CredentialsRepository(ctx).loadAll()) }
    LifecycleResumeEffect(Unit) {
        creds = CredentialsRepository(ctx).loadAll()
        onPauseOrDispose { }
    }
    val group = remember(profiles, creds, serverKey) {
        ServerGroups.group(profiles, creds).firstOrNull { it.key == serverKey }
    }
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(Unit) {
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        ServerTester.appContext = ctx.applicationContext
    }

    fun test(list: List<ServerProfile>) {
        testing = testing + list.map { it.id }
        list.forEach { p ->
            scope.launch {
                val r = ServerTester.test(p)
                TestCache.put(p.id, r)
                testing = testing - p.id
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            title = { Text(group?.name ?: "الخادم", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                val list = group?.profiles.orEmpty()
                TextButton(enabled = list.isNotEmpty() && testing.isEmpty(), onClick = { test(list) }) {
                    Icon(Icons.Filled.NetworkCheck, null); Spacer(Modifier.width(6.dp)); Text("اختبار")
                }
            }
        )
    }) { pad ->
        if (group == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { Hint("هذا الخادم لم يعد موجوداً.") }
            return@Scaffold
        }
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 2.99.61: البحث كله في تاب «مستكشف المسارات»
            if (group.profiles.any { com.redteam.snitunnel.net.ConnectionHunter.eligible(it) })
                Button(onClick = { HuntTarget.key = serverKey; onHunt() }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).riseIn(0)) {
                    Icon(Icons.Filled.TravelExplore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("ابحث عن طرق لهذا الخادم")
                }

            // ---- بيانات السيرفر ----
            val c = group.cred
            if (c != null) {
                SigCard(Modifier.fillMaxWidth().riseIn(1)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        InfoLine("النطاق", c.domain.ifBlank { "—" })
                        InfoLine("IP", c.serverIp.ifBlank { "—" })
                        InfoLine("مستخدم SSH", c.sshUser.ifBlank { "—" })
                        val card = remember(c) { ServerCard.of(c) }
                        val feats = card?.features().orEmpty()
                        if (feats.isNotEmpty()) {
                            androidx.compose.foundation.layout.FlowRow(Modifier.padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                feats.forEach { ProtoTag(it, active = true) }
                            }
                        } else Text("لا يوجد بطاقة خادم — اجلبها من لوحة الخادم", fontSize = 13.sp, color = SigMuted,
                            modifier = Modifier.padding(vertical = 12.dp))
                        TextButton(onClick = { onOpen("credentials") }) {
                            Icon(Icons.Filled.Edit, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("تعديل بيانات الخادم")
                        }
                    }
                }
            } else {
                Hint("طرق اتصال لا ترتبط بخادم محفوظ. أضف بيانات الخادم من Settings ← Server Profiles لتنتقل إلى ملفه.")
            }

            // ---- طرق الاتصال ----
            SectionLabel("طرق الاتصال · ${group.profiles.size}", Modifier.padding(top = 6.dp))
            if (group.profiles.isEmpty()) {
                Hint("لا توجد طرق اتصال بعد. شغّل Auto Setup لإنشائها من بطاقة الخادم، أو أضف طريقة يدوياً.")
            }
            group.profiles.forEachIndexed { i, p ->
                Box(Modifier.riseIn(i + 2)) {
                    MethodRow(p, active = p.id == activeId, testing = p.id in testing, result = results[p.id],
                        onSelect = { store.setActive(p.id); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx) }, onEdit = { onEdit(p.id) })
                }
            }

            // ---- السيرفر نفسه ----
            SectionLabel("الخادم نفسه", Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (c != null) FileTile(Icons.Filled.Terminal, "لوحة الخادم", "الخدمات والسجلات وجلب البطاقة", Modifier.weight(1f)) { onOpen("lab/panel") }
                FileTile(Icons.Filled.AutoFixHigh, "الإعداد التلقائي", "يعمل الطرق من البطاقة", Modifier.weight(1f)) { onOpen("lab/auto") }
            }
            OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("إضافة طريقة يدوياً")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun FileTile(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String,
                     modifier: Modifier, onClick: () -> Unit) {
    SigCard(modifier.heightIn(min = 92.dp), onClick = onClick) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = SigLime)
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(sub, fontSize = 13.sp, color = SigMuted)
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = SigMuted, modifier = Modifier.weight(1f))
        Text(value, style = MonoStyle, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
}

@Composable
private fun MethodRow(
    p: ServerProfile, active: Boolean, testing: Boolean, result: com.redteam.snitunnel.net.TestResult?,
    onSelect: () -> Unit, onEdit: () -> Unit
) {
    SigCard(Modifier.fillMaxWidth(), border = if (active) SigLime else SigLine, onClick = onSelect) {
        Row(Modifier.padding(start = 14.dp, end = 2.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KindChip(com.redteam.snitunnel.net.MyWays.kind(p), com.redteam.snitunnel.net.WayFamily.of(p)); Spacer(Modifier.width(8.dp))
                    Text(com.redteam.snitunnel.net.MyWays.nameOf(androidx.compose.ui.platform.LocalContext.current, p), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))   // 2.99.35: كان بيعدّي فوق الـ ms
                }
                Text(com.redteam.snitunnel.net.MyWays.addr(p), style = MonoStyle, fontSize = 13.sp, color = SigMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            when {
                testing -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = SigLime)
                result?.ok == true -> Text("\u2066${result.totalMs} ms\u2069", style = MonoStyle, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = SigLime)
                result != null -> Text("✗", style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = BrandError)
            }
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "تعديل", tint = SigMuted) }
        }
    }
}

