package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TransportMode
import com.redteam.snitunnel.TunnelConfig
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 2.99.94 «جلستان معاً» (problems.md #174). SIDE = كل جلسة بتطلع لوحدها، NESTED = الجلسة 2 ماشية جوه الجلسة 1 */
enum class DualMode { OFF, SIDE, NESTED; companion object { fun of(s: String?) = entries.firstOrNull { it.name.equals(s, true) } ?: OFF } }

/** إعداد الجلستين كامل. الاسم في كل جلسة زي ما المستخدم حفظه: مفيش أسماء بديلة هنا */
class DualPlan(val mode: DualMode, val one: TunnelConfig, val two: TunnelConfig, val nameOne: String, val nameTwo: String)

/** اللي الشاشة بتعرضه. [active] = الجلسة اللي الاتصالات الجديدة بتروح عليها (0 = ولا واحدة، النت واقف) */
data class DualView(val mode: DualMode, val active: Int, val one: Leg, val two: Leg, val note: String, val warn: Boolean, val strict: Boolean) {
    enum class St { OFF, OPENING, ON, CLOSING, DOWN }
    data class Leg(val name: String, val st: St, val bytes: Long)
}

/** إيه اللي ينفع مع إيه — منطق صافي */
object DualRules {
    /** SSH وAuto لأ: SSH مابيعدّيش UDP في SOCKS، وAuto ممكن يقع على SSH */
    fun usable(p: ServerProfile) = p.protocol.implemented && p.protocol != ProtocolType.SMART && (p.protocol.isXray || p.protocol.isHysteria || p.protocol.isAwg)
    fun inner(p: ServerProfile) = usable(p) && !p.protocol.isAwg

    /** null = تمام */
    fun problem(mode: DualMode, a: ServerProfile?, b: ServerProfile?): String? = when {
        mode == DualMode.OFF -> null
        a == null -> "اختر الجلسة 1"
        b == null -> "اختر الجلسة 2"
        a.id == b.id -> "اختر طريقين مختلفين"
        !usable(a) || !usable(b) -> "طرق SSH وAuto لا تعمل هنا. اختر Hysteria2 أو AmneziaWG أو إحدى طرق Xray"
        a.protocol.isAwg && b.protocol.isAwg -> "لا تعمل جلستا AmneziaWG معاً"
        mode == DualMode.NESTED && !inner(b) -> "لا يعمل AmneziaWG داخل جلسة أخرى. اجعله الجلسة 1"
        else -> null
    }
}

/**
 * 2.99.94 «جلستان معاً» (طلب علي، problems.md #174): VPN واحد وجلستين بالخادم.
 *
 * كل جلسة محرّك لوحده على منفذ داخلي ([Engine])، وقدّامهم موزّع Xray واحد على [socksPort] بيقرر الاتصال الجديد يروح فين. التبديل بـ
 * `xray api adrules` من غير ما tun2socks أو الـ VPN يتلمسوا، وقفل محرّك جلسة = كل اتصالاتها اتقفلت فعلاً.
 *
 * - **SIDE:** الجلسة 1 الأول، والجلسة 2 تتفتح وتتجرّب، وبعدها الجديد يروح عليها. القديم يكمّل [DRAIN_MS] والجلسة 1 تتقفل.
 * - **SIDE + [strictAsk]:** الجلسة 1 مابتتفتحش خالص. الجلسة 2 وقعت = النت واقف لحد ما ترجع.
 * - **NESTED:** مخرج الجلسة 2 بيتصل من جوه الجلسة 1 (dialerProxy)، فكل البايتات بتعدّي في الجلسة 1.
 *
 * كل القرارات في خيط واحد ([loop])، وفتح الجلسات في [pool].
 */
class DualBridge(
    private val nativeLibDir: String, workDir: String, private val socksPort: Int, private val plan: DualPlan,
    private val strictAsk: () -> Boolean, private val engine: (TunnelConfig, Int) -> Engine,
    private val pingUrl: String = "http://www.gstatic.com/generate_204", private val drainMs: Long = DRAIN_MS
) {
    interface Engine { fun open(); fun close(); val alive: Boolean }

    companion object {
        private const val TAG = "DUAL"
        const val DRAIN_MS = 60_000L
        private const val CHECK_MS = 60_000L   // ساكتة خالص: طلب كل دقيقة عشان البطارية
        private const val PING_MS = 6_000
        internal const val ONE = "one"; internal const val TWO = "two"; internal const val NONE = "none"
        val view = MutableStateFlow<DualView?>(null)

        /** عدّاد كل جلسة من أول ما المستخدم اتصل: إعادة الاتصال مابتصفّرهوش */
        private val past = LongArray(3)
        fun resetCounters() = synchronized(past) { past.fill(0) }

        internal fun routing(target: Int, ad: JSONObject?): JSONObject {
            fun rule(tag: String, from: String, to: String) = JSONObject().put("type", "field").put("ruleTag", tag).put("inboundTag", JSONArray().put(from)).put("outboundTag", to)
            val r = JSONArray().put(rule("p1", "in.one", ONE)).put(rule("p2", "in.two", TWO))
            if (ad != null) r.put(ad)
            return JSONObject().put("rules", r.put(rule("main", "socks-in", when (target) { 1 -> ONE; 2 -> TWO; else -> NONE })))
        }
    }

    private class Leg(val n: Int, val name: String, val cfg: TunnelConfig, val port: Int, val probe: Int) {
        @Volatile var st = DualView.St.OFF
        @Volatile var engine: Engine? = null
        @Volatile var bytes = 0L
        @Volatile var up = 0L; @Volatile var down = 0L
        var fails = 0; var nextAt = 0L
    }

    private val nested = plan.mode == DualMode.NESTED
    private val strict get() = !nested && strictAsk()
    private val dir = File(workDir.ifBlank { nativeLibDir }, "dual")
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "dual").apply { isDaemon = true } }
    private val api: Int; private val stat: Int; private val innerStat: Int
    /** اللي الجلسة 2 عدّته في الجلسة 1 (جوه بعض): من المحرّك الشغّال، ومن اللي اتقفلوا قبله */
    @Volatile private var carried = 0L; @Volatile private var carriedPast = 0L
    private val one: Leg; private val two: Leg
    @Volatile private var proc: Process? = null
    @Volatile private var over = false
    @Volatile private var target = 0
    @Volatile private var routed = -1
    @Volatile private var lastError = "-"
    @Volatile private var checkNow = false
    private var note = ""; private var warn = false
    private var drainAt = 0L; private var checkAt = 0L; private var okAt = 0L; private var seenUp = 0L; private var seenDown = 0L; private var bad = 0
    private val now get() = System.nanoTime() / 1_000_000

    init {
        val f = Race.freePorts(7)
        api = f[0]; stat = f[1]; innerStat = f[6]
        one = Leg(1, plan.nameOne, plan.one, f[2], f[4]); two = Leg(2, plan.nameTwo, plan.two, f[3], f[5])
    }

    // ---------- الموزّع ----------

    /** مخرج الجلسة 2 وهي جوه الجلسة 1. العنوان بيتحل على الخادم، والتقسيم (Fragment) مالوش لازمة هنا */
    internal fun innerOut(): JSONObject {
        val c = plan.two
        val o = if (c.transport == TransportMode.HYSTERIA) XrayHyBridge(nativeLibDir, dir.path, 0, c.hyServer, c.hyPort, c.hyPassword, c.hySni, c.hyPin, c.hyObfs).outbound(TWO)
            else XrayBridge(nativeLibDir, dir.path, c.vServer, c.vPort, c.xrayOuts, emptyList(), c.stream, 0, c.vMux, sniMixed = c.vSniMixed, ech = c.vEch).laneOutbounds(TWO, c.vServer, c.vPort).first()
        val st = o.getJSONObject("streamSettings")
        st.put("sockopt", (st.optJSONObject("sockopt") ?: JSONObject()).put("dialerProxy", ONE))
        return o
    }

    internal fun configJson(): String {
        val ad = if (nested) AdBlock.rule() else null   // جنب بعض: كل محرّك بيحجب لوحده
        fun inb(tag: String, port: Int) = JSONObject().put("tag", tag).put("listen", "127.0.0.1").put("port", port).put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
        fun via(l: Leg, tag: String) = JSONObject().put("tag", tag).put("protocol", "socks").put("settings", JSONObject().put("address", "127.0.0.1").put("port", l.port))
        val outs = JSONArray().put(JSONObject().put("tag", NONE).put("protocol", "blackhole")).put(via(one, ONE)).put(via(two, TWO))
        if (ad != null) outs.put(AdBlock.outbound())
        return JSONObject().put("log", JSONObject().put("loglevel", "warning").apply { if (ad == null) put("access", "none") })
            .put("inbounds", JSONArray().put(inb("socks-in", socksPort).apply { if (ad != null) put("sniffing", AdBlock.sniffing()) }).put(inb("in.one", one.probe)).put(inb("in.two", two.probe)))
            .put("outbounds", outs).put("routing", routing(target, ad))
            .put("stats", JSONObject()).put("policy", quick())
            .put("api", JSONObject().put("tag", "api").put("listen", "127.0.0.1:$api").put("services", JSONArray().put("RoutingService")))
            .put("metrics", JSONObject().put("tag", "metrics").put("listen", "127.0.0.1:$stat")).toString()
    }

    /**
     * الجلسة 2 وهي جوه الجلسة 1: محرّك لوحدها برضه. لو كانت جوه الموزّع، Hysteria2 كانت هتفضل ماسكة اتصال QUIC الميت لحد دقيقتين
     * بعد ما الخادم يرجع. كده وقعت = اتقفلت وبدأت من جديد.
     */
    private inner class Inner(val port: Int) : Engine {
        @Volatile var p: Process? = null
        @Volatile var shut = false
        override val alive get() = p?.isAlive == true
        override fun open() {
            val f = File(dir, "inner-$port.json")
            try {
                f.writeText(JSONObject().put("log", JSONObject().put("loglevel", "warning").put("access", "none"))
                    .put("inbounds", JSONArray().put(JSONObject().put("listen", "127.0.0.1").put("port", port).put("protocol", "socks").put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))))
                    .put("outbounds", JSONArray().put(innerOut()).put(JSONObject().put("tag", ONE).put("protocol", "socks").put("settings", JSONObject().put("address", "127.0.0.1").put("port", one.port))))
                    .put("stats", JSONObject()).put("policy", quick()).put("metrics", JSONObject().put("tag", "metrics").put("listen", "127.0.0.1:$innerStat")).toString())
                val x = LocalPort.launch(port, { over || shut }) { run("run", "-c", f.path) }; p = x
                if (shut) { LocalPort.kill(x); throw InterruptedException("cancelled") }
                Thread({ runCatching { x.inputStream.bufferedReader().forEachLine(::onLog) } }, "dual-inner").apply { isDaemon = true; start() }
                val t = now
                while (!Race.answers(port)) { if (!x.isAlive || now - t > 8_000) throw IOException("لم يبدأ محرّك الجلسة 2 — $lastError"); Thread.sleep(40) }
            } finally { f.delete() }
        }
        override fun close() { shut = true; countInner(); carriedPast += carried; carried = 0; p?.let { LocalPort.kill(it) } }
    }

    /** uplinkOnly=0: الموقع قفل ← التطبيق يعرف حالاً. الافتراضي ثانية، وكانت هتتضاف على ثانية المحرّك اللي وراه */
    private fun quick() = JSONObject().put("levels", JSONObject().put("0", JSONObject().put("uplinkOnly", 0)))
        .put("system", JSONObject().put("statsOutboundUplink", true).put("statsOutboundDownlink", true))

    private fun run(vararg a: String) = ProcessBuilder(listOf(File(nativeLibDir, "libxray.so").path) + a).redirectErrorStream(true)
        .apply { environment()["XRAY_LOCATION_ASSET"] = dir.path; environment()["HOME"] = dir.path }.start()

    private fun boot() {
        val f = File(dir, "dual-$socksPort.json")
        try {
            f.writeText(configJson())
            val p = LocalPort.launch(socksPort, { over }) { run("run", "-c", f.path) }; proc = p
            if (over) gone()
            Thread({ runCatching { p.inputStream.bufferedReader().forEachLine(::onLog) } }, "dual-log").apply { isDaemon = true; start() }
            val t = now
            while (!Race.answers(two.probe)) {
                if (!p.isAlive || now - t > 8_000) throw IOException("لم يبدأ الموزّع — $lastError")
                Thread.sleep(40)
            }
        } finally { f.delete() }   // فيه أسرار الطرق
        routed = target
    }

    private var logMin = 0L; private var logN = 0
    private fun onLog(line: String) {
        if (line.contains(" accepted ")) { AdBlock.onLogLine(line); return }
        if (!line.contains("fail", true) && !line.contains("[Error]")) return
        lastError = line.takeLast(220)
        val m = now / 60_000; if (m != logMin) { logMin = m; logN = 0 }
        if (logN++ < 5) AppLog.i(TAG, "xray: $line")
    }

    /** الاتصالات الجديدة تروح على [to]. لو الأمر فشل بيتعاد في اللفة الجاية ([loop]) */
    private fun route(to: Int): Boolean {
        target = to
        if (routed == to) return true
        val f = File(dir, "route-$socksPort.json")
        val ok = try {
            f.writeText(JSONObject().put("routing", routing(to, if (nested) AdBlock.rule() else null)).toString())
            val p = run("api", "adrules", "--server=127.0.0.1:$api", "--timeout=3", f.path)
            val out = pool.submit<String> { p.inputStream.bufferedReader().readText() }
            if (!p.waitFor(4, TimeUnit.SECONDS)) { p.destroyForcibly(); false }
            else (p.exitValue() == 0).also { if (!it) AppLog.w(TAG, "لم يُطبَّق التبديل: ${out.get(1, TimeUnit.SECONDS).take(200)}") }
        } catch (e: InterruptedException) { throw e } catch (e: Exception) { if (!over) AppLog.w(TAG, "لم يُطبَّق التبديل", e); false } finally { f.delete() }
        if (ok) { routed = to; bad = 0; okAt = now; checkAt = now + CHECK_MS; (if (to == 1) one else two).let { seenUp = it.up; seenDown = it.down } }
        return ok
    }

    // ---------- الجلسات ----------

    private fun allowed(l: Leg) = !over && !(l === one && strict)

    /** بيرمي السبب لو مافتحتش */
    private fun open(l: Leg) {
        val e = synchronized(l) {
            if (!allowed(l)) throw InterruptedException("cancelled")
            l.engine?.let { return }
            l.st = DualView.St.OPENING; (if (nested && l === two) Inner(l.port) else engine(l.cfg, l.port)).also { l.engine = it }
        }
        try { e.open() } catch (x: Exception) {
            synchronized(l) { if (l.engine === e) { l.engine = null; l.st = DualView.St.DOWN } }
            runCatching { e.close() }; throw x
        }
        // «منع الرجوع» اتفعّل أو الاتصال اتقفل وهي بتفتح
        if (!synchronized(l) { (l.engine === e && allowed(l)).also { if (it) { l.st = DualView.St.ON; l.fails = 0 } } }) { close(l); runCatching { e.close() }; throw InterruptedException("cancelled") }
        AppLog.i(TAG, "الجلسة ${l.n} فُتحت: ${l.name}")
    }

    private fun close(l: Leg, st: DualView.St = DualView.St.OFF) {
        val e = synchronized(l) { l.st = st; l.engine.also { l.engine = null } } ?: return
        runCatching { e.close() }
        AppLog.i(TAG, "الجلسة ${l.n} أُغلقت: ${l.name}")
    }

    private fun failed(l: Leg, why: String) {
        l.fails++; l.nextAt = now + (5_000L shl (l.fails - 1).coerceAtMost(4)).coerceAtMost(60_000L)
        l.st = DualView.St.DOWN
        if (!over) AppLog.w(TAG, "الجلسة ${l.n} (${l.name}) لا تعمل: $why — محاولة بعد ${(l.nextAt - now) / 1000} ث")
    }

    private fun openLater(l: Leg) {
        if (l.st == DualView.St.OPENING || l.engine != null || now < l.nextAt || !allowed(l)) return
        l.st = DualView.St.OPENING
        pool.execute { try { open(l) } catch (e: Exception) { if (!over && allowed(l)) failed(l, e.message ?: e.javaClass.simpleName) else l.st = DualView.St.OFF } }
    }

    /** طلب صغير من الجلسة دي بالذات. أي رد HTTP = شغّالة */
    private fun ping(l: Leg, ms: Int = PING_MS): Boolean = try {
        val u = URL(pingUrl)
        Socket(ServerTester.socksProxy(l.probe)).use { s ->
            s.soTimeout = ms
            s.connect(InetSocketAddress.createUnresolved(u.host, if (u.port < 0) 80 else u.port), ms)
            s.getOutputStream().apply { write("GET ${u.file} HTTP/1.1\r\nHost: ${u.host}\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
            s.getInputStream().bufferedReader().readLine().orEmpty().startsWith("HTTP/")
        }
    } catch (_: Exception) { false }

    /** بيرمي خطأ لو مفيش جلسة تنفع نبدأ بيها */
    fun start() {
        val bin = File(nativeLibDir, "libxray.so")
        require(bin.exists()) { "libxray.so missing | المكوّن غير موجود في هذا الإصدار أو هذا المعالج. حدّث التطبيق." }
        dir.mkdirs()
        when {
            nested -> {
                open(one); boot()
                val ok = try { open(two); ping(two, 12_000) } catch (e: InterruptedException) { throw e } catch (e: Exception) { lastError = e.message ?: lastError; false }
                if (ok) { route(2); say("تعمل الجلسة 2 داخل الجلسة 1.", false) }
                else { close(two); failed(two, lastError); route(1); say("لم تفتح الجلسة 2 داخل الجلسة 1، فيعمل الاتصال على الجلسة 1 وحدها.", true) }
            }
            strict -> { open(two); target = 2; boot(); say(STRICT_ON, false) }
            else -> try { open(one); target = 1; boot(); say("متصل بالجلسة 1، وجارٍ فتح الجلسة 2…", false) } catch (e: Exception) {
                if (over || e is InterruptedException && !strict || proc != null) throw e
                if (!strict) failed(one, e.message ?: e.javaClass.simpleName)
                open(two); target = 2; boot(); say(if (strict) STRICT_ON else "لم تفتح الجلسة 1، فيعمل الاتصال على الجلسة 2.", !strict)
            }
        }
        if (over) gone()
        if (routed != target) throw IOException("لم يُطبَّق التوجيه — $lastError")
        checkAt = now + CHECK_MS
        Thread({ loop() }, "dual-watch").apply { isDaemon = true; start() }
    }

    private fun loop() {
        while (isAlive()) try {
            Thread.sleep(1_000)
            step()
            if (routed != target) route(target)
            count(); publish()
        } catch (_: InterruptedException) { return } catch (e: Exception) { if (!over) AppLog.w(TAG, "المتابعة", e) }
    }

    private fun step() {
        if (strict && (one.engine != null || one.st != DualView.St.OFF)) {   // المفتاح اتفعّل والاتصال شغّال
            if (target == 1) { route(0); say("أُغلقت الجلسة 1، والإنترنت متوقف حتى تفتح الجلسة 2.", true) } else say(STRICT_ON, false)
            close(one); drainAt = 0
        }
        // محرّك وقع لوحده
        for (l in listOf(one, two)) if (l.st == DualView.St.ON && l.engine?.alive == false) lost(l, "توقف المحرّك")
        if (nested) nestedStep() else sideStep()
        // الجلسة الشغّالة ساكتة: نسألها. مرتين ورا بعض من غير رد = وقعت
        val l = when (target) { 1 -> one; 2 -> two; else -> return }
        // كل اتصال، حتى الفاشل، بيرجّع 12 بايت من محرّك الجلسة نفسه (رد SOCKS) مقابل 13 طالعين. فالعايشة = الراجع أكتر من الطالع،
        // وأي حاجة تانية طالعة (رفع أو طلبات من غير رد) = نسألها بسرعة
        val up = l.up - seenUp; val down = l.down - seenDown; seenUp = l.up; seenDown = l.down
        if (down > up) { checkAt = now + CHECK_MS; okAt = now; bad = 0 }
        else if (up > 0 && bad == 0) checkAt = minOf(checkAt, maxOf(now + 4_000, okAt + 8_000))
        if (checkNow || now >= checkAt) {
            checkNow = false
            if (ping(l)) { bad = 0; okAt = now; checkAt = now + CHECK_MS } else if (++bad >= 2) { bad = 0; lost(if (nested && l === two && !ping(one)) one else l, "لا تردّ") } else checkAt = now + 1_000
        }
    }

    private fun sideStep() {
        if (two.st == DualView.St.ON && target != 2) {
            if (ping(two)) {
                if (route(2)) {
                    AppLog.i(TAG, "الاتصالات الجديدة على الجلسة 2 الآن")
                    if (one.engine != null) { one.st = DualView.St.CLOSING; drainAt = now + drainMs; say("انتقل الاتصال إلى الجلسة 2. تُكمل الاتصالات القديمة على الجلسة 1 حتى ${drainMs / 1000} ثانية ثم تُغلق.", false) }
                    else say(if (strict) STRICT_ON else "يعمل الاتصال على الجلسة 2.", false)
                }
            } else { close(two); failed(two, "فُتحت لكنها لا تصل إلى الإنترنت"); say(if (target == 1) "الجلسة 2 لا تعمل الآن. يستمر الاتصال على الجلسة 1." else DOWN, true) }
        }
        if (drainAt in 1..now && target == 2) { drainAt = 0; close(one); say("يعمل الاتصال على الجلسة 2، والجلسة 1 مغلقة.", false) }
        if (two.engine == null) openLater(two)
        if (target != 2 && one.engine == null) openLater(one)
        if (target == 0 && one.st == DualView.St.ON && allowed(one) && route(1)) say("توقفت الجلسة 2، فعاد الاتصال إلى الجلسة 1.", true)
    }

    private fun nestedStep() {
        if (one.engine == null) { openLater(one); return }
        if (one.st != DualView.St.ON) return
        if (two.st == DualView.St.ON && target != 2) {
            if (ping(two)) { if (route(2)) say("تعمل الجلسة 2 داخل الجلسة 1.", false) } else { close(two); failed(two, lastError) }
        }
        if (two.engine == null) openLater(two)
        if (target == 0 && two.st == DualView.St.DOWN && route(1)) say("الجلسة 2 لا تعمل الآن. يستمر الاتصال على الجلسة 1.", true)
    }

    private fun lost(l: Leg, why: String) {
        AppLog.w(TAG, "الجلسة ${l.n}: $why")
        close(l, DualView.St.DOWN)
        failed(l, why)
        if (nested && l === one) { close(two, DualView.St.DOWN); two.nextAt = 0 }   // اللي جواها راحت معاها
        if (target != l.n && !(nested && l === one)) return
        // الجلسة 1 لسه بتكمّل القديم؟ نرجع لها على طول
        val back = !nested && l === two && one.engine != null && allowed(one)
        drainAt = 0
        if (back) { one.st = DualView.St.ON; if (route(1)) say("توقفت الجلسة 2، فعاد الاتصال إلى الجلسة 1.", true) }
        else { route(0); say(if (nested && l === two) "توقفت الجلسة 2." else if (strict) DOWN_STRICT else DOWN, true) }
    }

    // ---------- الشاشة ----------

    private val STRICT_ON get() = "يعمل الاتصال على الجلسة 2 وحدها، ولا رجوع إلى الجلسة 1."
    private val DOWN get() = "توقف الاتصال، وجارٍ فتحه من جديد…"
    private val DOWN_STRICT get() = "توقفت الجلسة 2. الإنترنت متوقف حتى تعود، ولا رجوع إلى الجلسة 1."

    private fun say(s: String, bad: Boolean) { if (s != note) AppLog.i(TAG, s); note = s; warn = bad; publish() }
    private fun publish() {
        if (over) return
        fun leg(l: Leg) = DualView.Leg(l.name, l.st, synchronized(past) { past[l.n] } + l.bytes)
        view.value = DualView(plan.mode, target, leg(one), leg(two), note, warn, strict)
    }

    /** (طالع، راجع) لكل مخرج — null لو المحرّك مابيردّش */
    private fun stats(port: Int): ((String) -> Pair<Long, Long>)? = try {
        val body = Socket(Proxy.NO_PROXY).use { s ->
            s.soTimeout = 1000; s.connect(InetSocketAddress("127.0.0.1", port), 1000)
            s.getOutputStream().apply { write("GET /debug/vars HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n".toByteArray()); flush() }
            s.getInputStream().bufferedReader().readText().substringAfter("\r\n\r\n")
        }
        val o = JSONObject(body).getJSONObject("stats").getJSONObject("outbound");
        { t -> o.optJSONObject(t).let { (it?.optLong("uplink") ?: 0L) to (it?.optLong("downlink") ?: 0L) } }
    } catch (_: Exception) { null }

    private fun countInner() { stats(innerStat)?.let { val (u, d) = it(ONE); carried = u + d } }
    private fun count() {
        if (nested && two.engine != null) countInner()
        stats(stat)?.let { of ->
            for ((l, t) in listOf(one to ONE, two to TWO)) { val (u, d) = of(t); l.up = u; l.down = d }
        }
        one.bytes = one.up + one.down + carried + carriedPast; two.bytes = two.up + two.down
    }

    fun isAlive() = !over && proc?.isAlive == true
    /** الهاتف صحي أو الشبكة رجعت: نسأل ونفتح حالاً */
    fun wake() { checkNow = true; one.nextAt = 0; two.nextAt = 0 }
    val label get() = if (nested) "جلسة داخل جلسة (${two.name} داخل ${one.name})" else if (strict) "الجلسة 2 وحدها (${two.name})" else "جلستين (${one.name} و${two.name})"
    fun diag() = "alive=${isAlive()} mode=${plan.mode} strict=$strict to=$target/$routed one=${one.st} two=${two.st} lastError=$lastError"

    fun stop() { if (over) return; over = true; shut(); pool.shutdown() }
    private fun shut() {
        count()
        synchronized(past) { past[1] += one.bytes; past[2] += two.bytes }
        view.value = null
        close(two); close(one)
        proc?.let { LocalPort.kill(it) }
    }
    private fun gone(): Nothing { shut(); throw InterruptedException("cancelled") }
}
