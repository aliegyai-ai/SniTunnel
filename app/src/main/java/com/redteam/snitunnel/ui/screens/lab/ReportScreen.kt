package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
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

    LabScaffold("تقرير شامل", onBack, info = "الشبكة والحالة ونتائج كل طريقة هنا ومستكشف المسارات وآخر فحص والسجل — في نص واحد تلصقه في Claude أو أي نموذج حين يتعطّل شيء.\n\nيُزال من التقرير تلقائياً: عنوان IP الخادم والنطاق وكلمات المرور والمفاتيح.", actions = {
        IconButton(onClick = { tick++ }) { Icon(Icons.Outlined.Refresh, "تحديث") }
    }) {
        Text("بلا عنوان الخادم ولا كلمات المرور ولا المفاتيح", fontSize = 13.sp, color = SigLime)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(withLogs, { withLogs = it })
            Text("ضمّ السجل (أحدث السطور)", fontSize = 13.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { copy() }, enabled = text != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("نسخ")
            }
            OutlinedButton(onClick = { share() }, enabled = text != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("مشاركة")
            }
        }
        val t = text
        if (t == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = SigLime)
        else SigCard(Modifier.fillMaxWidth()) {
            SelectionContainer {
                Text(t, style = mono(t).copy(textDirection = TextDirection.Content), fontSize = 13.sp, lineHeight = 19.sp,
                    modifier = Modifier.padding(12.dp))
            }
        }
    }
}
