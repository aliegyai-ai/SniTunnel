package com.redteam.snitunnel.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.net.HuntRings
import com.redteam.snitunnel.net.MyServer
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.screens.lab.LabScaffold
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 2.90 (طلب علي): «عناوين البحث» — علي بيضيف عناوين الصيّاد يدوّر فيها (دايرة «عناويني»، أول دايرة خالص)،
 * ويقفل أو يفتح أي دايرة (فودافون، المصرية، القاعدة المصرية الكبيرة، …).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HuntRingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var mine by remember { mutableStateOf(HuntRings.mine(ctx)) }
    var input by rememberSaveable { mutableStateOf("") }
    var off by remember { mutableStateOf(HuntRings.off(ctx)) }
    var perDay by remember { mutableStateOf(HuntRings.dbPerDay(ctx)) }
    // القاعدة ممكن تبقى آلاف الأسماء — بتتقري برّه الـ main thread (أول مرة بس، وبعدين من الذاكرة)
    var rings by remember { mutableStateOf<List<HuntRings.Ring>>(emptyList()) }
    var db by remember { mutableStateOf<HuntRings.Db?>(null) }
    var dbChecked by remember { mutableStateOf(false) }
    LaunchedEffect(mine, off) {
        val (d, r) = withContext(Dispatchers.IO) { HuntRings.db(ctx) to HuntRings.allWithOff(ctx) }
        db = d; rings = r
        dbChecked = true
    }
    val netKey = remember { NetworkMemory.current(ctx).first }
    LaunchedEffect(Unit) { TriedMethods.load(ctx) }
    val tried by TriedMethods.entries.collectAsStateWithLifecycle()
    val hunt by ConnectionHunter.state.collectAsStateWithLifecycle()
    // عناوين عندها طريقة شغّالة (كعنوان اتصال أو كاسم تمويه)
    val liveHosts = remember(tried) {
        tried.filter { it.live() }.flatMap { e ->
            listOf(e.profile.vServer, e.profile.vSni, e.profile.hySni, e.profile.awgI1Sni).map { it.trim().lowercase() }
        }.filter { it.isNotBlank() }.toSet()
    }
    var shown by remember { mutableStateOf(60) }
    var askDelete by remember { mutableStateOf<String?>(null) }
    var askClear by remember { mutableStateOf(false) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    fun add(text: String) {
        val n = HuntRings.addMine(ctx, text)
        mine = HuntRings.mine(ctx)
        toast(if (n > 0) "أُضيف $n عنواناً — يبدأ الصيّاد بها في الجولة التالية" else "لا توجد عناوين جديدة صالحة")
        if (n > 0) input = ""
    }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.let { add(it) } ?: run { if (uri != null) toast("تعذّرت قراءة الملف") }
    }

    LabScaffold("عناوين البحث", onBack, info = "عناويني: أسماء مواقع أو عناوين IP تضيفها أنت، ويبدأ الصيّاد بها قبل أي دائرة أخرى. " +
        "الاسم الذي على Cloudflare يُجرَّب كعنوان اتصال، وأي اسم موقع يُجرَّب كاسم تمويه (SNI) لـ Hysteria2 وAmneziaWG. " +
        "عنوان IP خارج Cloudflare لا يفيد الصيّاد.\n\n" +
        "• الصق عنواناً في كل سطر (أو بينها فاصلة)، أو استورد ملف نص. الروابط الكاملة تُقبل (يُؤخذ الاسم منها).\n\n" +
        "• اضغط مطوّلاً على عنوان لحذفه.\n\n" +
        "الدوائر: أوقف أي دائرة لا تريد أن يبحث فيها الصيّاد. «القاعدة المصرية» عشرات الآلاف من الأسماء: المواقع الأكثر زيارةً في مصر (من بيانات Chrome، بأي امتداد)، والأسماء المصرية (حكومة، جامعات، مصارف، اتصالات، أخبار، تسوق، وما في سجلات الشهادات العامة)، مختلطةً في كل جولة، " +
        "يأخذ منها الصيّاد ${HuntRings.DB_SAMPLE} اسماً في كل جولة: ${HuntRings.DB_TURN} جولات ثم يترك الدور لباقي الدوائر ربع ساعة ويعود، حتى الحد اليومي، ويكمل في اليوم التالي من حيث توقف.\n\n" +
        "أسماء في اليوم: «تلقائي» بلا حد على الواي فاي و${HuntRings.DB_AUTO_CELL} اسم على بيانات الجوال. وفي كل الأحوال يتوقف الصيّاد عند حد الاستهلاك اليومي (${HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت لكل شبكة). " +
        "معظم الأسماء يكفيها فحص سريع ببضعة كيلوبايتات، والاختبار الكامل (حوالي 1 ميغابايت) للأسماء الواعدة فقط.") {

        SectionCard("عناويني", Icons.Filled.Bookmarks, subtitle = if (mine.isEmpty()) "لا توجد عناوين بعد" else "${mine.size} عنواناً — يبدأ الصيّاد بها") {
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().heightIn(min = 110.dp),
                label = { Text("أسماء مواقع أو عناوين IP") },
                placeholder = { Text("www.example.com.eg\n104.16.1.1") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { add(input) }, enabled = input.isNotBlank(), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("إضافة") }
                OutlinedButton(onClick = { fileLauncher.launch(arrayOf("text/*", "*/*")) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("من ملف")
                }
            }
            if (mine.isNotEmpty()) {
                HorizontalDivider(color = SigLine)
                mine.take(shown).forEach { h ->
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { askDelete = h }).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(h, style = MonoStyle, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (h in liveHosts) Text("تعمل", fontSize = 12.sp, color = SigLime)
                    }
                }
                if (mine.size > shown) TextButton(onClick = { shown += 200 }) { Text("عرض المزيد (${mine.size - shown})") }
                TextButton(onClick = { askClear = true }) { Text("مسح الكل", color = BrandError) }
            }
        }

        // ابدأ/أعد البحث فوراً (الصيّاد بيبدأ بـ «عناويني»)
        if (mine.isNotEmpty()) {
            val key = remember { MyServer.credId(ctx) ?: ConnectionHunter.firstHuntable(ctx) }
            if (key != null) Button(onClick = {
                if (hunt.running) ConnectionHunter.searchNow() else ConnectionHunter.start(ctx, key, fresh = true)
                toast("الصيّاد يبدأ بعناوينك")
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Icon(Icons.Filled.TravelExplore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                Text(if (hunt.running) "ابحث في عناويني الآن" else "ابدأ الصيّاد بعناويني")
            }
        }

        SectionCard("الدوائر", Icons.Filled.TravelExplore, subtitle = "بالترتيب — أوقف ما لا تريد البحث فيه") {
            rings.forEach { r ->
                val count = when (r.id) {
                    HuntRings.MINE -> "${mine.size} عنواناً"
                    HuntRings.DB -> db?.let { d ->
                        val lim = HuntRings.dbLimit(ctx, netKey)
                        "${d.hosts.size} اسماً · ${d.hosts.count { it.cf }} على Cloudflare\n" +
                            "وصل إلى ${minOf(HuntRings.dbPos(ctx, netKey), d.hosts.size)} هنا · اليوم ${HuntRings.dbToday(ctx, netKey)}" +
                            if (lim == Int.MAX_VALUE) " (بلا حد)" else " من $lim"
                    }.orEmpty()
                    HuntRings.WIDE -> "عناوين Cloudflare عشوائية والدفتر"
                    HuntRings.PHONE -> "${r.hosts.size} اسماً من تطبيقاتك"
                    else -> "${r.hosts.size} اسماً"
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(r.name, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(count, fontSize = 12.sp, color = SigMuted, maxLines = if (r.id == HuntRings.DB) 2 else 1, overflow = TextOverflow.Ellipsis)
                    }
                    Switch(checked = r.id !in off, enabled = r.id != HuntRings.WIDE, onCheckedChange = {
                        HuntRings.setOn(ctx, r.id, it); off = HuntRings.off(ctx)
                    })
                }
            }
            val d = db
            if (!dbChecked) Text("جارٍ التحميل…", fontSize = 12.sp, color = SigMuted)
            else if (d == null) Text("القاعدة المصرية غير موجودة في هذه النسخة.", fontSize = 12.sp, color = SigMuted)
            else {
                // 2.92: أسماء القاعدة في اليوم (علي: «ليه كل يوم 200 بس»)
                Spacer(Modifier.height(8.dp))
                Text("أسماء القاعدة في اليوم", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                val choices = HuntRings.DB_PER_DAY_CHOICES
                SegmentedTabs(choices.map {
                    when (it) { HuntRings.DB_AUTO -> "تلقائي"; HuntRings.DB_UNLIMITED -> "بلا حد"; else -> "$it" }
                }, choices.indexOf(perDay).coerceAtLeast(0)) { i ->
                    perDay = choices[i]; HuntRings.setDbPerDay(ctx, perDay)
                }
                Spacer(Modifier.height(4.dp))
                Text(when (perDay) {
                    HuntRings.DB_AUTO -> "بلا حد على الواي فاي، و${HuntRings.DB_AUTO_CELL} على بيانات الجوال"
                    HuntRings.DB_UNLIMITED -> "بلا حد على كل الشبكات (حتى حد الاستهلاك اليومي)"
                    else -> "$perDay اسم في اليوم على كل شبكة"
                }, fontSize = 12.sp, color = SigMuted)
                Spacer(Modifier.height(8.dp))
                // ⁦…⁩ = اتجاه من الشمال لليمين، عشان التاريخ مايتقلبش في الواجهة العربية (كان بيظهر 17-12-2026)
                Text("آخر تحديث للقاعدة: \u2066${d.built}\u2069", fontSize = 12.sp, color = SigMuted)
            }
        }
    }

    askDelete?.let { h ->
        AlertDialog(onDismissRequest = { askDelete = null }, title = { Text("حذف العنوان؟") }, text = { Text(h, style = MonoStyle) },
            confirmButton = { TextButton(onClick = { HuntRings.removeMine(ctx, h); mine = HuntRings.mine(ctx); askDelete = null }) {
                Text("حذف", color = BrandError) } },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("إلغاء") } })
    }
    if (askClear) AlertDialog(onDismissRequest = { askClear = false }, title = { Text("مسح كل عناويني؟") },
        text = { Text("سيُحذف ${mine.size} عنواناً من «عناويني». الدوائر الأخرى لن تتأثر.") },
        confirmButton = { TextButton(onClick = { HuntRings.clearMine(ctx); mine = emptyList(); askClear = false }) { Text("مسح", color = BrandError) } },
        dismissButton = { TextButton(onClick = { askClear = false }) { Text("إلغاء") } })
}
