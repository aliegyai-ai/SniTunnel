package com.redteam.snitunnel.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.quick.VpnControl
import com.redteam.snitunnel.ui.components.displayAddress
import com.redteam.snitunnel.ui.components.rememberBgScope
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 2.87 (طلب علي): «تغيير» في الرئيسية بيفتح الورقة دي — خوادمي و«المجرَّبة» في تبويبين (بدل كارت «الطرق المجرَّبة»
 * اللي كان تحت كارت الطريقة). الاختيار بيخلّي الطريقة نشطة، ولو الـ VPN شغّال بيعيد الاتصال بيها.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MethodSheet(onDismiss: () -> Unit, onManage: () -> Unit, onOpenTried: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberBgScope()
    val store = remember { ProfileStore.get(ctx) }
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val activeId by store.activeId.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { TriedMethods.load(ctx) }
    val tried by TriedMethods.entries.collectAsStateWithLifecycle()
    val netKey = remember { NetworkMemory.current(ctx).first }
    val now = System.currentTimeMillis()
    // المجرَّبة: الشغّالة الأول، وبعدين اللي على الشبكة دي، وبعدين الأحدث
    val routes = remember(tried) {
        TriedMethods.routes(tried, now).sortedWith(
            compareByDescending<TriedMethods.Route> { it.live(now) }.thenByDescending { it.netKey == netKey }.thenByDescending { it.lastAt })
    }
    var tab by remember { mutableStateOf(0) }

    fun pick(id: String) {
        store.setActive(id); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx)
        onDismiss()
        if (VpnControl.isActive) scope.launch {
            VpnControl.disconnect(ctx); delay(1200)
            if (!VpnControl.connect(ctx)) Toast.makeText(ctx, "اضغط زر الاتصال لمنح إذن الشبكة الافتراضية.", Toast.LENGTH_LONG).show()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SigSurface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("اختر الطريقة", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            SegmentedTabs(listOf("خوادمي ${profiles.size}", "المجرَّبة ${routes.size}"), tab) { tab = it }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == 0) {
                    items(profiles, key = { it.id }) { p ->
                        val st = remember(p.id, netKey) { NetworkMemory.stat(ctx, p.id, netKey) }
                        PickRow(title = p.name, sub = "${p.protocol.label} · ${p.displayAddress()}", selected = p.id == activeId,
                            badge = st.takeIf { it.tried && it.ok > 0 }?.let { "تعمل هنا ${it.ok}/${it.ok + it.fail}" }) { pick(p.id) }
                    }
                    if (profiles.isEmpty()) item { Text("لا توجد خوادم بعد.", fontSize = 13.sp, color = SigMuted) }
                } else {
                    items(routes, key = { it.key }) { r ->
                        val live = r.live(now)
                        PickRow(title = r.label,
                            sub = "${r.netLabel.ifBlank { "شبكة غير معروفة" }} · " + if (live) "تعمل الآن" else "آخر نجاح ${ago(r.lastAt)}",
                            selected = false, badge = if (live) "تعمل الآن" else null) { pick(TriedMethods.prepare(ctx, r)) }
                    }
                    if (routes.isEmpty()) item { Text("لا توجد طرق مجرَّبة بعد — شغّل الصيّاد من «الطرق المجرَّبة».", fontSize = 13.sp, color = SigMuted) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onDismiss(); onManage() }, modifier = Modifier.weight(1f).heightIn(min = 46.dp)) { Text("إدارة الخوادم") }
                OutlinedButton(onClick = { onDismiss(); onOpenTried() }, modifier = Modifier.weight(1f).heightIn(min = 46.dp)) { Text("الطرق المجرَّبة") }
            }
        }
    }
}

@Composable
private fun PickRow(title: String, sub: String, selected: Boolean, badge: String?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(SigSurface).border(1.dp, if (selected) SigLime else SigLine, shape)
        .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = mono(sub), fontSize = 12.sp, color = SigMuted, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        badge?.let {
            Spacer(Modifier.width(8.dp))
            Text(it, fontSize = 12.sp, color = SigLime, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(SigLimeDim)
                .padding(horizontal = 8.dp, vertical = 3.dp))
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Filled.Check, "مختارة", tint = SigLime, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * 2.87/2.88: شكل التبويبات الموحّد في كل الصفحات (زي «اختبار السرعة»): إطار، والمختار أخضر.
 */
@Composable
fun SegmentedTabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(SigBg).border(1.dp, SigLine, shape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        titles.forEachIndexed { i, t ->
            val on = i == selected
            Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
                .background(if (on) SigLime else Color.Transparent).clickable { onSelect(i) }.padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center) {
                Text(t, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal, color = if (on) SigOnLime else SigMuted)
            }
        }
    }
}
