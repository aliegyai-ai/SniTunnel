package com.redteam.snitunnel.rde.doctor

// RDE Phase 3 — NetDoctor interface
// تشخيص الحجب قبل الجولة. بيستبدل NetworkDoctor الحالي.

import com.redteam.snitunnel.rde.runner.NetKind

interface NetDoctor {
    suspend fun diagnose(): NetReport
}

data class NetReport(
    val udp53: Boolean,
    val tcp443: Boolean,
    val icmp: Boolean,
    val captivePortal: Boolean,
    val latencySpikes: List<Spike>,
    val netKind: NetKind,
)

data class Spike(
    val target: String,
    val baselineMs: Int,
    val observedMs: Int,
    val atEpochMs: Long,
)
