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
import androidx.compose.foundation.layout.fillMaxSize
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
/** 2.88: أسماء عربي لفئات السجل الشائعة (الباقي بيظهر زي ما هو: HY2، XRAY، AWG…) */
private val TAG_NAMES = mapOf("Service" to "الخدمة", "Tunnel" to "النفق", "Hunter" to "الصيّاد", "Combo" to "التركيبة",
    "Control" to "التحكم", "Bench" to "القياس", "Doctor" to "الطبيب", "Backup" to "النسخ الاحتياطي")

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

    // 2.99.39 (#89): في شاشة السجل الكاملة القائمة تاخد الباقي بدل 480dp ثابتة — كانت بتزق أزرار نسخ/مشاركة/مسح برّه الشاشة
    Card(if (showTitle) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
        Column(Modifier.padding(12.dp).let { if (showTitle) it else it.fillMaxSize() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                // 2.88 (طلب علي): 3 خانات بدل 5 سطور
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.redteam.snitunnel.ui.components.StatBox(if (stats.lastConnectMs > 0) "${stats.lastConnectMs}ms" else "—",
                        "آخر اتصال", Modifier.weight(1f), small = true)
                    com.redteam.snitunnel.ui.components.StatBox("${stats.reconnects}", "إعادة اتصال", Modifier.weight(1f), small = true)
                    com.redteam.snitunnel.ui.components.StatBox("$errorCount · $warnCount", "أخطاء · تحذيرات", Modifier.weight(1f), small = true)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (stats.lastError.isNotEmpty()) {
                        val at = synchronized(TIME_FMT) { TIME_FMT.format(Date(stats.lastErrorAt)) }
                        Text("آخر خطأ ($at): ${stats.lastError}", color = com.redteam.snitunnel.ui.theme.Tone.Red, fontSize = 12.sp)
                    }
                }

                // ---- فلتر: المستوى ----
                com.redteam.snitunnel.ui.screens.SegmentedTabs(listOf("الكل", "تحذيرات", "أخطاء"), level) { level = it }
                // ---- فلتر: الفئة (أكتر الفئات ظهوراً) ----
                val tags = remember(entries) {
                    entries.groupingBy { it.tag }.eachCount().entries.sortedByDescending { it.value }.map { it.key }  // 2.98.1: كل الفئات (الصف بيتمرّر) — HY2X كانت بتستخبى
                }
                if (tags.size > 1) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = tag == null, onClick = { tag = null }, label = { Text("كل الفئات") })
                        tags.forEach { t -> FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(TAG_NAMES[t] ?: t) }) }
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
                    Modifier.fillMaxWidth().let { if (showTitle) it.height(320.dp) else it.weight(1f) }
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
                    // 2.98.1: النسخ والمشاركة بالفلتر المختار (المستوى + الفئة) — عشان تبعت سطور HY2X لوحدها مثلاً
                    val keep: (LogEntry) -> Boolean = { e -> (level != 2 || e.level == LogLevel.ERROR) && (tag == null || e.tag == tag) }
                    OutlinedButton(onClick = { copyLog(ctx, onlyProblems, keep) }, modifier = Modifier.weight(1f)) {
                        Text("نسخ")
                    }
                    OutlinedButton(onClick = { shareLog(ctx, onlyProblems, keep) }, modifier = Modifier.weight(1f)) {
                        Text("مشاركة")
                    }
                    OutlinedButton(onClick = {
                        AppLog.clear()
                        Toast.makeText(ctx, "حُذف السجل", Toast.LENGTH_SHORT).show()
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

/** 2.98.1: الأحدث بيفضل لو النص طويل (اللصق بيقطع عند 20000 حرف)، والعناوين والأسرار مخفية زي التقرير الشامل */
private fun logText(ctx: Context, onlyProblems: Boolean, keep: (LogEntry) -> Boolean, maxLines: Int = 600) =
    // 2.99.66 (#130): ومعاه آخر بحث واي فاي — السجل بيتقصّ من أقدمه فسطور البحث كانت بتروح منه
    FullReport.mask(ctx, runCatching { com.redteam.snitunnel.net.WifiHunter.last(ctx, 1).firstOrNull()?.second }.getOrNull().orEmpty().let { h ->
        (if (h.isEmpty()) "" else "$h\n\n") + AppLog.dump(onlyProblems, maxLines = maxLines, maxChars = FullReport.MAX_CHARS - h.length, keep = keep)
    })

private fun copyLog(ctx: Context, onlyProblems: Boolean, keep: (LogEntry) -> Boolean) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("SniTunnel log", logText(ctx, onlyProblems, keep)))
    Toast.makeText(ctx, "نُسخ السجل", Toast.LENGTH_SHORT).show()
}

private fun shareLog(ctx: Context, onlyProblems: Boolean, keep: (LogEntry) -> Boolean) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "SniTunnel log")
        putExtra(Intent.EXTRA_TEXT, logText(ctx, onlyProblems, keep, maxLines = 300))
    }
    ctx.startActivity(Intent.createChooser(send, "مشاركة السجل").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
