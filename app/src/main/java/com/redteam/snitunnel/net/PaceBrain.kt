package com.redteam.snitunnel.net

/**
 * 2.99.64 «منظّم الرفع» (problems.md #126) — بأنهي سرعة الرفع يخرج؟ حسابات صافية من غير شبكة ولا Android.
 *
 * الرفع بأقصى سرعة بيتكوّم في الراوتر، فكل رد بيستنى وراه ثواني والتنزيل بيقع. بنعرف إن فيه كوم من زمن الرد: لو زاد عن زمن الخط وهو
 * فاضي، يبقى فيه كوم. الرفع بيبدأ بسرعة هادية ويزيد مرة ونص كل نص ثانية لحد أول كوم، وساعتها ننزل تحت اللي الخط بيشيله (المحرّك جوه
 * hev: native/hev/0003-pace.patch)، وبعدها نزوّد بالراحة طول ما زمن الرد سليم. مفيش حد مكتوب بإيد حد: كل خط بيطلع رقمه.
 *
 * زمن الرد ممكن يزيد من التنزيل نفسه. فلو قلّلنا الرفع وزمن الرد ماقلّش والتنزيل شغّال، يبقى الرفع بريء: نرجّعه زي ما كان ونسيبه شوية.
 */
class PaceBrain(remembered: Double = 0.0, base: Int = 0) {
    /** [wire] = اللي خرج من الهاتف كله، [up] = رفع التطبيقات، [down] = التنزيل (بايت، عدّادات بتزيد). [rtt] = -1 لو مانعرفش */
    class In(val t: Long, val wire: Long, val up: Long, val waits: Long, val down: Long, val rtt: Int)
    /** START بيدوّر على سرعة الخط · HOLD ثابت · DRAIN بيفضّي كوم · BLAMELESS الزحمة من التنزيل · OFF زمن الرد مش بيتقاس */
    enum class St { START, HOLD, DRAIN, BLAMELESS, OFF }

    /** بايت/ثانية، 0 = من غير تنظيم */
    var rate = if (remembered > 0) maxOf(remembered, FLOOR) else FIRST
        private set
    var state = if (remembered > 0) St.HOLD else St.START
        private set
    /** متوسط السرعة والرفع محتاجها كلها — دي اللي بتتحفظ للشبكة، والمرة الجاية بنبدأ منها */
    var steady = 0.0
        private set
    /** زمن الخط وهو فاضي */
    val base get() = minOf(baseOld, baseNew).takeIf { it < NONE } ?: 0
    var bloat = 0
        private set

    private var baseOld = if (base > 0) base else NONE
    private var baseNew = NONE
    private var baseAt = -1L
    private val log = ArrayDeque<In>()
    private var hot = 0; private var cool = 0
    private var cutAt = 0L; private var upAt = 0L
    private var drainAt = 0L; private var drainFrom = 0; private var drainEnd = 0L
    private var bad = 0.0; private var before = 0.0; private var blameless = 0L; private var tries = 0; private var back = St.HOLD; private var blind = 0

    private val high get() = maxOf(80, base * 4 / 5)
    private val low get() = high / 2

    /** متوسط بايت/ثانية في آخر [ms] */
    private fun avg(ms: Long, f: (In) -> Long): Double {
        val b = log.last(); val a = log.lastOrNull { b.t - it.t >= ms } ?: log.first()
        return if (b.t <= a.t) 0.0 else (f(b) - f(a)).coerceAtLeast(0) * 1000.0 / (b.t - a.t)
    }

    /** الرفع شغّال دلوقتي؟ — غير كده مفيش داعي نقيس زمن الرد */
    fun busy() = log.size > 1 && (avg(1000) { it.up } > ACTIVE || limited())
    private fun limited(ms: Long = 1000) = log.size > 1 && avg(ms) { it.waits } > 0

    fun tick(i: In): Double {
        log += i; while (log.size > 2 && i.t - log.first().t > KEEP) log.removeFirst()
        if (i.rtt >= 0) {
            if (baseAt < 0) baseAt = i.t
            if (i.t - baseAt > BASE_MS) { baseOld = baseNew; baseNew = NONE; baseAt = i.t }
            baseNew = minOf(baseNew, maxOf(1, i.rtt)); blind = 0
            bloat = i.rtt - base
            if (bloat > high) { hot++; cool = 0 } else { hot = 0; if (bloat < low) cool++ else cool = 0 }
        } else { hot = 0; cool = 0; if (busy()) blind++ }
        val up = avg(1000) { it.up }; val wire = avg(2000) { it.wire }; val down = avg(1500) { it.down }
        if (state == St.BLAMELESS && i.t >= blameless) state = back
        // مفيش زمن رد خالص ← مانقدرش نحكم، فمانبطّأش حد
        if (blind > 16) state = St.OFF else if (state == St.OFF && blind == 0) { state = St.START; rate = maxOf(rate, FIRST) }
        // الهاتف نفسه لسه بيفضّي اللي اتكوّم عنده قبل ما ننظّم: ده مش ذنب السرعة الجديدة، وهو أصدق قياس للخط
        val flush = i.wire > 0 && rate > 0 && wire > avg(2000) { it.up } * 1.5 + 8000
        when (state) {
            St.OFF -> return 0.0
            St.START -> if (hot >= 2 && up > ACTIVE) {
                // آخر زيادة عدّت الخط: اللي خارج فعلاً هو تقريباً اللي بيشيله
                before = 0.0; bad = rate; rate = maxOf(FLOOR, minOf(rate, avg(1000) { it.up }) * .7); drain(i.t)
            } else if (hot == 0 && cool >= 1 && limited(600) && i.t - upAt >= 500) { rate *= 1.5; upAt = i.t }
            St.HOLD -> when {
                hot >= 3 && flush -> { before = rate; drain(i.t) }
                hot >= 3 && bloat > high * 3 -> { before = rate; rate = maxOf(FLOOR, rate * .85); bad = before; drain(i.t) }
                hot >= 3 && i.t - cutAt > 1000 -> {
                    if (tries == 0) before = rate
                    // 4 مرات ورا بعض ومفيش فرق، والتنزيل شغّال ← مش الرفع
                    if (++tries > 4 && down > ACTIVE) { rate = before; innocent(i.t) }
                    else { bad = rate; rate = maxOf(FLOOR, rate * .88); cutAt = i.t }
                }
                cool >= 2 -> {
                    tries = 0
                    if (limited() && i.t - upAt >= 500 && i.t - cutAt > 1500) { rate *= if (bad > 0 && rate > bad * .85) 1.012 else if (rate < steady * .7) 1.25 else 1.05; upAt = i.t }
                }
            }
            St.DRAIN -> {
                if (flush && i.t - drainAt > 2500) rate = minOf(maxOf(rate, wire * .6), wire * .8).coerceAtLeast(FLOOR)
                when {
                    cool >= 1 || hot == 0 && i.rtt >= 0 -> { state = St.HOLD; cutAt = i.t; tries = 0 }
                    flush && i.t - drainAt < 30_000 -> drainEnd = maxOf(drainEnd, i.t + 2000)
                    i.t > drainEnd -> if (bloat > drainFrom * 3 / 4 && down > ACTIVE) { rate = if (before > 0) before else bad; innocent(i.t, if (before > 0) St.HOLD else St.START) }
                        else { rate = maxOf(FLOOR, rate * .7); drain(i.t) }
                }
            }
            St.BLAMELESS -> Unit
        }
        if (state == St.HOLD && limited()) steady = if (steady == 0.0) rate * .9 else steady * .98 + rate * .02
        return out()
    }

    private fun drain(t: Long) { state = St.DRAIN; drainAt = t; drainFrom = bloat; drainEnd = t + 2500 + bloat; cutAt = t }
    private fun innocent(t: Long, then: St = St.HOLD) { state = St.BLAMELESS; back = then; blameless = t + 20_000; tries = 0; hot = 0 }

    /** وقت التفضية بننزل أكتر عشان الكوم يخلص بسرعة */
    private fun out() = if (state == St.DRAIN && bloat > high * 2) maxOf(FLOOR * .75, rate * .4) else rate

    companion object {
        /** أول سرعة على خط مانعرفوش: 800 كيلوبت، وبتوصل لـ 20 ميجابت في 4 ثواني لو الخط بيشيل */
        const val FIRST = 100_000.0
        /** أقل سرعة للرفع: 160 كيلوبت — الرفع مابيقفش أبداً */
        const val FLOOR = 20_000.0
        /** رفع يستاهل نبص عليه: 160 كيلوبت */
        const val ACTIVE = 20_000.0
        private const val KEEP = 6000L
        private const val BASE_MS = 180_000L
        private const val NONE = Int.MAX_VALUE
    }
}
