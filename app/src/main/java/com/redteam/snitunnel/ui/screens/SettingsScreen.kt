package com.redteam.snitunnel.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redteam.snitunnel.AppSettings
import androidx.compose.material.icons.filled.*
import com.redteam.snitunnel.ui.components.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: (() -> Unit)? = null, onOpenApps: () -> Unit, onOpenProfiles: () -> Unit = {}) {
    val ctx = LocalContext.current
    val s = remember { AppSettings(ctx) }
    var mtu by remember { mutableStateOf(s.mtu.toString()) }
    var dns by remember { mutableStateOf(s.vpnDns) }
    var blockV6 by remember { mutableStateOf(s.blockIpv6) }
    var lan by remember { mutableStateOf(s.bypassLan) }
    var mode by remember { mutableStateOf(s.perAppMode) }
    var confirm by remember { mutableStateOf(s.confirmDelete) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    var batteryOk by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }

    Scaffold(topBar = {
        TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent), title = { Text("الإعدادات") }, navigationIcon = {
            onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }
        })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {

            BackupSection()

            TlsTricksSection()

            SectionCard("الشبكة", Icons.Filled.Lan) {
                ComboField("MTU", mtu, listOf("1500", "1400", "1350", "1300", "1280").map {
                    Opt(it, it, if (it == "1400") "موصى به" else null)
                }, { v -> mtu = v; v.toIntOrNull()?.let { s.mtu = it } }, keyboard = KeyboardType.Number,
                    hint = "القيمة 1400 مناسبة لمعظم الشبكات. إذا توقفت بعض الصفحات عن التحميل فجرّب 1300.")
                ComboField("VPN DNS", dns, listOf(
                    Opt("", "Auto", "حسب البروتوكول"),
                    Opt("1.1.1.1", "Cloudflare", "1.1.1.1"),
                    Opt("8.8.8.8", "Google", "8.8.8.8"),
                    Opt("9.9.9.9", "Quad9", "9.9.9.9"),
                    Opt("94.140.14.14", "AdGuard", "94.140.14.14 — يحجب الإعلانات")
                ), { v -> dns = v; s.vpnDns = v }, hint = "خادم DNS المستخدم داخل النفق.")
                SwitchRow("حظر IPv6", blockV6, "يمنع تسرّب الاتصالات خارج النفق عبر IPv6.") { blockV6 = it; s.blockIpv6 = it }
                SwitchRow("تجاوز الشبكة المحلية", lan, "تتصل الأجهزة المحلية (الموجّه وأجهزة المنزل) مباشرةً دون المرور بالنفق.") { lan = it; s.bypassLan = it }
            }

            SectionCard("باقة البيانات", Icons.Filled.DataUsage,
                subtitle = "متابعة باقة بيانات الجوال وتوقّع موعد نفادها") {
                with(com.redteam.snitunnel.DataPlan) {
                    var quota by remember { mutableStateOf(ctx.quotaGb.let { if (it <= 0f) "" else if (it % 1f == 0f) it.toInt().toString() else it.toString() }) }
                    ComboField("Monthly quota (GB)", quota, listOf("", "10", "20", "40", "60", "100").map {
                        Opt(it, if (it.isEmpty()) "Off" else "$it GB")
                    }, { v -> quota = v.filter { it.isDigit() || it == '.' }; ctx.quotaGb = quota.toFloatOrNull() ?: 0f },
                        keyboard = KeyboardType.Decimal)
                    NumberComboField("يوم التجديد", ctx.renewDay, listOf(1, 5, 10, 15, 20, 25).map { Opt("$it", "$it") },
                        { ctx.renewDay = it }, hint = "يوم تجديد الباقة في الشهر (1–28)")
                    Hint("يُحسب فقط ما يمر عبر النفق وأنت على بيانات الجوال؛ استخدام الواي فاي والتطبيقات المستثناة لا يُحسب.")
                }
            }

            SectionCard("الوضع الخفيف", Icons.Filled.Speed,
                subtitle = "يمنع QUIC ويستخدم DNS يحجب الإعلانات لتوفير سعة الأنفاق الضيقة.") {
                var lite by remember { mutableStateOf(s.liteMode) }
                ComboField("الوضع الخفيف", lite, listOf(
                    Opt("dnstt", "Auto", "مع DNSTT فقط"),
                    Opt("always", "دائماً", "دائماً"),
                    Opt("off", "Off", "متوقف")
                ), { lite = it; s.liteMode = it }, allowCustom = false)
            }

            SectionCard("وكيل لكل تطبيق", Icons.Filled.Apps) {
                ComboField("الوضع", mode, listOf(
                    Opt("off", "كل التطبيقات", "تمر كل التطبيقات عبر النفق"),
                    Opt("include", "التطبيقات المحددة فقط", "التطبيقات المختارة فقط"),
                    Opt("exclude", "تجاوز التطبيقات المحددة", "كل التطبيقات ما عدا المختارة")
                ), { mode = it; s.perAppMode = it }, allowCustom = false,
                    hint = "تُطبَّق التغييرات عند الاتصال التالي.")
                if (mode != "off") {
                    OutlinedButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                        Text("Select Apps (${s.perAppList.size})")
                    }
                }
            }

            SectionCard("عام", Icons.Filled.Tune) {
                OutlinedButton(onClick = onOpenProfiles, modifier = Modifier.fillMaxWidth()) { Text("ملفات الخوادم") }
                SwitchRow("تأكيد قبل الحذف", confirm, "يطلب التأكيد قبل حذف أي خادم.") { confirm = it; s.confirmDelete = it }
                var fb by remember { mutableStateOf(s.autoFallback) }
                SwitchRow("التبديل التلقائي", fb, "إذا فشل الخادم المختار، يجرّب التطبيق أنجح خادمين على الشبكة الحالية.") { fb = it; s.autoFallback = it }
                var hunt by remember { mutableStateOf(s.autoHunt) }
                SwitchRow("الصيد التلقائي", hunt, "إذا فشل الاتصال أو انقطع ولم يرجع، يبحث الصيّاد تلقائياً عن عنوان ومنفذ وطريقة تعمل على الشبكة الحالية (حد 50 ميغابايت).") { hunt = it; s.autoHunt = it }
                var multi by remember { mutableStateOf(s.multiAddress) }
                SwitchRow("متعدد العناوين (تجريبي)", multi,
                    "يوزّع اتصالات VLESS/Trojan/VMess على 3 عناوين Cloudflare بدل عنوان واحد. جرّبه وقارن السرعة؛ ويستبعد العنوان المتعطّل تلقائياً.") { multi = it; s.multiAddress = it }
                var memCleared by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { com.redteam.snitunnel.NetworkMemory.clear(ctx); memCleared = true },
                    modifier = Modifier.fillMaxWidth(), enabled = !memCleared) {
                    Text(if (memCleared) "تم مسح ذاكرة الشبكة" else "إعادة ضبط ذاكرة الشبكة")
                }
                Hint("يتذكر التطبيق أي خادم نجح على كل شبكة (Wi-Fi وبيانات كل مشغّل) ليرتّب الخوادم ويقترح الأفضل.")
                var boot by remember { mutableStateOf(s.connectOnBoot) }
                SwitchRow("الاتصال عند الإقلاع", boot, "يتصل تلقائياً بالخادم النشط بعد تشغيل الهاتف.") { boot = it; s.connectOnBoot = it }
                Hint("يمكنك أيضاً إضافة زر SNI Tunnel إلى الإعدادات السريعة، أو الضغط مطولاً على أيقونة التطبيق للاتصال بلمسة واحدة.")
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    try {
                        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${ctx.packageName}")))
                    } catch (_: Exception) {
                        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }) {
                    Text(if (batteryOk) "✅ تم تعطيل تحسين البطارية" else "تعطيل تحسين البطارية")
                }
                Hint("استثناء التطبيق من توفير البطارية يمنع النظام من إيقاف النفق في الخلفية.")
            }
            LaunchedEffect(Unit) { batteryOk = pm.isIgnoringBatteryOptimizations(ctx.packageName) }
        }
    }
}


/** حيل TLS العامة لطرق Xray — الصيّاد بيجرّبها لوحده، والقسم ده للي عايز يتحكم بإيده */
@Composable
private fun TlsTricksSection() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val T = com.redteam.snitunnel.net.TlsTricks
    var packets by remember { mutableStateOf(T.fragPackets) }
    var length by remember { mutableStateOf(T.fragLength) }
    var interval by remember { mutableStateOf(T.fragInterval) }
    var mixedAll by remember { mutableStateOf(T.mixedSniAll) }
    val lenOk = T.validRange(length); val intOk = T.validRange(interval)
    fun save() { if (lenOk && intOk) T.save(ctx, packets, length.trim(), interval.trim(), mixedAll) }
    SectionCard("حيل TLS", Icons.Filled.ContentCut) {
        Hint("إعدادات Fragment تنطبق على أي طريقة TLS مفعّل فيها Fragment. يجرّب الصيّاد Fragment والحروف المختلطة وبصمة TLS مختلفة تلقائياً إن انقطعت المصافحة.")
        Text("حزم التجزئة", fontSize = 13.sp)
        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T.PACKET_OPTIONS.forEach { o -> FilterChip(selected = packets == o, onClick = { packets = o; save() }, label = { Text(o) }) }
        }
        OutlinedTextField(length, { length = it; save() }, label = { Text("طول التجزئة (بايت)") }, singleLine = true,
            isError = !lenOk, supportingText = { Text(if (lenOk) "مثال: 10-30 أو 100-200" else "اكتب رقم أو مدى مثل 10-30") },
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(interval, { interval = it; save() }, label = { Text("فاصل التجزئة (ms)") }, singleLine = true,
            isError = !intOk, supportingText = { Text(if (intOk) "مثال: 2-8 أو 10-20" else "اكتب رقم أو مدى مثل 2-8") },
            modifier = Modifier.fillMaxWidth())
        SwitchRow("SNI بحروف مختلطة للجميع", mixedAll, "كل طرق Xray التي تستخدم TLS تكتب اسم الموقع بحروف مختلطة.") { mixedAll = it; save() }
        Hint("Xray لا يدعم Padding لأول حزمة TLS؛ البديل: تغيير بصمة TLS (Fingerprint) من إعداد الطريقة — والصيّاد يجرّبها.")
    }
}
