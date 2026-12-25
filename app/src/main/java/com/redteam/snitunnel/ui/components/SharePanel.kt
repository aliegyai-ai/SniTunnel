package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.CellNumber
import com.redteam.snitunnel.net.TunnelShare
import com.redteam.snitunnel.ui.theme.*

private val HOW = listOf(
    "ويندوز" to listOf("افتح الإعدادات، ثم الشبكة والإنترنت، ثم الوكيل (Proxy).", "في «إعداد الوكيل يدوياً» اضغط «إعداد»، وشغّله.", "اكتب العنوان والمنفذ من فوق، ثم احفظ."),
    "أندرويد وشاشة" to listOf("افتح إعدادات الواي فاي، واضغط على اسم نقطة اتصال هذا الهاتف.", "افتح التعديل، ثم الخيارات المتقدمة، واختر الوكيل «يدوي».", "اكتب العنوان والمنفذ من فوق، ثم احفظ."),
    "آيفون" to listOf("افتح إعدادات الواي فاي، واضغط علامة (i) بجوار اسم نقطة اتصال هذا الهاتف.", "انزل إلى «تكوين الوكيل»، واختر «يدوي».", "اكتب العنوان والمنفذ من فوق، ثم احفظ."))

/** «شارك النفق»: مفتاح، وبعده الجملة اللي ناقصة بالظبط (اتصل / افتح نقطة الاتصال)، وبعدها العنوان والمنفذ والخطوات */
@Composable
fun SharePanel(on: Boolean, wifiToo: Boolean, connected: Boolean, s: TunnelShare.State, setOn: (Boolean) -> Unit, setWifi: (Boolean) -> Unit, openHotspot: () -> Unit, copy: (String) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val shape = RoundedCornerShape(20.dp)
        Row(Modifier.fillMaxWidth().clip(shape).background(SigSurface).toggleable(on, role = Role.Switch, onValueChange = setOn).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("شارك النفق", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("حاسوب أو شاشة أو هاتف آخر يستخدم اتصال هذا الهاتف نفسه.", fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
            }
            Switch(checked = on, onCheckedChange = null)
        }
        if (on) {
            val addrs = (s.hotspot + if (wifiToo) s.wifi else emptyList()).filter { it in s.addrs }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Night).padding(horizontal = 16.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    s.error.isNotBlank() -> Lead("المشاركة متوقفة", s.error)
                    !connected -> Lead("اتصل أولاً", "المشاركة تبدأ وحدها عندما يتصل النفق.")
                    s.hotspot.isEmpty() && !(wifiToo && s.wifi.isNotEmpty()) -> {
                        Lead("شغّل نقطة الاتصال", "افتحها من إعدادات الهاتف، ثم وصّل الجهاز الآخر بها.")
                        GoldButton("افتح إعدادات نقطة الاتصال", openHotspot)
                    }
                    addrs.isEmpty() -> Lead("جارٍ التشغيل…", "بضع ثوانٍ.")
                    else -> {
                        Text("اكتب هذا في الجهاز الآخر", fontSize = 14.sp, color = SigLimeDim)
                        addrs.forEach { a -> Pair2(if (addrs.size == 1) "العنوان" else if (a in s.hotspot) "نقطة الاتصال" else "الواي فاي", a) { copy(a) } }
                        Pair2("المنفذ", "${TunnelShare.PORT}") { copy("${TunnelShare.PORT}") }
                        Text(if (s.devices > 0) "يستخدمه الآن: ${devices(s.devices)} · ${ltr(size(s.up + s.down))}" else if (s.down > 0) "لا جهاز يستخدمه الآن · ${ltr(size(s.up + s.down))} منذ البداية" else "في انتظار أول جهاز.",
                            fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = Gold)
                    }
                }
            }
            if (connected && addrs.isNotEmpty()) HowTo(addrs.first())
            Row(Modifier.fillMaxWidth().clip(shape).background(SigSurface).toggleable(wifiToo, role = Role.Switch, onValueChange = setWifi).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("على الواي فاي أيضاً", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("لجهاز على نفس الواي فاي الذي عليه الهاتف. أي شخص على هذا الواي فاي يستطيع استخدامه، فشغّله في بيتك فقط.", fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
                }
                Switch(checked = wifiToo, onCheckedChange = null)
            }
        }
        Text("المتصفحات وأغلب البرامج تعمل. الألعاب وبعض التطبيقات تتجاهل إعداد الوكيل، فلا تمر من النفق.", fontSize = 14.sp, lineHeight = 22.sp, color = SigMuted)
    }

@Composable
private fun Lead(title: String, about: String) = Column {
    Text(title, style = big(28), color = NightText)
    Text(about, fontSize = 15.sp, lineHeight = 23.sp, color = SigLimeDim)
}

@Composable
private fun GoldButton(text: String, go: () -> Unit) =
    Button(onClick = go, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = SigText)) {
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }

/** قيمة كبيرة، والدوسة بتنسخها */
@Composable
private fun Pair2(name: String, value: String, copy: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(NightTrack).clickable(role = Role.Button, onClickLabel = "انسخ", onClick = copy).heightIn(min = 56.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(name, fontSize = 14.sp, color = SigLimeDim, modifier = Modifier.weight(1f))
        Text(value, style = MonoStyle.copy(textDirection = TextDirection.Ltr), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = NightText, maxLines = 1)
    }

@Composable
private fun HowTo(addr: String) {
    var open by remember { mutableIntStateOf(-1) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("كيف أكتبه في الجهاز الآخر؟", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HOW.forEachIndexed { i, (n, _) ->
                val me = i == open; val sh = RoundedCornerShape(14.dp)
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(sh).background(if (me) SigLime else SigSurface).border(1.dp, if (me) SigLime else SigLine, sh).clickable(role = Role.Tab) { open = if (me) -1 else i }.padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center) { Text(n, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = if (me) SigOnLime else SigText, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
        }
        HOW.getOrNull(open)?.second?.forEachIndexed { i, x -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${i + 1}", style = MonoStyle, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = SigLime)
            Text(x, fontSize = 15.sp, lineHeight = 23.sp)
        } }
        if (open >= 0) Text("للتأكد: افتح ${ltr("http://$addr:${TunnelShare.PORT}")} في متصفح الجهاز الآخر، فتظهر صفحة من هذا الهاتف.", fontSize = 14.sp, lineHeight = 22.sp, color = SigMuted)
    }
}

private fun devices(n: Int) = when (n) { 1 -> "جهاز واحد"; 2 -> "جهازان"; else -> if (n <= 10) "$n أجهزة" else "$n جهازاً" }
private fun size(b: Long) = if (b >= 1_000_000_000) "${f1(b / 1e9)}\u00A0GB" else "${b / 1_000_000}\u00A0MB"

/** «رقمك في فودافون»: الحكم الأول بالكلام، وتحته كل رقم بنجاحه */
@Composable
fun NumberPanel(nums: List<CellNumber.Num>, now: String?, ago: (Long) -> String) {
    val v = remember(nums) { CellNumber.verdict(nums) }
    val cur = nums.firstOrNull { it.head == now }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Night).padding(horizontal = 16.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (now != null) "رقمك الآن يبدأ بـ" else "رقمك الآن", fontSize = 14.sp, color = SigLimeDim)
            Text(now ?: "لست على بيانات الجوال", style = if (now != null) MonoStyle.copy(textDirection = TextDirection.Ltr) else big(26), fontSize = if (now != null) 34.sp else 26.sp, fontWeight = FontWeight.Bold, color = NightText)
            Text(when {
                now == null -> "افتح بيانات الجوال لترى رقمك."
                v.say == CellNumber.Say.MATTERS && now == v.worst!!.head -> "هذا أضعف رقم حتى الآن. شغّل وضع الطيران 10 ثوانٍ ثم أوقفه، فتعطيك الشبكة رقماً آخر."
                v.say == CellNumber.Say.MATTERS && now == v.best!!.head -> "هذا أفضل رقم حتى الآن."
                cur != null -> "نجح ${cur.ok} من ${cur.total}."
                else -> "رقم جديد، لم يُجرَّب بعد."
            }, fontSize = 15.sp, lineHeight = 23.sp, color = Gold)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(when (v.say) { CellNumber.Say.MORE -> "لا يكفي بعد للحكم"; CellNumber.Say.SAME -> "الرقم لا يفرق"; CellNumber.Say.MATTERS -> "الرقم يفرق" }, style = big(26))
            Text(when (v.say) {
                CellNumber.Say.MORE -> "يُسجَّل رقمك وحده مع كل اتصال ينجح أو يفشل على بيانات الجوال. يلزم رقمان على الأقل، وكل منهما ${CellNumber.ENOUGH} محاولات. الجاهز الآن: ${v.ready}."
                CellNumber.Say.SAME -> "قورن ${v.ready} أرقام، والفرق بينها صغير وقد يكون صدفة. لا حاجة إلى تغيير رقمك."
                CellNumber.Say.MATTERS -> "\u2066${v.best!!.head}\u2069 نجح ${v.best.ok} من ${v.best.total}، و\u2066${v.worst!!.head}\u2069 نجح ${v.worst.ok} من ${v.worst.total} فقط."
            }, fontSize = 15.sp, lineHeight = 23.sp, color = SigMuted)
        }
        if (nums.isNotEmpty()) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SigSurface).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            nums.forEach { n ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(n.head, style = MonoStyle.copy(textDirection = TextDirection.Ltr), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        if (n.head == now) Text("الآن", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = SigOnLime, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(SigLime).padding(horizontal = 8.dp))
                        Spacer(Modifier.weight(1f))
                        Text("نجح ${n.ok} من ${n.total}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(if (n.fail > 0) WeakTrack else SigLimeDim)) {
                        if (n.ok > 0) Box(Modifier.weight(n.ok.toFloat()).fillMaxHeight().background(SigLime))
                        if (n.fail > 0) Spacer(Modifier.weight(n.fail.toFloat()))
                    }
                    Text(ago(n.at), fontSize = 13.sp, color = SigMuted)
                }
            }
        }
    }
}

private val WeakTrack = androidx.compose.ui.graphics.Color(0xFFE3A48F)
