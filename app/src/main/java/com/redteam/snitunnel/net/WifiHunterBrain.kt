package com.redteam.snitunnel.net

import java.util.Random

/**
 * 2.99.56 «ليه الطريق ده بطيء؟» — عقل البحث العميق في مستكشف الواي فاي. منطق صافي (من غير أندرويد).
 *
 * كل طريق = كام **سبب** ممكن يبطّئه: البروتوكول، والاسم، والمنفذ، ونوع/عنوان Cloudflare. الطريق بيعدّي بس لو كل أسبابه سليمة، فكل
 * قياس بيعلّمنا عن الطرق اللي لسه ماتقاستش:
 *  - طريق عدّى = كل أسبابه **بريئة** (الاسم ده والمنفذ ده سليمين هنا).
 *  - طريق وقع = الذنب بيتقسم على أسبابه اللي لسه ماثبتتش براءتها. فلو الاسم سليم من قياس تاني، الذنب كله على المنفذ.
 * فبدل ما نلف على مئات التركيبات بالدور، بنروح للي فرصته أعلى، مع تفضيل اللي **مختلف** عن اللي لقيناه (احتياطي بنفس المنفذ
 * ونفس الاسم بيقع مع صاحبه في نفس اللحظة).
 */
class WifiHunterBrain(pool: List<WifiWay>, seed: Long = 7) {
    private class Cause { var good = 0.0; var bad = 0.0 }

    private val causes = HashMap<String, Cause>()
    private val left = LinkedHashMap<String, WifiWay>().also { m -> pool.forEach { m[it.id] = it } }
    private val rnd = Random(seed)
    val size get() = left.size

    companion object {
        /** البروتوكول كله واقع = خسارة كبيرة، فبنشك فيه أسرع من اسم أو منفذ واحد */
        private const val PRIOR_GOOD = 2.0
        private const val PRIOR_BAD = 1.0

        fun causesOf(w: WifiWay): List<String> = when (w.family) {
            // الشبكة بتشوف نفس اسم الموقع في أول حزمة QUIC من الاتنين
            WifiHunterPlan.HY -> listOf("f|${w.family}", "udp|${w.site}", "up|${w.port}")
            WifiHunterPlan.AWG -> listOf("f|${w.family}", "udp|${w.site}")
            WifiHunterPlan.CF -> listOf("f|${w.family}", "k|${w.id.split('|').getOrElse(1) { "" }}", "ip|${w.site}", "cp|${w.port}")
            else -> listOf("f|${w.family}", "tcp|${w.site}", "tp|${w.port}")
        }
    }

    private fun ok(c: String): Double = causes[c].let { x -> (PRIOR_GOOD + (x?.good ?: 0.0)) / (PRIOR_GOOD + PRIOR_BAD + (x?.good ?: 0.0) + (x?.bad ?: 0.0)) }

    /** فرصة الطريق يعدّي، من كل اللي اتقاس لحد دلوقتي */
    fun chance(w: WifiWay): Double = causesOf(w).fold(1.0) { p, c -> p * ok(c) }

    /** [weight] = قد إيه القياس ده موثوق (عيّنة صغيرة = أقل من 1) */
    fun learn(w: WifiWay, pass: Boolean, weight: Double = 1.0) {
        left.remove(w.id)
        val l = causesOf(w)
        if (pass) { l.forEach { causes.getOrPut(it) { Cause() }.good += 2 * weight }; return }
        // الشك = احتمال إن السبب ده هو اللي واقع. اللي ثبتت براءته بياخد حتة صغيرة
        val doubt = l.map { (1 - ok(it)).let { d -> if ((causes[it]?.good ?: 0.0) > 0) d * 0.25 else d } }
        val sum = doubt.sum()
        l.forEachIndexed { i, c -> causes.getOrPut(c) { Cause() }.bad += weight * PENALTY * doubt[i] / sum }
    }

    /** قياسه ماتحسبش (الخط نفسه كان واقع): يرجع للقايمة */
    fun putBack(w: WifiWay) { left[w.id] = w }

    /** عناوين جديدة وصلت في نص البحث */
    fun add(l: List<WifiWay>) = l.forEach { left[it.id] = it }

    /**
     * أحسن [n] يتجرّبوا دلوقتي. [have] = اللي اتقبلوا (عشان الجديد يكون مختلف عنهم). 2.99.63: [one] = الطريق ده تبع أنهي عنوان — كل عنوان
     * بيطلع مرة واحدة في الدفعة (null = كل طريق لوحده)، و[skip] = عناوين مش محتاجينها، و[pref] = تفضيل النوع الأسرع (0..1)
     */
    fun next(n: Int, have: List<WifiWay>, one: ((WifiWay) -> String)? = null, skip: Set<String> = emptySet(), pref: (WifiWay) -> Double = { 1.0 }): List<WifiWay> {
        val out = ArrayList<WifiWay>()
        val seen = HashMap<String, Int>()
        fun count(w: WifiWay) = causesOf(w).forEach { seen.merge(it, 1, Int::plus) }
        have.forEach(::count)
        val scored = left.values.filter { one == null || one(it) !in skip }.map { it to chance(it) * pref(it) * (0.92 + 0.16 * rnd.nextDouble()) }
        val rest = scored.toMutableList()
        while (out.size < n && rest.isNotEmpty()) {
            val i = rest.indices.maxByOrNull { k ->
                val (w, p) = rest[k]
                // كل سبب جديد بيزوّد قيمة الطريق، واللي اتكرر كتير قيمته أقل
                p * causesOf(w).fold(1.0) { v, c -> v * (1 + 0.5 / (1 + (seen[c] ?: 0))) }
            }!!
            val w = rest.removeAt(i).first
            out += w; count(w)
            if (one != null) one(w).let { u -> rest.removeAll { one(it.first) == u } }
        }
        out.forEach { left.remove(it.id) }
        return out
    }
}

/** فشل واحد بيوزن كام «سبب وحش» — أكبر من 1 عشان منفذ مخنوق يتساب بعد 3–4 قياسات مش 10 */
private const val PENALTY = 3.0
