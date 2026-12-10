package com.redteam.snitunnel.profile

import org.json.JSONObject
import java.util.UUID

/** أنواع البروتوكولات المدعومة. SHADOWSOCKS وVLESS وVMESS لسه قيد التفعيل (المرحلة ٢/٣). */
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
    SSH_DNSTT("SSH-DNSTT", true),
    SSH_SNI("SSH-SNI (Legacy)", true),
    SSH_WS("SSH over WebSocket (Legacy)", true),
    SHADOWSOCKS("Shadowsocks 2022", true),
    VLESS("VLESS", true),
    TROJAN("Trojan", true),
    SMART("Auto (VLESS → Trojan → SSH)", true),
    VMESS("VMess", false);

    /** أوضاع SSH بتاعة NPV (الـ 8 + DNSTT) — بتستخدم UDPGW ونفس شاشة الخانات */
    val isSshFamily get() = sshMode != null || this == SSH_DNSTT
    val isDnstt get() = this == SSH_DNSTT
    /** البروتوكولات اللي بتشتغل بمحرّك Xray (VLESS/Trojan) بنفس خانات الـ WebSocket */
    val isXray get() = this == VLESS || this == TROJAN || this == SMART || this == SHADOWSOCKS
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
    val name: String = "سيرفر جديد",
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
    /** payload بيتبعت قبل اتصال Xray — نفس فكرة ssh80 (اختياري) */
    val vPayload: String = "",
    val vTrojanPath: String = "/trojan",
    val vSsPath: String = "/ss",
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
        put("ssServer", ssServer); put("ssPort", ssPort); put("ssSni", ssSni)
        put("ssPassword", ssPassword); put("ssMethod", ssMethod); put("ssCertRaw", ssCertRaw)
        put("vServer", vServer); put("vPort", vPort); put("vUuid", vUuid); put("vPath", vPath); put("vSecurity", vSecurity)
        put("vHost", vHost); put("vSni", vSni); put("vPassword", vPassword)
        put("vMux", vMux); put("vPayload", vPayload); put("vTrojanPath", vTrojanPath)
        put("vSsPath", vSsPath); put("smartSshId", smartSshId)
        put("backupAddresses", backupAddresses); put("credId", credId)
    }

    companion object {
        fun fromJson(o: JSONObject): ServerProfile = fromJsonRaw(o).migrated()

        private fun fromJsonRaw(o: JSONObject): ServerProfile = ServerProfile(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", "سيرفر"),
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
            vPayload = o.optString("vPayload", ""),
            vTrojanPath = o.optString("vTrojanPath", "/trojan"),
            vSsPath = o.optString("vSsPath", "/ss"),
            smartSshId = o.optString("smartSshId", ""),
            backupAddresses = o.optString("backupAddresses", ""),
            credId = o.optString("credId", "")
        )
    }
}

/**
 * تحويل الأنواع القديمة المحذوفة إلى ما يعادلها:
 * SSH-SNI → SSH-TLS، وSSH over WebSocket → SSH-TLS-Payload، وVMess → VLESS.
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
    ProtocolType.VMESS -> copy(protocol = ProtocolType.VLESS)
    else -> this
}
