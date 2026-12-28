package com.redteam.snitunnel.ui.components

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.SpeedBook
import com.redteam.snitunnel.net.WifiHunter
import com.redteam.snitunnel.net.WifiHunterPlan
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PAGE = 25

/**
 * 2.99.57 «دفتر السرعة» (problems.md #114): مواقع الشبكة دي بأسرعها. مستكشف المسارات بيملاه لوحده، والدوسة على موقع = اتصال بيه أو قياسه.
 * [connecting] = وصّلنا، افتح قسم «الواي فاي».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeedBookPanel(serverKey: String?, netKey: String, here: Boolean, connecting: () -> Unit) {
    if (!here) { Hint("لكل شبكة واي فاي دفترها. اتصل بشبكة واي فاي لترى أسرع المواقع عليها."); return }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val live by WifiHunter.state.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    val sites by produceState<List<SpeedBook.Site>?>(null, netKey, serverKey, live.at, live.accepted / 5, tick) {
        value = withContext(Dispatchers.IO) { SpeedBook.sites(SpeedBook.load(ctx, netKey), serverKey?.let { WifiHunter.bookNames(ctx, it) }.orEmpty()) }
    }
    val all = sites ?: return
    var picked by remember(netKey) { mutableStateOf<SpeedBook.Kind?>(null) }
    val kind = picked ?: if (all.any { it.kind == SpeedBook.Kind.FAST }) SpeedBook.Kind.FAST else SpeedBook.Kind.NEW
    var open by remember(netKey) { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<String?>(null) }
    var shown by remember(kind) { mutableIntStateOf(PAGE) }

    fun measure(site: SpeedBook.Site) {
        val key = serverKey ?: return
        testing = site.name
        scope.launch {
            try {
                val v = withContext(Dispatchers.IO) { WifiHunter.measure(ctx, key, netKey, site) }
                if (v == null) toast(ctx, if (WifiHunter.isRunning()) "البحث يعمل الآن. انتظر حتى ينتهي." else "لا يمكن قياس هذا الموقع الآن. افصل الاتصال ثم أعد المحاولة.")
                else { picked = if (v >= com.redteam.snitunnel.net.WifiHunterMath.GOOD) SpeedBook.Kind.FAST else SpeedBook.Kind.SLOW; tick++ }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { toast(ctx, "تعذّر القياس: ${e.message}") } finally { testing = null }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text("الأسرع على هذه الشبكة", style = big(32))
            Text("يملؤه مستكشف المسارات تلقائياً أثناء البحث، ولكل شبكة ترتيبها. السرعة بوحدة ${ltr("Mbps")}.", fontSize = 14.sp, lineHeight = 22.sp, color = SigMuted)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, name) in listOf(SpeedBook.Kind.FAST to "ناجح", SpeedBook.Kind.SLOW to "بطيء", SpeedBook.Kind.NEW to "لم يُقَس")) {
                val on = k == kind; val shape = RoundedCornerShape(22.dp)
                Box(Modifier.heightIn(min = 44.dp).clip(shape).background(if (on) SigLime else androidx.compose.ui.graphics.Color.Transparent).border(1.dp, SigLime, shape)
                    .selectable(selected = on, role = Role.Tab) { picked = k; open = null }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text("$name · ${all.count { it.kind == k }}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) SigOnLime else SigLime, maxLines = 1)
                }
            }
        }
        val list = all.filter { it.kind == kind }
        if (list.isEmpty()) Hint(when (kind) {
            SpeedBook.Kind.FAST -> "لا يوجد موقع وصل إلى ${ltr("1 Mbps")} على هذه الشبكة بعد. ابدأ بحثاً من قسم «الواي فاي»."
            SpeedBook.Kind.SLOW -> "لا يوجد موقع بطيء مسجّل على هذه الشبكة."
            SpeedBook.Kind.NEW -> "قيست كل المواقع المعروفة على هذه الشبكة."
        })
        val top = maxOf(list.maxOfOrNull { it.best?.mbps ?: 0.0 } ?: 0.0, 12.0)
        Column {
            list.take(shown).forEach { s ->
                SiteRow(s, top, open == s.name, { open = if (open == s.name) null else s.name }) {
                    Button(onClick = { if (serverKey != null && WifiHunter.connectSite(ctx, serverKey, netKey, s)) connecting() else toast(ctx, ASK_VPN) }, enabled = serverKey != null && !live.running,
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).heightIn(min = 46.dp)) { Text("اتصل به", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = { measure(s) }, enabled = serverKey != null && testing == null && !live.running, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 6.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp)) { Text(if (testing == s.name) "يقيس…" else "قِس الآن (2 ميغابايت)", fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center) }
                }
            }
        }
        if (list.size > shown) TextButton(onClick = { shown += PAGE }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("اعرض المزيد (${list.size - shown})") }
    }
}

/** موقع: اسمه وسرعته وشريطها، والدوسة بتفتح منفذه ووقت قياسه و[actions] */
@Composable
private fun SiteRow(s: SpeedBook.Site, top: Double, open: Boolean, onClick: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val e = s.best; val fast = s.kind == SpeedBook.Kind.FAST; val known = s.kind != SpeedBook.Kind.NEW
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClickLabel = if (open) "إغلاق" else "تفاصيل", onClick = onClick).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SiteText(s.name, 14, SigText, Modifier.weight(1f))
                if (known && e!!.mbps <= 0) Text("لا يفتح", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CamoRust)
                else Text(if (known) f1(e!!.mbps) else "؟", style = big(24), color = if (fast) SigLime else if (known) CamoRust else SigMuted)
            }
            Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(SigLimeDim)) {
                if (known) Box(Modifier.fillMaxWidth((e!!.mbps / top).toFloat().coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(if (fast) SigLime else CamoRust))
            }
        }
        if (open) Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(info(s), fontSize = 14.sp, lineHeight = 21.sp, color = SigMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
        HorizontalLine()
    }
}

@Composable
private fun HorizontalLine() = Box(Modifier.fillMaxWidth().height(1.dp).background(SigLine))

private fun since(ms: Long): String {
    fun n(x: Long, one: String, two: String, few: String, many: String) = "قبل " + when (x) { 1L -> one; 2L -> two; in 3..10 -> "$x $few"; else -> "$x $many" }
    val m = ms / 60_000
    return when {
        m < 1 -> "الآن"
        m < 60 -> n(m, "دقيقة", "دقيقتين", "دقائق", "دقيقة")
        m < 24 * 60 -> n(m / 60, "ساعة", "ساعتين", "ساعات", "ساعة")
        else -> n(m / (24 * 60), "يوم", "يومين", "أيام", "يوماً")
    }
}

private fun info(s: SpeedBook.Site): String {
    val e = s.best ?: return "لم يُقَس على هذه الشبكة بعد."
    val via = (if (e.way.family != WifiHunterPlan.HY) "عبر ${ltr(e.way.family)}" else "") + if (e.way.port > 0) (if (e.way.family != WifiHunterPlan.HY) " · " else "") + "أفضل منفذ ${e.way.port}" else ""
    val ago = "قيس ${since(System.currentTimeMillis() - e.at)}"
    return listOf(via, ago, when (s.kind) {
        SpeedBook.Kind.FAST -> ""
        SpeedBook.Kind.SLOW -> "أقل من الحد فلا يُستخدم"
        SpeedBook.Kind.NEW -> "عيّنة صغيرة سريعة لم يتأكد قياسها بعد"
    }).filter { it.isNotBlank() }.joinToString(" · ")
}
