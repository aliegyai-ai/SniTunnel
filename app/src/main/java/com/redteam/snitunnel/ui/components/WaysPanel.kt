package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.MyWay
import com.redteam.snitunnel.net.TeamGain
import com.redteam.snitunnel.net.WayFamily
import com.redteam.snitunnel.net.WayState
import com.redteam.snitunnel.ui.theme.*

/*
 * 2.99.60 — أجزاء صفحة «طرقي» (المعاينة اللي علي وافق عليها، problems.md #121). لكل عائلة لون واحد في كل الشاشات، والأحمر للمتوقف بس.
 */

/** لون العائلة: [skin] للحرباء، [tint]/[ink] للشارة، [bar] للشريط على الفاتح، و[glow] للشريط على اللوح الغامق */
data class FamilyLook(val skin: ChameleonSkin, val tint: Color, val ink: Color) { val bar get() = skin.body; val glow get() = skin.belly }

private val LOOKS = mapOf(
    WayFamily.CF to FamilyLook(ChameleonSkin(Color(0xFFC98A1B), Color(0xFFF0D48A), Color(0xFF8A5A0C)), Color(0xFFF0D48A), Color(0xFF553703)),
    WayFamily.HY to FamilyLook(ChameleonSkin(Color(0xFF3E7A3A), Color(0xFFBFD494), Color(0xFF24502A)), Color(0xFFCBDDA6), Color(0xFF1F4423)),
    WayFamily.AWG to FamilyLook(ChameleonSkin(Color(0xFF8A3F5C), Color(0xFFDDAFBD), Color(0xFF5A2239)), Color(0xFFE8C3CE), Color(0xFF54203A)),
    WayFamily.DIRECT to FamilyLook(ChameleonSkin(Color(0xFF2F6470), Color(0xFFA9CBC8), Color(0xFF1C434C)), Color(0xFFBDD9D5), Color(0xFF17383F)))

fun WayFamily.look(): FamilyLook = LOOKS.getValue(this)

/** «طريق واحد» و«طريقان» و«3 طرق» و«12 طريقاً» */
fun waysCount(n: Int): String = when { n == 0 -> "لا طرق"; n == 1 -> "طريق واحد"; n == 2 -> "طريقان"; n in 3..10 -> "$n طرق"; else -> "$n طريقاً" }

/** النوع في شارة بلون عائلته */
@Composable
fun KindChip(kind: String, family: WayFamily, modifier: Modifier = Modifier) {
    val l = family.look()
    Text(ltr(kind), fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = l.ink, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(l.tint).padding(horizontal = 8.dp, vertical = 1.dp))
}

/** الأربع عائلات فوق الصفحة: كل واحدة بحربايتها وعدد طرقها، والدوسة بتصفّي */
@Composable
fun FamilyFilter(counts: Map<WayFamily, Int>, on: WayFamily?, pick: (WayFamily?) -> Unit) {
    // 4 كروت جنب بعض: الخط هنا مايكبرش مع خط الموبايل عن المساحة، وإلا «AmneziaWG» بتتقص
    val d = LocalDensity.current; val tag = (12f / maxOf(1f, d.fontScale / 1.05f)).sp
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WayFamily.entries.forEach { f ->
            val me = f == on; val l = f.look(); val shape = RoundedCornerShape(14.dp); val fg = if (me) SigBg else SigText
            Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 104.dp).clip(shape).background(if (me) SigText else SigSurface).border(2.dp, if (me) SigText else l.bar, shape)
                .selectable(selected = me, role = Role.Tab) { pick(if (me) null else f) }.padding(horizontal = 2.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                ChameleonIcon(l.skin, Modifier.size(58.dp, 39.dp))
                Text(f.label, fontSize = tag, lineHeight = tag * 1.35f, fontWeight = FontWeight.Bold, color = fg, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                Text(waysCount(counts[f] ?: 0), fontSize = tag, lineHeight = tag * 1.35f, color = fg, maxLines = 1, textAlign = TextAlign.Center)
            }
        }
    }
}

/** عنوان الرف: اسمه، وعدد طرقه، وإخفاء/إظهار. [sub] = اسم الشبكة */
@Composable
fun ShelfHeader(name: String, sub: String, n: Int, open: Boolean, toggle: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = if (open) "إخفاء" else "إظهار", onClick = toggle).heightIn(min = 48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(name, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
        Text("$n", fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = SigBg, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(SigText).padding(horizontal = 9.dp))
        Text(sub, fontSize = 13.sp, color = SigMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(if (open) "إخفاء" else "إظهار", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SigLime)
    }

private val OffInk = Color(0xFF9A2F18)

/** (الكبير، الصغير، اللون) على شمال السطر */
private fun mark(w: MyWay): Triple<String, String, Color> = when {
    w.state == WayState.OFF -> Triple("✕", "متوقفة", OffInk)
    w.mbps > 0.05 -> Triple(f1(w.mbps), "Mbps", SigLime)
    w.state == WayState.ON -> Triple("✓", "متصل", SigLime)
    w.state == WayState.OK -> Triple("✓", "تعمل", SigLime)
    w.state == WayState.PAST -> Triple("✓", "نجحت", SigMuted)
    w.state == WayState.PART -> Triple("◐", "جزئياً", BrandWarn)
    else -> Triple("", "لم تُجرَّب", SigMuted)
}

/** سطر طريق: حرباء بلون عائلته، واسمه ونوعه، وعنوانه، وسرعته أو حالته. [share] = علامة مشاركة على السطر نفسه (2.99.67، problems.md #131) */
@Composable
fun WayRow(w: MyWay, modifier: Modifier = Modifier, selected: Boolean = false, share: (() -> Unit)? = null, onClick: () -> Unit) {
    val l = w.family.look(); val on = w.state == WayState.ON; val (big, small, ink) = mark(w); val wide = LocalDensity.current.fontScale > 1.15f
    Row(modifier.fillMaxWidth().background(if (on) l.tint.copy(alpha = 0.42f) else if (selected) SigLimeDim else Color.Transparent).clickable(onClick = onClick)
        .semantics { stateDescription = if (on) "متصل بها الآن" else small }.padding(start = 12.dp, end = if (share != null) 2.dp else 12.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ChameleonIcon(l.skin, Modifier.padding(end = 12.dp).size(58.dp, 39.dp).alpha(if (w.state == WayState.OFF) 0.35f else 1f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(w.name, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (!wide) KindChip(w.kind, w.family)
            }
            if (wide) KindChip(w.kind, w.family)   // خط كبير: النوع في سطر لوحده، والاسم مايتقصّش
            SiteText(w.addr, 13, SigMuted, Modifier.fillMaxWidth(), lines = 2)
        }
        Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
            if (big.isNotEmpty()) Text(big, style = big(24), color = ink, maxLines = 1)
            Text(small, fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1)
        }
        if (share != null) IconButton(onClick = share, modifier = Modifier.size(42.dp, 48.dp)) { Icon(Icons.Outlined.Share, "مشاركة ${w.title}", Modifier.size(22.dp), tint = SigLime) }
    }
}

/** اللي تحت السطر لما يتفتح: حقايقه، واسمه اللي المستخدم بيغيّره، والأزرار */
@Composable
fun WayDetails(w: MyWay, facts: List<Pair<String, String>>, pinned: Boolean, busy: Boolean, connect: () -> Unit, pin: () -> Unit, rename: (String) -> Unit, more: @Composable () -> Unit) {
    var name by remember(w.id, w.name) { mutableStateOf(w.name) }
    val focus = LocalFocusManager.current
    fun save() { if (name.trim() != w.name) rename(name); focus.clearFocus() }
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            facts.forEach { (k, v) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(k, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted, modifier = Modifier.width(96.dp))
                    Text(v, fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                }
            }
        }
        OutlinedTextField(name, { name = it.take(40) }, label = { Text("الاسم") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }),
            trailingIcon = if (name.trim() != w.name) ({ TextButton(onClick = ::save) { Text("حفظ") } }) else null)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = connect, enabled = !busy && w.state != WayState.ON, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(if (w.state == WayState.ON) "متصل بها" else "اتصل بها", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = pin, shape = RoundedCornerShape(14.dp), border = BorderStroke(2.dp, SigLime), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(if (pinned) "مثبّتة ✓" else "ثبّتها", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        more()
    }
}

/** سطر بيتفتح ويتقفل */
@Composable
fun WayItem(w: MyWay, open: Boolean, toggle: () -> Unit, share: (() -> Unit)? = null, details: @Composable () -> Unit) {
    val still = reducedMotion()
    Column(Modifier.fillMaxWidth()) {
        WayRow(w, share = share, onClick = toggle)
        AnimatedVisibility(open, enter = if (still) fadeIn(snap()) else expandVertically(tween(220)) + fadeIn(tween(220)), exit = if (still) fadeOut(snap()) else shrinkVertically(tween(180)) + fadeOut(tween(120))) { details() }
    }
}

/** شريط واحد بعنوانه وسرعته ولونه */
@Composable
private fun SpeedBar(label: String, mbps: Double, top: Double, color: Color) {
    val w by animateFloatAsState((mbps / top).toFloat().coerceIn(0.01f, 1f), if (reducedMotion()) snap() else tween(500), label = "bar")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(ltr("${f1(mbps)} Mbps"), style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(SigLimeDim)) {
            Box(Modifier.fillMaxWidth(w).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(color))
        }
    }
}

/** «قِس الفرق»: طريق واحد مقابل الأربعة. [progress] = null ← مش بيقيس. [team] = متصل بالفريق دلوقتي */
@Composable
fun GainCard(gain: TeamGain?, progress: Float?, team: Boolean, busy: Boolean, ago: String, run: () -> Unit, connect: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("هل الأربعة أسرع من طريق واحد؟", fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
            Text("يقيس الاثنين بالتناوب في نحو \u206615\u2069 ثانية، ويستهلك حتى ${ltr("100\u00A0MB")}.", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
        }
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = SigLime, trackColor = SigLimeDim)
            Text("جارٍ القياس… لا تفتح تنزيلاً آخر الآن.", fontSize = 13.sp, color = SigMuted)
        } else {
            if (gain != null && gain.say != TeamGain.Say.FAIL) {
                val top = maxOf(gain.one, gain.all, 1.0)
                SpeedBar("${gain.way} وحده", gain.one, top, SigLine)
                SpeedBar("${waysCount(gain.ways)} معاً" + if (gain.parallel) " مع التنزيل المتوازي" else "", gain.all, top, SigLime)
            }
            if (gain != null) Text(gain.text() + if (gain.say != TeamGain.Say.FAIL) " (قيس $ago)" else "", fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = if (gain.say == TeamGain.Say.FASTER) SigLime else SigText)
            OutlinedButton(onClick = if (team) run else connect, enabled = !busy, shape = RoundedCornerShape(14.dp), border = BorderStroke(2.dp, if (busy) SigLine else SigLime), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(if (!team) "اتصل بالأربعة أولاً" else if (gain == null) "قِس الفرق" else "قِس مرة أخرى", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** طريق شغّال دلوقتي في الرئيسية. [now] = سرعته، و0 = من غير شريط */
data class LaneShow(val name: String, val kind: String, val family: WayFamily, val addr: String, val now: Double, val ok: Boolean = true)

@Composable
fun LaneList(lanes: List<LaneShow>, bars: Boolean) {
    val top = maxOf(lanes.maxOfOrNull { it.now } ?: 0.0, 12.0)
    val still = reducedMotion()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        lanes.forEach { l -> key(l.addr + l.kind) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(l.name, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        KindChip(l.kind, l.family)
                    }
                    if (!l.ok) Text("يُستبدل", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = OffInk)
                    if (bars) Text(ltr("${f1(l.now)} Mbps"), style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                if (bars) {
                    val w by animateFloatAsState((l.now / top).toFloat().coerceIn(0.01f, 1f), if (still) snap() else tween(500), label = "lane")
                    Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(SigLimeDim)) {
                        Box(Modifier.fillMaxWidth(w).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(if (l.ok) l.family.look().bar else SigLine))
                    }
                }
                SiteText(l.addr, 13, SigMuted, Modifier.fillMaxWidth())
            }
        } }
    }
}

/** جلد الحرباء بيتلوّن بالراحة لما الطريق يتغيّر */
@Composable
fun animatedSkin(to: ChameleonSkin): ChameleonSkin {
    val s = if (reducedMotion()) snap<Color>() else tween<Color>(900)
    val a by animateColorAsState(to.body, s, label = "body"); val b by animateColorAsState(to.belly, s, label = "belly"); val c by animateColorAsState(to.dark, s, label = "dark")
    return ChameleonSkin(a, b, c)
}
