package com.redteam.snitunnel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.ui.theme.*

/** صف أداة: اسمها، وتحته آخر قراءة ليها على الشبكة دي ([line]) مش وصف ثابت. [mood]: لون القراءة لما تكون مهمة */
class ToolRow(val route: String, val title: String, val line: String, val mood: Color? = null, val new: Boolean = false, val extra: (@Composable () -> Unit)? = null)

/** مجموعة أدوات بعنوان هو سؤال المستخدم نفسه (2.99.62، زي المعاينة) */
@Composable
fun ToolGroup(title: String, rows: List<ToolRow>, open: (String) -> Unit) {
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title.isNotBlank()) Text(title, fontSize = 19.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SigSurface)) {
            rows.forEachIndexed { i, r ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { open(r.route) }.heightIn(min = 62.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.Center) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(r.title, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (r.new) Text("جديد", fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, color = Color(0xFF553703),
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFF0D48A)).padding(horizontal = 8.dp, vertical = 1.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        r.mood?.let { Box(Modifier.size(8.dp).clip(CircleShape).background(it)) }
                        Text(r.line, fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
                    }
                    r.extra?.invoke()
                }
                if (i < rows.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(SigLimeDim))
            }
        }
    }
}

/** 24 مربع: كل ساعة بلون نسبة النجاح؛ الساعة الحالية ليها إطار */
@Composable
internal fun HourStrip(hours: List<Double>) {
    val now = com.redteam.snitunnel.NetDiary.hourNow()
    // RTL: الصف بيبدأ من اليمين — نخلّي الساعات من الشمال لليمين زي الساعة
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        Column {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                hours.forEachIndexed { h, r ->
                    val c = when {
                        r < 0 -> Color.Transparent
                        r >= 0.5 -> SigLime.copy(alpha = (0.35f + 0.65f * r.toFloat()))
                        else -> BrandError.copy(alpha = (0.35f + 0.65f * (1 - r.toFloat())))
                    }
                    Box(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(2.dp)).background(c)
                        .border(if (h == now) 1.5.dp else 0.5.dp, if (h == now) SigText else SigLine, RoundedCornerShape(2.dp)))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                listOf("00", "06", "12", "18", "24").forEachIndexed { i, s ->
                    Text(s, style = MonoStyle, fontSize = 11.sp, color = SigMuted)
                    if (i < 4) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun Bar(f: Float, color: Color) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(SigLimeDim)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(f.coerceIn(0f, 1f)).background(color))
    }
}
