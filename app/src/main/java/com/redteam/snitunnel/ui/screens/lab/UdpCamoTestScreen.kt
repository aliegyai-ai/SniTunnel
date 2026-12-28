package com.redteam.snitunnel.ui.screens.lab

// RDE Phase 4 — اختبار تمويه UDP (XOR) ضد خادم udpcamo على Contabo.
// يختبر لو الشبكة بتعدّي UDP مموّه (XOR بمفتاح مشترك). لو عدّى، نبني فوقه MASQUE
// بتمويه حقيقي بعد كده.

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
fun UdpCamoTestScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var host by remember { mutableStateOf("snitunnel.site") }
    var port by remember { mutableStateOf("8443") }
    var key by remember { mutableStateOf("") }
    var count by remember { mutableStateOf("5") }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val binaryPresent = remember { UdpCamoBinary.exists(ctx) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("اختبار تمويه UDP") },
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
                        Text("ملف libudpcamo.so غير موجود في هذه النسخة.",
                            color = MaterialTheme.colorScheme.error)
                        Text("حدّث التطبيق إلى 2.99.86 أو أحدث.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                return@Column
            }

            Text("يبعث عدة packets UDP مُشفَّرة XOR إلى خادم udpcamo على Contabo. " +
                 "لو المفتاح متطابق، الخادم يرد، فنعرف أن الشبكة تعدّي UDP المموّه.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            Text("قبل الفحص: ركّب udpcamo على خادمك بـ `sudo bash server/udpcamo-install.sh`، " +
                 "وانسخ المفتاح الذي سيُعرض.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            OutlinedTextField(value = host, onValueChange = { host = it },
                label = { Text("عنوان الخادم") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit) },
                label = { Text("المنفذ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = key, onValueChange = { key = it.trim() },
                label = { Text("مفتاح التمويه (hex)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = count, onValueChange = { count = it.filter(Char::isDigit) },
                label = { Text("عدد الـ packets") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true, modifier = Modifier.fillMaxWidth())

            Button(
                onClick = {
                    result = null
                    running = true
                    scope.launch {
                        val r = UdpCamoBinary.probe(
                            ctx = ctx,
                            target = "$host:${port.ifEmpty { "8443" }}",
                            key = key,
                            count = count.ifEmpty { "5" }.toInt(),
                        )
                        result = r
                        running = false
                    }
                },
                enabled = !running && host.isNotBlank() && port.isNotBlank() && key.length >= 16,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text(if (running) "جارٍ الفحص…" else "ابدأ الفحص")
            }

            Spacer(Modifier.height(4.dp))
            result?.let { r ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(r, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

private object UdpCamoBinary {
    private const val TAG = "UdpCamoBinary"

    fun bin(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, "libudpcamo.so")

    fun exists(ctx: Context): Boolean = bin(ctx).canExecute()

    suspend fun probe(
        ctx: Context, target: String, key: String, count: Int,
    ): String = withContext(Dispatchers.IO) {
        if (!exists(ctx)) return@withContext "ملف libudpcamo.so غير موجود."
        try {
            val home = File(ctx.filesDir, "udpcamo-home").apply { mkdirs() }
            val cmd = listOf(
                bin(ctx).absolutePath,
                "client",
                "--target", target,
                "--key", key,
                "--count", count.toString(),
            )
            val pb = ProcessBuilder(cmd).directory(home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val proc = pb.start()
            runCatching { proc.outputStream.close() }
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { l ->
                        if (out.length < 20_000) out.appendLine(l)
                    }
                }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor((count * 3L + 10L), TimeUnit.SECONDS)
            if (!done) proc.destroyForcibly()
            reader.join(2000)
            out.toString().ifBlank { "(no output)" }
        } catch (e: Exception) {
            AppLog.w(TAG, "فشل تشغيل udpcamo", e)
            "خطأ: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
