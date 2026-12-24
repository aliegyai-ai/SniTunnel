package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** اللي الشاشة بتعرضه عن «التنزيل المتوازي» */
data class BondView(val st: St, val ways: Int, val cell: Cell?) {
    // NO_SERVER = الخدمة على الخادم لسه مااتحدّثتش: كل حاجة شغّالة من غيره
    enum class St { STARTING, ON, NO_SERVER }
    data class Cell(val st: CellSt, val mbps: Double, val used: Long, val cap: Long)
    // NO_DATA = بيانات الجوال مقفولة، NO_ANSWER = ولا طريق رد عليها
    enum class CellSt { ASKING, NO_DATA, READY, HELPING, SPENT, NO_ANSWER }
}

/** طريق على بيانات الجوال: مدخله في Xray، ووسيطه المربوط بالشبكة دي */
class CellWay(val id: String, val port: Int, val name: String, val link: LaneLink, val stats: LaneStats)

/**
 * 2.99.58 — «التنزيل المتوازي» (problems.md #118): `keeper bond` بين hev والفريق. بيقسّم **كل اتصال** على الطرق اللي شغّالة ويجمّعه عند
 * الخادم، فتنزيل واحد بياخد سرعتهم مع بعض، ولو طريق وقع الاتصال بيكمّل على الباقي.
 *
 *   hev ⇄ keeper bond ([listen]) ⇄ مدخل كل طريق في Xray ⇄ keeper الخادم (نفس منفذ «الجلسة الدائمة»)
 *                      ⇅ لسه مفيش طريق؟ ([fallback] = توزيع الفريق العادي)
 *
 * مين يشتغل = [TeamBrain] زي الأول. ده بينفّذ بس، وبيقرر إمتى بيانات الجوال ([CellHelp]) تدخل.
 * الخادم مابيعرفوش؟ [BondView.St.NO_SERVER]: كل حاجة عبر التوزيع العادي (زي 2.99.57)، ومحاولة كل [RETRY_MS].
 */
internal class TeamBond(
    private val nativeLibDir: String, private val dir: File, private val listen: Int, private val fallback: Int,
    /** الطريق ← (منفذ SOCKS بتاعه، عنوان keeper الخادم زي ما الطريق ده بيشوفه) */
    private val ways: Map<String, Pair<Int, String>>,
    private val cell: CellHelp? = null, private val cellWays: List<CellWay> = emptyList(), private val adBlock: Boolean = true,
    /** ملّي ثانية (الاختبارات بتقدّمها بإيدها) */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    companion object {
        private const val TAG = "BOND"
        /** أقل رقم قدرات لبرنامج الخادم (`bondLevel` في keeper) بيتعامل صح مع زحمة الشركة (#132) */
        const val SERVER = 2
        /** بيانات الجوال بتكمّل لحد 5 Mbps بس (قاعدة علي) — بايت/ثانية */
        const val FLOOR = 625_000L
        private const val CELL = "cell"
        private const val RETRY_MS = 300_000L
        private const val CELL_WAIT = 12_000L
        /** وقف كذا مرة ورا بعض: نكمّل من غيره شوية بدل ما نقطع الاتصال كل شوية */
        @Volatile private var skipUntil = 0L
        /** الخادم مارَدّش آخر مرة: مانستناهوش وقت الاتصال */
        @Volatile private var noServer = false
        fun usable() = System.currentTimeMillis() >= skipUntil
        fun skip() { skipUntil = System.currentTimeMillis() + 1_800_000L }
    }

    /** البرنامج نفسه مابيشتغلش: الفريق لازم يقوم من غيره */
    class Broken(why: String) : IOException(why)

    private val now get() = clock()
    @Volatile private var proc: Process? = null
    @Volatile var broken = false; private set
    private val crashes = ArrayDeque<Long>()
    private val up: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** اللي بعتناه للبرنامج فعلاً */
    private val sent = LinkedHashSet<String>()
    private val sentAt = HashMap<String, Long>()
    /** دخلوا مرة على الأقل من وقت ما اتبعتوا */
    private val joined: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var old = false
    /** 2.99.68 «السرب»: (الوقت، كل اللي وصل للتطبيقات من الواي فاي) بوقت وصول السطر نفسه، عشان القياس مايتهزش بدورة المتابعة */
    private val goods = java.util.concurrent.ConcurrentLinkedQueue<Pair<Long, Long>>()
    /** قدرات برنامج الخادم، والمطلوب [SERVER]. null = لسه ماردّش */
    @Volatile var serverLevel: Int? = null; private set
    private var ever = false; private var askedAt = 0L; private var retryAt = 0L
    /** الواي فاي راح: الطرق العادية برّه لحد ما يرجع */
    @Volatile var riding = false; private set
    private var cellNo = 0; private var cellAt = 0L; private var cellRest = 0L; private var asking = 0L
    private var cap = 0L; private var wire = 0L; private var down = 0L; private var downAt = 0L; private var mbps = 0.0; private var helpAt = 0L

    fun start() {
        val bin = File(nativeLibDir, KeeperBridge.BIN)
        if (!bin.exists()) throw Broken("libkeeper.so missing | مكوّن التنزيل المتوازي غير موجود في هذه النسخة")
        dir.mkdirs()
        val a = mutableListOf(bin.path, "bond", "-listen", "127.0.0.1:$listen", "-fallback", "127.0.0.1:$fallback", "-noquic")
        val ads = if (adBlock) AdBlock.domains() else emptyList()
        val f = File(dir, "block-$listen.txt")
        if (ads.isNotEmpty()) { f.writeText(ads.joinToString("\n")); a += listOf("-block", f.path) }
        up.clear(); sent.clear(); joined.clear()
        val ready = CountDownLatch(1)
        val p = LocalPort.launch(listen, { broken }) { try { ProcessBuilder(a).redirectErrorStream(true).directory(dir).start() } catch (e: IOException) { throw Broken("${e.message}") } }
        proc = p
        Thread({ runCatching { p.inputStream.bufferedReader().forEachLine { onLine(it.trim(), ready) } }; ready.countDown() }, "bond-log").apply { isDaemon = true; start() }
        val ok = ready.await(4, TimeUnit.SECONDS)
        f.delete()
        if (!ok || !p.isAlive) { p.destroyForcibly(); throw Broken("keeper bond did not start | لم يبدأ التنزيل المتوازي") }
    }

    /** أول ثواني: التطبيقات بتفتح اتصالاتها كلها أول ما النفق يقوم، فنستنى أول طريق يدخل عشان ماتمشيش على طريق واحد */
    fun awaitUp(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; while (!noServer && up.isEmpty() && !old && System.nanoTime() < end) Thread.sleep(30) }

    private fun onLine(l: String, ready: CountDownLatch) {
        val w = l.split(' ', limit = 3)
        when (w[0]) {
            "READY" -> ready.countDown()
            "UP" -> { up += w[1]; joined += w[1]; ever = true; noServer = false; AppLog.i(TAG, "دخل ${label(w[1])} (${w.getOrNull(2)} ms)") }
            "DOWN" -> { up -= w[1]; AppLog.i(TAG, "خرج ${label(w[1])}: ${w.getOrNull(2)}") }
            "FAIL" -> { up -= w[1]; if (w.getOrNull(2)?.startsWith("OLD") == true) { if (w[1] != CELL) old = true } else fail(w[1], w.getOrNull(2)) }
            "BLOCK" -> AdBlock.count(w[1].substringBeforeLast(':'))
            "STAT", "" -> Unit
            "GOOD" -> w.getOrNull(1)?.toLongOrNull()?.let { goods += now to it - cellWays.sumOf { c -> c.stats.down.get() }; while (goods.size > 40) goods.poll() }
            "SERVER" -> serverLevel = w.getOrNull(1)?.toIntOrNull()
            else -> AppLog.i(TAG, l.removePrefix("keeper ").take(200))
        }
    }
    private val failAt = ConcurrentHashMap<String, Long>()
    /** طريق واقع بيعيد كل كام ثانية: سطر في الدقيقة كفاية */
    private fun fail(id: String, why: String?) { if (now - (failAt[id] ?: -99_999L) > 60_000) { failAt[id] = now; AppLog.i(TAG, "${label(id)} لم يدخل بعد: ${why?.take(120)}") } }
    private fun label(id: String) = if (id == CELL) "بيانات الجوال (${cellWays.getOrNull(cellNo)?.name})" else id

    /** القراءات الجديدة من آخر مرة */
    fun goods(): List<Pair<Long, Long>> = generateSequence { goods.poll() }.toList()
    /** كام طريق عادي داخل فعلاً */
    val upCount get() = up.count { it != CELL }

    /** 2.99.59 (#120): الشبكة رجعت ← البرنامج يسأل الطرق المفتوحة ويعيد فتح الباقي دلوقتي */
    fun net() = tell("NET")

    @Synchronized private fun tell(s: String) { runCatching { proc?.outputStream?.apply { write((s + "\n").toByteArray()); flush() } } }
    private fun drop(id: String) { if (sent.remove(id)) tell("DEL $id"); up -= id; joined -= id }

    /** طريق شغّال في الفريق ومش عارف يدخل هنا والباقي دخل ([TeamBrain.unfit]) */
    @Synchronized fun unfit(): String? { val t = now
        return if (up.none { it != CELL }) null else sent.firstOrNull { it != CELL && it !in joined && t - (sentAt[it] ?: t) > 20_000 } }

    /** كل ثانية من متابعة الفريق: [on] = الطرق اللي شغّالة دلوقتي */
    @Synchronized fun tick(on: List<String>) {
        if (broken) return
        if (proc?.isAlive != true) { revive(); if (broken) return }
        val t = now
        if (retryAt > 0 && t >= retryAt) { retryAt = 0; askedAt = 0; old = false }
        val want = if (retryAt > 0 || riding) emptyList() else on
        for (id in sent.filter { it != CELL && it !in want }) drop(id)
        for (id in want) if (id !in sent) ways[id]?.let { (port, server) -> sent += id; sentAt[id] = t; tell("WAY $id 127.0.0.1:$port $server free") }
        if (want.isNotEmpty() && askedAt == 0L) askedAt = t
        // الطرق دي ردّت من ثواني (الفريق فحصها)، فلو ولا واحد دخل يبقى الخادم
        if (!ever && retryAt == 0L && askedAt > 0 && t - askedAt > (if (old) 8_000 else 25_000)) {
            retryAt = t + RETRY_MS; noServer = true
            sent.toList().forEach(::drop)
            AppLog.w(TAG, "الخادم لا يعرف التنزيل المتوازي بعد (server/port80-door.sh) — يعمل الاتصال كالمعتاد، وتُعاد المحاولة كل 5 دقائق")
        }
        cellTick(t)
    }

    private fun revive() {
        val t = now
        crashes.addLast(t); while (t - crashes.first() > 120_000) crashes.removeFirst()
        AppLog.w(TAG, "توقف التنزيل المتوازي — يُعاد تشغيله")
        if (crashes.size > 3) { broken = true; skip(); return }
        try { start(); askedAt = 0 } catch (e: Exception) { AppLog.w(TAG, "لم يعد التنزيل المتوازي", e); broken = true; skip() }
    }

    private fun cellTick(t: Long) {
        val c = cell ?: return
        // العدّ الأول: بايتات آخر ثانية لازم تتحسب حتى لو هنقفل دلوقتي
        val w = cellWays.sumOf { it.stats.wire.get() }; if (w > wire) { c.spend(w - wire); wire = w }
        val d = cellWays.sumOf { it.stats.down.get() + it.stats.up.get() }
        if (downAt > 0 && t > downAt) { mbps = (d - down) * 8.0 / (t - downAt) / 1000; if (mbps > 0.2) helpAt = t }
        down = d; downAt = t
        val left = c.cap - c.used
        val want = c.on && ever && cellWays.isNotEmpty() && left > 0
        c.hold(want)
        if (!want || c.via == null) {
            asking = if (!want) 0 else if (asking == 0L) t else asking
            if (CELL in sent) { drop(CELL); cellWays.forEach { it.link.cut() } }
            cellRest = 0; return
        }
        asking = 0
        if (CELL in sent && CELL !in up && t - cellAt > CELL_WAIT) {      // الطريق ده مابيردّش على بيانات الجوال: اللي بعده
            drop(CELL); cellWays[cellNo].link.cut()
            if (++cellNo >= cellWays.size) { cellNo = 0; cellRest = t + 60_000 }
        }
        if (CELL in up) cellAt = t
        if (CELL !in sent && t >= cellRest) {
            val x = cellWays[cellNo]
            cap = c.cap; cellAt = t; cellRest = 0; sent += CELL
            tell("PAID $FLOOR $left"); tell("WAY $CELL 127.0.0.1:${x.port} 127.0.0.1:${KeeperBridge.SERVER_PORT} paid")
        } else if (cap != c.cap) { cap = c.cap; tell("PAID $FLOOR $left") }
    }

    /** الواي فاي راح: اللي مفتوح يكمّل على بيانات الجوال لوحدها. false = مش جاهزة */
    fun ride(): Boolean {
        if (CELL !in up || cell == null || cell.used >= cell.cap) return false
        riding = true; tick(emptyList())
        return true
    }
    val ridingOk get() = riding && CELL in up
    fun rideEnd(on: List<String>) { riding = false; tick(on) }

    /** بايتات بيانات الجوال (عشان المتابعة ماتفتكرش إن الخط ساكت) */
    val cellBytes get() = cellWays.sumOf { it.stats.wire.get() }

    fun view(): BondView {
        val t = now
        val n = up.count { it != CELL }
        val c = cell?.takeIf { it.on && cellWays.isNotEmpty() }?.let { c -> BondView.Cell(when {
            c.used >= c.cap -> BondView.CellSt.SPENT
            CELL in up -> if (helpAt > 0 && t - helpAt < 4_000) BondView.CellSt.HELPING else BondView.CellSt.READY
            asking > 0 && t - asking > 10_000 -> BondView.CellSt.NO_DATA
            cellRest > t -> BondView.CellSt.NO_ANSWER
            else -> BondView.CellSt.ASKING
        }, mbps, c.used, c.cap) }
        return BondView(if (retryAt > 0) BondView.St.NO_SERVER else if (up.isNotEmpty()) BondView.St.ON else BondView.St.STARTING, n, c)
    }
    fun diag() = view().let { "parallel=${it.st}/${it.ways}" + (it.cell?.let { c -> " cell=${c.st}" } ?: "") }

    @Synchronized fun stop() {
        broken = true
        cell?.hold(false)
        cellWays.forEach { runCatching { it.link.close() } }
        proc?.let { p -> runCatching { p.outputStream.close() }; runCatching { p.destroy(); if (!p.waitFor(1000, TimeUnit.MILLISECONDS)) p.destroyForcibly() } }
    }
}
