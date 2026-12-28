package com.redteam.snitunnel.net

/**
 * 2.99.92 — مراحل العناوين الاحتياطية (طلب علي، problems.md #172). كان الاتصال بيجرّب كل العناوين (40) في نفس اللحظة: أبطأ لما كتير منها
 * مقفول، وتقيل على الشبكة. دلوقتي على مراحل: أول [FIRST] نجحوا على الشبكة الحالية ← لحد [SECOND] ← الكل. منطق صافي (BackupPlanTest).
 */
object BackupPlan {
    const val FIRST = 3
    const val SECOND = 8
    /** حد القايمة اليدوية بعد «نظّف القائمة» */
    const val MAX_LIST = 15
    const val GOOD_FOR_MS = 12 * 3600_000L

    /** حالة عنوان واحد على الشبكة الحالية (من [CfIps]) */
    data class Info(val lastOk: Long = 0, val deadUntil: Long = 0, val ms: Long = 0, val streak: Int = 0)

    /**
     * [targets] بالترتيب (الأساسي الأول، وبعده القايمة، وبعدها عناوين الشبكة الشغّالة). المستبعد على الشبكة دي بيتشال —
     * ولو كله مستبعد بيرجع كله (يمكن الشبكة اتغيّرت). المراحل منفصلة: اللي اتجرّب في مرحلة مابيتجرّبش تاني.
     */
    fun <T> stages(targets: List<T>, ipOf: (T) -> String, info: Map<String, Info>, now: Long): List<List<T>> {
        val all = targets.distinctBy(ipOf)
        val alive = all.filter { (info[ipOf(it)]?.deadUntil ?: 0) <= now }.ifEmpty { all }
        fun good(t: T) = info[ipOf(t)]?.let { now - it.lastOk < GOOD_FOR_MS } == true
        val ranked = alive.filter(::good).sortedWith(compareByDescending<T> { info[ipOf(it)]?.lastOk ?: 0 }) +
            alive.filterNot(::good).filter { info[ipOf(it)] == null } +   // لسه ماتجرّبش هنا
            alive.filterNot(::good).filter { info[ipOf(it)] != null }      // نجح زمان
        val a = ranked.take(FIRST); val b = ranked.drop(FIRST).take(SECOND - FIRST); val c = ranked.drop(SECOND)
        return listOf(a, b, c).filter { it.isNotEmpty() }
    }

    /**
     * «نظّف القائمة»: [resolved] = كل عنوان في القايمة ← الـ IPs بتاعته (فاضي = الاسم ماتحلّش). بيشيل: المكرر (اسم كل عناوينه
     * اتشافت في عنوان قبله، زي nagwa.com وwww.nagwa.com)، واللي كل عناوينه مستبعدة على الشبكة الحالية، ويقف عند [MAX_LIST].
     * الاسم اللي ماتحلّش بيفضل (يمكن الـ DNS بتاع الشبكة دي بس).
     */
    fun tidy(list: List<String>, resolved: Map<String, List<String>>, info: Map<String, Info>, now: Long): List<String> {
        val seen = HashSet<String>(); val out = ArrayList<String>()
        for (e in list.distinct()) {
            val ips = resolved[e].orEmpty()
            if (ips.isNotEmpty() && seen.containsAll(ips)) continue
            if (ips.isNotEmpty() && ips.all { (info[it]?.deadUntil ?: 0) > now }) continue
            seen += ips; out += e
        }
        // الشغّال على الشبكة دي الأول، وبعده الباقي بنفس الترتيب
        fun best(e: String) = resolved[e].orEmpty().maxOfOrNull { ip -> info[ip]?.lastOk ?: 0 } ?: 0
        return out.sortedByDescending { if (now - best(it) < GOOD_FOR_MS) best(it) else 0 }.take(MAX_LIST)
    }
}
