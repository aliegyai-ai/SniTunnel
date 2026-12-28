package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.InvestigatorRules.Path
import com.redteam.snitunnel.net.InvestigatorRules.Verdict
import com.redteam.snitunnel.net.InvestigatorRules.Way
import com.redteam.snitunnel.profile.AwgShapes

/**
 * 2.99.51 — «توأم فودافون» (problems.md #101، docs/twin-design.md — علي: «موافق، نفّذ توأم فودافون في 2.99.51»).
 *
 * الجدول (assets/twin.tsv) اتعمل بمحرّكات التطبيق الحقيقية على شبكة بتقلّد الحجب (.github/scripts/twin_lab.py)، والبناء بيعيده
 * كل مرة. المحقّق بيقول نوع الحجب، والتوأم بيقول جوه النوع ده مين بيعدّي، وبيتعلّم من كل محاولة حقيقية أنهي شكل منه هو اللي هنا.
 * Kotlin صافي من غير أندرويد. **ترتيب بس، مفيش طريقة بتتلغي.** ولو المحاولات ماطابقتش أي شكل في الجدول ← ترتيب المحقّق لوحده.
 */
object Twin {
    /** شكل من أشكال الحجب. [rules] = أحكام المحقّق اللي بتوصفه، [ok] = كام مرة كل طريقة عدّت */
    class World(val id: String, val rules: Set<String>, val ok: IntArray)

    class Table(val runs: Int, val methods: List<String>, val worlds: List<World>) {
        private val at = methods.withIndex().associate { it.value to it.index }
        operator fun contains(m: String) = m in at
        /** احتمال إن الطريقة تعدّي — عمره ما يوصل 0 ولا 1، عشان محاولة واحدة ماتلغيش شكل كامل */
        fun p(w: World, m: String): Double = (w.ok[at.getValue(m)] + 0.5) / (runs + 1)
        fun without(id: String) = Table(runs, methods, worlds.filter { it.id != id })
    }

    fun parse(text: String): Table {
        var runs = 0; var methods = emptyList<String>(); val worlds = ArrayList<World>()
        for (l in text.lineSequence()) {
            val f = l.trim().split('\t')
            when (f[0]) {
                "runs" -> runs = f[1].toInt()
                "methods" -> methods = f.drop(1)
                "world" -> worlds += World(f[1], f[2].split(',').toSet(), f.drop(3).map { it.toInt() }.toIntArray())
            }
        }
        require(runs > 0 && worlds.isNotEmpty() && worlds.all { it.ok.size == methods.size }) { "twin.tsv" }
        return Table(runs, methods, worlds)
    }

    /** الطريقة بمفتاح الجدول — null = مش في التوأم (Cloudflare، منفذ بيتنقّل، SSH-TLS…) */
    fun methodOf(w: Way, v: Verdict): String? = when (w.path) {
        Path.HYSTERIA -> when {
            w.port <= 0 -> null
            w.port == v.udpPort -> if (w.obfs) "hy.obfs" else "hy"
            else -> if (w.obfs) null else "hy.alt"
        }
        Path.AWG -> {
            val small = when (w.mtu) { in 1200..1300 -> ""; AwgShapes.SMALL -> ".small"; AwgShapes.TINY -> ".tiny"; else -> null }
            val cut = when (w.cut) { 0 -> ""; 1 -> ".cut"; else -> null }
            "awg$cut$small".takeIf { w.port > 0 && w.port != v.udpPort && small != null && cut != null && it != "awg.cut.tiny" }
        }
        Path.DIRECT_TLS -> {
            val name = when { w.name.isBlank() -> null; w.name.equals(v.name, true) -> "same"; w.name.lowercase() in YtNames.YOUTUBE -> "yt"; else -> "other" }
            when {
                name == null || !w.reality || w.trick -> null
                w.port != v.tcpPort -> if (name == "same" && w.frag == null) "r.same.alt" else null
                w.frag == null -> "r.$name"
                name == "yt" -> null
                else -> "r.$name+${w.frag.ifBlank { "std" }}"
            }
        }
        Path.OTHER -> null
    }

    /** الأشكال الممكنة لحكم المحقّق — null = التوأم مايعرفش الحكم ده */
    fun belief(t: Table, v: Verdict?): Belief? {
        if (v == null || !v.usable) return null
        // صفوف الأسماء اتعملت واسم الخادم من يوتيوب
        if (v.name.lowercase() !in YtNames.YOUTUBE && v.sets.any { s -> s.any { it.startsWith("sni_") } }) return null
        val hyps = ArrayList<Pair<List<World>, Double>>()
        for (s in v.sets) {
            var combos = listOf(emptyList<World>())   // «none» = مفيش حجب = مفيش صفوف
            for (r in s - "none") {
                val ws = t.worlds.filter { r in it.rules }
                if (ws.isEmpty()) return null
                combos = combos.flatMap { c -> ws.map { c + it } }
            }
            combos.forEach { hyps += it to 1.0 / combos.size / v.sets.size }
        }
        return Belief(t, v, hyps.map { it.first }, hyps.map { it.second * (1 - OUTSIDE) }.toDoubleArray())
    }

    /** احتمال من الأول إن الحجب شكل مش في الجدول */
    private const val OUTSIDE = 0.1

    class Belief internal constructor(private val t: Table, val verdict: Verdict, private val hyps: List<List<World>>, private val w: DoubleArray) {
        private var outside = OUTSIDE
        private fun p(h: Int, m: String) = hyps[h].fold(0.98) { a, x -> a * t.p(x, m) }

        /** المحاولات الحقيقية لسه ماشية مع شكل من الجدول؟ */
        val trusted @Synchronized get() = outside < 0.5

        @Synchronized
        fun chance(way: Way): Double? {
            val m = methodOf(way, verdict)?.takeIf { it in t } ?: return null
            if (outside >= 0.5) return null
            return hyps.indices.sumOf { w[it] * p(it, m) } / w.sum()
        }

        private val counted = HashMap<String, Int>()

        /**
         * نتيجة محاولة حقيقية لـ [m] ([methodOf]): الأشكال اللي ماتوقّعتهاش بتضعف. نفس النتيجة بتتحسب مرتين بالكتير (إعادة نفس
         * الطريقة مش دليل جديد)، وفشل منفذ بديل مابيتحسبش (ممكن المنفذ مش متحوّل على الخادم أصلاً، مش محجوب).
         */
        @Synchronized
        fun see(m: String, ok: Boolean) {
            if (m !in t || (!ok && m.endsWith(".alt")) || counted.merge("$m$ok", 1, Int::plus)!! > 2) return
            for (i in w.indices) p(i, m).let { w[i] *= if (ok) it else 1 - it }
            outside *= 0.5
            val z = w.sum() + outside
            for (i in w.indices) w[i] /= z
            outside /= z
        }

        /** جوه درجة المحقّق: 0 = متوقّع يعدّي · 1 = مش متأكد · 2 = متوقّع يتحجب — واللي مش في الجدول بياخد درجة المحقّق نفسها */
        fun rank(way: Way): Int {
            val c = chance(way) ?: return InvestigatorRules.rank(verdict, way)
            return when { c >= 0.7 -> 0; c <= 0.3 -> 2; else -> 1 }
        }

        /** سطور ⓘ في كارت مستكشف المسارات والتقرير الشامل (فصحى) */
        fun text(): String {
            if (!trusted) return "التوأم: نتائج التجارب لا تطابق أي شكل في المحاكاة، فعاد مستكشف المسارات إلى ترتيب المحقّق وحده."
            val v = verdict
            val shown = listOf("Reality" to Way(Path.DIRECT_TLS, v.tcpPort, v.name),
                "Reality باسم حر" to Way(Path.DIRECT_TLS, v.tcpPort, YtNames.GOOGLE.first(), frag = "tiny2"),
                "Hysteria2" to Way(Path.HYSTERIA, v.udpPort), "AmneziaWG" to Way(Path.AWG, if (v.udpPort == 51443) 443 else 51443))
                .groupBy({ rank(it.second) }, { "\u2068${it.first}\u2069" })
            val parts = listOf(0 to "يُتوقَّع أن يعمل", 1 to "غير مؤكد", 2 to "يُتوقَّع أن يُحجب")
                .mapNotNull { (k, say) -> shown[k]?.let { "$say: ${it.joinToString("، ")}" } }
            return "التوأم (محاكاة لهذا النوع من الحجب): " + parts.joinToString(" — ") + "."
        }
    }
}
