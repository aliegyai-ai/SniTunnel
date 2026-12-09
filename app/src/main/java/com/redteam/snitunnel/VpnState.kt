package com.redteam.snitunnel

import kotlinx.coroutines.flow.MutableStateFlow

enum class VpnStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

/** طريقة النقل: SNI مباشر، أو WebSocket ورا CDN (Cloudflare) */
enum class TransportMode { DIRECT_SNI, WEBSOCKET_CDN }

/** config بيتبعت للـ Service عن طريق Intent extras */
data class TunnelConfig(
    val serverIp: String,
    val port: Int,
    val username: String,
    val password: String,
    /** قايمة SNI بالترتيب — مستخدمة بس في وضع DIRECT_SNI */
    val sniList: List<String>,
    /** بصمة SSH host key بتاعة السيرفر — بصيغة SHA256:... */
    val hostKeyFingerprint: String,
    val transport: TransportMode = TransportMode.DIRECT_SNI,
    /** رابط الـ WebSocket، زي wss://vpn.domain.com:8443/tun — مستخدم بس في وضع WEBSOCKET_CDN */
    val wsUrl: String = ""
)

/** حالة مشتركة بين الـ Service والـ UI */
object VpnStateHolder {
    val status = MutableStateFlow(VpnStatus.DISCONNECTED)
    val message = MutableStateFlow("غير متصل")
}
