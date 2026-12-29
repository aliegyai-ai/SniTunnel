package com.redteam.snitunnel.ui.screens.workshop

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.LabConfig
import com.redteam.snitunnel.net.PayloadLab
import com.redteam.snitunnel.net.payload.EngineResult
import com.redteam.snitunnel.net.payload.Outcome
import com.redteam.snitunnel.net.payload.PayloadScript
import com.redteam.snitunnel.profile.ServerProfile

internal val GOOD = com.redteam.snitunnel.ui.theme.Tone.Teal
internal val BAD = com.redteam.snitunnel.ui.theme.Tone.Red
internal val WARN = com.redteam.snitunnel.ui.theme.Tone.Amber
internal val INFO = com.redteam.snitunnel.ui.theme.Tone.Blue
internal val MARK = com.redteam.snitunnel.ui.theme.Tone.Rust

internal fun labConfigOf(p: ServerProfile, payload: String = p.plPayload) = LabConfig(
    host = p.plHost.trim(), port = p.plPort, proxy = p.plProxy.trim(),
    useProxy = p.protocol.usesProxy, usePayload = p.protocol.usesPayload, useTls = p.protocol.usesTls,
    sni = p.plSni.trim(), tlsVersion = p.plTlsVersion, payload = payload,
    proxyUser = if (p.plProxyAuth) p.plProxyUser.trim() else "",
    proxyPass = if (p.plProxyAuth) p.plProxyPass.trim() else ""
)

internal fun LabConfig.targetText(): String = buildString {
    append(if (useProxy) "Proxy " else "")
    append("${target.first}:${target.second}")
    if (useTls) append(" · TLS ${sni.ifBlank { host }}")
}

/** لون وأيقونة كل تصنيف */
internal fun Outcome.color(): Color = when (this) {
    Outcome.REACHED_SSH -> GOOD
    Outcome.HTTP_OK -> INFO
    Outcome.REJECTED, Outcome.CF_ERROR -> WARN
    else -> BAD
}

internal fun Outcome.icon(): ImageVector = when (this) {
    Outcome.REACHED_SSH -> Icons.Outlined.CheckCircle
    Outcome.HTTP_OK -> Icons.Outlined.Info
    Outcome.REJECTED -> Icons.Outlined.Block
    Outcome.CF_ERROR -> Icons.Outlined.CloudOff
    Outcome.CARRIER_PAGE -> Icons.Outlined.Warning
    Outcome.RESET -> Icons.Outlined.LinkOff
    Outcome.TIMEOUT -> Icons.Outlined.HourglassBottom
    else -> Icons.Outlined.Error
}

/** شرح مين قطع وإيه تعمل — حسب التصنيف والمرحلة اللي وقف عندها */
internal fun explain(r: EngineResult): String {
    val lastOk = r.phases.lastOrNull { it.ok }?.name
    return when (r.outcome) {
        Outcome.REACHED_SSH -> "الطريق كامل يعمل حتى خادم SSH. تقدر تطبّق هذا الحمولة على الخادم."
        Outcome.HTTP_OK -> "الطلب عدّى ورجع ${r.code ?: ""}، لكن لا يوجد SSH خلفه. غالباً يقود Host أو المسار إلى مكان غير خادمك."
        Outcome.REJECTED -> when (r.code) {
            400 -> "400: الطلب مكتوب خطأً — تأكد أن آخره [crlf][crlf] وأن السطر الأول سليم."
            403 -> "403: رفض Cloudflare أو الخادم — غالباً Host لا يطابق SNI، أو النطاق غير مضاف."
            404 -> "404: المسار غير موجود — جرّب / أو /ws."
            405 -> "405: الطريقة (GET/POST…) غير مسموحة هنا."
            421 -> "421: Host وSNI مختلفان — Cloudflare يرفض ذلك."
            426 -> "426: الخادم يريد Upgrade: websocket."
            else -> "الردّ ${r.code ?: r.status}: وصل الطلب لكنه رُفض. قارن الترويسات بتجربة ناجحة."
        }
        Outcome.CF_ERROR -> "Cloudflare يعمل لكنه لا يصل إلى خادمك (${r.code}). تأكد أن nginx/ws80 يعملان على الخادم (لوحة الخادم)."
        Outcome.CARRIER_PAGE -> "الذي ردّ هو المشغّل لا الخادم (صفحة تحويل/باقة). هذا العنوان يُخطف — جرّب عنواناً أو منفذاً آخر."
        Outcome.RESET -> when (lastOk) {
            "TLS" -> "انقطع بعد مصافحة TLS وعند إرسال الحمولة — غالباً مرشّح يقرأ محتوى الطلب. جرّب التقسيم ([split]/[delay=N]) أو تغيير الترويسات."
            "TCP" -> "انقطع فور بدء TLS — غالباً مرشّح على SNI. جرّب SNI آخر أو Fragment."
            else -> "أُغلق الاتصال فجأة (RST) — في الغالب الشبكة هي التي قطعته."
        }
        Outcome.TIMEOUT -> when (lastOk) {
            null, "DNS" -> "لا يوجد رد على الاتصال نفسه — العنوان أو المنفذ محجوب."
            else -> "أُرسل الطلب ولم يردّ أحد — غالباً تبتلعه الشبكة. جرّب منفذاً أو تقسيماً آخر."
        }
        Outcome.TLS_FAIL -> "مصافحة TLS فشلت — جرّب SNI تاني، أو TLS 1.2."
        Outcome.TCP_FAIL -> "لا يوجد اتصال بهذا العنوان والمنفذ من هذه الشبكة."
        Outcome.DNS_FAIL -> "تعذّر حلّ الاسم — اكتب عنوان IP أو اسماً آخر."
        Outcome.ERROR -> r.error ?: "خطأ غير معروف."
    }
}

// ───────────────────────── المحرر الملوّن ─────────────────────────

/** تلوين: الرموز [..] وعلامات § وأسماء الهيدرز وطريقة الطلب — من غير ما يتغيّر النص */
internal class PayloadHighlight(private val token: Color, private val header: Color, private val method: Color) : VisualTransformation {
    private val tok = Regex("""\[[A-Za-z_][A-Za-z0-9_*]*(=[^\]\[]*)?]""")
    private val hdr = Regex("""(?:^|\[crlf]|\[lf])([A-Za-z][A-Za-z0-9-]*):""")
    private val mth = Regex("""(?:^|(?<=]))(GET|POST|PUT|PATCH|HEAD|OPTIONS|CONNECT|DELETE|PROPFIND|PURGE|TRACE)(?= )""")
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val b = AnnotatedString.Builder(s)
        hdr.findAll(s).forEach { m -> val g = m.groups[1]!!; b.addStyle(SpanStyle(color = header), g.range.first, g.range.last + 1) }
        mth.findAll(s).forEach { m -> val g = m.groups[1]!!; b.addStyle(SpanStyle(color = method, fontWeight = FontWeight.Bold), g.range.first, g.range.last + 1) }
        tok.findAll(s).forEach { m -> b.addStyle(SpanStyle(color = token), m.range.first, m.range.last + 1) }
        s.forEachIndexed { i, c -> if (c == '§') b.addStyle(SpanStyle(color = MARK, fontWeight = FontWeight.Bold), i, i + 1) }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }
}

@Composable
internal fun PayloadEditor(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, label: String = "الحمولة", minLines: Int = 4) {
    val cs = MaterialTheme.colorScheme
    val hl = remember(cs.primary, cs.tertiary) { PayloadHighlight(cs.primary, cs.tertiary, INFO) }
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        minLines = minLines, maxLines = 12, visualTransformation = hl,
        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
        modifier = Modifier.fillMaxWidth()
    )
}

/** يدخّل نص مكان المؤشر/التحديد */
internal fun TextFieldValue.insert(t: String): TextFieldValue {
    val s = selection
    val n = text.substring(0, s.min) + t + text.substring(s.max)
    return TextFieldValue(n, androidx.compose.ui.text.TextRange(s.min + t.length))
}

@Composable
internal fun TokenBar(onToken: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PayloadScript.KNOWN.forEach { (t, desc) ->
            SuggestionChip(onClick = { onToken(t) }, label = { Text(t, fontFamily = FontFamily.Monospace, fontSize = 13.sp) })
        }
    }
}

@Composable
internal fun IssueList(issues: List<PayloadLab.Issue>) {
    if (issues.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CheckCircle, null, tint = GOOD, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp)); Text("لا يوجد أخطاء ظاهرة.", fontSize = 13.sp)
        }
    } else issues.forEach { i ->
        Row(verticalAlignment = Alignment.Top) {
            Icon(when (i.level) {
                PayloadLab.Level.ERROR -> Icons.Outlined.Error; PayloadLab.Level.WARN -> Icons.Outlined.Warning; else -> Icons.Outlined.Info
            }, null, tint = when (i.level) {
                PayloadLab.Level.ERROR -> BAD; PayloadLab.Level.WARN -> WARN; else -> MaterialTheme.colorScheme.onSurfaceVariant
            }, modifier = Modifier.size(16.dp).padding(top = 2.dp))
            Spacer(Modifier.width(6.dp)); Text(i.text, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun MonoBox(text: String, maxLines: Int = 40) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp)) {
        Text(text.ifBlank { "(فارغ)" }, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = maxLines, lineHeight = 19.sp)
    }
}

// ───────────────────────── النتيجة ─────────────────────────

@Composable
internal fun VerdictBanner(r: EngineResult) {
    val c = r.outcome.color()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.copy(alpha = 0.12f)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(r.outcome.icon(), null, tint = c, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(r.verdict, fontWeight = FontWeight.Bold, color = c, modifier = Modifier.weight(1f))
            Text("\u2066${r.totalMs} ms\u2069", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(explain(r), fontSize = 13.sp)
        r.connectedAddr?.let { Text("العنوان الفعلي: $it", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** الخط الزمني: كل مرحلة بوقتها، وشريط بيوضح أنهي مرحلة خدت الوقت */
@Composable
internal fun Timeline(r: EngineResult) {
    val total = r.totalMs.coerceAtLeast(1)
    var prev = 0L
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        r.phases.forEach { ph ->
            val dur = (ph.atMs - prev).coerceAtLeast(0); prev = ph.atMs
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (ph.ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null,
                    tint = if (ph.ok) GOOD else BAD, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(ph.name, fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.width(92.dp))
                Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((dur.toFloat() / total).coerceIn(0.02f, 1f))
                        .background(if (ph.ok) GOOD.copy(alpha = 0.7f) else BAD.copy(alpha = 0.7f)))
                }
                Spacer(Modifier.width(6.dp))
                Text("+\u2066${dur} ms\u2069", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(62.dp))
            }
            if (ph.detail.isNotBlank()) Text(ph.detail, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 22.dp), maxLines = 2)
        }
    }
}

@Composable
internal fun ResultView(r: EngineResult, onPin: (() -> Unit)? = null) {
    var showRaw by remember(r) { mutableStateOf(r.outcome != Outcome.REACHED_SSH) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        VerdictBanner(r)
        Text("الخط الزمني", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Timeline(r)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "إخفاء الرد" else "عرض الرد كامل") }
            Spacer(Modifier.weight(1f))
            if (onPin != null) TextButton(onClick = onPin) {
                Icon(Icons.Outlined.PushPin, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("ثبّت للمقارنة")
            }
        }
        if (showRaw) {
            r.headers?.let { Text("الترويسات", fontSize = 13.sp, fontWeight = FontWeight.Medium); MonoBox(it) }
            r.sshBanner?.let { Text("بانر SSH", fontSize = 13.sp, fontWeight = FontWeight.Medium); MonoBox(it, 2) }
            r.body?.takeIf { it.isNotBlank() }?.let { Text("أول جزء من الجسم", fontSize = 13.sp, fontWeight = FontWeight.Medium); MonoBox(it, 15) }
            if (r.headers == null && r.sshBanner == null && r.body.isNullOrBlank())
                Hint2("لا يوجد رد HTTP — الاتصال وقف قبل ما الخادم يرد.")
        }
    }
}

@Composable
internal fun Hint2(t: String) = Text(t, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** مقارنة نتيجتين جنب بعض: التصنيف، الوقت، كل مرحلة، والهيدرز المختلفة */
@Composable
internal fun CompareView(a: Pair<String, EngineResult>, b: Pair<String, EngineResult>) {
    val (pa, ra) = a; val (pb, rb) = b
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Cell("المثبّتة", ra, Modifier.weight(1f)); Spacer(Modifier.width(8.dp)); Cell("الحالية", rb, Modifier.weight(1f))
        }
        val names = (ra.phases.map { it.name } + rb.phases.map { it.name }).distinct()
        names.forEach { n ->
            val x = ra.phases.firstOrNull { it.name == n }; val y = rb.phases.firstOrNull { it.name == n }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(n, fontSize = 13.sp, modifier = Modifier.width(92.dp))
                PhaseCell(x, Modifier.weight(1f)); PhaseCell(y, Modifier.weight(1f))
            }
        }
        val ha = headerSet(ra.headers); val hb = headerSet(rb.headers)
        val onlyA = ha - hb; val onlyB = hb - ha
        if (onlyA.isNotEmpty() || onlyB.isNotEmpty()) {
            Text("ترويسات الردّ المختلفة", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            MonoBox((onlyA.map { "- $it" } + onlyB.map { "+ $it" }).joinToString("\n"), 20)
        }
        val diff = payloadDiff(pa, pb)
        if (diff.isNotBlank()) { Text("الفرق في الحمولة", fontSize = 13.sp, fontWeight = FontWeight.Medium); MonoBox(diff, 20) }
    }
}

@Composable
private fun Cell(title: String, r: EngineResult, m: Modifier) {
    Column(m.clip(RoundedCornerShape(14.dp)).background(r.outcome.color().copy(alpha = 0.12f)).padding(8.dp)) {
        Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(r.verdict, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = r.outcome.color(), maxLines = 2)
        Text("\u2066${r.totalMs} ms\u2069", fontSize = 13.sp)
    }
}

@Composable
private fun PhaseCell(p: com.redteam.snitunnel.net.payload.Phase?, m: Modifier) {
    Text(if (p == null) "—" else (if (p.ok) "✓ " else "✗ ") + "\u2066${p.atMs} ms\u2069", fontSize = 13.sp,
        color = if (p == null) MaterialTheme.colorScheme.onSurfaceVariant else if (p.ok) GOOD else BAD, modifier = m)
}

private fun headerSet(h: String?): Set<String> = h.orEmpty().split("\r\n", "\n").map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("HTTP/") && !it.lowercase().startsWith("date:") && !it.lowercase().startsWith("cf-ray:") }.toSet()

/** فرق بسيط بالسطور (السطور مفصولة بـ [crlf]) */
internal fun payloadDiff(a: String, b: String): String {
    if (a == b) return ""
    val la = a.split("[crlf]"); val lb = b.split("[crlf]")
    return (la.filter { it !in lb }.map { "- $it" } + lb.filter { it !in la }.map { "+ $it" }).joinToString("\n")
}
