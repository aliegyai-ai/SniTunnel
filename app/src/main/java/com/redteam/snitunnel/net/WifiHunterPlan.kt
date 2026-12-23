package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.AwgPresets
import com.redteam.snitunnel.profile.ServerProfile

/** طريق في الخطة: اسمه في السباق + الإعداد الكامل بتاعه */
class WifiItem(val way: WifiWay, val profile: ServerProfile)

/**
 * الطرق اللي بتتقارن على الواي فاي. مفيش حجب، فكل الأسماء متاحة — والمشغّل ممكن يدّي أسماء معيّنة سرعة كاملة ويهدّي الباقي،
 * أو يهدّي UDP، أو منفذ، أو يكون طريقه لعنوان Cloudflare معيّن زحمة. فبنغيّر حاجة واحدة كل مرة، والتركيب في [cross].
 */
object WifiHunterPlan {
    const val REALITY = "Reality"
    const val HY = "Hysteria2"
    const val AWG = "AmneziaWG"
    const val CF = "Cloudflare"

    /**
     * أسماء للـ UDP (Hysteria2 وAmneziaWG بيقبلوا أي اسم): فيديو وتواصل وتحميل واختبار سرعة. مفيش مواقع شركات الاتصالات هنا —
     * زيارتها ساعات مابتتحسبش من الباقة، وإحنا بندوّر على السرعة بس.
     */
    val NAMES = listOf("www.youtube.com", "www.speedtest.net", "www.google.com", "www.facebook.com", "fast.com", "www.tiktok.com",
        "www.instagram.com", "i.ytimg.com", "www.netflix.com", "www.microsoft.com", "store.steampowered.com", "www.apple.com")
    private val AWG_NAMES = listOf("www.google.com", "www.speedtest.net", "www.facebook.com", "fast.com")
    private val REALITY_PORTS = listOf(2053, 5228)
    private val HY_PORTS = listOf(53, 80, 8080)
    private const val CF_IPS = 9
    private const val CROSS = 5

    fun isReality(p: ServerProfile) = p.protocol.isXray && p.vSecurity.equals("reality", true)

    private fun reality(p: ServerProfile, sni: String, port: Int = p.vPort) = WifiItem(
        WifiWay("r|$sni|$port", REALITY, sni, port, "$REALITY · $sni" + if (port != 443) " · $port" else ""),
        p.copy(vSni = sni, vPort = port, vFragment = false, vSniMixed = false))

    /** [port] = 0 ← تنقّل المنافذ */
    private fun hy(p: ServerProfile, sni: String, port: Int = 443) = WifiItem(
        WifiWay("h|$sni|$port", HY, sni, port, "$HY · $sni" + when (port) { 443 -> ""; 0 -> " · تنقّل المنافذ"; else -> " · $port" }),
        if (port == 0) p.copy(hySni = sni) else p.copy(hySni = sni, hyPort = port, hyHop = ""))

    private fun awg(p: ServerProfile, sni: String) = WifiItem(
        WifiWay("a|$sni", AWG, sni, 0, "$AWG · " + sni.ifBlank { "كما في الخادم" }, solo = true),
        if (sni.isBlank()) p else p.copy(awgI1Mode = AwgPresets.SNI, awgI1Sni = sni))

    private fun kind(p: ServerProfile) = p.protocol.label + " " + when {
        p.vAlpn.trim() == "h3" -> "HTTP/3"
        p.vNetwork == "xhttp" -> "XHTTP"
        else -> p.vNetwork.ifBlank { "ws" }.uppercase()
    }

    private fun cf(p: ServerProfile, ip: String, port: Int = p.vPort) = WifiItem(
        WifiWay("c|${kind(p)}|$ip|$port", CF, ip, port, "$CF · ${kind(p)} · $ip" + if (port != 443) " · $port" else ""),
        p.copy(vServer = ip, vPort = port, vFragment = false, vSniMixed = false))

    /**
     * [bases] = طرق الخادم، [cfIps] = عناوين Cloudflare بالترتيب (الأحسن الأول)، [mine] = أسماء علي ضافها بنفسه.
     * أول طريق في كل بروتوكول بيبقى الأساس، والباقي بيختلف عنه في حاجة واحدة.
     */
    fun build(bases: List<ServerProfile>, cfIps: List<String>, mine: List<String> = emptyList()): List<WifiItem> {
        val out = ArrayList<WifiItem>()
        bases.firstOrNull(::isReality)?.let { r ->
            // الخادم بيقبل الأسماء دي بس (server/setup-reality.sh)، واللي مش متركّب بيفشل بسرعة
            val own = r.vSni.trim()
            val names = (listOf(own) + YtNames.ALL).filter { it.isNotBlank() }.distinct()
            out += names.map { reality(r, it) }
            out += REALITY_PORTS.filter { it != r.vPort }.map { reality(r, names[0], it) }
        }
        bases.firstOrNull { it.protocol.isHysteria }?.let { h ->
            val names = (NAMES + mine).distinct()
            out += names.map { hy(h, it) }
            out += HY_PORTS.map { hy(h, names[0], it) }
            if (h.hyHop.isNotBlank()) out += hy(h, names[0], 0)
        }
        bases.firstOrNull { it.protocol.isAwg }?.let { a -> out += (listOf("") + AWG_NAMES).map { awg(a, it) } }
        val cfs = cfBases(bases)
        if (cfs.isNotEmpty() && cfIps.isNotEmpty()) {
            out += cfIps.take(CF_IPS).map { cf(cfs[0], it) }
            out += cfs.drop(1).take(4).map { cf(it, cfIps[0]) }
            out += listOf(2053, 8443).map { cf(cfs[0], cfIps[0], it) }
        }
        return out.distinctBy { it.way.id }
    }

    /**
     * التركيبات اللي التصفية لمّحت لها: أسرع اسم مع أسرع منفذ لنفس البروتوكول، وأسرع اسم عموماً على باقي البروتوكولات،
     * وأسرع نوع Cloudflare على أسرع عنوان. [kept] مترتّبين بالأحسن الأول.
     */
    fun cross(kept: List<WifiScore>, items: List<WifiItem>): List<WifiItem> {
        val by = items.associateBy { it.way.id }
        fun best(f: String, ok: (WifiWay) -> Boolean = { true }) = kept.firstOrNull { it.way.family == f && ok(it.way) }?.let { by[it.way.id] }
        val out = ArrayList<WifiItem>()
        val name = kept.firstOrNull { it.way.family != CF && it.way.site.isNotBlank() }?.way?.site
        best(HY)?.let { a ->
            // أساس تنقّل المنافذ = طريقه هو (التاني اتشال منه المدى)
            best(HY) { it.port != 443 }?.let { out += hy(it.profile, a.way.site, it.way.port) }
        }
        best(REALITY)?.let { a ->
            best(REALITY) { it.port != 443 }?.let { out += reality(a.profile, a.way.site, it.way.port) }
            if (name != null && name in YtNames.ALL) out += reality(a.profile, name, 443)
        }
        if (name != null) {
            items.firstOrNull { it.way.family == HY && it.way.port == 443 }?.let { out += hy(it.profile, name) }
            items.firstOrNull { it.way.family == AWG && it.way.site.isNotBlank() }?.let { out += awg(it.profile, name) }
        }
        val top = best(CF)
        best(CF) { it.id.substringBeforeLast('|').substringBeforeLast('|') != top?.way?.id?.substringBeforeLast('|')?.substringBeforeLast('|') }
            ?.let { other -> if (top != null) { out += cf(other.profile, top.way.site, top.way.port); out += cf(top.profile, other.way.site, other.way.port) } }
        best(CF) { it.port != 443 }?.let { p -> if (top != null) out += cf(top.profile, top.way.site, p.way.port) }
        return out.distinctBy { it.way.id }.filter { it.way.id !in by }.take(CROSS)
    }

    /** أنواع Cloudflare بالترتيب: XHTTP وWS الأول، ونوع واحد من كل شكل */
    private fun cfBases(bases: List<ServerProfile>) = bases.filter { ConnectionHunter.isCfRoute(it) && it.vSecurity.equals("tls", true) }
        .sortedBy { listOf("XHTTP", "WS").indexOfFirst { k -> kind(it).endsWith(k) }.let { i -> if (i < 0) 9 else i } }.distinctBy { kind(it) }

    /** بيرجّع الطريق من اسمه المحفوظ ومفاتيح الخادم الحالية — فالنتايج المحفوظة مافيهاش أي سر. null = الخادم مابقاش عنده الطريق ده */
    fun of(id: String, bases: List<ServerProfile>): WifiItem? {
        val f = id.split('|')
        val port = f.last().toIntOrNull() ?: 443
        return when (f[0]) {
            "r" -> bases.firstOrNull(::isReality)?.let { reality(it, f[1], port) }
            "h" -> bases.firstOrNull { it.protocol.isHysteria && (port != 0 || it.hyHop.isNotBlank()) }?.let { hy(it, f[1], port) }
            "a" -> bases.firstOrNull { it.protocol.isAwg }?.let { awg(it, f[1]) }
            "c" -> cfBases(bases).firstOrNull { kind(it) == f[1] }?.let { cf(it, f[2], port) }
            else -> null
        }
    }
}
