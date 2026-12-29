package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.net.CfDiag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 2.99.9: «تشخيص Cloudflare» — فين بالظبط طرق Cloudflare بتقع على الشبكة دي */
@Composable
fun CfDiagScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var step by com.redteam.snitunnel.ui.components.rememberKept("CfDiag.step") { "" }
    var result by com.redteam.snitunnel.ui.components.rememberKept<String?>("CfDiag.text") { null }
    var running by com.redteam.snitunnel.ui.components.rememberKept("CfDiag.running") { false }
    val hasMethod = remember { CfDiag.pickProfile(ctx) != null }

    fun start() {
        running = true; result = null; step = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { CfDiag.run(ctx) { s -> main.post { step = s } } }.getOrNull() }
            val text = r?.let { CfDiag.text(it) } ?: "لم يكتمل التشخيص."
            result = text; running = false
            if (r != null) com.redteam.snitunnel.FullReport.saveCfDiag(ctx, text)
        }
    }

    LabScaffold("تشخيص Cloudflare", onBack, info = "يفحص طرق Cloudflare على TCP مرحلة مرحلة لمعرفة أين تنقطع على هذه الشبكة:\n\n" +
        "1. الوصول إلى عنوان Cloudflare.\n2. المصافحة باسم نطاقك (وباسم الموقع نفسه للمقارنة — لكشف الحجب بالاسم).\n" +
        "3. فتح القناة (WebSocket) إلى الخادم.\n4. الاستمرار: اتصال حقيقي عبر الخادم لمدة 40 ثانية.\n\n" +
        "يستغرق حوالي دقيقة ويستهلك أقل من 1 ميغابايت. الأفضل تشغيله وقت تفشل طرق Cloudflare.", actions = {
        result?.let { t ->
            IconButton(onClick = {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Cloudflare", t))
                Toast.makeText(ctx, "تم النسخ", Toast.LENGTH_SHORT).show()
            }) { Icon(Icons.Outlined.ContentCopy, "نسخ") }
        }
    }) {
        if (!hasMethod) {
            Text("يحتاج طريقة «VLESS · WS · TLS» من «خادمي». اجلب الطرق من الخادم أولاً.", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(onClick = { start() }, enabled = !running && hasMethod, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            if (running) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("جارٍ التشخيص…") }
            else { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (result == null) "تشغيل التشخيص" else "تشغيل مجدداً") }
        }
        if (running && step.isNotBlank()) Text(step, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (hasMethod && result == null && !running) com.redteam.snitunnel.ui.components.IdleNote("لم يُشغّل التشخيص بعد", "يمشي مع طريق Cloudflare مرحلة مرحلة ليعرف أين ينقطع. يستغرق حوالي دقيقة ويستهلك أقل من 1 ميغابايت.")
        result?.let { t ->
            Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("النتيجة", fontWeight = FontWeight.SemiBold)
                    Text(t, fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
