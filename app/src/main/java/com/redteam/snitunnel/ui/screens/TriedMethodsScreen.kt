package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigButton as Button
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redteam.snitunnel.net.MyServer
import com.redteam.snitunnel.net.TriedMethods
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.quick.VpnControl
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.screens.lab.LabScaffold
import com.redteam.snitunnel.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * «خادمي»: ربط الخادم وجلب طرقه. (كانت «الطرق المجرَّبة»: قوايم الطرق راحت «طرقي»، والبحث راح «مستكشف المسارات».)
 * كل النصوص بالفصحى (قرار علي 2026-12-16).
 */
@Composable
fun TriedMethodsScreen(onBack: () -> Unit, onHunt: () -> Unit = {}, onOpenWays: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberBgScope()
    LaunchedEffect(Unit) { MyServer.load(ctx); TriedMethods.load(ctx) }
    val my by MyServer.state.collectAsStateWithLifecycle()
    val profiles by ProfileStore.get(ctx).profiles.collectAsStateWithLifecycle()
    val fromServer = profiles.filter { it.name.startsWith(MyServer.PREFIX) }

    var busy by rememberKept("Tried.busy") { false }
    var progress by rememberKept<MyServer.Progress?>("Tried.progress") { null }
    var message by rememberKept<String?>("Tried.msg") { null }
    var failed by rememberKept("Tried.failed") { false }
    var warnings by rememberKept("Tried.warn") { emptyList<String>() }
    var authRefused by rememberKept("Tried.auth") { false }
    var askUnpair by remember { mutableStateOf(false) }

    fun runTask(block: suspend ((MyServer.Progress) -> Unit) -> MyServer.Result) {
        busy = true; message = null; warnings = emptyList(); failed = false
        scope.launch {
            val r = runCatching { block { progress = it } }.getOrElse { MyServer.Result(false, it.message ?: "حدث خطأ غير متوقع.") }
            busy = false; progress = null
            message = r.message; failed = !r.ok; warnings = r.warnings
            authRefused = r.authRefused
        }
    }

    LabScaffold("خادمي", onBack, info = "يدخل التطبيق إلى خادمك ويقرأ الطرق المثبّتة عليه، ثم يضيفها أو يحدّثها هنا. يعمل مباشرة، وإن كان الدخول المباشر محجوباً يمرّ عبر طرق SSH المحفوظة.") {
        // ── خادمي ──
        SectionCard("خادمي", Icons.Outlined.Dns,
            subtitle = if (my.paired) "مربوط · ${maskIp(my.ip)}" else "اربط خادمك مرة واحدة لتُجلب الطرق منه تلقائياً") {
            if (!my.paired) PairForm(busy, keyMode = authRefused) { ip, user, pass -> runTask { cb -> MyServer.pair(ctx, ip, user, pass, cb) } }
            else {
                Info("العنوان", maskIp(my.ip) + if (my.domain.isNotBlank()) " · ${my.domain}" else "")
                Info("آخر جلب", if (my.fetchedAt > 0) ago(my.fetchedAt) else "لم يتم بعد")
                Info("عدد الطرق", "${fromServer.size}")
                if (my.note.isNotBlank()) Hint(my.note)
                Button(onClick = { runTask { cb -> MyServer.fetch(ctx, cb) } }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Outlined.CloudDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text("اجلب الطرق من الخادم")
                }
                TextButton(onClick = { askUnpair = true }, enabled = !busy) { Text("إلغاء الربط", color = BrandError) }
            }
            progress?.let { p ->
                LinearProgressIndicator(progress = { p.step.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
                Text("${p.step}/${p.total} · ${p.text}", fontSize = 13.sp, color = SigMuted)
            }
            if (busy && progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it, fontSize = 13.sp, color = if (failed) BrandError else SigLime) }
            warnings.forEach { Text("• $it", fontSize = 13.sp, color = BrandWarn) }
            if (authRefused && !busy) KeyCommandBox()
        }

        // 2.99.60 (#121): الطرق كلها في «طرقي». 2.99.61 (#122): والبحث كله في «مستكشف المسارات»
        if (my.paired) {
            Go("ابحث عن طرق جديدة", "في «مستكشف المسارات»: فودافون والواي فاي", onHunt)
            Go("كل الطرق في «طرقي»", "ما جاء من خادمك، وما وجده مستكشف المسارات", onOpenWays)
        }
        Spacer(Modifier.height(12.dp))
    }

    if (askUnpair) AlertDialog(
        onDismissRequest = { askUnpair = false },
        title = { Text("إلغاء ربط الخادم؟") },
        text = { Text("ستبقى الطرق الحالية كما هي، لكن لن يجلب التطبيق طرقاً جديدة حتى تربط الخادم مرة أخرى.") },
        confirmButton = { TextButton(onClick = { MyServer.unpair(ctx); askUnpair = false; message = null }) { Text("إلغاء الربط", color = BrandError) } },
        dismissButton = { TextButton(onClick = { askUnpair = false }) { Text("تراجع") } })
}

@Composable
private fun Go(title: String, about: String, open: () -> Unit) =
    SigCard(Modifier.fillMaxWidth(), onClick = open) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(about, fontSize = 13.sp, color = SigMuted)
            }
            Icon(Icons.Outlined.ChevronLeft, null, tint = SigLime)
        }
    }

@Composable
private fun PairForm(busy: Boolean, keyMode: Boolean, onPair: (String, String, String) -> Unit) {
    var ip by rememberKept("Tried.ip") { "" }
    var user by rememberKept("Tried.user") { "root" }
    var pass by remember { mutableStateOf("") }
    val okIp = MyServer.validAddress(ip)
    OutlinedTextField(ip, { ip = it.trim() }, label = { Text("عنوان الخادم (IP)") }, singleLine = true,
        isError = ip.isNotBlank() && !okIp,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth())
    OutlinedTextField(user, { user = it.trim() }, label = { Text("اسم المستخدم") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    SecretField(if (keyMode) "كلمة المرور (اختيارية بعد إضافة المفتاح)" else "كلمة المرور", pass, { pass = it })
    if (!keyMode) Hint("تُستخدم كلمة المرور مرة واحدة فقط: يثبّت التطبيق مفتاحاً خاصاً به على الخادم ثم يدخل به دون كلمة مرور. يُفضَّل الربط على شبكة Wi-Fi، لأن بعض شبكات الهاتف تحجب الدخول المباشر للخادم.")
    Button(onClick = { onPair(ip, user, pass) }, enabled = !busy && okIp && user.isNotBlank() && (keyMode || pass.isNotBlank()),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(if (keyMode) Icons.Outlined.Refresh else Icons.Outlined.Link, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
        Text(if (keyMode) "حاول مرة أخرى" else "اربط خادمي")
    }
}

/** خطوات «أمر الربط» لما الخادم يرفض كلمة المرور (الدخول من Termux) */
@Composable
private fun KeyCommandBox() {
    val ctx = LocalContext.current
    val cmd = remember { MyServer.keyCommand(ctx) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    SigCard(Modifier.fillMaxWidth(), border = SigLime) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("إضافة مفتاح التطبيق (مرة واحدة)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Step(1, "اضغط «انسخ أمر الربط».")
            Step(2, "افتح Termux وادخل إلى الخادم بالحساب root كما تفعل عادةً.")
            Step(3, "الصق الأمر واضغط Enter، وانتظر حتى تظهر الكلمة SNITUNNEL_KEY_OK.")
            Step(4, "ارجع إلى هنا واضغط «حاول مرة أخرى».")
            Button(onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(cmd))
                Toast.makeText(ctx, "نُسخ أمر الربط.", Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                Text("انسخ أمر الربط")
            }
            Hint("الأمر يضيف مفتاح التطبيق العام فقط، ولا يغيّر كلمة المرور ولا إعدادات الخادم. يبقى الخادم مغلقاً أمام الدخول بكلمات المرور.")
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text("$n.", fontSize = 13.sp, color = SigLime, modifier = Modifier.width(22.dp))
        Text(text, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@Composable
private fun Info(k: String, v: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(k, fontSize = 13.sp, color = SigMuted, modifier = Modifier.width(96.dp))
        Text(v, fontSize = 13.sp, style = mono(v))
    }
}

/** 185.12.34.56 ← 185.•••.•••.56 */
fun maskIp(ip: String): String {
    val p = ip.trim().split('.')
    // عزل من اليسار لليمين عشان الأرقام ماتتقلبش جوه النص العربي
    return "\u2066" + (if (p.size == 4) "${p[0]}.•••.•••.${p[3]}" else ip) + "\u2069"
}

/** «منذ 5 دقائق» */
fun ago(t: Long): String {
    val m = ((System.currentTimeMillis() - t) / 60_000).coerceAtLeast(0)
    fun c(n: Long, one: String, two: String, few: String) = "منذ " + when { n == 1L -> one; n == 2L -> two; n <= 10 -> "$n $few"; else -> "$n $one" }
    return when {
        m < 1 -> "الآن"
        m < 60 -> c(m, "دقيقة", "دقيقتين", "دقائق")
        m < 1440 -> c(m / 60, "ساعة", "ساعتين", "ساعات")
        else -> c(m / 1440, "يوم", "يومين", "أيام")
    }
}
