package com.redteam.snitunnel.ui.screens.lab

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.DataPlan
import com.redteam.snitunnel.LogLevel
import com.redteam.snitunnel.NetDiary
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.AddressBook
import com.redteam.snitunnel.net.CfSaver
import com.redteam.snitunnel.net.NetworkDoctor
import com.redteam.snitunnel.net.ServerFail
import com.redteam.snitunnel.net.SpeedLab
import com.redteam.snitunnel.profile.ProfileStore

/**
 * 2.99.33 (طلب علي: صفحة أدوات «مبتكرة»): قراءة حيّة صغيرة لكل أداة تتعرض على كارتها
 * في صفحة الأدوات — من غير أي اتصال بالشبكة: كله من اللي التطبيق محتفظ بيه أصلاً.
 * الطبيب بس كان مابيحفظش أرقام، فبيحفظها هنا ([saveDoctor]).
 */
object ToolPulse {
    private const val PREF = "tool_pulse"

    data class Doctor(val ok: Int, val warn: Int, val fail: Int, val at: Long) {
        val total get() = ok + warn + fail
    }

    /** آخر حدث اتصال على الشبكة الحالية */
    data class Last(val ok: Boolean, val name: String, val at: Long)

    data class Pulse(
        val netLabel: String,
        val last: Last?,
        val doctor: Doctor?,
        /** آخر سرعة: (ميغابت، عبر النفق؟، الوقت، اسم الشبكة) */
        val speed: Triple<Double, Boolean, Long>?, val speedNet: String,
        val dataToday: Long, val planPct: Int?, val planWarn: Boolean,
        /** نسبة النجاح لكل ساعة (−1 = مفيش بيانات) */
        val hours: List<Double>,
        val bookWorking: Int, val bookTotal: Int,
        val serverErr: ServerFail.Entry?,
        /** 2.99.38: آخر دخول ناجح للوحة الخادم (0 = ولا مرة) */
        val panelOkAt: Long = 0L,
        val cfOn: Boolean, val cfEngaged: Boolean,
        /** 2.99.62: إعدادات الهاتف اللي بتوقف الاتصال (صحة التطبيق)، والحكم على أرقام الشبكة */
        val healthBad: Int = 0, val camoOut: Int = 0, val number: com.redteam.snitunnel.net.CellNumber.Verdict? = null,
    )

    fun saveDoctor(ctx: Context, net: String, r: NetworkDoctor.Report) {
        val c = r.checks.filter { it.state != NetworkDoctor.State.SKIP && it.state != NetworkDoctor.State.RUNNING }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("doc_$net", listOf(
                c.count { it.state == NetworkDoctor.State.OK },
                c.count { it.state == NetworkDoctor.State.WARN },
                c.count { it.state == NetworkDoctor.State.FAIL },
                System.currentTimeMillis()).joinToString(","))
            .putString("docfull_$net", NetworkDoctor.pack(r))
            .apply()
    }

    /** آخر فحص على الشبكة دي ووقته */
    fun lastDoctor(ctx: Context, net: String): Pair<NetworkDoctor.Report, Long>? {
        val at = doctor(ctx, net)?.at ?: return null
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("docfull_$net", null)?.let(NetworkDoctor::unpack)?.let { it to at }
    }

    private fun doctor(ctx: Context, net: String): Doctor? = runCatching {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("doc_$net", null) ?: return null
        val v = p.split(',')
        Doctor(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3].toLong())
    }.getOrNull()

    /** بيتنادى على Dispatchers.IO */
    fun read(ctx: Context): Pulse {
        val (net, label) = NetworkMemory.current(ctx)
        val names = ProfileStore.get(ctx).profiles.value.associate { it.id to it.name }
        val last = NetworkMemory.stats(ctx, net).mapNotNull { (id, s) ->
            val n = names[id] ?: return@mapNotNull null
            when {
                s.lastOkAt == 0L && s.lastFailAt == 0L -> null
                s.lastOkAt >= s.lastFailAt -> Last(true, n, s.lastOkAt)
                else -> Last(false, n, s.lastFailAt)
            }
        }.maxByOrNull { it.at }
        val sp = runCatching { SpeedLab.history(ctx).firstOrNull() }.getOrNull()
        val speed = sp?.let { r ->
            r.tunnelMbps?.let { Triple(it, true, r.at) } ?: r.directMbps?.let { Triple(it, false, r.at) }
        }
        val plan = runCatching { DataPlan.status(ctx) }.getOrNull()
        val grid = runCatching { NetDiary.grid(ctx, net) }.getOrDefault(emptyMap())
        val hours = (0 until 24).map { h ->
            val ok = grid.values.sumOf { it[h].ok }; val all = grid.values.sumOf { it[h].total }
            if (all == 0) -1.0 else ok.toDouble() / all
        }
        val book = runCatching { AddressBook.ranked(ctx, net) }.getOrDefault(emptyList())
        // 2.99.38: الخطأ يفضل ظاهر بس لو مافيش نجاح للأداة نفسها بعده
        val err = ServerFail.recent(ctx).firstOrNull()?.takeIf { System.currentTimeMillis() - it.at < 86_400_000L && it.at > ServerFail.lastOk(ctx, it.tool) }
        return Pulse(
            netLabel = label, last = last, doctor = doctor(ctx, net),
            speed = speed, speedNet = sp?.net.orEmpty(),
            dataToday = runCatching { DataPlan.today(ctx) }.getOrDefault(0L), planPct = plan?.percent, planWarn = plan?.warn == true,
            hours = hours,
            bookWorking = book.count { e -> (e.on(net)?.ok ?: 0) > 0 && !e.hiddenOn(net) }, bookTotal = book.size,
            serverErr = err, panelOkAt = ServerFail.lastOk(ctx, "لوحة الخادم"),
            cfOn = runCatching { CfSaver.enabled(ctx) }.getOrDefault(false), cfEngaged = CfSaver.engaged,
            healthBad = runCatching { com.redteam.snitunnel.AppHealth.checks(ctx).count { it.st == com.redteam.snitunnel.AppHealth.St.BAD } }.getOrDefault(0),
            camoOut = runCatching { com.redteam.snitunnel.AppSettings(ctx).bypassApps(if (net.startsWith("wifi")) "wifi" else "cell").size }.getOrDefault(0),
            number = runCatching { com.redteam.snitunnel.net.CellNumber.verdict(com.redteam.snitunnel.net.CellNumber.load(ctx, com.redteam.snitunnel.net.HuntMap.cellNet(ctx))) }.getOrNull(),
        )
    }

    /** أخطاء آخر ساعة في السجل */
    fun logErrors(now: Long = System.currentTimeMillis()): Pair<Int, Int> {
        val recent = AppLog.entries.value.filter { now - it.time < 3_600_000L }
        return recent.count { it.level == LogLevel.ERROR } to recent.count { it.level == LogLevel.WARN }
    }

    /** «قبل 5 دقائق» */
    fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
        val m = ((now - at) / 60_000).coerceAtLeast(0)
        return when {
            m < 1 -> "الآن"
            // 2.99.37: مسافات ماتتكسرش — «د» كانت بتنزل لوحدها على سطر
            m < 60 -> "قبل\u00A0$m\u00A0د"
            m < 24 * 60 -> "قبل\u00A0${m / 60}\u00A0س"
            else -> "قبل\u00A0${m / 1440}\u00A0يوم"
        }
    }
}
