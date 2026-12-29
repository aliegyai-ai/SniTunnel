package com.redteam.snitunnel.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.BackupManager
import com.redteam.snitunnel.net.MyServer
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.ui.components.SigCard
import com.redteam.snitunnel.ui.components.riseIn
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2.74: شاشة البداية لما التطبيق يكون فاضي (تثبيت جديد أو بعد مسح البيانات).
 * ثلاث طرق: ربط الخادم، استعادة نسخة احتياطية، رابط أو رمز QR.
 */
@Composable
fun WelcomeCard(onPair: () -> Unit, onAddLink: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var askPw by remember { mutableStateOf<Pair<String, String?>?>(null) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
    fun doImport(text: String, pw: String?) = scope.launch {
        val r = withContext(Dispatchers.IO) { BackupManager.import(ctx, text, pw) }
        if (r.needsPassword) askPw = text to (if (pw.isNullOrEmpty()) null else r.message)
        else {
            askPw = null
            MyServer.load(ctx); TriedMethods.load(ctx)
            toast(r.message)
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        when {
            text.isNullOrBlank() || !BackupManager.looksLike(text) -> toast("هذا الملف ليس نسخة احتياطية من SNI Tunnel.")
            BackupManager.isEncrypted(text) -> askPw = text to null
            else -> doImport(text, null)
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("مرحباً بك", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text("لا توجد طرق اتصال بعد. اختر طريقة للبدء:", fontSize = 13.sp, color = SigMuted)
        Choice(0, Icons.Outlined.Dns, "ربط خادمي", "أدخل عنوان خادمك وكلمة المرور مرة واحدة، وتُجلب الطرق كلها تلقائياً.", primary = true, onClick = onPair)
        Choice(1, Icons.Outlined.Restore, "استعادة نسخة احتياطية", "ملف النسخة الاحتياطية يعيد الخوادم والربط والإعدادات.") { open.launch(arrayOf("*/*")) }
        Choice(2, Icons.Outlined.QrCodeScanner, "لديّ رابط أو رمز QR", "من الحافظة أو من ملف أو بمسح رمز QR.", onClick = onAddLink)
    }

    askPw?.let { (text, err) ->
        var pw by remember(text) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askPw = null },
            title = { Text("النسخة مشفّرة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(pw, { pw = it }, label = { Text("كلمة مرور النسخة") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    err?.let { Text(it, fontSize = 13.sp, color = BrandError) }
                }
            },
            confirmButton = { TextButton(onClick = { doImport(text, pw) }, enabled = pw.isNotEmpty()) { Text("استعادة") } },
            dismissButton = { TextButton(onClick = { askPw = null }) { Text("إلغاء") } })
    }
}

@Composable
private fun Choice(i: Int, icon: ImageVector, title: String, desc: String, primary: Boolean = false, onClick: () -> Unit) {
    SigCard(Modifier.fillMaxWidth().riseIn(i), border = if (primary) SigLime else SigLine, onClick = onClick) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = SigLime, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(desc, fontSize = 13.sp, color = SigMuted, lineHeight = 19.sp)
            }
            Text("›", color = SigLime, fontSize = 18.sp)
        }
    }
}

/** تذكير بالنسخة الاحتياطية — بعد ربط الخادم، لو مفيش نسخة أو آخر نسخة أقدم من أسبوع */
fun backupReminder(ctx: android.content.Context): String? {
    if (!MyServer.load(ctx).paired) return null
    val last = BackupManager.lastBackupAt(ctx)
    return when {
        last == 0L -> "لم تحفظ نسخة احتياطية بعد — احفظها من الإعدادات حتى لا تضيع الخوادم إذا حُذف التطبيق."
        System.currentTimeMillis() - last > 7L * 24 * 3600_000 -> "آخر نسخة احتياطية ${ago(last)} — يُستحسن حفظ نسخة جديدة من الإعدادات."
        else -> null
    }
}
