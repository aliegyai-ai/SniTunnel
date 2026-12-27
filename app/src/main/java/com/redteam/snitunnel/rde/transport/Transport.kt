package com.redteam.snitunnel.rde.transport

// RDE Phase 4 — Transport trait + registry
// بيوحّد كل طرق النقل (الحالية + MASQUE الجديدة) تحت interface واحد.
// AddressStore بيحفظ Candidates اللي بتربط endpoint معيّن بـtransport_id.

import com.redteam.snitunnel.rde.store.Candidate

interface Transport {
    val id: String                       // "reality", "hysteria2", "masque", "amneziawg", ...
    val displayName: String
    val era: TransportEra

    suspend fun establish(candidate: Candidate): ActiveTransport
    suspend fun teardown(active: ActiveTransport)
}

enum class TransportEra {
    Era2026Primary,     // MASQUE
    Era2026Secondary,   // ECH-TLS, OHTTP
    Current,            // Reality, Hysteria2, AmneziaWG (شغّالين دلوقتي)
    Legacy,             // SSH, DNSTT (محتفظ بيهم كـfallback)
}

data class ActiveTransport(
    val id: String,
    val candidateId: String,
    val localSocksPort: Int?,
    val tunnelFd: Int?,
    val establishedAt: Long,
)

// ---- Registry ----
object TransportRegistry {
    private val reg = mutableMapOf<String, Transport>()
    fun register(t: Transport) { reg[t.id] = t }
    fun get(id: String): Transport? = reg[id]
    fun all(): List<Transport> = reg.values.toList()
    fun byEra(era: TransportEra): List<Transport> = reg.values.filter { it.era == era }
}
