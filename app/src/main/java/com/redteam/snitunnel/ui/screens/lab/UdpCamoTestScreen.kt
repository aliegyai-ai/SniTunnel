package com.redteam.snitunnel.ui.screens.lab

// RDE Phase 4 — اختبار تمويه UDP (XOR) ضد خادم udpcamo على سيرفر علي.
// 2.99.90 (#170): المفتاح والمنفذ بيتجابوا من الخادم بزرار (بدل الكتابة باليد)، وأكتر من منفذ، والنتيجة مقروءة.

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.net.AwgFetch
import com.redteam.snitunnel.net.ServerShell
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

private const val PREFS = "udpcamo_test"

@Composable
fun UdpCamoTestScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var host by rememberKept("UdpCamo.host") { sp.getString("host", "snitunnel.site").orEmpty() }
    var ports by rememberKept("UdpCamo.ports") { sp.getString("ports", "8443").orEmpty() }
    var key by rememberKept("UdpCamo.key") { sp.getString("key", "").orEmpty() }
    var count by rememberKept("UdpCamo.count") { "5" }
    var running by rememberKept("UdpCamo.running") { false }
    var results by rememberKept("UdpCamo.results") { emptyList<Pair<Int, UdpCamoBinary.Probe>>() }
    var showFetch by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val scope = rememberBgScope()
    val binaryPresent = remember { UdpCamoBinary.exists(ctx) }
    val portList = ports.split(',', ' ', '،').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..65535 }.distinct()

    if (showFetch) UdpCamoFetchDialog(onDismiss = { showFetch = false }) { k, port ->
        key = k
        if (port != null && port !in portList) ports = if (ports.isBlank()) "$port" else "$port, $ports"
        sp.edit().putString("key", key).putString("ports", ports).apply()
        showFetch = false
        notice = "تم جلب المفتاح من الخادم" + (port?.let { " (المنفذ $it)" } ?: "") to false
    }

    LabScaffold("اختبار تمويه UDP", onBack, info = "يرسل عدة حزم UDP مشفّرة بمفتاح مشترك إلى خدمة udpcamo على خادمك، " +
        "فإذا ردّ الخادم عرفنا أن الشبكة الحالية تمرّر UDP المموّه على هذا المنفذ. " +
        "يجب تشغيل server/udpcamo-install.sh على الخادم مرة واحدة. الاختبار لا يحتاج إلى تشغيل الـ VPN، ويستهلك أقل من 10 كيلوبايت.") {
        if (!binaryPresent) { Hint("المكوّن libudpcamo.so غير موجود في هذه النسخة. حدّث التطبيق.", error = true); return@LabScaffold }
        SectionCard("الخادم", Icons.Outlined.Shield) {
            OutlinedTextField(host, { host = it.trim() }, label = { Text("عنوان الخادم") }, singleLine = true,
                enabled = !running, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(ports, { ports = it }, label = { Text("المنافذ (UDP)") }, singleLine = true, enabled = !running,
                supportingText = { Text("منفذ واحد أو أكثر بينها فاصلة، مثل 8443, 4500", fontSize = 13.sp) },
                modifier = Modifier.fillMaxWidth())
            SecretField("مفتاح التمويه (hex)", key, { key = it.trim() })
            OutlinedButton(onClick = { showFetch = true }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.CloudDownload, null); Spacer(Modifier.width(6.dp)); Text("جلب المفتاح والمنفذ من الخادم")
            }
            notice?.let { Hint(it.first, error = it.second) }
            ComboField("عدد الحزم لكل منفذ", count, listOf(Opt("5"), Opt("10"), Opt("20")), { count = it.filter(Char::isDigit) },
                keyboard = KeyboardType.Number)
            Button(onClick = {
                sp.edit().putString("host", host).putString("ports", ports).putString("key", key).apply()
                running = true; results = emptyList()
                val n = count.toIntOrNull()?.coerceIn(1, 50) ?: 5
                scope.launch {
                    for (port in portList) {
                        val r = UdpCamoBinary.probe(ctx, "$host:$port", key, n)
                        results = results + (port to r)
                        AppLog.i("UdpCamo", "المنفذ $port: " + r.summary())
                    }
                    running = false
                }
            }, enabled = !running && host.isNotBlank() && portList.isNotEmpty() && key.length >= 16, modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "جارٍ الفحص…" else "ابدأ الفحص")
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (key.isNotBlank() && key.length < 16) Hint("المفتاح قصير. اجلبه من الخادم أو انسخه من مخرج udpcamo-install.sh.", error = true)
        }
        if (results.isNotEmpty()) SectionCard("النتيجة", Icons.Filled.CheckCircle) {
            results.forEach { (port, r) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (r.ok > 0) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null,
                        tint = if (r.ok > 0) BrandSuccess else BrandError, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("المنفذ \u2066$port\u2069", fontSize = 14.sp)
                        Text(r.summary(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!running) Hint(udpCamoVerdict(results))
        }
    }
}

internal fun udpCamoVerdict(rs: List<Pair<Int, UdpCamoBinary.Probe>>): String {
    val good = rs.filter { it.second.ok > 0 }
    return when {
        good.isEmpty() && rs.all { it.second.error != null } -> "تعذّر تشغيل الاختبار. راجع السجل."
        good.isEmpty() -> "لم يصل أي ردّ: إما أن الشبكة تحجب UDP على هذه المنافذ، وإما أن الخدمة متوقفة على الخادم أو المفتاح غير مطابق."
        good.size == rs.size -> "الشبكة تمرّر UDP المموّه على كل المنافذ المجرّبة."
        else -> "يمرّ على: ${good.joinToString("، ") { "\u2066${it.first}\u2069" }}."
    }
}

/** يقرأ مفتاح udpcamo ومنفذه من /etc/udpcamo.env على الخادم عبر SSH (نفس دخول لوحة الخادم المحفوظ) */
@Composable
private fun UdpCamoFetchDialog(onDismiss: () -> Unit, onFetched: (String, Int?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ProfileStore.get(ctx) }
    val all by store.profiles.collectAsState()
    val ssh = all.filter { it.protocol.sshMode != null && it.protocol.implemented }
    var selId by remember { mutableStateOf(ssh.firstOrNull { it.id == store.activeId.value }?.id ?: ssh.firstOrNull()?.id) }
    var user by remember(selId) { mutableStateOf(selId?.let { AwgFetch.savedLogin(ctx, it).first } ?: "root") }
    var pass by remember(selId) { mutableStateOf(selId?.let { AwgFetch.savedLogin(ctx, it).second } ?: "") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Filled.CloudDownload, null) },
        title = { Text("جلب من الخادم") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("يتصل بالخادم عبر SSH ويقرأ المفتاح والمنفذ من /etc/udpcamo.env.", fontSize = 13.sp)
                if (ssh.isEmpty()) Hint("أضف خادماً من نوع SSH أولاً.", error = true)
                else {
                    ComboField("عبر خادم SSH", selId ?: "", ssh.map { Opt(it.id, it.name, it.protocol.label) }, { selId = it }, allowCustom = false)
                    OutlinedTextField(user, { user = it }, label = { Text("اسم المستخدم") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    SecretField("كلمة المرور", pass, { pass = it })
                }
                err?.let { Hint(it, error = true) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && selId != null, onClick = {
                val p = ssh.firstOrNull { it.id == selId } ?: return@TextButton
                busy = true; err = null
                scope.launch {
                    val r = withContext(Dispatchers.IO) { UdpCamoBinary.fetchKey(ctx, p, user.trim(), pass) }
                    busy = false
                    r.fold({ onFetched(it.first, it.second) }, { err = it.message ?: "تعذّر الجلب" })
                }
            }) { Text("جلب") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("إلغاء") } }
    )
}

internal object UdpCamoBinary {
    private const val TAG = "UdpCamoBinary"

    /** نتيجة منفذ واحد: [ok] من [sent] رجعوا. [error] لو البرنامج نفسه ماشتغلش */
    data class Probe(val sent: Int, val ok: Int, val lossPct: Double, val medianMs: Long?, val error: String?) {
        fun summary(): String = when {
            error != null -> error
            ok == 0 -> "لم يصل أي ردّ (\u2066$sent\u2069 حزم)"
            else -> "وصل \u2066$ok\u2069 من \u2066$sent\u2069" + (medianMs?.let { " · زمن الاستجابة \u2066$it\u2069ms" } ?: "") +
                (if (lossPct > 0) " · فقد \u2066${lossPct.toInt()}\u2069%" else "")
        }
    }

    fun bin(ctx: Context): File = File(ctx.applicationInfo.nativeLibraryDir, "libudpcamo.so")

    fun exists(ctx: Context): Boolean = bin(ctx).canExecute()

    /** آخر سطر JSON من المخرج ← [Probe] */
    internal fun parse(out: String, count: Int): Probe {
        val line = out.lines().map { it.trim() }.lastOrNull { it.startsWith("{") }
            ?: return Probe(count, 0, 100.0, null, if (out.isBlank()) "لم يُرجع البرنامج أي نتيجة" else "نتيجة غير مفهومة: ${out.take(120)}")
        return runCatching {
            val o = JSONObject(line)
            Probe(o.optInt("sent", count), o.optInt("ok", 0), o.optDouble("loss_pct", 100.0),
                o.optDouble("median_rtt_ms", -1.0).takeIf { it >= 0 }?.toLong(), null)
        }.getOrElse { Probe(count, 0, 100.0, null, "نتيجة غير مفهومة: ${line.take(120)}") }
    }

    suspend fun probe(ctx: Context, target: String, key: String, count: Int): Probe = withContext(Dispatchers.IO) {
        if (!exists(ctx)) return@withContext Probe(count, 0, 100.0, null, "المكوّن libudpcamo.so غير موجود")
        try {
            val home = File(ctx.filesDir, "udpcamo-home").apply { mkdirs() }
            val cmd = listOf(bin(ctx).absolutePath, "client", "--target", target, "--key", key, "--count", count.toString())
            val pb = ProcessBuilder(cmd).directory(home).redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val proc = pb.start()
            runCatching { proc.outputStream.close() }
            val out = StringBuilder()
            val reader = Thread {
                runCatching { proc.inputStream.bufferedReader().forEachLine { l -> if (out.length < 20_000) out.appendLine(l) } }
            }.apply { isDaemon = true; start() }
            val done = proc.waitFor((count * 3L + 10L), TimeUnit.SECONDS)
            if (!done) proc.destroyForcibly()
            reader.join(2000)
            parse(out.toString(), count)
        } catch (e: Exception) {
            AppLog.w(TAG, "فشل تشغيل udpcamo", e)
            Probe(count, 0, 100.0, null, "خطأ: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** بيشتغل على thread خلفي: SSH للخادم ← المفتاح والمنفذ من /etc/udpcamo.env */
    fun fetchKey(ctx: Context, p: ServerProfile, user: String, pass: String): Result<Pair<String, Int?>> {
        val key = com.redteam.snitunnel.net.PanelKey.get(ctx)
        val sh = try { ServerShell.openSmart(ctx, p, user, pass, key, TAG) } catch (e: Exception) {
            return Result.failure(IllegalStateException(ServerShell.explain(e, user, key != null)))
        }
        return try {
            if (sh.restricted) return Result.failure(IllegalStateException("الحساب لا يملك صلاحية تنفيذ الأوامر — استخدم root"))
            ctx.getSharedPreferences(AwgFetch.PREFS, Context.MODE_PRIVATE).edit()
                .putString("user_${p.id}", user).putString("pass_${p.id}", pass).apply()
            val out = sh.execRoot("grep -E '^UDPCAMO_(KEY|PORT)=' /etc/udpcamo.env 2>/dev/null").out
            val k = Regex("UDPCAMO_KEY=([0-9a-fA-F]{16,})").find(out)?.groupValues?.get(1)
                ?: return Result.failure(IllegalStateException("لم يُعثر على /etc/udpcamo.env — شغّل udpcamo-install.sh على الخادم مرة واحدة"))
            val port = Regex("UDPCAMO_PORT=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
            Result.success(k to port)
        } catch (e: Exception) {
            Result.failure(IllegalStateException(ServerShell.explain(e, user, key != null)))
        } finally {
            runCatching { sh.close() }
        }
    }
}
