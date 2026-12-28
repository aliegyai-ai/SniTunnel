package com.redteam.snitunnel.ui.screens.lab

// مسح الوصول — يختبر قائمة نطاقات على 443: DNS ← TCP ← TLS، ويصنّف أول رد
// (اسم عدّى / فلترة بالاسم / وسيط / فشل اتصال). يستعمل محرّك snscan (libsnscan.so،
// مالك الـsocket في المشروع) عبر الأمر: snscan tls --sni-from-host 1 host:443 ...
// 2.99.90 (#170): 8 خيوط بدل 32 (الـ 32 كانت بتطلّع «مهلة اتصال» غلط على الموبايل — #167)، وإعادة مرة للي خلص وقته،
// وفصل حجب DNS: اللي فشل DNS بتاعه بيتسأل عنه 1.1.1.1 مباشرة.

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.Tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

private val DEFAULT_DOMAINS = listOf(
    "google.com", "youtube.com", "wikipedia.org", "github.com", "cloudflare.com",
    "facebook.com", "instagram.com", "whatsapp.com", "telegram.org", "microsoft.com",
    "apple.com", "amazon.com", "reddit.com", "stackoverflow.com", "mozilla.org",
    "python.org", "archive.org", "openstreetmap.org", "bbc.com", "example.com",
)

internal data class ScopeRow(val domain: String, val code: String, val ms: Int?, val retried: Boolean = false)

/** تفسير رمز snscan إلى (نص عربي، لون، هل يُعدّ وصولاً). */
private fun interpret(code: String): Triple<String, Color, Boolean> = when (code) {
    "hello"       -> Triple("وصل", Tone.Green, true)
    "open"        -> Triple("فُتح الاتصال", Tone.Green, true)
    "alert"       -> Triple("رُفض الاسم", Tone.Amber, false)
    "other"       -> Triple("وسيط في الطريق", Tone.Amber, false)
    "tls_reset"   -> Triple("حجب بالاسم (قطع)", Tone.Rose, false)
    "tls_timeout" -> Triple("حجب بالاسم (مهلة)", Tone.Rose, false)
    "timeout"     -> Triple("مهلة الاتصال", Tone.Rose, false)
    "refused"     -> Triple("مرفوض", Tone.Rose, false)
    "reset"       -> Triple("قطع", Tone.Rose, false)
    "unreach"     -> Triple("لا طريق", Tone.Rose, false)
    "dns"         -> Triple("فشل DNS", Tone.Rose, false)
    "dns_block"   -> Triple("حجب DNS", Tone.Rose, false)
    else          -> Triple(code, Tone.Slate, false)
}

@Composable
fun ScopeScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences("scope_scan", Context.MODE_PRIVATE) }
    var domainsText by rememberKept("Scope.domains") { sp.getString("domains", null) ?: DEFAULT_DOMAINS.joinToString("\n") }
    var running by rememberKept("Scope.running") { false }
    var rows by rememberKept("Scope.rows") { emptyList<ScopeRow>() }
    var phase by rememberKept("Scope.phase") { "" }
    var note by rememberKept("Scope.note") { "" }
    val scope = rememberBgScope()
    val binaryPresent = remember { SnscanBinary.exists(ctx) }

    LabScaffold("مسح الوصول", onBack, info = "يختبر كل نطاق على المنفذ 443 من شبكتك الحالية: هل يصل الاسم إلى موقعه ويردّ، " +
        "أم يُحجب بالاسم، أم يفشل الاتصال نفسه. ما تأخر ردّه يُعاد فحصه مرة واحدة، وما فشل اسمه يُسأل عنه خادم DNS ‏1.1.1.1 مباشرة " +
        "لمعرفة إن كان الحجب في DNS الشبكة. لا يحتاج إلى تشغيل الـ VPN.") {
        if (!binaryPresent) { Hint("محرّك الفحص (libsnscan.so) غير موجود في هذه النسخة. حدّث التطبيق.", error = true); return@LabScaffold }
        SectionCard("النطاقات", Icons.Outlined.Public) {
            OutlinedTextField(domainsText, { domainsText = it }, label = { Text("نطاق في كل سطر") }, enabled = !running,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { domainsText = DEFAULT_DOMAINS.joinToString("\n") }, enabled = !running) { Text("القائمة الافتراضية") }
            }
            Button(onClick = {
                val domains = domainsText.split("\n").map { it.trim().lowercase().removePrefix("https://").substringBefore('/') }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }.distinct()
                sp.edit().putString("domains", domainsText).apply()
                rows = emptyList(); note = ""; running = true
                scope.launch {
                    val t0 = System.currentTimeMillis()
                    phase = "الفحص الأول…"
                    var got = SnscanBinary.tls(ctx, domains, threads = 8, timeoutMs = 5000) { r -> rows = rows + r }
                    // إعادة مرة واحدة للي خلص وقته (الموبايل ساعات بيتأخر من غير حجب)
                    val slow = got.filter { it.code == "timeout" || it.code == "tls_timeout" }.map { it.domain }
                    if (slow.isNotEmpty()) {
                        phase = "إعادة فحص ${slow.size} تأخر ردّها…"
                        val again = SnscanBinary.tls(ctx, slow, threads = 4, timeoutMs = 8000) {}.associateBy { it.domain }
                        got = got.map { r -> again[r.domain]?.copy(retried = true) ?: r }
                        rows = got
                    }
                    // فصل حجب DNS: الاسم ماتحلّش على الجهاز ← نسأل 1.1.1.1 مباشرة
                    val noDns = got.filter { it.code == "dns" }.map { it.domain }
                    if (noDns.isNotEmpty()) {
                        phase = "فحص DNS لـ ${noDns.size} اسم…"
                        val resolvable = SnscanBinary.resolvable(ctx, noDns)
                        got = got.map { r -> if (r.code == "dns" && r.domain in resolvable) r.copy(code = "dns_block") else r }
                        rows = got
                    }
                    phase = ""
                    note = "اكتمل الفحص في \u2066${String.format(java.util.Locale.US, "%.1f", (System.currentTimeMillis() - t0) / 1000.0)}\u2069 ثانية."
                    AppLog.i("Scope", "مسح الوصول: وصل ${got.count { interpret(it.code).third }} من ${got.size}")
                    running = false
                }
            }, enabled = !running && domainsText.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "جارٍ المسح…" else "ابدأ المسح")
            }
            if (running) { LinearProgressIndicator(Modifier.fillMaxWidth()); if (phase.isNotBlank()) Hint(phase) }
        }
        if (rows.isNotEmpty()) SectionCard("النتيجة", subtitle = "وصل ${rows.count { interpret(it.code).third }} من ${rows.size}") {
            if (note.isNotBlank()) Hint(note)
            for (r in rows) {
                val (label, color, _) = interpret(r.code)
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.domain, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    r.ms?.let { Text("\u2066$it ms\u2069", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 10.dp)) }
                    Text(label + if (r.retried) " ↻" else "", color = color, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                }
                HorizontalDivider(thickness = 0.5.dp)
            }
            if (rows.any { it.retried }) Hint("↻ = نتيجة إعادة الفحص.")
        }
    }
}

/** Wrapper حول libsnscan.so لوضع «مسح الوصول». */
private object SnscanBinary {
    private const val TAG = "SnscanScope"

    fun bin(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libsnscan.so")
    fun exists(ctx: Context): Boolean = bin(ctx).canExecute()

    /** بيشغّل snscan وبيرجّع سطور JSON (وبيبعت كل سطر لـ [onLine] أول ما يوصل) */
    private fun runLines(ctx: Context, args: List<String>, waitSec: Long, onLine: (JSONObject) -> Unit): List<JSONObject> {
        val out = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        try {
            val home = File(ctx.filesDir, "snscan-home").apply { mkdirs() }
            val pb = ProcessBuilder(listOf(bin(ctx).absolutePath) + args).directory(home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val proc = pb.start()
            proc.outputStream.close()
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        val t = line.trim()
                        if (t.startsWith("{")) runCatching { JSONObject(t) }.getOrNull()?.let { out.add(it); onLine(it) }
                    }
                }
            }.apply { isDaemon = true; start() }
            if (!proc.waitFor(waitSec, TimeUnit.SECONDS)) proc.destroyForcibly()
            reader.join(2000)
        } catch (e: Exception) {
            AppLog.w(TAG, "فشل تشغيل libsnscan.so لمسح الوصول", e)
        }
        return out.toList()
    }

    suspend fun tls(ctx: Context, domains: List<String>, threads: Int, timeoutMs: Int, onRow: (ScopeRow) -> Unit): List<ScopeRow> =
        withContext(Dispatchers.IO) {
            if (domains.isEmpty()) return@withContext emptyList()
            fun row(o: JSONObject): ScopeRow {
                val target = o.optString("target")
                return ScopeRow(target.substringBeforeLast(":443").ifEmpty { target }, o.optString("r"), if (o.has("ms")) o.optInt("ms") else null)
            }
            val args = listOf("tls", "--sni-from-host", "1", "--timeout-ms", "$timeoutMs", "--threads", "$threads") + domains.map { "$it:443" }
            val wait = (domains.size / threads.coerceAtLeast(1) + 2) * (timeoutMs / 1000L + 3) + 10
            val got = runLines(ctx, args, wait.coerceAtMost(180)) { o -> onRow(row(o)) }.map { row(it) }
            // بنفس ترتيب القائمة، واللي مارجعش ليه سطر = مهلة
            val by = got.associateBy { it.domain }
            domains.map { d -> by[d] ?: ScopeRow(d, "timeout", null).also { onRow(it) } }
        }

    /** الأسماء اللي 1.1.1.1 بيحلّها مباشرة (UDP 53) */
    suspend fun resolvable(ctx: Context, domains: List<String>): Set<String> = withContext(Dispatchers.IO) {
        val args = listOf("dns", "--resolver", "1.1.1.1", "--timeout-ms", "2500", "--retry", "2", "--threads", "8") + domains
        runLines(ctx, args, 60) {}.filter { (it.optJSONArray("a")?.length() ?: 0) > 0 }.map { it.optString("host") }.toSet()
    }
}
