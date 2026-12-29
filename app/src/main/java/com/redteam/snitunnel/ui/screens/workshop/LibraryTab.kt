package com.redteam.snitunnel.ui.screens.workshop

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.payload.PayloadIO
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.components.ActionTile

@Composable
internal fun LibraryTab(
    current: String, sni: String, library: Map<String, String>,
    onUse: (String) -> Unit, onLibraryChanged: () -> Unit
) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val settings = remember { AppSettings(ctx) }
    var importText by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<PayloadIO.ImportResult?>(null) }
    var exportNotes by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    fun addAll(items: List<PayloadIO.Item>) {
        val lib = settings.savedPayloads.toMutableMap()
        var added = 0
        items.forEach { it ->
            if (lib.values.contains(it.payload)) return@forEach   // نفس الحمولة موجود
            var name = it.name; var k = 2
            while (lib.containsKey(name)) name = "${it.name} ($k)".also { k++ }
            lib[name] = it.payload; added++
        }
        settings.savedPayloads = lib; onLibraryChanged()
        toast(if (added == 0) "كلها موجودة من قبل" else "أُضيف $added إلى المكتبة")
    }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        }.onSuccess { importText = it; preview = PayloadIO.import(it) }
            .onFailure { toast("تعذّرت قراءة الملف: ${it.message}") }
    }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            val items = settings.savedPayloads.map { PayloadIO.Item(it.key, it.value) }
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(PayloadIO.exportJson(items).toByteArray()) }
        }.onSuccess { toast("حُفظ الملف") }.onFailure { toast("تعذّر الحفظ: ${it.message}") }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {

        SectionCard("المكتبة", Icons.Outlined.LibraryBooks, subtitle = "${library.size} حمولة محفوظ") {
            if (library.isEmpty()) Hint2("فارغة. احفظ من «إعادة إرسال»، أو استورد من الأسفل.")
            library.forEach { (name, body) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { onUse(body) }) { Icon(Icons.Outlined.Send, "استخدم") }
                        IconButton(onClick = { clip.setText(AnnotatedString(body)); toast("نُسخ") }) { Icon(Icons.Outlined.ContentCopy, "نسخ") }
                        IconButton(onClick = { confirmDelete = name }) { Icon(Icons.Outlined.Delete, "حذف") }
                    }
                    Text(body, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                HorizontalDivider()
            }
        }

        SectionCard("استيراد", Icons.Outlined.Download) {
            Hint2("الصق حمولة (أو عدّة حمولات، كل واحدة في سطر)، أو ملف JSON من هذا التطبيق. رموز التطبيقات الأخرى مثل " +
                "[netData] و[real_raw] و[delay_split] تعمل مباشرة. وإن لصقت طلب HTTP بسطور عادية فيتحوّل إلى [crlf] تلقائياً.")
            OutlinedTextField(importText, { importText = it; preview = null }, label = { Text("النص") }, minLines = 3, maxLines = 8,
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp), modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile("لصق", Icons.Outlined.ContentPaste, Modifier.weight(1f)) { clip.getText()?.text?.let { importText = it; preview = PayloadIO.import(it) } }
                ActionTile("من ملف", Icons.Outlined.FileOpen, Modifier.weight(1f)) { openFile.launch(arrayOf("application/json", "text/*")) }
                ActionTile("قراءة", Icons.Outlined.Visibility, Modifier.weight(1f), enabled = importText.isNotBlank()) { preview = PayloadIO.import(importText) }
            }
            preview?.let { pr ->
                if (pr.items.isEmpty()) Text("لم أجد حمولة في النص.", color = BAD, fontSize = 13.sp)
                else {
                    Text("وجدتُ ${pr.items.size}:", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    pr.items.take(10).forEach { MonoBox("${it.name}\n${it.payload}", 4) }
                    pr.notes.forEach { Text("• $it", fontSize = 13.sp, color = WARN) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { addAll(pr.items); preview = null; importText = "" }) { Text("أضف إلى المكتبة") }
                        if (pr.items.size == 1) OutlinedButton(onClick = { onUse(pr.items[0].payload) }) { Text("جرّبه في «إعادة إرسال»") }
                    }
                }
            }
        }

        SectionCard("تصدير", Icons.Outlined.Upload) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val items = library.map { PayloadIO.Item(it.key, it.value) }
                    clip.setText(AnnotatedString(PayloadIO.exportJson(items))); toast("نُسخت المكتبة (JSON)")
                }, enabled = library.isNotEmpty()) { Text("نسخ المكتبة") }
                OutlinedButton(onClick = { saveFile.launch("snitunnel-payloads.json") }, enabled = library.isNotEmpty()) {
                    Icon(Icons.Outlined.Save, null); Spacer(Modifier.width(4.dp)); Text("حفظ كملف")
                }
            }
            HorizontalDivider()
            Text("الحمولة الحالية لتطبيق آخر", fontWeight = FontWeight.Medium, fontSize = 13.sp)
            Hint2("يحوّل رموزنا التي لا مقابل لها ([delay=N] و[rand] و[sni]) إلى أقرب ما يماثلها في صيغة الرموز المشهورة.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val (out, notes) = PayloadIO.exportTokens(current, sni)
                    clip.setText(AnnotatedString(out)); exportNotes = notes; toast("نُسخ")
                }, enabled = current.isNotBlank()) { Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(4.dp)); Text("نسخ") }
                OutlinedButton(onClick = {
                    val (out, notes) = PayloadIO.exportTokens(current, sni); exportNotes = notes
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(Intent.EXTRA_TEXT, out)
                    }, "مشاركة الحمولة").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, enabled = current.isNotBlank()) { Icon(Icons.Outlined.Share, null); Spacer(Modifier.width(4.dp)); Text("مشاركة") }
            }
            exportNotes.forEach { Text("• $it", fontSize = 13.sp, color = WARN) }
        }
        Spacer(Modifier.height(24.dp))
    }

    confirmDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("حذف «$name»؟") },
            confirmButton = { TextButton(onClick = {
                settings.savedPayloads = settings.savedPayloads - name; onLibraryChanged(); confirmDelete = null
            }) { Text("حذف") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("إلغاء") } }
        )
    }
}
