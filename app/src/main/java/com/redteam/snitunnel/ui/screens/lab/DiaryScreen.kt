package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.NetDiary
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.AddressBook
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.ProtoTag
import com.redteam.snitunnel.ui.components.SectionLabel
import com.redteam.snitunnel.ui.components.SigCard
import com.redteam.snitunnel.ui.components.style
import com.redteam.snitunnel.ui.theme.*

/** مفكرة الشبكة: جدول 24 ساعة لكل طريقة — أخضر نجح، أصفر متذبذب، أحمر فشل */
@Composable
fun DiaryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val profiles by ProfileStore.get(ctx).profiles.collectAsStateWithLifecycle()
    val curNet = remember { NetworkMemory.current(ctx).first }
    var tick by remember { mutableStateOf(0) }
    val nets = remember(tick) { (listOf(curNet) + NetDiary.nets(ctx)).distinct() }
    var net by remember { mutableStateOf(curNet) }
    val grid = remember(net, tick) { NetDiary.grid(ctx, net) }
    val hour = NetDiary.hourNow()
    var picked by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    // الطرق اللي ليها بيانات، مرتّبة بأحسن نسبة في الساعة دي وبعدين إجمالي
    val rows = remember(grid, profiles) {
        grid.mapNotNull { (id, cells) -> profiles.firstOrNull { it.id == id }?.let { it to cells } }
            .filter { (_, c) -> c.any { it.total > 0 } }
            .sortedWith(compareByDescending<Pair<com.redteam.snitunnel.profile.ServerProfile, List<NetDiary.Cell>>> { it.second[hour].rate }
                .thenByDescending { p -> p.second.sumOf { it.ok }.toDouble() / p.second.sumOf { it.total }.coerceAtLeast(1) })
    }

    LabScaffold("مفكرة الشبكة", onBack, info = "جدول 24 ساعة لكل طريقة على كل شبكة: أي طريقة تعمل في أي ساعة.\n\n" +
        "• اضغط أي مربع لمعرفة تفاصيله. المربع ذو الإطار هو الساعة الحالية. كلما زادت المحاولات اشتدّ اللون.\n\n" +
        "• المسح يحذف بيانات الساعات للشبكة المعروضة فقط، وترتيب الخوادم لا يتأثر.") {
        // 2.88: نفس شكل التبويبات في كل الصفحات (لو الشبكات كتير: شرائح بتتسحب)
        if (nets.size in 2..3) com.redteam.snitunnel.ui.screens.SegmentedTabs(
            nets.map { n -> AddressBook.netLabel(n) + if (n == curNet) " · الحالية" else "" }, nets.indexOf(net).coerceAtLeast(0)) { net = nets[it]; picked = null }
        else if (nets.size > 3) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            nets.forEach { n ->
                FilterChip(n == net, { net = n; picked = null }, { Text(AddressBook.netLabel(n) + if (n == curNet) " · الحالية" else "") })
            }
        }

        // ملخّص الساعة دي
        val best = rows.firstOrNull { it.second[hour].total > 0 && it.second[hour].rate >= 0.5 }
        SigCard(Modifier.fillMaxWidth(), border = if (best != null) SigLime else SigLine) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("هذه الساعة · " + "%02d:00".format(java.util.Locale.US, hour), fontSize = 13.sp, color = SigMuted)
                if (best != null) {
                    val c = best.second[hour]
                    Text(best.first.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("نجحت ${c.ok} من ${c.total}", fontSize = 13.sp, color = SigLime)
                } else Text(if (rows.isEmpty()) "لا توجد بيانات على هذه الشبكة بعد — يُسجَّل كل اتصال هنا تلقائياً."
                    else "لا يوجد طريقة نجحت في هذه الساعة من قبل.", fontSize = 13.sp)
            }
        }

        if (rows.isNotEmpty()) {
            SectionLabel("على مدار اليوم")
            // الجدول من الشمال لليمين (الساعة 0 على الشمال) عشان يتقري زي الساعة
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides LayoutDirection.Ltr) {
                SigCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        rows.forEach { (p, cells) ->
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ProtoTag(p.protocol.style().short)
                                    Spacer(Modifier.width(6.dp))
                                    Text(p.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    val ok = cells.sumOf { it.ok }; val all = cells.sumOf { it.total }
                                    Text("$ok/$all", style = MonoStyle, fontSize = 13.sp, color = SigMuted)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    cells.forEachIndexed { h, c ->
                                        val col = when {
                                            c.total == 0 -> SigSurface2
                                            c.rate >= 0.7 -> SigLime
                                            c.rate >= 0.3 -> BrandWarn
                                            else -> BrandError
                                        }
                                        val alpha = if (c.total == 0) 1f else (0.45f + 0.18f * c.total).coerceAtMost(1f)
                                        Box(Modifier.weight(1f).height(18.dp).clip(RoundedCornerShape(2.dp))
                                            .background(col.copy(alpha = alpha))
                                            .then(if (h == hour) Modifier.border(1.dp, SigText, RoundedCornerShape(2.dp)) else Modifier)
                                            .clickable { picked = "${p.name} · " + "%02d:00".format(java.util.Locale.US, h) + " · ✓ ${c.ok}  ✗ ${c.fail}" })
                                    }
                                }
                            }
                        }
                        // أرقام الساعات تحت
                        Row(Modifier.fillMaxWidth()) {
                            listOf(0, 6, 12, 18).forEach { h ->
                                Text("%02d".format(java.util.Locale.US, h), style = MonoStyle, fontSize = 13.sp, color = SigMuted, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            picked?.let { Text(it, fontSize = 13.sp, color = SigLime) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Legend(SigLime, "نجح"); Legend(BrandWarn, "متذبذب"); Legend(BrandError, "فشل"); Legend(SigSurface2, "لا بيانات")
            }
            TextButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth()) {
                Text("مسح مفكرة ${AddressBook.netLabel(net)}", color = BrandError, fontSize = 14.sp)
            }
        }
    }

    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("تمسح المفكرة؟") },
        text = { Text("ستُحذف بيانات الساعات لـ ${AddressBook.netLabel(net)} فقط. ترتيب الخوادم لن يتأثر.") },
        confirmButton = { TextButton(onClick = { NetDiary.clear(ctx, net); confirmClear = false; tick++ }) { Text("امسح", color = BrandError) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("إلغاء") } })
}

@Composable
private fun Legend(c: androidx.compose.ui.graphics.Color, t: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(c))
        Spacer(Modifier.width(4.dp))
        Text(t, fontSize = 13.sp, color = SigMuted)
    }
}
