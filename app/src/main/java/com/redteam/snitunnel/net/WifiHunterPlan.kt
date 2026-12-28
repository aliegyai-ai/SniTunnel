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
    /** 2.99.56: أسماء زيادة للبحث العميق و«Hysteria2 وAmneziaWG فقط» — مكالمات وألعاب ومتاجر ومواقع مصرية زحمة */
    val MORE = listOf("www.whatsapp.com", "discord.com", "zoom.us", "meet.google.com", "play.google.com", "www.twitch.tv", "open.spotify.com",
        "teams.microsoft.com", "www.epicgames.com", "www.roblox.com", "www.ea.com", "www.gstatic.com", "static.xx.fbcdn.net", "scontent.xx.fbcdn.net",
        "www.cloudflare.com", "cdn.jsdelivr.net", "www.linkedin.com", "www.snapchat.com", "x.com", "web.telegram.org", "www.pinterest.com", "www.wikipedia.org",
        "www.amazon.eg", "www.jumia.com.eg", "www.yallakora.com", "www.filgoal.com", "www.youm7.com", "shahid.mbc.net", "www.primevideo.com", "www.samsung.com")
    /** منافذ ألعاب معروفة جوه مدى تنقّل المنافذ (الخادم بيحوّل المدى كله لـ Hysteria2) */
    private val GAME_PORTS = listOf(27015, 20001, 30120, 28015, 25565, 34197, 36500, 23000)
    private val REALITY_PORTS = listOf(2053, 5228)
    private val HY_PORTS = listOf(53, 80, 8080)
    private const val CF_IPS = 9
    private const val CROSS = 5
    private const val UDP_FIRST = 28
    private const val AWG_FIRST = 10
    private const val CF_DEEP = 24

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
    fun build(bases: List<ServerProfile>, cfIps: List<String>, mine: List<String> = emptyList(), seen: Set<String> = emptySet(), spare: List<String> = emptyList()): List<WifiItem> {
        val out = ArrayList<WifiItem>()
        bases.firstOrNull(::isReality)?.let { r ->
            // الخادم بيقبل الأسماء دي بس (server/setup-reality.sh)، واللي مش متركّب بيفشل بسرعة
            val own = r.vSni.trim()
            val names = (listOf(own) + YtNames.ALL).filter { it.isNotBlank() }.distinct()
            out += names.map { reality(r, it) }
            out += REALITY_PORTS.filter { it != r.vPort }.map { reality(r, names[0], it) }
        }
        bases.firstOrNull { it.protocol.isHysteria }?.let { h ->
            // 2.99.61: اللي اتقاس قريب بيسيب مكانه لاسم لسه ماتجرّبش — نفس العدد، وعناوين جديدة كل مرة
            val first = (NAMES + mine).distinct()
            val names = if (seen.isEmpty()) first else (first + MORE + spare).distinct().sortedBy { it in seen }.take(first.size)
            out += names.map { hy(h, it) }
            out += HY_PORTS.map { hy(h, names[0], it) }
            if (h.hyHop.isNotBlank()) out += hy(h, names[0], 0)
        }
        bases.firstOrNull { it.protocol.isAwg }?.let { a -> out += (listOf("") + AWG_NAMES).map { awg(a, it) } }
        val cfs = cfBases(bases)
        if (cfs.isNotEmpty() && cfIps.isNotEmpty()) {
            val ips = cfIps.sortedBy { it in seen }.take(CF_IPS)
            out += ips.map { cf(cfs[0], it) }
            out += cfs.drop(1).take(4).map { cf(it, cfIps[0]) }
            out += listOf(2053, 8443).map { cf(cfs[0], cfIps[0], it) }
        }
        return out.distinctBy { it.way.id }
    }

    /** الاسم المكتوب في الطريقة نفسها الأول، وبعده أسماء علي */
    internal fun udpNames(bases: List<ServerProfile>, mine: List<String>, spare: List<String> = emptyList()) =
        (bases.filter { it.protocol.isHysteria }.map { it.hySni.trim().lowercase() } + mine + NAMES + MORE + spare).filter { '.' in it && '|' !in it }.distinct()

    /** منافذ من مدى تنقّل المنافذ بتاع الخادم نفسه: المعروفة اللي جواه، ولو قليلة نكمّل بمنافذ موزّعة عليه */
    internal fun rangePorts(hop: String, n: Int = GAME_PORTS.size): List<Int> {
        val r = hop.replace(" ", "").split(',').mapNotNull { x ->
            val a = x.substringBefore('-').toIntOrNull(); val b = x.substringAfter('-').toIntOrNull()
            if (a == null || b == null || b < a) null else a..b }
        if (r.isEmpty()) return emptyList()
        val known = GAME_PORTS.filter { p -> r.any { p in it } }
        val spread = r.flatMap { x -> (1..n).map { x.first + (x.last - x.first) * it / (n + 1) } }
        return (known + spread).distinct().take(n)
    }

    /**
     * 2.99.56 «Hysteria2 وAmneziaWG فقط»: أول سباق على الاتنين دول. كل طريق اسم مختلف، ونص الطرق على 443 والنص التاني كل واحد على
     * منفذ مختلف — فلو الخنق بالاسم أو بالمنفذ بيبان من أول 15 طريق.
     */
    fun buildUdp(bases: List<ServerProfile>, mine: List<String> = emptyList(), seen: Set<String> = emptySet(), spare: List<String> = emptyList()): List<WifiItem> {
        val out = ArrayList<WifiItem>()
        val names = udpNames(bases, mine, spare).sortedBy { it in seen }
        bases.firstOrNull { it.protocol.isHysteria }?.let { h ->
            val far = rangePorts(h.hyHop)
            val ports = listOf(53, 80, 8080).flatMapIndexed { i, p -> listOf(p) + far.drop(i * 2).take(2) } + if (h.hyHop.isBlank()) emptyList() else listOf(0)
            out += names.take(UDP_FIRST).mapIndexed { i, n -> hy(h, n, if (i % 2 == 0) 443 else ports[i / 2 % ports.size]) }
        }
        bases.firstOrNull { it.protocol.isAwg }?.let { a -> out += (listOf("") + (mine.take(3) + AWG_NAMES + NAMES).distinct().sortedBy { it in seen }).take(AWG_FIRST).map { awg(a, it) } }
        return out.distinctBy { it.way.id }
    }

    /** نوع Cloudflare من رقم الطريق («VLESS XHTTP») */
    internal fun kindOf(w: WifiWay) = w.id.split('|').getOrElse(1) { "" }

    /** طرق Cloudflare اللي الخادم عنده (نوع واحد من كل شكل). فاضي = الخادم له عنوانه هو بس */
    fun cfWays(bases: List<ServerProfile>): List<ServerProfile> = cfBases(bases)

    /**
     * 2.99.63 «مستكشف العناوين»: أول سباق. [found] = عناوين وصلت لخادمك فعلاً ([CfDeep])، وكل واحد طريق واحد. أول عنوان بيتقاس بكل الأنواع
     * عشان نعرف الأسرع منهم هنا، وعنوان الخادم المباشر ليه كام طريق بس (كلهم عنوان واحد).
     */
    fun buildAddr(bases: List<ServerProfile>, found: List<Pair<String, Int>>, mine: List<String> = emptyList(), seen: Set<String> = emptySet()): List<WifiItem> {
        val out = ArrayList<WifiItem>(); val cfs = cfBases(bases).take(TYPES)
        if (cfs.isNotEmpty()) {
            found.take(FIRST_ADDR).forEach { (ip, port) -> out += cf(cfs[0], ip, port) }
            found.firstOrNull()?.let { (ip, port) -> cfs.drop(1).forEach { out += cf(it, ip, port) } }
        }
        val names = udpNames(bases, mine).sortedBy { it in seen }
        bases.firstOrNull { it.protocol.isHysteria }?.let { h ->
            out += hy(h, names[0]); out += hy(h, names[1]); out += hy(h, names[2], 53)
            if (h.hyHop.isNotBlank()) out += hy(h, names[0], 0)
        }
        bases.firstOrNull { it.protocol.isAwg }?.let { a -> out += awg(a, ""); out += awg(a, names[0]) }
        bases.firstOrNull(::isReality)?.let { r -> (listOf(r.vSni.trim()) + YtNames.ALL).filter { it.isNotBlank() }.distinct().take(3).forEach { out += reality(r, it) } }
        return out.distinctBy { it.way.id }
    }

    /** 2.99.64 «مستكشف الأرقام»: عناوين رقمية بس. أول واحد (مركز البحث) بكل الأنواع عشان نعرف الأسرع منهم هنا، والباقي بالنوع الأول */
    fun buildNums(bases: List<ServerProfile>, found: List<Pair<String, Int>>): List<WifiItem> {
        val t = cfBases(bases).take(TYPES)
        return found.take(FIRST_NUMS).flatMapIndexed { i, (ip, port) -> (if (i == 0) t else t.take(1)).map { cf(it, ip, port) } }.distinctBy { it.way.id }
    }
    private const val FIRST_NUMS = 12

    /** كل عنوان بكل نوع، وعلى المنفذ اللي وصل عليه. [WifiHunterRace] بياخد من كل عنوان طريق واحد */
    fun poolAddr(bases: List<ServerProfile>, found: List<Pair<String, Int>>): List<WifiItem> =
        cfBases(bases).take(TYPES).let { t -> found.flatMap { (ip, port) -> t.map { cf(it, ip, port) } } }.distinctBy { it.way.id }

    private const val TYPES = 4
    private const val FIRST_ADDR = 10

    /** 2.99.61: نص الأسماء اتقاس قريب؟ أسماء [more] تدخل البحث، عشان يفضل فيه جديد كل مرة */
    fun spare(bases: List<ServerProfile>, mine: List<String>, seen: Set<String>, more: List<String>): List<String> =
        udpNames(bases, mine).let { l -> if (l.count { it in seen } * 2 >= l.size) more.filter { it !in l } else emptyList() }

    /**
     * 2.99.61: من غير اللي [skip] قال إنه بطيء (الطريق ← وقت قياسه). الباقي أقل من [min]؟ نكمّل بالأقدم قياساً — سرعته يمكن تكون اتغيّرت.
     */
    fun fresh(l: List<WifiItem>, skip: Map<String, Long>, min: Int): List<WifiItem> {
        val (old, new) = l.partition { it.way.id in skip }
        return new + old.sortedBy { skip[it.way.id] }.take((min - new.size).coerceAtLeast(0))
    }

    /** منافذ Hysteria2 التانية اللي البحث بيجرّبها (0 = تنقّل المنافذ) */
    internal fun ports(h: ServerProfile): List<Int> = HY_PORTS + rangePorts(h.hyHop) + if (h.hyHop.isBlank()) emptyList() else listOf(0)

    /** 2.99.56: كل اللي البحث العميق ممكن يجرّبه — كل اسم على كل منفذ، وكل نوع Cloudflare على كل عنوان. [WifiHunterBrain] بيختار منهم */
    fun pool(bases: List<ServerProfile>, cfIps: List<String>, mine: List<String> = emptyList(), spare: List<String> = emptyList()): List<WifiItem> {
        val out = ArrayList<WifiItem>()
        val names = udpNames(bases, mine, spare)
        bases.firstOrNull { it.protocol.isHysteria }?.let { h ->
            for (n in names) for (p in listOf(443) + ports(h)) out += hy(h, n, p)
        }
        bases.firstOrNull { it.protocol.isAwg }?.let { a -> out += (listOf("") + names).map { awg(a, it) } }
        bases.firstOrNull(::isReality)?.let { r ->
            for (n in (listOf(r.vSni.trim()) + YtNames.ALL).filter { it.isNotBlank() }.distinct()) for (p in (listOf(r.vPort, 443) + REALITY_PORTS).distinct()) out += reality(r, n, p)
        }
        for (b in cfBases(bases).take(5)) for (ip in cfIps.take(CF_DEEP)) for (p in listOf(443, 2053, 8443)) out += cf(b, ip, p)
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
