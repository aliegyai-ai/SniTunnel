package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.AwgPresets
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile

/** عائلة الطريق — ولكل عائلة لون واحد في كل الشاشات ([com.redteam.snitunnel.ui.components.look]) */
enum class WayFamily(val label: String) {
    CF("Cloudflare"), HY("Hysteria2"), AWG("AmneziaWG"), DIRECT("مباشر");

    companion object {
        fun of(p: ServerProfile): WayFamily = when {
            p.protocol.isHysteria -> HY
            p.protocol.isAwg -> AWG
            ConnectionHunter.isCfRoute(p) || p.plProxy.isNotBlank() && p.protocol.usesProxy && AddressPool.isCloudflare(p.plProxy.substringBefore(':').trim()) -> CF
            else -> DIRECT
        }

        fun of(w: WifiWay): WayFamily = when (w.family) { WifiHunterPlan.HY -> HY; WifiHunterPlan.AWG -> AWG; WifiHunterPlan.CF -> CF; else -> DIRECT }
    }
}

/** الرف اللي الطريق فيه */
enum class WayShelf { WIFI, CELL, OFF }

/** [ON] متصل بها الآن · [OK] تعمل (قياس أو تأكيد من أقل من 6 ساعات) · [PAST] نجحت قبل كده · [PART] جزئياً · [NEW] لسه ماتجرّبتش هنا · [OFF] متوقفة */
enum class WayState { ON, OK, PAST, PART, NEW, OFF }

/**
 * طريق واحد زي ما مكان واحد شافه (نتيجة الواي فاي، أو المجرَّبة، أو المحفوظات). [MyWays.merge] بيجمع المكرر منهم.
 * [net] = مفتاح الشبكة، فاضي = لسه ماتجرّبش على أي شبكة. [from] = مين لقاه، و[rank]: الأقل بيكسب لو نفس الطريق جه من كذا مكان.
 */
data class WaySeen(
    val profile: ServerProfile, val net: String, val netLabel: String, val from: String, val rank: Int,
    val okAt: Long = 0, val deadAt: Long = 0, val mbps: Double = 0.0, val note: String = "", val partAt: Long = 0,
    val wifiId: String? = null, val sig: String? = null, val profileId: String? = null, val baseName: String = ""
)

/** سطر في صفحة «طرقي» */
data class MyWay(
    val key: String, val shelf: WayShelf, val family: WayFamily, val kind: String, val addr: String, val autoName: String, val name: String,
    val state: WayState, val mbps: Double, val okAt: Long, val deadAt: Long, val from: String, val net: String, val netLabel: String, val note: String,
    /** شغّالة كمان على الرف التاني */
    val both: Boolean, val here: Boolean, val seen: List<WaySeen>
) {
    val id get() = "$shelf|$key"
    val profile get() = seen.first().profile
    /** أرقام الطرق المحفوظة اللي هي نفس الطريق ده (أكتر من واحد = نسخ مكررة اتجمعت في سطر) */
    val profileIds get() = seen.mapNotNull { it.profileId }.distinct()
    val title get() = "$name · $kind"
}

/**
 * 2.99.60 — صفحة «طرقي» (طلب علي، problems.md #121): كل الطرق اللي التطبيق يعرفها كانت متفرقة في 3 أماكن (نتيجة مستكشف الواي فاي، و«المجرَّبة»،
 * و«الخوادم») وبتتكرر بينهم. هنا بتتجمع في 3 رفوف، ونفس الطريق على نفس الشبكة = سطر واحد. مفيش حاجة بتتنقل ولا بتتمسح من أماكنها:
 * التجميع وقت العرض بس، والاسم اللي المستخدم بيكتبه محفوظ لوحده ([rename]).
 */
object MyWays {
    // ---------- المنطق (صافي) ----------

    /** نوع الطريق جوه عائلته: «WS» و«HTTP/3» و«Reality» و«SSH-TLS»… */
    fun kind(p: ServerProfile): String = when {
        p.protocol.isHysteria -> "Hysteria2"
        p.protocol.isAwg -> "AmneziaWG"
        p.protocol == ProtocolType.TROJAN -> "Trojan"
        p.protocol == ProtocolType.VMESS -> "VMess"
        p.protocol == ProtocolType.SHADOWSOCKS -> "Shadowsocks"
        p.protocol.isXray && p.vSecurity.equals("reality", true) -> "Reality"
        p.protocol.isXray && p.vAlpn.trim() == "h3" -> "HTTP/3"
        p.protocol.isXray -> when (p.vNetwork.ifBlank { "ws" }) { "xhttp" -> "XHTTP"; "grpc" -> "gRPC"; else -> p.vNetwork.ifBlank { "ws" }.uppercase() }
        else -> p.protocol.label.substringBefore(' ')
    }

    /** (الموقع أو العنوان، المنفذ). الموقع = الاسم اللي الشبكة بتشوفه؛ وفي Cloudflare = العنوان اللي بندخل منه */
    fun entry(p: ServerProfile): Pair<String, String> = when {
        p.protocol.isHysteria -> p.hySni.trim() to p.hyHop.trim().ifBlank { "${p.hyPort}" }
        p.protocol.isAwg -> when (p.awgI1Mode) {
            AwgPresets.SNI -> p.awgI1Sni.trim(); AwgPresets.YOUTUBE -> "youtube.com"; AwgPresets.VODAFONE -> "web.vodafone.com.eg"; else -> p.awgEndpoint.substringBeforeLast(':').trim()
        } to p.awgEndpoint.substringAfterLast(':', "").trim()
        p.protocol.isXray && p.vSecurity.equals("reality", true) -> p.vSni.trim() to "${p.vPort}"
        p.protocol.isXray -> p.vServer.trim() to "${p.vPort}"
        p.protocol.usesProxy && p.plProxy.isNotBlank() -> p.plProxy.substringBefore(':').trim() to p.plProxy.substringAfter(':', "80").trim()
        p.protocol.usesTls -> p.plSni.trim().ifBlank { p.plHost.trim() } to "${p.plPort}"
        p.protocol.sshMode != null -> p.plHost.trim() to "${p.plPort}"
        p.protocol == ProtocolType.SSH_WS -> p.wsUrl.substringAfter("://").substringBefore('/').trim() to ""
        else -> p.serverIp.trim() to "${p.port}"
    }

    fun addr(p: ServerProfile): String = entry(p).let { (h, port) -> if (port.isBlank()) h else "$h:$port" }

    /** الخادم اللي ورا الطريق: نفس الموقع والمنفذ على خادمين = طريقين */
    private fun server(p: ServerProfile): String = when {
        p.protocol.isHysteria -> p.hyServer
        p.protocol.isAwg -> p.awgEndpoint.substringBeforeLast(':')
        p.protocol.isXray && p.vSecurity.equals("reality", true) -> p.vServer
        p.protocol.isXray -> p.vHost.ifBlank { p.vSni }
        p.protocol.sshMode != null -> p.plHost
        else -> p.serverIp
    }.trim().lowercase()

    /** نفس المفتاح = نفس الطريق، مهما كان محفوظ فين أو اتلقى إزاي (التقنيات الصغيرة زي Fragment مش طريق جديد) */
    fun key(p: ServerProfile): String = "${kind(p)}|${addr(p).lowercase()}|${server(p)}"

    /** اسم سهل من عنوان الطريق: «يوتيوب»، «Cloudflare»، «خادمي» */
    fun autoName(p: ServerProfile): String {
        val site = entry(p).first
        val own = setOf(p.vHost, p.plHost, p.hyServer, p.vServer.takeIf { p.vSecurity.equals("reality", true) }.orEmpty(), p.serverIp).map { it.trim().lowercase() }
        return when {
            WayFamily.of(p) == WayFamily.CF && WayNames.isIp(site) -> "Cloudflare"
            site.isBlank() || site.equals("auto", true) || WayNames.isIp(site) || site.lowercase() in own -> "خادمي"
            else -> WayNames.of(site).ifBlank { "خادمي" }
        }
    }

    private fun shelfOf(net: String) = when { net.startsWith("wifi") || net == "eth" -> WayShelf.WIFI; net.startsWith("cell") -> WayShelf.CELL; else -> null }

    /**
     * [now] = الشبكة الحالية (اللي لسه ماتجرّبش بيتحط على رفها)، و[wifi]/[cell] = الشبكة اللي كل رف بيعرضها. [live] = مفاتيح الطرق المتصلة دلوقتي وسرعتها اللحظية.
     * طريق واقف على شبكة وشغّال على التانية بيظهر في الشغّالة بس؛ وواقف في كل مكان ← «متوقفة»، مرة واحدة.
     */
    fun merge(seen: List<WaySeen>, now: String, wifi: String, cell: String, names: Map<String, String>, live: Map<String, Double>, at: Long): List<MyWay> {
        val rows = ArrayList<MyWay>()
        for ((key, all) in seen.groupBy { key(it.profile) }) {
            val p0 = all.minBy { it.rank }.profile
            val auto = all.minBy { it.rank }.let { s -> s.baseName.ifBlank { autoName(p0) } }
            fun row(shelf: WayShelf, l: List<WaySeen>, here: Boolean): MyWay {
                val s = l.sortedWith(compareBy<WaySeen> { it.rank }.thenByDescending { it.okAt })
                val ok = s.maxOf { it.okAt }; val dead = s.maxOf { it.deadAt }; val part = s.maxOf { it.partAt }; val on = key in live && here
                val mbps = if (on) live.getValue(key).takeIf { it > 0 } ?: s.maxOf { it.mbps } else s.filter { it.mbps > 0 }.maxByOrNull { it.okAt }?.mbps ?: 0.0
                val st = when {
                    on -> WayState.ON
                    dead > ok && dead >= part -> WayState.OFF
                    ok > 0 && ok >= part -> if (here && (at - ok < TriedMethods.LIVE_MS || mbps > 0)) WayState.OK else WayState.PAST
                    part > 0 -> WayState.PART
                    else -> WayState.NEW
                }
                return MyWay(key, shelf, WayFamily.of(p0), kind(p0), addr(p0), auto, names[key]?.takeIf { it.isNotBlank() } ?: auto, st, mbps, maxOf(ok, part), dead, s.first().from,
                    s.first().net, s.first().netLabel, s.firstOrNull { it.note.isNotBlank() }?.note.orEmpty(), false, here, s)
            }
            val tried = all.filter { it.net.isNotBlank() }
            val made = listOf(WayShelf.WIFI to wifi, WayShelf.CELL to cell).mapNotNull { (shelf, main) ->
                val l = tried.filter { shelfOf(it.net) == shelf }
                if (l.isEmpty()) return@mapNotNull null
                // النتيجة على الشبكة اللي الرف بيعرضها بتكسب، واللي من شبكة تانية بيظهر بس لو مفيش غيره
                val own = l.filter { it.net == main }
                row(shelf, own.ifEmpty { l }, own.isNotEmpty())
            }
            val good = made.filter { it.state != WayState.OFF }
            val rest = all.filter { it !in tried }
            // نسخ المحفوظات من نفس الطريق بتتلم على السطر الشغّال (عشان الحذف والتعديل يلاقوها)
            fun full(w: MyWay) = w.copy(seen = (w.seen + all).distinct())
            rows += when {
                good.isNotEmpty() -> good.map { full(it).copy(both = good.size > 1) }
                made.isNotEmpty() -> listOf(full(made.maxBy { it.deadAt }).copy(shelf = WayShelf.OFF))
                else -> listOf(row(if (key in live) shelfOf(now) ?: WayShelf.WIFI else shelfOf(now) ?: WayShelf.WIFI, rest, true))
            }
        }
        return rows.sortedWith(compareBy<MyWay> { ORDER.indexOf(it.state) }.thenByDescending { it.mbps }.thenByDescending { maxOf(it.okAt, it.deadAt) }.thenBy { it.title })
    }
    private val ORDER = listOf(WayState.ON, WayState.OK, WayState.PAST, WayState.PART, WayState.NEW, WayState.OFF)

    /** مجموعة البحث اللي مستكشف الواي فاي لقى فيها الطريق */
    internal fun wifiGroup(w: WifiWay, mine: List<String>): String = when {
        w.family == WifiHunterPlan.CF -> "عناوين Cloudflare"
        w.site.isBlank() -> "الاسم المكتوب على الخادم"
        w.site in mine -> "عناويني"
        w.site in WifiHunterPlan.NAMES -> "مواقع مشهورة"
        w.family == WifiHunterPlan.REALITY -> "أسماء الخادم"
        else -> "مواقع أوسع"
    } + if (w.family == WifiHunterPlan.HY && w.port != 443) "، بمنفذ مختلف" else ""

    // ---------- الجمع من أماكن الحفظ ----------

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    const val PREF = "way_names"

    private fun names(ctx: Context): Map<String, String> = sp(ctx).all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    /** [name] فاضي أو زي الاسم التلقائي = يرجع للتلقائي */
    fun rename(ctx: Context, w: MyWay, name: String) {
        val n = name.trim().take(40)
        sp(ctx).edit().apply { if (n.isBlank() || n == w.autoName) remove(w.key) else putString(w.key, n) }.apply()
    }

    /** الاسم اللي يظهر لطريقة محفوظة في أي شاشة */
    fun nameOf(ctx: Context, p: ServerProfile): String = names(ctx)[key(p)]?.takeIf { it.isNotBlank() } ?: ownName(p).ifBlank { autoName(p).let { n -> if (n == CF_NAME) "$n ${numbers(ctx, listOf(key(p)))[key(p)]}" else n } }

    // 2.99.73 (#143): سطور كتير كان اسمها «Cloudflare» ومفيش فرق غير العنوان ← كل طريق ياخد رقم ثابت، مايتغيّرش مع السرعة أو الترتيب
    private const val CF_NAME = "Cloudflare"
    const val PREF_NUM = "way_numbers"

    /** [have] = الأرقام المحفوظة. كل مفتاح جديد ياخد أول رقم فاضي؛ و[only] = المفاتيح دي بس هي الموجودة (اللي اتمسح رقمه بيفضى) */
    internal fun number(keys: List<String>, have: Map<String, Int>, only: Boolean): Map<String, Int> {
        val out = LinkedHashMap(if (only) have.filterKeys { it in keys.toSet() } else have)
        val used = out.values.toHashSet(); var next = 1
        for (k in keys) if (k !in out) { while (next in used) next++; out[k] = next; used += next }
        return out
    }

    @Synchronized private fun numbers(ctx: Context, keys: List<String>, only: Boolean = false): Map<String, Int> {
        val p = ctx.applicationContext.getSharedPreferences(PREF_NUM, Context.MODE_PRIVATE)
        val have = p.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()
        val now = number(keys, have, only)
        if (now != have) p.edit().apply { (have.keys - now.keys).forEach { remove(it) }; now.forEach { (k, n) -> if (have[k] != n) putInt(k, n) } }.apply()
        return now
    }

    private fun numbered(ctx: Context, ways: List<MyWay>): List<MyWay> {
        val auto = ways.filter { it.autoName == CF_NAME }
        val n = numbers(ctx, auto.map { it.key }.distinct(), only = true)
        return ways.map { w -> if (w.autoName != CF_NAME) w else "$CF_NAME ${n[w.key]}".let { a -> w.copy(autoName = a, name = if (w.name == CF_NAME) a else w.name) } }
    }

    /** اسم كتبه المستخدم بنفسه في «تعديل» أو جه في رابط. أسماء التطبيق نفسه (خادمي · …، مجرَّبة · …) مش بتتعرض: مافيهاش هو بتاع إيه */
    private fun ownName(p: ServerProfile): String {
        val n = p.name.trim()
        // 2.99.70 (#137): «auto» اسم مش مفيد (وضع تلقائي من إعداد الخادم) ← يتعامل زي ما مفيش اسم، ويطلع «خادمي»
        val app = listOf(MyServer.PREFIX, TriedMethods.PREFIX, ConnectionHunter.HUNTER_PREFIX).any { n.startsWith(it.trim()) } || n == "خادم جديد" || n.equals("auto", true)
        return if (app) "" else n.removeSuffix("(copy)").trim().take(40)
    }

    data class Nets(val now: String, val wifi: String, val wifiLabel: String, val cell: String, val cellLabel: String)

    private fun nets(ctx: Context, tried: List<TriedMethods.Entry>): Nets {
        val (now, label) = NetworkMemory.current(ctx)
        val wifi = if (WifiHunter.handles(now)) now else WifiHunter.lastNet(ctx) ?: tried.firstOrNull { it.netKey.startsWith("wifi") }?.netKey ?: "wifi"
        val cell = if (now.startsWith("cell")) now else NetworkMemory.cellKey(ctx).takeIf { it != "cell:" } ?: tried.firstOrNull { it.netKey.startsWith("cell") }?.netKey ?: "cell:"
        fun short(k: String) = k.substringAfter(':', "")
        return Nets(now, wifi, if (wifi == now) label.removePrefix("Wi-Fi · ").takeIf { it != "Wi-Fi" }.orEmpty() else short(wifi), cell, if (cell.contains("vodafone", true) || cell.contains("فودافون")) "فودافون" else "بيانات الجوال")
    }

    data class Page(val ways: List<MyWay> = emptyList(), val nets: Nets = Nets("", "", "", "", "بيانات الجوال")) { operator fun get(s: WayShelf) = ways.filter { it.shelf == s } }

    /** كل الطرق من كل الأماكن. بيقرا من الحفظ، فبيتنادى من الخلفية */
    fun load(ctx: Context): Page {
        val app = ctx.applicationContext; val at = System.currentTimeMillis()
        val tried = TriedMethods.load(app); val n = nets(app, tried)
        val seen = ArrayList<WaySeen>()
        // 1) نتيجة مستكشف الواي فاي: المقبولة والأولى. 2.99.63: عنوان Cloudflare = سطر واحد بأسرع طريق عليه، واللي شغّال دلوقتي
        val on = TeamBridge.view.value?.lanes?.map { it.way.id }.orEmpty()
        val mine = HuntRings.mine(app)
        WifiHunter.saved(app, n.wifi)?.let { s ->
            val made = WifiHunter.profiles(app, s)
            val top = WifiHunterMath.onePer(s.rows).map { it.way.id }.toSet()
            s.rows.filterIndexed { i, r -> i == 0 && r.ok || r.accepted && (r.way.addr == WifiWay.SERVER || r.way.id in top || r.way.id in on) }.forEach { r ->
                made[r.way.id]?.let { seen += WaySeen(it, n.wifi, n.wifiLabel, "مستكشف الواي فاي، مجموعة ${wifiGroup(r.way, mine)}", 0, okAt = maxOf(r.at, 1), mbps = r.mbps, wifiId = r.way.id) }
            }
        }
        // 2) اللي نجحت أو وقفت على أي شبكة
        tried.forEach { e ->
            val who = if (shelfOf(e.netKey) == WayShelf.WIFI) "مستكشف الواي فاي" else "مستكشف فودافون"
            val from = when {
                e.ring.isNotBlank() && e.ring != "الواي فاي" -> "$who، مجموعة ${e.ring}"
                e.isNew || e.partialAt > 0 -> who
                else -> "اتصال ثبت عليها"
            }
            seen += WaySeen(e.profile, e.netKey, e.netLabel, from, if (e.isNew) 1 else 2, okAt = if (e.count > 0) maxOf(e.lastAt, e.liveAt) else e.liveAt, deadAt = e.deadAt,
                note = if (e.partialAt > maxOf(e.liveAt, 0)) e.partialNote.ifBlank { "تعمل جزئياً" } else "", partAt = e.partialAt, sig = e.sig)
        }
        // 3) المحفوظات: الطرق الأساسية من الخادم، واللي المستخدم ضافها، واللي التطبيق جهّزها للاتصال
        ProfileStore.get(app).profiles.value.filter { it.protocol.implemented }.forEach { p ->
            val server = p.name.startsWith(MyServer.PREFIX); val made = p.name.startsWith(TriedMethods.PREFIX) || p.name.startsWith(ConnectionHunter.HUNTER_PREFIX)
            val base = WaySeen(p, "", "", if (server) "من خادمك (الإعداد الأساسي)" else if (made) "مستكشف التطبيق" else "أضفتها أنت", if (server) 4 else if (made) 5 else 3, profileId = p.id, baseName = ownName(p))
            val where = listOf(n.wifi, n.cell).mapNotNull { k ->
                val st = NetworkMemory.stat(app, p.id, k)
                // الطريقة الأساسية بتتسجّل عليها نتايج كل أسمائها، فمحاولات مستكشف المسارات مش دليل عليها هي
                if (!st.tried) null else base.copy(net = k, netLabel = if (k == n.wifi) n.wifiLabel else n.cellLabel, okAt = st.lastOkAt, deadAt = if (NetworkMemory.isDead(app, p.id, k)) st.lastFailAt else 0)
                    .takeIf { it.okAt > 0 || it.deadAt > 0 }
            }
            seen += where.ifEmpty { listOf(base) }
        }
        return Page(numbered(app, merge(seen, n.now, n.wifi, n.cell, names(app), liveKeys(app), at)), n)
    }

    /** مفاتيح الطرق المتصلة دلوقتي ← السرعة اللحظية (0 = مش معروفة) */
    private fun liveKeys(ctx: Context): Map<String, Double> {
        if (VpnStateHolder.status.value != VpnStatus.CONNECTED) return emptyMap()
        TeamBridge.view.value?.let { t ->
            val by = WifiHunter.saved(ctx, NetworkMemory.current(ctx).first)?.let { WifiHunter.profiles(ctx, it) }.orEmpty()
            return t.lanes.filter { it.ok }.mapNotNull { r -> by[r.way.id]?.let { key(it) to r.rated } }.toMap()
        }
        return VpnStateHolder.runningKey.value.takeIf { it.isNotBlank() }?.let { mapOf(it to 0.0) }.orEmpty()
    }

    // ---------- الأفعال ----------

    /** يجهّز الطريق في المحفوظات ويخليه النشط، وبيرجّع رقمه (null = بيتوصّل من مستكشف الواي فاي على طول) */
    private fun ready(ctx: Context, w: MyWay): String {
        val store = ProfileStore.get(ctx)
        w.profileIds.firstOrNull { store.get(it) != null }?.let { store.setActive(it); return it }
        val e = w.seen.firstOrNull { it.sig != null }?.sig?.let { s -> TriedMethods.load(ctx).firstOrNull { it.sig == s } }
        // «المجرَّبة»: النسخ التانية من نفس الطريق بتبقى احتياطي له، زي ما كان
        if (e != null) TriedMethods.routes(TriedMethods.load(ctx)).firstOrNull { r -> r.variants.any { it.sig == e.sig } }?.let { r ->
            return TriedMethods.prepare(ctx, r.copy(variants = listOf(e) + r.variants.filter { it.sig != e.sig }))
        }
        return TriedMethods.prepare(ctx, w.profile.copy(name = w.title))
    }

    /** يخلّيها الطريقة المختارة. true = مستكشف الواي فاي بدأ الاتصال بنفسه؛ false = الشاشة تعيد الاتصال بالنشطة */
    fun choose(ctx: Context, w: MyWay): Boolean {
        val id = w.seen.firstOrNull { it.wifiId != null && it.net == NetworkMemory.current(ctx).first }?.wifiId
        if (id != null && WifiHunter.connect(ctx, id)) return true
        ready(ctx, w); WifiHunter.userPicked(ctx)
        return false
    }

    /** «ثبّتها»: التطبيق يحاول عليها وحدها. بيرجّع رقم المثبّتة */
    fun pin(ctx: Context, w: MyWay): String = ready(ctx, w).also { ProfileStore.get(ctx).pin(it); WifiHunter.userPicked(ctx); AppLog.i("Ways", "ثُبّتت: ${w.title}") }

    /** يحذفها من كل أماكنها (نسخها المكررة كمان) */
    fun delete(ctx: Context, w: MyWay) {
        val store = ProfileStore.get(ctx)
        w.profileIds.forEach { store.delete(it) }
        w.seen.mapNotNull { it.sig }.distinct().forEach { TriedMethods.remove(ctx, it) }
        w.seen.filter { it.wifiId != null }.forEach { WifiHunter.forget(ctx, it.net, it.wifiId!!) }
        sp(ctx).edit().remove(w.key).apply()
    }

    /** سطور «التقرير الشامل»: الأسماء والأنواع والحالة، من غير مفاتيح */
    fun report(ctx: Context): String = load(ctx).let { pg ->
        "--- طرقي ---\n" + WayPrune.report(ctx) + "\n" + WayShelf.entries.joinToString("\n") { s ->
            val l = pg[s]
            "[${when (s) { WayShelf.WIFI -> "الواي فاي"; WayShelf.CELL -> pg.nets.cellLabel; WayShelf.OFF -> "متوقفة" }}] ${l.size}" + l.take(10).joinToString("") { w ->
                "\n• ${w.title} · ${w.addr} · ${w.state}" + (if (w.mbps > 0) " · ${"%.1f".format(java.util.Locale.US, w.mbps)} Mbps" else "") + " · ${w.from}" }
        }
    }
}
