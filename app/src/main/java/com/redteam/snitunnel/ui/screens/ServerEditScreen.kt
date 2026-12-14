package com.redteam.snitunnel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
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
    GOOSE("GooseRelay", "Google", "عبر Google Apps Script — بيشتغل حتى لو Cloudflare وIP السيرفر محجوبين"),
    HYSTERIA("Hysteria2", "QUIC", "زي يوتيوب: QUIC على UDP 443 — سريع، وبيعدّي لما TCP للسيرفر يتحجب"),
    AMNEZIAWG("AmneziaWG", "WireGuard", "WireGuard مموّه على UDP — حزم عشوائية وحزمة QUIC مزيفة قبل الاتصال");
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
            TopAppBar(colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                title = { Text(if (profileId == null) "New Server" else "Edit Server") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
                actions = {
                    TextButton(onClick = {
                        val name = p.name.trim().ifBlank { autoName(p) }
                        store.upsert(p.copy(name = name)); onBack()
                    }) { Text("Save") }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (profileId == null) QuickSetup(p) { p = it }

            // ───────── General ─────────
            SectionCard("General", Icons.Filled.Tune) {
                ProtocolPicker(family) { f -> p = p.copy(protocol = f.toType(p.protocol)).fixPaths() }
                if (family == Family.SSH) {
                    val m = p.protocol.sshMode!!
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            ComboField("Proxy", if (m.first) "http" else "none",
                                listOf(Opt("none", "None"), Opt("http", "HTTP")),
                                { p = p.copy(protocol = sshType(it == "http", m.second, m.third)) }, allowCustom = false)
                        }
                        Box(Modifier.weight(1f)) {
                            ComboField("Payload", if (m.second) "on" else "off",
                                listOf(Opt("off", "Off"), Opt("on", "On")),
                                { p = p.copy(protocol = sshType(m.first, it == "on", m.third)) }, allowCustom = false)
                        }
                    }
                    ComboField("Security", if (m.third) "tls" else "none",
                        listOf(Opt("none", "None"), Opt("tls", "TLS")),
                        { p = p.copy(protocol = sshType(m.first, m.second, it == "tls")) }, allowCustom = false,
                        hint = "Mode: ${p.protocol.label}")
                }
                OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("Remarks") },
                    placeholder = { Text(autoName(p)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

                run {
                    ComboField(
                        "Server Profile", p.credId,
                        listOf(Opt("", "None", "إدخال البيانات يدوياً في قسم Advanced")) +
                            creds.map { Opt(it.id, it.name, it.domain) } +
                            Opt(MANAGE, "Manage Server Profiles…", "إضافة أو تعديل بيانات السيرفرات"),
                        { id ->
                            when (id) {
                                MANAGE -> onManageProfiles()
                                "" -> p = p.copy(credId = "")
                                else -> creds.firstOrNull { it.id == id }?.let { p = p.applyCredentials(it) }
                            }
                        },
                        allowCustom = false,
                        hint = "بيانات السيرفر (الحسابات والمفاتيح) تُملأ تلقائياً من الملف المختار."
                    )
                }
            }

            // ───────── Connection + Advanced ─────────
            when (family) {
                Family.SSH -> SshSections(p, domains, working, payloadLib, { p = it }, { payloadLib = settings.savedPayloads },
                    onOpenLab = { showLab = true })
                Family.DNSTT -> DnsttSections(p, creds) { p = it }
                Family.GOOSE -> GooseSections(p) { p = it }
                Family.HYSTERIA -> HysteriaSections(p) { p = it }
                Family.AMNEZIAWG -> AwgSections(p) { p = it }
                Family.VLESS, Family.VMESS, Family.TROJAN, Family.AUTO, Family.SHADOWSOCKS -> {
                    val sshServers = store.profiles.collectAsState().value.filter { it.protocol.isSshFamily && it.id != p.id }
                    XraySections(p, domains, working, sshServers) { p = it }
                }
            }

            // ───────── Diagnostics ─────────
            SectionCard("Diagnostics", Icons.Filled.NetworkCheck,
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
        p.protocol.isAwg -> p.awgEndpoint.substringBeforeLast(':')
        p.protocol.isHysteria -> p.hyServer
        p.protocol.usesProxy -> p.plProxy.substringBefore(':')
        p.protocol.sshMode != null -> p.plHost
        else -> p.serverIp
    }.ifBlank { "server" }
    val proto = when (p.protocol) { ProtocolType.SMART -> "Auto"; else -> p.protocol.label.substringBefore(' ') }
    return "$proto · $addr"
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
            value = selected.title, onValueChange = {}, readOnly = true, label = { Text("Protocol") },
            supportingText = { Text(selected.note, fontSize = 11.sp) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null) },
            modifier = Modifier.fillMaxWidth()
        )
        Box(Modifier.matchParentSize().padding(bottom = 20.dp).clickable { expanded = true })
        DropdownMenu(expanded, { expanded = false }, Modifier.fillMaxWidth(0.9f)) {
            Family.values().groupBy { it.group }.forEach { (group, items) ->
                Text(group.uppercase(), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                items.forEach { f ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(f.title)
                                Text(f.note, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailingIcon = if (f == selected) ({ Icon(Icons.Filled.Check, null) }) else null,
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
    return (listOf(Opt(book.AUTO, "✨ تلقائي", "أحسن عنوان للشبكة الحالية وقت الاتصال، وينقل لو وقع")) + top +
        listOf(Opt("www.payfort.com", "www.payfort.com", "Cloudflare"), Opt("www.speedtest.net", "www.speedtest.net", "Cloudflare")) +
        listOf(Opt(com.redteam.snitunnel.ui.screens.lab.AddressBookUi.MANAGE, "📒 إدارة العناوين…", "حذف وإضافة وتثبيت وفحص")))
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

private fun domainOpts(domains: List<String>): List<Opt> = domains.map { Opt(it, it, "Server Profile domain") }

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
    SectionCard("Connection", Icons.Filled.Lan) {
        ComboField("SSH Host", p.plHost, domainOpts(domains), { onChange(p.copy(plHost = it.trim())) },
            hint = "النطاق الخاص بالسيرفر")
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
            PayloadCombo("Payload", p.plPayload, lib, false, { onChange(p.copy(plPayload = it)) }, onLibChanged)
            OutlinedButton(onClick = onOpenLab, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Science, null); Spacer(Modifier.width(6.dp)); Text("Payload Lab")
            }
        }
        if (p.protocol.usesTls) {
            ComboField("SNI", p.plSni, domainOpts(domains), { onChange(p.copy(plSni = it.trim())) },
                hint = "مع Cloudflare يجب أن يكون SNI هو نطاقك، وإلا يُرفض الاتصال.")
        }
    }
    SectionCard("Advanced", Icons.Filled.Settings, collapsible = true, initiallyExpanded = false) {
        UdpgwFields(p, onChange)
        if (p.protocol.usesTls) {
            ComboField("TLS Version", p.plTlsVersion,
                listOf(Opt("DEFAULT", "Default"), Opt("TLSv1.2", "TLS 1.2"), Opt("TLSv1.3", "TLS 1.3")),
                { onChange(p.copy(plTlsVersion = it)) }, allowCustom = false)
        }
        if (p.protocol.usesProxy) {
            SwitchRow("Proxy Authentication", p.plProxyAuth) { onChange(p.copy(plProxyAuth = it)) }
            if (p.plProxyAuth) {
                OutlinedTextField(p.plProxyUser, { onChange(p.copy(plProxyUser = it)) }, label = { Text("Proxy Username") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                SecretField("Proxy Password", p.plProxyPass, { onChange(p.copy(plProxyPass = it)) })
            }
            FallbackField(p, working, onChange)
        }
        SshCredentialFields(p, onChange)
    }
}

@Composable
private fun UdpgwFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    NumberComboField("UDPGW Port", p.plUdpgwPort,
        listOf(Opt("7300", "7300", "badvpn-udpgw — مكالمات وألعاب"), Opt("0", "Off", "الطريقة القديمة لنقل UDP")),
        { onChange(p.copy(plUdpgwPort = it)) }, min = 0)
    if (p.plUdpgwPort > 0) {
        SwitchRow("UDPGW Transparent DNS", p.plUdpgwDns, "تمرير استعلامات DNS عبر UDPGW على السيرفر") {
            onChange(p.copy(plUdpgwDns = it))
        }
    }
}

@Composable
private fun SshCredentialFields(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    HorizontalDivider()
    Hint("Credentials — تُملأ تلقائياً من Server Profile، ويمكن تعديلها هنا.")
    OutlinedTextField(p.username, { onChange(p.copy(username = it.trim())) }, label = { Text("SSH Username") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    SecretField("SSH Password", p.password, { onChange(p.copy(password = it)) })
    OutlinedTextField(p.hostKeyFingerprint, { onChange(p.copy(hostKeyFingerprint = it.trim())) },
        label = { Text("Host Key (SHA256)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("يمكن جلبه تلقائياً من شاشة Server Profiles", fontSize = 11.sp) })
}

// ───────────────────────── DNSTT ─────────────────────────

@Composable
private fun DnsttSections(p: ServerProfile, creds: List<ServerCredentials>, onChange: (ServerProfile) -> Unit) {
    SectionCard("Connection", Icons.Filled.Lan) {
        val resolverOpts = listOf(
            Opt("UDP|auto", "Auto", "DNS الشبكة، ثم البدائل تلقائياً"),
            Opt("DoH|https://dns.google/dns-query", "Google DoH"),
            Opt("DoH|https://cloudflare-dns.com/dns-query", "Cloudflare DoH"),
            Opt("DoH|https://dns.quad9.net/dns-query", "Quad9 DoH"),
            Opt("DoT|dns.google:853", "Google DoT"),
            Opt("UDP|8.8.8.8:53", "Google UDP")
        )
        ComboField("Resolver", "${p.dnsttMode}|${p.dnsttResolver}", resolverOpts, { v ->
            val (mode, r) = if ('|' in v) v.substringBefore('|') to v.substringAfter('|') else when {
                v.startsWith("https://") -> "DoH" to v
                v.endsWith(":853") -> "DoT" to v
                else -> "UDP" to v
            }
            onChange(p.copy(dnsttMode = mode, dnsttResolver = r.trim()))
        }, hint = "إذا فشل الخادم المختار، يجرّب التطبيق البدائل تلقائياً.")
        val ns = (creds.map { it.dnsttNameserver } + creds.map { "t.${it.domain}" } + p.dnsttNameserver)
            .filter { it.isNotBlank() && it != "t." }.distinct()
        ComboField("Nameserver", p.dnsttNameserver, ns.map { Opt(it) }, { onChange(p.copy(dnsttNameserver = it.trim())) })
        Hint("DNSTT بطيء (عشرات الكيلوبايت في الثانية) ويُستخدم عند إغلاق كل الطرق الأخرى. " +
            "\"Auto\" بيبدأ بأحسن resolvers لقاها باحث الـ resolvers على الشبكة دي.")
    }
    SectionCard("Advanced", Icons.Filled.Settings, collapsible = true, initiallyExpanded = false) {
        UdpgwFields(p, onChange)
        OutlinedTextField(p.dnsttPubkey, { onChange(p.copy(dnsttPubkey = it.trim())) }, label = { Text("Public Key") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        SshCredentialFields(p, onChange)
    }
}

// ───────────────────────── GooseRelay ─────────────────────────

@Composable
private fun GooseSections(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    SectionCard("Connection", Icons.Filled.Lan) {
        OutlinedTextField(p.gooseScriptIds, { onChange(p.copy(gooseScriptIds = it)) },
            label = { Text("Deployment ID") },
            placeholder = { Text("AKfycb…") },
            supportingText = { Text("من Apps Script: Deploy → Manage deployments. لو عندك أكتر من واحد حط كل واحد في سطر") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp))
        OutlinedTextField(p.gooseKey, { onChange(p.copy(gooseKey = it.trim())) },
            label = { Text("tunnel_key") },
            supportingText = { Text("64 حرف — بيطلع في آخر goose-setup.sh على السيرفر") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        com.redteam.snitunnel.net.GooseBridge.validate(p.gooseScriptIds, p.gooseKey)?.let { Hint(it, error = true) }
        Hint("الموبايل مابيكلّمش غير Google، فبيشتغل لما Cloudflare وIP السيرفر يتقفلوا. " +
            "أبطأ من Cloudflare، وكل Deployment ليه حد يومي من Google.")
    }
    SectionCard("Advanced", Icons.Filled.Settings, collapsible = true, initiallyExpanded = false) {
        OutlinedTextField(p.gooseGoogleHost, { onChange(p.copy(gooseGoogleHost = it.trim())) },
            label = { Text("Google IP") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("الافتراضي 216.239.38.120 — غيّره لو اتقفل") })
        OutlinedTextField(p.gooseSni, { onChange(p.copy(gooseSni = it)) },
            label = { Text("SNI") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("أسماء Google مفصولة بفاصلة") })
    }
}

// ───────────────────────── Hysteria2 ─────────────────────────

@Composable
private fun HysteriaSections(p: ServerProfile, onChange: (ServerProfile) -> Unit) {
    SectionCard("Connection", Icons.Filled.Lan) {
        OutlinedTextField(p.hyServer, { onChange(p.copy(hyServer = it.trim())) },
            label = { Text("Server IP") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("IP السيرفر (بيتملا من Server Profile)") })
        OutlinedTextField(p.hyPort.toString(), { v -> v.toIntOrNull()?.let { onChange(p.copy(hyPort = it)) } },
            label = { Text("Port (UDP)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedTextField(p.hyPassword, { onChange(p.copy(hyPassword = it.trim())) },
            label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("بيطلع في آخر hy2-setup.sh على السيرفر") })
        OutlinedTextField(p.hySni, { onChange(p.copy(hySni = it.trim())) },
            label = { Text("SNI") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("الاسم اللي الشبكة بتشوفه — الافتراضي www.youtube.com") })
        OutlinedTextField(p.hyPin, { onChange(p.copy(hyPin = it.trim())) },
            label = { Text("بصمة الشهادة (pinSHA256)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("من آخر hy2-setup.sh — بتمنع أي حد يعمل نفسه سيرفرك") })
        OutlinedTextField(p.hyHop, { onChange(p.copy(hyHop = it.trim())) },
            label = { Text("تنقّل البورتات (Port Hopping)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("20000-40000") },
            supportingText = { Text("لو اتملا: البورت بيتغيّر كل 20-60 ثانية — لو بورت اتحجب الاتصال يكمّل. HOP=… من hy2-setup.sh") })
        com.redteam.snitunnel.net.HysteriaBridge.validate(p.hyServer, p.hyPassword, p.hyPin, p.hyHop)?.let { Hint(it, error = true) }
        if (p.hyPin.isBlank()) Hint("من غير بصمة الاتصال هيشتغل بس مش متحقق منه — حطها من hy2-setup.sh.", error = true)
        Hint("بيتصل بسيرفرك على UDP 443 بنفس شكل يوتيوب (QUIC). سريع جداً، وبيشتغل لما TCP للسيرفر يتحجب — " +
            "بس لو الشبكة قفلت UDP كمان مش هيعدّي، وساعتها GooseRelay أو DNSTT.")
    }
    SectionCard("Advanced", Icons.Filled.Settings, collapsible = true, initiallyExpanded = false) {
        OutlinedTextField(p.hyObfs, { onChange(p.copy(hyObfs = it.trim())) },
            label = { Text("Obfs (salamander)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("اختياري — لازم يطابق السيرفر. لما يتفعّل الـ SNI مابيبانش") })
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
    SectionCard("Connection", Icons.Filled.Lan) {
        ComboField("Address", p.vServer, addressOpts(working, p.vServer), { v -> pickAddress(v.trim()) { a -> onChange(p.copy(vServer = a)) } },
            hint = "عنوان الخادم أو عنوان Cloudflare. استخدم Scan Addresses لمعرفة العناوين التي تعمل على شبكتك.")
        if (flexible) {
            ComboField("Network", net, listOf(
                Opt("ws", "WebSocket"), Opt("tcp", "TCP"), Opt("grpc", "gRPC"),
                Opt("httpupgrade", "HTTPUpgrade"), Opt("xhttp", "XHTTP")
            ), { onChange(p.copy(vNetwork = it)) }, allowCustom = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                NumberComboField("Port", p.vPort, portOpts(), { onChange(p.copy(vPort = it)) })
            }
            Box(Modifier.weight(1f)) {
                val secOpts = buildList {
                    add(Opt("none", "None")); add(Opt("tls", "TLS"))
                    if (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN) add(Opt("reality", "Reality"))
                }
                ComboField("Security", sec, secOpts, { newSec ->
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
                "استخدم IP السيرفر مباشرة، أو اختر WebSocket / XHTTP / gRPC.", error = true)
        }
        if (!reality && (usesPath || net == "grpc")) {
            ComboField(if (net == "grpc") "Authority (optional)" else "Host", p.vHost, domainOpts(domains),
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
    SectionCard("Advanced", Icons.Filled.Settings, collapsible = true, initiallyExpanded = false) {
        val paths = listOf(Opt("/vless", "/vless"), Opt("/trojan", "/trojan"), Opt("/ss", "/ss"), Opt("/", "/"))
        if (flexible) {
            if (usesPath) ComboField("Path", p.vPath, paths, { onChange(p.copy(vPath = it.trim())) })
            if (net == "grpc") ComboField("Service Name", p.vServiceName, emptyList(), { onChange(p.copy(vServiceName = it.trim())) })
            if (net == "xhttp") ComboField("XHTTP Mode", p.vXhttpMode, listOf(
                Opt("auto", "Auto"), Opt("packet-up", "packet-up"), Opt("stream-up", "stream-up"), Opt("stream-one", "stream-one")
            ), { onChange(p.copy(vXhttpMode = it)) }, allowCustom = false)
            if (p.protocol == ProtocolType.VLESS && (tls || reality)) {
                ComboField("Flow", p.vFlow, listOf(Opt("", "None"), Opt("xtls-rprx-vision", "xtls-rprx-vision")),
                    { onChange(p.copy(vFlow = it)) }, allowCustom = false,
                    hint = "Vision يتطلب Reality أو TLS مع TCP، ويُعطّل Mux تلقائياً.")
            }
            if (p.protocol == ProtocolType.VMESS) {
                ComboField("Cipher", p.vCipher, listOf(Opt("auto", "Auto"), Opt("aes-128-gcm", "aes-128-gcm"),
                    Opt("chacha20-poly1305", "chacha20-poly1305"), Opt("none", "None")),
                    { onChange(p.copy(vCipher = it)) }, allowCustom = false)
            }
            if (tls || reality) {
                ComboField("Fingerprint", p.vFp, listOf("chrome", "firefox", "safari", "ios", "android", "edge", "random").map { Opt(it, it) },
                    { onChange(p.copy(vFp = it)) }, allowCustom = false)
            }
            if (tls) ComboField("ALPN", p.vAlpn, listOf(Opt("", "Auto"), Opt("h2", "h2"), Opt("http/1.1", "http/1.1"),
                Opt("h2,http/1.1", "h2,http/1.1")), { onChange(p.copy(vAlpn = it)) }, allowCustom = false)
        }
        when (p.protocol) {
            ProtocolType.VLESS, ProtocolType.TROJAN, ProtocolType.VMESS -> {}
            ProtocolType.SHADOWSOCKS ->
                ComboField("Path", p.vSsPath, paths, { onChange(p.copy(vSsPath = it.trim())) })
            else -> {
                ComboField("Path (VLESS)", p.vPath, paths, { onChange(p.copy(vPath = it.trim())) })
                ComboField("Path (Trojan)", p.vTrojanPath, paths, { onChange(p.copy(vTrojanPath = it.trim())) })
                ComboField("Path (Shadowsocks)", p.vSsPath, paths, { onChange(p.copy(vSsPath = it.trim())) })
            }
        }
        if (p.protocol != ProtocolType.SHADOWSOCKS) {
            SwitchRow("Mux", p.vMux, "تجميع الاتصالات في خطوط قليلة لتسريع فتح الصفحات") { onChange(p.copy(vMux = it)) }
            if (p.vSecurity.equals("tls", true))
                SwitchRow("Fragment", p.vFragment, "يقسّم أول رسالة TLS لحتت صغيرة عشان فلتر الشبكة مايقراش اسم الموقع — جرّبه لو TLS بيتقطع") { onChange(p.copy(vFragment = it)) }
                SwitchRow("Mixed-case SNI", p.vSniMixed, "يكتب اسم الموقع بحروف كبيرة وصغيرة (yT3.GgPhT.cOm) — بعض الفلاتر بتقارن الاسم حرفياً فمابتتعرفش عليه") { onChange(p.copy(vSniMixed = it)) }
        }
        FallbackField(p, working, onChange)
        HorizontalDivider()
        Hint("Credentials — تُملأ تلقائياً من Server Profile، ويمكن تعديلها هنا.")
        if (p.protocol == ProtocolType.VLESS || auto)
            SecretField("UUID (VLESS)", p.vUuid, { onChange(p.copy(vUuid = it.trim())) })
        if (p.protocol == ProtocolType.VMESS)
            SecretField("UUID (VMess)", p.vUuid, { onChange(p.copy(vUuid = it.trim())) })
        if (p.protocol == ProtocolType.TROJAN || auto)
            SecretField("Password (Trojan)", p.vPassword, { onChange(p.copy(vPassword = it.trim())) })
        if (p.protocol == ProtocolType.SHADOWSOCKS || auto)
            SecretField("Key (Shadowsocks 2022)", p.ssPassword, { onChange(p.copy(ssPassword = it.trim())) },
                hint = "على السيرفر: cat /etc/ss-ws-key.txt")
    }
    if (p.protocol == ProtocolType.SMART) {
        SectionCard("Fallback", Icons.Filled.SwapHoriz, subtitle = "عند فشل كل بروتوكولات Xray") {
            ComboField("SSH Fallback", p.smartSshId,
                listOf(Opt("", "None", "بدون بديل")) + sshServers.map { Opt(it.id, it.name, it.protocol.label) },
                { onChange(p.copy(smartSshId = it)) }, allowCustom = false,
                hint = "يُستخدم سيرفر SSH المختار تلقائياً إذا تعذّر الاتصال عبر Xray.")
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
            Icon(Icons.Filled.BookmarkAdd, null); Spacer(Modifier.width(6.dp)); Text("Save to Library")
        }
        if (dialog) {
            AlertDialog(
                onDismissRequest = { dialog = false },
                title = { Text("Save Payload") },
                text = {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                },
                confirmButton = {
                    TextButton(enabled = name.isNotBlank(), onClick = {
                        val s = AppSettings(ctx); s.savedPayloads = s.savedPayloads + (name.trim() to value)
                        onLibChanged(); dialog = false
                    }) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { dialog = false }) { Text("Cancel") } }
            )
        }
    }
}

@Composable
private fun FallbackField(p: ServerProfile, working: List<String>, onChange: (ServerProfile) -> Unit) {
    val list = AddressPool.parse(p.backupAddresses)
    HorizontalDivider()
    Text("Fallback Addresses (${list.size})", style = MaterialTheme.typography.titleSmall)
    Hint("تُجرَّب مع العنوان الأساسي في نفس الوقت، ويُستخدم أسرع عنوان يصل فعلاً إلى السيرفر.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = working.isNotEmpty(), onClick = {
            onChange(p.copy(backupAddresses = (list + working).distinct().joinToString("\n")))
        }) { Text("Add working (${working.size})") }
        OutlinedButton(enabled = list.isNotEmpty(), onClick = { onChange(p.copy(backupAddresses = "")) }) { Text("Clear") }
    }
    if (list.isNotEmpty()) {
        Text(list.joinToString("  ·  "), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            Spacer(Modifier.width(8.dp)); Text("Scanning ${ports.size} ports…")
        } else {
            Icon(Icons.Filled.SettingsEthernet, null); Spacer(Modifier.width(8.dp)); Text("Scan Ports (${ports.size})")
        }
    }
    results?.let { list ->
        val ok = list.filter { it.second.ok }
        if (ok.isEmpty()) Hint("لم ينجح أي منفذ عبر ${p.vServer}.", error = true)
        else Hint("المنافذ الناجحة عبر ${p.vServer} — اضغط لاستخدام منفذ. المنافذ غير المفتوحة على السيرفر تفشل حتى لو دعمها Cloudflare.")
        list.forEach { (port, r) ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = r.ok) { onPick(port) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(if (p.vPort == port) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked, null,
                    tint = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(10.dp))
                Text("$port", Modifier.weight(1f), color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                Text(if (r.ok) "${r.totalMs} ms" else "✗", fontSize = 12.sp,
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
    SectionCard("Quick Setup", Icons.Filled.AutoAwesome, subtitle = "ابدأ من رابط أو اختر نوع الاتصال") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                fromText(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty())
            }, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text("Paste link") }
            OutlinedButton(onClick = {
                scan.launch(com.journeyapps.barcodescanner.ScanOptions().setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                    .setBeepEnabled(false).setOrientationLocked(false))
            }, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.QrCodeScanner, null); Spacer(Modifier.width(6.dp)); Text("Scan QR") }
        }
        msg?.let { Hint(it) }
        Text("Connection type", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            Triple("Direct · Reality", "اتصال مباشر بـ IP السيرفر — يتطلب أن يكون الـ IP غير محجوب") {
                p.copy(protocol = ProtocolType.VLESS, vNetwork = "tcp", vSecurity = "reality", vPort = 443,
                    vSni = "www.microsoft.com", vFlow = "xtls-rprx-vision", vMux = false)
            },
            Triple("DNS · DNSTT", "عبر طلبات DNS — بطيء لكنه يعمل عند حجب كل شيء آخر") {
                p.copy(protocol = ProtocolType.SSH_DNSTT)
            }
        )
        presets.forEach { (title, desc, make) ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { onSet(make()); msg = "اخترت $title — راجع الحقول بالأسفل." }
                .padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Medium)
                    Text(desc, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            Spacer(Modifier.width(8.dp)); Text("Scanning $total addresses…")
        } else {
            Icon(Icons.Filled.Radar, null); Spacer(Modifier.width(8.dp)); Text("Scan Addresses ($total)")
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
                Icon(if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked, null,
                    tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(host, Modifier.weight(1f))
                Text("${r.totalMs} ms", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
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
            Spacer(Modifier.width(8.dp)); Text("Testing…")
        } else {
            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Test Server")
        }
    }
    result?.let { r ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (r.ok) "Online · ${r.totalMs} ms" else "Failed",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (r.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                r.steps.forEach { st ->
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(if (st.ok) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null, Modifier.size(16.dp),
                            tint = if (st.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(6.dp))
                        Text(st.text, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
