package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.net.AwgBridge
import com.redteam.snitunnel.net.AwgFetch
import com.redteam.snitunnel.profile.AwgConf
import com.redteam.snitunnel.profile.AwgPresets
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** خيارات حزمة التمويه الأولى I1 */
val AWG_I1_OPTIONS = listOf(
    Opt(AwgPresets.YOUTUBE, "YouTube (QUIC)", "أول حزمة تظهر كأنها فتح www.youtube.com"),
    Opt(AwgPresets.VODAFONE, "Vodafone (QUIC)", "أول حزمة تظهر كأنها فتح web.vodafone.com.eg"),
    Opt(AwgPresets.SNI, "SNI مخصص", "حزمة QUIC يبنيها التطبيق باسم الموقع الذي تختاره"),
    Opt(AwgPresets.NONE, "بلا", "بدون حزمة تمويه أولى"),
    Opt(AwgPresets.CUSTOM, "مخصص", "حزمة مخصصة بصيغة <b 0x…>")
)

fun awgI1Title(mode: String) = AWG_I1_OPTIONS.firstOrNull { it.value == mode }?.title ?: mode

/** ينقل خانات AmneziaWG من إعداد مستورد إلى الإعداد الحالي (مع الحفاظ على الاسم والمعرّف) */
fun ServerProfile.withAwgFrom(src: ServerProfile): ServerProfile = copy(
    awgEndpoint = src.awgEndpoint, awgPrivateKey = src.awgPrivateKey, awgPublicKey = src.awgPublicKey,
    awgPsk = src.awgPsk, awgAddress = src.awgAddress, awgDns = src.awgDns, awgMtu = src.awgMtu, awgCut = src.awgCut,
    awgKeepalive = src.awgKeepalive, awgJc = src.awgJc, awgJmin = src.awgJmin, awgJmax = src.awgJmax,
    awgS1 = src.awgS1, awgS2 = src.awgS2, awgS3 = src.awgS3, awgS4 = src.awgS4,
    awgH1 = src.awgH1, awgH2 = src.awgH2, awgH3 = src.awgH3, awgH4 = src.awgH4,
    awgI1Mode = src.awgI1Mode, awgI1Custom = src.awgI1Custom, awgExtra = src.awgExtra
)

@Composable
fun AwgSections(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    val ctx = LocalContext.current
    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var showFetch by remember { mutableStateOf(false) }

    fun applyText(text: String) {
        notice = try {
            require(AwgConf.looksLike(text)) { "النص لا يحتوي على إعداد AmneziaWG (يجب أن يحتوي على [Interface] و[Peer])" }
            onChange(p.withAwgFrom(AwgConf.parse(text)))
            "تم استيراد الإعداد ✓" to false
        } catch (e: Exception) { (e.message ?: "ملف غير صالح") to true }
    }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            if (text == null) notice = "تعذّرت قراءة الملف" to true else applyText(text)
        }
    }

    if (showFetch) AwgFetchDialog(
        onDismiss = { showFetch = false },
        onFetched = { got, m, warn -> onChange(p.withAwgFrom(got)); showFetch = false; notice = m to warn }
    )

    SectionCard("الاتصال", Icons.Outlined.Lan) {
        // 2.99.32: مربعات صغيرة بدل أزرار الكبسولة — الكلام كان بيتكسّر حرف حرف
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            ActionTile("من الخادم", Icons.Outlined.CloudDownload, Modifier.weight(1f)) { showFetch = true }
            ActionTile("ملف .conf", Icons.Outlined.FileOpen, Modifier.weight(1f)) { fileLauncher.launch(arrayOf("*/*")) }
            ActionTile("لصق", Icons.Outlined.ContentPaste, Modifier.weight(1f)) {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                if (text.isBlank()) notice = "الحافظة فارغة" to true else applyText(text)
            }
        }
        notice?.let { (msg, err) -> Hint(msg, error = err) }

        OutlinedTextField(p.awgEndpoint, { onChange(p.copy(awgEndpoint = it.trim())) },
            label = { Text("نقطة الوصول") }, placeholder = { Text("1.2.3.4:51443") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("عنوان الخادم ومنفذ UDP") })
        SecretField("Public Key (Server)", p.awgPublicKey, { onChange(p.copy(awgPublicKey = it.trim())) })
        SecretField("المفتاح الخاص", p.awgPrivateKey, { onChange(p.copy(awgPrivateKey = it.trim())) },
            hint = "مفتاح سري — لا تشاركه مع أحد")
        SecretField("المفتاح المشترك مسبقاً", p.awgPsk, { onChange(p.copy(awgPsk = it.trim())) }, hint = "اختياري — يجب أن يطابق الخادم")
        AwgConf.validate(p)?.let { Hint(it, error = true) }
    }

    SectionCard("التعمية", Icons.Outlined.Masks,
        subtitle = "تمويه الحزم — يجب أن تطابق قيم Jc وS وH إعدادات الخادم تماماً") {
        ComboField("I1 — First packet", p.awgI1Mode, AWG_I1_OPTIONS,
            { onChange(p.copy(awgI1Mode = it)) }, allowCustom = false,
            hint = "حزمة QUIC حقيقية تُرسل قبل الاتصال، فتظهر بداية الاتصال للشبكة كأنها فتح الموقع المختار")
        if (p.awgI1Mode == AwgPresets.SNI) {
            ComboField("اسم الموقع (SNI)", p.awgI1Sni, AwgPresets.SUGGESTED_SNI.map { Opt(it) },
                { onChange(p.copy(awgI1Sni = it.trim().lowercase())) }, allowCustom = true,
                hint = "اختر موقعاً من القائمة أو اكتب أي اسم — جرّب عدة أسماء بزر Compare أدناه")
        }
        if (p.awgI1Mode == AwgPresets.CUSTOM) {
            OutlinedTextField(p.awgI1Custom, { onChange(p.copy(awgI1Custom = it.trim())) },
                label = { Text("I1 (مخصص)") }, placeholder = { Text("<b 0x…>") },
                modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 4)
        }
        NumRow(listOf(
            Triple("Jc", p.awgJc) { v: String -> p.copy(awgJc = v) },
            Triple("Jmin", p.awgJmin) { v: String -> p.copy(awgJmin = v) },
            Triple("Jmax", p.awgJmax) { v: String -> p.copy(awgJmax = v) }), onChange)
        NumRow(listOf(
            Triple("S1", p.awgS1) { v: String -> p.copy(awgS1 = v) },
            Triple("S2", p.awgS2) { v: String -> p.copy(awgS2 = v) }), onChange)
        NumRow(listOf(
            Triple("H1", p.awgH1) { v: String -> p.copy(awgH1 = v) },
            Triple("H2", p.awgH2) { v: String -> p.copy(awgH2 = v) }), onChange)
        NumRow(listOf(
            Triple("H3", p.awgH3) { v: String -> p.copy(awgH3 = v) },
            Triple("H4", p.awgH4) { v: String -> p.copy(awgH4 = v) }), onChange)
        Hint("Jc: عدد الحزم العشوائية قبل المصافحة · Jmin/Jmax: أحجامها · S1/S2: حشو رسائل المصافحة · H1–H4: رؤوس الحزم. " +
            "أي اختلاف عن الخادم يمنع الاتصال.")
    }

    SectionCard("متقدّم", Icons.Outlined.Settings, collapsible = true, initiallyExpanded = false) {
        OutlinedTextField(p.awgAddress, { onChange(p.copy(awgAddress = it.trim())) },
            label = { Text("العنوان") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(p.awgDns, { onChange(p.copy(awgDns = it)) },
            label = { Text("DNS") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("يُستعلم عنه داخل النفق") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.redteam.snitunnel.ui.components.NumField("MTU", p.awgMtu, 576..1500, { onChange(p.copy(awgMtu = it)) },
                modifier = Modifier.weight(1f), errorText = "من 576 لـ 1500")
            com.redteam.snitunnel.ui.components.NumField("Keepalive (s)", p.awgKeepalive, 0..600, { onChange(p.copy(awgKeepalive = it)) },
                modifier = Modifier.weight(1f), errorText = "من 0 لـ 600")
        }
        // 2.99.52: «الترزي» (problems.md #102)
        com.redteam.snitunnel.ui.components.NumField("حزم لكل منفذ (0 = بلا حد)", p.awgCut, 0..1000, { onChange(p.copy(awgCut = it)) },
            modifier = Modifier.fillMaxWidth(), errorText = "من 0 إلى 1000")
        Hint("لشبكة لا تمرّر إلا أول حزمة من كل اتصال UDP: اكتب 1، فيُفتح منفذ جديد لكل حزمة. الرفع الطويل يصبح أبطأ (نحو 100 كيلوبت في الثانية). " +
            "ولشبكة تمنع الحزم الكبيرة: اجعل MTU 900. زر «قياس شكل الحزم» أدناه يختارهما تلقائياً.")
        NumRow(listOf(
            Triple("S3", p.awgS3) { v: String -> p.copy(awgS3 = v) },
            Triple("S4", p.awgS4) { v: String -> p.copy(awgS4 = v) }), onChange)
        OutlinedTextField(p.awgExtra, { onChange(p.copy(awgExtra = it)) },
            label = { Text("I2 – I5") }, placeholder = { Text("I2 = <r 32>") },
            modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
            supportingText = { Text("سطور إضافية لقسم [Interface] كما هي — اختياري") })
    }

    AwgTestCard(p, onUse = onChange)
}

@Composable
private fun NumRow(items: List<Triple<String, String, (String) -> ServerProfile>>, onChange: (ServerProfile) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (label, value, set) ->
            OutlinedTextField(value, { onChange(set(it.trim())) }, label = { Text(label) }, singleLine = true,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = if (label.startsWith("H")) KeyboardType.Text else KeyboardType.Number))
        }
    }
}

/** اختبار المصافحة ومقارنة حزم التمويه على الشبكة الحالية — من غير تشغيل الـ VPN */
@Composable
fun AwgTestCard(p: ServerProfile, onUse: ((ServerProfile) -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = com.redteam.snitunnel.ui.components.rememberBgScope()
    var running by com.redteam.snitunnel.ui.components.rememberKept("AwgTest.${p.id}.running") { false }
    var results by remember(p.id) { mutableStateOf(emptyList<Triple<String, ServerProfile, com.redteam.snitunnel.net.AwgProbeResult>>()) }
    var names by remember(p.id) {
        mutableStateOf((listOf(p.awgI1Sni) + listOf("www.google.com", "www.instagram.com", "www.facebook.com"))
            .filter { it.isNotBlank() }.distinct().joinToString(", "))
    }
    val vpn by VpnStateHolder.status.collectAsState()

    fun tailor() {
        running = true; results = emptyList()
        scope.launch {
            val r = withContext(Dispatchers.IO) { AwgBridge.tailor(ctx.applicationInfo.nativeLibraryDir, ctx.cacheDir.absolutePath, p) }
            val v = r.profile
            results = listOf(Triple("شكل الحزم", v ?: p, com.redteam.snitunnel.net.AwgProbeResult(v != null, r.handshakeMs, r.dnsMs, r.message)))
            running = false
        }
    }

    fun label(v: ServerProfile) = if (v.awgI1Mode == AwgPresets.SNI) "SNI: ${v.awgI1Sni}" else awgI1Title(v.awgI1Mode)

    fun run(variants: List<ServerProfile>) {
        running = true; results = emptyList()
        scope.launch {
            for (v in variants) {
                val r = withContext(Dispatchers.IO) {
                    AwgBridge.probe(ctx.applicationInfo.nativeLibraryDir, ctx.cacheDir.absolutePath, AwgConf.build(v))
                }
                results = results + Triple(label(v), v, r)
            }
            running = false
        }
    }

    SectionCard("اختبار المصافحة", Icons.Outlined.NetworkCheck,
        subtitle = "يختبر المصافحة وDNS داخل النفق على الشبكة الحالية بدون تشغيل الـ VPN") {
        val invalid = AwgConf.validate(p)
        OutlinedTextField(names, { names = it }, label = { Text("أسماء للمقارنة (SNI)") },
            modifier = Modifier.fillMaxWidth(), minLines = 1, maxLines = 3,
            supportingText = { Text("أسماء مواقع مفصولة بفاصلة — تُبنى لكل اسم حزمة QUIC وتُجرَّب") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { run(listOf(p)) }, enabled = !running && invalid == null, modifier = Modifier.weight(1f)) {
                Text("اختبار")
            }
            OutlinedButton(onClick = {
                val snis = names.split(',', '\n', ' ').map { it.trim().lowercase() }
                    .filter { com.redteam.snitunnel.profile.QuicInitial.validSni(it) }.distinct()
                run(listOf(p.copy(awgI1Mode = AwgPresets.YOUTUBE), p.copy(awgI1Mode = AwgPresets.VODAFONE)) +
                    snis.map { p.copy(awgI1Mode = AwgPresets.SNI, awgI1Sni = it) } +
                    p.copy(awgI1Mode = AwgPresets.NONE))
            }, enabled = !running && invalid == null, modifier = Modifier.weight(1f)) {
                Text("مقارنة I1")
            }
        }
        OutlinedButton(onClick = { tailor() }, enabled = !running && invalid == null, modifier = Modifier.fillMaxWidth()) {
            Text("قياس شكل الحزم")
        }
        if (vpn == VpnStatus.CONNECTED || vpn == VpnStatus.CONNECTING)
            Hint("إذا كان هذا الخادم نفسه متصلاً الآن فقد ينقطع لحظياً أثناء الاختبار لأن المفتاح نفسه يُستخدم مرتين.")
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        results.forEach { (lbl, v, r) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (r.ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null,
                    tint = if (r.ok) BrandSuccess else BrandError, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(lbl + (r.handshakeMs?.let { " — مصافحة \u2066${it} ms\u2069" } ?: "") + (r.dnsMs?.let { " · DNS \u2066${it} ms\u2069" } ?: ""))
                    Text(r.message, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (r.ok && onUse != null && (results.size > 1 || v.awgCut != p.awgCut || v.awgMtu != p.awgMtu || v.awgI1Mode != p.awgI1Mode))
                    TextButton(onClick = { onUse(p.copy(awgI1Mode = v.awgI1Mode, awgI1Sni = v.awgI1Sni, awgExtra = v.awgExtra,
                        awgCut = v.awgCut, awgMtu = v.awgMtu)) }) { Text("استخدام") }
            }
        }
        if (!running && results.size > 1) {
            val best = results.filter { it.third.ok }.minByOrNull { it.third.handshakeMs ?: Long.MAX_VALUE }
            Hint(best?.let { "الأسرع على هذه الشبكة: ${it.first} — اضغط «استخدم» لاعتماده" }
                ?: "لم تنجح أي حزمة — غالباً UDP محجوب على هذه الشبكة، جرّب Hysteria2 أو طريقة عبر Cloudflare.",
                error = best == null)
        }
    }
}

/** جلب الإعداد من السيرفر عبر SSH (من نفس طريق سيرفر SSH محفوظ) */
@Composable
fun AwgFetchDialog(onDismiss: () -> Unit, onFetched: (ServerProfile, String, Boolean) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsState()
    val ssh = all.filter { it.protocol.sshMode != null }
    var selId by remember { mutableStateOf(ssh.firstOrNull { it.id == store.activeId.value }?.id ?: ssh.firstOrNull()?.id) }
    var user by remember(selId) { mutableStateOf(selId?.let { AwgFetch.savedLogin(ctx, it).first } ?: "root") }
    var pass by remember(selId) { mutableStateOf(selId?.let { AwgFetch.savedLogin(ctx, it).second } ?: "") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Outlined.CloudDownload, null) },
        title = { Text("جلب من الخادم") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("يتصل بالخادم عبر SSH من نفس طريق خادم SSH المختار، ويقرأ الملف ${AwgFetch.CLIENT_PATH}.",
                    fontSize = 13.sp)
                if (ssh.isEmpty()) Hint("أضف خادماً من نوع SSH (مثل SSH-TLS-Payload) أولاً.", error = true)
                else {
                    ComboField("عبر خادم SSH", selId ?: "", ssh.map { Opt(it.id, it.name, it.protocol.label) },
                        { selId = it }, allowCustom = false)
                    ComboField("مستخدم SSH", user, listOf(Opt("root", "root")), { user = it })
                    SecretField("كلمة مرور SSH", pass, { pass = it }, hint = "اختياري إذا كان مفتاح لوحة الخادم مضافاً")
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                msg?.let { (m, err) -> Hint(m, error = err) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && selId != null, onClick = {
                val sp = ssh.firstOrNull { it.id == selId } ?: return@TextButton
                busy = true; msg = null
                scope.launch {
                    val r = withContext(Dispatchers.IO) { AwgFetch.fetch(ctx, sp, user, pass) }
                    busy = false
                    if (r.profile != null) onFetched(r.profile, r.message, r.serviceActive == false)
                    else msg = r.message to true
                }
            }) { Text("جلب") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("إلغاء") } }
    )
}
