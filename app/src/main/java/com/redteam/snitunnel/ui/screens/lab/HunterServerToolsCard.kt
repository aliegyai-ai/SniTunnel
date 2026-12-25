package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.HunterServerTools
import com.redteam.snitunnel.net.ServerShell
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandSuccess
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * كارت «أدوات الصيّاد على السيرفر» (2.70): Nmap وNuclei وtcpdump.
 * مفيش حاجة بتتثبّت من غير ما تضغط وتوافق في رسالة بتقول بالظبط إيه اللي هيتثبّت.
 */
@Composable
internal fun HunterServerToolsCard(sh: ServerShell) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var st by com.redteam.snitunnel.ui.components.rememberKept<HunterServerTools.Status?>("HunterServerTools.st") { null }
    var busy by com.redteam.snitunnel.ui.components.rememberKept<String?>("HunterServerTools.busy") { null }
    var msg by com.redteam.snitunnel.ui.components.rememberKept<String?>("HunterServerTools.msg") { null }
    var confirmInstall by com.redteam.snitunnel.ui.components.rememberKept("HunterServerTools.confirmInstall") { false }
    var confirmReality by com.redteam.snitunnel.ui.components.rememberKept("HunterServerTools.confirmReality") { false }
    var reality by com.redteam.snitunnel.ui.components.rememberKept<List<Pair<String, String>>?>("HunterServerTools.reality") { null }
    var confirmRemove by com.redteam.snitunnel.ui.components.rememberKept("HunterServerTools.confirmRemove") { false }

    /** 2.72: بينفّذ ويرجّع الناتج — ولو الأمر نفسه وقع (الجلسة اتقفلت مثلاً) بيسجّل السبب ويرجّع "" */
    suspend fun run(step: String, cmd: String, t: Long): String = withContext(Dispatchers.IO) {
        runCatching { sh.execRoot(cmd, t) }.fold(
            { r -> if (r.code == null) com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", step, com.redteam.snitunnel.net.ServerFail.exec(r, timeoutSec = t) ?: ""); r.out },
            { e -> com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", step, com.redteam.snitunnel.net.ServerFail.of(e)); "" })
    }

    suspend fun refresh() {
        st = withContext(Dispatchers.IO) {
            runCatching { HunterServerTools.parseStatus(sh.execRoot(HunterServerTools.statusCmd()).out) }
                .onFailure { com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "قراءة المتثبّت", com.redteam.snitunnel.net.ServerFail.of(it)) }.getOrNull()
        }
    }
    LaunchedEffect(Unit) { refresh() }

    SectionCard("أدوات الصيّاد على الخادم", Icons.Filled.AutoAwesome,
        subtitle = "Nmap وNuclei وtcpdump وiperf3 وRealiTLScanner — تساعد الصيّاد على معرفة حال الخادم وما يصل إليه") {
        val s = st
        if (s == null) Hint(if (busy == null) "جارٍ فحص المثبَّت…" else "")
        else {
            fun mark(b: Boolean) = if (b) "✓" else "✗"
            Text("Nmap ${mark(s.nmap)} · Nuclei ${mark(s.nuclei)} · tcpdump ${mark(s.tcpdump)} · iperf3 ${mark(s.iperf)} · " +
                "RealiTLScanner ${if (s.arch.isNotBlank() && s.arch != "x86_64") "— (الخادم ${s.arch})" else mark(s.rts)} · قوالب ${s.templates}" +
                (if (s.sizeMb > 0) " · ${s.sizeMb} ميغابايت" else ""), fontSize = 13.sp)
        }
        Hint("يستخدمها الصيّاد بعد أن يجد طريقة تعمل: tcpdump لكي «يشاهد الخادم» (أي منفذ يصله من شبكتك)، " +
            "وNmap وNuclei يعملان في الخلفية كل 6 ساعات (بقوالب فحص الشهادات فقط) وتؤخّر نتيجتهما الطرق التي خدمتها متوقفة، " +
            "وiperf3 يقيس سرعة الطريق الناجح (3 ميغابايت). أما RealiTLScanner فيبحث عن أسماء تصلح لـ Reality بجوار الخادم — بالزر فقط.")
        msg?.let { Text(it, fontSize = 13.sp, color = if (it.contains("✓")) BrandSuccess else BrandWarn) }
        busy?.let {
            Text(it, fontSize = 13.sp, color = BrandWarn)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (busy == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { confirmInstall = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp))
                Text(if (s?.nmap == true && s.nuclei && s.tcpdump && s.iperf) "أعد التثبيت" else "ثبّت")
            }
            if (s != null && (s.nmap || s.nuclei)) OutlinedButton(onClick = { confirmRemove = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Delete, null); Spacer(Modifier.width(6.dp)); Text("شيل")
            }
        }
        if (busy == null && s?.rts == true) OutlinedButton(onClick = { confirmReality = true }, modifier = Modifier.fillMaxWidth()) {
            Text("دوّر على أسماء Reality")
        }
        reality?.let { r ->
            if (r.isEmpty()) Hint("لم يجد RealiTLScanner أسماءً تصلح بجوار الخادم.")
            else {
                Text("أسماء تصلح لـ Reality (✓ = الاسم يمرّ على شبكتك الآن):", fontSize = 13.sp)
                r.take(12).forEach { (n, m) -> Text("$m $n", fontSize = 13.sp, color = if (m == "✓") BrandSuccess else BrandWarn) }
                Hint("هذه اقتراحات فقط — تغيير اسم Reality على الخادم خطوة مستقلة.")
            }
        }
    }

    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("تثبيت أدوات الصيّاد على الخادم؟") },
        text = { Text(
            "سيُنفَّذ على الخادم:\n" +
            "• apt-get install nmap tcpdump unzip iperf3 (من مستودع التوزيعة الرسمي)\n" +
            "• Nuclei ${HunterServerTools.NUCLEI_VER} من صفحة إصداراته الرسمية على GitHub، مع التحقق من بصمة الملف (SHA-256) قبل فكّه، في /opt/snt-tools\n" +
            "• 7 قوالب فحص شهادات من داخل التطبيق في /root/.snt-hunter\n" +
            "• RealiTLScanner ${HunterServerTools.RTS_VER} (إن كان الخادم x86_64): ملف من داخل التطبيق (مبني من مصدره الرسمي) يُرفع ويُتحقق ببصمته في /opt/snt-tools\n\n" +
            "لا يعمل iperf3 كخدمة دائمة — يشغّله الصيّاد 25 ثانية على 127.0.0.1 فقط وقت القياس.\n" +
            "المساحة: حوالي 150–200 ميغابايت (يلزم 1 جيجابايت فارغ). التنزيل على الخادم نفسه، لا من باقتك. " +
            "لا يغيّر أي إعداد ولا يفتح منافذ.") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; msg = null; busy = "جارٍ التثبيت على الخادم… (قد يستغرق بضع دقائق)"
            scope.launch {
                val out = run("التثبيت", HunterServerTools.installCmd(), 600)
                if (out.contains("OK")) {
                    busy = "جارٍ رفع القوالب…"
                    var tplWhy: String? = null
                    val ok = withContext(Dispatchers.IO) {
                        HunterServerTools.templateCmds(ctx).all { c ->
                            val r = runCatching { sh.execRoot(c, 30) }
                            com.redteam.snitunnel.net.ServerFail.check(ctx, "أدوات الصيّاد", "رفع القوالب", r.getOrNull(), r.exceptionOrNull(), 30)
                                ?.also { tplWhy = it } == null
                        }
                    }
                    busy = "جارٍ رفع RealiTLScanner…"
                    val rts = withContext(Dispatchers.IO) { runCatching { HunterServerTools.installRts(ctx, sh) }
                        .getOrElse { e -> com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "رفع RealiTLScanner", com.redteam.snitunnel.net.ServerFail.of(e)); "UPFAIL" } }
                    msg = (if (ok) "تم التثبيت ✓ — سيستخدمها الصيّاد في المرة القادمة التي يجد فيها طريقة"
                        else "تم التثبيت، لكن رفع القوالب لم يكتمل (${tplWhy?.substringAfter(": ") ?: "سبب غير معروف"}) — اضغط «أعد التثبيت».") +
                        when (rts) { "OK", "NOARCH" -> ""; else -> "\nRealiTLScanner: " + HunterServerTools.explain(rts).also {
                            com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "RealiTLScanner", it) } }
                } else msg = com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "التثبيت", HunterServerTools.explain(out)).substringAfter(": ")
                busy = null; refresh()
            }
        }) { Text("ثبّت") } },
        dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("إلغاء") } }
    )

    if (confirmReality) AlertDialog(
        onDismissRequest = { confirmReality = false },
        title = { Text("تدوير على أسماء Reality؟") },
        text = { Text("سيفحص RealiTLScanner العناوين المجاورة للخادم (نفس /24، المنفذ 443) ويجلب أسماء المواقع التي تدعم TLS 1.3 وh2.\n\n" +
            "• بطيء عن قصد: خيطين بس، 5 دقائق بالكتير.\n" +
            "• ⚠ ينبّه صاحب الأداة إلى أن الفحص من خادم سحابي قد يجعل مزوّد الخادم يضع علامة عليه. لذلك لا يعمل إلا عند الضغط.\n" +
            "• لا يغيّر أي إعداد على الخادم.") },
        confirmButton = { TextButton(onClick = {
            confirmReality = false; msg = null; reality = null; busy = "RealiTLScanner يفحص بجوار الخادم… (5 دقائق كحدٍّ أقصى)"
            scope.launch {
                val out = run("فحص Reality", HunterServerTools.rtsScanCmd(), 330)
                when {
                    out.contains("NOIP") -> msg = com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "فحص Reality", "تعذّر معرفة عنوان الخادم العام منه.").substringAfter(": ")
                    out.contains("NORTS") -> msg = com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "فحص Reality", "RealiTLScanner غير مثبّت — اضغط «أعد التثبيت».").substringAfter(": ")
                    out.isBlank() -> msg = "لم ينتهِ الفحص — انظر السبب في السجلات (أدوات الصيّاد)."
                    else -> {
                        val names = HunterServerTools.parseRts(out)
                        busy = "جارٍ تجربة الأسماء من شبكتك (Xray TLS ping)…"
                        reality = withContext(Dispatchers.IO) {
                            names.take(12).map { n ->
                                val ip = runCatching { java.net.InetAddress.getByName(n).hostAddress }.getOrNull()
                                val r = ip?.let { com.redteam.snitunnel.net.ToolBox.tlsPing(ctx, it, n) }
                                n to (if (r == com.redteam.snitunnel.net.ToolBox.Tls.OK || r == com.redteam.snitunnel.net.ToolBox.Tls.CERT) "✓" else "✗")
                            }.sortedBy { it.second != "✓" }
                        }
                        com.redteam.snitunnel.net.ToolBox.Log.set("RealiTLScanner (الخادم)", com.redteam.snitunnel.net.ToolBox.St.OK,
                            "وجد ${names.size} اسماً، ${reality?.count { it.second == "✓" } ?: 0} يمرّ على شبكتك")
                    }
                }
                busy = null
            }
        }) { Text("ابدأ") } },
        dismissButton = { TextButton(onClick = { confirmReality = false }) { Text("إلغاء") } }
    )

    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("إزالة أدوات الصيّاد من الخادم؟") },
        text = { Text("سيُحذف /opt/snt-tools و/root/.snt-hunter (Nuclei وRealiTLScanner والقوالب والنتائج) وستُزال Nmap وiperf3. أما tcpdump وunzip فيبقيان. " +
            "سيواصل الصيّاد عمله طبيعياً بدونها.") },
        confirmButton = { TextButton(onClick = {
            confirmRemove = false; msg = null; busy = "جارٍ الإزالة…"
            scope.launch {
                val out = run("الشيل", HunterServerTools.removeCmd(), 120)
                msg = if (out.contains("OK")) "تمت الإزالة ✓"
                    else com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "الشيل", com.redteam.snitunnel.net.ServerFail.hint(out) ?: if (out.isBlank()) "لا يوجد رد من الخادم" else com.redteam.snitunnel.net.ServerFail.tail(out)).substringAfter(": ")
                busy = null; refresh()
            }
        }) { Text("شيل") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("إلغاء") } }
    )
}
