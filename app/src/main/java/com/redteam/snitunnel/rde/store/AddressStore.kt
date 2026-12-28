package com.redteam.snitunnel.rde.store

// RDE Phase 2 — AddressStore interface
// بيوحّد AddressBook + AddressPool(data) + HuntRings(hosts/DB).
// التخزين: SQLite محلي.

import com.redteam.snitunnel.rde.brain.NetId

interface AddressStore {

    fun candidates(net: NetId, kind: CandidateKind): List<Candidate>

    fun record(net: NetId, candidate: Candidate, outcome: Outcome)

    fun ranked(net: NetId): List<Candidate>

    fun db(): HostsDb

}

// ---- types ----

enum class CandidateKind {
    CfEdge,       // Cloudflare edge IP
    Direct,       // direct to server/snitunnel.site
    UdpSni,       // SNI إلى UDP endpoint — suspect:true دايماً (#30 موثّق إنه قياس غلط)
}

data class Candidate(
    val id: String,              // stable identifier
    val transport: String,       // "reality" | "hysteria2" | "masque" | ...
    val host: String,
    val port: Int,
    val sni: String?,
    val kind: CandidateKind,
    val suspect: Boolean = false,     // UdpSni دايماً true
    val firstSeen: Long,              // epoch ms
    val lastAlive: Long,
)

data class Outcome(
    val stage: com.redteam.snitunnel.rde.brain.Stage,
    val ok: Boolean,
    val rttMs: Int?,
    val errorKind: String?,
    val timestamp: Long,
)

interface HostsDb {
    fun domains(group: String): List<String>
    fun groups(): List<String>
}

// ---- stub ----
class NotYetWiredAddressStore : AddressStore {
    override fun candidates(net: NetId, kind: CandidateKind): List<Candidate> =
        throw NotImplementedError("AddressStore.candidates: المرحلة 2 لم تُوصل بعد")
    override fun record(net: NetId, candidate: Candidate, outcome: Outcome): Unit =
        throw NotImplementedError("AddressStore.record: المرحلة 2 لم تُوصل بعد")
    override fun ranked(net: NetId): List<Candidate> =
        throw NotImplementedError("AddressStore.ranked: المرحلة 2 لم تُوصل بعد")
    override fun db(): HostsDb =
        throw NotImplementedError("AddressStore.db: المرحلة 2 لم تُوصل بعد")
}
