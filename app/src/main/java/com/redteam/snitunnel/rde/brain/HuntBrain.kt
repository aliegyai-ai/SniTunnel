package com.redteam.snitunnel.rde.brain

// RDE Phase 2 — HuntBrain interface (العقل الواحد)
// بيوحّد HunterBrain + HuntOdds + HunterMemory + NumberHunt.
// Thompson sampling للترتيب، 5 stages منفصلة للتعلّم (Cx, Tls, Http, Tunnel, Cost).
//
// قاعدة إلزامية (redesign.md §2.2):
//   مرحلة Cost مفصولة عن Cx/Tls/Http/Tunnel. الـarm اللي بيكسب في الاتصال
//   مش بالضرورة اللي بيكسب في التكلفة. learn بيتسجّل على Cost بعد Meter.verdict()،
//   مش على Cx.

interface HuntBrain {

    /** Thompson sampling — بيرجع الـarms مرتبة بالاحتمال الأعلى للنجاح. */
    fun rank(net: NetId, arms: List<Arm>, ctx: Ctx): List<Scored>

    /**
     * التعلّم per-stage. `ok` معناه نجاح في الـstage دي بالذات.
     * ملحوظة: Cost stage ما يتسجّلش غير بعد Meter.verdict() وفي الحالات اللي
     * redesign.md §3.6 بيحددها (BILLING_MANUAL confirmation أو موافقة صريحة).
     */
    fun learn(net: NetId, arm: Arm, stage: Stage, ok: Boolean)

    /** نص توضيحي عن حالة الـnet حسب التعلّم (للـUI/debug). */
    fun insight(net: NetId): String
}

// ---- types ----

@JvmInline value class NetId(val v: String)         // e.g. "wifi:ssid-hash" أو "cell:602-02"
@JvmInline value class Arm(val id: String)          // transport_id + endpoint_id combo

enum class Stage {
    Cx,       // TCP/QUIC connect
    Tls,      // TLS handshake
    Http,     // HTTP(/3) request/response
    Tunnel,   // VPN tunnel established + traffic flowing
    Cost,     // الحركة اتحسبت من الباقة ولا لأ (بعد Meter.verdict)
}

data class Ctx(
    val minHistoryPerArm: Int = 3,       // قبل كده Thompson بيستخدم priors
    val excludeArms: Set<Arm> = emptySet()
)

data class Scored(
    val arm: Arm,
    val score: Double,       // posterior sample 0..1
    val meanP: Double,       // posterior mean 0..1
    val pulls: Int,
)

// ---- stub ----
class NotYetWiredHuntBrain : HuntBrain {
    override fun rank(net: NetId, arms: List<Arm>, ctx: Ctx): List<Scored> =
        throw NotImplementedError("HuntBrain.rank: المرحلة 2 لسه مش موصّلة")
    override fun learn(net: NetId, arm: Arm, stage: Stage, ok: Boolean): Unit =
        throw NotImplementedError("HuntBrain.learn: المرحلة 2 لسه مش موصّلة")
    override fun insight(net: NetId): String =
        throw NotImplementedError("HuntBrain.insight: المرحلة 2 لسه مش موصّلة")
}
