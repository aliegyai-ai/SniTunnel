package com.redteam.snitunnel.ui.screens.lab

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.AddressBook
import com.redteam.snitunnel.net.CloudflareHunter
import com.redteam.snitunnel.net.payload.EvolveMemory
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.NetState
import com.redteam.snitunnel.ui.components.style
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch

/**
 * "الأنسب لشبكتك دلوقتي": مبني على اللي نجح فعلاً على الشبكة الحالية بس —
 * أحسن عناوين، وأحسن سيرفر/بروتوكول، وأحسن بايلود. لو الشبكة جديدة: زرار يبدأ لها من الصفر.
 */
@Composable
fun NetRecoCard(net: NetState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by AddressBook.items.collectAsState()
    val profiles by ProfileStore.get(ctx).profiles.collectAsState()
    LaunchedEffect(Unit) { AddressBook.ensure(ctx) }
    var busy by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }

    val key = net.key
    val addrs = remember(items, key) { AddressBook.ranked(ctx, key).filter { AddressBook.usable(it, key) }.take(3) }
    val best = remember(profiles, key, refresh) {
        NetworkMemory.best(ctx, profiles.map { it.id }, key)?.let { id -> profiles.firstOrNull { it.id == id } }
    }
    val payload = remember(key, refresh) {
        val m = EvolveMemory(ctx)
        (m.load(key, false) + m.load(key, true)).maxByOrNull { it.okRate }?.payload
    }
    val isNew = addrs.isEmpty() && best == null

    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = BrandSuccess); Spacer(Modifier.width(8.dp))
                Column {
                    Text("الأنسب لشبكتك دلوقتي", style = MaterialTheme.typography.titleMedium)
                    Text(net.label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (isNew) {
                Text("شبكة جديدة — مفيش تاريخ عليها لسه. اضغط \"ابدأ\" عشان أفحص الدفتر كله وأشغّل الهنتر السريع، " +
                    "وبعدها الترشيحات هتظهر هنا.", fontSize = 12.sp)
            } else {
                if (addrs.isNotEmpty()) {
                    Text("العناوين:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    addrs.forEach { e ->
                        Text("• ${e.host}  ${e.on(key)?.ms?.takeIf { it > 0 }?.let { "${it}ms" } ?: ""}",
                            fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    }
                } else Text("مفيش عنوان مأكّد على الشبكة دي — جرّب \"افحص الكل\" في الدفتر.", fontSize = 12.sp)
                best?.let { p ->
                    Text("السيرفر: ${p.name} (${p.protocol.style().short})", fontSize = 13.sp)
                }
                payload?.let {
                    Text("البايلود: ${it.replace("[crlf]", " ").take(70)}", fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (busy != null) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(busy!!, fontSize = 12.sp)
            } else Button(onClick = {
                scope.launch {
                    try {
                        val all = AddressBook.ranked(ctx, key, includeHidden = true).map { it.host }
                        if (all.isNotEmpty()) AddressBook.testAll(ctx, all) { d, t -> busy = "بفحص الدفتر $d/$t" }
                        val r = CloudflareHunter.hunt(ctx, CloudflareHunter.Mode.QUICK) { p -> busy = "الهنتر: ${p.stage} ${p.done}/${p.total}" }
                        val ok = r.hits.count { it.verdict == com.redteam.snitunnel.net.AddressProbe.Verdict.SERVER }
                        Toast.makeText(ctx, if (ok > 0) "لقيت $ok عنوان شغّال على ${net.label}" else "ولا عنوان وصل لسيرفرك على الشبكة دي",
                            Toast.LENGTH_LONG).show()
                    } finally { busy = null; refresh++ }
                }
            }) { Text(if (isNew) "ابدأ" else "حدّث الترشيحات") }
        }
    }
}
