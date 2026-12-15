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
    val scope = rememberCoroutineScope()
    var st by remember { mutableStateOf<HunterServerTools.Status?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var confirmInstall by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    suspend fun refresh() {
        st = withContext(Dispatchers.IO) {
            runCatching { HunterServerTools.parseStatus(sh.execRoot(HunterServerTools.statusCmd()).out) }.getOrNull()
        }
    }
    LaunchedEffect(Unit) { refresh() }

    SectionCard("أدوات الصيّاد على السيرفر", Icons.Filled.AutoAwesome,
        subtitle = "Nmap وNuclei وtcpdump — بيساعدوا الصيّاد يعرف السيرفر شغّال وإيه اللي بيوصله") {
        val s = st
        if (s == null) Hint(if (busy == null) "بيشوف المتثبّت…" else "")
        else {
            fun mark(b: Boolean) = if (b) "✓" else "✗"
            Text("Nmap ${mark(s.nmap)} · Nuclei ${mark(s.nuclei)} · tcpdump ${mark(s.tcpdump)} · قوالب ${s.templates}" +
                (if (s.sizeMb > 0) " · ${s.sizeMb} ميجا" else ""), fontSize = 12.sp)
        }
        Hint("الصيّاد بيستخدمهم بعد ما يلاقي طريقة شغالة: tcpdump عشان «السيرفر شاهد» (أنهي بورت بيوصله من شبكتك)، " +
            "وNmap وNuclei بيشتغلوا في الخلفية كل 6 ساعات (بقوالب فحص الشهادات بس) ونتيجتهم بتأخّر الطرق اللي خدمتها واقفة.")
        msg?.let { Text(it, fontSize = 12.sp, color = if (it.contains("✓")) BrandSuccess else BrandWarn) }
        busy?.let {
            Text(it, fontSize = 12.sp, color = BrandWarn)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (busy == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { confirmInstall = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp))
                Text(if (s?.nmap == true && s.nuclei && s.tcpdump) "ثبّت تاني" else "ثبّت")
            }
            if (s != null && (s.nmap || s.nuclei)) OutlinedButton(onClick = { confirmRemove = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Delete, null); Spacer(Modifier.width(6.dp)); Text("شيل")
            }
        }
    }

    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("تثبيت أدوات الصيّاد على السيرفر؟") },
        text = { Text(
            "هيتنفّذ على السيرفر:\n" +
            "• apt-get install nmap tcpdump unzip (من مستودع التوزيعة الرسمي)\n" +
            "• Nuclei ${HunterServerTools.NUCLEI_VER} من صفحة إصداراته الرسمية على GitHub، وبيتأكد من بصمة الملف (SHA-256) قبل ما يتفك، في /opt/snt-tools\n" +
            "• 7 قوالب فحص شهادات من جوه التطبيق في /root/.snt-hunter\n\n" +
            "المساحة: حوالي 150–200 ميجا (لازم 1 جيجا فاضية). التنزيل على السيرفر نفسه، مش من باقتك. " +
            "مابيغيّرش أي إعداد ولا بيفتح بورتات.") },
        confirmButton = { TextButton(onClick = {
            confirmInstall = false; msg = null; busy = "بيثبّت على السيرفر… (ممكن ياخد كام دقيقة)"
            scope.launch {
                val out = withContext(Dispatchers.IO) { runCatching { sh.execRoot(HunterServerTools.installCmd(), 600).out }.getOrDefault("") }
                if (out.contains("OK")) {
                    busy = "بيرفع القوالب…"
                    val ok = withContext(Dispatchers.IO) {
                        HunterServerTools.templateCmds(ctx).all { c -> runCatching { sh.execRoot(c, 30).code == 0 }.getOrDefault(false) }
                    }
                    msg = if (ok) "اتثبّت ✓ — الصيّاد هيستخدمهم المرة الجاية اللي يلاقي فيها طريقة" else "اتثبّت، بس رفع القوالب ماكملش — اضغط «ثبّت تاني»."
                } else msg = HunterServerTools.explain(out)
                busy = null; refresh()
            }
        }) { Text("ثبّت") } },
        dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("إلغاء") } }
    )

    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("شيل أدوات الصيّاد من السيرفر؟") },
        text = { Text("هيتمسح /opt/snt-tools و/root/.snt-hunter (Nuclei والقوالب والنتايج) وهيتشال Nmap. tcpdump وunzip هيفضلوا. " +
            "الصيّاد هيكمّل عادي من غيرهم.") },
        confirmButton = { TextButton(onClick = {
            confirmRemove = false; msg = null; busy = "بيشيل…"
            scope.launch {
                val out = withContext(Dispatchers.IO) { runCatching { sh.execRoot(HunterServerTools.removeCmd(), 120).out }.getOrDefault("") }
                msg = if (out.contains("OK")) "اتشالت ✓" else "ماكملش — جرّب تاني."
                busy = null; refresh()
            }
        }) { Text("شيل") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("إلغاء") } }
    )
}
