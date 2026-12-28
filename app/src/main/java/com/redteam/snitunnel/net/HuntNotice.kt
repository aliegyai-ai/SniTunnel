package com.redteam.snitunnel.net

import java.util.Locale

/**
 * 2.99.65 (problems.md #128): كلام إشعار البحث وهو شغّال في الخلفية، وإشعار النتيجة. حسابات صافية من غير Android، والخدمة نفسها
 * [com.redteam.snitunnel.vpn.HuntService].
 */
object HuntNotice {
    /** [bar] = 0..100، أو -1 من غير شريط · [stop] = كلام الزرار (فاضي = من غير زرار: بيحفظ وبيقفل لوحده) */
    data class Text(val title: String, val body: String, val bar: Int = -1, val stop: String = "")

    private fun mbps(x: Double) = "\u2066${String.format(Locale.US, "%.1f", x)} Mbps\u2069"
    private fun found(s: WifiHunter.State) = if (s.byAddr && s.depth != null) s.fresh else s.accepted

    fun wifi(s: WifiHunter.State): Text {
        val goal = s.depth?.goal; val n = found(s)
        val what = if (s.byAddr) "العناوين" else "الطرق"
        val top = s.rows.maxOfOrNull { it.mbps } ?: 0.0
        return Text(
            title = if (goal != null) "$what التي وُجدت: $n من $goal" else "مستكشف المسارات يبحث عن أسرع طريق",
            body = when {
                s.quitting -> "جارٍ حفظ ما وُجد…"
                s.tried == 0 -> s.status.ifBlank { "جارٍ التجهيز…" }
                else -> "جُرّب ${s.tried}" + if (top > 0) " · الأسرع ${mbps(top)}" else ""
            },
            bar = if (goal != null) (s.progress * 100).toInt().coerceIn(0, 100) else -1,
            stop = if (s.quitting) "" else if (s.accepted > 0) "يكفي، احفظ ما وُجد" else "أوقف البحث")
    }

    fun cell(s: ConnectionHunter.State, now: Long): Text = Text(
        title = if (s.found.isEmpty()) "مستكشف المسارات يبحث عن طرق جديدة" else "طرق جديدة وُجدت: ${s.found.size}",
        body = when {
            s.waitUntil > now -> "الجولة التالية بعد ${maxOf(1, (s.waitUntil - now + 59_999) / 60_000)} دقيقة"
            s.ring.isNotBlank() -> "${s.ring} · جُرّب ${s.tried}"
            else -> s.status.ifBlank { "جارٍ التجهيز…" }
        },
        stop = "أوقف البحث")

    /** null = مفيش داعي لإشعار: وقّفه بإيده ومالقاش حاجة */
    fun wifiDone(s: WifiHunter.State): Text? {
        if (s.error != null) return Text("توقّف البحث", s.error)
        if (s.at == 0L) return null
        val n = if (s.byAddr) s.fresher.size else s.accepted
        val best = s.rows.maxOfOrNull { it.mbps } ?: 0.0
        return if (n > 0) Text(if (s.byAddr) "انتهى البحث: ${HuntMap.addresses(n)}" else "انتهى البحث. طرق وُجدت: $n", "الأسرع ${mbps(best)}. اضغط لترى النتيجة.")
            else Text("انتهى البحث", listOf(WifiHunter.headline(s), WifiHunter.note(s)).filter { it.isNotBlank() }.joinToString(" "))
    }

    /** اتصل؟ إشعار الاتصال نفسه بيقول كفاية */
    fun cellDone(s: ConnectionHunter.State, connected: Boolean): Text? = when {
        s.error != null -> Text("توقّف البحث", s.error)
        s.status == ConnectionHunter.STOPPED || connected && s.found.isEmpty() -> null
        else -> Text(if (s.found.isEmpty()) "انتهى البحث" else "انتهى البحث. طرق جديدة وُجدت: ${s.found.size}", s.status)
    }
}
