package com.redteam.snitunnel.ui.screens.lab

// RDE Phase 4 — أداة اختبار مصافحة MASQUE من المختبر.
// بتشغّل libmasque.so بإعداد على stdin، وبتقرا سطور JSON:
//   {"status":"listening"} ← {"status":"connected","rtt_ms":N} ← {"status":"probe_ok"|"probe_fail"} أو {"status":"error","reason":"..."}
// 2.99.90 (#170): النتيجة بقت جملة مفهومة بدل JSON خام، والسبب الأشهر للفشل (الخدمة واقفة على الخادم) مكتوب.
// البرنامج لسه scaffold: بيختبر مصافحة QUIC + ALPN h3 وتبادل PING/PONG بس، مش نفق كامل.

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

@Composable
fun MasqueTestScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var host by rememberKept("Masque.host") { "snitunnel.site" }
    var port by rememberKept("Masque.port") { "443" }
    var sni by rememberKept("Masque.sni") { "www.google.com" }
    var insecure by rememberKept("Masque.insecure") { true }
    var running by rememberKept("Masque.running") { false }
    var lines by rememberKept("Masque.lines") { emptyList<String>() }
    var verdict by rememberKept<MasqueBinary.Verdict?>("Masque.verdict") { null }
    var showRaw by remember { mutableStateOf(false) }
    val scope = rememberBgScope()
    val binaryPresent = remember { MasqueBinary.exists(ctx) }

    LabScaffold("اختبار مصافحة MASQUE", onBack, info = "يجري اتصال QUIC حقيقياً (ALPN h3) بخدمة masque-server على خادمك، " +
        "ثم يتبادل PING/PONG ليثبت أن الشبكة الحالية تمرّر QUIC إلى الخادم. هذه تجربة مصافحة فقط، وليست نفقاً كاملاً بعد. " +
        "يجب أن تكون خدمة masque-server تعمل على الخادم على المنفذ المختار: المنفذ UDP 443 يشغله Hysteria2 حالياً، " +
        "فاختر منفذ masque-server أو أوقف Hysteria2 قبل التجربة. «قبول شهادة ذاتية» مطلوب ما دامت شهادة الخادم ذاتية.") {
        if (!binaryPresent) { Hint("المكوّن libmasque.so غير موجود في هذه النسخة. حدّث التطبيق.", error = true); return@LabScaffold }
        SectionCard("الخادم", Icons.Outlined.NetworkCheck) {
            OutlinedTextField(host, { host = it.trim() }, label = { Text("عنوان الخادم (IP أو اسم)") }, singleLine = true,
                enabled = !running, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("المنفذ (UDP)") }, singleLine = true,
                enabled = !running, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            ComboField("SNI", sni, listOf(Opt("www.google.com"), Opt("www.mozilla.org"), Opt("snitunnel.site")), { sni = it.trim() })
            SwitchRow("قبول شهادة ذاتية", insecure, "مطلوب ما دامت شهادة masque-server على الخادم ذاتية") { insecure = it }
            Button(onClick = {
                running = true; lines = emptyList(); verdict = null
                val cfg = buildString {
                    append("proxy=https://$host:${port.ifEmpty { "443" }}\n")
                    append("sni=$sni\n")
                    append("alpn=h3\n")
                    append("masque_path=/.well-known/masque/udp/\n")
                    append("host=$host\n")
                    append("socks_port=0\n")
                    append("insecure=$insecure\n")
                    append("probe=true\n")
                }
                scope.launch {
                    val out = MasqueBinary.run(ctx, cfg)
                    lines = out
                    verdict = MasqueBinary.verdict(out, port.ifEmpty { "443" })
                    AppLog.i("Masque", "$host:$port SNI=$sni: ${verdict?.text}")
                    running = false
                }
            }, enabled = !running && host.isNotBlank() && port.isNotBlank() && sni.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "جارٍ الفحص…" else "ابدأ الفحص")
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        verdict?.let { v ->
            SectionCard("النتيجة", Icons.Filled.CheckCircle) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (v.ok) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null,
                        tint = if (v.ok) BrandSuccess else BrandError, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(v.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                }
                if (lines.isNotEmpty()) {
                    TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "إخفاء التفاصيل" else "عرض التفاصيل") }
                    if (showRaw) lines.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                }
            }
        }
    }
}

/** Wrapper حول libmasque.so. يعيش هنا لأنه خاص بشاشة الاختبار. */
internal object MasqueBinary {
    private const val TAG = "MasqueBinary"

    data class Verdict(val ok: Boolean, val text: String)

    fun bin(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libmasque.so")

    fun exists(ctx: Context): Boolean = bin(ctx).canExecute()

    /** سطور JSON ← جملة واحدة مفهومة */
    internal fun verdict(lines: List<String>, port: String): Verdict {
        val st = lines.mapNotNull { l -> runCatching { JSONObject(l.trim()) }.getOrNull() }
        fun has(s: String) = st.firstOrNull { it.optString("status") == s }
        val rtt = has("connected")?.optLong("rtt_ms", -1)?.takeIf { it >= 0 }
        val err = has("error")?.optString("reason").orEmpty()
        return when {
            has("probe_ok") != null -> Verdict(true, "نجحت المصافحة وتبادل البيانات" + (rtt?.let { " · زمن الاستجابة \u2066$it\u2069ms" } ?: "") +
                ": الشبكة تمرّر QUIC إلى الخادم على المنفذ \u2066$port\u2069.")
            has("probe_fail") != null -> Verdict(false, "نجحت المصافحة لكن تبادل البيانات فشل: إما أن الشبكة تقطع QUIC بعد البداية، وإما أن الخدمة على الخادم ليست masque-server.")
            has("connected") != null -> Verdict(true, "نجحت مصافحة QUIC" + (rtt?.let { " · زمن الاستجابة \u2066$it\u2069ms" } ?: "") + ".")
            "timeout" in err -> Verdict(false, "لا ردّ من الخادم خلال 10 ثوانٍ على المنفذ \u2066$port\u2069: إما أن خدمة masque-server متوقفة أو لا تستمع على هذا المنفذ، وإما أن الشبكة تحجب QUIC.")
            "certificate" in err.lowercase() || "cert" in err.lowercase() -> Verdict(false, "رفض التحقق من شهادة الخادم. فعّل «قبول شهادة ذاتية» إن كانت شهادة الخادم ذاتية.")
            "alpn" in err.lowercase() || "no_application_protocol" in err.lowercase() -> Verdict(false, "الخادم ردّ لكنه لا يدعم h3 على هذا المنفذ، فالخدمة عليه ليست masque-server.")
            err.isNotBlank() -> Verdict(false, "فشلت المصافحة: ${err.take(160)}")
            lines.isEmpty() -> Verdict(false, "لم يُرجع البرنامج أي نتيجة.")
            else -> Verdict(false, "انتهى الفحص من غير نتيجة واضحة. راجع التفاصيل.")
        }
    }

    suspend fun run(ctx: Context, config: String): List<String> = withContext(Dispatchers.IO) {
        if (!exists(ctx)) return@withContext emptyList()
        val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
        try {
            val home = File(ctx.filesDir, "masque-home").apply { mkdirs() }
            val pb = ProcessBuilder(listOf(bin(ctx).absolutePath)).directory(home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val proc = pb.start()
            proc.outputStream.use { it.write(config.toByteArray(Charsets.UTF_8)) }
            val reader = Thread {
                runCatching { proc.inputStream.bufferedReader().forEachLine { l -> if (l.isNotBlank() && lines.size < 200) lines.add(l) } }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor(30, TimeUnit.SECONDS)
            if (!done) proc.destroyForcibly()
            reader.join(2000)
        } catch (e: Exception) {
            AppLog.w(TAG, "فشل تشغيل libmasque.so", e)
            lines.add("{\"status\":\"error\",\"reason\":\"${(e.message ?: e.javaClass.simpleName).replace("\"", "'")}\"}")
        }
        lines.toList()
    }
}
