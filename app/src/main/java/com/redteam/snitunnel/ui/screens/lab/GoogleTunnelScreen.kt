package com.redteam.snitunnel.ui.screens.lab

import com.redteam.snitunnel.ui.components.SigButton as Button
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.profile.ShareLink
import com.redteam.snitunnel.ui.components.*
import com.redteam.snitunnel.ui.theme.BrandError
import com.redteam.snitunnel.ui.theme.BrandSuccess
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * 2.99.49 (problems.md #97، علي: «ابدأ المرحلة 1 من نفق جوجل»): Xray على Google Cloud Run (server/cloudrun/deploy.sh).
 * الأداة بتاخد رابط vless اللي deploy.sh طبعه، وبتجرّب كل شكل بـ «الاختبار الخفيف» (2 ميجا):
 * مباشر باسم الخدمة (run.app)، و«تمويه» = اتصال بعنوان جوجل واسم جوجل في TLS والخدمة في Host (لو جوجل لسه بتوصّلها).
 * الشكل الناجح ممكن يتضاف للخوادم بزرار.
 */
@Composable
fun GoogleTunnelScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val scope = rememberBgScope()
    var link by rememberKept("GTun.link") { prefs(ctx).getString("link", "").orEmpty() }
    var running by rememberKept("GTun.running") { false }
    var results by rememberKept("GTun.results") { emptyList<Pair<Variant, ServerTester.LightResult>>() }
    var added by rememberKept("GTun.added") { emptySet<String>() }
    val parsed = remember(link) { link.trim().takeIf { it.isNotEmpty() }?.let { ShareLink.parse(it) } }
    val base = parsed?.profile?.takeIf { it.vNetwork == "ws" && it.vHost.endsWith(".run.app") }
    val err = when {
        link.isBlank() -> null
        parsed?.profile == null -> parsed?.error ?: "رابط غير صالح"
        base == null -> "الرابط ليس رابط «نفق جوجل» (يجب أن يكون WebSocket واسم الخدمة ينتهي بـ run.app)"
        else -> null
    }

    fun run(b: ServerProfile) {
        prefs(ctx).edit().putString("link", link.trim()).apply()
        running = true; results = emptyList()
        scope.launch {
            ServerTester.appContext = ctx.applicationContext
            ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
            val net = NetworkMemory.current(ctx).second
            for (v in VARIANTS) {
                val r = ServerTester.lightTest(v.profile(b))
                results = results + (v to r)
                AppLog.i("GTun", "$net · ${v.label}: " + if (r.ok)
                    "✓ \u2066${r.latencyMs} ms\u2069 · ${String.format(Locale.US, "%.1f", r.mbps ?: 0.0)} Mbps" else "✗ ${r.note}")
            }
            running = false
        }
    }

    LabScaffold("اختبار نفق جوجل", onBack, info = "النفق يمر عبر خدمة Google Cloud Run على حسابك، فيرى مزوّد الشبكة اتصالاً بعناوين جوجل. " +
        "أنشئ الخدمة أولاً بالسكربت server/cloudrun/deploy.sh من Google Cloud Shell، ثم الصق الرابط الذي يطبعه هنا. " +
        "يُجرَّب كل شكل عبر تنزيل \u20662\u2069 ميغابايت تقريباً: «مباشر» باسم الخدمة، و«تمويه» باسم جوجل أو يوتيوب في التشفير. " +
        "الرابط يُحفظ على هاتفك فقط. تكلفة الخدمة على حساب جوجل الخاص بك.") {
        SectionCard("الخدمة", Icons.Outlined.Cloud, subtitle = base?.vHost) {
            OutlinedTextField(link, { link = it.trim() }, label = { Text("رابط vless من deploy.sh") },
                singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth())
            err?.let { Hint(it, error = true) }
            // 2.99.90 (#170): من غير رابط الأداة كانت فاضية — خطوات الإعداد مكتوبة هنا
            if (link.isBlank()) Hint("لم تُنشأ الخدمة بعد؟ الخطوات:\n" +
                "1. افتح Google Cloud Shell على حسابك، وفعّل الفوترة للمشروع (Cloud Run يطلبها حتى في الحصة المجانية).\n" +
                "2. شغّل السكربت server/cloudrun/deploy.sh من المستودع.\n" +
                "3. انسخ رابط vless الذي يطبعه في آخره، والصقه هنا.\n" +
                "لعرض الرابط مرة أخرى لاحقاً: bash deploy.sh --link")
            Button(onClick = { base?.let { run(it) } }, enabled = !running && base != null, modifier = Modifier.fillMaxWidth()) {
                Text("ابدأ الاختبار (حوالي \u2066${VARIANTS.size * 2}\u2069 ميغابايت)")
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (results.isNotEmpty()) SectionCard("النتيجة", Icons.Outlined.CheckCircle) {
            results.forEach { (v, r) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (r.ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null,
                        tint = if (r.ok) BrandSuccess else BrandError, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(v.label, fontSize = 14.sp)
                        Text(if (r.ok) "زمن الاستجابة \u2066${r.latencyMs}\u2069ms · السرعة \u2066${String.format(Locale.US, "%.1f", r.mbps ?: 0.0)}\u2069 Mbps"
                             else r.note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (r.ok && base != null) {
                        val done = v.key in added
                        TextButton(onClick = {
                            store.upsert(v.profile(base).copy(id = UUID.randomUUID().toString(), name = "نفق جوجل · ${v.label}"))
                            added = added + v.key
                        }, enabled = !done) { Text(if (done) "أُضيفت" else "أضِفها") }
                    }
                }
            }
            if (!running) {
                val best = results.filter { it.second.ok }.maxByOrNull { it.second.mbps ?: 0.0 }
                Hint(when {
                    best == null -> "لم ينجح أي شكل. تأكد أن الخدمة تعمل (bash deploy.sh --link) وأن الرابط كامل."
                    best.first.key == "direct" && results.none { it.first.key != "direct" && it.second.ok } ->
                        "يعمل باسم الخدمة فقط — التمويه باسم جوجل لا يمر (جوجل لا توصّل الخدمة به)."
                    else -> "الأسرع: ${best.first.label}. «أضِفها» تضيفه إلى الخوادم كطريقة عادية."
                })
            }
        }
    }
}

class Variant(val key: String, val label: String, private val addr: String?, private val sni: String?) {
    /** نسخة من الرابط بعنوان الاتصال واسم TLS ده؛ Host والمسار زي ما هما (اسم الخدمة) */
    fun profile(b: ServerProfile): ServerProfile = b.copy(
        id = "gtun-$key", vServer = addr ?: b.vHost, vSni = sni ?: b.vHost, vHost = b.vHost,
        vPort = 443, vSecurity = "tls", vFragment = false, vEch = false)
}

private val VARIANTS = listOf(
    Variant("direct", "مباشر (اسم الخدمة)", null, null),
    Variant("google", "تمويه: www.google.com", "www.google.com", "www.google.com"),
    Variant("youtube", "تمويه: www.youtube.com", "www.youtube.com", "www.youtube.com"),
    Variant("gip", "تمويه: عنوان جوجل ثابت", "216.239.38.120", "www.google.com"),
)

private fun prefs(ctx: Context) = ctx.getSharedPreferences("gtun", Context.MODE_PRIVATE)
