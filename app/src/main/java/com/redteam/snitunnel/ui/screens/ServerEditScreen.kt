package com.redteam.snitunnel.ui.screens

import com.redteam.snitunnel.ui.components.SigPlainCard as Card
import com.redteam.snitunnel.ui.components.SigOutlinedButton as OutlinedButton
import com.redteam.snitunnel.ui.components.SigButton as Button
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.net.AddressPool
import com.redteam.snitunnel.net.ServerTester
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.profile.*
import com.redteam.snitunnel.ui.components.*
import kotlinx.coroutines.launch

/** مجموعات البروتوكولات كما تظهر للمستخدم */
private enum class Family(val title: String, val group: String, val note: String) {
    SSH("SSH", "SSH", "اتصال SSH مع اختيار الوسيط والـ Payload والتشفير"),
    DNSTT("SSH-DNSTT", "DNS", "نفق عبر DNS — بطيء، للطوارئ فقط"),
    VLESS("VLESS", "Xray", "سريع — WebSocket وgRPC وXHTTP وReality"),
    VMESS("VMess", "Xray", "VMess عبر WebSocket أو gRPC أو XHTTP"),
    TROJAN("Trojan", "Xray", "بديل لـ VLESS بنفس الطريقة"),
    AUTO("Auto", "Xray", "يقيس كل البروتوكولات ويستخدم الأسرع، وينتقل تلقائياً عند التعطل"),
    SHADOWSOCKS("Shadowsocks 2022", "Xray", "Shadowsocks حديث عبر WebSocket خلف Cloudflare"),
    GOOSE("GooseRelay", "Google", "عبر Google Apps Script — يعمل حتى لو كان Cloudflare وعنوان IP الخادم محجوبَين"),
    HYSTERIA("Hysteria2", "QUIC", "مثل يوتيوب: QUIC على UDP 443 — سريع، ويمرّ حين يُحجب TCP إلى الخادم"),
    AMNEZIAWG("AmneziaWG", "WireGuard", "WireGuard مموّه على UDP — حزم عشوائية وحزمة QUIC مزيفة قبل الاتصال"),
    TOR("Tor Snowflake", "Tor", "من دون خادم — ملاذ أخير عند حجب خادمك. بطيء، ولا يدعم UDP");
}

private fun familyOf(t: ProtocolType): Family = when {
    t.sshMode != null -> Family.SSH
    t == ProtocolType.SSH_DNSTT -> Family.DNSTT
    t == ProtocolType.VLESS -> Family.VLESS
    t == ProtocolType.VMESS -> Family.VMESS
    t == ProtocolType.TROJAN -> Family.TROJAN
    t == ProtocolType.SMART -> Family.AUTO
    t == ProtocolType.GOOSE -> Family.GOOSE
    t == ProtocolType.HYSTERIA2 -> Family.HYSTERIA
    t == ProtocolType.AMNEZIAWG -> Family.AMNEZIAWG
    t == ProtocolType.TOR -> Family.TOR
    else -> Family.SHADOWSOCKS
}

private fun sshType(proxy: Boolean, payload: Boolean, tls: Boolean): ProtocolType =
    ProtocolType.values().first { it.sshMode == Triple(proxy, payload, tls) }

private fun Family.toType(current: ProtocolType): ProtocolType = when (this) {
    Family.SSH -> if (current.sshMode != null) current else ProtocolType.SSH_PAYLOAD
    Family.DNSTT -> ProtocolType.SSH_DNSTT
    Family.VLESS -> ProtocolType.VLESS
    Family.VMESS -> ProtocolType.VMESS
    Family.TROJAN -> ProtocolType.TROJAN
    Family.AUTO -> ProtocolType.SMART
    Family.SHADOWSOCKS -> ProtocolType.SHADOWSOCKS
    Family.GOOSE -> ProtocolType.GOOSE
    Family.HYSTERIA -> ProtocolType.HYSTERIA2
    Family.AMNEZIAWG -> ProtocolType.AMNEZIAWG
    Family.TOR -> ProtocolType.TOR
}

private const val MANAGE = "__manage__"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditScreen(profileId: String?, onBack: () -> Unit, onManageProfiles: () -> Unit = {}) {
    val ctx = LocalContext.current
    val store = remember { ProfileStore.get(ctx) }
    val credRepo = remember { CredentialsRepository(ctx) }
    val settings = remember { AppSettings(ctx) }
    var creds by remember { mutableStateOf(emptyList<ServerCredentials>()) }
    var working by remember { mutableStateOf(settings.workingAddresses) }
    var payloadLib by remember { mutableStateOf(settings.savedPayloads) }
    var showLab by remember { mutableStateOf(false) }
    // دفتر العناوين: أي تعديل فيه بيحدّث القايمة، و"إدارة العناوين…" بتفتحه
    val bookItems by com.redteam.snitunnel.net.AddressBook.items.collectAsState()
    LaunchedEffect(bookItems) {
        currentNetKey = com.redteam.snitunnel.net.AddressBook.net(ctx).first
        working = settings.workingAddresses
    }
    com.redteam.snitunnel.ui.screens.lab.AddressBookUi.picker.value?.let { apply ->
        com.redteam.snitunnel.ui.screens.lab.AddressBookDialog(
            onDismiss = { com.redteam.snitunnel.ui.screens.lab.AddressBookUi.picker.value = null },
            onPick = { a -> apply(a); com.redteam.snitunnel.ui.screens.lab.AddressBookUi.picker.value = null })
    }

    var p by remember {
        mutableStateOf(profileId?.let { store.get(it) } ?: ServerProfile(name = "", protocol = ProtocolType.VLESS))
    }

    LifecycleResumeEffect(Unit) {
        credRepo.seedFrom(store.profiles.value)
        creds = credRepo.loadAll()
        // إعداد جديد: نطبّق أول Server Profile تلقائياً
        if (profileId == null && p.credId.isBlank()) creds.firstOrNull()?.let { p = p.applyCredentials(it) }
        onPauseOrDispose { }
    }

    val family = familyOf(p.protocol)
    val domains = (creds.map { it.domain } + listOf(p.vHost, p.plHost)).filter { it.isNotBlank() }.distinct()

    if (showLab) {
        PayloadLabDialog(
            profile = p, library = payloadLib, working = working,
            onApply = { p = it }, onLibraryChanged = { payloadLib = settings.savedPayloads },
            onDismiss = { showLab = false }
        )
    }

    Scaffold(
        topBar = {
            com.redteam.snitunnel.ui.components.CamoBand(if (profileId == null) "خادم جديد" else "تعديل الخادم", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), close = false, compact = true, actions = { TextButton(onClick = { val name = p.name.trim().ifBlank { autoName(p) }; store.upsert(p.copy(name = name)); onBack() }) { Text("حفظ", fontSize = 16.sp) } })
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (profileId == null) QuickSetup(p) { p = it }

            // ───────── General ─────────
            SectionCard("عام", Icons.Outlined.Tune) {
                ProtocolPicker(family) { f -> p = p.copy(protocol = f.toType(p.protocol)).fixPaths() }
                if (family == Family.SSH) {
                    val m = p.protocol.sshMode!!
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            ComboField("الوكيل", if (m.first) "http" else "none",
                                listOf(Opt("none", "بلا"), Opt("http", "HTTP")),
                                { p = p.copy(protocol = sshType(it == "http", m.second, m.third)) }, allowCustom = false)
                        }
                        Box(Modifier.weight(1f)) {
                            ComboField("الحمولة", if (m.second) "on" else "off",
                                listOf(Opt("off", "متوقف"), Opt("on", "مفعّل")),
                                { p = p.copy(protocol = sshType(m.first, it == "on", m.third)) }, allowCustom = false)
                        }
                    }
                    ComboField("الأمان", if (m.third) "tls" else "none",
                        listOf(Opt("none", "بلا"), Opt("tls", "TLS")),
                        { p = p.copy(protocol = sshType(m.first, m.second, it == "tls")) }, allowCustom = false,
                        hint = "Mode: ${p.protocol.label}")
                }
                OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("ملاحظات") },
                    placeholder = { Text(autoName(p)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

                run {
                    ComboField(
                        "ملف الخادم", p.credId,
                        listOf(Opt("", "None", "إدخال البيانات يدوياً في قسم «متقدّم»")) +
                            creds.map { Opt(it.id, it.name, it.domain) } +
                            Opt(MANAGE, "إدارة ملفات الخوادم…", "إضافة أو تعديل بيانات الخوادم"),
                        { id ->
                            when (id) {
                                MANAGE -> onManageProfiles()
                                "" -> p = p.copy(credId = "")
                                else -> creds.firstOrNull { it.id == id }?.let { p = p.applyCredentials(it) }
                            }
                        },
                        allowCustom = false,
                        hint = "بيانات الخادم (الحسابات والمفاتيح) تُملأ تلقائياً من الملف المختار."
                    )
                }
            }

            // ───────── Connection + Advanced ─────────
            when (family) {
                Family.SSH -> SshSections(p, domains, working, payloadLib, { p = it }, { payloadLib = settings.savedPayloads },
                    onOpenLab = { showLab = true })
                // 2.99.90 (#170): DNSTT وTor اتشالوا — طريقة قديمة محفوظة بتظهر كده بس
                Family.DNSTT -> Hint("SSH-DNSTT غير مدعوم في هذه النسخة. استخدم طريقة أخرى.")
                // 2.97 (علي: «شيله»): GooseRelay اتشال — طريقة قديمة محفوظة بتظهر كده بس
                Family.GOOSE -> Hint("GooseRelay غير مدعوم في هذه النسخة. استخدم طريقة أخرى.")
                Family.HYSTERIA -> HysteriaSections(p) { p = it }
                Family.AMNEZIAWG -> AwgSections(p) { p = it }
                Family.TOR -> Hint("Tor Snowflake غير مدعوم في هذه النسخة. استخدم طريقة أخرى.")
                Family.VLESS, Family.VMESS, Family.TROJAN, Family.AUTO, Family.SHADOWSOCKS -> {
                    val sshServers = store.profiles.collectAsState().value.filter { it.protocol.isSshFamily && it.id != p.id }
                    XraySections(p, domains, working, sshServers) { p = it }
                }
            }

            // ───────── Diagnostics ─────────
            SectionCard("التشخيص", Icons.Outlined.NetworkCheck,
                subtitle = "فحص العناوين واختبار الاتصال قبل الحفظ") {
                // Reality بيتصل بـ IP السيرفر مباشرة، فمفيش عناوين Cloudflare نفحصها
                val reality = p.vSecurity.equals("reality", true)
                val scannable = (family == Family.SSH && p.protocol.usesProxy) || (p.protocol.isXray && !reality)
                if (scannable) AddressScan(p, onPick = { p = it }) { ok, real ->
                    settings.addWorking(ok, real); working = settings.workingAddresses
                }
                if (p.protocol.isXray && !reality && p.protocol != ProtocolType.SMART) PortScan(p) { p = p.copy(vPort = it) }
                TestButton(p)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** اسم تلقائي عند ترك Remarks فارغاً */
private fun autoName(p: ServerProfile): String {
    val addr = when {
        p.protocol.isXray -> p.vServer
        p.protocol.isDnstt -> p.dnsttNameserver
        p.protocol.isGoose -> "Google"
        p.protocol.isTor -> "Snowflake"
        p.protocol.isAwg -> p.awgEndpoint.substringBeforeLast(':')
        p.protocol.isHysteria -> p.hyServer
        p.protocol.usesProxy -> p.plProxy.substringBefore(':')
        p.protocol.sshMode != null -> p.plHost
        else -> p.serverIp
    }.ifBlank { "server" }
    val proto = when (p.protocol) { ProtocolType.SMART -> "Auto"; else -> p.protocol.label.substringBefore(' ') }
    return if (p.protocol.isTor) "Tor Snowflake" else "$proto · $addr"
}

/** يضبط المسار حسب البروتوكول عند التبديل بين VLESS وTrojan */
private fun ServerProfile.fixPaths(): ServerProfile = when {
    protocol == ProtocolType.TROJAN && vPath == "/vless" -> copy(vPath = "/trojan")
    protocol == ProtocolType.VLESS && vPath == "/trojan" -> copy(vPath = "/vless")
    protocol == ProtocolType.SMART && vPath == "/trojan" -> copy(vPath = "/vless")
    else -> this
}

@Composable
private fun ProtocolPicker(selected: Family, onSelect: (Family) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected.title, onValueChange = {}, readOnly = true, label = { Text("البروتوكول") },
            supportingText = { Text(selected.note, fontSize = 13.sp) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) },
            modifier = Modifier.fillMaxWidth()
        )
        Box(Modifier.matchParentSize().padding(bottom = 20.dp).clickable { expanded = true })
        DropdownMenu(expanded, { expanded = false }, Modifier.fillMaxWidth(0.9f)) {
            Family.values().filter { (it != Family.DNSTT || ProtocolType.SSH_DNSTT.implemented) && (it != Family.GOOSE || ProtocolType.GOOSE.implemented) && (it != Family.TOR || ProtocolType.TOR.implemented) }.groupBy { it.group }.forEach { (group, items) ->
                Text(group.uppercase(), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                items.forEach { f ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(f.title)
                                Text(f.note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailingIcon = if (f == selected) ({ Icon(Icons.Outlined.Check, null) }) else null,
                        onClick = { onSelect(f); expanded = false }
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

// ───────────────────────── قوائم الخيارات ─────────────────────────

/**
 * خيارات خانة العنوان: "تلقائي" + أحسن 8 عناوين للشبكة الحالية من الدفتر (بزمنها وسرعتها)
 * + "إدارة العناوين…" اللي بتفتح الدفتر كامل.
 */
private fun addressOpts(working: List<String>, current: String): List<Opt> {
    val book = com.redteam.snitunnel.net.AddressBook
    val all = book.items.value
    val netKey = all.flatMap { it.nets.keys }.let { currentNetKey ?: it.firstOrNull() ?: "" }
    val top = working.take(8).map { h ->
        val e = all.firstOrNull { it.host == h }
        Opt(h, h, e?.let { book.summary(it, netKey) } ?: "")
    }
    return (listOf(Opt(book.AUTO, "تلقائي", "أفضل عنوان للشبكة الحالية وقت الاتصال، وينقل لو انقطع")) + top +
        listOf(Opt("www.payfort.com", "www.payfort.com", "Cloudflare"), Opt("www.speedtest.net", "www.speedtest.net", "Cloudflare")) +
        listOf(Opt(com.redteam.snitunnel.ui.screens.lab.AddressBookUi.MANAGE, "إدارة العناوين…", "حذف وإضافة وتثبيت وفحص")))
        .distinctBy { it.value }
}

/** مفتاح الشبكة الحالية — بيتحدّث من شاشة التعديل */
private var currentNetKey: String? = null

/** بيعالج اختيار "إدارة العناوين…": يفتح الدفتر، والعنوان المختار يتحط في الخانة */
private fun pickAddress(v: String, apply: (String) -> Unit) {
    if (v == com.redteam.snitunnel.ui.screens.lab.AddressBookUi.MANAGE)
        com.redteam.snitunnel.ui.screens.lab.AddressBookUi.picker.value = apply
    else apply(v)
}

private fun portOpts(): List<Opt> =
    com.redteam.snitunnel.net.PayloadLab.CF_TLS_PORTS.map { Opt("$it", "$it", if (it == 443) "HTTPS / TLS" else "HTTPS (Cloudflare)") } +
    com.redteam.snitunnel.net.PayloadLab.CF_HTTP_PORTS.map { Opt("$it", "$it", if (it == 80) "HTTP" else "HTTP (Cloudflare)") }

private fun domainOpts(domains: List<String>): List<Opt> = domains.map { Opt(it, it, "نطاق ملف الخادم") }

private fun payloadOpts(lib: Map<String, String>, withNone: Boolean): List<Opt> =
    (if (withNone) listOf(Opt("", "None", "بدون Payload — الوضع الافتراضي")) else emptyList()) +
        (com.redteam.snitunnel.net.PayloadLab.TEMPLATES.map { it.name to it.body } + AppSettings.BUILTIN_PAYLOADS.toList() + lib.toList())
            .distinctBy { it.second }.map { (name, body) -> Opt(body, name, body.take(48) + "…") }

// ───────────────────────── SSH ─────────────────────────

@Composable
private fun SshSections(
    p: ServerProfile, domains: List<String>, working: List<String>, lib: Map<String, String>,
    onChange: (ServerProfile) -> Unit, onLibChanged: () -> Unit, onOpenLab: () -> Unit = {}
) {
    SectionCard("الاتصال", Icons.Outlined.Lan) {
        ComboField("SSH Host", p.plHost, domainOpts(domains), { onChange(p.copy(plHost = it.trim())) },
            hint = "النطاق الخاص بالخادم")
        NumberComboField("SSH Port", p.plPort, portOpts() + Opt("22", "22", "SSH"), { onChange(p.copy(plPort = it)) })
        if (p.protocol.usesProxy) {
            ComboField("HTTP Proxy", p.plProxy,
                addressOpts(working, p.plProxy).map {
                    if (it.value.startsWith("__")) it else it.copy(value = "${it.value}:80", title = "${it.title}:80")
                },
                { v -> pickAddress(v.trim()) { a -> onChange(p.copy(plProxy = if (a.contains(':')) a else "$a:80")) } },
                hint = "عنوان Cloudflare يمر عبره الاتصال (host:port)")
        }
        if (p.protocol.usesPayload) {
            PayloadCombo("الحمولة", p.plPayload, lib, false, { onChange(p.copy(plPayload = it)) }, onLibChanged)
            OutlinedButton(onClick = onOpenLab, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Science, null); Spacer(Modifier.width(6.dp)); Text("مختبر الحمولات")
            }
        }
        if (p.protocol.usesTls) {
            // 2.99.55: من غير وسيط وعلى عنوان الخادم نفسه الاسم حر — التحذير بتاع Cloudflare كان بيظهر هنا بالغلط
            val direct = !p.protocol.usesProxy && p.plHost.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) &&
                !com.redteam.snitunnel.net.AddressPool.isCloudflare(p.plHost)
            ComboField("SNI", p.plSni, domainOpts(domains), { onChange(p.copy(plSni = it.trim())) },
                hint = if (direct) "الاسم الذي تراه الشبكة. الاتصال مباشر بخادمك، فيمكنك كتابة أي اسم غير مستخدم في Reality."
                else "مع Cloudflare يجب أن يكون SNI هو نطاقك، وإلا يُرفض الاتصال.")
        }
    }
    SectionCard("متقدّم", Icons.Outlined.Settings, collapsible = true, initiallyExpanded = false) {
        UdpgwFields(p, onChange)
        if (p.protocol.usesTls) {
            ComboField("TLS Version", p.plTlsVersion,
                listOf(Opt("DEFAULT", "الافتراضي"), Opt("TLSv1.2", "TLS 1.2"), Opt("TLSv1.3", "TLS 1.3")),
                { onChange(p.copy(plTlsVersion = it)) }, allowCustom = false)
        }
        if (p.protocol.usesProxy) {
            SwitchRow("مصادقة الوكيل", p.plProxyAuth) { onChange(p.copy(plProxyAuth = it)) }
            if (p.plProxyAuth) {
                OutlinedTextField(p.plProxyUser, { onChange(p.copy(plProxyUser = it)) }, label = { Text("اسم مستخدم الوكيل") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                SecretField("كلمة مرور الوكيل", p.plProxyPass, { onChange(p.copy(plProxyPass = it)) })
            }
            FallbackField(p, working, onChange)
        }
        SshCredentialFields(p, onChange)
    }
}

@Composable
private fun UdpgwFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    NumberComboField("UDPGW Port", p.plUdpgwPort,
        listOf(Opt("7300", "7300", "badvpn-udpgw — مكالمات وألعاب"), Opt("0", "متوقف", "الطريقة القديمة لنقل UDP")),
        { onChange(p.copy(plUdpgwPort = it)) }, min = 0)
    if (p.plUdpgwPort > 0) {
        SwitchRow("DNS شفاف عبر UDPGW", p.plUdpgwDns, "تمرير استعلامات DNS عبر UDPGW على الخادم") {
            onChange(p.copy(plUdpgwDns = it))
        }
    }
}

@Composable
private fun SshCredentialFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    HorizontalDivider()
    Hint("بيانات الدخول — تُملأ تلقائياً من «ملف الخادم»، ويمكن تعديلها هنا.")
    OutlinedTextField(p.username, { onChange(p.copy(username = it.trim())) }, label = { Text("اسم مستخدم SSH") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    SecretField("SSH Password", p.password, { onChange(p.copy(password = it)) })
    OutlinedTextField(p.hostKeyFingerprint, { onChange(p.copy(hostKeyFingerprint = it.trim())) },
        label = { Text("بصمة الخادم (SHA256)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("يمكن جلبه تلقائياً من شاشة Server Profiles", fontSize = 13.sp) })
}

// ───────────────────────── Hysteria2 ─────────────────────────

@Composable
private fun HysteriaSections(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    SectionCard("الاتصال", Icons.Outlined.Lan) {
        OutlinedTextField(p.hyServer, { onChange(p.copy(hyServer = it.trim())) },
            label = { Text("عنوان IP الخادم") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("عنوان IP الخادم (يُملأ من ملف الخادم)") })
        com.redteam.snitunnel.ui.components.NumField("Port (UDP)", p.hyPort, 1..65535, { onChange(p.copy(hyPort = it)) },
            errorText = "اكتب منفذ من 1 لـ 65535")
        OutlinedTextField(p.hyPassword, { onChange(p.copy(hyPassword = it.trim())) },
            label = { Text("كلمة المرور") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("يظهر في آخر مخرجات hy2-setup.sh على الخادم") })
        OutlinedTextField(p.hySni, { onChange(p.copy(hySni = it.trim())) },
            label = { Text("SNI") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("الاسم الذي تراه الشبكة — الافتراضي www.youtube.com") })
        OutlinedTextField(p.hyPin, { onChange(p.copy(hyPin = it.trim())) },
            label = { Text("بصمة الشهادة (pinSHA256)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("من آخر مخرجات hy2-setup.sh — تمنع أي طرف من انتحال خادمك") })
        OutlinedTextField(p.hyHop, { onChange(p.copy(hyHop = it.trim())) },
            label = { Text("تنقّل المنافذ (Port Hopping)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("20000-40000") },
            supportingText = { Text("إن مُلئ: يتغيّر المنفذ كل 20-60 ثانية — فإن حُجب منفذ يستمر الاتصال. HOP=… من hy2-setup.sh") })
        com.redteam.snitunnel.net.HysteriaBridge.validate(p.hyServer, p.hyPassword, p.hyPin, p.hyHop)?.let { Hint(it, error = true) }
        // 2.99: محرّك Xray مافيهوش «من غير تحقق» — من غير بصمة بيتحقق من الشهادة بالطريقة العادية
        if (p.hyPin.isBlank()) Hint("بدون البصمة لن يعمل الاتصال إلا إذا كانت شهادة الخادم رسمية — أدخلها من hy2-setup.sh.", error = true)
        Hint("يتصل بخادمك على UDP 443 بنفس شكل يوتيوب (QUIC). سريع جداً، ويعمل حين يُحجب TCP إلى الخادم — " +
            "لكن إن أغلقت الشبكة UDP أيضاً فلن يمرّ، وحينها استخدم طريقة عبر Cloudflare.")
    }
    HyNamesCard(p)
    SectionCard("متقدّم", Icons.Outlined.Settings, collapsible = true, initiallyExpanded = false) {
        OutlinedTextField(p.hyObfs, { onChange(p.copy(hyObfs = it.trim())) },
            label = { Text("التعمية (salamander)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("اختياري — يجب أن يطابق الخادم. عند تفعيله لا يظهر SNI") })
    }
}

/** 2.99.92 (#172): الأسماء الاحتياطية لـ Hysteria2 على الشبكة الحالية — بتتملي لوحدها من اللي نجح هنا */
@Composable
private fun HyNamesCard(p: ServerProfile) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var netLabel by remember { mutableStateOf("") }
    LaunchedEffect(p.hyServer, p.hyPort, p.hySni) {
        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val (net, label) = com.redteam.snitunnel.NetworkMemory.current(ctx)
            label to com.redteam.snitunnel.net.HyNames.rows(ctx, net, p)
        }
        netLabel = r.first; rows = r.second
    }
    SectionCard("الأسماء الاحتياطية", Icons.Outlined.SwapHoriz, collapsible = true, initiallyExpanded = false) {
        Hint("إن توقّف الاسم الحالي، يجرّب الاتصال آخر اسمين نجحا على الشبكة نفسها — الخادم والمنفذ كما هما، فالطريقة المثبّتة لا تتغيّر. " +
            "الاسم الذي يفشل ${com.redteam.snitunnel.net.HyNames.FAILS} مرات متتالية يتوقف يوماً على هذه الشبكة.")
        val l = rows
        if (l == null) Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (l.isEmpty()) Text("لا أسماء مسجّلة على $netLabel بعد — تُضاف وحدها بعد أول اتصال.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            Text(netLabel, style = MaterialTheme.typography.titleSmall)
            l.forEach { (n, st) -> StateLine(n, st, when { st.startsWith("يعمل") -> com.redteam.snitunnel.ui.components.Dot.OK; st.startsWith("متوقف") -> com.redteam.snitunnel.ui.components.Dot.BAD; else -> com.redteam.snitunnel.ui.components.Dot.WARN }) }
        }
    }
}

// ───────────────────────── Xray: VLESS / Trojan / Auto ─────────────────────────

@Composable
private fun XraySections(
    p: ServerProfile, domains: List<String>, working: List<String>, sshServers: List<ServerProfile>,
    onChange: (ServerProfile) -> Unit
) {
    val sec = p.vSecurity.lowercase().ifBlank { "none" }
    val tls = sec == "tls"
    val reality = sec == "reality"
    val auto = p.protocol == ProtocolType.SMART
    // Auto وShadowsocks: WebSocket فقط. VLESS/Trojan/VMess: اختيار النقل
    val flexible = p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN || p.protocol == ProtocolType.VMESS
    val net = if (flexible) p.vNetwork.ifBlank { "ws" } else "ws"
    val usesPath = net == "ws" || net == "httpupgrade" || net == "xhttp"
    SectionCard("الاتصال", Icons.Outlined.Lan) {
        ComboField("العنوان", p.vServer, addressOpts(working, p.vServer), { v -> pickAddress(v.trim()) { a -> onChange(p.copy(vServer = a)) } },
            hint = "عنوان الخادم أو عنوان Cloudflare. استخدم «افحص العناوين» لمعرفة العناوين التي تعمل على شبكتك.")
        if (flexible) {
            ComboField("الشبكة", net, listOf(
                Opt("ws", "WebSocket"), Opt("tcp", "TCP"), Opt("grpc", "gRPC"),
                Opt("httpupgrade", "HTTPUpgrade"), Opt("xhttp", "XHTTP")
            ), { onChange(p.copy(vNetwork = it)) }, allowCustom = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                NumberComboField("المنفذ", p.vPort, portOpts(), { onChange(p.copy(vPort = it)) })
            }
            Box(Modifier.weight(1f)) {
                val secOpts = buildList {
                    add(Opt("none", "بلا")); add(Opt("tls", "TLS"))
                    if (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN) add(Opt("reality", "Reality"))
                }
                ComboField("الأمان", sec, secOpts, { newSec ->
                    val port = when {
                        newSec != "none" && p.vPort == 80 -> 443
                        newSec == "none" && p.vPort == 443 -> 80
                        else -> p.vPort
                    }
                    onChange(p.copy(vSecurity = newSec, vPort = port))
                }, allowCustom = false)
            }
        }
        if (com.redteam.snitunnel.net.AddressPool.isCloudflare(p.vServer) && (reality || net == "tcp")) {
            Hint("هذا العنوان تابع لـ Cloudflare، و${if (reality) "Reality" else "TCP"} لا يمر عبر Cloudflare. " +
                "استخدم IP الخادم مباشرة، أو اختر WebSocket / XHTTP / gRPC.", error = true)
        }
        if (!reality && (usesPath || net == "grpc")) {
            ComboField(if (net == "grpc") "Authority (optional)" else "المضيف", p.vHost, domainOpts(domains),
                { onChange(p.copy(vHost = it.trim())) })
        }
        if (tls || reality) {
            ComboField("SNI", p.vSni, domainOpts(domains), { onChange(p.copy(vSni = it.trim())) },
                hint = if (reality) "نطاق موقع حقيقي يدعم TLS 1.3 (مثل www.microsoft.com) ويطابق إعداد الخادم."
                else "مع Cloudflare يجب أن يكون SNI هو نطاقك، وإلا يُرفض الاتصال.")
        }
        if (reality) {
            SecretField("Public Key (pbk)", p.vPbk, { onChange(p.copy(vPbk = it.trim())) })
            ComboField("Short ID (sid)", p.vSid, emptyList(), { onChange(p.copy(vSid = it.trim())) })
            ComboField("SpiderX", p.vSpx, emptyList(), { onChange(p.copy(vSpx = it.trim())) })
        }
    }
    SectionCard("متقدّم", Icons.Outlined.Settings, collapsible = true, initiallyExpanded = false) {
        val paths = listOf(Opt("/vless", "/vless"), Opt("/trojan", "/trojan"), Opt("/ss", "/ss"), Opt("/", "/"))
        if (flexible) {
            if (usesPath) ComboField("المسار", p.vPath, paths, { onChange(p.copy(vPath = it.trim())) })
            if (net == "grpc") ComboField("اسم الخدمة", p.vServiceName, emptyList(), { onChange(p.copy(vServiceName = it.trim())) })
            if (net == "xhttp") ComboField("XHTTP Mode", p.vXhttpMode, listOf(
                Opt("auto", "Auto"), Opt("packet-up", "packet-up"), Opt("stream-up", "stream-up"), Opt("stream-one", "stream-one")
            ), { onChange(p.copy(vXhttpMode = it)) }, allowCustom = false)
            if (p.protocol == ProtocolType.VLESS && (tls || reality)) {
                ComboField("Flow", p.vFlow, listOf(Opt("", "None"), Opt("xtls-rprx-vision", "xtls-rprx-vision")),
                    { onChange(p.copy(vFlow = it)) }, allowCustom = false,
                    hint = "Vision يتطلب Reality أو TLS مع TCP، ويُعطّل Mux تلقائياً.")
            }
            if (p.protocol == ProtocolType.VMESS) {
                ComboField("التشفير", p.vCipher, listOf(Opt("auto", "Auto"), Opt("aes-128-gcm", "aes-128-gcm"),
                    Opt("chacha20-poly1305", "chacha20-poly1305"), Opt("none", "بلا")),
                    { onChange(p.copy(vCipher = it)) }, allowCustom = false)
            }
            if (tls || reality) {
                ComboField("البصمة", p.vFp, listOf("chrome", "firefox", "safari", "ios", "android", "edge", "random").map { Opt(it, it) },
                    { onChange(p.copy(vFp = it)) }, allowCustom = false)
            }
            if (tls) ComboField("ALPN", p.vAlpn, listOf(Opt("", "Auto"), Opt("h2", "h2"), Opt("http/1.1", "http/1.1"),
                Opt("h2,http/1.1", "h2,http/1.1")), { onChange(p.copy(vAlpn = it)) }, allowCustom = false)
        }
        when (p.protocol) {
            ProtocolType.VLESS, ProtocolType.TROJAN, ProtocolType.VMESS -> {}
            ProtocolType.SHADOWSOCKS ->
                ComboField("المسار", p.vSsPath, paths, { onChange(p.copy(vSsPath = it.trim())) })
            else -> {
                ComboField("Path (VLESS)", p.vPath, paths, { onChange(p.copy(vPath = it.trim())) })
                ComboField("Path (Trojan)", p.vTrojanPath, paths, { onChange(p.copy(vTrojanPath = it.trim())) })
                ComboField("Path (Shadowsocks)", p.vSsPath, paths, { onChange(p.copy(vSsPath = it.trim())) })
            }
        }
        if (p.protocol != ProtocolType.SHADOWSOCKS) {
            SwitchRow("Mux", p.vMux, "تجميع الاتصالات في خطوط قليلة لتسريع فتح الصفحات") { onChange(p.copy(vMux = it)) }
            // 2.99.51 (#101): التقسيم بقى شغّال على Reality كمان
            if (p.vSecurity.equals("tls", true) || p.vSecurity.equals("reality", true))
                SwitchRow("Fragment", p.vFragment, "يقسّم أول رسالة TLS إلى أجزاء صغيرة لكي لا يقرأ مرشّح الشبكة اسم الموقع — جرّبه إن كان TLS ينقطع") { onChange(p.copy(vFragment = it)) }
                SwitchRow("SNI بحروف مختلطة", p.vSniMixed, "يكتب اسم الموقع بحروف كبيرة وصغيرة (yT3.GgPhT.cOm) — بعض المرشّحات تقارن الاسم حرفياً فلا تتعرّف عليه") { onChange(p.copy(vSniMixed = it)) }
        }
        FallbackField(p, working, onChange)
        HorizontalDivider()
        Hint("بيانات الدخول — تُملأ تلقائياً من «ملف الخادم»، ويمكن تعديلها هنا.")
        if (p.protocol == ProtocolType.VLESS || auto)
            SecretField("UUID (VLESS)", p.vUuid, { onChange(p.copy(vUuid = it.trim())) })
        if (p.protocol == ProtocolType.VMESS)
            SecretField("UUID (VMess)", p.vUuid, { onChange(p.copy(vUuid = it.trim())) })
        if (p.protocol == ProtocolType.TROJAN || auto)
            SecretField("كلمة المرور (Trojan)", p.vPassword, { onChange(p.copy(vPassword = it.trim())) })
        if (p.protocol == ProtocolType.SHADOWSOCKS || auto)
            SecretField("Key (Shadowsocks 2022)", p.ssPassword, { onChange(p.copy(ssPassword = it.trim())) },
                hint = "على الخادم: cat /etc/ss-ws-key.txt")
    }
    if (p.protocol == ProtocolType.SMART) {
        SectionCard("بديل", Icons.Outlined.SwapHoriz, subtitle = "عند فشل كل بروتوكولات Xray") {
            ComboField("البديل عبر SSH", p.smartSshId,
                listOf(Opt("", "None", "بدون بديل")) + sshServers.map { Opt(it.id, it.name, it.protocol.label) },
                { onChange(p.copy(smartSshId = it)) }, allowCustom = false,
                hint = "يُستخدم خادم SSH المختار تلقائياً إذا تعذّر الاتصال عبر Xray.")
        }
    }
}

// ───────────────────────── عناصر مشتركة ─────────────────────────

@Composable
private fun PayloadCombo(
    label: String, value: String, lib: Map<String, String>, withNone: Boolean,
    onChange: (String) -> Unit, onLibChanged: () -> Unit
) {
    val ctx = LocalContext.current
    val opts = payloadOpts(lib, withNone)
    ComboField(label, value, opts, onChange, multiline = true,
        hint = "[host] [port] [sni] [crlf] [cr] [lf] [split]")
    val inLib = opts.any { it.value == value }
    if (value.isNotBlank() && !inLib) {
        var dialog by remember { mutableStateOf(false) }
        var name by remember { mutableStateOf("") }
        TextButton(onClick = { dialog = true }) {
            Icon(Icons.Outlined.BookmarkAdd, null); Spacer(Modifier.width(6.dp)); Text("حفظ في المكتبة")
        }
        if (dialog) {
            AlertDialog(
                onDismissRequest = { dialog = false },
                title = { Text("حفظ الحمولة") },
                text = {
                    OutlinedTextField(name, { name = it }, label = { Text("الاسم") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                },
                confirmButton = {
                    TextButton(enabled = name.isNotBlank(), onClick = {
                        val s = AppSettings(ctx); s.savedPayloads = s.savedPayloads + (name.trim() to value)
                        onLibChanged(); dialog = false
                    }) { Text("حفظ") }
                },
                dismissButton = { TextButton(onClick = { dialog = false }) { Text("إلغاء") } }
            )
        }
    }
}

/**
 * 2.99.92 (#172): العناوين الاحتياطية — حالة كل عنوان على الشبكة الحالية، و«نظّف القائمة» (المكرر والمستبعد هنا وحد 15)،
 * و«أضف العاملة هنا» من عناوين الشبكة الحالية بس. الاتصال نفسه بيجرّبها على مراحل ([com.redteam.snitunnel.net.AddressPool.staged]).
 */
@Composable
private fun FallbackField(p: ServerProfile, @Suppress("UNUSED_PARAMETER") working: List<String>, onChange: (ServerProfile) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list = AddressPool.parse(p.backupAddresses)
    var netLabel by remember { mutableStateOf("") }
    var here by remember { mutableStateOf<List<String>>(emptyList()) }
    var states by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(p.backupAddresses) {
        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val label = com.redteam.snitunnel.NetworkMemory.current(ctx).second
            val good = com.redteam.snitunnel.net.CfIps.goodNow(com.redteam.snitunnel.net.BackupPlan.MAX_LIST)
            val res = AddressPool.resolveAll(list)
            val info = com.redteam.snitunnel.net.CfIps.info(res.values.flatten())
            val now = System.currentTimeMillis()
            val st = list.associateWith { e ->
                val ips = res[e].orEmpty()
                val ok = ips.mapNotNull { info[it] }.filter { now - it.lastOk < com.redteam.snitunnel.net.BackupPlan.GOOD_FOR_MS && it.deadUntil <= now }
                when {
                    ips.isEmpty() -> "لم يُحلّ الاسم"
                    ok.isNotEmpty() -> "يعمل هنا" + (ok.minOf { it.ms }.takeIf { it > 0 }?.let { " · $it ms" } ?: "")
                    ips.all { (info[it]?.deadUntil ?: 0) > now } -> "مستبعد هنا"
                    ips.any { info[it] != null } -> "نجح سابقاً"
                    else -> "لم يُجرَّب هنا"
                }
            }
            Triple(label, good, st)
        }
        netLabel = r.first; here = r.second; states = r.third
    }
    HorizontalDivider()
    Text("العناوين الاحتياطية (${list.size})", style = MaterialTheme.typography.titleSmall)
    Hint("تُجرَّب على مراحل: آخر 3 عناوين نجحت على الشبكة الحالية، ثم حتى 8، ثم الكل. وعناوين Cloudflare التي تعمل على الشبكة الحالية تُضاف وحدها عند الاتصال.")
    val add = here.filter { it !in list }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = add.isNotEmpty() && !busy, onClick = {
            onChange(p.copy(backupAddresses = (list + add).distinct().joinToString("\n")))
        }) { Text("أضف العاملة هنا (${add.size})") }
        OutlinedButton(enabled = list.isNotEmpty() && !busy, onClick = {
            busy = true
            scope.launch {
                val tidy = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val res = AddressPool.resolveAll(list)
                    com.redteam.snitunnel.net.BackupPlan.tidy(list, res, com.redteam.snitunnel.net.CfIps.info(res.values.flatten()), System.currentTimeMillis())
                }
                note = if (tidy.size == list.size) "القائمة نظيفة." else "حُذف ${list.size - tidy.size} عنواناً (مكرر أو مستبعد على $netLabel أو فوق ${com.redteam.snitunnel.net.BackupPlan.MAX_LIST})."
                onChange(p.copy(backupAddresses = tidy.joinToString("\n")))
                busy = false
            }
        }) { Text("نظّف القائمة") }
        OutlinedButton(enabled = list.isNotEmpty() && !busy, onClick = { onChange(p.copy(backupAddresses = "")) }) { Text("مسح") }
    }
    if (note.isNotEmpty()) Text(note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (list.isNotEmpty()) {
        if (netLabel.isNotEmpty()) Text("الحالة على $netLabel", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        list.forEach { e -> val st = states[e] ?: "…"
            StateLine(e, st, when { st.startsWith("يعمل") -> com.redteam.snitunnel.ui.components.Dot.OK; st.startsWith("مستبعد") -> com.redteam.snitunnel.ui.components.Dot.BAD; st.startsWith("نجح") -> com.redteam.snitunnel.ui.components.Dot.WARN; else -> com.redteam.snitunnel.ui.components.Dot.OFF }) }
    }
}

/** Scan Addresses: يفحص كل العناوين، ويعرض الناجحة فقط مرتبة بالأسرع */
@Composable
internal fun PortScan(p: ServerProfile, onPick: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Pair<Int, TestResult>>?>(null) }
    val tls = !p.vSecurity.equals("none", true)
    val ports = if (tls) com.redteam.snitunnel.net.PayloadLab.CF_TLS_PORTS else com.redteam.snitunnel.net.PayloadLab.CF_HTTP_PORTS
    OutlinedButton(enabled = !running && p.vServer.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
        running = true; results = null
        scope.launch { results = ServerTester.scanPortsXray(p, ports); running = false }
    }) {
        if (running) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp)); Text("جارٍ فحص ${ports.size} منافذ…")
        } else {
            Icon(Icons.Outlined.SettingsEthernet, null); Spacer(Modifier.width(8.dp)); Text("افحص المنافذ (${ports.size})")
        }
    }
    results?.let { list ->
        val ok = list.filter { it.second.ok }
        if (ok.isEmpty()) Hint("لم ينجح أي منفذ عبر ${p.vServer}.", error = true)
        else Hint("المنافذ الناجحة عبر ${p.vServer} — اضغط لاستخدام منفذ. المنافذ غير المفتوحة على الخادم تفشل حتى لو دعمها Cloudflare.")
        list.forEach { (port, r) ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = r.ok) { onPick(port) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(if (p.vPort == port) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, null,
                    tint = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(10.dp))
                Text("$port", Modifier.weight(1f), color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                Text(if (r.ok) "\u2066${r.totalMs} ms\u2069" else "✗", fontSize = 13.sp,
                    color = if (r.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** إعداد سريع لسيرفر جديد: لصق رابط/QR أو قالب جاهز حسب نوع الاتصال */
@Composable
private fun QuickSetup(p: ServerProfile, onSet: (ServerProfile) -> Unit) {
    val ctx = LocalContext.current
    var msg by remember { mutableStateOf<String?>(null) }
    fun fromText(text: String) {
        val r = com.redteam.snitunnel.profile.ShareLink.parseAll(text).firstOrNull()
        when {
            r == null -> msg = "لا يوجد رابط صالح."
            r.profile == null -> msg = r.error
            else -> { onSet(r.profile.copy(id = p.id, credId = p.credId)); msg = "تم ملء الإعدادات من الرابط." }
        }
    }
    val scan = androidx.activity.compose.rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { res ->
        res.contents?.let { fromText(it) }
    }
    SectionCard("إعداد سريع", Icons.Outlined.AutoAwesome, subtitle = "ابدأ من رابط أو اختر نوع الاتصال") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile("لصق رابط", Icons.Outlined.ContentPaste, Modifier.weight(1f)) {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                fromText(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty())
            }
            ActionTile("مسح رمز QR", Icons.Outlined.QrCodeScanner, Modifier.weight(1f)) {
                scan.launch(com.journeyapps.barcodescanner.ScanOptions().setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                    .setBeepEnabled(false).setOrientationLocked(false))
            }
        }
        msg?.let { Hint(it) }
        Text("نوع الاتصال", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val presets = listOf(
            Triple("Cloudflare · VLESS", "الأسرع عبر Cloudflare (WebSocket + TLS على 443)") {
                p.copy(protocol = ProtocolType.VLESS, vNetwork = "ws", vSecurity = "tls", vPort = 443,
                    vServer = p.vServer.ifBlank { "www.payfort.com" }, vPath = "/vless")
            },
            Triple("Cloudflare · XHTTP", "طلبات HTTP عادية — أثبت على البيانات الضعيفة") {
                p.copy(protocol = ProtocolType.VLESS, vNetwork = "xhttp", vSecurity = "tls", vPort = 443, vXhttpMode = "packet-up",
                    vServer = p.vServer.ifBlank { "www.payfort.com" }, vPath = "/xh", vMux = false)
            },
            Triple("Cloudflare · SSH Payload", "SSH عبر TLS مع Payload (مثل NPV)") {
                p.copy(protocol = ProtocolType.SSH_TLS_PAYLOAD, plPort = 443)
            },
            Triple("Direct · Reality", "اتصال مباشر بـ IP الخادم — يتطلب أن يكون الـ IP غير محجوب") {
                p.copy(protocol = ProtocolType.VLESS, vNetwork = "tcp", vSecurity = "reality", vPort = 443,
                    vSni = "www.microsoft.com", vFlow = "xtls-rprx-vision", vMux = false)
            }
        )
        presets.forEach { (title, desc, make) ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onSet(make()); msg = "اخترت $title — راجع الحقول بالأسفل." }
                .padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Medium)
                    Text(desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun AddressScan(p: ServerProfile, onPick: (ServerProfile) -> Unit, onWorking: (List<String>, Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Pair<String, TestResult>>?>(null) }
    val xray = p.protocol.isXray
    val total = ServerTester.scanList(p).size

    OutlinedButton(enabled = !running, modifier = Modifier.fillMaxWidth(), onClick = {
        running = true; results = null
        scope.launch {
            val wsLike = p.vNetwork.ifBlank { "ws" } == "ws" || p.protocol == ProtocolType.SMART || p.protocol == ProtocolType.SHADOWSOCKS
            val r = when {
                !xray -> ServerTester.scanCloudflare(p)
                wsLike -> ServerTester.scanCloudflareVless(p)
                else -> ServerTester.scanCloudflareXray(p)
            }
            results = r.filter { it.second.ok }
            // SSH وWebSocket وxhttp بيأكّدوا إن سيرفرك رد؛ gRPC/TLS لوحده بيأكّد الشهادة بس
            val real = !xray || wsLike || p.vNetwork in setOf("httpupgrade", "xhttp")
            onWorking(results!!.map { it.first.substringBefore(':') }, real)
            running = false
        }
    }) {
        if (running) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp)); Text("جارٍ فحص $total عنوان…")
        } else {
            Icon(Icons.Outlined.Radar, null); Spacer(Modifier.width(8.dp)); Text("افحص العناوين ($total)")
        }
    }
    results?.let { list ->
        if (list.isEmpty()) Hint("لم ينجح أي عنوان على هذه الشبكة.", error = true)
        else Hint("نجح ${list.size} عنواناً. اضغط على عنوان لاستخدامه، وقد أُضيفت كلها إلى قائمة العناوين.")
        list.forEach { (addr, r) ->
            val host = addr.substringBefore(':')
            val selected = if (xray) p.vServer == host else p.plProxy.substringBefore(':') == host
            Row(
                Modifier.fillMaxWidth().clickable {
                    onPick(if (xray) p.copy(vServer = host) else p.copy(plProxy = "$host:${p.plProxy.substringAfterLast(':', "80")}"))
                }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(if (selected) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, null,
                    tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(host, Modifier.weight(1f))
                Text("\u2066${r.totalMs} ms\u2069", fontSize = 13.sp, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}

@Composable
private fun TestButton(p: ServerProfile) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        ServerTester.appContext = ctx.applicationContext
    }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestResult?>(null) }
    Button(enabled = !running && p.protocol.implemented, modifier = Modifier.fillMaxWidth(), onClick = {
        running = true; result = null
        scope.launch { result = ServerTester.test(p); running = false }
    }) {
        if (running) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp)); Text("جارٍ الاختبار…")
        } else {
            Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("اختبار الخادم")
        }
    }
    result?.let { r ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (r.ok) "Online · ${r.totalMs} ms" else "فشل",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (r.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                r.steps.forEach { st ->
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(if (st.ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null, Modifier.size(16.dp),
                            tint = if (st.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(6.dp))
                        Text(st.text, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/** 2.99.93 (#173): اسم أو عنوان، وتحته حالته على الشبكة الحالية، وجنبه نقطة الحالة */
@Composable
private fun StateLine(name: String, state: String, dot: com.redteam.snitunnel.ui.components.Dot) =
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        com.redteam.snitunnel.ui.components.StatusDot(dot)
        Column(Modifier.weight(1f)) {
            Text("\u2066$name\u2069", style = com.redteam.snitunnel.ui.theme.MonoStyle, fontSize = 15.sp)
            Text(state, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
