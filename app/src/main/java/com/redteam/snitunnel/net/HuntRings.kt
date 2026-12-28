package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 2.77 «دوائر البحث» (طلب علي 2026-12-16): مستكشف المسارات بيبدأ بدايرة صغيرة ويوسّع —
 * فودافون ← خدمات مرتبطة بيها ← الاتصالات المصرية ← مواقع مصرية ← حكومية ← عربية ← اتصالات عربية ← عالمية ← البحث الواسع القديم.
 *
 * - القايمة في assets/hunt_rings.json (تتعدّل من غير كود). الترتيب في الملف = ترتيب البحث.
 * - لكل شبكة: الدايرة اللي خلصت مابتتعادش 24 ساعة، فالبحث بيكمّل من الدايرة اللي بعدها.
 * - حد يومي 300 ميجا لكل شبكة (كان 50؛ 2.99.52 بيتحسب بالبايتات الحقيقية): بعده مستكشف المسارات بيستنى لحد بكرة أو لما الشبكة تتغيّر.
 * - Cloudflare: الموقع بيتجرّب كعنوان بس لو فعلاً على Cloudflare (DNS على الموبايل) — النتيجة بتتحفظ 7 أيام.
 * - 2.90 (طلب علي): «عناويني» ([MINE]) — عناوين بيضيفها علي من التطبيق، أول دايرة خالص. وأي دايرة تتقفل أو تتفتح
 *   من صفحة «عناوين البحث». و«القاعدة المصرية» ([DB]) — آلاف الأسماء المصرية (assets/eg_hosts.json.gz، بيتبني في CI
 *   بـ .github/scripts/build_eg_hosts.py): كل جولة عيّنة [DB_SAMPLE] اسم بالترتيب (الأهم الأول)، و(2.92) دور [DB_TURN] جولات وحد يومي [dbLimit] (2.90: كان 5
 *   جولات في اليوم وخلاص)، عشان الدواير اللي بعدها تاخد دورها؛ واليوم اللي بعده بيكمّل من مكان ما وقف.
 */
object HuntRings {
    private const val TAG = "HuntRings"
    private const val PREF = "hunt_rings"

    data class Ring(val id: String, val name: String, val hosts: List<String>)

    /** الدايرة الأخيرة: البحث الواسع القديم (عناوين Cloudflare عشوائية + الدفتر + CloudflareSpeedTest) */
    const val WIDE = "wide"
    /** حد البحث اليومي لكل شبكة */
    const val DAY_BUDGET = 300L * 1024 * 1024
    /** الدايرة اللي خلصت على شبكة مابتتعادش قبل كده */
    const val EXHAUST_MS = 24 * 3600_000L
    /** UDP (أسماء التمويه): عيّنة الأول، والباقي بس لو حاجة من العيّنة نجحت */
    const val UDP_SAMPLE = 3
    const val UDP_DEEP_MAX = 15
    /** التعمّق حوالين عنوان Cloudflare عدّى المصافحة */
    const val CF_DEEP_MAX = 24
    private const val CF_TTL = 7 * 24 * 3600_000L

    @Volatile private var cache: List<Ring>? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 2.81: «الدائرة صفر» — خدمات التطبيقات المتسطّبة على الموبايل ([PhoneRing])، قبل كل الدواير */
    const val PHONE = "phone"
    /** 2.90: عناوين بيضيفها علي — قبل كل الدواير */
    const val MINE = "mine"
    /** 2.90: القاعدة المصرية الكبيرة */
    const val DB = "eg_db"
    const val DB_SAMPLE = 40
    /** 2.92: الدور: 5 جولات (200 اسم) وبعدين القاعدة بتسيب الدور للدواير اللي بعدها [DB_COOLDOWN_MS] — وترجع تكمّل
     *  لحد الحد اليومي ([dbPerDay]). قبل كده (2.90/2.91) كان 5 جولات في اليوم وخلاص (200 اسم) — علي: «ليه كل يوم 200 بس». */
    const val DB_TURN = 5
    const val DB_COOLDOWN_MS = 15 * 60_000L
    /** «أسماء في اليوم» من القاعدة: [DB_AUTO] = بلا حد على الواي فاي و[DB_AUTO_CELL] على داتا الموبايل */
    const val DB_AUTO = 0
    const val DB_UNLIMITED = -1
    const val DB_AUTO_CELL = 600
    val DB_PER_DAY_CHOICES = listOf(DB_AUTO, 200, 600, 1000, DB_UNLIMITED)
    /** بعد الدايرة دي في الترتيب */
    private const val DB_AFTER = "eg_gov"

    /** كل الدواير بالترتيب (المقفولة مش فيها) */
    fun all(ctx: Context): List<Ring> = allWithOff(ctx).filter { it.id !in off(ctx) }

    /** كل الدواير حتى المقفولة */
    fun allWithOff(ctx: Context): List<Ring> {
        val mine = mine(ctx)
        val phone = PhoneRing.hosts(ctx)
        return (if (mine.isEmpty()) emptyList() else listOf(Ring(MINE, "عناويني", mine))) +
            (if (phone.isEmpty()) emptyList() else listOf(Ring(PHONE, "خدمات تطبيقاتك", phone))) + fileRings(ctx)
    }

    // ---------- 2.90: «عناويني» ----------

    private val HOST_RE = Regex("^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")

    /** «https://www.x.com.eg/path» أو «x.com.eg:443» أو IP ← الاسم/العنوان بس. null = مش عنوان */
    fun clean(raw: String): String? {
        var h = raw.trim().lowercase().removePrefix("http://").removePrefix("https://").substringBefore('/').substringBefore('?')
        if (h.count { it == ':' } == 1) h = h.substringBefore(':')
        h = h.trim('.', ' ')
        return h.takeIf { AddressPool.v4(it) != null || HOST_RE.matches(it) }
    }

    fun mine(ctx: Context): List<String> = runCatching {
        val a = org.json.JSONArray(sp(ctx).getString("mine", "[]"))
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    /** بيضيف ويرجّع عدد الجديد. الدايرة بترجع متاحة على كل الشبكات (عشان الجديد يتجرّب) */
    @Synchronized
    fun addMine(ctx: Context, raw: String): Int {
        val old = mine(ctx)
        val add = raw.split(Regex("[\\s,;،]+")).mapNotNull { clean(it) }.filter { it !in old }.distinct()
        if (add.isEmpty()) return 0
        saveMine(ctx, (old + add).take(MINE_MAX))
        unexhaustEverywhere(ctx, MINE)
        AppLog.i(TAG, "عناويني: أُضيف ${add.size} عنواناً")
        return add.size
    }

    @Synchronized
    fun removeMine(ctx: Context, host: String) = saveMine(ctx, mine(ctx) - host)

    @Synchronized
    fun clearMine(ctx: Context) = saveMine(ctx, emptyList())

    private fun saveMine(ctx: Context, list: List<String>) {
        sp(ctx).edit().putString("mine", org.json.JSONArray(list).toString()).apply()
    }

    private const val MINE_MAX = 5000
    /** «عناويني» أكبر من كده بتتجرّب على دفعات */
    private const val MINE_ROUND = 60

    // ---------- 2.90: تشغيل/إيقاف الدواير ----------

    fun off(ctx: Context): Set<String> = sp(ctx).getStringSet("off", emptySet()) ?: emptySet()

    @Synchronized
    fun setOn(ctx: Context, id: String, on: Boolean) {
        if (id == WIDE) return
        val now = off(ctx).toMutableSet()
        if (on) now -= id else now += id
        sp(ctx).edit().putStringSet("off", now).apply()
    }

    private fun unexhaustEverywhere(ctx: Context, id: String) {
        val e = sp(ctx).edit()
        sp(ctx).all.keys.filter { it.startsWith("st_") }.forEach { k ->
            runCatching {
                val o = JSONObject(sp(ctx).getString(k, "{}") ?: "{}")
                o.optJSONObject("ex")?.remove(id)
                e.putString(k, o.toString())
            }
        }
        e.apply()
    }

    // ---------- 2.90: القاعدة المصرية ----------

    data class DbHost(val host: String, val cat: String, val cf: Boolean)
    data class Db(val built: String, val hosts: List<DbHost>)

    @Volatile private var dbCache: Db? = null
    @Volatile private var dbLoaded = false

    /** null = الملف مش موجود في النسخة دي (بناء محلي أو فشل CI) */
    fun db(ctx: Context): Db? {
        if (dbLoaded) return dbCache
        synchronized(this) {
            if (dbLoaded) return dbCache
            dbCache = runCatching {
                // ⚠ 2.90.2: Gradle بيفك أي asset اسمه *.gz وبيشيل الامتداد ← في الـ APK اسمها eg_hosts.json (نص عادي).
                // 2.90.0/2.90.1 كانت بتدوّر على eg_hosts.json.gz فكانت بتقول «غير موجودة» (صورة علي 2026-12-16).
                val txt = runCatching { ctx.assets.open("eg_hosts.json").bufferedReader(Charsets.UTF_8).use { it.readText() } }
                    .getOrElse { java.util.zip.GZIPInputStream(ctx.assets.open("eg_hosts.json.gz")).bufferedReader(Charsets.UTF_8).use { it.readText() } }
                val o = JSONObject(txt)
                val cats = o.getJSONArray("cats").let { a -> (0 until a.length()).map { a.getString(it) } }
                val h = o.getJSONArray("h")
                Db(o.optString("built"), (0 until h.length()).map { i ->
                    val e = h.getJSONArray(i)
                    DbHost(e.getString(0), cats.getOrElse(e.optInt(1)) { "" }, e.optInt(2) == 1)
                })
            }.onFailure { AppLog.w(TAG, "القاعدة المصرية غير موجودة في هذه النسخة (${it.javaClass.simpleName})") }.getOrNull()
            dbLoaded = true
            return dbCache
        }
    }

    /** العيّنة الجاية على الشبكة دي (بتكمّل من مكان ما وقفت) */
    private fun dbSample(ctx: Context, netKey: String): List<String> {
        val d = db(ctx) ?: return emptyList()
        if (d.hosts.isEmpty()) return emptyList()
        val pos = (sp(ctx).getInt("dbpos_$netKey", 0)).let { if (it >= d.hosts.size) 0 else it }
        return d.hosts.drop(pos).take(DB_SAMPLE).map { it.host }
    }

    /** إعداد «أسماء في اليوم» ([DB_PER_DAY_CHOICES]) */
    fun dbPerDay(ctx: Context): Int = sp(ctx).getInt("db_per_day", DB_AUTO)
    fun setDbPerDay(ctx: Context, v: Int) = sp(ctx).edit().putInt("db_per_day", v).apply()

    /** الحد الفعلي على الشبكة دي (أسماء). [Int.MAX_VALUE] = بلا حد (حد الاستهلاك اليومي بس) */
    fun dbLimit(ctx: Context, netKey: String): Int = when (val v = dbPerDay(ctx)) {
        DB_AUTO -> if (netKey.startsWith("cell")) DB_AUTO_CELL else Int.MAX_VALUE
        DB_UNLIMITED -> Int.MAX_VALUE
        else -> v
    }

    /** أسماء القاعدة اللي اتجرّبت النهارده على الشبكة دي */
    fun dbToday(ctx: Context, netKey: String): Int =
        if (sp(ctx).getString("dbday_${netKey}_d", "") == today()) sp(ctx).getInt("dbday_$netKey", 0) * DB_SAMPLE else 0

    private const val DB_GO = 0
    private const val DB_TURN_OVER = 1
    private const val DB_DAY_OVER = 2

    /** الجولة على القاعدة خلصت: العيّنة الجاية. [DB_DAY_OVER] = الحد اليومي أو لفّت القاعدة كلها،
     *  [DB_TURN_OVER] = خلص الدور (تسيب الدواير اللي بعدها تشتغل)، [DB_GO] = كمّل */
    private fun dbAdvance(ctx: Context, netKey: String): Int {
        val d = db(ctx) ?: return DB_DAY_OVER
        val pos = sp(ctx).getInt("dbpos_$netKey", 0) + DB_SAMPLE
        val dayKey = "dbday_$netKey"
        val day = today()
        val rounds = if (sp(ctx).getString("${dayKey}_d", "") == day) sp(ctx).getInt(dayKey, 0) + 1 else 1
        val wrapped = pos >= d.hosts.size
        sp(ctx).edit().putInt("dbpos_$netKey", if (wrapped) 0 else pos).putString("${dayKey}_d", day).putInt(dayKey, rounds).apply()
        val limit = dbLimit(ctx, netKey)
        val dayOver = wrapped || rounds.toLong() * DB_SAMPLE >= limit
        AppLog.i(TAG, "القاعدة المصرية على $netKey: ${minOf(pos, d.hosts.size)} من ${d.hosts.size} · اليوم ${rounds * DB_SAMPLE}" +
            (if (limit == Int.MAX_VALUE) " (بلا حد)" else " من $limit") + if (dayOver) " — انتهت لليوم" else if (rounds % DB_TURN == 0) " — الدور للدوائر التالية" else "")
        return when {
            dayOver -> DB_DAY_OVER
            rounds % DB_TURN == 0 -> DB_TURN_OVER
            else -> DB_GO
        }
    }

    @Volatile private var dbCf: Set<String>? = null

    /** الاسم في القاعدة ومتعلّم إنه على Cloudflare (من CI) */
    fun dbIsCf(ctx: Context, host: String): Boolean {
        val set = dbCf ?: (db(ctx)?.hosts?.filter { it.cf }?.map { it.host }?.toHashSet() ?: emptySet<String>()).also { dbCf = it }
        return host in set
    }

    /** وصلت لفين في القاعدة على الشبكة دي */
    fun dbPos(ctx: Context, netKey: String) = sp(ctx).getInt("dbpos_$netKey", 0)

    private fun fileRings(ctx: Context): List<Ring> {
        cache?.let { return it }
        val list = runCatching {
            val txt = ctx.assets.open("hunt_rings.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val a = JSONObject(txt).getJSONArray("rings")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val h = o.optJSONArray("hosts")
                val hosts = if (h == null) emptyList()
                    else (0 until h.length()).map { h.getString(it).trim().lowercase() }.filter { it.isNotBlank() }.distinct()
                Ring(o.getString("id"), o.optString("name", o.getString("id")), hosts)
            }
        }.onFailure { AppLog.w(TAG, "تعذّرت قراءة دوائر البحث", it) }.getOrDefault(emptyList())
        var out = if (list.none { it.id == WIDE }) list + Ring(WIDE, "بحث واسع في Cloudflare", emptyList()) else list
        // 2.90: القاعدة المصرية بعد الحكومية (الأسماء الفعلية بتتاخد عيّنة في [current])
        if (db(ctx)?.hosts?.isNotEmpty() == true && out.none { it.id == DB }) {
            val i = out.indexOfFirst { it.id == DB_AFTER }.let { if (it < 0) out.indexOfFirst { r -> r.id == WIDE } - 1 else it }
            out = out.take(i + 1) + Ring(DB, "القاعدة المصرية", emptyList()) + out.drop(i + 1)
        }
        cache = out
        return out
    }

    /** 2.99.61: محطات الخريطة بالترتيب — «عناويني» دايماً أولهم حتى وهي فاضية، والمقفولة موجودة. الترقيم في كل الشاشات من هنا */
    fun stations(ctx: Context): List<Ring> = allWithOff(ctx).let { l -> if (l.any { it.id == MINE }) l else listOf(Ring(MINE, "عناويني", emptyList())) + l }
    private fun count(ctx: Context) = stations(ctx).size
    private fun position(ctx: Context, id: String) = stations(ctx).indexOfFirst { it.id == id } + 1
    fun nameOf(ctx: Context, id: String): String = all(ctx).firstOrNull { it.id == id }?.name.orEmpty()
    fun label(ctx: Context, r: Ring) = when (r.id) {
        DB -> "المجموعة ${position(ctx, r.id)} من ${count(ctx)}: ${r.name} (${r.hosts.size} اسماً من ${db(ctx)?.hosts?.size ?: 0})"
        else -> "المجموعة ${position(ctx, r.id)} من ${count(ctx)}: ${r.name}"
    }

    /** 2.99.61: أسماء زيادة لبحث الواي فاي لما أسماءه تتقاس كلها. مفيش مواقع شركات اتصالات ([WifiHunterPlan.NAMES]) */
    fun wifiNames(ctx: Context): List<String> = fileRings(ctx).filter { it.id in setOf("global", "arab_sites", "eg_sites") }.flatMap { it.hosts }.filter { AddressPool.v4(it) == null }.distinct()

    // ---------- حالة كل شبكة ----------

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private fun st(ctx: Context, netKey: String): JSONObject {
        val o = runCatching { JSONObject(sp(ctx).getString("st_$netKey", "{}") ?: "{}") }.getOrDefault(JSONObject())
        if (o.optString("day") != today()) { o.put("day", today()); o.put("spent", 0L) }
        if (o.optJSONObject("ex") == null) o.put("ex", JSONObject())
        return o
    }

    private fun save(ctx: Context, netKey: String, o: JSONObject) =
        sp(ctx).edit().putString("st_$netKey", o.toString()).apply()

    /** أول دايرة ماخلصتش على الشبكة دي في آخر 24 ساعة. null = كل الدواير خلصت */
    @Synchronized
    fun current(ctx: Context, netKey: String): Ring? {
        val ex = st(ctx, netKey).optJSONObject("ex") ?: JSONObject()
        val now = System.currentTimeMillis()
        val rings = all(ctx)
        val cooling = now - sp(ctx).getLong("dbcool_$netKey", 0) < DB_COOLDOWN_MS
        // 2.92: القاعدة في استراحة الدور ← الدواير اللي بعدها الأول؛ ولو كلها خلصت، القاعدة تكمّل على طول (مفيش داعي نستنى)
        val r = rings.firstOrNull { now - ex.optLong(it.id, 0) >= EXHAUST_MS && !(it.id == DB && cooling) }
            ?: rings.firstOrNull { it.id == DB && now - ex.optLong(it.id, 0) >= EXHAUST_MS }
            ?: return null
        return when {
            r.id == DB -> r.copy(hosts = dbSample(ctx, netKey))
            // «عناويني» كبيرة؟ دفعات (عشان فحص الـ DNS ومحاولات الجولة)
            r.id == MINE && r.hosts.size > MINE_ROUND -> {
                val pos = sp(ctx).getInt("minepos_$netKey", 0).let { if (it >= r.hosts.size) 0 else it }
                r.copy(hosts = r.hosts.drop(pos).take(MINE_ROUND))
            }
            else -> r
        }
    }

    @Synchronized
    fun exhaust(ctx: Context, netKey: String, id: String) {
        // 2.90: القاعدة: العيّنة الجاية — ومابتخلصش النهارده غير بعد الحد اليومي (2.92: وكل 5 جولات تسيب الدور شوية)
        if (id == DB) when (dbAdvance(ctx, netKey)) {
            DB_GO -> return
            DB_TURN_OVER -> { sp(ctx).edit().putLong("dbcool_$netKey", System.currentTimeMillis()).apply(); return }
            else -> sp(ctx).edit().remove("dbcool_$netKey").apply()
        }
        if (id == MINE) {
            val n = mine(ctx).size
            val pos = sp(ctx).getInt("minepos_$netKey", 0) + MINE_ROUND
            sp(ctx).edit().putInt("minepos_$netKey", if (pos >= n) 0 else pos).apply()
            if (pos < n) return   // لسه فيه دفعة
        }
        val o = st(ctx, netKey)
        o.getJSONObject("ex").put(id, System.currentTimeMillis())
        save(ctx, netKey, o)
    }

    /** 2.83: «ابحث الآن» — كل الدواير ترجع متاحة على الشبكة دي. 2.99.61: ومعاها نتايجها في الخريطة ([HuntLog]) */
    @Synchronized
    fun resetAll(ctx: Context, netKey: String) {
        val o = st(ctx, netKey)
        o.put("ex", org.json.JSONObject())
        save(ctx, netKey, o)
        sp(ctx).edit().remove("dbcool_$netKey").remove("minepos_$netKey").remove("open_$netKey").apply()
        HuntLog.clear(ctx, netKey)
    }

    /** 2.99.72 (#141): السباق الافتتاحي خلص كامل على الشبكة دي — «أكمل البحث» خلال نص ساعة مايعيدوش */
    fun markOpened(ctx: Context, netKey: String) = sp(ctx).edit().putLong("open_$netKey", System.currentTimeMillis()).apply()
    fun openedRecently(ctx: Context, netKey: String) =
        System.currentTimeMillis() - sp(ctx).getLong("open_$netKey", 0L) in 0L until 30 * 60_000L

    /** 2.99.61: المجموعات اللي خلصت على الشبكة دي وامتى (اللي عدّى عليها يوم بترجع متاحة) */
    fun finished(ctx: Context, netKey: String): Map<String, Long> = (st(ctx, netKey).optJSONObject("ex") ?: JSONObject()).let { ex ->
        ex.keys().asSequence().associateWith { ex.optLong(it, 0) } }
    fun finishedAt(ctx: Context, netKey: String, id: String): Long = finished(ctx, netKey)[id] ?: 0L

    /** 2.99.61: معروف إن الموقع مش على Cloudflare (مش «الـ DNS ماردّش») */
    fun notCf(ctx: Context, host: String): Boolean {
        val h = host.trim().lowercase()
        if (AddressPool.v4(h) != null) return HuntPlanner.rangeOf(h) == null
        return sp(ctx).getString("cf_$h", null)?.let { it.substringAfter('|', "").isBlank() } ?: false
    }

    @Synchronized
    fun spend(ctx: Context, netKey: String, bytes: Long) {
        if (bytes <= 0) return
        val o = st(ctx, netKey)
        o.put("spent", o.optLong("spent") + bytes)
        save(ctx, netKey, o)
    }

    fun spentToday(ctx: Context, netKey: String): Long = st(ctx, netKey).optLong("spent")
    fun overBudget(ctx: Context, netKey: String) = spentToday(ctx, netKey) >= DAY_BUDGET

    // ---------- Cloudflare ----------

    /**
     * عنوان IPv4 للموقع لو هو على Cloudflare، وإلا null. النتيجة (حتى السلبية) بتتحفظ 7 أيام.
     * لو الـ DNS ماردّش (مهلة أو خطأ) مابنحفظش — يتجرّب تاني المرة الجاية.
     */
    suspend fun cfIp(ctx: Context, host: String): String? {
        val h = host.trim().lowercase()
        if (AddressPool.v4(h) != null) return h.takeIf { HuntPlanner.rangeOf(it) != null }
        val k = "cf_$h"
        val now = System.currentTimeMillis()
        sp(ctx).getString(k, null)?.let { s ->
            val at = s.substringBefore('|').toLongOrNull() ?: 0L
            if (now - at < CF_TTL) return s.substringAfter('|', "").ifBlank { null }
        }
        val d = io.async { runCatching { InetAddress.getAllByName(h).mapNotNull { it.hostAddress } }.getOrNull() }
        val ips = withTimeoutOrNull(4000) { d.await() } ?: return null
        if (ips.isEmpty()) return null
        val cf = ips.firstOrNull { AddressPool.v4(it) != null && HuntPlanner.rangeOf(it) != null }
        sp(ctx).edit().putString(k, "$now|${cf.orEmpty()}").apply()
        return cf
    }

    /** أسماء فرعية من شهادة الموقع (تحت نفس الدومين) — للتعمّق حوالين اسم نجح */
    suspend fun subNames(host: String, max: Int): List<String> {
        val d = io.async { runCatching { SimilarFinder.certNames(host, 4000) }.getOrDefault(emptyList()) }
        val sans = withTimeoutOrNull(6000) { d.await() } ?: emptyList()
        return HuntPlanner.expandNames(sans, host, max)
    }
}
