package com.redteam.snitunnel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.WayFamily
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.theme.*

/* 2.99.73 — قطع شاشة «اتصال» (المعاينة اللي علي وافق عليها، problems.md #143). رسم بس، من غير خدمات: بتتصوّر في lab/app */

/** حال الشبكة في كلمة بدل «128/215 نجاح»: من نسبة الاتصالات اللي نجحت عليها. أقل من 3 محاولات مايكفيش للحكم */
enum class NetGrade(val word: String, val tint: Color, val ink: Color) {
    GOOD("جيدة", Color(0xFFCBDDA6), Color(0xFF1F4423)), FAIR("متوسطة", Color(0xFFF0D48A), Color(0xFF553703)),
    WEAK("ضعيفة", Color(0xFFF0C4B4), Color(0xFF6B2110)), NEW("جديدة", SigLimeDim, SigText);

    companion object {
        fun of(ok: Int, fail: Int): NetGrade {
            val n = ok + fail
            return when { n < 3 -> NEW; ok >= n * 0.8 -> GOOD; ok >= n * 0.5 -> FAIR; else -> WEAK }
        }
    }
}

/** «تطبيق واحد» و«تطبيقان» و«8 تطبيقات» و«12 تطبيقاً» */
fun appsCount(n: Int): String = when { n == 1 -> "تطبيق واحد"; n == 2 -> "تطبيقان"; n in 3..10 -> "$n تطبيقات"; else -> "$n تطبيقاً" }

/** الشريط اللي تحت الحرباية: الحالة كلها في جملة واحدة. [sub] سطر صغير، أو العدّاد لو [clock] */
@Composable
fun ConnectStrip(title: String, sub: String, color: Color, on: Boolean, modifier: Modifier = Modifier, clock: Boolean = false) =
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SigBg).border(2.dp, SigText, RoundedCornerShape(14.dp))
        .heightIn(min = 60.dp).padding(start = 16.dp, end = 7.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(if (clock) ltr(sub) else sub, style = if (clock) MonoStyle else LocalTextStyle.current, fontSize = 14.sp, lineHeight = 19.sp, color = SigMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.size(46.dp).clip(CircleShape).background(if (on) SigLime else SigText), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, tint = SigBg, modifier = Modifier.size(24.dp))
        }
    }

/** سطر الشبكة: اسمها وحالها في كلمة. الأرقام في الورقة اللي بتتفتح. [suggest] = فيه طريق أنسب هنا */
@Composable
fun NetLine(label: String, grade: NetGrade, dot: Color, suggest: Boolean, modifier: Modifier = Modifier, open: () -> Unit) =
    SigCard(modifier.fillMaxWidth(), onClick = open) {
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
            Text(label, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (suggest && androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.15f) Icon(Icons.Outlined.AutoAwesome, "يوجد طريق أنسب هنا", Modifier.size(18.dp), tint = SigLime)
            Text(grade.word, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = grade.ink, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(grade.tint).padding(horizontal = 10.dp, vertical = 2.dp))
            Text("›", fontSize = 22.sp, color = SigMuted)
        }
    }

/** «بماذا يتصل»: الطريق (أو الطرق) وتحته الوضع وزرار «تغيير» — بدل زرارين كانوا بيعملوا نفس الحاجة */
@Composable
fun NowCard(pinned: Boolean, modifier: Modifier = Modifier, change: () -> Unit, way: @Composable ColumnScope.() -> Unit) = SigCard(modifier.fillMaxWidth()) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        way()
        HorizontalDivider(color = SigLimeDim)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (pinned) "ثابت على هذا الطريق وحده" else "تلقائي: ينتقل إلى غيره إن لم يعمل", fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = change) { Text("تغيير") }
        }
    }
}

/** طريق واحد بحربايته ولونه */
@Composable
fun NowWay(l: LaneShow) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    ChameleonIcon(l.family.look().skin, Modifier.size(58.dp, 39.dp))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(l.name, fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            KindChip(l.kind, l.family)
        }
        SiteText(l.addr, 13, SigMuted, Modifier.fillMaxWidth())
    }
}
