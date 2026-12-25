package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppHealth
import com.redteam.snitunnel.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 2.99.59 «صحة التطبيق» (problems.md #120): سطر لكل إعداد، واللي محتاج شغل فوق وليه زرار */
@Composable
fun HealthPanel(checks: List<AppHealth.Check>, exits: List<AppHealth.Exit>, open: (List<Intent>) -> Unit) {
    val bad = checks.count { it.st == AppHealth.St.BAD }
    SigCard(Modifier.fillMaxWidth(), border = if (bad > 0) BrandError else SigLime) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(when (bad) {
                0 -> "لا شيء في الهاتف يوقف الاتصال"
                1 -> "إعداد واحد يوقف الاتصال والشاشة مغلقة"
                2 -> "إعدادان يوقفان الاتصال والشاشة مغلقة"
                else -> "\u2066$bad\u2069 إعدادات توقف الاتصال والشاشة مغلقة"
            }, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(if (bad > 0) "اضغط الزر تحت كل إعداد لتصلحه." else "يعود الاتصال وحده إذا انقطعت الشبكة أو نام الهاتف.", fontSize = 13.sp, color = SigMuted)
        }
    }
    checks.sortedBy { when (it.st) { AppHealth.St.BAD -> 0; AppHealth.St.NOTE -> 1; else -> 2 } }.forEach { c ->
        val tone = when (c.st) { AppHealth.St.BAD -> BrandError; AppHealth.St.NOTE -> BrandWarn; else -> SigLime }
        SigCard(Modifier.fillMaxWidth(), border = if (c.st == AppHealth.St.BAD) BrandError else SigLine) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(when (c.st) { AppHealth.St.BAD -> "يحتاج إصلاحاً"; AppHealth.St.NOTE -> "يُستحسن"; else -> "✓ سليم" }, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = tone,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(tone.copy(alpha = 0.13f)).padding(horizontal = 8.dp, vertical = 2.dp))
                }
                Text(c.line, fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
                if (c.act.isNotEmpty() && c.st != AppHealth.St.OK) {
                    Spacer(Modifier.height(6.dp))
                    if (c.st == AppHealth.St.BAD) Button(onClick = { open(c.act) }, modifier = Modifier.fillMaxWidth()) { Text(c.button) }
                    else OutlinedButton(onClick = { open(c.act) }, modifier = Modifier.fillMaxWidth()) { Text(c.button) }
                }
            }
        }
    }
    SectionLabel("متى أُغلق التطبيق؟", Modifier.padding(top = 6.dp))
    SigCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (exits.isEmpty()) Text("لا شيء مسجّل على هذا الهاتف", fontSize = 13.sp, color = SigMuted)
            val f = remember { SimpleDateFormat("d/M HH:mm", Locale.US) }
            exits.forEach { e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(e.why, fontSize = 13.sp, color = if (e.forced) BrandError else SigText, modifier = Modifier.weight(1f))
                    Text("\u2066${f.format(Date(e.at))}\u2069", style = MonoStyle, fontSize = 13.sp, color = SigMuted)
                }
            }
        }
    }
}
