package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.SshVpnService
import kotlinx.coroutines.delay

/** قرار [HuntLink] لوحده (من غير أندرويد، عشان يتجرّب): نتصل بمين، وإمتى نتنقل، وإمتى نسيب المستخدم في حاله */
internal class LinkPlan {
    enum class Do { NONE, CONNECT, DISCONNECT }

    private val ready = LinkedHashSet<String>()
    var mine: String? = null; private set
    var off = false; private set
    private var moving = false; private var seenUp = false; private var badSince = 0L

    fun offer(k: String, st: VpnStatus): Do { if (off) return Do.NONE; ready += k; return if (mine == null) next(st) else Do.NONE }

    /** فشلت في التأكيد: مانتنقلش لها. لو احنا عليها ولسه متصلين مابنقطعش — [watch] بيتنقل لما تقع فعلاً */
    fun drop(k: String) { ready -= k }

    fun giveUp() { off = true }

    private fun next(st: VpnStatus): Do {
        mine = ready.firstOrNull { it != mine }
        badSince = 0; seenUp = false; moving = false
        return when {
            mine == null -> Do.NONE
            // الخدمة بتتجاهل طلب اتصال وهي شغّالة أو بتحاول ← نقفل الأول، ونتصل أول ما تقفل
            st == VpnStatus.CONNECTED || st == VpnStatus.CONNECTING -> { moving = true; Do.DISCONNECT }
            else -> Do.CONNECT
        }
    }

    /** كل ثانية تقريباً */
    fun watch(st: VpnStatus, now: Long): Do {
        if (off || mine == null) return Do.NONE
        val up = st == VpnStatus.CONNECTED
        if (moving) { if (up || st == VpnStatus.CONNECTING) return Do.NONE; moving = false; badSince = now; return Do.CONNECT }
        if (up) { badSince = 0; seenUp = true; return Do.NONE }
        if (badSince == 0L) badSince = now
        // كان متصل وقفل من غير خطأ (أو ماردّش على طلبنا أصلاً) = المستخدم فصل بإيده
        if (st == VpnStatus.DISCONNECTED) { if (seenUp || now - badSince > 5000) off = true; return Do.NONE }
        if (now - badSince <= if (st == VpnStatus.ERROR) 2000 else LOST_MS) return Do.NONE
        ready -= mine!!; mine = null
        return next(st)
    }

    /** الخدمة نفسها بتعيد المحاولة وبتبدّل قبلها */
    private companion object { const val LOST_MS = 20_000L }
}

/**
 * 2.99.52: الاستكشاف اللي بدأ من **زر الاتصال** — المستخدم عاوز يتصل، مش عاوز قايمة: بيتوصّل على أول طريقة ردّت، ومستكشف المسارات بيكمّل التأكيد
 * والبحث وهو متصل. لو الطريقة وقعت بيتنقل للي بعدها ([LinkPlan]). الاستكشاف اليدوي من كارت مستكشف المسارات مابيعدّيش من هنا (مابيتصلش لوحده).
 */
internal class HuntLink(private val app: Context, private val netKey: () -> String) {
    private val plan = LinkPlan()
    /** بصمة الطريقة ← الشبكة اللي ردّت عليها والإعداد نفسه: مانعتمدش إنها اتحفظت، ومانتصلش بطريقة شبكة سبناها */
    private val ways = java.util.concurrent.ConcurrentHashMap<String, Pair<String, ServerProfile>>()
    private val st get() = VpnStateHolder.status.value

    /** الاتصال الحالي احنا اللي فتحناه */
    val active get() = plan.mine != null && !plan.off
    /** لسه بيوصّل لوحده (المستخدم مافصلش، وفيه إذن) */
    val willing get() = !plan.off
    private fun holds(p: ServerProfile) = active && plan.mine == ComboLife.sig(p)

    /** 2.99.54 (#110): المستخدم مثبّت طريقة ← مستكشف المسارات يدوّر ويحفظ بس، ومايوصّلش بغيرها */
    private fun pinned() = (ProfileStore.get(app).pinnedId.value != null).also { if (it) plan.giveUp() }

    @Synchronized fun offer(p: ServerProfile) { if (pinned()) return; val k = ComboLife.sig(p); ways[k] = netKey() to p; act(plan.offer(k, st)) }
    @Synchronized fun drop(p: ServerProfile) = plan.drop(ComboLife.sig(p))
    @Synchronized fun watch() {
        if (pinned()) return
        val net = netKey()
        if (net != "none") ways.entries.filter { it.value.first != net && it.key != plan.mine }.forEach { plan.drop(it.key); ways.remove(it.key) }
        act(plan.watch(st, System.currentTimeMillis()))
    }

    private fun act(d: LinkPlan.Do) {
        if (d == LinkPlan.Do.NONE) return
        runCatching {
            val i = Intent(app, SshVpnService::class.java)
            if (d == LinkPlan.Do.DISCONNECT) { app.startService(i.setAction(SshVpnService.ACTION_DISCONNECT)); return }
            if (VpnService.prepare(app) != null) throw IllegalStateException("لا يوجد إذن VPN — الطريقة محفوظة، والاتصال بها من التطبيق")
            val p = ProfileStore.get(app).get(TriedMethods.prepare(app, ways.getValue(plan.mine!!).second))!!
            AppLog.i("Hunter", "يتصل الآن بأول طريقة ردّت: ${ComboLife.routeLabel(p)} — والتأكيد مستمر")
            i.setAction(SshVpnService.ACTION_CONNECT).putExtra("profileJson", p.toJson().toString()).putExtra(SshVpnService.EXTRA_BY, SshVpnService.BY_HUNTER)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) app.startForegroundService(i) else app.startService(i)
        }.onFailure { plan.giveUp(); AppLog.w("Hunter", "تعذّر الاتصال التلقائي — مستكشف المسارات يكمل البحث", it) }
    }

    /**
     * AmneziaWG بنفس مفتاح الاتصال الحالي ماينفعش تتأكد بمحرّك تاني (بيخطفوا الاتصال من بعض) — فالاتصال نفسه هو التأكيد:
     * يفضل متصل [sec] ثانية وبيانات بتوصل. null = الاتصال مش عليها.
     */
    suspend fun hold(p: ServerProfile, sec: Int): Boolean? {
        if (!holds(p)) return null
        val t0 = System.currentTimeMillis(); val s0 = VpnStateHolder.stats.value; var up = 0; var rx = 0L; var other = 0
        while (up < sec) {
            delay(1000)
            if (!holds(p)) return if (plan.off) null else false
            // الخدمة ممكن تكون وصّلت ببديل من نوع تاني ← ثباته مش تأكيد للطريقة دي
            if (st == VpnStatus.CONNECTED && !VpnStateHolder.message.value.contains("AmneziaWG")) { if (++other > 5) return null; continue }
            if (st == VpnStatus.CONNECTED) { up++; rx = maxOf(rx, VpnStateHolder.stats.value.rxBytes) } else if (System.currentTimeMillis() - t0 > (sec + 40) * 1000L) return false
        }
        return rx > 0 && VpnStateHolder.stats.value.reconnects <= s0.reconnects + 1
    }
}
