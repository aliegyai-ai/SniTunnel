package com.redteam.snitunnel.rde.server

// RDE Phase 4 — ServerProbe interface
// قياس خفيف من السيرفر عبر SSH. بديل لـnmap/nuclei (redesign §4).
// المسح الثقيل من مصر، مش من VPS بره — تسامح المشغّل خاصية شبكته.

interface ServerProbe {
    suspend fun connectScan(host: String, ports: List<Int>): List<Port>
    suspend fun measure(serverKey: String, what: What): ServerReport
}

data class Port(val port: Int, val open: Boolean, val latencyMs: Int?)

enum class What {
    SystemHealth,
    PortsListening,
    ServiceStatus,       // xray/hysteria/awg systemd units
    RecentErrors,
}

data class ServerReport(
    val what: What,
    val timestamp: Long,
    val summary: String,
    val raw: Map<String, String>,
)
