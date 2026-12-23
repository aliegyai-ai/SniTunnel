package com.redteam.snitunnel.profile

/**
 * 2.99.52 — «الترزي» (problems.md #102): أشكال حزم AmneziaWG. نفس الخادم ونفس المفتاح، واللي بيتغيّر شكل الحزم من ناحية الموبايل بس.
 * [ServerProfile.awgCut] = أقصى عدد حزم من كل منفذ (0 = العادي)، و[ServerProfile.awgMtu] = حجم الحزمة — native/awgsocks/shape.go.
 *
 * **الأشكال بنفس المفتاح ماتشتغلش مع بعض** (الخادم بيرد على آخر واحد كلّمه)، فتتجرّب بالدور — أو كلها في تشغيلة واحدة بـ
 * [com.redteam.snitunnel.net.AwgBridge.tailor].
 */
object AwgShapes {
    const val SMALL = 900
    const val TINY = 576

    /** الطريقة بشكل معيّن. [i1] = false ← من غير أي حزمة تمويه أولى (شبكة بتقفل QUIC مثلاً) */
    fun with(p: ServerProfile, cut: Int, mtu: Int = p.awgMtu, i1: Boolean = true): ServerProfile = p.copy(
        awgCut = cut, awgMtu = mtu,
        awgI1Mode = if (i1) p.awgI1Mode else AwgPresets.NONE,
        awgExtra = if (i1) p.awgExtra else p.awgExtra.lines().filterNot { Regex("^\\s*[iI][1-5]\\s*=").containsMatchIn(it) }.joinToString("\n"))

    /** الطريقة بالشكل العادي (لو كانت متفصّلة من قبل) */
    fun plain(p: ServerProfile) = with(p, 0, if (p.awgMtu < 1200) 1280 else p.awgMtu)

    /** اسم الشكل للعرض (فاضي = العادي) */
    fun label(p: ServerProfile): String = listOfNotNull(
        when { p.awgCut == 1 -> "منفذ لكل حزمة"; p.awgCut > 1 -> "منفذ كل ${p.awgCut} حزم"; else -> null },
        when { p.awgMtu < SMALL -> "حزم صغيرة جداً"; p.awgMtu < 1200 -> "حزم صغيرة"; else -> null }).joinToString(" + ")

    /** شكل [p] نفسه، ثم العادي، ثم الباقي، بترتيب التجربة (كل واحد مع اسمه، والعادي اسمه فاضي) */
    fun variants(p: ServerProfile): List<Pair<ServerProfile, String>> {
        val n = plain(p)
        return listOf(p, n, with(n, 1), with(n, 0, SMALL), with(n, 1, SMALL), with(n, 0, TINY)).distinctBy { it.awgCut to it.awgMtu }.map { it to label(it) }
    }
}
