package com.redteam.snitunnel.rde.dispatcher

// RDE Phase 5 — Multipath Dispatcher (إضافة من خطة Claude الأصلية)
// بدل failover (transport واحد في المرة)، بيشغّل K transports بالتوازي
// ويوزّع الـflows بينهم حسب weights + latency sensitivity.
//
// الـMPTCP scheduler على طبقة الـapp: كل TCP flow كامل ينزل على transport واحد
// (مش بيتقسم mid-flow). latency-sensitive (SSH/WebSocket) → أقل RTT.
//
// feature flag: multipath.enabled=false

import com.redteam.snitunnel.rde.transport.ActiveTransport

interface MultipathDispatcher {
    suspend fun addPath(active: ActiveTransport, weight: Double)
    suspend fun removePath(transportId: String)
    suspend fun assign(flow: FlowHint): String?    // transport id to route this flow on
    suspend fun reportBytes(transportId: String, bytes: Long)
    fun paths(): List<PathStatus>
}

data class FlowHint(
    val latencySensitive: Boolean,
    val expectedBytes: Long?,
    val destinationHint: String?,
)

data class PathStatus(
    val transportId: String,
    val weight: Double,
    val assignedFlows: Long,
    val bytesSent: Long,
    val rttMs: Int,
)

class MultipathCfg(
    val maxConcurrent: Int = 3,
    val weightDecayPerMinute: Double = 0.95,
    val minRttMsForLatencyPath: Int = 150,
)

// stub
class NotYetWiredMultipathDispatcher : MultipathDispatcher {
    override suspend fun addPath(active: ActiveTransport, weight: Double): Unit =
        throw NotImplementedError("Multipath: 5 لسه مش موصّلة")
    override suspend fun removePath(transportId: String): Unit =
        throw NotImplementedError("Multipath: 5 لسه مش موصّلة")
    override suspend fun assign(flow: FlowHint): String? =
        throw NotImplementedError("Multipath: 5 لسه مش موصّلة")
    override suspend fun reportBytes(transportId: String, bytes: Long): Unit =
        throw NotImplementedError("Multipath: 5 لسه مش موصّلة")
    override fun paths(): List<PathStatus> = emptyList()
}
