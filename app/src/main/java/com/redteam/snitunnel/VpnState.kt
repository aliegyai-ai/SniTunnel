package com.redteam.snitunnel

import kotlinx.coroutines.flow.MutableStateFlow

enum class VpnStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

/** config بيتبعت للـ Service عن طريق Intent extras */
data class TunnelConfig(
    val serverIp: String,
    val port: Int,
    val username: String,
    val password: String,
    /** قايمة SNI بالترتيب — التطبيق بيجرّب واحد ورا التاني لحد ما واحد ينجح */
    val sniList: List<String>,
    /** بصمة SSH host key بتاعة السيرفر — بصيغة SHA256:... */
    val hostKeyFingerprint: String
)

/** حالة مشتركة بين الـ Service والـ UI */
object VpnStateHolder {
    val status = MutableStateFlow(VpnStatus.DISCONNECTED)
    val message = MutableStateFlow("غير متصل")
}
