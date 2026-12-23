package com.redteam.snitunnel.net

/**
 * 2.99.40 (problems.md #90): حسابات صافية (من غير Android) عشان تتختبر في CI:
 * ترتيب أسماء Reality بنسبة النجاح، الطرق الميتة على الشبكة، خطة الساعة (UDP مقفول في الساعة دي؟)، وتجميع الأخطاء للتقرير.
 */
object RouteMath {

    // ---------------- (2) ترتيب أسماء Reality ----------------

    /** إحصائية اسم: نجاح/فشل/فشل متتالي/متوسط الوقت/وقت آخر فشل */
    data class NameSt(val ok: Int, val fail: Int, val streak: Int, val ms: Long, val failAt: Long)

    const val SNI_FAIL_WINDOW_MS = 30 * 60_000L

    fun sniBlocked(s: NameSt, now: Long) = s.streak >= 2 && now - s.failAt < SNI_FAIL_WINDOW_MS

    /**
     * درجة الاسم: نسبة النجاح المنعّمة (ok+1)/(ok+fail+2) — اللي مااتجرّبش = 0.5 —
     * وآخر محاولة فاشلة بتقلّلها ×0.7 (مش بترميه ورا الكل زي قبل 2.99.40: كان اسم 12/3 فشل مرة واحدة بيتأخّر ورا اسم 4/18).
     */
    fun sniScore(s: NameSt): Double {
        val rate = (s.ok + 1.0) / (s.ok + s.fail + 2.0)
        return if (s.streak >= 1) rate * 0.7 else rate
    }

    /** الترتيب: الممنوع مؤقتاً (فشل مرتين ورا بعض في 30 دقيقة) في الآخر، والباقي بالدرجة، وبعدين الأسرع، وبعدين ترتيب القايمة */
    fun sniOrder(names: List<String>, st: Map<String, NameSt>, now: Long): List<String> {
        val empty = NameSt(0, 0, 0, 0, 0)
        return names.withIndex().sortedWith(compareBy<IndexedValue<String>>(
            { if (sniBlocked(st[it.value] ?: empty, now)) 1 else 0 },
            { -sniScore(st[it.value] ?: empty) },
            { (st[it.value] ?: empty).ms.takeIf { ms -> ms > 0 } ?: Long.MAX_VALUE },
            { it.index }
        )).map { it.value }
    }

    // ---------------- (4) الطرق الميتة على الشبكة ----------------

    /** الطريقة «لا تعمل هنا» كام يوم بعد آخر فشل، وبعدها بترجع تتجرّب لوحدها */
    const val DEAD_DAYS = 3
    const val DEAD_MS = DEAD_DAYS * 86_400_000L

    /** عمرها ما نجحت على الشبكة دي، وفشلت مرتين على الأقل، وآخر فشل من أقل من 3 أيام */
    fun isDead(ok: Int, fail: Int, lastFailAt: Long, now: Long) =
        ok == 0 && fail >= 2 && lastFailAt > 0 && now - lastFailAt < DEAD_MS

    /** إمتى ترجع تتجرّب */
    fun deadUntil(lastFailAt: Long) = lastFailAt + DEAD_MS

    // ---------------- (3) خطة الساعة ----------------

    /** نتيجة طريقة في الساعة دي من مفكرة الشبكة */
    data class HourCell(val id: String, val udp: Boolean, val ok: Int, val fail: Int)

    /** UDP (Hysteria2/AmneziaWG) مقفول عادةً في الساعة دي: 3 فشل على الأقل، والنجاح ≤ 20% */
    fun udpBadAtHour(cells: List<HourCell>): Boolean {
        val ok = cells.filter { it.udp }.sumOf { it.ok }
        val fail = cells.filter { it.udp }.sumOf { it.fail }
        return fail >= 3 && ok * 4 <= fail
    }

    /** أحسن طريقة TCP في الساعة دي: نجحت مرة على الأقل ونسبتها ≥ 50% — الأعلى نسبة ثم الأكتر نجاحاً */
    fun bestTcpAtHour(cells: List<HourCell>): String? =
        cells.filter { !it.udp && it.ok >= 1 && it.ok * 2 >= it.ok + it.fail }
            .maxWithOrNull(compareBy<HourCell>({ it.ok.toDouble() / (it.ok + it.fail) }, { it.ok }))?.id

    // ---------------- (5) ترتيب زرار الاتصال ----------------

    /** طريقة قدّام زرار الاتصال. [expect] = حكم المحقّق (0 يعدّي · 1 مانعرفش · 2 يتحجب)، [dead] = «لا تعمل هنا» */
    data class Try(val id: String, val expect: Int = 1, val dead: Boolean = false) {
        val late get() = if (dead) 3 else expect
    }

    /**
     * 2.99.53 (problems.md #108): المختار الأول زي ما هو، **إلا** لو «لا تعمل هنا» أو المحقّق شايفه محجوب وفيه بديل أحسن — ساعتها بيتأخّر
     * (مابيتشالش). والبدائل بحكم المحقّق، وجوه نفس الدرجة بترتيبها.
     */
    fun connectOrder(chosen: Try, others: List<Try>): List<String> {
        val put = others.any { it.late < 2 } && chosen.late >= 2
        return (if (put) (listOf(chosen) + others).sortedBy { it.late } else listOf(chosen) + others.sortedBy { it.late }).map { it.id }
    }

    // ---------------- (1) تجميع الأخطاء للتقرير ----------------

    data class Line(val time: Long, val error: Boolean, val tag: String, val msg: String)
    data class Group(val error: Boolean, val tag: String, val key: String, val count: Int, val lastAt: Long, val example: String)

    /** مفتاح التجميع: أول 70 حرف من الرسالة، والأرقام والعناوين والمدد بقت # (عشان «مهلة 3000ms» و«مهلة 5000ms» يبقوا واحد) */
    fun groupKey(msg: String): String = msg.lineSequence().first()
        .replace(Regex("""\d+(\.\d+)*"""), "#")
        .replace(Regex("""#(:#)?"""), "#")
        .replace(Regex("""\s+"""), " ").trim().take(70)

    /** الأخطاء والتحذيرات في المدة دي مجمّعة: الأخطاء الأول، كل نوع بالأكتر تكراراً */
    fun groups(lines: List<Line>, since: Long): List<Group> =
        lines.filter { it.time >= since }
            .groupBy { Triple(it.error, it.tag, groupKey(it.msg)) }
            .map { (k, l) -> Group(k.first, k.second, k.third, l.size, l.maxOf { it.time }, l.maxByOrNull { it.time }!!.msg.lineSequence().first().take(160)) }
            .sortedWith(compareBy<Group>({ if (it.error) 0 else 1 }, { -it.count }, { -it.lastAt }))
}
