package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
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
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val items by AddressBook.items.collectAsState()
    val profiles by ProfileStore.get(ctx).profiles.collectAsState()
    LaunchedEffect(Unit) { AddressBook.ensure(ctx) }
    var busy by com.redteam.snitunnel.ui.components.rememberKept<String?>("NetReco.busy") { null }
    var refresh by com.redteam.snitunnel.ui.components.rememberKept("NetReco.refresh") { 0 }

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

    Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, null, tint = BrandSuccess); Spacer(Modifier.width(8.dp))
                Column {
                    Text("الأنسب لشبكتك الآن", style = MaterialTheme.typography.titleMedium)
                    Text(net.label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (isNew) {
                Text("شبكة جديدة — لا يوجد تاريخ عليها بعد. اضغط «ابدأ» لكي أفحص الدفتر كله وأشغّل مستكشف المسارات السريع، " +
                    "وبعدها تظهر الترشيحات هنا.", fontSize = 13.sp)
            } else {
                if (addrs.isNotEmpty()) {
                    Text("العناوين:", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    addrs.forEach { e ->
                        Text("• ${e.host}  ${e.on(key)?.ms?.takeIf { it > 0 }?.let { "\u2066${it} ms\u2069" } ?: ""}",
                            fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    }
                } else Text("لا يوجد عنوان مأكّد على هذه الشبكة — جرّب \"افحص الكل\" في الدفتر.", fontSize = 13.sp)
                best?.let { p ->
                    Text("الخادم: ${p.name} (${p.protocol.style().short})", fontSize = 13.sp)
                }
                payload?.let {
                    Text("الحمولة: ${it.replace("[crlf]", " ").take(70)}", fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (busy != null) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(busy!!, fontSize = 13.sp)
            } else Button(onClick = {
                scope.launch {
                    try {
                        val all = AddressBook.ranked(ctx, key, includeHidden = true).map { it.host }
                        if (all.isNotEmpty()) AddressBook.testAll(ctx, all) { d, t -> busy = "يفحص الدفتر $d/$t" }
                        val r = CloudflareHunter.hunt(ctx, CloudflareHunter.Mode.QUICK) { p -> busy = "الهنتر: ${p.stage} ${p.done}/${p.total}" }
                        val ok = r.hits.count { it.verdict == com.redteam.snitunnel.net.AddressProbe.Verdict.SERVER }
                        Toast.makeText(ctx, if (ok > 0) "وجدتُ $ok عنواناً يعمل على ${net.label}" else "لم يصل أي عنوان إلى خادمك على هذه الشبكة",
                            Toast.LENGTH_LONG).show()
                    } finally { busy = null; refresh++ }
                }
            }) { Text(if (isNew) "ابدأ" else "حدّث الترشيحات") }
        }
    }
}

/**
 * كارت الشبكة في Connect: سطر واحد — الشبكة ونسبة نجاح الخادم الحالي وزمن أحسن عنوان.
 * 2.87 (طلب علي): الضغط عليه بيفتح ورقة من تحت (بدل ما يتمدّد في الصفحة): عدد العناوين اللي شغّالة هنا وأسرعها،
 * والخادم الأنسب هنا مع «استخدمه»، و«اسم الشبكة · اسمح» (بدل شريط «اسم الواي فاي غير معروف» اللي كان فوق)،
 * و«حدّث الترشيحات» و«دفتر العناوين».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetCard(
    net: NetState, dotColor: androidx.compose.ui.graphics.Color, ok: Int, fail: Int,
    bestHere: com.redteam.snitunnel.profile.ServerProfile?, suggest: Boolean, onUse: (String) -> Unit,
    modifier: Modifier = Modifier, onOpenBook: (() -> Unit)? = null
) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val items by AddressBook.items.collectAsState()
    LaunchedEffect(Unit) { AddressBook.ensure(ctx) }
    var open by remember { mutableStateOf(false) }
    var busy by com.redteam.snitunnel.ui.components.rememberKept<String?>("NetCard.busy") { null }
    var refresh by com.redteam.snitunnel.ui.components.rememberKept("NetCard.refresh") { 0 }
    val key = net.key
    val usable = remember(items, key, refresh) { AddressBook.ranked(ctx, key).filter { AddressBook.usable(it, key) } }
    val payload = remember(key, refresh) {
        val m = EvolveMemory(ctx)
        (m.load(key, false) + m.load(key, true)).maxByOrNull { it.okRate }?.payload
    }
    val first = usable.firstOrNull()
    val firstMs = first?.on(key)?.ms?.takeIf { it > 0 }
    val muted = com.redteam.snitunnel.ui.theme.SigMuted
    val lime = com.redteam.snitunnel.ui.theme.SigLime

    val grade = com.redteam.snitunnel.ui.components.NetGrade.of(ok, fail)
    com.redteam.snitunnel.ui.components.NetLine(net.label, grade, dotColor, suggest, modifier) { open = true }

    if (open) ModalBottomSheet(onDismissRequest = { open = false }, containerColor = com.redteam.snitunnel.ui.theme.SigSurface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(net.label, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 1)
            com.redteam.snitunnel.ui.components.SigCard(Modifier.fillMaxWidth()) {
                Column {
                    @Composable
                    fun Line(label: String, last: Boolean = false, value: @Composable RowScope.() -> Unit) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(label, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            value()
                        }
                        if (!last) HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
                    }
                    val wifiRow = net.unnamedWifi
                    Line("حال الاتصال هنا") { Text(grade.word, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = lime) }
                    if (ok + fail > 0) Line("محاولات ناجحة") { Text("$ok من ${ok + fail}", fontSize = 15.sp, color = lime) }
                    firstMs?.let { Line("زمن أسرع عنوان") { Text(com.redteam.snitunnel.ui.components.ltr("$it ms"), style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 15.sp, color = lime) } }
                    Line("عناوين تعمل هنا", last = first == null && bestHere == null && payload == null && !wifiRow) {
                        Text("${usable.size}", style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 15.sp, color = if (usable.isEmpty()) muted else lime)
                    }
                    if (first != null) Line("أسرع عنوان", last = bestHere == null && payload == null && !wifiRow) {
                        Text(first.host, style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 13.sp, color = muted, maxLines = 1)
                    }
                    if (bestHere != null) Line("الأنسب هنا", last = payload == null && !wifiRow) {
                        Text(bestHere.name, fontSize = 13.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 150.dp))
                        TextButton(onClick = { onUse(bestHere.id); open = false }) { Text("استخدمه") }
                    }
                    if (payload != null) Line("الحمولة", last = !wifiRow) {
                        Text(payload.replace("[crlf]", " ").take(40), fontSize = 13.sp, color = muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                    }
                    if (wifiRow) com.redteam.snitunnel.ui.components.WifiNameRow(net)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = busy == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp), onClick = {
                    scope.launch {
                        try {
                            val all = AddressBook.ranked(ctx, key, includeHidden = true).map { it.host }
                            if (all.isNotEmpty()) AddressBook.testAll(ctx, all) { d, t -> busy = "يفحص الدفتر $d/$t" }
                            val r = CloudflareHunter.hunt(ctx, CloudflareHunter.Mode.QUICK) { p -> busy = "${p.stage} ${p.done}/${p.total}" }
                            val ok = r.hits.count { it.verdict == com.redteam.snitunnel.net.AddressProbe.Verdict.SERVER }
                            Toast.makeText(ctx, if (ok > 0) "وجدتُ $ok عنواناً يعمل على ${net.label}" else "لم يصل أي عنوان إلى خادمك على هذه الشبكة",
                                Toast.LENGTH_LONG).show()
                        } finally { busy = null; refresh++ }
                    }
                }) {
                    if (busy != null) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = lime)
                        Spacer(Modifier.width(8.dp)); Text(busy!!, fontSize = 13.sp, maxLines = 1)
                    } else Text("حدّث الترشيحات")
                }
                if (onOpenBook != null) OutlinedButton(onClick = { open = false; onOpenBook() },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("دفتر العناوين") }
            }
        }
    }
}
