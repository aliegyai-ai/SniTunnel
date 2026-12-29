package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.TravelExplore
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
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.net.HuntRings
import com.redteam.snitunnel.net.MyServer
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.ui.components.SectionCard
import com.redteam.snitunnel.ui.screens.lab.LabScaffold
import com.redteam.snitunnel.ui.theme.*

/** «عناويني» (2.90، طلب علي): عناوين يضيفها بنفسه، ومستكشف المسارات بيبدأ بيها قبل كل المجموعات */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HuntRingsScreen(onBack: () -> Unit, onHunt: () -> Unit = {}) {
    val ctx = LocalContext.current
    var mine by remember { mutableStateOf(HuntRings.mine(ctx)) }
    var input by rememberSaveable { mutableStateOf("") }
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
        toast(if (n > 0) "أُضيف $n عنواناً — يبدأ مستكشف المسارات بها في الجولة التالية" else "لا توجد عناوين جديدة صالحة")
        if (n > 0) input = ""
    }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.let { add(it) } ?: run { if (uri != null) toast("تعذّرت قراءة الملف") }
    }

    LabScaffold("عناويني", onBack, info = "أسماء مواقع أو عناوين IP تضيفها أنت، ويبدأ مستكشف المسارات بها قبل أي مجموعة أخرى. " +
        "الاسم الذي على Cloudflare يُجرَّب كعنوان اتصال، وأي اسم موقع يُجرَّب كاسم تمويه (SNI) لـ Hysteria2 وAmneziaWG. " +
        "عنوان IP خارج Cloudflare لا يفيد مستكشف المسارات.\n\n" +
        "• الصق عنواناً في كل سطر (أو بينها فاصلة)، أو استورد ملف نص. الروابط الكاملة تُقبل (يُؤخذ الاسم منها).\n\n" +
        "• اضغط مطوّلاً على عنوان لحذفه.") {

        SectionCard("عناويني", Icons.Outlined.Bookmarks, subtitle = if (mine.isEmpty()) "لا توجد عناوين بعد" else "${mine.size} عنواناً — يبدأ مستكشف المسارات بها") {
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
                HorizontalDivider(color = com.redteam.snitunnel.ui.theme.SigLimeDim)
                mine.take(shown).forEach { h ->
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { askDelete = h }).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(h, style = MonoStyle, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (h in liveHosts) Text("تعمل", fontSize = 13.sp, color = SigLime)
                    }
                }
                if (mine.size > shown) TextButton(onClick = { shown += 200 }) { Text("عرض المزيد (${mine.size - shown})") }
                TextButton(onClick = { askClear = true }) { Text("مسح الكل", color = BrandError) }
            }
        }

        // ابدأ/أعد البحث فوراً (مستكشف المسارات بيبدأ بـ «عناويني»)
        if (mine.isNotEmpty()) {
            val key = remember { MyServer.credId(ctx) ?: ConnectionHunter.firstHuntable(ctx) }
            if (key != null) Button(onClick = {
                if (hunt.running) ConnectionHunter.searchNow() else ConnectionHunter.start(ctx, key, fresh = true)
                toast("مستكشف المسارات يبدأ بعناوينك")
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Icon(Icons.Outlined.TravelExplore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                Text(if (hunt.running) "ابحث في عناويني الآن" else "ابدأ مستكشف المسارات بعناويني")
            }
        }

        // 2.99.61: المجموعات نفسها (تشغيل وإيقاف وعدد القاعدة) راحت تاب «مستكشف المسارات»، جوه كل محطة
        TextButton(onClick = onHunt, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("كل مجموعات البحث في «مستكشف المسارات»") }
        Spacer(Modifier.height(12.dp))
    }

    askDelete?.let { h ->
        AlertDialog(onDismissRequest = { askDelete = null }, title = { Text("حذف العنوان؟") }, text = { Text(h, style = MonoStyle) },
            confirmButton = { TextButton(onClick = { HuntRings.removeMine(ctx, h); mine = HuntRings.mine(ctx); askDelete = null }) {
                Text("حذف", color = BrandError) } },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("إلغاء") } })
    }
    if (askClear) AlertDialog(onDismissRequest = { askClear = false }, title = { Text("مسح كل عناويني؟") },
        text = { Text("سيُحذف ${mine.size} عنواناً من «عناويني». المجموعات الأخرى لن تتأثر.") },
        confirmButton = { TextButton(onClick = { HuntRings.clearMine(ctx); mine = emptyList(); askClear = false }) { Text("مسح", color = BrandError) } },
        dismissButton = { TextButton(onClick = { askClear = false }) { Text("إلغاء") } })
}
