package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import org.json.JSONObject
import java.util.Locale

/**
 * 2.99.60 «قِس الفرق» (problems.md #121): هل الأربعة مع بعض أسرع فعلاً من طريق واحد على الشبكة دي؟ بيتقاس من **جوه الاتصال الشغّال**:
 * مرة عبر أحسن طريق لوحده، ومرة عبر الأربعة (ومعاهم «التنزيل المتوازي» لو شغّال)، وبالدور مرتين عشان لو الشبكة اتغيّرت في النص
 * يبان على الاتنين. [one]/[all] = متوسط Mbps، و0 = مااكتملش.
 */
data class TeamGain(val one: Double, val all: Double, val ways: Int, val way: String, val at: Long, val parallel: Boolean = false) {
    enum class Say { FAIL, FASTER, SAME, SLOWER }

    val say: Say get() = when { one <= 0 || all <= 0 -> Say.FAIL; all >= one * 1.15 -> Say.FASTER; all <= one * 0.85 -> Say.SLOWER; else -> Say.SAME }

    /** الجملة اللي تحت الرقمين */
    fun text(): String = when (say) {
        Say.FAIL -> "لم يكتمل القياس. أعد المحاولة بعد قليل."
        Say.FASTER -> (all / one).let { x -> if (x >= 1.95) "معاً أسرع بنحو \u2066${"%.1f".format(Locale.US, x)}\u2069 مرة من أسرع طريق وحده." else "معاً أسرع بنحو \u2066${((x - 1) * 100).toInt()}%\u2069 من أسرع طريق وحده." }
        Say.SAME -> "لا فرق يُذكر في السرعة هنا: طريق واحد يكفي ليملأ الخط. فائدتها معاً أن الاتصال يبقى إذا ضعف أحدها."
        Say.SLOWER -> "طريق واحد أسرع الآن. أعد القياس لاحقاً، فإن تكرر ذلك فثبّت الطريق الأسرع."
    }

    companion object {
        const val RUNS = 2
        const val MS = 3_500L
        const val BYTES = 25_000_000L

        /** متوسط القراءات الناجحة. نص القراءات على الأقل لازم ينجح */
        internal fun mean(l: List<Double>): Double = l.filter { it > 0 }.let { if (it.isEmpty() || it.size * 2 < l.size) 0.0 else it.average() }

        private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("team_gain", Context.MODE_PRIVATE)

        fun load(ctx: Context, net: String): TeamGain? = runCatching {
            val o = JSONObject(sp(ctx).getString(net, null) ?: return null)
            TeamGain(o.getDouble("one"), o.getDouble("all"), o.optInt("n"), o.optString("w"), o.optLong("t"), o.optBoolean("p"))
        }.getOrNull()

        /** null = مش متصلين بالفريق دلوقتي. [step] = 0..1 */
        suspend fun run(ctx: Context, step: (Float) -> Unit): TeamGain? {
            val app = ctx.applicationContext; val net = NetworkMemory.current(app).first
            val (g, used) = TeamBridge.running?.gain(step) ?: return null
            HuntRings.spend(app, net, used)
            if (g.say != Say.FAIL) sp(app).edit().putString(net, JSONObject().put("one", g.one).put("all", g.all).put("n", g.ways).put("w", g.way).put("t", g.at).put("p", g.parallel).toString()).apply()
            AppLog.i("TEAM", "قياس الفرق: ${g.way} وحده ${"%.1f".format(Locale.US, g.one)} · ${g.ways} معاً ${"%.1f".format(Locale.US, g.all)} Mbps${if (g.parallel) " (التنزيل المتوازي)" else ""}")
            return g
        }
    }
}
