package com.redteam.snitunnel.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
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
    this == ProtocolType.VLESS -> ProtoStyle("Xray", "VLESS", Icons.Outlined.Bolt, com.redteam.snitunnel.ui.theme.Tone.Blue)
    this == ProtocolType.VMESS -> ProtoStyle("Xray", "VMess", Icons.Outlined.Hub, com.redteam.snitunnel.ui.theme.Tone.Teal)
    this == ProtocolType.VMESS -> ProtoStyle("Xray", "VMess", Icons.Outlined.Hub, com.redteam.snitunnel.ui.theme.Tone.Teal)
    this == ProtocolType.TROJAN -> ProtoStyle("Xray", "Trojan", Icons.Outlined.Shield, com.redteam.snitunnel.ui.theme.Tone.Rose)
    this == ProtocolType.SMART -> ProtoStyle("Xray", "Auto", Icons.Outlined.AutoAwesome, com.redteam.snitunnel.ui.theme.Tone.Plum)
    sshMode != null -> ProtoStyle("SSH", "SSH", Icons.Outlined.Terminal, com.redteam.snitunnel.ui.theme.Tone.Green)
    this == ProtocolType.SSH_DNSTT -> ProtoStyle("DNS", "DNSTT", Icons.Outlined.Public, com.redteam.snitunnel.ui.theme.Tone.Amber)
    this == ProtocolType.HYSTERIA2 -> ProtoStyle("Other", "Hysteria2", Icons.Outlined.Speed, com.redteam.snitunnel.ui.theme.Tone.Rust)
    this == ProtocolType.AMNEZIAWG -> ProtoStyle("Other", "AmneziaWG", Icons.Outlined.VpnLock, com.redteam.snitunnel.ui.theme.Tone.Magenta)
    this == ProtocolType.TOR -> ProtoStyle("Other", "Tor", Icons.Outlined.Public, com.redteam.snitunnel.ui.theme.Tone.Plum)
    this == ProtocolType.GOOSE -> ProtoStyle("Other", "GooseRelay", Icons.Outlined.Cloud, com.redteam.snitunnel.ui.theme.Tone.Sky)
    this == ProtocolType.SHADOWSOCKS -> ProtoStyle("Xray", "Shadowsocks", Icons.Outlined.Lock, com.redteam.snitunnel.ui.theme.Tone.Sea)
    else -> ProtoStyle("Legacy", label.substringBefore(' '), Icons.Outlined.History, com.redteam.snitunnel.ui.theme.Tone.Slate)
}

/** العنوان الذي يظهر تحت اسم السيرفر */
fun ServerProfile.displayAddress(): String = when {
    protocol.isXray -> "${vServer}:${vPort}"
    protocol.isDnstt -> dnsttNameserver
    protocol.isTor -> "Snowflake"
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

/**
 * 2.99.32: الاسم اللي يظهر جنب شارة البروتوكول — بدون تكرار البروتوكول نفسه
 * («خادمي · AmneziaWG» → «خادمي»، «خادمي · VLESS · WS · CF» → «WS · CF»)، عشان مايتقصّش.
 */
fun ServerProfile.cardName(): String {
    val tag = protocol.style().short
    val parts = name.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { seg ->
        when {
            seg.equals(tag, true) -> null
            seg.startsWith("$tag ", true) -> seg.substring(tag.length).trim()
            else -> seg
        }
    }
    val mine = com.redteam.snitunnel.net.MyServer.PREFIX.removeSuffix(" · ")
    val out = if (parts.size > 1 && parts.first() == mine) parts.drop(1) else parts
    return out.joinToString(" · ").ifBlank { name }
}

/** آخر نتائج الاختبار — تبقى أثناء التنقل بين الشاشات */
object TestCache {
    val results = MutableStateFlow<Map<String, TestResult>>(emptyMap())
    fun put(id: String, r: TestResult) { results.value = results.value + (id to r) }
}
