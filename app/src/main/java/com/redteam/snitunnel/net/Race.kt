package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.ConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * حارة في السباق = طريقة واحدة كاملة ([profile] بنفس شكل أي طريقة محفوظة).
 * [slowMs]: مهلة زيادة للطرق البطيئة بطبعها (تقسيم بتأخير طويل، مصافحة AmneziaWG).
 */
class RaceLane(val id: String, val profile: ServerProfile, val slowMs: Long = 0)

/** نتيجة طلب واحد صغير عبر حارة */
data class Shot(val ok: Boolean, val ms: Long, val how: How, val bytes: Long)

/**
 * 2.99.52 — «السباق»: محرّك Xray **واحد** فيه كل الطرق مع بعض، وكل حارة ليها منفذ SOCKS لوحدها على الموبايل متوصّل بمخرجها هي
 * (Reality بأسماء ومنافذ وتقسيمات، Hysteria2، Cloudflare)، وAmneziaWG ببرنامج صغير لكل حارة بيقوم أول ما ييجي دورها.
 * قبل كده كل تجربة كانت بتشغّل Xray لوحدها من الأول (وحتى 24 ثانية لو فشلت)، فعشر تجارب = دقايق.
 *
 * شكل كل مخرج جاي من [XrayBridge.laneOutbounds] و[XrayHyBridge.outbound] — نفس اللي الاتصال الحقيقي بيستخدمه، فاللي بينجح هنا
 * بينجح هناك. المخارج في Xray كسولة: الحارة اللي ماجاش دورها مابتبعتش ولا بايت.
 */
object Race {
    private const val TAG = "RACE"

    /** الطرق اللي السباق بيعرف يفتحها — الباقي (SSH وGooseRelay و«تلقائي») بالطريقة القديمة */
    fun can(p: ServerProfile): Boolean = when {
        p.protocol.isHysteria -> p.hyServer.isNotBlank() && p.hyPassword.isNotBlank()
        p.protocol.isAwg -> true
        p.protocol.isXray -> p.vServer.isNotBlank() && !AddressBook.isAuto(p.vServer) &&
            p.protocol != com.redteam.snitunnel.profile.ProtocolType.SMART
        else -> false
    }

    /**
     * يفتح الحارات كلها (حوالي نص ثانية) — لازم [Session.close] في الآخر.
     * [tap]: Hysteria2 وAmneziaWG يعدّوا على عدّاد محلي (عشان نعرف ماتت إزاي وصرفت كام). لقياس السرعة ابعت false فيطلعوا مباشرة.
     * الحارة اللي إعدادها غلط بتتساب ([Session.port] بيرجّع 0)؛ بيرمي خطأ لو المحرّك نفسه مااشتغلش.
     */
    suspend fun open(lanes: List<RaceLane>, tap: Boolean = true, nativeLibDir: String = ServerTester.nativeLibDir,
                     workDir: String = ServerTester.appContext!!.cacheDir.absolutePath): Session {
        // الإلغاء ممكن ييجي والمحرّك لسه قايم: النتيجة بتضيع، فلازم نقفله احنا وإلا Xray يفضل شغّال من غير صاحب
        var made: Session? = null
        try { return start(lanes, tap, nativeLibDir, workDir) { made = it } }
        catch (e: java.util.concurrent.CancellationException) { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { made?.close() }; throw e }
    }

    private suspend fun start(lanes: List<RaceLane>, tap: Boolean, nativeLibDir: String, workDir: String, made: (Session) -> Unit): Session = withContext(Dispatchers.IO) {
        var last: Exception? = null
        // المنافذ بتتحجز وتتساب قبل ما Xray ياخدها — لو حد سبقه لواحد منهم نعيد بمنافذ جديدة
        repeat(3) {
            val s = Session(lanes, tap, nativeLibDir, workDir).also(made)
            try { s.startXray(); return@withContext s } catch (e: Exception) { s.close(); last = e; if (e is java.io.FileNotFoundException) throw e }
        }
        throw last!!
    }

    class Session internal constructor(lanes: List<RaceLane>, private val tap: Boolean, private val lib: String, private val work: String) : Closeable {
        private class Lane(val lane: RaceLane, val cfg: TunnelConfig) {
            val stats = LaneStats(); var link: LaneLink? = null; var port = 0
            var outs: List<JSONObject> = emptyList()      // فاضية = AmneziaWG
            @Volatile var awg: AwgBridge? = null; @Volatile var closed = false
            val key = if (cfg.transport == TransportMode.AMNEZIAWG) lane.profile.awgPrivateKey.trim() else ""
        }

        private val all = LinkedHashMap<String, Lane>()
        @Volatile private var proc: Process? = null
        @Volatile private var lastLine = ""
        private val done = AtomicBoolean()

        init {
            for (l in lanes) runCatching {
                all[l.id] = Lane(l, ConfigBuilder.build(l.profile)).also { prepare(it) }
            }.onFailure { AppLog.w(TAG, "حارة ${l.id}: إعداد غير صالح — ${it.message}") }
            val free = freePorts(all.size)
            all.values.forEachIndexed { i, l -> l.port = free[i] }
        }

        private fun prepare(l: Lane) {
            val c = l.cfg
            fun link(host: String, port: Int, tcp: Boolean): Pair<String, Int> {
                l.stats.tcp = tcp
                if (!tcp && !tap) return host to port
                val k = if (tcp) TcpLink(host, port, l.stats) else UdpLink(host, port, l.stats)
                l.link = k
                return "127.0.0.1" to k.port
            }
            when (c.transport) {
                TransportMode.HYSTERIA -> {
                    val b = XrayHyBridge(lib, work, 0, c.hyServer, c.hyPort, c.hyPassword, c.hySni, c.hyPin, c.hyObfs)
                    val (h, p) = link(c.hyServer, hopPort(c.hyPort, c.hyHop), tcp = false)
                    l.outs = listOf(b.outbound(l.lane.id, h, p))
                }
                TransportMode.AMNEZIAWG -> link(c.serverIp, c.port, tcp = false)
                else -> {
                    val b = XrayBridge(lib, work, c.vServer, c.vPort, c.xrayOuts, emptyList(), c.stream, 0, c.vMux,
                        fragment = c.vFragment, sniMixed = c.vSniMixed, fragMode = c.vFragMode, ech = c.vEch)
                    val (h, p) = link(c.vServer, c.vPort, tcp = !b.overUdp)
                    l.outs = b.laneOutbounds(l.lane.id, h, p)
                }
            }
        }

        internal fun startXray() {
            val x = all.values.filter { it.outs.isNotEmpty() }
            if (x.isEmpty()) return
            val bin = File(lib, "libxray.so")
            if (!bin.exists()) throw java.io.FileNotFoundException("libxray.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق.")
            val dir = File(work, "race").apply { mkdirs() }
            val f = File(dir, "race-${x.first().port}.json")
            f.writeText(config(x.map { Triple(it.lane.id, it.port, it.outs) }))
            try {
                val t0 = LaneStats.now()
                val pr = ProcessBuilder(bin.absolutePath, "run", "-c", f.absolutePath).redirectErrorStream(true)
                    .apply { environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath; environment()["HOME"] = dir.absolutePath }.start()
                proc = pr
                Thread({ runCatching { pr.inputStream.bufferedReader().forEachLine { if (it.isNotBlank()) lastLine = it.take(300) } } }, "race-log")
                    .apply { isDaemon = true; start() }
                // Xray بيفتح المداخل بالترتيب — آخر واحد يرد يبقى كلهم فتحوا
                while (!answers(x.last().port)) {
                    if (!pr.isAlive || LaneStats.now() - t0 > 8000) throw java.io.IOException("لم يبدأ محرّك السباق — ${lastLine.ifBlank { "بدون رسالة" }}")
                    Thread.sleep(40)
                }
                AppLog.i(TAG, "السباق: ${x.size} حارة في محرّك واحد (جاهز خلال ${LaneStats.now() - t0}ms) + ${all.size - x.size} AmneziaWG")
            } finally { f.delete() }   // الملف فيه أسرار الطرق
        }

        /** منفذ SOCKS5 بتاع الحارة (0 = الحارة مش موجودة). لازم [begin] قبل ما يتستخدم برّه [shot] */
        fun port(id: String): Int = all[id]?.port ?: 0
        fun stats(id: String): LaneStats? = all[id]?.stats
        val ids: Set<String> get() = all.keys
        val isAlive get() = !done.get() && (proc?.isAlive != false)
        /** كل اللي اتصرف فعلاً على الشبكة لحد دلوقتي (بالعناوين) — مع [tap] */
        fun bytes(): Long = all.values.sumOf { it.stats.wire.get() }

        /**
         * يجهّز الحارة قبل استخدام [port] برّه [shot]: وسيطها، ولو AmneziaWG بيستنى دورها على المفتاح ([withAwgKey]) ويشغّل برنامجها
         * ويستنى المصافحة. false = المصافحة فشلت أو الحارة مقفولة.
         */
        suspend fun begin(id: String, handshakeSec: Int = 6): Boolean = withContext(Dispatchers.IO) {
            val l = all[id] ?: return@withContext false
            if (l.closed || done.get()) return@withContext false
            if (l.key.isEmpty()) { l.link?.start(); return@withContext true }
            if (l.awg?.isAlive() == true) return@withContext true
            lockOf(l.key).lock(l)
            l.link?.start()
            val ep = l.link?.let { "127.0.0.1:${it.port}" } ?: l.cfg.awgEndpoint
            val b = AwgBridge(lib, work, l.port, l.cfg.awgConf.replace(Regex("(?m)^Endpoint\\s*=.*$"), "Endpoint = $ep"), ep, handshakeSec)
            l.awg = b
            val ok = runCatching { b.start() }.isSuccess && !l.closed && !done.get()
            if (!ok) stopAwg(l)
            ok
        }

        private fun stopAwg(l: Lane) {
            l.awg?.stop(); l.awg = null
            if (l.key.isNotEmpty()) lockOf(l.key).let { if (it.holdsLock(l)) it.unlock(l) }
        }

        /**
         * طلب صغير حقيقي من أول الطريق لآخره (صفحة 204 من جوجل عبر الخادم — نفس تأكيد الاتصال العادي).
         * [quietMs]: أقصى سكوت قبل ما نعتبرها ماتت (0 = نستنى [timeoutMs] كاملة). بيقف فوراً لو الكوروتين اتلغى.
         * حارة AmneziaWG الناجحة بتفضل شغّالة وماسكة مفتاحها لحد [release].
         */
        suspend fun shot(id: String, timeoutMs: Long = 6000, quietMs: Long = 3000): Shot = withContext(Dispatchers.IO) {
            val l = all[id] ?: return@withContext Shot(false, 0, How.LOCAL, 0)
            val st = l.stats; val b0 = st.wire.get(); st.again()
            if (l.key.isNotEmpty() && l.awg == null) lockOf(l.key).let { it.lock(); it.unlock() }   // وقت انتظار الدور مش محسوب عليها
            val t0 = LaneStats.now(); val limit = timeoutMs + l.lane.slowMs
            fun end(ok: Boolean, how: How) = Shot(ok, LaneStats.now() - t0, how, st.wire.get() - b0)
            var gaveUp: How? = null; var sock: Socket? = null; var won = false
            val guard = launch {
                try {
                    while (true) {
                        delay(60)
                        if (quietMs > 0) st.hopeless(quietMs + l.lane.slowMs)?.let { gaveUp = it }
                        if (gaveUp != null || LaneStats.now() - t0 > limit) break
                    }
                } finally { runCatching { sock?.close() }; if (sock == null) l.awg?.stop() }   // إلغاء أو انتهاء أو موت: الانتظار تحت بيرجع فوراً
            }
            try {
                if (!begin(id, ((limit + 999) / 1000).toInt())) return@withContext end(false, gaveUp ?: if (st.up.get() == 0L && tap) How.LOCAL else st.how())
                val s = Socket(ServerTester.socksProxy(l.port)); sock = s
                s.use {
                    s.soTimeout = limit.toInt()
                    s.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 80), limit.toInt())
                    s.getOutputStream().apply { write(ASK); flush() }
                    val line = s.getInputStream().bufferedReader().readLine() ?: throw java.io.IOException("closed")
                    if (line.contains(" 204") || line.contains(" 200")) { won = true; end(true, How.OK) } else end(false, How.CLOSED)
                }
            } catch (e: java.io.IOException) {
                val h = gaveUp ?: st.how()
                // وقفت بعد ما ردّت من غير ما نستنى المهلة = الطرف التاني قفلها (بيانات غلط، أو الخادم رفضها)
                end(false, if (h == How.STALLED && gaveUp == null && LaneStats.now() - t0 < limit) How.CLOSED else h)
            } finally { guard.cancel(); if (!won && l.key.isNotEmpty()) stopAwg(l) }
        }

        /** الحارة خلصت: يقفل وسيطها وبرنامجها (الباقي مكمّل) */
        fun release(id: String) { all[id]?.let { it.closed = true; it.link?.close(); stopAwg(it) } }

        override fun close() {
            if (!done.compareAndSet(false, true)) return
            all.values.forEach { l -> l.closed = true; runCatching { l.link?.close() } }
            all.values.filter { it.awg != null }.forEach { l -> Thread { stopAwg(l) }.start() }
            proc?.let { p -> p.destroy(); if (!p.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) p.destroyForcibly() }
        }
    }

    /**
     * خادم AmneziaWG بيعرف الموبايل بمفتاحه، فنسختين بنفس المفتاح في نفس الوقت بيخطفوا الاتصال من بعض (اتجرّب في المعمل:
     * الحارة التانية بتقف في النص). فالحارات بنفس المفتاح بتمشي واحدة ورا واحدة، والتأكيد الطويل كمان بياخد نفس الدور
     */
    private val awgLocks = ConcurrentHashMap<String, Mutex>()
    private fun lockOf(key: String) = awgLocks.getOrPut(key) { Mutex() }
    fun awgBusy(p: ServerProfile) = p.protocol.isAwg && lockOf(p.awgPrivateKey.trim()).isLocked
    suspend fun <T> withAwgKey(p: ServerProfile, block: suspend () -> T): T =
        if (p.protocol.isAwg) lockOf(p.awgPrivateKey.trim()).withLock { block() } else block()

    /** 2.6 كيلو في الطلب نفسه: حزمتين كاملتين رايحين — الشبكة اللي بتمنع الحزم الكبيرة بتبان هنا مش بعد 90 ثانية */
    private val ASK = "GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nX-Pad: ${"0".repeat(2600)}\r\nConnection: close\r\n\r\n".toByteArray()

    /** إعداد المحرّك: (اسم الحارة، منفذ SOCKS، مخارجها — أول واحد هو المخرج نفسه) */
    internal fun config(lanes: List<Triple<String, Int, List<JSONObject>>>): String {
        val ins = JSONArray(); val outs = JSONArray(); val rules = JSONArray()
        // أول مخرج في Xray هو الافتراضي — حفرة، عشان مفيش حاجة تطلع من حارة مش بتاعتها
        outs.put(JSONObject().put("tag", "none").put("protocol", "blackhole"))
        for ((id, port, o) in lanes) {
            ins.put(JSONObject().put("tag", "in.$id").put("listen", "127.0.0.1").put("port", port).put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1")))
            o.forEach { outs.put(it) }
            rules.put(JSONObject().put("type", "field").put("inboundTag", JSONArray().put("in.$id")).put("outboundTag", id))
        }
        return JSONObject().put("log", JSONObject().put("loglevel", "error").put("access", "none"))
            .put("inbounds", ins).put("outbounds", outs).put("routing", JSONObject().put("rules", rules)).toString()
    }

    internal fun answers(port: Int) = try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) }; true } catch (_: Exception) { false }

    internal fun free(port: Int) = try { ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", port)) }; true } catch (_: Exception) { false }

    internal fun freePorts(n: Int): List<Int> {
        val l = List(n) { ServerSocket(0) }
        return l.map { it.localPort }.also { l.forEach { s -> s.close() } }
    }

    /** نفس اختيار Xray (udphop / perConnRemote): المنفذ الأساسي أو أي منفذ من المدى — مرة واحدة للحارة */
    internal fun hopPort(base: Int, hop: String, rnd: java.util.Random = java.util.Random()): Int {
        val r = hop.replace(" ", "").split(',').filter { it.isNotEmpty() }.mapNotNull { x ->
            val a = x.substringBefore('-').toIntOrNull(); val b = x.substringAfter('-').toIntOrNull()
            if (a == null || b == null || b < a) null else a..b }
        val total = 1 + r.sumOf { it.last - it.first + 1 }
        var k = rnd.nextInt(total)
        if (k-- == 0) return base
        for (x in r) { val c = x.last - x.first + 1; if (k < c) return x.first + k; k -= c }
        return base
    }
}
