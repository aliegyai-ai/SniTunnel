package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigChip as FilterChip
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.DataPlan
import com.redteam.snitunnel.formatBytes
import com.redteam.snitunnel.ui.components.Hint
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.theme.BrandPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

private data class AppUsage(val uid: Int, val label: String, val pkg: String?, val icon: Drawable?, val bytes: Long, val inTunnel: Boolean)

private fun hasUsageAccess(ctx: Context): Boolean {
    val ops = ctx.getSystemService(AppOpsManager::class.java)
    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    return mode == AppOpsManager.MODE_ALLOWED
}

/** بداية الفترة: اليوم / 7 أيام / فترة الباقة */
private fun periodStart(period: String, ctx: Context): Long {
    val c = Calendar.getInstance()
    return when (period) {
        "today" -> c.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
        "week" -> System.currentTimeMillis() - 7L * 86_400_000
        else -> DataPlan.status(ctx)?.periodStart ?: c.apply {
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        }.timeInMillis
    }
}

private fun query(ctx: Context, mobile: Boolean, start: Long): List<AppUsage> {
    val nsm = ctx.getSystemService(NetworkStatsManager::class.java)
    val type = if (mobile) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI
    val totals = HashMap<Int, Long>()
    @Suppress("DEPRECATION")
    val stats: NetworkStats = nsm.querySummary(type, null, start, System.currentTimeMillis())
    val b = NetworkStats.Bucket()
    while (stats.hasNextBucket()) {
        stats.getNextBucket(b)
        totals[b.uid] = (totals[b.uid] ?: 0) + b.rxBytes + b.txBytes
    }
    stats.close()
    val pm = ctx.packageManager
    val st = AppSettings(ctx)
    val excluded = if (st.perAppMode == "exclude") st.perAppList.toSet() else emptySet()
    val included = if (st.perAppMode == "include") st.perAppList.toSet() else null
    return totals.filter { it.value > 0 }.map { (uid, bytes) ->
        val pkgs = pm.getPackagesForUid(uid)?.toList().orEmpty()
        val pkg = pkgs.firstOrNull()
        val label = when {
            uid == NetworkStats.Bucket.UID_REMOVED -> "التطبيقات المحذوفة"
            uid == NetworkStats.Bucket.UID_TETHERING -> "Hotspot / tethering"
            uid == Process.myUid() -> "SNI Tunnel (tunnel traffic)"
            uid == 1000 -> "نظام أندرويد"
            pkg != null -> runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }.getOrDefault(pkg)
            else -> "UID $uid"
        }
        val icon = pkg?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
        val tunnel = pkg != null && uid != Process.myUid() && (included?.contains(pkg) ?: (pkg !in excluded))
        AppUsage(uid, label, pkg, icon, bytes, tunnel)
    }.sortedByDescending { it.bytes }
}

@Composable
fun DataMonitorScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasUsageAccess(ctx)) }
    var mobile by remember { mutableStateOf(true) }
    var period by remember { mutableStateOf("plan") }
    var list by remember { mutableStateOf<List<AppUsage>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LifecycleResumeEffect(Unit) { granted = hasUsageAccess(ctx); onPauseOrDispose { } }
    LaunchedEffect(granted, mobile, period) {
        if (!granted) return@LaunchedEffect
        list = null; error = null
        try { list = withContext(Dispatchers.IO) { query(ctx, mobile, periodStart(period, ctx)) } }
        catch (e: Exception) { error = e.message ?: e.javaClass.simpleName; list = emptyList() }
    }

    LabScaffold("مراقب البيانات", onBack) {
        if (!granted) {
            SectionCard("صلاحية مطلوبة", Icons.Outlined.Lock) {
                Text("لمعرفة استهلاك كل تطبيق يحتاج SNI Tunnel إذن «الوصول إلى بيانات الاستخدام». " +
                    "افتح الإعدادات وفعّل SNI Tunnel ثم ارجع.", fontSize = 13.sp)
                Button(onClick = {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
                        .onFailure { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                }, modifier = Modifier.fillMaxWidth()) { Text("فتح إعدادات الوصول إلى الاستخدام") }
            }
            return@LabScaffold
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = mobile, onClick = { mobile = true }, label = { Text("بيانات الجوال") })
            FilterChip(selected = !mobile, onClick = { mobile = false }, label = { Text("Wi-Fi") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("today" to "اليوم", "week" to "7 days", "plan" to (if (DataPlan.status(ctx) != null) "فترة الباقة" else "هذا الشهر")).forEach { (k, l) ->
                FilterChip(selected = period == k, onClick = { period = k }, label = { Text(l) })
            }
        }
        error?.let { Hint(it, error = true) }
        val l = list
        if (l == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            val total = l.sumOf { it.bytes }
            Text("الإجمالي: ${formatBytes(total)}", style = MaterialTheme.typography.titleMedium)
            Hint("التطبيقات التي تمر عبر النفق تُحسب باسمها. «SNI Tunnel» = حمل النفق الإضافي واختبارات المختبر. " +
                "اضغط على تطبيق لفتح إعداداته وتقييد بيانات الخلفية.")
            if (l.isEmpty()) Hint("لا يوجد استهلاك في هذه الفترة.")
            l.take(40).forEach { a ->
                Row(Modifier.fillMaxWidth().clickable(enabled = a.pkg != null) {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))) }
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val bmp = remember(a.pkg) { a.icon?.let { d -> runCatching {
                        val b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
                        val c = android.graphics.Canvas(b); d.setBounds(0, 0, 64, 64); d.draw(c); b.asImageBitmap() }.getOrNull() } }
                    if (bmp != null) Image(bmp, null, Modifier.size(32.dp)) else Icon(Icons.Outlined.Android, null, Modifier.size(32.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(a.label, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                            if (a.inTunnel && mobile) { Spacer(Modifier.width(6.dp)); Icon(Icons.Outlined.Lock, "via tunnel", Modifier.size(12.dp), tint = BrandPrimary) }
                        }
                        LinearProgressIndicator(progress = { if (total > 0) (a.bytes.toFloat() / total) else 0f }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(formatBytes(a.bytes), fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
