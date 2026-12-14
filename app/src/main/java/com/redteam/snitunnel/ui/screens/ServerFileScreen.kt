package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.BorderStroke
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerFileScreen(
    serverKey: String,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit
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
        TopAppBar(
            title = { Text(group?.name ?: "Server", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                val list = group?.profiles.orEmpty()
                TextButton(enabled = list.isNotEmpty() && testing.isEmpty(), onClick = { test(list) }) {
                    Icon(Icons.Filled.NetworkCheck, null); Spacer(Modifier.width(6.dp)); Text("Test")
                }
            }
        )
    }) { pad ->
        if (group == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { Hint("هذا السيرفر لم يعد موجوداً.") }
            return@Scaffold
        }
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HunterCard(serverKey, group.profiles)

            // ---- الرأس ----
            val c = group.cred
            if (c != null) {
                SectionCard("Server", Icons.Filled.Dns) {
                    InfoLine("Domain", c.domain.ifBlank { "—" })
                    InfoLine("IP", c.serverIp.ifBlank { "—" })
                    InfoLine("SSH user", c.sshUser.ifBlank { "—" })
                    val card = remember(c) { ServerCard.of(c) }
                    InfoLine("Server card", card?.features()?.joinToString(" · ") ?: "غير موجودة")
                    OutlinedButton(onClick = { onOpen("credentials") }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Edit, null); Spacer(Modifier.width(6.dp)); Text("Edit server data")
                    }
                }
            } else {
                Hint("طرق اتصال لا ترتبط بسيرفر محفوظ. أضف بيانات السيرفر من Settings ← Server Profiles لتنتقل إلى ملفه.")
            }

            // ---- طرق الاتصال ----
            SectionCard("Connection methods", Icons.Filled.Lan, subtitle = "${group.profiles.size}") {
                if (group.profiles.isEmpty()) {
                    Hint("لا توجد طرق اتصال بعد. شغّل Auto Setup لإنشائها من بطاقة السيرفر، أو أضف طريقة يدوياً.")
                }
                group.profiles.forEach { p ->
                    MethodRow(p, active = p.id == activeId, testing = p.id in testing, result = results[p.id],
                        onSelect = { store.setActive(p.id) }, onEdit = { onEdit(p.id) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onAdd, modifier = Modifier.weight(1f)) { Text("Add method") }
                    OutlinedButton(onClick = { onOpen("lab/auto") }, modifier = Modifier.weight(1f)) { Text("Auto Setup") }
                }
            }

            // ---- السيرفر نفسه ----
            if (c != null) {
                SectionCard("Server Panel", Icons.Filled.Terminal) {
                    Hint("حالة الخدمات وسجلاتها، وجلب بطاقة السيرفر (Fetch Server Card).")
                    Button(onClick = { onOpen("lab/panel") }, modifier = Modifier.fillMaxWidth()) { Text("Open Server Panel") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        Text(value, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MethodRow(
    p: ServerProfile, active: Boolean, testing: Boolean, result: com.redteam.snitunnel.net.TestResult?,
    onSelect: () -> Unit, onEdit: () -> Unit
) {
    val st = p.protocol.style()
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = if (active) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onSelect)
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(CircleShape).background(st.color.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Icon(st.icon, null, tint = st.color, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name + if (active) "  ✓" else "", fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${st.short} · ${p.displayAddress()}", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    testing -> Text("Testing…", fontSize = 11.sp)
                    result?.ok == true -> Text("Online · ${result.totalMs} ms", fontSize = 11.sp, color = BrandSuccess)
                    result != null -> Text("Failed", fontSize = 11.sp, color = BrandError)
                }
            }
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit") }
        }
    }
}


/** كارت الصيّاد: «دوّر لحد ما يشتغل» */
@Composable
private fun HunterCard(serverKey: String, methods: List<ServerProfile>) {
    val ctx = LocalContext.current
    val st by com.redteam.snitunnel.net.ConnectionHunter.state.collectAsStateWithLifecycle()
    val mine = st.serverKey == serverKey
    val running = mine && st.running
    val eligible = methods.count { com.redteam.snitunnel.net.ConnectionHunter.eligible(it) }
    SectionCard("Hunter", Icons.Filled.TravelExplore, subtitle = "دوّر لحد ما يشتغل") {
        if (eligible == 0) {
            Hint("الصيّاد يحتاج طريقة واحدة على الأقل (VLESS أو Trojan أو VMess أو Hysteria2 أو AmneziaWG أو DNSTT أو GooseRelay) — شغّل Auto Setup أولاً.")
            return@SectionCard
        }
        Hint("يجرّب طرق السيرفر ($eligible) بعناوين Cloudflare وبورتاتها، وأسماء Hysteria2 وAmneziaWG، ثم DNSTT وGooseRelay كحل أخير — حتى تفتح صفحة حقيقية من داخل النفق. يحفظ التركيبة لهذه الشبكة ويتصل بها. حد الاستهلاك 50 ميجا.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) {
                Button(onClick = { com.redteam.snitunnel.net.ConnectionHunter.stop() }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onError)
                    Spacer(Modifier.width(8.dp)); Text("Stop")
                }
            } else if (mine && st.budgetHit) {
                Button(onClick = { com.redteam.snitunnel.net.ConnectionHunter.start(ctx, serverKey) }, modifier = Modifier.weight(1f)) {
                    Text("Continue (+50 MB)")
                }
            } else {
                Button(onClick = { com.redteam.snitunnel.net.ConnectionHunter.start(ctx, serverKey) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.TravelExplore, null); Spacer(Modifier.width(6.dp)); Text("Start hunting")
                }
            }
        }
        if (mine) {
            if (st.status.isNotBlank()) Text(st.status, fontSize = 13.sp,
                color = if (st.winner != null) BrandSuccess else MaterialTheme.colorScheme.onSurface)
            if (st.net.isNotBlank()) Text("${st.net} · جولة ${st.round} · ${st.tried} تجربة · البورت ${st.passed1} · المصافحة ${st.passed2} · ~${"%.1f".format(st.bytes / 1048576.0)} ميجا",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            st.error?.let { Hint(it, error = true) }
            st.recent.forEach { a ->
                Text("${if (a.ok) "✓" else "✗"} [${a.stage}] ${a.label}${if (a.note.isNotBlank()) " — " + a.note else ""}",
                    fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (a.ok) BrandSuccess else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (st.winner != null) Hint("اتحفظت كطريقة «⚡ Hunter» وبقت النشطة. لو إذن الـ VPN متاخد قبل كده، الاتصال بيبدأ لوحده — وإلا اضغط الاتصال من Connect.")
        }
    }
}
