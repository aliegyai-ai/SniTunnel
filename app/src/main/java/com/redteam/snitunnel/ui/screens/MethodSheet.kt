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
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PushPin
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
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.net.MyWay
import com.redteam.snitunnel.net.MyWays
import com.redteam.snitunnel.net.WayShelf
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.quick.VpnControl
import com.redteam.snitunnel.ui.components.WayRow
import com.redteam.snitunnel.ui.components.rememberBgScope
import com.redteam.snitunnel.ui.components.rememberKept
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 2.99.54 «ثبّت» (problems.md #110 — علي: «عاوز يكون عندي خيار أخليه يحاول يتصل على خادم معيّن مش كله تلقائي»).
 * «تلقائي» أو طريق واحد. اختيار طريق = تثبيت + اتصال بيه حالاً ([onConnect] لو مفيش اتصال شغّال — الشاشة بتاخد إذن الـ VPN).
 * 2.99.60: نفس سطور «طرقي» وألوانها (ومنها اللي مستكشف المسارات لقاها)، وطرق الشبكة الحالية الأول.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinSheet(onAll: () -> Unit, onDismiss: () -> Unit, onConnect: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberBgScope()
    val store = remember { ProfileStore.get(ctx) }
    val pinnedId by store.pinnedId.collectAsStateWithLifecycle()
    var page by rememberKept<MyWays.Page?>("Ways.page") { null }
    LaunchedEffect(Unit) { page = withContext(Dispatchers.IO) { runCatching { MyWays.load(ctx) }.getOrNull() } ?: page }
    val mine = if (page?.nets?.now?.startsWith("cell") == true) WayShelf.CELL else WayShelf.WIFI
    val rows = remember(page) {
        val pg = page ?: return@remember emptyList()
        pg.ways.sortedBy { if (it.shelf == mine) 0 else if (it.shelf == WayShelf.OFF) 2 else 1 }.distinctBy { it.key }
    }

    fun again() {
        if (!VpnControl.isActive) { onConnect(); return }
        scope.launch {
            VpnControl.disconnect(ctx); delay(1200)
            if (!VpnControl.connect(ctx)) Toast.makeText(ctx, "اضغط زر الاتصال لمنح إذن الشبكة الافتراضية.", Toast.LENGTH_LONG).show()
        }
    }
    fun pick(w: MyWay?) {
        onDismiss()
        if (w == null) { store.pin(null); return }
        val id = MyWays.pin(ctx, w)
        if (VpnStateHolder.runningId.value != id) again()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SigSurface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("بماذا يتصل التطبيق؟", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "auto") {
                    com.redteam.snitunnel.ui.components.PickLine("تلقائي", "يبدأ بطريقك، وينتقل إلى غيره إذا لم يعمل", pinnedId == null) { pick(null) }
                }
                item(key = "hint") {
                    Text("أو ثبّته على طريق واحد: يحاول عليه وحده حتى يتصل أو توقفه.", fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted, modifier = Modifier.padding(top = 4.dp))
                }
                // طرق الشبكة اللي انت عليها الأول، وكل مجموعة بعنوانها
                rows.groupBy { it.shelf }.forEach { (shelf, list) ->
                    item(key = "h_$shelf") {
                        Text(when { shelf == WayShelf.OFF -> "متوقفة"; shelf == mine -> "على شبكتك الآن"; shelf == WayShelf.WIFI -> "طرق الواي فاي"; else -> "طرق بيانات الجوال" },
                            fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(list, key = { it.key }) { w ->
                        val me = pinnedId != null && pinnedId in w.profileIds; val shape = RoundedCornerShape(14.dp)
                        WayRow(w, Modifier.clip(shape).background(SigSurface).border(if (me) 2.dp else 1.dp, if (me) SigLime else SigLine, shape), selected = me) { pick(w) }
                    }
                }
                item(key = "all") { com.redteam.snitunnel.ui.components.SigOutlinedButton(onAll, Modifier.fillMaxWidth()) { Text("كل الطرق في «طرقي»") } }
            }
        }
    }
}

/**
 * 2.87/2.88: شكل التبويبات الموحّد في كل الصفحات (زي «اختبار السرعة»): إطار، والمختار أخضر.
 */
@Composable
fun SegmentedTabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(SigBg).border(1.dp, SigLine, shape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        titles.forEachIndexed { i, t ->
            val on = i == selected
            Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) SigLime else Color.Transparent).clickable { onSelect(i) }.padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center) {
                Text(t, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = if (on) SigOnLime else SigMuted)
            }
        }
    }
}
