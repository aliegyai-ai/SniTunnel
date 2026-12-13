package com.redteam.snitunnel.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.redteam.snitunnel.net.TestResult
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow

/** شكل موحّد لكل بروتوكول: مجموعة، أيقونة، لون، اسم مختصر */
data class ProtoStyle(val group: String, val short: String, val icon: ImageVector, val color: Color)

val GROUP_ORDER = listOf("Xray", "SSH", "DNS", "Other", "Legacy")

fun ProtocolType.style(): ProtoStyle = when {
    this == ProtocolType.VLESS -> ProtoStyle("Xray", "VLESS", Icons.Filled.Bolt, Color(0xFF60A5FA))
    this == ProtocolType.VMESS -> ProtoStyle("Xray", "VMess", Icons.Filled.Hub, Color(0xFF34D399))
    this == ProtocolType.VMESS -> ProtoStyle("Xray", "VMess", Icons.Filled.Hub, Color(0xFF34D399))
    this == ProtocolType.TROJAN -> ProtoStyle("Xray", "Trojan", Icons.Filled.Shield, Color(0xFFF472B6))
    this == ProtocolType.SMART -> ProtoStyle("Xray", "Auto", Icons.Filled.AutoAwesome, Color(0xFFA78BFA))
    sshMode != null -> ProtoStyle("SSH", "SSH", Icons.Filled.Terminal, Color(0xFF4ADE80))
    this == ProtocolType.SSH_DNSTT -> ProtoStyle("DNS", "DNSTT", Icons.Filled.Public, Color(0xFFFBBF24))
    this == ProtocolType.HYSTERIA2 -> ProtoStyle("Other", "Hysteria2", Icons.Filled.Speed, Color(0xFFFB923C))
    this == ProtocolType.AMNEZIAWG -> ProtoStyle("Other", "AmneziaWG", Icons.Filled.VpnLock, Color(0xFFE879F9))
    this == ProtocolType.GOOSE -> ProtoStyle("Other", "GooseRelay", Icons.Filled.Cloud, Color(0xFF93C5FD))
    this == ProtocolType.SHADOWSOCKS -> ProtoStyle("Xray", "Shadowsocks", Icons.Filled.Lock, Color(0xFF22D3EE))
    else -> ProtoStyle("Legacy", label.substringBefore(' '), Icons.Filled.History, Color(0xFF9CA3AF))
}

/** العنوان الذي يظهر تحت اسم السيرفر */
fun ServerProfile.displayAddress(): String = when {
    protocol.isXray -> "${vServer}:${vPort}"
    protocol.isDnstt -> dnsttNameserver
    protocol.isHysteria -> "$hyServer:$hyPort · ${hySni}"
    protocol.isAwg -> awgEndpoint + when (awgI1Mode) {
        com.redteam.snitunnel.profile.AwgPresets.YOUTUBE -> " · YouTube"
        com.redteam.snitunnel.profile.AwgPresets.VODAFONE -> " · Vodafone"
        com.redteam.snitunnel.profile.AwgPresets.SNI -> " · $awgI1Sni"
        else -> ""
    }
    protocol.usesProxy -> plProxy.ifBlank { "$plHost:$plPort" }
    protocol.sshMode != null -> "$plHost:$plPort"
    protocol == ProtocolType.SSH_WS -> wsUrl
    else -> "$serverIp:$port"
}

/** آخر نتائج الاختبار — تبقى أثناء التنقل بين الشاشات */
object TestCache {
    val results = MutableStateFlow<Map<String, TestResult>>(emptyMap())
    fun put(id: String, r: TestResult) { results.value = results.value + (id to r) }
}
