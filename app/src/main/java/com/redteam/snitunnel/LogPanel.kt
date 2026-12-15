package com.redteam.snitunnel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** لوحة السجل والاستقرار: إحصائيات الاتصال + سجل الأحداث مع نسخ/مشاركة/مسح */
@Composable
fun LogPanel(startExpanded: Boolean = true, showTitle: Boolean = true) {
    val ctx = LocalContext.current
    val entries by AppLog.entries.collectAsStateWithLifecycle()
    val stats by VpnStateHolder.stats.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(startExpanded) }
    // المستوى: 0 = الكل، 1 = تحذيرات وأخطاء، 2 = أخطاء بس
    var level by remember { mutableStateOf(0) }
    var tag by remember { mutableStateOf<String?>(null) }
    val onlyProblems = level > 0

    // عدّاد مدة الاتصال بيتحدّث كل ثانية وهو متصل بس
    val now by produceState(System.currentTimeMillis(), stats.connectedSinceMs) {
        value = System.currentTimeMillis()
        if (stats.connectedSinceMs > 0) {
            while (true) {
                delay(1000)
                value = System.currentTimeMillis()
            }
        }
    }

    val errorCount = entries.count { it.level == LogLevel.ERROR }
    val warnCount = entries.count { it.level == LogLevel.WARN }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showTitle) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("السجل والاستقرار", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "إخفاء" else "إظهار") }
                }
            }

            if (expanded) {
                // ---- الإحصائيات ----
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    StatLine("مدة الاتصال الحالي",
                        if (stats.connectedSinceMs > 0) formatDuration(now - stats.connectedSinceMs) else "—")
                    StatLine("جلسات / إعادة اتصال / فشل",
                        "${stats.sessions} / ${stats.reconnects} / ${stats.failures}")
                    StatLine("زمن آخر اتصال",
                        if (stats.lastConnectMs > 0) "${stats.lastConnectMs} ms" else "—")
                    StatLine("البيانات (الجلسة)", "↑ ${formatBytes(stats.txBytes)}   ↓ ${formatBytes(stats.rxBytes)}")
                    StatLine("أخطاء / تحذيرات في السجل", "$errorCount / $warnCount")
                    if (stats.lastError.isNotEmpty()) {
                        val at = synchronized(TIME_FMT) { TIME_FMT.format(Date(stats.lastErrorAt)) }
                        Text("آخر خطأ ($at): ${stats.lastError}", color = Color(0xFFFF6B6B), fontSize = 12.sp)
                    }
                }

                // ---- فلتر: المستوى ----
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = level == 0, onClick = { level = 0 }, label = { Text("الكل") })
                    FilterChip(selected = level == 1, onClick = { level = 1 }, label = { Text("تحذيرات وأخطاء ($warnCount/$errorCount)") })
                    FilterChip(selected = level == 2, onClick = { level = 2 }, label = { Text("أخطاء") })
                }
                // ---- فلتر: الفئة (أكتر الفئات ظهوراً) ----
                val tags = remember(entries) {
                    entries.groupingBy { it.tag }.eachCount().entries.sortedByDescending { it.value }.take(8).map { it.key }
                }
                if (tags.size > 1) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = tag == null, onClick = { tag = null }, label = { Text("كل الفئات") })
                        tags.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t) }) }
                    }
                }

                // ---- السطور (الأحدث فوق) ----
                val shown = remember(entries, level, tag) {
                    entries.asReversed().filter { e ->
                        (level == 0 || (level == 1 && e.level != LogLevel.INFO) || (level == 2 && e.level == LogLevel.ERROR)) &&
                            (tag == null || e.tag == tag)
                    }
                }
                val tf = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                LazyColumn(
                    Modifier.fillMaxWidth().height(if (showTitle) 320.dp else 480.dp)
                        .background(com.redteam.snitunnel.ui.theme.SigBg, RoundedCornerShape(6.dp))
                        .border(1.dp, com.redteam.snitunnel.ui.theme.SigLine, RoundedCornerShape(6.dp)).padding(10.dp)
                ) {
                    if (shown.isEmpty()) {
                        item { Text("لا توجد سجلات بعد", color = com.redteam.snitunnel.ui.theme.SigMuted, fontSize = 12.sp) }
                    }
                    items(shown) { e ->
                        val c = when (e.level) {
                            LogLevel.ERROR -> com.redteam.snitunnel.ui.theme.BrandError
                            LogLevel.WARN -> com.redteam.snitunnel.ui.theme.BrandWarn
                            LogLevel.INFO -> com.redteam.snitunnel.ui.theme.SigLime
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
                            Text(tf.format(Date(e.time)), style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 10.sp,
                                color = com.redteam.snitunnel.ui.theme.SigMuted)
                            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                            androidx.compose.foundation.layout.Box(Modifier.padding(top = 5.dp).size(6.dp)
                                .background(c, androidx.compose.foundation.shape.CircleShape))
                            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                            val line = buildString { if (e.tag.isNotBlank()) append("[").append(e.tag).append("] "); append(e.msg) }
                            Text(line,
                                style = com.redteam.snitunnel.ui.theme.mono(line), fontSize = 11.sp, lineHeight = 15.sp,
                                color = if (e.level == LogLevel.INFO) com.redteam.snitunnel.ui.theme.SigText else c)
                        }
                    }
                }

                // ---- أزرار ----
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { copyLog(ctx, onlyProblems) }, modifier = Modifier.weight(1f)) {
                        Text("نسخ")
                    }
                    OutlinedButton(onClick = { shareLog(ctx, onlyProblems) }, modifier = Modifier.weight(1f)) {
                        Text("مشاركة")
                    }
                    OutlinedButton(onClick = {
                        AppLog.clear()
                        Toast.makeText(ctx, "اتمسح السجل", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) { Text("مسح") }
                }
            }
        }
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp, color = Color.Gray)
        Text(value, fontSize = 12.sp)
    }
}

private val TIME_FMT = SimpleDateFormat("HH:mm:ss", Locale.US)

private fun copyLog(ctx: Context, onlyProblems: Boolean) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("SniTunnel log", AppLog.dump(onlyProblems)))
    Toast.makeText(ctx, "اتنسخ السجل", Toast.LENGTH_SHORT).show()
}

private fun shareLog(ctx: Context, onlyProblems: Boolean) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "SniTunnel log")
        putExtra(Intent.EXTRA_TEXT, AppLog.dump(onlyProblems, maxLines = 300))
    }
    ctx.startActivity(Intent.createChooser(send, "مشاركة السجل").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
