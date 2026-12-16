package com.redteam.snitunnel.vpn

import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.net.AddressPool
import com.redteam.snitunnel.net.XrayOut
import com.redteam.snitunnel.net.XrayStream
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile

/**
 * تحويل إعداد السيرفر (ServerProfile) إلى إعداد اتصال (TunnelConfig).
 * مصدر واحد للاتصال الحقيقي ولـ Test Server وللتشخيص — فالنتيجة واحدة في الحالتين.
 */
object ConfigBuilder {

    /** @param lookup يجيب سيرفر محفوظ بالمعرّف (لـ SSH الاحتياطي في Auto) */
    fun build(p: ServerProfile, lookup: (String) -> ServerProfile? = { null }): TunnelConfig = when {
        p.protocol.isXray -> xray(p, lookup)
        p.protocol.isGoose -> goose(p)
        p.protocol.isHysteria -> hysteria(p)
        p.protocol.isAwg -> awg(p)
        else -> ssh(p)
    }

    /** GooseRelay: مفيش SSH ولا IP سيرفر — الموبايل بيكلّم Google بس */
    private fun goose(p: ServerProfile): TunnelConfig = TunnelConfig(
        serverIp = p.gooseGoogleHost.trim(),
        port = 443,
        username = "", password = "",
        sniList = listOf("www.google.com"),
        hostKeyFingerprint = "",
        transport = TransportMode.GOOSE,
        gooseScriptIds = p.gooseScriptIds,
        gooseKey = p.gooseKey.trim(),
        gooseGoogleHost = p.gooseGoogleHost.trim(),
        gooseSni = p.gooseSni
    )

    /** Hysteria2: QUIC على UDP — مفيش SSH، العميل بيفتح SOCKS5 (TCP+UDP) بنفسه */
    private fun hysteria(p: ServerProfile): TunnelConfig = TunnelConfig(
        serverIp = p.hyServer.trim(),
        port = p.hyPort,
        username = "", password = "",
        sniList = listOf(p.hySni.trim().ifBlank { "www.youtube.com" }),
        hostKeyFingerprint = "",
        transport = TransportMode.HYSTERIA,
        hyServer = p.hyServer.trim(),
        hyPort = p.hyPort,
        hyPassword = p.hyPassword.trim(),
        hySni = p.hySni.trim().ifBlank { "www.youtube.com" },
        hyPin = p.hyPin.trim(),
        hyObfs = p.hyObfs.trim(),
        hyHop = p.hyHop.trim()
    )

    /** AmneziaWG: WireGuard مموّه على UDP — المحرّك بيفتح SOCKS5 (TCP+UDP) بنفسه */
    private fun awg(p: ServerProfile): TunnelConfig {
        com.redteam.snitunnel.profile.AwgConf.validate(p)?.let { throw IllegalArgumentException(it) }
        val ep = p.awgEndpoint.trim()
        return TunnelConfig(
            serverIp = ep.substringBeforeLast(':'),
            port = ep.substringAfterLast(':').toIntOrNull() ?: 0,
            username = "", password = "",
            sniList = emptyList(),
            hostKeyFingerprint = "",
            transport = TransportMode.AMNEZIAWG,
            awgConf = com.redteam.snitunnel.profile.AwgConf.build(p),
            awgEndpoint = ep
        )
    }

    private fun xray(p: ServerProfile, lookup: (String) -> ServerProfile?): TunnelConfig {
        val outs = when (p.protocol) {
            ProtocolType.VLESS -> listOf(XrayOut("vless", p.vUuid,
                p.vPath.ifBlank { "/vless" }, flow = p.vFlow))
            ProtocolType.TROJAN -> listOf(XrayOut("trojan", p.vPassword,
                p.vPath.ifBlank { "/trojan" }))
            ProtocolType.VMESS -> listOf(XrayOut("vmess", p.vUuid, p.vPath.ifBlank { "/" }, cipher = p.vCipher.ifBlank { "auto" }))
            ProtocolType.SHADOWSOCKS -> listOf(XrayOut("shadowsocks", p.ssPassword, p.vSsPath.ifBlank { "/ss" }))
            else -> listOfNotNull( // Auto: كل الذي بياناته موجودة
                XrayOut("vless", p.vUuid, p.vPath.ifBlank { "/vless" }).takeIf { p.vUuid.isNotBlank() },
                XrayOut("trojan", p.vPassword, p.vTrojanPath.ifBlank { "/trojan" }).takeIf { p.vPassword.isNotBlank() },
                XrayOut("shadowsocks", p.ssPassword, p.vSsPath.ifBlank { "/ss" })
                    .takeIf { p.ssPassword.isNotBlank() && p.ssPassword.length >= 22 }
            )
        }
        val fallback = if (p.protocol == ProtocolType.SMART && p.smartSshId.isNotBlank())
            lookup(p.smartSshId)?.takeIf { it.protocol.isSshFamily }?.let { ssh(it) } else null
        // Auto وShadowsocks بيشتغلوا WebSocket بس؛ الباقي حسب اختيار المستخدم
        val network = if (p.protocol == ProtocolType.SMART || p.protocol == ProtocolType.SHADOWSOCKS) "ws"
            else p.vNetwork.ifBlank { "ws" }
        val security = if (p.protocol == ProtocolType.SMART || p.protocol == ProtocolType.SHADOWSOCKS)
            (if (p.vSecurity.equals("tls", true)) "tls" else "none") else p.vSecurity.lowercase().ifBlank { "none" }
        val stream = XrayStream(
            network = network, security = security,
            host = p.vHost.trim(), sni = p.vSni.trim(),
            serviceName = p.vServiceName.trim(), fingerprint = p.vFp.ifBlank { "chrome" },
            alpn = p.vAlpn.trim(), pbk = p.vPbk.trim(), sid = p.vSid.trim(), spx = p.vSpx.trim(),
            xhttpMode = p.vXhttpMode.ifBlank { "auto" }
        )
        return TunnelConfig(
            serverIp = "", port = 0, username = "", password = "",
            sniList = emptyList(), hostKeyFingerprint = "",
            transport = TransportMode.XRAY,
            vServer = p.vServer.trim(), vPort = p.vPort,
            vTls = security != "none",
            vHost = p.vHost.trim(), vSni = p.vSni.trim(),
            stream = stream,
            vMux = p.vMux,
            vFragment = p.vFragment,
            vSniMixed = p.vSniMixed,
            vProto = outs.joinToString("+") { it.proto },
            xrayOuts = outs,
            sshFallback = fallback,
            backupAddresses = AddressPool.parse(p.backupAddresses)
        )
    }

    private fun ssh(p: ServerProfile): TunnelConfig = TunnelConfig(
        serverIp = p.serverIp,
        port = p.port,
        username = p.username.trim(),
        password = p.password.trim(),
        sniList = p.sniList.split(",").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("www.microsoft.com") },
        hostKeyFingerprint = p.hostKeyFingerprint.trim(),
        transport = when (p.protocol) {
            ProtocolType.SSH_WS -> TransportMode.WEBSOCKET_CDN
            ProtocolType.SSH_DNSTT -> TransportMode.DNSTT
            else -> if (p.protocol.isSshFamily) TransportMode.HTTP_PAYLOAD else TransportMode.DIRECT_SNI
        },
        wsUrl = p.wsUrl,
        wsIpOverride = p.wsIpOverride,
        wsCustomDns = p.wsCustomDns,
        wsFragmentTls = p.wsFragmentTls,
        plHost = p.plHost.trim(),
        plPort = p.plPort,
        plTls = p.protocol.usesTls,
        plUseProxy = p.protocol.usesProxy,
        plUsePayload = p.protocol.usesPayload,
        udpgwPort = if (p.protocol.isSshFamily) p.plUdpgwPort.coerceIn(0, 65535) else 0,
        udpgwDns = p.protocol.isSshFamily && p.plUdpgwPort > 0 && p.plUdpgwDns,
        plSni = p.plSni.trim(),
        plTlsVersion = p.plTlsVersion,
        plPayload = p.plPayload,
        dnsttMode = p.dnsttMode,
        dnsttResolver = p.dnsttResolver.trim(),
        dnsttNameserver = p.dnsttNameserver.trim(),
        dnsttPubkey = p.dnsttPubkey.trim(),
        plProxy = if (p.protocol.usesProxy) p.plProxy.trim() else "",
        plProxyUser = if (p.plProxyAuth) p.plProxyUser.trim() else "",
        plProxyPass = if (p.plProxyAuth) p.plProxyPass.trim() else "",
        backupAddresses = if (p.protocol.usesProxy) AddressPool.parse(p.backupAddresses) else emptyList()
    )
}
