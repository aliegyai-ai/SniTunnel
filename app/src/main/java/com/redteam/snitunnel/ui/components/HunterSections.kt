package com.redteam.snitunnel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.ComboLife
import com.redteam.snitunnel.net.WifiHunter
import com.redteam.snitunnel.net.WifiHunterMath
import com.redteam.snitunnel.net.WifiScore
import com.redteam.snitunnel.ui.screens.SegmentedTabs
import com.redteam.snitunnel.ui.theme.*

/**
 * 2.99.52 (طلب علي): الصيّاد قسمين — «فودافون» (بيانات الجوال: يتجاوز الحجب) و«الواي فاي» (يلاقي الأسرع).
 * بيفتح على القسم بتاع الشبكة الحالية. [vodafone] = محتوى القسم الأول، وبياخد
 * «ينفع يبدأ دلوقتي؟» (على الواي فاي لأ: مفيش حجب بيانات جوال يتقاس).
 */
@Composable
fun HunterSections(serverKey: String?, vodafone: @Composable (Boolean) -> Unit) {
    val net = rememberNetState(notify = false)
    val ctx = LocalContext.current
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    // واي فاي طلع بيحجب الخادم = شغل القسم الأول، زي بيانات الجوال
    val wifiNow = remember(net.key, live.at) { WifiHunter.takes(ctx, net.key) }
    var tab by remember(wifiNow) { mutableStateOf(if (wifiNow) 1 else 0) }
    SegmentedTabs(listOf("فودافون", "الواي فاي"), tab) { tab = it }
    if (tab == 1) WifiHunterPanel(serverKey, net.key, WifiHunter.handles(net.key))
    else {
        if (wifiNow) Hint("هذا القسم يبحث عن طريق يتجاوز الحجب على بيانات الجوال. أوقف الواي فاي لاستخدامه.")
        vodafone(!wifiNow)
    }
}

private fun mbps(x: Double) = (if (x >= 100) "%.0f" else "%.1f").format(java.util.Locale.US, x) + " Mbps"
/** الأرقام والوحدات من الشمال لليمين جوه الجملة العربية */
private fun ltr(s: String) = "\u2066$s\u2069"

/** قسم «الواي فاي»: يبدأ/يوقف، والحكم، والطرق مرتّبة بسرعتها قدّام الخط المباشر */
@Composable
fun WifiHunterPanel(serverKey: String?, netKey: String, here: Boolean) {
    val ctx = LocalContext.current
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    val saved = remember(netKey, live.at) { WifiHunter.saved(ctx, netKey) }
    val s = if (live.running || live.netKey == netKey && (live.at > 0 || live.error != null)) live else saved ?: WifiHunter.State()
    var auto by remember { mutableStateOf(WifiHunter.auto(ctx)) }

    if (!here && !live.running) {
        Hint("هذا القسم يقارن سرعة الطرق على الواي فاي ويختار أسرعها. اتصل بشبكة واي فاي لاستخدامه.")
        return
    }
    if (s.running) {
        Text(s.status, fontSize = 13.sp, lineHeight = 18.sp)
        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
        Text("الاستهلاك: ${com.redteam.snitunnel.formatBytes(s.bytes)} · ${s.sec} ثانية", fontSize = 12.sp, color = SigMuted)
        s.best?.let { Text("الأسرع حتى الآن: ${ltr(it.way.label)} · ${ltr(mbps(it.mbps))}", fontSize = 12.sp, lineHeight = 17.sp, color = SigLime) }
    } else if (s.at > 0) {
        Text(WifiHunter.say(s.verdict), fontSize = 13.sp, lineHeight = 19.sp,
            color = if (s.verdict in setOf(WifiHunterMath.Verdict.FASTER, WifiHunterMath.Verdict.FULL_SPEED, WifiHunterMath.Verdict.ONLY)) SigLime else BrandWarn)
    } else if (s.error == null) {
        Hint("كل المواقع تعمل على الواي فاي لكن سرعتها تختلف. يقيس الصيّاد كل طرق خادمك خلال دقيقتين، ثم يستخدم أسرعها. الاستهلاك حتى 130 ميغابايت.")
    }
    s.error?.let { Text(it, fontSize = 12.sp, color = BrandError) }

    val rows = s.rows.take(if (s.running) 4 else 6)
    if (rows.isNotEmpty()) {
        val top = maxOf(rows.maxOf { it.mbps }, s.line?.mbps ?: 0.0)
        s.line?.let { WifiWayRow("الخط المباشر (من دون نفق)", it, top, SigMuted) }
        rows.forEach { WifiWayRow(it.way.label, it, top, if (it.way.id == s.best?.way?.id) SigLime else SigText) }
    }
    if (!s.running && s.at > 0) {
        val fast = WifiHunterMath.bySite(s.rows).filter { it.way.site.any(Char::isLetter) }.take(4)
        if (fast.isNotEmpty()) Text("أسرع المواقع هنا: " + fast.joinToString(" · ") { ltr(it.way.site) }, fontSize = 12.sp, lineHeight = 17.sp, color = SigMuted)
        val direct = s.sites.filter { it.second > 0 }
        if (direct.isNotEmpty()) Text("الخط المباشر من: " + direct.joinToString(" · ") { ltr("${it.first} ${mbps(it.second)}") },
            fontSize = 12.sp, lineHeight = 17.sp, color = SigMuted)
        Text("آخر قياس منذ ${ComboLife.fmt(maxOf(System.currentTimeMillis() - s.at, 60_000L))} · ${s.sec} ثانية · ${com.redteam.snitunnel.formatBytes(s.bytes)}",
            fontSize = 12.sp, color = SigMuted)
    }

    if (s.running) OutlinedButton(onClick = { WifiHunter.stop() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("أوقف القياس", color = BrandError)
    } else {
        if (s.best != null) Button(onClick = {
            if (!WifiHunter.connect(ctx)) android.widget.Toast.makeText(ctx, "اضغط زر الاتصال في الشاشة الرئيسية.", android.widget.Toast.LENGTH_LONG).show()
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Filled.Bolt, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text("اتصل بأسرع طريق")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.best != null) OutlinedButton(onClick = { serverKey?.let { WifiHunter.start(ctx, it, quick = true) } }, enabled = serverKey != null,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("فحص سريع") }
            Button(onClick = { serverKey?.let { WifiHunter.start(ctx, it) } }, enabled = serverKey != null,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(if (s.best != null) "ابحث من جديد" else "ابحث عن أسرع طريق") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("استخدم أسرع طريق تلقائياً على هذه الشبكة", fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(checked = auto, onCheckedChange = { auto = it; WifiHunter.setAuto(ctx, it) })
        }
    }
}

/** طريق واحد: اسمه وسرعته وزمن رده، وشريط بطول سرعته قدّام الأسرع */
@Composable
private fun WifiWayRow(name: String, w: WifiScore, top: Double, color: Color) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = mono(name), fontSize = 12.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(mbps(w.mbps) + if (w.stage >= 3 && w.respMs > 0) " · ${w.respMs.toInt()} ms" else "",
                style = MonoStyle.copy(textDirection = TextDirection.Ltr), fontWeight = FontWeight.Bold, fontSize = 12.sp, color = color, maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(SigLine)) {
            Box(Modifier.fillMaxWidth((w.mbps / maxOf(top, 0.1)).toFloat().coerceIn(0.01f, 1f)).fillMaxHeight().background(color))
        }
    }
}
