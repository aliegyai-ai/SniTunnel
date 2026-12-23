package com.redteam.snitunnel.ui.screens

import android.widget.Toast
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
 * 2.74: «الطرق المجرَّبة» — خادمي (الربط والجلب) + الطرق من الخادم + الطرق التي نجحت سابقاً.
 * كل النصوص بالفصحى (قرار علي 2026-12-16).
 */
@Composable
fun TriedMethodsScreen(onBack: () -> Unit, onGoHome: () -> Unit, onOpenRings: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberBgScope()
    LaunchedEffect(Unit) { MyServer.load(ctx); TriedMethods.load(ctx) }
    val my by MyServer.state.collectAsStateWithLifecycle()
    val tried by TriedMethods.entries.collectAsStateWithLifecycle()
    val profiles by ProfileStore.get(ctx).profiles.collectAsStateWithLifecycle()
    val fromServer = profiles.filter { it.name.startsWith(MyServer.PREFIX) }
    val hunt by com.redteam.snitunnel.net.ConnectionHunter.state.collectAsStateWithLifecycle()
    val hunting = hunt.running
    // 2.83: عدّاد انتظار الصيّاد
    var tickNow by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hunt.waitUntil) {
        while (hunt.waitUntil > System.currentTimeMillis()) { tickNow = System.currentTimeMillis(); delay(1000) }
        tickNow = System.currentTimeMillis()
    }
    val now = System.currentTimeMillis()
    // 2.75.1: كارت واحد لكل طريق (كل أسماء التمويه/العناوين بتاعته جوّاه)
    val (liveList, notLive) = TriedMethods.routes(tried, now).partition { it.live(now) }
    // 2.80: «شغّالة جزئياً أو لفترة قصيرة» (آخر 24 ساعة) — قسم لوحده
    val (partialList, pastList) = notLive.partition { now - it.partialAt < 24 * 3600_000L }

    var busy by rememberKept("Tried.busy") { false }
    var progress by rememberKept<MyServer.Progress?>("Tried.progress") { null }
    var message by rememberKept<String?>("Tried.msg") { null }
    var failed by rememberKept("Tried.failed") { false }
    var warnings by rememberKept("Tried.warn") { emptyList<String>() }
    var authRefused by rememberKept("Tried.auth") { false }
    var askUnpair by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf<TriedMethods.Route?>(null) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

    fun connectTo(id: String) {
        val store = ProfileStore.get(ctx)
        store.setActive(id); com.redteam.snitunnel.net.WifiHunter.userPicked(ctx)
        // 2.83: الصيّاد بيكمّل في الخلفية — تجاربه بتطلع على الشبكة الحقيقية (التطبيق مستثنى من الـ VPN)
        scope.launch {
            if (VpnControl.isActive) { VpnControl.disconnect(ctx); delay(1200) }
            if (!VpnControl.connect(ctx, exact = true)) toast("اضغط زر الاتصال في الشاشة الرئيسية لمنح إذن الشبكة الافتراضية.")
            onGoHome()
        }
    }

    fun runTask(block: suspend ((MyServer.Progress) -> Unit) -> MyServer.Result) {
        busy = true; message = null; warnings = emptyList(); failed = false
        scope.launch {
            val r = runCatching { block { progress = it } }.getOrElse { MyServer.Result(false, it.message ?: "حدث خطأ غير متوقع.") }
            busy = false; progress = null
            message = r.message; failed = !r.ok; warnings = r.warnings
            authRefused = r.authRefused
        }
    }

    LabScaffold("الطرق المجرَّبة", onBack, info = "خادمي: يدخل التطبيق إلى خادمك ويقرأ الطرق المثبّتة عليه، ثم يضيفها أو يحدّثها هنا. يعمل مباشرة، وإن كان الدخول المباشر محجوباً يمرّ عبر طرق SSH المحفوظة.\n\n" +
        "الصيّاد قسمان. «الواي فاي»: كل المواقع تعمل لكن سرعتها تختلف، فيقيس طرق خادمك ويستخدم أسرعها. «فودافون»: يبحث عن طريق يتجاوز الحجب على بيانات الجوال؛ يتأكد سريعاً من الطرق القديمة، ثم يبحث عن طرق جديدة. إن شغّلته من هنا فهو يحفظ الطرق ولا يتصل بها، وإن بدأ من زر الاتصال فهو يتصل بأول طريقة تردّ ويكمل التأكيد في الخلفية. يتوقف وحده بعد 3 أنواع مؤكَّدة، أو عند انتهاء كل الدوائر، أو عند حد اليوم.\n\n" +
        "تعمل جزئياً أو لفترة قصيرة: ليست نجاحاً كاملاً، لكنها قد تكفي عند الحاجة. شغّل الصيّاد ليبحث عن نسخة كاملة منها.\n\n" +
        "• اضغط أي طريقة للاتصال بها، واضغط مطوّلاً للحذف.") {
        // ── خادمي ──
        SectionCard("خادمي", Icons.Filled.Dns,
            subtitle = if (my.paired) "مربوط · ${maskIp(my.ip)}" else "اربط خادمك مرة واحدة لتُجلب الطرق منه تلقائياً") {
            if (!my.paired) PairForm(busy, keyMode = authRefused) { ip, user, pass -> runTask { cb -> MyServer.pair(ctx, ip, user, pass, cb) } }
            else {
                Info("العنوان", maskIp(my.ip) + if (my.domain.isNotBlank()) " · ${my.domain}" else "")
                Info("آخر جلب", if (my.fetchedAt > 0) ago(my.fetchedAt) else "لم يتم بعد")
                Info("عدد الطرق", "${fromServer.size}")
                if (my.note.isNotBlank()) Hint(my.note)
                Button(onClick = { runTask { cb -> MyServer.fetch(ctx, cb) } }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Filled.CloudDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text("اجلب الطرق من الخادم")
                }
                TextButton(onClick = { askUnpair = true }, enabled = !busy) { Text("إلغاء الربط", color = BrandError) }
            }
            progress?.let { p ->
                LinearProgressIndicator(progress = { p.step.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
                Text("${p.step}/${p.total} · ${p.text}", fontSize = 12.sp, color = SigMuted)
            }
            if (busy && progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it, fontSize = 13.sp, color = if (failed) BrandError else SigLime) }
            warnings.forEach { Text("• $it", fontSize = 12.sp, color = BrandWarn) }
            if (authRefused && !busy) KeyCommandBox()
        }

        // ── 2.75: الصيّاد ──
        if (my.paired) SectionCard("الصيّاد", Icons.Filled.TravelExplore) {
            // 2.99.52 (طلب علي): قسمين — «فودافون» للحجب، و«الواي فاي» للسرعة
            HunterSections(MyServer.credId(ctx)?.takeIf { fromServer.isNotEmpty() }) { canStart ->
                // 2.90: عناويني + تشغيل/إيقاف الدواير
                OutlinedButton(onClick = onOpenRings, modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)) {
                    Text("عناوين البحث (${com.redteam.snitunnel.net.HuntRings.mine(ctx).size} من عناويني)")
                }
                if (hunting) {
                    Text(hunt.status, fontSize = 13.sp, lineHeight = 18.sp)
                    if (hunt.checkedRoutes > 0) Text("الطرق القديمة: ${hunt.liveRoutes} من ${hunt.checkedRoutes} ما زالت تعمل (${hunt.liveCount} من ${hunt.checked} نسخ)", fontSize = 12.sp, color = SigMuted)
                    if (hunt.cfBlocked) Text("Cloudflare مغلق على هذه الشبكة — يُعاد فحصه كل 30 دقيقة", fontSize = 12.sp, color = BrandWarn)
                    // 2.77: دوائر البحث + حد اليوم على الشبكة
                    if (hunt.ring.isNotBlank()) Text(hunt.ring, fontSize = 12.sp, color = SigMuted)
                    // 2.79: بصمة الحجب + المحاولات القريبة
                    if (hunt.traits.isNotBlank()) Text(hunt.traits, fontSize = 12.sp, color = BrandWarn)
                    if (hunt.nearMiss > 0) Text("${hunt.nearMiss} نسخة معدّلة من محاولات اقتربت من النجاح", fontSize = 12.sp, color = SigMuted)
                    if (hunt.partials > 0) Text("تعمل جزئياً أو لفترة قصيرة: ${hunt.partials}", fontSize = 12.sp, color = SigMuted)
                    Text("بحث اليوم على هذه الشبكة: ${com.redteam.snitunnel.formatBytes(hunt.dayBytes)} من " +
                        "${com.redteam.snitunnel.net.HuntRings.DAY_BUDGET / (1024 * 1024)} ميغابايت", fontSize = 12.sp, color = SigMuted)
                    Text("طرق جديدة في هذا البحث: ${hunt.found.size}" + if (hunt.round > 0) " · الجولة ${hunt.round}" else "",
                        fontSize = 12.sp, color = if (hunt.found.isNotEmpty()) SigLime else SigMuted)
                    Text("الاستهلاك: ${com.redteam.snitunnel.formatBytes(hunt.bytes)}", fontSize = 12.sp, color = SigMuted)
                    // 2.83: سبب التخطّي + الانتظار و«ابحث الآن»
                    if (hunt.skipped.isNotBlank()) Text(hunt.skipped, fontSize = 12.sp, color = SigMuted)
                    if (hunt.waitUntil > tickNow) {
                        val left = ((hunt.waitUntil - tickNow) / 1000).coerceAtLeast(0)
                        val clock = "%d:%02d".format(java.util.Locale.US, left / 60, left % 60)
                        Text(if (hunt.waitWhy == "budget") "بلغ البحث حد اليوم على هذه الشبكة — يُستأنف بعد $clock"
                            else if (hunt.waitWhy == "enough") "تعمل هنا 3 أنواع طرق مختلفة — يكفي؛ التأكد منها بعد $clock"
                            else "انتهت كل الدوائر دون جديد — الجولة التالية بعد $clock", fontSize = 12.sp, color = BrandWarn)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hunt.waitUntil > tickNow && hunt.waitWhy != "budget")
                            OutlinedButton(onClick = { com.redteam.snitunnel.net.ConnectionHunter.searchNow() }, modifier = Modifier.weight(1f)) {
                                Text("ابحث الآن")
                            }
                        OutlinedButton(onClick = { com.redteam.snitunnel.net.ConnectionHunter.stop() }, modifier = Modifier.weight(1f)) {
                            Text("أوقف البحث", color = BrandError)
                        }
                    }
                } else {
                    hunt.error?.let { Text(it, fontSize = 12.sp, color = BrandError) }
                    // 2.99.53 (#107): نتيجة آخر بحث — ولو فيه طريق شغّال: «اتصل» الأول، والبحث عن جديد بزرار لوحده
                    if (hunt.serverKey.isNotBlank() && hunt.status.isNotBlank())
                        Text(hunt.status, fontSize = 13.sp, lineHeight = 18.sp, color = if (hunt.ready != null) SigLime else SigMuted)
                    val ready = hunt.ready
                    val enabled = canStart && !busy && fromServer.isNotEmpty()
                    if (ready != null) {
                        Button(onClick = { connectTo(TriedMethods.prepare(ctx, ready)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("اتصل بـ \u2068${com.redteam.snitunnel.net.ComboLife.routeLabel(ready)}\u2069")
                        }
                        OutlinedButton(onClick = {
                            MyServer.credId(ctx)?.let { com.redteam.snitunnel.net.ConnectionHunter.start(ctx, it, fresh = true) }
                        }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("ابحث عن طرق جديدة") }
                    } else Button(onClick = {
                        MyServer.credId(ctx)?.let { com.redteam.snitunnel.net.ConnectionHunter.start(ctx, it) }
                    }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.TravelExplore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text("شغّل الصيّاد")
                    }
                }
            }
        }

        // ── شغّالة الآن ──
        SectionLabel("تعمل الآن", Modifier.padding(top = 6.dp))
        if (liveList.isEmpty()) Hint("لا توجد طريقة تعمل خلال آخر 6 ساعات. شغّل الصيّاد ليتأكد من الطرق القديمة ويبحث عن جديدة.")
        else liveList.forEach { r ->
            val lv = r.liveVariants(now)
            MethodRow(r.label, variantsLine(r.best.profile, lv.map { it.profile }),
                "${r.netLabel.ifBlank { "شبكة غير معروفة" }} · ${if (r.onlyReplied(now)) "ردّت ولم يكتمل تأكيدها،" else "تأكّدت"} ${ago(r.liveAt)}" +
                    (if (r.ring.isNotBlank()) " · من دائرة: ${r.ring}" else ""),
                badge = if (r.isNew) "جديدة ✨" else null,
                onClick = { connectTo(TriedMethods.prepare(ctx, r)) },
                onLongClick = { askDelete = r })
        }

        // ── 2.80: تعمل جزئياً أو لفترة قصيرة ──
        if (partialList.isNotEmpty()) {
            SectionLabel("تعمل جزئياً أو لفترة قصيرة", Modifier.padding(top = 6.dp))
            partialList.forEach { r ->
                MethodRow(r.label, variantsLine(r.best.profile, r.variants.map { it.profile }),
                    "${r.netLabel.ifBlank { "شبكة غير معروفة" }} · ${r.partialNote.ifBlank { "تعمل جزئياً" }} · ${ago(r.partialAt)}" +
                        (if (r.ring.isNotBlank()) " · من دائرة: ${r.ring}" else ""),
                    badge = "◐",
                    onClick = { connectTo(TriedMethods.prepare(ctx, r)) },
                    onLongClick = { askDelete = r })
            }
        }

        // ── نجحت سابقاً ──
        SectionLabel("نجحت سابقاً", Modifier.padding(top = 6.dp))
        if (pastList.isEmpty()) Hint("ستظهر هنا كل طريقة نجحت من قبل ولم تُؤكَّد حديثاً.")
        else {
            pastList.forEach { r ->
                MethodRow(r.label, variantsLine(r.best.profile, r.variants.map { it.profile }),
                    "${r.netLabel.ifBlank { "شبكة غير معروفة" }} · " +
                        (if (r.stopped) "توقفت على هذه الشبكة ${ago(r.deadAt)}" else "آخر نجاح ${ago(r.lastAt)}") +
                        (if (r.count > 0) " · ${times(r.count)}" else "") +
                        (if (r.ring.isNotBlank()) " · من دائرة: ${r.ring}" else ""),
                    onClick = { connectTo(TriedMethods.prepare(ctx, r)) },
                    onLongClick = { askDelete = r })
            }
        }

        // ── مفاتيح الخادم ──
        if (fromServer.isNotEmpty()) {
            SectionLabel("من الخادم (الإعداد الأساسي)", Modifier.padding(top = 6.dp))
            fromServer.forEach { p ->
                MethodRow(p.name.removePrefix(MyServer.PREFIX), p.protocol.label, null, onClick = { connectTo(p.id) })
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (askUnpair) AlertDialog(
        onDismissRequest = { askUnpair = false },
        title = { Text("إلغاء ربط الخادم؟") },
        text = { Text("ستبقى الطرق الحالية كما هي، لكن لن يجلب التطبيق طرقاً جديدة حتى تربط الخادم مرة أخرى.") },
        confirmButton = { TextButton(onClick = { MyServer.unpair(ctx); askUnpair = false; message = null }) { Text("إلغاء الربط", color = BrandError) } },
        dismissButton = { TextButton(onClick = { askUnpair = false }) { Text("تراجع") } })

    askDelete?.let { r -> AlertDialog(
        onDismissRequest = { askDelete = null },
        title = { Text("حذف هذه الطريقة من القائمة؟") },
        text = { Text("${r.label}\n${r.netLabel}" + if (r.variants.size > 1) "\nستُحذف نسخها كلها (${r.variants.size})." else "") },
        confirmButton = { TextButton(onClick = { TriedMethods.removeRoute(ctx, r); askDelete = null }) { Text("حذف", color = BrandError) } },
        dismissButton = { TextButton(onClick = { askDelete = null }) { Text("تراجع") } }) }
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
        Icon(if (keyMode) Icons.Filled.Refresh else Icons.Filled.Link, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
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
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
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
        Text(text, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun Info(k: String, v: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(k, fontSize = 13.sp, color = SigMuted, modifier = Modifier.width(96.dp))
        Text(v, fontSize = 13.sp, style = mono(v))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MethodRow(title: String, sub: String, line: String?, onClick: () -> Unit, onLongClick: (() -> Unit)? = null,
                      badge: String? = null) {
    SigCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                badge?.let { Text(it, fontSize = 11.sp, color = SigLime, fontWeight = FontWeight.Medium) }
                // عزل من اليسار لليمين عشان الاسم اللاتيني مايتقصّش ولا يتقلب جوه النص العربي
                Text("\u2066$title\u2069", fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, lineHeight = 18.sp)
                Text(sub, fontSize = 11.sp, color = SigMuted, maxLines = 2, lineHeight = 15.sp)
                line?.let { Text(it, fontSize = 11.sp, color = SigMuted, maxLines = 2) }
            }
            Text("اتصال ›", color = SigLime, fontSize = 12.sp)
        }
    }
}

/** «4 أسماء تمويه تعمل: youtube، i.ytimg.com…» أو «3 عناوين Cloudflare تعمل» */
private fun variantsLine(sample: com.redteam.snitunnel.profile.ServerProfile, vs: List<com.redteam.snitunnel.profile.ServerProfile>): String {
    val names = vs.map { com.redteam.snitunnel.net.ComboLife.variantLabel(it) }.filter { it.isNotBlank() }.distinct()
    if (names.isEmpty()) return sample.protocol.label
    val cf = sample.protocol.isXray && !sample.vSecurity.equals("reality", true)
    val what = if (cf) (if (names.size == 1) "عنوان Cloudflare" else "عناوين Cloudflare") else (if (names.size == 1) "اسم تمويه" else "أسماء تمويه")
    val shown = if (cf) "" else ": " + names.take(3).joinToString("، ") + if (names.size > 3) "…" else ""
    return "${names.size} $what ${if (names.size == 1) "يعمل" else "تعمل"}" + shown
}

/** 185.12.34.56 ← 185.•••.•••.56 */
fun maskIp(ip: String): String {
    val p = ip.trim().split('.')
    // عزل من اليسار لليمين عشان الأرقام ماتتقلبش جوه النص العربي
    return "\u2066" + (if (p.size == 4) "${p[0]}.•••.•••.${p[3]}" else ip) + "\u2069"
}

private fun times(n: Int) = when (n) { 1 -> "مرة واحدة"; 2 -> "مرتان"; in 3..10 -> "$n مرات"; else -> "$n مرة" }

/** «منذ 5 دقائق» */
fun ago(t: Long): String {
    val m = ((System.currentTimeMillis() - t) / 60_000).coerceAtLeast(0)
    return when {
        m < 1 -> "الآن"
        m < 60 -> "منذ $m دقيقة"
        m < 1440 -> "منذ ${m / 60} ساعة"
        else -> "منذ ${m / 1440} يوم"
    }
}
