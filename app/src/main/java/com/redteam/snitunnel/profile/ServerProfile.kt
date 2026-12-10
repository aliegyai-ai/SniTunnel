package com.redteam.snitunnel.profile

import org.json.JSONObject
import java.util.UUID

/** أنواع البروتوكولات المدعومة. SHADOWSOCKS وVLESS وVMESS لسه قيد التفعيل (المرحلة ٢/٣). */
enum class ProtocolType(val label: String, val implemented: Boolean) {
    SSH_SNI("SSH مباشر (SNI)", true),
    SSH_WS("SSH عبر WebSocket (CDN)", true),
    SSH_PAYLOAD("SSH + Payload (زي NPV / HTTP Custom)", true),
    SHADOWSOCKS("Shadowsocks", true),
    VLESS("VLESS", false),
    VMESS("VMess", false);

    companion object {
        fun from(name: String): ProtocolType = values().firstOrNull { it.name == name } ?: SSH_SNI
    }
}

/**
 * بروفايل سيرفر واحد محفوظ. كل الحقول نص عادي (مفيش حقل مستخدم في بروتوكول
 * بيتسجّل أو يتبعت في السجل إلا بعد ما يتقطع أو يتعرّف).
 */
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "سيرفر جديد",
    val protocol: ProtocolType = ProtocolType.SSH_WS,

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

    // SSH + Payload (TCP على 80 أو TLS على 443، والسيرفر يرد 101/200)
    val plHost: String = "snitunnel.site",
    val plPort: Int = 80,
    val plTls: Boolean = false,
    val plSni: String = "snitunnel.site",
    val plPayload: String = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
    val plIpOverride: String = "",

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
    val vServer: String = "",
    val vPort: Int = 443,
    val vUuid: String = "",
    val vPath: String = "/",
    val vSecurity: String = "tls"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("protocol", protocol.name)
        put("serverIp", serverIp); put("port", port); put("username", username); put("password", password)
        put("sniList", sniList); put("hostKeyFingerprint", hostKeyFingerprint)
        put("wsUrl", wsUrl); put("wsIpOverride", wsIpOverride); put("wsCustomDns", wsCustomDns)
        put("wsFragmentTls", wsFragmentTls)
        put("plHost", plHost); put("plPort", plPort); put("plTls", plTls)
        put("plSni", plSni); put("plPayload", plPayload); put("plIpOverride", plIpOverride)
        put("ssServer", ssServer); put("ssPort", ssPort); put("ssSni", ssSni)
        put("ssPassword", ssPassword); put("ssMethod", ssMethod); put("ssCertRaw", ssCertRaw)
        put("vServer", vServer); put("vPort", vPort); put("vUuid", vUuid); put("vPath", vPath); put("vSecurity", vSecurity)
    }

    companion object {
        fun fromJson(o: JSONObject): ServerProfile = ServerProfile(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", "سيرفر"),
            protocol = ProtocolType.from(o.optString("protocol", ProtocolType.SSH_WS.name)),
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
            plTls = o.optBoolean("plTls", false),
            plSni = o.optString("plSni", "snitunnel.site"),
            plPayload = o.optString("plPayload", "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]"),
            plIpOverride = o.optString("plIpOverride", ""),
            ssServer = o.optString("ssServer", ""),
            ssPort = o.optInt("ssPort", 443),
            ssSni = o.optString("ssSni", "www.microsoft.com"),
            ssPassword = o.optString("ssPassword", ""),
            ssMethod = o.optString("ssMethod", "aes-256-gcm"),
            ssCertRaw = o.optString("ssCertRaw", ""),
            vServer = o.optString("vServer", ""),
            vPort = o.optInt("vPort", 443),
            vUuid = o.optString("vUuid", ""),
            vPath = o.optString("vPath", "/"),
            vSecurity = o.optString("vSecurity", "tls")
        )
    }
}
