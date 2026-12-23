package com.redteam.snitunnel.net

/**
 * 2.99.54 (problems.md #110 — علي: «عاوز يكون عندي خيار أخليه يحاول يتصل على خادم معيّن مش كله تلقائي»):
 * المحاولة على الطريقة المثبّتة **بس**، وتتعاد لحد ما تتصل أو المستخدم يوقفها. صافي (من غير أندرويد) عشان يتختبر.
 *
 * - مفيش بديل: لا فشل ولا تغيير شبكة ولا حكم المحقّق بينقل لطريقة تانية.
 * - المستخدم ثبّت غيرها وهو بيحاول ← المحاولة الجاية على الجديدة. رجّعها «تلقائي» ← [run] بيرجّع null والترتيب العادي يكمّل.
 * - الشبكة اتغيّرت (أو رجعت) ← يحاول على طول من غير ما يستنى، والعدّاد من الأول.
 */
object PinLoop {
    /** بعد كام محاولة فاشلة نقول للمستخدم إنها غالباً محجوبة هنا (ومابننقلش لوحدنا) */
    const val SAY_BLOCKED = 3
    const val NO_NET = "لا توجد شبكة"

    /** 2 ← 4 ← 8 ← 16 ← 30 ثانية */
    fun delayMs(attempt: Int): Long = (2000L shl (attempt - 1).coerceIn(0, 4)).coerceAtMost(30_000L)

    interface Host<T> {
        /** رقم الطريقة المثبّتة دلوقتي — null = «تلقائي» */
        val pinned: String?
        /** الاتصال ده لسه مطلوب (المستخدم مافصلش، ومفيش اتصال أحدث منه) */
        val alive: Boolean
        /** الشبكة اتغيّرت من آخر سؤال؟ (بيصفّر العلامة) */
        fun takeNetChange(): Boolean
        /** 2.99.59 (#120): مفيش شبكة خالص ← نستناها من غير ما نحاول ولا نعدّ فشل. بيرجع لما ترجع، أو المستخدم يغيّر المثبّتة أو يوقف */
        fun awaitNet() {}
        fun connect(id: String, attempt: Int): T
        fun failed(id: String, attempt: Int, e: Exception, waitMs: Long)
        fun sleep(ms: Long)
    }

    /** بيرجّع نتيجة [Host.connect]، أو null لو المستخدم رجّع «تلقائي». [InterruptedException] = اتوقف */
    fun <T> run(h: Host<T>): T? {
        var on = ""
        var attempt = 0
        while (true) {
            if (!h.alive) throw InterruptedException()
            val id = h.pinned ?: return null
            if (id != on) { on = id; attempt = 0 }
            h.awaitNet()
            if (!h.alive) throw InterruptedException()
            if (h.pinned != id) continue
            attempt++
            h.takeNetChange()
            val e = try { return h.connect(id, attempt) } catch (e: InterruptedException) { throw e } catch (e: Exception) { e }
            if (!h.alive) throw InterruptedException()
            var left = delayMs(attempt)
            h.failed(id, attempt, e, left)
            while (left > 0 && h.alive && h.pinned == id) {
                if (h.takeNetChange()) { attempt = 0; break }
                h.sleep(STEP_MS); left -= STEP_MS
            }
        }
    }

    private const val STEP_MS = 250L
}
