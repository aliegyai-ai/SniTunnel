package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.AwgPresets
import com.redteam.snitunnel.profile.ServerProfile

/**
 * 2.99.52: حارات الافتتاح — كل الأشكال اللي مفاتيح الخادم تسمح بيها من غير ما نركّب عليه حاجة. مين يجري الأول شغلة [SelfDiagnosis].
 * [Way.sure] = احتمال إنها شغّالة أصلاً لو الشبكة مفتوحة (المنافذ البديلة ممكن ماتكونش متحوّلة على الخادم).
 */
internal object RacePool {
    class Way(val base: ServerProfile, val profile: ServerProfile, val label: String, val why: String, val sure: Double,
              val nameKind: String = "", val name: String = "")

    private val FRAGS = listOf("tiny2", "tiny", "slow", "")

    fun of(bases: List<ServerProfile>, realityPorts: List<Int>, hyNames: List<String>, awgNames: List<String>): List<Way> =
        (bases.filter(RealitySni::isReality).flatMapIndexed { i, b -> reality(b, realityPorts, main = i == 0) } +
            bases.filter { it.protocol.isHysteria }.flatMap { hysteria(it, hyNames) } +
            bases.filter { it.protocol.isAwg }.flatMap { awg(it, awgNames) }).distinctBy { ComboLife.sig(it.profile) + it.profile.vFragMode }

    /** الاسم اليدوي مابيتغيّرش — بيتقسّم بس */
    private fun reality(b: ServerProfile, ports: List<Int>, main: Boolean): List<Way> {
        val out = arrayListOf(Way(b, b, ComboLife.routeLabel(b), "مباشر إلى الخادم", 0.97))
        if (!main) return out
        val own = b.vSni.trim()
        fun way(p: ServerProfile, label: String, why: String, sure: Double) { out += Way(b, p, "${ComboLife.routeLabel(p)} · $label", why, sure) }
        fun cut(n: String, modes: List<String>) = modes.forEach { m ->
            way(b.copy(vSni = n, vFragment = true, vFragMode = m, vSniMixed = false), "$n · Fragment" + if (m.isEmpty()) "" else " ($m)", "تقسيم أول رسالة", 0.95) }
        fun free(l: List<String>) = l.filter { !it.equals(own, true) }
        val auto = RealitySni.isAuto(b)
        if (auto) (free(YtNames.YOUTUBE).take(3) + free(YtNames.GOOGLE).take(2) + free(YtNames.OTHER).take(1))
            .forEach { way(b.copy(vSni = it), "SNI $it", "اسم آخر", 0.95) }
        if (!b.vFragment) cut(own, FRAGS)
        if (auto) { cut(free(YtNames.GOOGLE).first(), FRAGS); cut(free(YtNames.OTHER).first(), FRAGS.take(2)) }
        ports.filter { it != b.vPort }.forEach { way(b.copy(vPort = it), "منفذ $it", "منفذ مباشر بديل", 0.5) }
        return out
    }

    private fun hysteria(b: ServerProfile, names: List<String>): List<Way> {
        val own = b.hySni.ifBlank { names.first() }
        val out = arrayListOf(Way(b, b, "Hysteria2 · SNI $own", "إعداد الطريقة", 0.95, "hy", own))
        fun way(p: ServerProfile, label: String, why: String, sure: Double) { out += Way(b, p, "Hysteria2 · $label", why, sure, "hy", p.hySni.ifBlank { own }) }
        if (b.hyHop.isNotBlank()) way(b.copy(hyHop = ""), "UDP ${b.hyPort} · SNI $own", "منفذ واحد من غير تنقّل", 0.95)
        // الخادم بيحوّل 53 و80 و8080 لـ Hysteria2
        listOf(53, 80, 8080).filter { it != b.hyPort }.forEach { way(b.copy(hyPort = it, hyHop = ""), "UDP $it · SNI $own", "منفذ $it", 0.7) }
        names.filter { !it.equals(own, true) }.take(2).forEach { way(b.copy(hySni = it), "SNI $it", "اسم QUIC", 0.95) }
        return out
    }

    /** بنفس المفتاح فبيجروا واحدة ورا واحدة. شكل الحزم مش هنا: لو العادي وقع «الترزي» بيجيب الشكل اللي بيعدّي في تشغيلة واحدة */
    private fun awg(b: ServerProfile, names: List<String>): List<Way> {
        val out = ArrayList<Way>()
        val own = if (b.awgI1Mode == AwgPresets.SNI) b.awgI1Sni.trim() else ""
        out += Way(b, b, "AmneziaWG · " + if (own.isEmpty()) b.awgI1Mode else "I1 $own", "إعداد الطريقة", 0.9, "awg", own)
        names.filter { !it.equals(own, true) }.take(2).forEach { n ->
            out += Way(b, b.copy(awgI1Mode = AwgPresets.SNI, awgI1Sni = n), "AmneziaWG · I1 $n", "اسم I1", 0.9, "awg", n) }
        return out
    }

    /** كل طرق Cloudflare بتاعتنا على عنوان واحد. [port] من [CfDeep] = للطرق اللي زيه (TLS أو من غيره) بس */
    fun cloudflare(bases: List<ServerProfile>, host: String, port: Int = 0, tls: Boolean = true, frag: Boolean = false): List<Way> = bases
        .filter { port == 0 || it.vSecurity.equals("tls", true) == tls }
        .map { b ->
            val p = b.copy(vServer = host, vPort = if (port > 0) port else b.vPort, backupAddresses = "", vFragment = b.vFragment || frag)
            Way(b, p, "${b.protocol.label} · $host:${p.vPort}" + if (frag) " · Fragment" else "", "عنوان Cloudflare", 0.9)
        }

    fun udp(p: ServerProfile) = p.protocol.isHysteria || p.protocol.isAwg || (p.vNetwork == "xhttp" && p.vAlpn.trim() == "h3")
}
