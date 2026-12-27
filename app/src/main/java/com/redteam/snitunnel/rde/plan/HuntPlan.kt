package com.redteam.snitunnel.rde.plan

// RDE Phase 2/3 — HuntPlan interface
// بيوحّد HuntPlanner + HuntRings(selection) + RacePool + HuntMap(data).
// الـ"خطة" = ترتيب محاولات الـcandidates لجولة واحدة.

import com.redteam.snitunnel.rde.brain.NetId
import com.redteam.snitunnel.rde.store.Candidate

interface HuntPlan {
    fun round(net: NetId, mode: Mode): Plan
}

enum class Mode {
    Discover,        // دوائر البحث الأولى (ring 0 → ring N)
    Verify,          // تأكيد سريع على candidate معيّن
    Refresh,         // إعادة فحص candidates قديمة
}

data class Plan(
    val net: NetId,
    val mode: Mode,
    val attempts: List<Attempt>,
    val budget: Budget,
)

data class Attempt(
    val candidate: Candidate,
    val priority: Int,       // أصغر = أهم
    val expectedCostHint: CostHint,
)

enum class CostHint { Cheap, Medium, Heavy, Unknown }

/** redesign.md §2.2 — افتراضي: maxProbes=200، maxBytes=64 MiB */
data class Budget(
    val maxProbes: Int = 200,
    val maxBytes: Long = 64L * 1024 * 1024,
)
