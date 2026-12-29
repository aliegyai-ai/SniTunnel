package com.redteam.snitunnel.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.ComboLife
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.delay

/**
 * 2.72 (#1): المرحلة 4 — «بيتأكد إنها شغّالة بجد». شريط 90 ثانية بيتملى،
 * و5 نقط (كل نقطة = موقع مختلف + تنزيل 200 كيلو) بتنوّر وهي بتعدّي.
 */
@Composable
fun VerifyBox(v: ConnectionHunter.Verify, modifier: Modifier = Modifier) {
    val frac by animateFloatAsState((v.sec.toFloat() / v.of.coerceAtLeast(1)).coerceIn(0f, 1f), tween(500), label = "verify")
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SigLimeDim.copy(alpha = 0.35f)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("المرحلة 4 · التأكيد", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = SigLime, modifier = Modifier.weight(1f))
            Text("${v.sec}/${v.of}s", style = MonoStyle.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                fontSize = 13.sp, color = SigLime)
        }
        Text(v.label, style = mono(v.label), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
            Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(SigLime))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // نقطة لكل موقع: ليموني = فتح، رمادي = لسه، أحمر = فشل
            repeat(5) { i ->
                val c = when {
                    i < v.sitesOk -> SigLime
                    i < v.sitesTried -> BrandError
                    else -> SigLine
                }
                Box(Modifier.size(8.dp).clip(CircleShape).background(c))
            }
            Spacer(Modifier.width(4.dp))
            Text("مواقع ${v.sitesOk}/5 · ${"%.1f".format(v.bytes / 1048576.0)} ميغابايت", fontSize = 13.sp, color = SigMuted)
        }
        Text(v.line, fontSize = 13.sp, color = SigMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 2.72 (#2 و#3): وانت متصل بطريقة مستكشف المسارات — التركيبة الشغّالة وبقالها قد إيه وعمرها المعتاد،
 * والاحتياطي (جاهز ولا بيتجرّب)، وآخر نقل تلقائي حصل.
 */
@Composable
fun ComboCard(modifier: Modifier = Modifier) {
    val live by ComboLife.live.collectAsState()
    if (live.current.isBlank()) return
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    SigCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("التركيبة العاملة", fontSize = 13.sp, color = SigMuted)
            Text(live.current, style = mono(live.current), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val up = if (live.since > 0) now - live.since else 0
            val bits = buildList {
                if (up > 0) add("تعمل منذ ${ComboLife.fmt(up)}")
                add(if (live.lifeMs > 0) "عمرها المعتاد هنا ~${ComboLife.fmt(live.lifeMs)}" else "أول مرة نعرف عمرها")
            }
            Text(bits.joinToString(" · "), fontSize = 13.sp, color = SigMuted)
            // عمرها لحد دلوقتي مقارنةً بالمعتاد
            if (live.lifeMs > 0 && up > 0) {
                val f by animateFloatAsState((up.toFloat() / live.lifeMs).coerceIn(0f, 1f), tween(600), label = "life")
                Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
                    Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(if (f >= 0.9f) BrandWarn else SigLime))
                }
            }
            HorizontalLine()
            val sb = live.standby
            val (dot, line) = when {
                live.standbyNote.isNotBlank() -> SigMuted to live.standbyNote
                sb != null && sb.ready(now) -> SigLime to "الاحتياطي جاهز: ${sb.label} (جُرِّب منذ ${ComboLife.fmt(now - sb.at).ifBlank { "قليلاً" }})"
                sb != null && !sb.ok -> BrandError to "فشل الاحتياطي ${sb.label} — سيُجرَّب الذي يليه"
                sb != null -> SigMuted to "الاحتياطي ${sb.label} يحتاج إلى إعادة التجربة"
                else -> SigMuted to "يُجهَّز الاحتياطي بعد أن يثبت الاتصال دقيقتين"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(8.dp))
                Text(line, fontSize = 13.sp, color = if (dot == SigLime) SigText else SigMuted, maxLines = 2)
            }
            if (live.lastSwitch.isNotBlank()) Text("↪ " + live.lastSwitch, fontSize = 13.sp, color = BrandWarn, maxLines = 2)
        }
    }
}

@Composable
private fun HorizontalLine() = Box(Modifier.fillMaxWidth().height(1.dp).background(SigLine))
