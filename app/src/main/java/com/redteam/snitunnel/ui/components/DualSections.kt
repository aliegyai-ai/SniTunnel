package com.redteam.snitunnel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.formatBytes
import com.redteam.snitunnel.net.DualMode
import com.redteam.snitunnel.net.DualRules
import com.redteam.snitunnel.net.DualView
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.theme.*

/** 2.99.94 «جلستان معاً» (problems.md #174) — الإعدادات. النوع مابيتفعّلش غير والاختيارين سليمين */
@Composable
fun DualSettings(profiles0: List<ServerProfile>, onEdit: (String) -> Unit) {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var profiles by remember { mutableStateOf(profiles0) }
    // رجعنا من شاشة التعديل: الإعدادات اتغيّرت؟ [before] بيعيش لحد ما نرجع
    var before by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var ask by remember { mutableStateOf(0) }
    var mode by remember { mutableStateOf(s.dualMode) }
    var one by remember { mutableStateOf(s.dualOne) }
    var two by remember { mutableStateOf(s.dualTwo) }
    var strict by remember { mutableStateOf(s.dualStrict) }
    var error by remember { mutableStateOf<String?>(null) }
    val ways = profiles.filter { DualRules.usable(it) }.map { Opt(it.id, it.name, it.protocol.label) }
    fun save(m: DualMode, a: String, b: String) {
        val bad = DualRules.problem(m, profiles.firstOrNull { it.id == a }, profiles.firstOrNull { it.id == b })
        val use = if (bad == null) m else DualMode.OFF
        val changed = use != s.dualMode || use != DualMode.OFF && (a != s.dualOne || b != s.dualTwo)
        error = bad; mode = use; one = a; two = b
        s.dualOne = a; s.dualTwo = b; s.dualMode = use
        if (changed) com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = false)
    }
    LaunchedEffect(Unit) {
        val was = before; before = ""
        if (was.isBlank()) return@LaunchedEffect
        val inUse = mode != DualMode.OFF
        save(mode, one, two)   // ممكن البروتوكول اتغيّر لحاجة ماتنفعش هنا
        if (inUse && mode != DualMode.OFF && was != stamp(profiles, one, two)) com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = false)
    }
    fun edit(id: String) { before = stamp(profiles, one, two); onEdit(id) }
    if (ask != 0) profiles.firstOrNull { it.id == if (ask == 1) one else two }?.let { p ->
        AlertDialog(onDismissRequest = { ask = 0 }, title = { Text("إعدادات خادم الجلسة $ask") },
            text = { Text("هل تريد نسخة من «${p.name}» خاصة بهذه الجلسة؟ تعديل النسخة لا يغيّر الطريق الأصلي في «طرقي».") },
            confirmButton = { TextButton(onClick = {
                val n = ask; ask = 0
                val copy = p.copy(id = java.util.UUID.randomUUID().toString(), name = "الجلسة $n: ${p.name}")
                val store = com.redteam.snitunnel.profile.ProfileStore.get(ctx)
                store.upsert(copy); s.dualOwn = s.dualOwn + copy.id; profiles = store.profiles.value
                if (n == 1) save(mode, copy.id, two) else save(mode, one, copy.id)
                edit(copy.id)
            }) { Text("نسخة للجلسة") } },
            dismissButton = { TextButton(onClick = { ask = 0; edit(p.id) }) { Text("تعديل الأصلي") } })
    }
    SetGroup("جلستان معاً", icon = Icons.Outlined.CallSplit, info = "يفتح التطبيق جلستين مع خادمك داخل VPN واحد. اختر الجلستين أولاً ثم النوع.\n\n" +
        "جنباً إلى جنب: يبدأ بالجلسة 1، ثم يفتح الجلسة 2 ويختبرها وينقل إليها الاتصالات الجديدة. تُكمل الاتصالات القديمة على الجلسة 1 دقيقة ثم تُغلق. وإذا توقفت الجلسة 2 يعود إلى الجلسة 1.\n\n" +
        "منع الرجوع إلى الجلسة 1: يعمل الاتصال على الجلسة 2 وحدها. وإذا توقفت يتوقف الإنترنت حتى تعود. لا يشمل هذا التطبيقات التي أخرجتها من النفق.\n\n" +
        "واحدة داخل الأخرى: تمر الجلسة 2 عبر الجلسة 1، فتمر كل البيانات في الجلسة 1 وتتوقف الجلسة 2 إذا توقفت الأولى. هذا الوضع أبطأ ويزيد البيانات قليلاً.\n\n" +
        "إعدادات خادم الجلسة: لكل جلسة إعدادات خادم مستقلة. يمكنك تعديل الطريق نفسه أو إنشاء نسخة خاصة بالجلسة. إذا كنت متصلاً يُعاد الاتصال بعد التعديل.\n\n" +
        "ما دام هذا الخيار مفعّلاً يستخدم زر الاتصال هاتين الجلستين فقط، ولا ينتقل إلى طريق آخر، حتى لو اخترت طريقاً من صفحة أخرى. أعده إلى «متوقف» للعودة إلى الاتصال العادي.") {
        SetPick("الجلسة 1", one, listOf(Opt("", "لم تُختر")) + ways) { save(mode, it, two) }
        if (profiles.any { it.id == one }) SetLink("إعدادات خادم الجلسة 1", "العنوان والمنفذ والاسم وكل خيارات الاتصال") { if (one in s.dualOwn) edit(one) else ask = 1 }
        SetPick("الجلسة 2", two, listOf(Opt("", "لم تُختر")) + ways) { save(mode, one, it) }
        if (profiles.any { it.id == two }) SetLink("إعدادات خادم الجلسة 2", "العنوان والمنفذ والاسم وكل خيارات الاتصال") { if (two in s.dualOwn) edit(two) else ask = 2 }
        SetPick("النوع", mode.name, listOf(Opt(DualMode.OFF.name, "متوقف"), Opt(DualMode.SIDE.name, "جنباً إلى جنب", "تنتقل الاتصالات من الجلسة 1 إلى الجلسة 2"),
            Opt(DualMode.NESTED.name, "واحدة داخل الأخرى", "الجلسة 2 داخل الجلسة 1"))) { save(DualMode.of(it), one, two) }
        if (mode == DualMode.SIDE) SetSwitch("منع الرجوع إلى الجلسة 1", strict, "يتوقف الإنترنت إذا توقفت الجلسة 2") { strict = it; s.dualStrict = it }
        error?.let { SetBlock { Text(it, fontSize = 14.sp, lineHeight = 21.sp, color = BrandError) } }
    }
}

/** بصمة إعدادات الجلستين: اتغيّرت بعد التعديل؟ */
private fun stamp(l: List<ServerProfile>, a: String, b: String) = listOf(a, b).joinToString("|") { id -> l.firstOrNull { it.id == id }?.toJson()?.toString()?.hashCode().toString() }

/** الرئيسية: الجلستين وحالتهم وعدّاد كل واحدة. [v] = null وهو مش متصل */
@Composable
fun DualCard(v: DualView?, mode: DualMode, nameOne: String, nameTwo: String, strictSet: Boolean, modifier: Modifier = Modifier) = SigCard(modifier.fillMaxWidth(), border = if (v?.warn == true) BrandWarn else SigLine) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (mode == DualMode.NESTED) "جلسة داخل الأخرى" else "جلستان جنباً إلى جنب", fontSize = 14.sp, color = SigMuted)
        DualLeg(1, v?.one ?: DualView.Leg(nameOne, DualView.St.OFF, 0), v?.active == 1, v != null, mode == DualMode.NESTED && v?.active == 2)
        DualLeg(2, v?.two ?: DualView.Leg(nameTwo, DualView.St.OFF, 0), v?.active == 2, v != null, false)
        if (mode == DualMode.NESTED && v != null) Text("بيانات الجلسة 2 تمر داخل الجلسة 1، فلا تجمع الرقمين.", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
        val line = v?.note ?: if (strictSet && mode == DualMode.SIDE) "منع الرجوع إلى الجلسة 1 مفعّل." else ""
        if (line.isNotBlank()) { HorizontalDivider(color = SigLimeDim); Text(line, fontSize = 14.sp, lineHeight = 21.sp, color = if (v?.warn == true) BrandWarn else SigMuted) }
    }
}

@Composable
private fun DualLeg(n: Int, l: DualView.Leg, active: Boolean, live: Boolean, carrier: Boolean) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(when (l.st) { DualView.St.ON -> if (active || carrier) SigLime else SigMuted; DualView.St.OPENING -> SigConnect; DualView.St.CLOSING -> BrandWarn; DualView.St.DOWN -> BrandError; else -> SigLine }))
    Column(Modifier.weight(1f)) {
        Text("$n. ${l.name}", fontSize = 16.sp, lineHeight = 23.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
        if (live) Text(when (l.st) {
            DualView.St.ON -> if (active) "تستقبل الاتصالات الجديدة" else if (carrier) "تحمل الجلسة 2" else "جاهزة"
            DualView.St.OPENING -> "جارٍ الفتح…"; DualView.St.CLOSING -> "تُكمل الاتصالات القديمة"; DualView.St.DOWN -> "لا تعمل الآن"; else -> "مغلقة"
        }, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
    }
    if (live) Text(formatBytes(l.bytes), fontSize = 14.sp, color = SigMuted)
}
