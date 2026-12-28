package com.redteam.snitunnel.profile

import org.json.JSONObject
import java.util.UUID

/** أنواع البروتوكولات المدعومة. */
enum class ProtocolType(
    val label: String,
    val implemented: Boolean,
    /** عيلة SSH بتاعة NPV: (Proxy؟ Payload؟ TLS؟) — null للبروتوكولات التانية */
    val sshMode: Triple<Boolean, Boolean, Boolean>? = null
) {
    SSH_DIRECT("SSH-Direct", true, Triple(false, false, false)),
    SSH_PROXY("SSH-Proxy", true, Triple(true, false, false)),
    SSH_PAYLOAD_DIRECT("SSH-Payload", true, Triple(false, true, false)),
    SSH_PAYLOAD("SSH-Proxy-Payload", true, Triple(true, true, false)),
    SSH_TLS("SSH-TLS", true, Triple(false, false, true)),
    SSH_TLS_PROXY("SSH-TLS-Proxy", true, Triple(true, false, true)),
    SSH_TLS_PAYLOAD("SSH-TLS-Payload", true, Triple(false, true, true)),
    SSH_TLS_PROXY_PAYLOAD("SSH-TLS-Proxy-Payload", true, Triple(true, true, true)),
    // 2.99.74: DNSTT رجع — الملاذ الأخير (نفق SSH جوه استعلامات DNS على منفذ 53). برنامجه اترجّع للبناء بأحدث Go (الـ 24 ثغرة القديمة اتصفّت).
    // 2.99.90 (#170): DNSTT اتشال تاني (علي: «عاوز التطبيق أخف») — الإعداد فاضل عشان الطرق القديمة والنسخ الاحتياطية تتقري
    SSH_DNSTT("SSH-DNSTT", false),
    SSH_SNI("SSH-SNI (Legacy)", true),
    SSH_WS("SSH over WebSocket (Legacy)", true),
    SHADOWSOCKS("Shadowsocks 2022", true),
    VLESS("VLESS", true),
    TROJAN("Trojan", true),
    SMART("Auto (VLESS → Trojan → SSH)", true),
    VMESS("VMess", true),
    /** GooseRelay: الترافيك بيعدّي عبر Google Apps Script — مابيكلّمش غير Google */
    // 2.97 (علي: «شيله»): GooseRelay اتشال (3.2 ميجا) — الإعداد فاضل عشان الطرق القديمة والنسخ الاحتياطية تتقري
    GOOSE("GooseRelay (Google)", false),
    /** Hysteria2: QUIC على UDP 443 بنفس شكل يوتيوب — سريع وبيعدّي لما TCP للسيرفر يتحجب */
    HYSTERIA2("Hysteria2 (QUIC)", true),
    /** AmneziaWG: WireGuard مموّه (حزم عشوائية + حزمة QUIC مزيفة في الأول) على UDP */
    AMNEZIAWG("AmneziaWG", true),
    /** 2.99.90 (#170): Tor اتشال (علي: «عاوز التطبيق أخف») — الإعداد فاضل عشان الطرق القديمة تتقري */
    TOR("Tor Snowflake", false);

    /** أوضاع SSH بتاعة NPV (الـ 8) — بتستخدم UDPGW ونفس شاشة الخانات */
    val isSshFamily get() = sshMode != null
    val isDnstt get() = this == SSH_DNSTT
    val isGoose get() = this == GOOSE
    val isHysteria get() = this == HYSTERIA2
    val isAwg get() = this == AMNEZIAWG
    val isTor get() = this == TOR
    /** البروتوكولات اللي بتشتغل بمحرّك Xray (VLESS/VMess/Trojan/Shadowsocks) */
    val isXray get() = this == VLESS || this == TROJAN || this == SMART || this == SHADOWSOCKS || this == VMESS
    val usesProxy get() = sshMode?.first == true
    val usesPayload get() = sshMode?.second == true
    val usesTls get() = sshMode?.third == true

    companion object {
        fun from(name: String): ProtocolType = values().firstOrNull { it.name == name } ?: SSH_PAYLOAD
    }
}

/**
 * بروفايل سيرفر واحد محفوظ. كل الحقول نص عادي (مفيش حقل مستخدم في بروتوكول
 * بيتسجّل أو يتبعت في السجل إلا بعد ما يتقطع أو يتعرّف).
 */
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "خادم جديد",
    val protocol: ProtocolType = ProtocolType.SSH_PAYLOAD,

    // SSH (مباشر وWebSocket)
    val serverIp: String = "",
    val port: Int = 443,
    val username: String = "root",
    val password: String = "",
    val sniList: String = "www.microsoft.com",
    val hostKeyFingerprint: String = "",
    val wsUrl: String = "",
    val wsIpOverride: String = "",
    val wsCustomDns: String = "",
    val wsFragmentTls: Boolean = false,

    // SSH-Proxy-Payload / SSH-TLS-Payload (زي NPV Tunnel)
    val plHost: String = "snitunnel.site",
    val plPort: Int = 80,
    val plUdpgwPort: Int = 7300,
    val plUdpgwDns: Boolean = true,
    val plProxyAuth: Boolean = false,
    val plProxyUser: String = "",
    val plProxyPass: String = "",
    /** HTTP Proxy بصيغة ip:port أو host:port — لو فاضي بنتصل بـ plHost:plPort مباشرة */
    val plProxy: String = "",
    val plPayload: String = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
    val plTlsVersion: String = "DEFAULT",
    val plSni: String = "snitunnel.site",

    // SSH-DNSTT
    val dnsttMode: String = "UDP",
    val dnsttResolver: String = "auto",
    val dnsttNameserver: String = "t.snitunnel.site",
    val dnsttPubkey: String = "",

    // GooseRelay
    /** Deployment IDs بتاعة Apps Script (AKfycb…) — سطر لكل واحد */
    val gooseScriptIds: String = "",
    /** tunnel_key (64 hex) — نفس اللي على السيرفر */
    val gooseKey: String = "",
    val gooseGoogleHost: String = "216.239.38.120",
    val gooseSni: String = "www.google.com, mail.google.com, accounts.google.com",

    // Hysteria2
    val hyServer: String = "",
    val hyPort: Int = 443,
    val hyPassword: String = "",
    val hySni: String = "www.youtube.com",
    val hyPin: String = "",
    val hyObfs: String = "",
    /** تنقّل المنافذ (مدى UDP على السيرفر) — بيطلع في آخر hy2-setup.sh */
    val hyHop: String = "",

    // AmneziaWG — نفس خانات ملف .conf بتاع تطبيق AmneziaWG
    /** host:port بتاع السيرفر (UDP) */
    val awgEndpoint: String = "",
    val awgPrivateKey: String = "",
    val awgPublicKey: String = "",
    val awgPsk: String = "",
    val awgAddress: String = "10.66.66.2/32",
    val awgDns: String = "1.1.1.1, 8.8.8.8",
    val awgMtu: Int = 1280,
    /** 2.99.52: منفذ مصدر جديد كل كام حزمة (0 = العادي) — [AwgShapes] */
    val awgCut: Int = 0,
    val awgKeepalive: Int = 25,
    /** قيم التمويه — لازم تطابق السيرفر بالظبط (فاضي = مش مستخدم) */
    val awgJc: String = "",
    val awgJmin: String = "",
    val awgJmax: String = "",
    val awgS1: String = "",
    val awgS2: String = "",
    val awgS3: String = "",
    val awgS4: String = "",
    val awgH1: String = "",
    val awgH2: String = "",
    val awgH3: String = "",
    val awgH4: String = "",
    /** حزمة التمويه الأولى I1: none | youtube | vodafone | custom */
    val awgI1Mode: String = AwgPresets.YOUTUBE,
    val awgI1Custom: String = "",
    /** اسم الموقع اللي حزمة QUIC بتتبني بيه (لما I1 = sni) */
    val awgI1Sni: String = "www.google.com",
    /** سطور إضافية للـ [Interface] (I2 … I5) زي ما هي */
    val awgExtra: String = "",

    // Shadowsocks (+ تمويه TLS عن طريق v2ray-plugin، مع SNI قابل للتغيير)
    val ssServer: String = "",
    val ssPort: Int = 443,
    val ssSni: String = "www.microsoft.com",
    val ssPassword: String = "",
    val ssMethod: String = "aes-256-gcm",
    // شهادة TLS الذاتية التوقيع بتاعة السيرفر (base64 بدون PEM headers) — لازم تتجاب
    // من زر "جيب شهادة TLS تلقائي"، وإلا v2ray-plugin هيرفض شهادة السيرفر ويفشل الاتصال فعليًا
    val ssCertRaw: String = "",

    // VLESS/VMess (مرحلة قادمة)
    val vServer: String = "www.payfort.com",
    val vPort: Int = 80,
    val vUuid: String = "",
    val vPath: String = "/vless",
    val vSecurity: String = "none",
    val vHost: String = "snitunnel.site",
    val vSni: String = "snitunnel.site",
    val vPassword: String = "",   // Trojan
    val vMux: Boolean = true,
    /** تقسيم أول رسالة TLS (ClientHello) لحتت صغيرة عشان فلتر الـ SNI مايقراش اسم الموقع */
    val vFragment: Boolean = false,
    /** حروف الـ SNI كبيرة وصغيرة مختلطة (yT3.GgPhT.cOm) — الفلتر اللي بيقارن الاسم حرفياً مابيتعرفش عليه */
    val vSniMixed: Boolean = false,
    /** 2.99.36: شكل التقسيم ("" = إعداد التقنيات العام، أو tiny/slow/split/tiny2 — [com.redteam.snitunnel.net.TlsTricks.FRAG_MODES]) */
    val vFragMode: String = "",
    /** 2.99.36: ECH — اسم الموقع الحقيقي يتشفّر (بيشتغل مع Cloudflare)، وXray بيجيب الإعداد من DoH */
    val vEch: Boolean = false,
    /** payload بيتبعت قبل اتصال Xray — نفس فكرة ssh80 (اختياري) */
    val vPayload: String = "",
    val vTrojanPath: String = "/trojan",
    val vSsPath: String = "/ss",
    /** نقل Xray: ws | tcp | grpc | httpupgrade | xhttp (SS وAuto بيشتغلوا ws بس) */
    val vNetwork: String = "ws",
    /** تأمين: none | tls | reality — موجود في vSecurity */
    val vServiceName: String = "",
    /** VLESS flow: "" أو xtls-rprx-vision */
    val vFlow: String = "",
    /** بصمة TLS/uTLS: chrome | firefox | safari | ios | android | edge | random */
    val vFp: String = "chrome",
    /** ALPN مفصولة بفاصلة — فاضي = تلقائي حسب النقل */
    val vAlpn: String = "",
    /** Reality: المفتاح العام، المعرّف القصير، spiderX */
    val vPbk: String = "",
    val vSid: String = "",
    val vSpx: String = "",
    /** XHTTP mode: auto | packet-up | stream-up | stream-one */
    val vXhttpMode: String = "auto",
    /** VMess cipher: auto | aes-128-gcm | chacha20-poly1305 | none */
    val vCipher: String = "auto",
    /** Auto: معرّف سيرفر SSH محفوظ يُستخدم لو فشل Xray */
    val smartSshId: String = "",

    /** Server Profile المرتبط (بيانات السيرفر المحفوظة) */
    val credId: String = "",

    /** عناوين احتياطية (سطر لكل عنوان) — تتجرّب بالتوازي مع العنوان الأساسي */
    val backupAddresses: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("protocol", protocol.name)
        put("serverIp", serverIp); put("port", port); put("username", username); put("password", password)
        put("sniList", sniList); put("hostKeyFingerprint", hostKeyFingerprint)
        put("wsUrl", wsUrl); put("wsIpOverride", wsIpOverride); put("wsCustomDns", wsCustomDns)
        put("wsFragmentTls", wsFragmentTls)
        put("plHost", plHost); put("plPort", plPort); put("plUdpgwPort", plUdpgwPort); put("plUdpgwDns", plUdpgwDns)
        put("plProxyAuth", plProxyAuth); put("plProxyUser", plProxyUser); put("plProxyPass", plProxyPass)
        put("plProxy", plProxy); put("plPayload", plPayload); put("plTlsVersion", plTlsVersion); put("plSni", plSni)
        put("dnsttMode", dnsttMode); put("dnsttResolver", dnsttResolver)
        put("dnsttNameserver", dnsttNameserver); put("dnsttPubkey", dnsttPubkey)
        put("gooseScriptIds", gooseScriptIds); put("gooseKey", gooseKey)
        put("gooseGoogleHost", gooseGoogleHost); put("gooseSni", gooseSni)
        put("hyServer", hyServer); put("hyPort", hyPort); put("hyPassword", hyPassword)
        put("hySni", hySni); put("hyPin", hyPin); put("hyObfs", hyObfs); put("hyHop", hyHop)
        put("awgEndpoint", awgEndpoint); put("awgPrivateKey", awgPrivateKey); put("awgPublicKey", awgPublicKey)
        put("awgPsk", awgPsk); put("awgAddress", awgAddress); put("awgDns", awgDns)
        put("awgMtu", awgMtu); put("awgCut", awgCut); put("awgKeepalive", awgKeepalive)
        put("awgJc", awgJc); put("awgJmin", awgJmin); put("awgJmax", awgJmax)
        put("awgS1", awgS1); put("awgS2", awgS2); put("awgS3", awgS3); put("awgS4", awgS4)
        put("awgH1", awgH1); put("awgH2", awgH2); put("awgH3", awgH3); put("awgH4", awgH4)
        put("awgI1Mode", awgI1Mode); put("awgI1Custom", awgI1Custom); put("awgI1Sni", awgI1Sni); put("awgExtra", awgExtra)
        put("ssServer", ssServer); put("ssPort", ssPort); put("ssSni", ssSni)
        put("ssPassword", ssPassword); put("ssMethod", ssMethod); put("ssCertRaw", ssCertRaw)
        put("vServer", vServer); put("vPort", vPort); put("vUuid", vUuid); put("vPath", vPath); put("vSecurity", vSecurity)
        put("vHost", vHost); put("vSni", vSni); put("vPassword", vPassword)
        put("vMux", vMux); put("vFragment", vFragment); put("vSniMixed", vSniMixed); put("vFragMode", vFragMode); put("vEch", vEch); put("vPayload", vPayload); put("vTrojanPath", vTrojanPath)
        put("vSsPath", vSsPath); put("smartSshId", smartSshId)
        put("vNetwork", vNetwork); put("vServiceName", vServiceName); put("vFlow", vFlow); put("vFp", vFp)
        put("vAlpn", vAlpn); put("vPbk", vPbk); put("vSid", vSid); put("vSpx", vSpx)
        put("vXhttpMode", vXhttpMode); put("vCipher", vCipher)
        put("backupAddresses", backupAddresses); put("credId", credId)
    }

    companion object {
        fun fromJson(o: JSONObject): ServerProfile = fromJsonRaw(o).migrated()

        private fun fromJsonRaw(o: JSONObject): ServerProfile = ServerProfile(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", "خادم"),
            protocol = ProtocolType.from(o.optString("protocol", ProtocolType.SSH_WS.name)).let {
                if (it == ProtocolType.SSH_PAYLOAD && o.optBoolean("plTls", false)) ProtocolType.SSH_TLS_PAYLOAD else it
            },
            serverIp = o.optString("serverIp", ""),
            port = o.optInt("port", 443),
            username = o.optString("username", "root"),
            password = o.optString("password", ""),
            sniList = o.optString("sniList", "www.microsoft.com"),
            hostKeyFingerprint = o.optString("hostKeyFingerprint", ""),
            wsUrl = o.optString("wsUrl", ""),
            wsIpOverride = o.optString("wsIpOverride", ""),
            wsCustomDns = o.optString("wsCustomDns", ""),
            wsFragmentTls = o.optBoolean("wsFragmentTls", false),
            plHost = o.optString("plHost", "snitunnel.site"),
            plPort = o.optInt("plPort", 80),
            plUdpgwPort = o.optInt("plUdpgwPort", 7300),
            plUdpgwDns = o.optBoolean("plUdpgwDns", true),
            plProxyAuth = o.optBoolean("plProxyAuth", false),
            plProxyUser = o.optString("plProxyUser", ""),
            plProxyPass = o.optString("plProxyPass", ""),
            // نسخة 2.2.0 كان فيها "IP ثابت" — بننقله لخانة HTTP Proxy عشان الإعداد القديم يفضل شغال
            plProxy = o.optString("plProxy", "").ifEmpty {
                o.optString("plIpOverride", "").takeIf { it.isNotBlank() }?.let { "${it.trim()}:${o.optInt("plPort", 80)}" } ?: ""
            },
            plPayload = o.optString("plPayload", "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]"),
            plTlsVersion = o.optString("plTlsVersion", "DEFAULT"),
            plSni = o.optString("plSni", "snitunnel.site"),
            dnsttMode = o.optString("dnsttMode", "UDP"),
            dnsttResolver = o.optString("dnsttResolver", "8.8.8.8:53"),
            dnsttNameserver = o.optString("dnsttNameserver", "t.snitunnel.site"),
            dnsttPubkey = o.optString("dnsttPubkey", ""),
            gooseScriptIds = o.optString("gooseScriptIds", ""),
            gooseKey = o.optString("gooseKey", ""),
            gooseGoogleHost = o.optString("gooseGoogleHost", "216.239.38.120"),
            gooseSni = o.optString("gooseSni", "www.google.com, mail.google.com, accounts.google.com"),
            hyServer = o.optString("hyServer", ""),
            hyPort = o.optInt("hyPort", 443),
            hyPassword = o.optString("hyPassword", ""),
            hySni = o.optString("hySni", "www.youtube.com"),
            hyPin = o.optString("hyPin", ""),
            hyObfs = o.optString("hyObfs", ""),
            hyHop = o.optString("hyHop", ""),
            awgEndpoint = o.optString("awgEndpoint", ""),
            awgPrivateKey = o.optString("awgPrivateKey", ""),
            awgPublicKey = o.optString("awgPublicKey", ""),
            awgPsk = o.optString("awgPsk", ""),
            awgAddress = o.optString("awgAddress", "10.66.66.2/32"),
            awgDns = o.optString("awgDns", "1.1.1.1, 8.8.8.8"),
            awgMtu = o.optInt("awgMtu", 1280),
            awgCut = o.optInt("awgCut", 0),
            awgKeepalive = o.optInt("awgKeepalive", 25),
            awgJc = o.optString("awgJc", ""), awgJmin = o.optString("awgJmin", ""), awgJmax = o.optString("awgJmax", ""),
            awgS1 = o.optString("awgS1", ""), awgS2 = o.optString("awgS2", ""),
            awgS3 = o.optString("awgS3", ""), awgS4 = o.optString("awgS4", ""),
            awgH1 = o.optString("awgH1", ""), awgH2 = o.optString("awgH2", ""),
            awgH3 = o.optString("awgH3", ""), awgH4 = o.optString("awgH4", ""),
            awgI1Mode = o.optString("awgI1Mode", AwgPresets.YOUTUBE),
            awgI1Custom = o.optString("awgI1Custom", ""),
            awgI1Sni = o.optString("awgI1Sni", "www.google.com"),
            awgExtra = o.optString("awgExtra", ""),
            ssServer = o.optString("ssServer", ""),
            ssPort = o.optInt("ssPort", 443),
            ssSni = o.optString("ssSni", "www.microsoft.com"),
            ssPassword = o.optString("ssPassword", ""),
            ssMethod = o.optString("ssMethod", "aes-256-gcm"),
            ssCertRaw = o.optString("ssCertRaw", ""),
            vServer = o.optString("vServer", "www.payfort.com"),
            vPort = o.optInt("vPort", 80),
            vUuid = o.optString("vUuid", ""),
            vPath = o.optString("vPath", "/vless"),
            vSecurity = o.optString("vSecurity", "none"),
            vHost = o.optString("vHost", "snitunnel.site"),
            vSni = o.optString("vSni", "snitunnel.site"),
            vPassword = o.optString("vPassword", ""),
            vMux = o.optBoolean("vMux", true),
            vFragment = o.optBoolean("vFragment", false),
            vSniMixed = o.optBoolean("vSniMixed", false),
            vFragMode = o.optString("vFragMode", ""),
            vEch = o.optBoolean("vEch", false),
            vPayload = o.optString("vPayload", ""),
            vTrojanPath = o.optString("vTrojanPath", "/trojan"),
            vSsPath = o.optString("vSsPath", "/ss"),
            vNetwork = o.optString("vNetwork", "ws"),
            vServiceName = o.optString("vServiceName", ""),
            vFlow = o.optString("vFlow", ""),
            vFp = o.optString("vFp", "chrome"),
            vAlpn = o.optString("vAlpn", ""),
            vPbk = o.optString("vPbk", ""),
            vSid = o.optString("vSid", ""),
            vSpx = o.optString("vSpx", ""),
            vXhttpMode = o.optString("vXhttpMode", "auto"),
            vCipher = o.optString("vCipher", "auto"),
            smartSshId = o.optString("smartSshId", ""),
            backupAddresses = o.optString("backupAddresses", ""),
            credId = o.optString("credId", "")
        )
    }
}

/**
 * تحويل الأنواع القديمة المحذوفة إلى ما يعادلها:
 * SSH-SNI → SSH-TLS، وSSH over WebSocket → SSH-TLS-Payload.
 */
fun ServerProfile.migrated(): ServerProfile = when (protocol) {
    ProtocolType.SSH_SNI -> copy(
        protocol = ProtocolType.SSH_TLS,
        plHost = serverIp.ifBlank { plHost }, plPort = port,
        plSni = sniList.split(",").map { it.trim() }.firstOrNull { it.isNotBlank() } ?: plSni
    )
    ProtocolType.SSH_WS -> {
        val uri = try { java.net.URI(wsUrl.replace("wss://", "https://").replace("ws://", "http://")) } catch (_: Exception) { null }
        val host = uri?.host ?: plHost
        val path = uri?.rawPath?.ifBlank { "/" } ?: "/"
        copy(
            protocol = ProtocolType.SSH_TLS_PAYLOAD,
            plHost = wsIpOverride.ifBlank { host }, plPort = if ((uri?.port ?: -1) > 0) uri!!.port else 443,
            plSni = host,
            plPayload = "GET $path HTTP/1.1[crlf]Host: $host[crlf]Upgrade: websocket[crlf][crlf]"
        )
    }
    else -> this
}
