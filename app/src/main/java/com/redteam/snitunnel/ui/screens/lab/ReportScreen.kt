package com.redteam.snitunnel.ui.screens.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.FullReport
import com.redteam.snitunnel.ui.components.SigCard
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** تقرير شامل: نص واحد من غير IP السيرفر وباسورداته — للنسخ أو المشاركة */
@Composable
fun ReportScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var withLogs by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(withLogs, tick) {
        text = null
        text = withContext(Dispatchers.Default) { FullReport.build(ctx, withLogs) }
    }

    fun copy() {
        val t = text ?: return
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("SniTunnel report", t))
        Toast.makeText(ctx, "نُسخ التقرير", Toast.LENGTH_SHORT).show()
    }
    fun share() {
        val t = text ?: return
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, t)
        }, "مشاركة التقرير"))
    }

    LabScaffold("تقرير شامل", onBack, actions = {
        IconButton(onClick = { tick++ }) { Icon(Icons.Filled.Refresh, "تحديث") }
    }) {
        Text("الشبكة، والحالة، ونتايج كل طريقة هنا، والصيّاد، وآخر فحص، والسجل — في نص واحد تلصقه في Claude أو أي نموذج لما شيء تبوظ.",
            fontSize = 12.sp, color = SigMuted)
        SigCard(Modifier.fillMaxWidth(), border = SigLime) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("🔒", fontSize = 16.sp); Spacer(Modifier.width(8.dp))
                Text("أُزيل من التقرير تلقائياً: عنوان IP الخادم والنطاق وكلمات المرور والمفاتيح.", fontSize = 12.sp, color = SigLime)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(withLogs, { withLogs = it })
            Text("ضمّ السجل (آخر 200 سطر)", fontSize = 13.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { copy() }, enabled = text != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("نسخ")
            }
            OutlinedButton(onClick = { share() }, enabled = text != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("مشاركة")
            }
        }
        val t = text
        if (t == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = SigLime)
        else SigCard(Modifier.fillMaxWidth()) {
            SelectionContainer {
                Text(t, style = mono(t).copy(textDirection = TextDirection.Content), fontSize = 11.sp, lineHeight = 16.sp,
                    modifier = Modifier.padding(12.dp))
            }
        }
    }
}
