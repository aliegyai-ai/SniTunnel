package com.redteam.snitunnel.rde.store

// RDE Phase 2 — AddressStore interface
// بيوحّد AddressBook + AddressPool(data) + HuntRings(hosts/DB).
// التخزين: SQLite محلي + planprofiles/<mcc>-<mnc>.json للـMeter v2 context.

import com.redteam.snitunnel.rde.brain.NetId

interface AddressStore {

    fun candidates(net: NetId, kind: CandidateKind): List<Candidate>

    fun record(net: NetId, candidate: Candidate, outcome: Outcome)

    fun ranked(net: NetId): List<Candidate>

    fun db(): HostsDb

    fun profile(net: NetId): PlanProfile?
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
    val lastUnmetered: Long?,         // من Meter — null لو مفيش قياس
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

// PlanProfile من redesign.md §2.2
data class PlanProfile(
    val mcc: String,                      // "602"
    val mnc: String,                      // "02"
    val name: String,                     // "Vodafone EG"
    val unmeteredDomains: List<String>,   // مراجع معايرة مؤكدة
    val freeServices: List<String>,
    val verifiedAt: String,               // ISO-8601
    val notes: String?,
)

// ---- stub ----
class NotYetWiredAddressStore : AddressStore {
    override fun candidates(net: NetId, kind: CandidateKind): List<Candidate> =
        throw NotImplementedError("AddressStore.candidates: المرحلة 2 لسه مش موصّلة")
    override fun record(net: NetId, candidate: Candidate, outcome: Outcome): Unit =
        throw NotImplementedError("AddressStore.record: المرحلة 2 لسه مش موصّلة")
    override fun ranked(net: NetId): List<Candidate> =
        throw NotImplementedError("AddressStore.ranked: المرحلة 2 لسه مش موصّلة")
    override fun db(): HostsDb =
        throw NotImplementedError("AddressStore.db: المرحلة 2 لسه مش موصّلة")
    override fun profile(net: NetId): PlanProfile? =
        throw NotImplementedError("AddressStore.profile: المرحلة 2 لسه مش موصّلة")
}
