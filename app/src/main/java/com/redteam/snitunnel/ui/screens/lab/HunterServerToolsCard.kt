package com.redteam.snitunnel.ui.screens.lab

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

    SectionCard("أدوات الصيّاد على السيرفر", Icons.Filled.AutoAwesome,
        subtitle = "Nmap وNuclei وtcpdump وiperf3 وRealiTLScanner — بيساعدوا الصيّاد يعرف السيرفر شغّال وإيه اللي بيوصله") {
        val s = st
        if (s == null) Hint(if (busy == null) "بيشوف المتثبّت…" else "")
        else {
            fun mark(b: Boolean) = if (b) "✓" else "✗"
            Text("Nmap ${mark(s.nmap)} · Nuclei ${mark(s.nuclei)} · tcpdump ${mark(s.tcpdump)} · iperf3 ${mark(s.iperf)} · " +
                "RealiTLScanner ${if (s.arch.isNotBlank() && s.arch != "x86_64") "— (السيرفر ${s.arch})" else mark(s.rts)} · قوالب ${s.templates}" +
                (if (s.sizeMb > 0) " · ${s.sizeMb} ميجا" else ""), fontSize = 12.sp)
        }
        Hint("الصيّاد بيستخدمهم بعد ما يلاقي طريقة شغالة: tcpdump عشان «السيرفر شاهد» (أنهي بورت بيوصله من شبكتك)، " +
            "وNmap وNuclei بيشتغلوا في الخلفية كل 6 ساعات (بقوالب فحص الشهادات بس) ونتيجتهم بتأخّر الطرق اللي خدمتها واقفة، " +
            "وiperf3 بيقيس سرعة الطريق الناجح (3 ميجا). RealiTLScanner بيدوّر على أسماء تنفع لـ Reality جنب السيرفر — بالزرار بس.")
        msg?.let { Text(it, fontSize = 12.sp, color = if (it.contains("✓")) BrandSuccess else BrandWarn) }
        busy?.let {
            Text(it, fontSize = 12.sp, color = BrandWarn)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (busy == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { confirmInstall = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp))
                Text(if (s?.nmap == true && s.nuclei && s.tcpdump && s.iperf) "ثبّت تاني" else "ثبّت")
            }
            if (s != null && (s.nmap || s.nuclei)) OutlinedButton(onClick = { confirmRemove = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Delete, null); Spacer(Modifier.width(6.dp)); Text("شيل")
            }
        }
        if (busy == null && s?.rts == true) OutlinedButton(onClick = { confirmReality = true }, modifier = Modifier.fillMaxWidth()) {
            Text("دوّر على أسماء Reality")
        }
        reality?.let { r ->
            if (r.isEmpty()) Hint("RealiTLScanner مالقاش أسماء تنفع جنب السيرفر.")
            else {
                Text("أسماء تنفع لـ Reality (✓ = الاسم بيعدّي على شبكتك دلوقتي):", fontSize = 12.sp)
                r.take(12).forEach { (n, m) -> Text("$m $n", fontSize = 12.sp, color = if (m == "✓") BrandSuccess else BrandWarn) }
                Hint("دي اقتراحات بس — تغيير اسم Reality على السيرفر خطوة لوحدها.")
            }
        }
    }

    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("تثبيت أدوات الصيّاد على السيرفر؟") },
        text = { Text(
            "هيتنفّذ على السيرفر:\n" +
            "• apt-get install nmap tcpdump unzip iperf3 (من مستودع التوزيعة الرسمي)\n" +
            "• Nuclei ${HunterServerTools.NUCLEI_VER} من صفحة إصداراته الرسمية على GitHub، وبيتأكد من بصمة الملف (SHA-256) قبل ما يتفك، في /opt/snt-tools\n" +
            "• 7 قوالب فحص شهادات من جوه التطبيق في /root/.snt-hunter\n" +
            "• RealiTLScanner ${HunterServerTools.RTS_VER} (لو السيرفر x86_64): ملف من جوه التطبيق (مبني من مصدره الرسمي) بيترفع ويتأكد ببصمته في /opt/snt-tools\n\n" +
            "iperf3 مابيشتغلش كخدمة دايمة — الصيّاد بيشغّله 25 ثانية على 127.0.0.1 بس وقت القياس.\n" +
            "المساحة: حوالي 150–200 ميجا (لازم 1 جيجا فاضية). التنزيل على السيرفر نفسه، مش من باقتك. " +
            "مابيغيّرش أي إعداد ولا بيفتح بورتات.") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; msg = null; busy = "بيثبّت على السيرفر… (ممكن ياخد كام دقيقة)"
            scope.launch {
                val out = run("التثبيت", HunterServerTools.installCmd(), 600)
                if (out.contains("OK")) {
                    busy = "بيرفع القوالب…"
                    var tplWhy: String? = null
                    val ok = withContext(Dispatchers.IO) {
                        HunterServerTools.templateCmds(ctx).all { c ->
                            val r = runCatching { sh.execRoot(c, 30) }
                            com.redteam.snitunnel.net.ServerFail.check(ctx, "أدوات الصيّاد", "رفع القوالب", r.getOrNull(), r.exceptionOrNull(), 30)
                                ?.also { tplWhy = it } == null
                        }
                    }
                    busy = "بيرفع RealiTLScanner…"
                    val rts = withContext(Dispatchers.IO) { runCatching { HunterServerTools.installRts(ctx, sh) }
                        .getOrElse { e -> com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "رفع RealiTLScanner", com.redteam.snitunnel.net.ServerFail.of(e)); "UPFAIL" } }
                    msg = (if (ok) "اتثبّت ✓ — الصيّاد هيستخدمهم المرة الجاية اللي يلاقي فيها طريقة"
                        else "اتثبّت، بس رفع القوالب ماكملش (${tplWhy?.substringAfter(": ") ?: "سبب غير معروف"}) — اضغط «ثبّت تاني».") +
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
        text = { Text("RealiTLScanner هيفحص العناوين اللي جنب السيرفر (نفس الـ /24، بورت 443) ويجيب أسماء المواقع اللي بتدعم TLS 1.3 وh2.\n\n" +
            "• بطيء عن قصد: خيطين بس، 5 دقايق بالكتير.\n" +
            "• ⚠ صاحب الأداة بينبّه إن الفحص من سيرفر في الكلاود ممكن مزوّد السيرفر يعلّم عليه. عشان كده مابيشتغلش غير لما تضغط.\n" +
            "• مابيغيّرش أي إعداد على السيرفر.") },
        confirmButton = { TextButton(onClick = {
            confirmReality = false; msg = null; reality = null; busy = "RealiTLScanner بيفحص جنب السيرفر… (5 دقايق بالكتير)"
            scope.launch {
                val out = run("فحص Reality", HunterServerTools.rtsScanCmd(), 330)
                when {
                    out.contains("NOIP") -> msg = com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "فحص Reality", "ماقدرتش أعرف عنوان السيرفر العام منه.").substringAfter(": ")
                    out.contains("NORTS") -> msg = com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "فحص Reality", "RealiTLScanner مش متثبّت — اضغط «ثبّت تاني».").substringAfter(": ")
                    out.isBlank() -> msg = "الفحص ماخلصش — شوف السبب في Logs (أدوات الصيّاد)."
                    else -> {
                        val names = HunterServerTools.parseRts(out)
                        busy = "بيجرّب الأسماء من شبكتك (Xray TLS ping)…"
                        reality = withContext(Dispatchers.IO) {
                            names.take(12).map { n ->
                                val ip = runCatching { java.net.InetAddress.getByName(n).hostAddress }.getOrNull()
                                val r = ip?.let { com.redteam.snitunnel.net.ToolBox.tlsPing(ctx, it, n) }
                                n to (if (r == com.redteam.snitunnel.net.ToolBox.Tls.OK || r == com.redteam.snitunnel.net.ToolBox.Tls.CERT) "✓" else "✗")
                            }.sortedBy { it.second != "✓" }
                        }
                        com.redteam.snitunnel.net.ToolBox.Log.set("RealiTLScanner (السيرفر)", com.redteam.snitunnel.net.ToolBox.St.OK,
                            "لقى ${names.size} اسم، ${reality?.count { it.second == "✓" } ?: 0} بيعدّي على شبكتك")
                    }
                }
                busy = null
            }
        }) { Text("ابدأ") } },
        dismissButton = { TextButton(onClick = { confirmReality = false }) { Text("إلغاء") } }
    )

    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("شيل أدوات الصيّاد من السيرفر؟") },
        text = { Text("هيتمسح /opt/snt-tools و/root/.snt-hunter (Nuclei وRealiTLScanner والقوالب والنتايج) وهيتشال Nmap وiperf3. tcpdump وunzip هيفضلوا. " +
            "الصيّاد هيكمّل عادي من غيرهم.") },
        confirmButton = { TextButton(onClick = {
            confirmRemove = false; msg = null; busy = "بيشيل…"
            scope.launch {
                val out = run("الشيل", HunterServerTools.removeCmd(), 120)
                msg = if (out.contains("OK")) "اتشالت ✓"
                    else com.redteam.snitunnel.net.ServerFail.record(ctx, "أدوات الصيّاد", "الشيل", com.redteam.snitunnel.net.ServerFail.hint(out) ?: if (out.isBlank()) "مفيش رد من السيرفر" else com.redteam.snitunnel.net.ServerFail.tail(out)).substringAfter(": ")
                busy = null; refresh()
            }
        }) { Text("شيل") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("إلغاء") } }
    )
}
