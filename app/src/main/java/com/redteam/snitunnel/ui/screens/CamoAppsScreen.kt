package com.redteam.snitunnel.ui.screens

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.drawable.toBitmap
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.ui.components.SectionLabel
import com.redteam.snitunnel.ui.components.SigCard
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * 2.99.34 «خارج التمويه» (problems.md #83): التطبيقات جوه النفق «متخفّية» (لون التمويه المنقّط)،
 * واللي بره النفق «مكشوفة» بلونها الحقيقي. التحريك: ضغط مطوّل وسحب للمنطقة التانية، أو ضغطة عادية.
 * قايمة لكل نوع شبكة (الداتا / الواي فاي)، واقتراحات من الحرباية (تطبيقات مصرية محلية + باقات السوشيال).
 */
object CamoApps {
    data class App(val pkg: String, val label: String, val icon: ImageBitmap?)
    data class Hint(val pkg: String, val why: String)

    /** تطبيقات بتطلب عنوان مصري غالباً، أو مالهاش لازمة في النفق (بالاسم — مش قايمة حزم ثابتة) */
    private val LOCAL = listOf(
        Regex("(?i)\\bbank|banque|بنك|مصرف|\\bcib\\b|\\bnbe\\b|\\bqnb\\b|instapay|انستاباي|إنستاباي|meeza|ميزة|telda|تلدا|valu|فاليو|fawry|فوري|wallet|محفظة") to
            "تطبيق بنك أو دفع — كثير منها يرفض العناوين الأجنبية",
        Regex("(?i)vodafone|فودافون|etisalat|اتصالات|orange|أورنج|اورنج|^my we$|^we$") to
            "تطبيق شركة الاتصالات — يحتاج عنوانك الحقيقي ليعرض رصيدك وباقاتك",
        Regex("(?i)حكومة|digital egypt|مصر الرقمية|تموين|المرور") to
            "خدمة حكومية مصرية — تعمل من داخل مصر فقط غالباً",
    )
    /** تطبيقات ليها باقات «سوشيال» عند شركات الاتصالات */
    private val SOCIAL = setOf("com.whatsapp", "com.whatsapp.w4b", "com.facebook.katana", "com.facebook.lite",
        "com.facebook.orca", "com.instagram.android")

    fun type(ctx: Context) = if (com.redteam.snitunnel.NetworkMemory.current(ctx).first.startsWith("wifi")) "wifi" else "cell"

    fun load(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val px = (48 * ctx.resources.displayMetrics.density).toInt()
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map { ri ->
                App(ri.activityInfo.packageName, ri.loadLabel(pm).toString(),
                    runCatching { ri.loadIcon(pm).toBitmap(px, px).asImageBitmap() }.getOrNull())
            }
            .sortedBy { it.label.lowercase() }
    }

    /**
     * 2.99.41 (problems.md #91): آخر تطبيق كان قدامك (في آخر دقيقتين) — لزرار الإشعار «اكشف التطبيق الحالي».
     * محتاج صلاحية الوصول لبيانات الاستخدام. بنستبعد تطبيقنا وواجهة النظام وشاشة البداية (اللي بتظهر لما تسحب الإشعارات).
     */
    fun foreground(ctx: Context): String? {
        if (!hasUsage(ctx)) return null
        return runCatching {
            val um = ctx.getSystemService(android.app.usage.UsageStatsManager::class.java)
            val home = ctx.packageManager.queryIntentActivities(
                android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)
                .map { it.activityInfo.packageName }.toSet()
            val skip = home + setOf(ctx.packageName, "com.android.systemui", "android")
            val now = System.currentTimeMillis()
            val ev = um.queryEvents(now - 120_000, now)
            val e = android.app.usage.UsageEvents.Event()
            var last: String? = null
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                @Suppress("DEPRECATION")
                if (e.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND && e.packageName !in skip) last = e.packageName
            }
            last
        }.getOrNull()
    }

    fun hasUsage(ctx: Context): Boolean = runCatching {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val m = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        m == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** استهلاك كل تطبيق على الداتا من أول الشهر (لو فيه صلاحية الاستخدام) */
    private fun monthUsage(ctx: Context, pkgs: Collection<String>): Map<String, Long> {
        if (!hasUsage(ctx)) return emptyMap()
        return runCatching {
            val start = Calendar.getInstance().apply {
                set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
            }.timeInMillis
            val nsm = ctx.getSystemService(NetworkStatsManager::class.java)
            @Suppress("DEPRECATION")
            val st = nsm.querySummary(ConnectivityManager.TYPE_MOBILE, null, start, System.currentTimeMillis())
            val byUid = HashMap<Int, Long>(); val b = NetworkStats.Bucket()
            while (st.hasNextBucket()) { st.getNextBucket(b); byUid[b.uid] = (byUid[b.uid] ?: 0) + b.rxBytes + b.txBytes }
            st.close()
            val pm = ctx.packageManager
            pkgs.mapNotNull { p -> runCatching { pm.getApplicationInfo(p, 0).uid }.getOrNull()?.let { u -> byUid[u]?.let { p to it } } }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** اقتراحات للتطبيقات اللي لسه جوه النفق على نوع الشبكة ده */
    fun hints(ctx: Context, apps: List<App>, out: Set<String>, type: String): List<Hint> {
        val inside = apps.filter { it.pkg !in out }
        val local = inside.mapNotNull { a ->
            LOCAL.firstOrNull { (re, _) -> re.containsMatchIn(a.label) || re.containsMatchIn(a.pkg.substringAfterLast('.')) }
                ?.let { Hint(a.pkg, it.second) }
        }
        val social = if (type != "cell") emptyList() else {
            val s = inside.filter { it.pkg in SOCIAL }
            val use = monthUsage(ctx, s.map { it.pkg })
            s.map { a ->
                Hint(a.pkg, (use[a.pkg]?.takeIf { it > 5L * 1024 * 1024 }?.let { "استهلك ${com.redteam.snitunnel.formatBytes(it)} هذا الشهر. " } ?: "") +
                    "إن كانت لديك باقة «سوشيال» فهو داخل النفق يُحسب من الباقة العامة")
            }
        }
        return (local + social).distinctBy { it.pkg }
    }
}

/** مصفوفة لون: 0 = لونه الحقيقي، 1 = تمويه (درجات الكاكي) */
private fun camoMatrix(t: Float): ColorMatrix {
    val k = floatArrayOf(0.66f, 0.61f, 0.42f)   // الكاكي A89B6C
    val lum = floatArrayOf(0.299f, 0.587f, 0.114f)
    val m = FloatArray(20)
    for (r in 0 until 3) {
        for (c in 0 until 3) {
            val id = if (r == c) 1f else 0f
            m[r * 5 + c] = id * (1 - t) + (lum[c] * k[r] * 0.9f) * t
        }
        m[r * 5 + 4] = 40f * t * k[r]
    }
    m[18] = 1f
    return ColorMatrix(m)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CamoAppsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st = remember { AppSettings(ctx) }
    val haptic = LocalHapticFeedback.current
    var type by remember { mutableStateOf(CamoApps.type(ctx)) }
    var out by remember(type) { mutableStateOf(st.bypassApps(type)) }
    var apps by remember { mutableStateOf<List<CamoApps.App>?>(null) }
    var hints by remember { mutableStateOf<List<CamoApps.Hint>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    /** آخر تطبيقات اتنقلت: بتعمل حركة التلوّن وهي داخلة مكانها الجديد */
    var moved by remember { mutableStateOf(emptySet<String>()) }
    var outZone by remember { mutableStateOf(Rect.Zero) }
    var inZone by remember { mutableStateOf(Rect.Zero) }
    val vpnOn = com.redteam.snitunnel.VpnStateHolder.status.collectAsState().value == com.redteam.snitunnel.VpnStatus.CONNECTED

    val initial = remember(type) { st.bypassApps(type) }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { CamoApps.load(ctx) } }
    LaunchedEffect(apps, out, type) {
        val a = apps ?: return@LaunchedEffect
        hints = withContext(Dispatchers.IO) { CamoApps.hints(ctx, a, out, type) }
    }
    fun move(pkg: String, toOut: Boolean) {
        val next = if (toOut) out + pkg else out - pkg
        if (next == out) return
        out = next; st.setBypassApps(type, next); moved = moved + pkg
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    // 2.99.41 (#91): متصل وغيّرت قايمة الشبكة الحالية ← تتطبّق من غير قطع النفق (بعد ثانية ونص من آخر تحريك عشان تحريكات ورا بعض = تطبيق واحد)
    var applied by remember(type) { mutableStateOf(initial) }
    LaunchedEffect(out) {
        if (!vpnOn || type != CamoApps.type(ctx) || out == applied) return@LaunchedEffect
        kotlinx.coroutines.delay(1500)
        applied = out
        runCatching { ctx.startService(android.content.Intent(ctx, com.redteam.snitunnel.vpn.SshVpnService::class.java)
            .setAction(com.redteam.snitunnel.vpn.SshVpnService.ACTION_REAPPLY_APPS)) }
    }

    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = {
        TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            title = { Text("خارج التمويه") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") } },
            actions = { com.redteam.snitunnel.ui.components.InfoButton("خارج التمويه",
                "التطبيقات داخل النفق «متخفّية»: تظهر بلون التمويه، ويرى الإنترنت عنوان خادمك.\n\n" +
                "التطبيقات «المكشوفة» تخرج من النفق بعنوانك الحقيقي وتظهر بألوانها.\n\n" +
                "• لتحريك تطبيق: اضغط عليه، أو اضغط مطوّلاً واسحبه إلى المنطقة الأخرى.\n" +
                "• لكل نوع شبكة قائمة: ما تكشفه على بيانات الجوال لا يُكشف على الواي فاي.\n" +
                "• يُطبَّق فوراً دون قطع النفق (تُعاد اتصالات التطبيقات المفتوحة خلال ثانية)، وعند الانتقال بين الواي فاي والبيانات تُطبَّق قائمة الشبكة الجديدة تلقائياً.\n" +
                "• من الإشعار: زر «اكشف التطبيق الحالي» يكشف آخر تطبيق كان أمامك، أو يعيده إلى التمويه (يحتاج صلاحية الوصول إلى بيانات الاستخدام).\n\n" +
                "مفيد مع: تطبيقات البنوك والدفع وشركة الاتصالات (تحتاج عنواناً مصرياً)، وتطبيقات باقات «سوشيال» على البيانات.") })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // نوع الشبكة
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, SigLine, RoundedCornerShape(8.dp)).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf("cell" to "على بيانات الجوال", "wifi" to "على الواي فاي").forEach { (k, l) ->
                    val on = k == type
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(if (on) SigLime else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { type = k; moved = emptySet() }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                        Text(l + if (k == CamoApps.type(ctx)) " · الآن" else "", fontSize = 13.sp, maxLines = 1,
                            color = if (on) SigOnLime else SigMuted, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            if (st.perAppMode == "include") SigCard(Modifier.fillMaxWidth(), border = BrandWarn) {
                Text("وضع «التطبيقات المحددة فقط» مفعّل في الإعدادات (وكيل لكل تطبيق)، وهذه القوائم لا تعمل معه.",
                    fontSize = 12.sp, color = BrandWarn, modifier = Modifier.padding(12.dp))
            }
            if (vpnOn && out != initial && type != CamoApps.type(ctx))
                Text("تُطبَّق قائمة ${if (type == "wifi") "الواي فاي" else "بيانات الجوال"} عند الانتقال إليها.", fontSize = 12.sp, color = SigMuted)

            val list = apps
            if (list == null) {
                Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = SigLime) }
                return@Column
            }
            // اقتراحات الحرباية
            if (hints.isNotEmpty()) {
                SectionLabel("الحرباية تقترح")
                SigCard(Modifier.fillMaxWidth()) {
                    hints.take(4).forEachIndexed { i, h ->
                        val a = list.firstOrNull { it.pkg == h.pkg } ?: return@forEachIndexed
                        if (i > 0) HorizontalDivider(color = SigLine.copy(alpha = 0.5f))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(a, camo = 1f, size = 36)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(a.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(h.why, fontSize = 12.sp, color = SigMuted, lineHeight = 16.sp)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text("اكشفه", fontSize = 12.sp, color = SigOnLime, modifier = Modifier.clip(RoundedCornerShape(16.dp))
                                .background(SigLime).clickable { move(a.pkg, true) }.padding(horizontal = 12.dp, vertical = 5.dp))
                        }
                    }
                }
            }

            // المكشوفة
            val shown = list.filter { it.pkg in out }
            Zone("مكشوفة — خارج النفق", "بعنوانك الحقيقي · ${shown.size}", bg = SigSurface,
                Modifier.onGloballyPositioned { outZone = it.boundsInRoot() }) {
                if (shown.isEmpty()) Text("اسحب تطبيقاً إلى هنا ليخرج من النفق ويظهر بلونه الحقيقي.",
                    fontSize = 12.sp, color = SigMuted, modifier = Modifier.padding(vertical = 18.dp).fillMaxWidth(), textAlign = TextAlign.Center)
                else AppGrid(shown, camo = false, moved, other = { inZone }, onMove = { move(it, false) })
            }

            OutlinedTextField(query, { query = it }, label = { Text("بحث") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val q = query.trim().lowercase()
            val hidden = list.filter { it.pkg !in out && (q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.contains(q)) }
            Zone("متخفّية داخل النفق", "${list.count { it.pkg !in out }} تطبيقاً", bg = SigSurface2,
                Modifier.onGloballyPositioned { inZone = it.boundsInRoot() }) {
                AppGrid(hidden, camo = true, moved, other = { outZone }, onMove = { move(it, true) })
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Zone(title: String, sub: String, bg: androidx.compose.ui.graphics.Color, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).border(1.dp, SigLine, RoundedCornerShape(10.dp))
        .padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(sub, fontSize = 12.sp, color = SigMuted)
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppGrid(apps: List<CamoApps.App>, camo: Boolean, moved: Set<String>, other: () -> Rect, onMove: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 4, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        apps.forEach { a -> key(a.pkg) { AppCell(a, camo, a.pkg in moved, other, onMove, Modifier.weight(1f)) } }
        repeat((4 - apps.size % 4) % 4) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun AppCell(a: CamoApps.App, camo: Boolean, justMoved: Boolean, other: () -> Rect, onMove: (String) -> Unit, modifier: Modifier) {
    // التلوّن: اللي لسه متنقّل بيبدأ بشكله القديم ويتحوّل لشكله الجديد
    val target = if (camo) 1f else 0f
    val t = remember { Animatable(if (justMoved) 1f - target else target) }
    val still = com.redteam.snitunnel.ui.theme.reducedMotion()
    LaunchedEffect(camo) { t.animateTo(target, tween(if (still) 0 else 650)) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    var dragging by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Column(modifier.zIndex(if (dragging) 10f else 0f)
        .onGloballyPositioned { bounds = it.boundsInRoot() }
        .graphicsLayer { translationX = drag.x; translationY = drag.y; val s = if (dragging) 1.15f else 1f; scaleX = s; scaleY = s }
        .pointerInput(a.pkg, camo) {
            detectDragGesturesAfterLongPress(
                onDragStart = { dragging = true },
                onDragEnd = {
                    val c = bounds.center + drag
                    dragging = false; drag = Offset.Zero
                    if (other().contains(c)) onMove(a.pkg)
                },
                onDragCancel = { dragging = false; drag = Offset.Zero },
                onDrag = { ch, d -> ch.consume(); drag += d })
        }
        .clickable { onMove(a.pkg) }
        .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        AppIcon(a, t.value, 48)
        Spacer(Modifier.height(4.dp))
        Text(a.label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            color = if (camo) SigMuted else SigText, modifier = Modifier.padding(horizontal = 2.dp))
    }
}

/** أيقونة التطبيق: [camo] 0 = لونها الحقيقي، 1 = تمويه كاكي بنقط زيتوني */
@Composable
private fun AppIcon(a: CamoApps.App, camo: Float, size: Int) {
    val shape = RoundedCornerShape((size / 4).dp)
    Box(Modifier.size(size.dp).clip(shape).drawWithContent {
        drawContent()
        if (camo > 0.02f) {
            val step = 7.dp.toPx(); val r = 1.4.dp.toPx()
            var y = step / 2; var row = 0
            while (y < this.size.height) {
                var x = step / 2 + if (row % 2 == 1) step / 2 else 0f
                while (x < this.size.width) { drawCircle(SigLime.copy(alpha = 0.35f * camo), r, Offset(x, y)); x += step }
                y += step; row++
            }
        }
    }, contentAlignment = Alignment.Center) {
        val img = a.icon
        if (img != null) Image(img, a.label, Modifier.fillMaxSize(), colorFilter = ColorFilter.colorMatrix(camoMatrix(camo)))
        else Box(Modifier.fillMaxSize().background(SigLine), contentAlignment = Alignment.Center) {
            Text(a.label.take(1), color = SigSurface, fontSize = (size / 2).sp)
        }
    }
}
