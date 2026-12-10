package com.redteam.snitunnel

import kotlinx.coroutines.flow.MutableStateFlow

enum class VpnStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }
enum class TransportMode { DIRECT_SNI, WEBSOCKET_CDN, HTTP_PAYLOAD }

data class TunnelConfig(
    val serverIp: String,
    val port: Int,
    val username: String,
    val password: String,
    val sniList: List<String>,
    val hostKeyFingerprint: String,
    val transport: TransportMode = TransportMode.DIRECT_SNI,
    val wsUrl: String = "",
    val httpPayload: String = "",
    val customHost: String = "",
    val customSni: String = "",
    val customPort: Int = 80
)

object VpnStateHolder {
    val status = MutableStateFlow(VpnStatus.DISCONNECTED)
    val message = MutableStateFlow("غير متصل")
}
