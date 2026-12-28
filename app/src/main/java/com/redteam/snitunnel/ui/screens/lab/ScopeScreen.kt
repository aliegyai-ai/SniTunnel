package com.redteam.snitunnel.ui.screens.lab

// مسح الوصول — يختبر قائمة نطاقات على 443: DNS ← TCP ← TLS، ويصنّف أول رد
// (اسم عدّى / فلترة بالاسم / وسيط / فشل اتصال). يستعمل محرّك snscan (libsnscan.so،
// مالك الـsocket في المشروع) عبر الأمر: snscan tls --sni-from-host 1 host:443 ...
// الفائدة: يُظهر بسرعة ما يسمح به المشغّل (فودافون) وما يحجبه، وأين يقع الحجب.

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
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

private data class ScopeRow(val domain: String, val code: String, val ms: Int?)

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
    else          -> Triple(code, Tone.Slate, false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScopeScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var domainsText by remember { mutableStateOf(DEFAULT_DOMAINS.joinToString("\n")) }
    var running by remember { mutableStateOf(false) }
    val rows = remember { mutableStateListOf<ScopeRow>() }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val binaryPresent = remember { SnscanBinary.exists(ctx) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("مسح الوصول") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!binaryPresent) {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("محرّك الفحص (libsnscan.so) غير موجود في هذه النسخة.",
                            color = MaterialTheme.colorScheme.error)
                    }
                }
                return@Column
            }

            Text("يختبر كل نطاق على المنفذ 443: هل يصل الاسم إلى الخادم ويردّ، " +
                 "أم يُحجب بالاسم، أم يفشل الاتصال نفسه. ضع نطاقاً في كل سطر.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            OutlinedTextField(
                value = domainsText,
                onValueChange = { domainsText = it },
                label = { Text("النطاقات (سطر لكل نطاق)") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp),
            )

            Button(
                onClick = {
                    rows.clear()
                    note = ""
                    running = true
                    val domains = domainsText.split("\n")
                        .map { it.trim().lowercase() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .distinct()
                    scope.launch {
                        val res = SnscanBinary.scope(ctx, domains, rows)
                        running = false
                        note = if (res.exit == 0)
                            "اكتمل الفحص في ${res.elapsedMs / 1000.0} ثانية."
                        else
                            "انتهى بعلامة ${res.exit} (${res.elapsedMs / 1000.0} ثانية)."
                    }
                },
                enabled = !running && domainsText.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text(if (running) "جارٍ المسح…" else "ابدأ المسح")
            }

            if (rows.isNotEmpty()) {
                val reachable = rows.count { interpret(it.code).third }
                Text("وصل: $reachable من ${rows.size}" + if (note.isNotEmpty()) "  ·  $note" else "",
                    fontWeight = FontWeight.SemiBold, fontSize = 13.sp)

                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        for (r in rows) {
                            val (label, color, _) = interpret(r.code)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(r.domain, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                                    modifier = Modifier.weight(1f))
                                r.ms?.let {
                                    Text("$it ms", fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(end = 10.dp))
                                }
                                Text(label, color = color, fontWeight = FontWeight.Medium, fontSize = 12.sp)
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            } else if (note.isNotEmpty()) {
                Text(note, fontSize = 13.sp)
            }
        }
    }
}

/** Wrapper حول libsnscan.so لوضع «مسح الوصول». */
private object SnscanBinary {
    private const val TAG = "SnscanScope"

    fun bin(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libsnscan.so")
    fun exists(ctx: Context): Boolean = bin(ctx).canExecute()

    data class Result(val exit: Int, val elapsedMs: Long)

    suspend fun scope(
        ctx: Context,
        domains: List<String>,
        rows: androidx.compose.runtime.snapshots.SnapshotStateList<ScopeRow>,
    ): Result = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        if (!exists(ctx) || domains.isEmpty()) return@withContext Result(-2, 0)
        try {
            val cmd = mutableListOf(
                bin(ctx).absolutePath, "tls", "--sni-from-host", "1", "--timeout-ms", "5000",
            )
            domains.forEach { cmd.add("$it:443") }
            val home = File(ctx.filesDir, "snscan-home").apply { mkdirs() }
            val pb = ProcessBuilder(cmd).directory(home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val proc = pb.start()
            proc.outputStream.close()
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        val t = line.trim()
                        if (t.startsWith("{")) {
                            runCatching {
                                val o = JSONObject(t)
                                val target = o.optString("target")
                                val domain = target.substringBeforeLast(":443").ifEmpty { target }
                                val code = o.optString("r")
                                val ms = if (o.has("ms")) o.optInt("ms") else null
                                synchronized(rows) { rows.add(ScopeRow(domain, code, ms)) }
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor(90, TimeUnit.SECONDS)
            if (!done) proc.destroyForcibly()
            reader.join(2000)
            Result(if (done) proc.exitValue() else -1, System.currentTimeMillis() - start)
        } catch (e: Exception) {
            AppLog.w(TAG, "فشل تشغيل libsnscan.so لمسح الوصول", e)
            Result(-3, System.currentTimeMillis() - start)
        }
    }
}
