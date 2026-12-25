package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.NumberHunt
import com.redteam.snitunnel.net.UploadPacer
import com.redteam.snitunnel.ui.screens.ago
import com.redteam.snitunnel.ui.theme.*

/** «ابحث حول عنوان» (2.99.64، problems.md #127): يلصق أي عنوان Cloudflare. فاضي = [fastest] (أسرع عنوان معروف على الشبكة دي) */
@Composable
internal fun AroundField(text: String, center: String?, fastest: String?, set: (String) -> Unit) {
    val bad = text.isNotBlank() && center == null
    OutlinedTextField(value = text, onValueChange = { set(it.take(40)) }, label = { Text("ابحث حول عنوان") }, singleLine = true, isError = bad,
        placeholder = { Text(fastest ?: "مثال: 104.16.0.1", style = mono("0").copy(textDirection = TextDirection.Ltr)) },
        textStyle = mono("0").copy(textDirection = TextDirection.Ltr, fontSize = 16.sp),
        supportingText = { Text(when {
            bad -> "هذا ليس عنواناً رقمياً من Cloudflare."
            text.isBlank() && fastest != null -> "اتركه فارغاً ليبدأ من أسرع عنوان معروف على هذه الشبكة."
            text.isBlank() -> "الصق عنواناً سريعاً تعرفه، أو اتركه فارغاً ليبحث تلقائياً."
            else -> "يبدأ بهذا العنوان، ثم جيرانه، ثم المجموعات القريبة منه."
        }, fontSize = 13.sp, lineHeight = 19.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
}

private fun grouped(n: Int) = "%,d".format(java.util.Locale.US, n)

/** الدواير التلاتة، وتحتها كل مجموعة: اتجرّب منها كام، ونجح كام، وأسرع واحد فيها */
@Composable
internal fun GroupsCard(circles: List<NumberHunt.Circle>, rows: List<NumberHunt.Row>, center: String = "") {
    if (rows.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp); val few = 6
    Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("أين يبحث؟", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (center.isNotBlank()) Text("حول ${ltr(center)}", fontSize = 13.sp, color = SigMuted)
        circles.forEach { c ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(when (c.ring) { NumberHunt.Ring.SAME -> "المجموعة نفسها"; NumberHunt.Ring.NEAR -> "المجموعات القريبة"; NumberHunt.Ring.FAR -> "باقي Cloudflare" }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("جُرّب ${ltr(grouped(c.tried))} من ${ltr(grouped(c.of))} · نجح ${c.fast}", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
                }
                Speed(c.best)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(SigLine))
        Row(Modifier.fillMaxWidth()) {
            Text("المجموعة", fontSize = 13.sp, color = SigMuted, modifier = Modifier.weight(1f))
            Head("جُرّب"); Head("نجح"); Text("أسرعها", fontSize = 13.sp, color = SigMuted, textAlign = TextAlign.Left, modifier = Modifier.width(72.dp))
        }
        (if (all) rows.take(60) else rows.take(few)).forEach { r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).semantics(mergeDescendants = true) { contentDescription = "المجموعة ${r.net}: جُرّب ${r.tried}، نجح ${r.fast}، أسرعها ${f1(r.best)}" }, verticalAlignment = Alignment.CenterVertically) {
                SiteText(r.net, 13, if (r.fast > 0) SigText else SigMuted, Modifier.weight(1f))
                Num(r.tried, false); Num(r.fast, r.fast > 0); Speed(r.best)
            }
        }
        if (rows.size > few) TextButton(onClick = { all = !all }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (all) "أظهر أول $few فقط" else "اعرض باقي المجموعات (${minOf(rows.size, 60) - few})") }
    }
}
@Composable private fun Head(t: String) = Text(t, fontSize = 13.sp, color = SigMuted, textAlign = TextAlign.Center, modifier = Modifier.width(48.dp))
@Composable private fun Num(n: Int, on: Boolean) = Text("$n", style = MonoStyle, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = if (on) SigLime else SigMuted, textAlign = TextAlign.Center, modifier = Modifier.width(48.dp))
@Composable private fun Speed(m: Double) = Text(if (m > 0) f1(m) else "—", style = MonoStyle, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (m >= com.redteam.snitunnel.net.WifiHunterMath.GOOD) SigText else SigMuted, textAlign = TextAlign.Left, modifier = Modifier.width(72.dp))

/** «منظّم الرفع» (2.99.64، problems.md #126): مفتاحه، وهو بيعمل إيه دلوقتي، والفرق اللي اتقاس على الخط ده */
@Composable
fun PacerCard() {
    val ctx = LocalContext.current
    val u by UploadPacer.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { UploadPacer.load(ctx) }
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(SigSurface).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(u.on, role = Role.Switch) { UploadPacer.setEnabled(ctx, it) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("منظّم الرفع", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("يمرّر رفع التطبيقات بانتظام على الواي فاي حتى لا يبطئ التنزيل. لا يوقف أي تطبيق.", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
            }
            Switch(checked = u.on, onCheckedChange = null)
        }
        if (!u.on) return@Column
        Text(when {
            u.proving -> "يقيس الفرق الآن…"
            u.active && u.up > 0 -> "ينظّم الرفع الآن عند ${ltr("${f1(u.up)} Mbps")}."
            u.active -> "يقيس سعة الرفع في خطك…"
            u.running -> "جاهز. لا يوجد رفع كبير الآن."
            else -> "يعمل تلقائياً عند الاتصال، وأثناء البحث."
        }, fontSize = 14.sp, lineHeight = 21.sp, fontWeight = if (u.active) FontWeight.SemiBold else FontWeight.Normal, color = if (u.active) SigLime else SigMuted)
        u.proof?.let { p ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Night).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("سرعة التنزيل وتطبيق يرفع · قيس ${ago(p.at)}", fontSize = 13.sp, lineHeight = 19.sp, color = SigLimeDim)
                Row(Modifier.fillMaxWidth()) {
                    Side("دون المنظّم", p.before, p.beforeMs, false, Modifier.weight(1f)); Side("معه", p.after, p.afterMs, p.after > p.before, Modifier.weight(1f))
                }
            }
        }
        if (u.outside.isNotEmpty()) Text("من «خارج التمويه»: ${u.outside.joinToString("، ")}. يُنظَّم رفعها وتبقى بعنوانك الحقيقي.", fontSize = 13.sp, lineHeight = 19.sp, color = SigMuted)
        if (u.needUsage) {
            Text("تطبيق من «خارج التمويه» يرفع الآن. لتنظيم رفعه يحتاج التطبيق إلى معرفة أيها يرفع، عبر إذن «الوصول إلى بيانات الاستخدام».", fontSize = 13.sp, lineHeight = 19.sp, color = BrandWarn)
            OutlinedButton(onClick = { openUsageAccess(ctx) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("افتح صفحة الإذن") }
        }
    }
}

@Composable
private fun Side(name: String, mbps: Double, ms: Int, win: Boolean, m: Modifier) = Column(m) {
    Text(name, fontSize = 13.sp, color = SigLimeDim)
    Text(ltr("${f1(mbps)} Mbps"), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (win) Gold else NightText)
    Text("زمن الرد ${ltr("$ms ms")}", fontSize = 13.sp, color = SigLimeDim)
}

private fun openUsageAccess(ctx: android.content.Context) {
    val i = android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)
    runCatching { ctx.startActivity(android.content.Intent(i).setData(android.net.Uri.parse("package:${ctx.packageName}"))) }.onFailure { runCatching { ctx.startActivity(i) } }
}
