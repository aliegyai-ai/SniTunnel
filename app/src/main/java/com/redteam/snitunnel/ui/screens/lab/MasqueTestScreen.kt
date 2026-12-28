package com.redteam.snitunnel.ui.screens.lab

// RDE Phase 4 — أداة اختبار مصافحة MASQUE من المختبر.
// تُشغّل libmasque.so بإعداد (hostname + port + sni + alpn) على stdin،
// وتعرض سطور JSON الراجعة على stdout لحظة بلحظة.
//
// ملاحظة: البرنامج scaffold — SOCKS5 يُغلق الاتصالات فوراً و H3 CONNECT-UDP
// لم يُنفَّذ بعد. هذه الأداة تختبر مصافحة QUIC + ALPN h3 فقط:
//   {"status":"listening","socks_port":N}
//   {"status":"connected","rtt_ms":N}   أو
//   {"status":"error","reason":"..."}

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MasqueTestScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var host by remember { mutableStateOf("snitunnel.site") }
    var port by remember { mutableStateOf("443") }
    var sni by remember { mutableStateOf("www.google.com") }
    var insecure by remember { mutableStateOf(true) }
    var probe by remember { mutableStateOf(true) }
    var running by remember { mutableStateOf(false) }
    val lines = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()

    val binaryPresent = remember { MasqueBinary.exists(ctx) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("اختبار مصافحة MASQUE") },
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
                        Text("ملف libmasque.so غير موجود في هذه النسخة.",
                            color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(4.dp))
                        Text("تأكّد من تحديث التطبيق إلى 2.99.87 أو أحدث.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                return@Column
            }

            Text("يُجري اتصال QUIC حقيقي (ALPN h3) بخادم masque-server على Contabo. " +
                 "مع تفعيل «probe» يفتح مجرى بيانات ويتبادل PING/PONG لإثبات أن الشبكة تمرّر QUIC. " +
                 "استخدم SNI مموّهاً (مثل www.google.com) مع «insecure» عند تشغيل شهادة ذاتية على الخادم.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            OutlinedTextField(value = host, onValueChange = { host = it },
                label = { Text("عنوان الخادم (IP أو اسم)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit) },
                label = { Text("المنفذ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = sni, onValueChange = { sni = it },
                label = { Text("SNI للتمويه") },
                singleLine = true, modifier = Modifier.fillMaxWidth())

            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Switch(checked = insecure, onCheckedChange = { insecure = it })
                Spacer(Modifier.width(8.dp))
                Text("insecure (قبول شهادة ذاتية — للتمويه)", fontSize = 13.sp)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Switch(checked = probe, onCheckedChange = { probe = it })
                Spacer(Modifier.width(8.dp))
                Text("probe (اختبار PING/PONG)", fontSize = 13.sp)
            }

            Button(
                onClick = {
                    lines.clear()
                    running = true
                    val cfg = buildString {
                        append("proxy=https://$host:${port.ifEmpty { "443" }}\n")
                        append("sni=$sni\n")
                        append("alpn=h3\n")
                        append("masque_path=/.well-known/masque/udp/\n")
                        append("host=$host\n")
                        append("socks_port=0\n")
                        append("insecure=${if (insecure) "true" else "false"}\n")
                        append("probe=${if (probe) "true" else "false"}\n")
                    }
                    scope.launch {
                        val result = MasqueBinary.run(ctx, cfg, lines)
                        running = false
                        lines.add("── exit=${result.exit} elapsed=${result.elapsedMs}ms ──")
                    }
                },
                enabled = !running && host.isNotBlank() && port.isNotBlank() && sni.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text(if (running) "جارٍ الفحص…" else "ابدأ الفحص")
            }

            Spacer(Modifier.height(4.dp))
            if (lines.isNotEmpty()) {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        for (l in lines) {
                            Text(l, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

/** Wrapper حول libmasque.so. يعيش هنا لأنه خاص بشاشة الاختبار. */
private object MasqueBinary {
    private const val TAG = "MasqueBinary"

    fun bin(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libmasque.so")

    fun exists(ctx: Context): Boolean = bin(ctx).canExecute()

    data class Result(val exit: Int, val elapsedMs: Long)

    suspend fun run(
        ctx: Context,
        config: String,
        lines: androidx.compose.runtime.snapshots.SnapshotStateList<String>,
    ): Result = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        if (!exists(ctx)) return@withContext Result(-2, 0)
        try {
            val home = File(ctx.filesDir, "masque-home").apply { mkdirs() }
            val pb = ProcessBuilder(listOf(bin(ctx).absolutePath))
                .directory(home)
                .redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val proc = pb.start()
            // اكتب الـconfig على stdin
            proc.outputStream.use { it.write(config.toByteArray(Charsets.UTF_8)) }
            // اقرأ stdout سطراً سطراً
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { l ->
                        if (l.isNotBlank()) {
                            synchronized(lines) { lines.add(l) }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor(30, TimeUnit.SECONDS)
            if (!done) proc.destroyForcibly()
            reader.join(2000)
            Result(
                exit = if (done) proc.exitValue() else -1,
                elapsedMs = System.currentTimeMillis() - start,
            )
        } catch (e: Exception) {
            AppLog.w(TAG, "فشل تشغيل libmasque.so", e)
            synchronized(lines) { lines.add("خطأ: ${e.message ?: e.javaClass.simpleName}") }
            Result(-3, System.currentTimeMillis() - start)
        }
    }
}
