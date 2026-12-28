package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.NetworkMemory
import java.util.Calendar
import java.util.Locale

/**
 * 2.99.61 — «خريطة مستكشف المسارات» (طلب علي، problems.md #122): كل مجموعة عناوين محطة، بحالتها وعناوينها ونتيجة كل واحد. فودافون من [HuntLog]
 * (محطة بعد محطة بالترتيب)، والواي فاي من [SpeedBook] (البحث بيختار الأعلى فرصة، فالمحطات بتتملي مع بعض). الحساب صافي، و[load] بيقرا الحفظ.
 */
object HuntMap {
    /** [DONE] خلصت · [HERE] البحث عندها · [LATER] لسه دورها · [OFF] المستخدم قافلها · [EMPTY] مفيش فيها عناوين */
    enum class St { DONE, HERE, LATER, OFF, EMPTY }

    /** عنوان في محطة. [res] = null ← لم يُجرَّب. [mbps] < 0 ← مفيش قياس سرعة (فودافون) */
    data class Host(val name: String, val res: HuntLog.Res?, val mbps: Double = -1.0)

    data class Stop(val id: String, val name: String, val st: St, val done: Int, val of: Int, val ok: Int, val say: String, val hosts: List<Host> = emptyList()) {
        val share get() = if (st == St.DONE) 1f else if (of <= 0) 0f else (done.toFloat() / of).coerceIn(0f, 1f)
    }

    /** 2.99.73 (#143): المحطات اللي تظهر الأول: اللي البحث فيها واللي بعدها، والمفتوحة. القايمة القصيرة بتظهر كلها */
    const val FEW = 3
    fun first(stops: List<Stop>, open: String): List<Int> {
        if (stops.size <= FEW + 2) return stops.indices.toList()
        val at = stops.indexOfFirst { it.st == St.HERE }.takeIf { it >= 0 } ?: stops.indexOfFirst { it.st == St.LATER }.takeIf { it >= 0 } ?: 0
        val from = minOf(at, stops.size - FEW)
        return stops.indices.filter { it in from until from + FEW || stops[it].st == St.HERE || stops[it].id == open }
    }

    /** القاعدة المصرية بتمشي على أيام: [today] اسم من [limit] النهارده، ووصلت [pos] من [total] */
    class Db(val today: Int, val limit: Int, val pos: Int, val total: Int)

    fun addresses(n: Int) = when { n == 1 -> "عنوان واحد"; n == 2 -> "عنوانان"; n in 3..10 -> "$n عناوين"; else -> "$n عنواناً" }
    private fun num(n: Int) = "%,d".format(Locale.US, n)

    // ---------- فودافون ----------

    /** [cur] = المجموعة اللي البحث هيكمّل منها (أو شغّال فيها). [ended] = امتى كل مجموعة خلصت */
    fun cell(rings: List<HuntRings.Ring>, off: Set<String>, ended: Map<String, Long>, log: Map<String, HuntLog.Seen>, cur: String?, now: Long, db: Db? = null): List<Stop> = rings.map { r ->
        val end = ended[r.id] ?: 0L
        val done = now - end < HuntRings.EXHAUST_MS
        val seen = log[r.id]?.takeIf { done || !HuntLog.stale(it.at, end, now) }?.hosts.orEmpty()
        val names = r.hosts.toSet()
        // اللي اشتغل الأول، وبعده ترتيب المجموعة نفسه، وبعده اللي مستكشف المسارات لقاه حواليها (أسماء فرعية وجيران)
        val hosts = (r.hosts.map { Host(it, seen[it]) } + seen.filterKeys { it !in names }.map { (h, x) -> Host(h, x) }.asReversed()).sortedBy { if (it.res == HuntLog.Res.OK) 0 else 1 }
        val ok = hosts.count { it.res == HuntLog.Res.OK }
        val isDb = r.id == HuntRings.DB && db != null
        val of = if (isDb) minOf(db!!.limit, db.total) else r.hosts.size
        val n = if (isDb) minOf(db!!.today, of) else if (of == 0) seen.size else r.hosts.count { it in seen }
        val st = when {
            r.id in off -> St.OFF
            r.id == HuntRings.MINE && r.hosts.isEmpty() -> St.EMPTY
            r.id == cur -> St.HERE
            done -> St.DONE
            else -> St.LATER
        }
        val found = if (ok > 0) " · وُجد $ok" else ""
        val say = when (st) {
            St.OFF -> "متوقفة، لا يبحث فيها"
            St.EMPTY -> "أضف عناوينك، ويبدأ البحث بها"
            St.DONE -> "انتهت ${if (sameDay(end, now)) "اليوم" else "أمس"}$found"
            else -> when {
                isDb && db!!.limit < db.total -> (if (n > 0) "$n من ${num(of)} اليوم" else "${num(of)} اسم في اليوم") + found
                isDb -> (if (db!!.pos > 0) "${num(db.pos)} من ${num(db.total)}" else "${num(db.total)} اسم") + found
                r.id == HuntRings.WIDE -> if (n > 0) "جُرّب ${addresses(n)}$found" else "عناوين جديدة في كل مرة"
                n > 0 -> "$n من $of$found"
                st == St.HERE -> "الآن · ${addresses(of)}"
                else -> "بعدها · ${addresses(of)}"
            }
        }
        Stop(r.id, r.name, st, n, of, ok, say, hosts)
    }

    internal fun sameDay(a: Long, b: Long): Boolean {
        fun d(t: Long) = Calendar.getInstance().apply { timeInMillis = t }.let { it[Calendar.YEAR] * 1000 + it[Calendar.DAY_OF_YEAR] }
        return d(a) == d(b)
    }

    // ---------- الواي فاي ----------

    /** مجموعة واي فاي: [items] = المعروف فيها من قبل، و[of] = الطريق ده تبع أنهي عنوان فيها (null = مش منها). [off] = سبب إنها برّه البحث */
    class Group(val id: String, val name: String, val items: List<String>, val off: String = "", val of: (WifiWay) -> String?)

    fun groups(mine: List<String>, own: List<String>, ports: List<Int>, ips: List<String>, udpOnly: Boolean): List<Group> {
        val udp = setOf(WifiHunterPlan.HY, WifiHunterPlan.AWG)
        fun names(id: String, name: String, l: List<String>) = l.toSet().let { s -> Group(id, name, l) { w -> w.site.takeIf { w.family in udp && it in s } } }
        val other = if (udpOnly) "خارج «Hysteria2 وAmneziaWG فقط»" else ""
        val taken = mine.toSet()
        return listOfNotNull(
            names("mine", "عناويني", mine),
            names("pop", "مواقع مشهورة", WifiHunterPlan.NAMES.filter { it !in taken }),
            Group("cf", "عناوين Cloudflare", ips, other) { w -> w.site.takeIf { w.family == WifiHunterPlan.CF } },
            // وأي اسم تاني البحث جابه بعد ما دول اتقاسوا ([WifiHunterPlan.spare])
            Group("more", "مواقع أوسع", WifiHunterPlan.MORE.filter { it !in taken }) { w -> w.site.takeIf { w.family in udp && it.isNotBlank() && it !in taken && it !in WifiHunterPlan.NAMES } },
            Group("own", "أسماء الخادم", own, other) { w -> w.site.takeIf { w.family == WifiHunterPlan.REALITY && it.isNotBlank() } }.takeIf { own.isNotEmpty() },
            Group("port", "منافذ مختلفة", ports.map(::port)) { w -> port(w.port).takeIf { w.family == WifiHunterPlan.HY && w.port != 443 } }.takeIf { ports.isNotEmpty() })
    }

    private fun port(p: Int) = if (p == 0) "تنقّل المنافذ" else ":$p"

    /** [book] = كل القياسات على الشبكة دي (المحفوظ + البحث الشغّال)، و[cur] = الطريق اللي بيتقاس دلوقتي */
    fun wifi(groups: List<Group>, book: List<SpeedBook.Entry>, cur: WifiWay?, now: Long): List<Stop> {
        val recent = book.filter { now - it.at in 0 until SpeedBook.RECENT_MS }
        // الطريق ممكن يبقى تبع محطتين (الموقع، والمنفذ) — «هنا» بتظهر على محطة الموقع
        val here = cur?.let { w -> groups.firstOrNull { it.of(w) != null }?.id }
        return groups.map { g ->
            val got = recent.mapNotNull { e -> g.of(e.way)?.let { it to e } }.groupBy({ it.first }, { it.second })
                .mapValues { (_, l) -> l.maxWith(compareBy<SpeedBook.Entry> { it.fast }.thenBy { it.mbps }) }
            val hosts = (got.map { (n, e) -> Host(n, if (e.fast) HuntLog.Res.OK else if (e.slow) HuntLog.Res.NO else null, e.mbps) }.sortedByDescending { it.mbps }) +
                g.items.filter { it !in got }.distinct().map { Host(it, null) }
            val ok = hosts.count { it.res == HuntLog.Res.OK }; val n = got.size
            val fast = when { ok == 0 -> "لا ناجح بعد"; ok == 1 -> "واحد ناجح"; ok == 2 -> "اثنان ناجحان"; ok <= 10 -> "$ok ناجحة"; else -> "$ok ناجحاً" }
            val st = when { g.off.isNotEmpty() && n == 0 -> St.OFF; hosts.isEmpty() -> St.EMPTY; g.id == here -> St.HERE; n > 0 && n >= hosts.size && g.id != "cf" -> St.DONE; else -> St.LATER }
            Stop(g.id, g.name, st, n, hosts.size, ok, when {
                st == St.OFF -> g.off
                st == St.EMPTY -> if (g.id == "mine") "أضف عناوينك، ويقيسها البحث" else "تُختار عند البحث"
                n == 0 -> "لم تُقَس بعد · ${hosts.size}"
                else -> "قيس $n من ${hosts.size} · $fast"
            }, hosts)
        }
    }

    // ---------- من الحفظ ----------

    /** الشبكة اللي خريطة فودافون بتعرضها: الحالية لو بيانات جوال (أو واي فاي بيحجب)، وإلا آخر شبكة جوال معروفة */
    fun cellNet(ctx: Context): String = NetworkMemory.current(ctx).first.let { k ->
        if (!WifiHunter.takes(ctx, k)) k else NetworkMemory.cellKey(ctx).takeIf { it != "cell:" } ?: TriedMethods.load(ctx).firstOrNull { it.netKey.startsWith("cell") }?.netKey ?: k }

    /** بيقرا من الحفظ ومن القاعدة المصرية، فبيتنادى من الخلفية */
    fun loadCell(ctx: Context, netKey: String): List<Stop> {
        val db = HuntRings.db(ctx)?.let { Db(HuntRings.dbToday(ctx, netKey), HuntRings.dbLimit(ctx, netKey), HuntRings.dbPos(ctx, netKey), it.hosts.size) }
        return cell(HuntRings.stations(ctx), HuntRings.off(ctx), HuntRings.finished(ctx, netKey), HuntLog.of(ctx, netKey), HuntRings.current(ctx, netKey)?.id, System.currentTimeMillis(), db)
    }

    /** سطور «التقرير الشامل»: كل محطة وحالتها، واللي اشتغل فيها. من غير عناوين Cloudflare نفسها (أرقام) */
    fun report(ctx: Context, serverKey: String?): String = buildString {
        fun l(title: String, stops: List<Stop>) { appendLine("--- $title ---"); stops.forEachIndexed { i, s ->
            appendLine("${i + 1}. ${s.name}: ${s.say}" + s.hosts.filter { it.res == HuntLog.Res.OK && AddressPool.v4(it.name) == null }.take(5).joinToString("، ") { it.name }.let { if (it.isEmpty()) "" else " ($it)" }) } }
        l("خريطة مستكشف المسارات: فودافون", loadCell(ctx, cellNet(ctx)))
        val k = NetworkMemory.current(ctx).first
        if (WifiHunter.handles(k)) l("خريطة مستكشف المسارات: الواي فاي", loadWifi(ctx, serverKey, k, WifiHunter.udpOnly(ctx)))
    }.trimEnd()

    fun loadWifi(ctx: Context, serverKey: String?, netKey: String, udpOnly: Boolean): List<Stop> {
        val s = WifiHunter.state.value.takeIf { it.netKey == netKey }
        val now = System.currentTimeMillis()
        val live = s?.takeIf { it.running }?.all.orEmpty()
        val book = SpeedBook.merge(SpeedBook.load(ctx, netKey), SpeedBook.of(live, now), now)
        val k = serverKey?.let { WifiHunter.known(ctx, it) }
        return wifi(groups(HuntRings.mine(ctx), k?.names.orEmpty(), k?.ports.orEmpty(), if (k?.cf == true) ServerTester.CF_IPS else emptyList(), udpOnly), book, s?.takeIf { it.running }?.now, now)
    }
}
