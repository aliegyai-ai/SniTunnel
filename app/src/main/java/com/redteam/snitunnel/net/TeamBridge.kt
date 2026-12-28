package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.ConfigBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** طريق في الفريق: اسمه وسرعته من مستكشف المسارات، وإعداده الكامل. [lead] = المستخدم اختار يبدأ بيه من دفتر السرعة، و[guest] = أبطأ من الحد، لـ «السرب» بس */
class TeamLane(val way: WifiWay, val mbps: Double, val profile: ServerProfile, val lead: Boolean = false, val guest: Boolean = false) { val cfg: TunnelConfig = ConfigBuilder.build(profile) }

/** اللي الشاشة بتعرضه وهو متصل بالفريق */
data class TeamView(val lanes: List<Row>, val spares: Int, val note: String = "", val warn: Boolean = false, val bond: BondView? = null, val swarm: SwarmView? = null) {
    // [bond] (2.99.58): null = «التنزيل المتوازي» مقفول. [swarm] (2.99.68): null = «السرب» مقفول
    /** [mbps] = السرعة اللحظية، [rated] = سرعته وقت البحث */
    data class Row(val way: WifiWay, val mbps: Double, val rated: Double, val ok: Boolean = true)
    val total get() = lanes.sumOf { it.mbps }
}

/**
 * 2.99.57 — «أسرع 4 مع بعض» (طلب علي، problems.md #114): محرّك Xray واحد فيه كل الطرق السريعة لخادمه، وكل اتصال جديد بيطلع على
 * طريق بالدور (`roundRobin`). لو الشبكة بتبطّئ كل طريق لوحده بتتجمع سرعتهم، ولو طريق ضعف أو وقع بيدخل احتياطي مكانه.
 *
 * التبديل من غير إعادة تشغيل: `xray api adrules` بيغيّر قواعد التوجيه (حوالي 20ms)، والاتصالات المفتوحة بتكمّل على طريقها القديم.
 * مين يخرج ومين يدخل = [TeamBrain]. العدّادات من `metrics` بتاع Xray (بايتات كل مخرج).
 * AmneziaWG برنامج لوحده ([AwgBridge]) والفريق بيكلّمه كبروكسي SOCKS، وواحد بس (مفتاح واحد عند الخادم).
 */
class TeamBridge(
    private val nativeLibDir: String, workDir: String, private val socksPort: Int, private val lanes: List<TeamLane>,
    private val adBlock: Boolean = true, private val pingUrl: String = "http://www.gstatic.com/generate_204",
    private val sources: List<WifiSource> = WifiSource.ALL,
    /** 2.99.58 «التنزيل المتوازي»: [TeamBond] بياخد [socksPort]، ومدخل الفريق العادي بيبقى وراه */
    parallel: Boolean = false, private val cell: CellHelp? = null,
    /** 2.99.68 «السرب»: محتاج [parallel]. [swarmBest] = العدد اللي نفع آخر مرة على الشبكة دي، و[line] = سرعة الخط من غير نفق */
    swarm: Boolean = false, swarmBest: Int = 0, private val line: Double = 0.0, private val swarmSave: (Int) -> Unit = {}, private val spend: (Long) -> Unit = {}
) {
    companion object {
        private const val TAG = "TEAM"
        /** null = مش متصلين بفريق */
        val view = MutableStateFlow<TeamView?>(null)
        /** 2.99.60: الفريق الشغّال دلوقتي ([TeamGain]) */
        @Volatile internal var running: TeamBridge? = null
        private const val START_MS = 9_000L
        /** أول طريق رد: نستنى الباقي الوقت ده بس وبعدها نبدأ باللي ردّوا */
        private const val GRACE_MS = 1_200L
        private const val CALM_MS = 8_000L
        /** «ابنِ السرب»: تنزيل تجريبي لحد كده */
        private const val BUILD_MS = 60_000L
        private const val BUILD_BYTES = 150_000_000L
        /** المستخدم شغّل السرب والاتصال بيتعاد: يتبني أول ما نتصل */
        @Volatile var buildNext = false
        /** آخر حالة للسرب ووقتها، عشان التقرير يقولها حتى بعد ما الاتصال يتقفل */
        @Volatile var lastSwarm: Pair<Long, SwarmView>? = null; private set

        /** قواعد التوجيه: كل طريق له مدخل لوحده (للفحص)، والمدخل الأساسي بيتوزّع على [on] */
        internal fun routing(ids: List<String>, on: List<String>, ad: JSONObject?): JSONObject {
            val rules = JSONArray()
            ids.forEach { rules.put(JSONObject().put("type", "field").put("ruleTag", "one.$it").put("inboundTag", JSONArray().put("in.$it")).put("outboundTag", it)) }
            if (ad != null) rules.put(ad)
            rules.put(JSONObject().put("type", "field").put("ruleTag", "team").put("inboundTag", JSONArray().put("socks-in")).put("balancerTag", "team"))
            return JSONObject().put("rules", rules).put("balancers", JSONArray().put(JSONObject().put("tag", "team")
                .put("selector", JSONArray(on)).put("strategy", JSONObject().put("type", "roundRobin"))))
        }
    }

    private class One(val id: String, val lane: TeamLane, val port: Int, val awgPort: Int, val awg: AwgBridge?) { val name = lane.way.site.ifBlank { lane.way.family } }

    private val dir = File(workDir.ifBlank { nativeLibDir }, "team")
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "team").apply { isDaemon = true } }
    private val all: List<One>
    private val api: Int; private val stat: Int
    /** مدخل التوزيع العادي في Xray: [socksPort] نفسه، أو ورا [bond] */
    private val inner: Int
    private val bond: TeamBond?
    private val cells: List<CellWay>
    private val cellOuts = ArrayList<JSONObject>()
    private val brain: TeamBrain
    @Volatile private var proc: Process? = null
    @Volatile private var over = false
    @Volatile private var lastError = "-"
    private var routed = emptyList<String>()
    @Volatile private var swarm: SwarmBrain? = if (swarm && parallel) SwarmBrain(line, swarmBest) else null
    private var saved = swarmBest
    /** مين كان شغّال عند كل عدد: لما نرجع، بنرجع لنفس الناس */
    private val crews = HashMap<Int, List<String>>()
    @Volatile private var building = false
    /** التنزيل التجريبي شغّال: بيقف أول ما السرب يعرف عدده */
    @Volatile private var meter: WifiHunterMeter? = null
    @Volatile private var began = false
    /** أماكن الأربعة على الشاشة: الاحتياطي بياخد مكان اللي خرج */
    private val slots = ArrayList<String>()
    private var note = ""; private var warn = false
    private val now get() = System.nanoTime() / 1_000_000

    init {
        val phone = if (parallel) cell?.ways.orEmpty().take(3) else emptyList()
        val free = Race.freePorts(lanes.size * 2 + 3 + phone.size)
        api = free[0]; stat = free[1]; inner = if (parallel) free[lanes.size * 2 + 2] else socksPort
        all = lanes.mapIndexed { i, l ->
            val awgPort = free[2 + lanes.size + i]
            One("w%02d".format(java.util.Locale.US, i), l, free[2 + i], awgPort, if (l.cfg.transport != TransportMode.AMNEZIAWG) null
                else AwgBridge(nativeLibDir, workDir, awgPort, l.cfg.awgConf, l.cfg.awgEndpoint, 7))
        }
        brain = TeamBrain(all.map { it.id to it.lane.mbps }, guests = all.filter { it.lane.guest }.map { it.id }.toSet())
        cells = phone.mapIndexedNotNull { i, p -> runCatching { cellWay("c%02d".format(java.util.Locale.US, i), p, free[lanes.size * 2 + 3 + i]) }.getOrNull() }
        bond = if (!parallel) null else TeamBond(nativeLibDir, dir, socksPort, inner, all.associate { o ->
            o.id to (o.port to "${o.awg?.let { KeeperBridge.awgServerAddr(o.lane.cfg.awgConf) } ?: "127.0.0.1"}:${KeeperBridge.SERVER_PORT}") }, cell, cells, adBlock)
    }

    /** طريق على بيانات الجوال: نفس مخرج الطريقة، بس عبر وسيط سوكيتاته مربوطة بالشبكة دي وبيعدّ كل بايت */
    private fun cellWay(id: String, p: ServerProfile, port: Int): CellWay {
        val c = ConfigBuilder.build(p); val st = LaneStats(); val via = { cell?.via }
        val link: LaneLink; val outs: List<JSONObject>
        if (c.transport == TransportMode.HYSTERIA) {
            link = UdpLink(c.hyServer, Race.hopPort(c.hyPort, c.hyHop), st, via)
            outs = listOf(XrayHyBridge(nativeLibDir, dir.path, 0, c.hyServer, c.hyPort, c.hyPassword, c.hySni, c.hyPin, c.hyObfs).outbound(id, "127.0.0.1", link.port))
        } else {
            val b = XrayBridge(nativeLibDir, dir.path, c.vServer, c.vPort, c.xrayOuts, emptyList(), c.stream, 0, c.vMux, fragment = c.vFragment, sniMixed = c.vSniMixed, fragMode = c.vFragMode, ech = c.vEch)
            link = if (b.overUdp) UdpLink(c.vServer, c.vPort, st, via) else TcpLink(c.vServer, c.vPort, st, via)
            outs = b.laneOutbounds(id, "127.0.0.1", link.port)
        }
        link.start(); cellOuts += outs
        return CellWay(id, port, p.name, link, st)
    }

    private val ids get() = all.map { it.id } + cells.map { it.id }
    private fun one(id: String) = all.first { it.id == id }

    /** Go على أندرويد مابيعرفش DNS الجهاز: الأسماء بتتحل هنا */
    private fun ip(host: String) = if (AddressPool.v4(host) != null) host else runCatching { java.net.InetAddress.getAllByName(host).first { it.address.size == 4 }.hostAddress }.getOrNull() ?: host

    private fun outbounds(o: One): List<JSONObject> { val c = o.lane.cfg; return when (c.transport) {
        TransportMode.HYSTERIA -> listOf(XrayHyBridge(nativeLibDir, dir.path, 0, ip(c.hyServer), c.hyPort, c.hyPassword, c.hySni, c.hyPin, c.hyObfs, c.hyHop).outbound(o.id))
        TransportMode.AMNEZIAWG -> listOf(JSONObject().put("tag", o.id).put("protocol", "socks").put("settings", JSONObject().put("address", "127.0.0.1").put("port", o.awgPort)))
        else -> XrayBridge(nativeLibDir, dir.path, c.vServer, c.vPort, c.xrayOuts, emptyList(), c.stream, 0, c.vMux,
            fragment = c.vFragment, sniMixed = c.vSniMixed, fragMode = c.vFragMode, ech = c.vEch).laneOutbounds(o.id, ip(c.vServer), c.vPort)
    } }

    internal fun configJson(): String {
        val ad = if (adBlock) AdBlock.rule() else null
        fun socks(tag: String, port: Int) = JSONObject().put("tag", tag).put("listen", "127.0.0.1").put("port", port).put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
        val ins = JSONArray().put(socks("socks-in", inner).apply { if (ad != null) put("sniffing", AdBlock.sniffing()) })
        all.forEach { ins.put(socks("in.${it.id}", it.port)) }
        cells.forEach { ins.put(socks("in.${it.id}", it.port)) }
        val outs = JSONArray().put(JSONObject().put("tag", "none").put("protocol", "blackhole"))
        all.forEach { o -> outbounds(o).forEach { outs.put(it) } }
        cellOuts.forEach { outs.put(it) }
        if (ad != null) outs.put(AdBlock.outbound())
        val sys = JSONObject().put("statsOutboundUplink", true).put("statsOutboundDownlink", true)
        return JSONObject().put("log", JSONObject().put("loglevel", "warning").apply { if (ad == null) put("access", "none") })
            .put("inbounds", ins).put("outbounds", outs).put("routing", routing(ids, brain.on, ad))
            .put("stats", JSONObject()).put("policy", JSONObject().put("system", sys))
            .put("api", JSONObject().put("tag", "api").put("listen", "127.0.0.1:$api").put("services", JSONArray().put("RoutingService")))
            .put("metrics", JSONObject().put("tag", "metrics").put("listen", "127.0.0.1:$stat")).toString()
    }

    private fun run(vararg a: String) = ProcessBuilder(listOf(File(nativeLibDir, "libxray.so").path) + a).redirectErrorStream(true)
        .apply { environment()["XRAY_LOCATION_ASSET"] = dir.path; environment()["HOME"] = dir.path }.start()

    /** يشغّل المحرّك ويفحص الأربعة مع بعض. بيرمي خطأ لو ولا طريق رد */
    fun start() {
        val bin = File(nativeLibDir, "libxray.so")
        require(bin.exists()) { "libxray.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        dir.mkdirs()
        val f = File(dir, "team-$socksPort.json")
        try {
            f.writeText(configJson())
            val p = LocalPort.launch(inner, { over }) { run("run", "-c", f.path) }; proc = p
            if (over) gone()
            Thread({ runCatching { p.inputStream.bufferedReader().forEachLine(::onLog) } }, "team-log").apply { isDaemon = true; start() }
            val t = now
            while (!Race.answers(cells.lastOrNull()?.port ?: all.last().port)) {
                if (!p.isAlive || now - t > 8000) throw IOException("لم يبدأ المحرّك — $lastError")
                Thread.sleep(40)
            }
        } finally { f.delete() }   // الملف فيه أسرار الطرق
        routed = brain.on
        val ok = firstUp(brain.on).ifEmpty { firstUp(all.filter { !it.lane.guest }.map { it.id } - brain.on.toSet()) }
        if (over) gone()
        if (ok.isEmpty()) throw IOException("No fast way answers | لا يردّ أي طريق من الطرق السريعة الآن ($lastError)")
        brain.started(ok, now)
        if (brain.on.isEmpty()) ok.forEach { brain.join(it, true, now) }
        route()
        bond?.let { it.start(); it.tick(brain.on); it.awaitUp(2_500) }
        if (over) gone()
        val lead = all[0].takeIf { it.lane.lead && it.id in brain.on }
        say((lead?.let { "متصل ${together(brain.on.size)}، ويبدأ من ${it.name}." } ?: "متصل ${together(brain.on.size)}.") + " إذا ضعف أحدها حلّ مكانه طريق احتياطي.", false)
        AppLog.i(TAG, "أسرع الطرق معاً: ${brain.on.joinToString("، ") { one(it).lane.way.label }} · احتياطي ${brain.spares}")
        running = this
        Thread({ watch() }, "team-watch").apply { isDaemon = true; start() }
        if (buildNext) { buildNext = false; build() }
    }

    // ---------- 2.99.68 «السرب» (problems.md #132) ----------

    /** المفتاح اتغيّر والاتصال شغّال: من غير إعادة اتصال. false = محتاج «التنزيل المتوازي» الأول */
    fun swarm(on: Boolean): Boolean {
        if (bond == null) return false
        if (on == (swarm != null)) return true
        swarm = if (on) SwarmBrain(line, saved) else null
        return true
    }

    /** ثانية من ثواني السرب: القراءات الجديدة، والعدد المطلوب */
    private fun swarmTick() {
        val b = bond ?: return; val s = swarm
        if (s == null) { if (brain.n > TeamBrain.SIZE) resize(TeamBrain.SIZE); return }
        b.goods().forEach { (t, n) -> s.good(t, n) }
        if (b.view().st != BondView.St.ON) return
        s.have = brain.able
        val to = s.tick(now, b.upCount)
        if (to != brain.n) resize(to)
        if (building && s.busy) began = true else if (building && began && !s.busy) meter?.stop()
        if (s.best != saved && !s.busy) { saved = s.best; swarmSave(saved) }
    }

    /** يكبر أو يصغر من غير ما يقطع حاجة: الجديد بيتفحص الأول، واللي بيخرج اتصالاته المفتوحة بتكمّل على الباقي */
    private fun resize(to: Int) {
        val on = brain.on; val was = brain.n
        if (to > was) {
            crews[was] = on
            repeat(2) { val ask = brain.grow(to); if (ask.isNotEmpty() && !over) pings(ask, 4_000).forEach { (id, ok) -> brain.join(id, ok, now) } }
        } else brain.shrink(to, crews[to].orEmpty())
        route()
        bond?.tick(brain.on)
        AppLog.i("SWARM", "${on.size} ← ${brain.on.size} عنواناً (المطلوب $to)")
    }

    /** يقيس دلوقتي بتنزيل تجريبي بدل ما يستنى تنزيل حقيقي. بيقف أول ما يعرف العدد المناسب */
    fun build(): Boolean {
        val s = swarm ?: return false
        if (building) return true
        building = true; began = false; s.kick(); publish()
        pool.execute {
            val m = WifiHunterMeter(object : WifiLanes {
                override suspend fun prepare(ways: List<WifiWay>) = Unit
                override suspend fun open(w: WifiWay) = ServerTester.socksProxy(socksPort)
                override fun close(w: WifiWay) = Unit
            }, sources)
            meter = m
            try {
                val from = now
                while (!over && swarm === s && !(began && !s.busy) && now - from < BUILD_MS && m.used < BUILD_BYTES) {
                    val x = runBlocking { m.down(all[0].lane.way.copy(id = "all"), 50_000_000, 15_000, 4) }
                    if (!x.ok && !over) Thread.sleep(1_000)
                }
            } catch (e: Exception) { if (!over) AppLog.w("SWARM", "التنزيل التجريبي", e) }
            finally { m.stop(); meter = null; building = false; spend(m.used); if (!over) publish() }
        }
        return true
    }

    /** يفحصهم مع بعض: أول واحد يرد بيدّي الباقي [GRACE_MS] */
    private fun firstUp(ids: List<String>): Set<String> {
        val got = java.util.concurrent.LinkedBlockingQueue<Pair<String, Boolean>>()
        ids.forEach { id -> pool.execute { got.add(id to ping(one(id), START_MS.toInt(), boot = true)) } }
        val ok = LinkedHashSet<String>(); var end = now + START_MS; var n = 0
        while (n < ids.size && !over) {
            val (id, up) = got.poll((end - now).coerceAtLeast(1), TimeUnit.MILLISECONDS) ?: break
            n++
            if (up) { if (ok.isEmpty()) end = minOf(end, now + GRACE_MS); ok += id }
        }
        return ok
    }

    private fun onLog(line: String) {
        if (line.contains(" accepted ")) { AdBlock.onLogLine(line); return }
        if (!line.contains("fail", true) && !line.contains("[Error]")) return
        lastError = line.takeLast(220)
        // طريق واقع = سطر لكل اتصال: أول كام سطر في الدقيقة كفاية
        val m = now / 60_000; if (m != logMin) { logMin = m; logN = 0 }
        if (logN++ < 5) AppLog.i(TAG, "xray: $line")
    }
    private var logMin = 0L; private var logN = 0

    /** طلب صغير من الطريق ده بالذات. أي رد HTTP = عايش */
    private fun ping(o: One, ms: Int, boot: Boolean = false): Boolean = try {
        if (o.awg != null && !o.awg.isAlive()) {
            // مصافحته بتاخد ثواني: وقت الاتصال بنستناها، وبعد كده بتقوم في الخلفية والفحص الجاي يشوفها
            if (!boot) { pool.execute { bootAwg(o.awg) }; throw IOException("AmneziaWG down") }
            bootAwg(o.awg)
        }
        val u = URL(pingUrl)
        Socket(ServerTester.socksProxy(o.port)).use { s ->
            s.soTimeout = ms
            s.connect(InetSocketAddress.createUnresolved(u.host, if (u.port < 0) 80 else u.port), ms)
            s.getOutputStream().apply { write("GET ${u.file} HTTP/1.1\r\nHost: ${u.host}\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
            s.getInputStream().bufferedReader().readLine().orEmpty().startsWith("HTTP/")
        }
    } catch (_: Exception) { false }

    private fun bootAwg(a: AwgBridge) { runCatching { a.start() }.onFailure { runCatching { a.kill() } }; if (over) a.stop() }

    /** بايتات كل طريق لحد دلوقتي (رفع، تنزيل) */
    private fun counters(): Map<String, Pair<Long, Long>>? = try {
        // سوكت مباشر: أندرويد بيمنع http:// العادي في HttpURLConnection، حتى على 127.0.0.1 (والمعمل مابيكشفش ده). HTTP/1.0 = من غير chunked
        val body = Socket(Proxy.NO_PROXY).use { s ->
            s.soTimeout = 1000
            s.connect(InetSocketAddress("127.0.0.1", stat), 1000)
            s.getOutputStream().apply { write("GET /debug/vars HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n".toByteArray()); flush() }
            s.getInputStream().bufferedReader().readText().substringAfter("\r\n\r\n")
        }
        val o = JSONObject(body).getJSONObject("stats").getJSONObject("outbound")
        all.associate { a -> a.id to (o.optJSONObject(a.id)?.let { it.optLong("uplink") to it.optLong("downlink") } ?: (0L to 0L)) }
    } catch (_: Exception) { null }

    /** يوزّع الاتصالات الجديدة على الشغّالين دلوقتي */
    private fun route(): Boolean {
        val on = brain.on
        if (on == routed || on.isEmpty()) return true
        val f = File(dir, "route-$socksPort.json")
        val ok = try {
            f.writeText(JSONObject().put("routing", routing(ids, on, if (adBlock) AdBlock.rule() else null)).toString())
            val p = run("api", "adrules", "--server=127.0.0.1:$api", "--timeout=3", f.path)
            val out = pool.submit<String> { p.inputStream.bufferedReader().readText() }
            if (!p.waitFor(4, TimeUnit.SECONDS)) { p.destroyForcibly(); false }
            else (p.exitValue() == 0).also { if (!it) AppLog.w(TAG, "لم يُطبَّق التبديل: ${out.get(1, TimeUnit.SECONDS).take(200)}") }
        } catch (e: Exception) { AppLog.w(TAG, "لم يُطبَّق التبديل", e); false }
        finally { f.delete() }
        if (ok) routed = on
        return ok
    }

    private fun together(n: Int) = when (n) { 1 -> "بطريق واحد الآن"; 2 -> "بطريقين معاً"; 3 -> "بثلاثة طرق معاً"; 4 -> "بأربعة طرق معاً"; else -> "بـ $n طرق معاً" }
    private fun rest(n: Int) = when (n) { 1 -> "والطريق الباقي يعمل كما هو"; 2 -> "والطريقان الباقيان يعملان كما هما"; 3 -> "والثلاثة الباقية تعمل كما هي"; else -> "والباقي يعمل كما هو" }

    private fun say(s: String, bad: Boolean) { note = s; warn = bad; publish() }
    @Synchronized private fun publish() {
        if (over) return
        val on = brain.on
        for (id in on - slots.toSet()) slots.indexOfFirst { it !in on }.let { if (it >= 0) slots[it] = id else slots += id }
        // السرب صغر: أماكن اللي خرجوا بتتشال
        while (slots.size > brain.n) { val i = slots.indexOfLast { it !in on }; if (i < 0) break; slots.removeAt(i) }
        val sw = swarm?.view(building, bond?.serverLevel?.let { it < TeamBond.SERVER }, now)
        if (sw != null && sw.steps.isNotEmpty()) lastSwarm = System.currentTimeMillis() to sw
        view.value = TeamView(slots.map { id -> one(id).lane.let { TeamView.Row(it.way, (brain[id]?.bps ?: 0.0) / 1e6, it.mbps, id in on) } }, brain.spares, note, warn, bond?.view(), sw)
    }

    private fun out(ids: List<String>, why: String) {
        val names = ids.joinToString("، ") { one(it).name }
        AppLog.w(TAG, "$names: $why — يعمل الآن ${brain.on.joinToString("، ") { one(it).name }}")
        route()
        if (brain.n > TeamBrain.SIZE) publish() else say("ضعف $names، ${rest(brain.on.size)}.", true)   // واحد من 24 مش خبر
    }

    private fun watch() {
        var quietAt = now; var seen = 0L; var wantAt = 0L
        while (!over && isAlive()) {
            if (woke) { woke = false; brain.calm(now, CALM_MS); swarm?.reset() }
            val waiting = brain.on.any { (brain[it]?.silentAt ?: 0L) > 0 }
            // مفيش حركة من نص دقيقة: القراءة كل 5 ثواني كفاية
            Thread.sleep(if (waiting) 500 else if (now - quietAt > 30_000 && !building) 4_000 else 1_000)
            try {
                if (woke) continue
                if (!over) bond?.tick(brain.on)
                if (bond?.riding == true) { quietAt = now; publish(); continue }   // مفيش واي فاي نحكم على طرقه
                swarmTick()
                val c = counters() ?: continue
                val sum = c.values.sumOf { it.first + it.second } + (bond?.cellBytes ?: 0L); if (sum != seen) { seen = sum; quietAt = now }
                val ask = brain.tick(now, c)
                val alive = ask.filter { it.second == TeamBrain.Ask.ALIVE }.map { it.first }
                if (alive.isNotEmpty()) {
                    val res = pings(brain.jury(alive))
                    if (woke) continue   // الفحص بدأ والشبكة لسه غايبة: مايتحكمش بيه
                    brain.alive(alive, res, now).takeIf { it.isNotEmpty() }?.let { out(it, "لا يردّ") }
                }
                ask.firstOrNull { it.second == TeamBrain.Ask.SPEED }?.first?.let { id -> brain.rival(id)?.let { r ->
                    val (a, b) = speeds(id, r)
                    AppLog.i(TAG, "${one(id).name} أبطأ من غيره: ${"%.1f".format(java.util.Locale.US, a)} أمام ${"%.1f".format(java.util.Locale.US, b)} Mbps")
                    if (brain.speed(id, a, b, now)) out(listOf(id), "ضعف")
                } }
                bond?.unfit()?.let { id -> if (brain.unfit(id, now)) {
                    AppLog.w(TAG, "${one(id).name} يعمل لكنه لا يصل إلى خدمة التنزيل المتوازي على الخادم — يحلّ مكانه احتياطي"); route()
                } }
                if (now >= wantAt) brain.wanted()?.let { id ->
                    if (brain.join(id, ping(one(id), 4_000), now) && route()) {
                        AppLog.i(TAG, "دخل ${one(id).lane.way.label} (احتياطي ${brain.spares})")
                        if (brain.n > TeamBrain.SIZE) publish() else say(if (warn) "حلّ ${one(id).name} مكانه من دون أن ينقطع الاتصال." else "انضم ${one(id).name}.", false)
                    } else wantAt = now + 1_000
                }
                if (routed != brain.on) route()
                publish()
            } catch (e: InterruptedException) { return } catch (e: Exception) { if (!over) AppLog.w(TAG, "المتابعة", e) }
        }
    }

    private fun pings(ids: List<String>, ms: Int = 2_000): Map<String, Boolean> =
        ids.map { it to pool.submit<Boolean> { ping(one(it), ms) } }.associate { (id, f) -> id to f.answer() }
    private fun Future<Boolean>.answer() = try { get(9, TimeUnit.SECONDS) } catch (e: java.util.concurrent.ExecutionException) { false } catch (e: java.util.concurrent.TimeoutException) { cancel(true); false }

    /** المشكوك فيه وواحد سليم **في نفس اللحظة**: نفس زحمة الخط على الاتنين. لحد ميجابايت لكل واحد */
    private fun speeds(a: String, b: String): Pair<Double, Double> {
        val m = WifiHunterMeter(object : WifiLanes {
            override suspend fun prepare(ways: List<WifiWay>) = Unit
            override suspend fun open(w: WifiWay) = ServerTester.socksProxy(one(w.id).port)
            override fun close(w: WifiWay) = Unit
        }, sources)
        return try { runBlocking {
            fun go(id: String) = async { m.down(one(id).lane.way.copy(id = id), 1_000_000, 2_500, 2).mbps }
            val x = go(a); val y = go(b); x.await() to y.await()
        } } finally { m.stop() }
    }

    /** 2.99.60 «قِس الفرق»: أسرع طريق لوحده، وبعده المدخل اللي التطبيقات بتستخدمه — بالدور [TeamGain.RUNS] مرات. بيرجّع القياس وبايتاته */
    suspend fun gain(step: (Float) -> Unit): Pair<TeamGain, Long> {
        val on = brain.on; val best = on.map { one(it) }.maxByOrNull { it.lane.mbps } ?: all[0]
        val m = WifiHunterMeter(object : WifiLanes {
            override suspend fun prepare(ways: List<WifiWay>) = Unit
            override suspend fun open(w: WifiWay) = ServerTester.socksProxy(if (w.id == "one") best.port else socksPort)
            override fun close(w: WifiWay) = Unit
        }, sources)
        try {
            val r = listOf("one", "all").associateWith { ArrayList<Double>() }; val n = TeamGain.RUNS * 2; var i = 0
            step(0f)
            repeat(TeamGain.RUNS) { for (id in listOf("one", "all")) {
                r.getValue(id) += if (over) 0.0 else m.down(best.lane.way.copy(id = id), TeamGain.BYTES, TeamGain.MS, 4).mbps
                step(++i / n.toFloat())
            } }
            return TeamGain(TeamGain.mean(r.getValue("one")), TeamGain.mean(r.getValue("all")), on.size, best.name, System.currentTimeMillis(), bond?.view()?.st == BondView.St.ON) to m.used
        } finally { m.stop() }
    }

    fun isAlive() = !over && proc?.isAlive == true && bond?.broken != true
    val parallel get() = bond != null
    /** 2.99.58: الواي فاي راح وبيانات الجوال جاهزة ← اللي مفتوح يكمّل عليها لحد ما الواي فاي يرجع ([rideEnd]) */
    fun ride(): Boolean = bond?.ride() == true
    val riding get() = bond?.ridingOk == true
    fun rideEnd() { bond?.rideEnd(brain.on) }
    @Volatile private var woke = false
    /** 2.99.59 (#120): الهاتف صحي أو الشبكة رجعت: الطرق تتفتح من جديد حالاً، ومحدش يتحكم عليه وهو لسه بيقوم */
    fun wake() { woke = true; bond?.net() }
    fun diag() = "alive=${isAlive()}${bond?.let { " ${it.diag()}" } ?: ""} on=${brain.on.joinToString("+") { one(it).name }} spare=${brain.spares}${swarm?.let { s -> " swarm=${s.phase}/${s.size}>${s.target} best=${s.best} have=${s.have} steps=${s.steps.joinToString(",") { "${it.n}:${"%.1f".format(java.util.Locale.US, it.mbps)}${if (it.ok) "" else "x"}" }} server=${bond?.serverLevel}" } ?: ""} lastError=$lastError"
    /** «أسرع 4 طرق معاً (Hysteria2 وAmneziaWG)» — [WifiHunter] بيعرف منها إن مفتاح AmneziaWG مشغول */
    val label get() = "أسرع ${all.size.coerceAtMost(TeamBrain.SIZE)} طرق معاً (${all.filter { it.awg != null || it.id in brain.on }.map { it.lane.way.family }.distinct().joinToString(" و")})"

    fun stop() {
        if (over) return
        over = true
        shut()
        pool.shutdown()
    }
    private fun shut() {
        if (running === this) running = null
        view.value = null
        meter?.stop()
        bond?.stop()
        all.forEach { o -> o.awg?.let { a -> runCatching { pool.execute { runCatching { a.stop() } } }.onFailure { a.stop() } } }
        proc?.let { LocalPort.kill(it) }
    }
    /** 2.99.66 (#129): [stop] اتنادى و[start] لسه في النص ← اللي اتشغّل بعده يتقفل */
    private fun gone(): Nothing { shut(); throw InterruptedException("cancelled") }
}
