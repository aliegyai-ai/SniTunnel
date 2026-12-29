package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.BackupManager
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandWarn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** نص «آخر نسخة احتياطية» */
fun backupAgeText(ctx: Context): String {
    val t = BackupManager.lastBackupAt(ctx)
    if (t == 0L) return "لم تُعمل نسخة احتياطية بعد"
    val days = ((System.currentTimeMillis() - t) / 86_400_000L).toInt()
    return when (days) { 0 -> "آخر نسخة احتياطية: اليوم"; 1 -> "آخر نسخة احتياطية: أمس"; else -> "آخر نسخة احتياطية: منذ $days يوم" }
}

/** محتاج تذكير؟ (فيه سيرفرات ومفيش نسخة من أكتر من 7 أيام) */
fun backupDue(ctx: Context): Boolean {
    val t = BackupManager.lastBackupAt(ctx)
    return t == 0L || System.currentTimeMillis() - t > 7 * 86_400_000L
}

private sealed class BackupDialog {
    data class Export(val toFile: Boolean) : BackupDialog()
    data class ImportPw(val text: String, val error: String?) : BackupDialog()
}

/** قسم النسخ الاحتياطي في الإعدادات: تصدير/نسخ/استيراد كل حاجة */
@Composable
fun BackupBlock() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<BackupDialog?>(null) }
    var pendingJson by remember { mutableStateOf<String?>(null) }
    var age by remember { mutableStateOf(backupAgeText(ctx)) }
    var result by remember { mutableStateOf<String?>(null) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

    fun doImport(text: String, pw: String?) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { BackupManager.import(ctx, text, pw) }
            if (r.needsPassword) dialog = BackupDialog.ImportPw(text, if (pw.isNullOrEmpty()) null else r.message)
            else { dialog = null; result = r.message; toast(r.message) }
        }
    }

    fun startImport(text: String?) {
        if (text.isNullOrBlank() || !BackupManager.looksLike(text)) { toast("لا توجد نسخة احتياطية صالحة."); return }
        if (BackupManager.isEncrypted(text)) dialog = BackupDialog.ImportPw(text, null) else doImport(text, null)
    }

    val createLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pendingJson; pendingJson = null
        if (uri != null && json != null) {
            val ok = runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) } }.isSuccess
            if (ok) { BackupManager.markBackedUp(ctx); age = backupAgeText(ctx); toast("تم حفظ النسخة الاحتياطية.") }
            else toast("تعذّر حفظ الملف.")
        }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startImport(runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull())
    }

    // 2.87 (طلب علي): زرارين بس — «تصدير» و«استيراد»، وكل واحد بيسأل ملف ولا حافظة
    com.redteam.snitunnel.ui.components.SetBlock("النسخ الاحتياطي") {
        Text(age, fontSize = 14.sp, lineHeight = 21.sp, color = com.redteam.snitunnel.ui.theme.SigMuted)
        var exportMenu by remember { mutableStateOf(false) }
        var importMenu by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                Button(onClick = { exportMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("تصدير") }
                DropdownMenu(exportMenu, { exportMenu = false }) {
                    DropdownMenuItem(text = { Text("إلى ملف") }, onClick = { exportMenu = false; dialog = BackupDialog.Export(toFile = true) })
                    DropdownMenuItem(text = { Text("إلى الحافظة") }, onClick = { exportMenu = false; dialog = BackupDialog.Export(toFile = false) })
                }
            }
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { importMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("استيراد") }
                DropdownMenu(importMenu, { importMenu = false }) {
                    DropdownMenuItem(text = { Text("من ملف") }, onClick = { importMenu = false; openLauncher.launch(arrayOf("*/*")) })
                    DropdownMenuItem(text = { Text("من الحافظة") }, onClick = {
                        importMenu = false
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        startImport(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString())
                    })
                }
            }
        }
        result?.let { Text(it, fontSize = 13.sp) }
    }

    when (val d = dialog) {
        is BackupDialog.Export -> {
            var pw by remember(d) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(if (d.toFile) "تصدير النسخة الاحتياطية" else "نسخ النسخة الاحتياطية") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(pw, { pw = it }, label = { Text("كلمة المرور (اختياري)") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        if (pw.isEmpty()) Text("بدون كلمة مرور ستكون بيانات الدخول للخوادم مقروءة لأي شخص يحصل على الملف.",
                            fontSize = 13.sp, color = BrandWarn)
                        else Text("احفظ كلمة المرور — بدونها لا يمكن فتح النسخة.", fontSize = 13.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val password = pw.ifEmpty { null }
                        dialog = null
                        scope.launch {
                            val json = withContext(Dispatchers.Default) { BackupManager.export(ctx, password) }
                            if (d.toFile) { pendingJson = json; createLauncher.launch(BackupManager.fileName()) }
                            else {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("SNI Tunnel backup", json))
                                BackupManager.markBackedUp(ctx); age = backupAgeText(ctx)
                                toast("تم نسخ النسخة الاحتياطية — الصقها في مكان آمن.")
                            }
                        }
                    }) { Text("تصدير") }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("إلغاء") } }
            )
        }
        is BackupDialog.ImportPw -> {
            var pw by remember(d) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("نسخة احتياطية مشفّرة") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(pw, { pw = it }, label = { Text("كلمة المرور") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        d.error?.let { Hint(it, error = true) }
                    }
                },
                confirmButton = { TextButton(enabled = pw.isNotEmpty(), onClick = { doImport(d.text, pw) }) { Text("استيراد") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("إلغاء") } }
            )
        }
        null -> {}
    }
}
