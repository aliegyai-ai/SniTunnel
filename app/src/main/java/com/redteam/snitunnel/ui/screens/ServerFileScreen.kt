package com.redteam.snitunnel.ui.screens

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
            Box(Modifier.riseIn(0)) {
                // 2.99.52 (طلب علي): الصيّاد قسمين — فودافون والواي فاي
                SectionCard("الصيّاد", Icons.Filled.TravelExplore) {
                    HunterSections(serverKey) { canStart -> HunterCard(serverKey, group.profiles, canStart) }
                }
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
                        } else Text("لا يوجد بطاقة خادم — اجلبها من لوحة الخادم", fontSize = 12.sp, color = SigMuted,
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
            Text(sub, fontSize = 11.sp, color = SigMuted)
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = SigMuted, modifier = Modifier.weight(1f))
        Text(value, style = MonoStyle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    HorizontalDivider(color = SigLine)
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
                Text(com.redteam.snitunnel.net.MyWays.addr(p), style = MonoStyle, fontSize = 11.sp, color = SigMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            when {
                testing -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = SigLime)
                result?.ok == true -> Text("\u2066${result.totalMs} ms\u2069", style = MonoStyle, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = SigLime)
                result != null -> Text("✗", style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = BrandError)
            }
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "تعديل", tint = SigMuted) }
        }
    }
}

/** كارت الصيّاد: «دوّر لحد ما يشتغل» — رادار، وأرقام الجولة، وشريط الاستهلاك، وسجل التجارب */
@Composable
private fun HunterCard(serverKey: String, methods: List<ServerProfile>, canStart: Boolean) {
    val ctx = LocalContext.current
    val H = com.redteam.snitunnel.net.ConnectionHunter
    val st by H.state.collectAsStateWithLifecycle()
    val mine = st.serverKey == serverKey
    val running = mine && st.running
    val eligible = methods.count { H.eligible(it) }
    val won = mine && !st.running && st.winner != null
    SigCard(Modifier.fillMaxWidth(), border = SigLime) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.redteam.snitunnel.ui.components.HunterEye(56.dp, running = running)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("الصيّاد", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(when {
                        eligible == 0 -> "محتاج طريقة واحدة على الأقل — شغّل Auto Setup"
                        mine && st.status.isNotBlank() -> st.status
                        else -> "جاهز · يجرّب $eligible طرق بعناوين ومنافذ وحيل مختلفة"
                    }, fontSize = 12.sp, color = if (won) SigLime else SigMuted, maxLines = 2)
                }
            }
            if (eligible == 0) return@Column
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatBox(if (mine && st.round > 0) "${st.round}" else "—", "جولة", Modifier.weight(1f), small = true)
                StatBox(if (mine) "${st.tried}" else "0", "تجربة", Modifier.weight(1f), small = true)
                StatBox(if (mine) "%.1f".format(st.bytes / 1048576.0) else "0.0", "ميغابايت", Modifier.weight(1f), small = true)
            }
            val frac by androidx.compose.animation.core.animateFloatAsState(
                // 2.73: الشريط = المسافة للإشعار الجاي (الصيّاد مابيقفش عند 50 ميجا)
                if (!mine) 0f else if (won) 1f else ((st.bytes % com.redteam.snitunnel.net.ConnectionHunter.BUDGET_BYTES).toFloat() /
                    com.redteam.snitunnel.net.ConnectionHunter.BUDGET_BYTES).coerceIn(0f, 1f),
                androidx.compose.animation.core.tween(800), label = "frac")
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(SigLime))
            }
            // 2.72: المرحلة 4 (النجاح الحقيقي) وملاحظة UDP
            if (mine) st.verify?.let { com.redteam.snitunnel.ui.components.VerifyBox(it) }
            if (mine && st.udpNote.isNotBlank()) Text(st.udpNote, fontSize = 11.sp, color = BrandWarn)
            if (mine && st.recent.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    st.recent.forEach { a ->
                        key(a.label + a.stage + a.ok + a.note) {
                            Row(Modifier.riseIn(0)) {
                                Text("[${a.stage}]", style = MonoStyle, fontSize = 11.sp, color = if (a.ok) SigLime else SigLine)
                                Spacer(Modifier.width(6.dp))
                                val line = "${if (a.ok) "✓" else "✗"} ${a.label}${if (a.note.isNotBlank()) " · " + a.note else ""}"
                                Text(line,
                                    style = mono(line), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    color = if (a.ok) SigLime else SigMuted)
                            }
                        }
                    }
                }
            }
            if (mine) st.error?.let { Hint(it, error = true) }
            when {
                running -> OutlinedButton(onClick = { H.stop() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    border = BorderStroke(1.dp, BrandError), colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandError)) {
                    Text("إيقاف", fontWeight = FontWeight.Bold)
                }
                mine && st.budgetHit -> Button(onClick = { H.start(ctx, serverKey) }, enabled = canStart, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("كمّل (+50 ميغابايت)", fontWeight = FontWeight.Bold)
                }
                won -> OutlinedButton(onClick = { H.start(ctx, serverKey) }, enabled = canStart, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    border = BorderStroke(1.dp, SigLime)) { Text("ابحث مجدداً", fontWeight = FontWeight.Bold) }
                else -> Button(onClick = { H.start(ctx, serverKey) }, enabled = canStart, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("ابدأ الصيد", fontWeight = FontWeight.Bold)
                }
            }
            if (won) Text("حُفظت كطريقة «⚡ Hunter» وأصبحت النشطة.", fontSize = 11.sp, color = SigMuted)
        }
    }
}
