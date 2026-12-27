package com.redteam.snitunnel.rde.runner

// RDE Phase 3 — HuntRunner interface (المنفّذ الواحد)
// بيستبدل ConnectionHunter (~2300 سطر) + WifiHunter(+6 ملفات).
// شرط واحد بس: net_kind بيحدد السلوك. Wi-Fi = Meter دايماً Unknown (redesign §3.4).

import com.redteam.snitunnel.rde.brain.NetId
import com.redteam.snitunnel.rde.plan.Budget
import com.redteam.snitunnel.rde.plan.Mode

interface HuntRunner {
    fun start(ctx: RunnerCtx, serverKey: String, mode: Mode, budget: Budget)
    fun stop()
    fun state(): State
}

data class RunnerCtx(
    val net: NetId,
    val netKind: NetKind,
)

enum class NetKind { Cellular, Wifi, Other, None }

sealed class State {
    object Idle : State()
    data class Running(val mode: Mode, val progress: Int, val totalEstimate: Int?) : State()
    data class Connected(val transportId: String, val sinceMs: Long) : State()
    data class Failed(val reason: String, val lastAttemptMs: Long) : State()
}

// ---- stub ----
class NotYetWiredHuntRunner : HuntRunner {
    @Volatile private var s: State = State.Idle
    override fun start(ctx: RunnerCtx, serverKey: String, mode: Mode, budget: Budget) {
        // لا نحتفظ ببيانات الطلب أو نفتح اتصالاً إذا كان المنفذ غير متاح.
        s = State.Failed("المنفّذ الموحّد غير متاح في هذا الإصدار.", System.currentTimeMillis())
    }
    override fun stop() { s = State.Idle }
    override fun state(): State = s
}
