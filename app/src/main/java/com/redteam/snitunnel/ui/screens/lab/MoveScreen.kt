package com.redteam.snitunnel.ui.screens.lab

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.formatBytes
import com.redteam.snitunnel.net.DualRules
import com.redteam.snitunnel.net.QuicMove
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.launch

/** 2.99.95 «نقل الجلسة» (problems.md #175): الجلسة 2 تتفتح من جوه الجلسة 1 وتكمّل على الطريق المباشر — تنفع هنا ولا لأ؟ */
@Composable
fun MoveScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences("move_test", Context.MODE_PRIVATE) }
    val store = remember { ProfileStore.get(ctx) }; val s = remember { AppSettings(ctx) }
    val ways = remember { store.profiles.value.filter { DualRules.usable(it) } }
    var one by rememberKept("Move.one") { sp.getString("one", null)?.takeIf { store.get(it) != null } ?: s.dualOne }
    var code by rememberKept("Move.code") { sp.getString("code", "").orEmpty() }
    var known by rememberKept("Move.known") { sp.getString("known", null) ?: QuicMove.nameOf(store.get(one)) }
    var wanted by rememberKept("Move.wanted") { sp.getString("wanted", null) ?: QuicMove.nameOf(store.get(s.dualTwo)) }
    var mb by rememberKept("Move.mb") { sp.getInt("mb", 5) }
    var running by rememberKept("Move.running") { false }
    var phase by rememberKept("Move.phase") { "" }
    var error by rememberKept("Move.error") { "" }
    var steps by rememberKept("Move.steps") { emptyList<QuicMove.Step>() }
    var asked by rememberKept("Move.asked") { "" to "" }
    val scope = rememberBgScope()
    val codeOk = QuicMove.validCode(code); val pick = ways.firstOrNull { it.id == one }

    LabScaffold("نقل الجلسة", onBack, info = "تختبر فكرة واحدة: تُفتح جلسة جديدة من داخل الجلسة 1، ثم تنتقل إلى الطريق المباشر وتكمل دون المرور بالجلسة 1.\n\n" +
        "بعد النقل تُفصل الجلسة 1 عن التجربة، ثم ينزّل التطبيق البيانات على الطريق المباشر ويراقب ثبات الاتصال 20 ثانية. وفي النهاية يجرّب اتصالاً عادياً على المنفذ نفسه للمقارنة.\n\n" +
        "تحتاج إلى برنامج التجربة على خادمك (server/move-test.sh)، وهو يطبع الكود. نفّذها على بيانات الهاتف والواي فاي مغلق، ويُفضّل أن يكون الـ VPN متوقفاً.") {
        SetGroup("إعدادات التجربة", icon = Icons.Outlined.Tune) {
            SetPick("الجلسة 1", one, listOf(Opt("", "لم تُختر")) + ways.map { Opt(it.id, it.name, it.protocol.label) }) { one = it; known = QuicMove.nameOf(store.get(it)) }
            SetPick("حجم التنزيل", "$mb", listOf(1, 5, 10, 20).map { Opt("$it", "$it MB") }) { mb = it.toInt() }
            SetBlock {
                OutlinedTextField(code, { code = it.trim() }, label = { Text("كود الخادم") }, singleLine = true, enabled = !running, isError = code.isNotBlank() && !codeOk, modifier = Modifier.fillMaxWidth(),
                    supportingText = if (code.isNotBlank() && !codeOk) ({ Text("الكود غير صحيح. انسخه كاملاً كما طبعه الخادم.") }) else null)
                OutlinedTextField(known, { known = it.trim() }, label = { Text("اسم يعمل على هذه الشبكة (للمقارنة)") }, singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(wanted, { wanted = it.trim() }, label = { Text("اسم الجلسة 2 (للمقارنة)") }, singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth())
            }
        }
        Button(onClick = {
            val p = pick ?: return@Button
            sp.edit().putString("one", one).putString("code", code).putString("known", known).putString("wanted", wanted).putInt("mb", mb).apply()
            running = true; steps = emptyList(); error = ""; asked = known to wanted
            scope.launch {
                try { QuicMove.run(ctx, p, code, listOf(known, wanted), mb, { phase = it }) { steps = steps + it } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { error = "لم تُفتح الجلسة 1: ${e.message ?: e.javaClass.simpleName}" }
                finally { running = false; phase = "" }
            }
        }, enabled = !running && codeOk && pick != null, modifier = Modifier.fillMaxWidth()) { Text(if (running) "جارٍ التجربة…" else "ابدأ التجربة") }
        if (running) { LinearProgressIndicator(Modifier.fillMaxWidth()); Hint(phase) }
        if (error.isNotBlank()) Hint(error, error = true)
        if (steps.isNotEmpty()) MoveResult(steps, if (running) null else QuicMove.verdict(steps, asked.first, asked.second))
    }
}

@Composable
fun MoveResult(steps: List<QuicMove.Step>, v: QuicMove.Verdict?) = SectionCard("النتيجة", Icons.Outlined.Science) {
    if (v != null) {
        Text(v.title, fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = when (v.tone) { QuicMove.Tone.GOOD -> SigLime; QuicMove.Tone.BAD -> BrandError; else -> BrandWarn })
        Text(v.more, fontSize = 14.sp, lineHeight = 21.sp)
    }
    steps.forEach { s ->
        HorizontalDivider(color = SigLimeDim)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when (s.e) { "open" -> "الفتح عبر الجلسة 1"; "probe" -> "الانتقال إلى الطريق المباشر"; "down" -> "التنزيل مباشرة"; "up" -> "الرفع مباشرة"; "hold" -> "الثبات 20 ثانية"; else -> "اتصال عادي باسم ${s.name}" }, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
            Text(when { s.bytes > 0 -> formatBytes(s.bytes) + if (s.ok) "" else " ثم توقف"; s.ok -> "نجح"; s.e == "probe" && s.inPackets == 0L -> "لا رد"; else -> "فشل" }, fontSize = 14.sp, color = if (s.ok) SigLime else BrandError)
        }
    }
}
