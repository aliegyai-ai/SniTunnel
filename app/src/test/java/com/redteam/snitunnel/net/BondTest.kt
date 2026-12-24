package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.99.58 «التنزيل المتوازي» و«بيانات الجوال تساعد الواي فاي» (problems.md #118): [TeamBond] ضد برنامج مزيّف بيسجّل اللي اتقال له وبيرد
 * زي ما الاختبار عايز، وساعة بنقدّمها بإيدنا.
 */
class BondTest {
    private val dir: File = Files.createTempDirectory("bond").toFile()
    private var ms = 1_000L
    private val made = ArrayList<TeamBond>()

    private class Link : LaneLink { override val port = 5000; val cuts = AtomicInteger(); override fun start() = Unit; override fun close() = Unit; override fun cut() { cuts.incrementAndGet() } }
    private class Cell(override var on: Boolean = true) : CellHelp {
        override var cap = 300_000_000L; override var used = 0L
        override fun spend(bytes: Long) { used += bytes }
        val net = object : Via { override fun bind(s: Socket) = Unit; override fun bind(s: DatagramSocket) = Unit; override fun resolve(host: String): InetAddress = InetAddress.getByName("127.0.0.1") }
        var ready = true; var held = false
        override val via get() = if (held && ready) net else null
        override fun hold(want: Boolean) { held = want }
        override val ways = emptyList<ServerProfile>()
    }

    /** [reply] = الرد على كل «WAY»: `@` بتبقى اسم الطريق. فاضي = ساكت */
    private fun bond(reply: String, cell: CellHelp? = null, cells: List<CellWay> = emptyList(), script: String? = null): TeamBond {
        File(dir, KeeperBridge.BIN).apply {
            writeText(script ?: """
                #!/bin/sh
                D='${dir.path}'; echo READY
                while read -r c id rest; do
                  echo "${'$'}c ${'$'}id ${'$'}rest" >> "${'$'}D/cmd"
                  if [ "${'$'}c" = WAY ]; then r=${'$'}(cat "${'$'}D/r.${'$'}id" 2>/dev/null || cat "${'$'}D/r"); [ -z "${'$'}r" ] || echo "${'$'}r" | sed "s/@/${'$'}id/"; fi
                done
            """.trimIndent() + "\n")
            setExecutable(true)
        }
        File(dir, "r").writeText(reply)
        return TeamBond(dir.path, dir, Race.freePorts(1)[0], 2, mapOf("w0" to (1001 to "127.0.0.1:7443"), "w1" to (1002 to "10.8.0.1:7443")), cell, cells, adBlock = false, clock = { ms })
            .also { made += it; it.start() }
    }
    private fun reply(id: String, s: String) = File(dir, "r.$id").writeText(s)
    private fun said() = File(dir, "cmd").let { if (it.exists()) it.readLines().map(String::trim) else emptyList() }
    private fun soon(what: String, ok: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!ok()) { assertTrue("ماحصلش: $what — ${said()}", System.nanoTime() < end); Thread.sleep(10) } }
    private fun TeamBond.go(sec: Int, on: List<String>) = repeat(sec) { ms += 1000; tick(on) }
    private val both = listOf("w0", "w1")

    @After fun clean() { made.forEach { it.stop() }; dir.deleteRecursively() }

    @Test fun waysFollowTheTeam() {
        val b = bond("UP @ 40"); assertEquals(BondView.St.STARTING, b.view().st)
        b.tick(both); soon("دخول الاتنين") { b.view().ways == 2 }
        assertEquals(BondView.St.ON, b.view().st); assertNull(b.view().cell)
        // كل طريق بعنوان keeper زي ما هو شايفه (AmneziaWG بيوصله بعنوان النفق)
        assertEquals(listOf("WAY w0 127.0.0.1:1001 127.0.0.1:7443 free", "WAY w1 127.0.0.1:1002 10.8.0.1:7443 free"), said())
        b.go(3, both); assertEquals(2, said().size)
        b.tick(listOf("w1")); assertEquals(1, b.view().ways); soon("خروج w0") { said().last() == "DEL w0" }
    }

    @Test fun oldServerFallsBackAndTriesAgainLater() {
        val b = bond("FAIL @ OLD keeper"); b.tick(both); soon("ردّ") { said().size == 2 }; Thread.sleep(150)
        b.go(7, both); assertEquals(BondView.St.STARTING, b.view().st)
        b.go(2, both); assertEquals(BondView.St.NO_SERVER, b.view().st); soon("سابهم") { said().count { it.startsWith("DEL") } == 2 }
        b.go(200, both); assertEquals(4, said().size)
        // اتحدّث: بيدخل لوحده في المحاولة الجاية
        File(dir, "r").writeText("UP @ 40"); b.go(110, both); soon("دخل بعد التحديث") { b.view().st == BondView.St.ON }
    }

    @Test fun silentServerGetsLongerThanAnOldOne() {
        val b = bond(""); b.tick(both)
        b.go(20, both); assertEquals(BondView.St.STARTING, b.view().st)
        b.go(6, both); assertEquals(BondView.St.NO_SERVER, b.view().st)
    }

    @Test fun waySeesTheTeamButNotTheServicePort() {
        val b = bond("UP @ 40"); reply("w1", ""); b.tick(both); soon("w0") { b.view().ways == 1 }
        b.go(15, both); assertNull(b.unfit())
        b.go(6, both); assertEquals("w1", b.unfit())
        // والفريق بيبدّله لو عنده احتياطي بس، ومابيرجعش بعد دقيقة
        val t = TeamBrain(listOf("w0" to 9.0, "w1" to 8.0, "w2" to 7.0, "w3" to 6.0, "w4" to 5.0)); t.started(setOf("w0", "w1", "w2", "w3"), 0)
        assertTrue(t.unfit("w1", 0)); assertFalse("w1" in t.on); assertEquals("w4", t.wanted())
        val few = TeamBrain(listOf("w0" to 9.0, "w1" to 8.0)); few.started(setOf("w0", "w1"), 0)
        assertFalse(few.unfit("w1", 0)); assertTrue("w1" in few.on)
    }

    @Test fun mobileDataHelpsWithinItsLimit() {
        val c = Cell(); val s = LaneStats(); val l = Link()
        val b = bond("UP @ 40", c, listOf(CellWay("c00", 3001, "أ", l, s)))
        // مايطلبش بيانات الجوال قبل ما الخادم يثبت إنه بيعرف التنزيل المتوازي
        b.tick(both); assertFalse(c.held); soon("الواي فاي") { b.view().ways == 2 }
        c.ready = false; b.go(1, both); assertTrue(c.held); assertFalse(said().any { "cell" in it })
        b.go(11, both); assertEquals(BondView.CellSt.NO_DATA, b.view().cell!!.st)
        c.ready = true; b.go(1, both); soon("دخلت") { b.view().cell!!.st == BondView.CellSt.READY }
        assertEquals(listOf("PAID 625000 300000000", "WAY cell 127.0.0.1:3001 127.0.0.1:7443 paid"), said().takeLast(2))
        // 100 كيلوبايت في الثانية = بتساعد، وبتتحسب بعناوين الحزم
        s.got(100_000, 105_000); b.go(1, both); assertEquals(105_000L, c.used); assertEquals(BondView.CellSt.HELPING, b.view().cell!!.st)
        assertEquals(0.8, b.view().cell!!.mbps, 0.01)
        // علي رفع الحد وهي شغّالة: البرنامج بياخد الباقي الجديد
        c.cap = 500_000_000; b.go(1, both); soon("الحد الجديد") { said().last() == "PAID 625000 499895000" }
        // خلص: تخرج، والمفتوح عليها يتقفل، وأندرويد ياخد الشبكة
        c.used = c.cap; b.go(1, both); soon("خرجت") { said().last() == "DEL cell" }
        assertFalse(c.held); assertTrue(l.cuts.get() > 0); assertEquals(BondView.CellSt.SPENT, b.view().cell!!.st); assertEquals(2, b.view().ways)
        // يوم جديد
        c.used = 0; b.go(1, both); soon("رجعت") { b.view().cell!!.st != BondView.CellSt.SPENT && said().last().startsWith("WAY cell") }
        c.on = false; b.go(1, both); assertFalse(c.held); assertNull(b.view().cell)
        c.on = true; b.go(1, both); b.stop(); assertFalse("سايب بيانات الجوال شغّالة بعد قطع الاتصال", c.held)
    }

    @Test fun mobileWayThatDoesNotAnswerIsReplaced() {
        val c = Cell(); val b = bond("UP @ 40", c, listOf(CellWay("c00", 3001, "أ", Link(), LaneStats()), CellWay("c01", 3002, "ب", Link(), LaneStats())))
        reply("cell", ""); b.tick(both); soon("الواي فاي") { b.view().ways == 2 }
        b.go(14, both); soon("التاني") { said().last().startsWith("WAY cell 127.0.0.1:3002") }
        b.go(12, both); assertEquals(BondView.CellSt.ASKING, b.view().cell!!.st)
        b.go(1, both); assertEquals(BondView.CellSt.NO_ANSWER, b.view().cell!!.st)       // ولا واحد رد: راحة دقيقة
        val n = said().count { it.startsWith("WAY cell") }; b.go(50, both); assertEquals(n, said().count { it.startsWith("WAY cell") })
        b.go(12, both); soon("من الأول") { said().last().startsWith("WAY cell 127.0.0.1:3001") }
    }

    @Test fun openDownloadsRideOnMobileDataWhenWifiDrops() {
        val c = Cell(); val b = bond("UP @ 40", c, listOf(CellWay("c00", 3001, "أ", Link(), LaneStats())))
        assertFalse(b.ride())
        b.tick(both); soon("الواي فاي") { b.view().ways == 2 }; b.go(1, both); soon("الداتا") { b.view().cell!!.st == BondView.CellSt.READY }
        assertTrue(b.ride()); assertTrue(b.ridingOk); assertEquals(0, b.view().ways); b.go(5, both); assertEquals(0, b.view().ways)
        b.rideEnd(both); soon("رجع الواي فاي") { b.view().ways == 2 }; assertFalse(b.riding)
        c.used = c.cap; assertFalse(b.ride())
    }

    @Test fun crashLoopGivesUpInsteadOfCuttingForever() {
        val b = bond("", script = "#!/bin/sh\necho READY\nsleep 0.1\n")
        repeat(6) { Thread.sleep(400); b.go(1, both) }
        assertTrue(b.broken); assertFalse(TeamBond.usable())
        File(dir, KeeperBridge.BIN).delete(); assertTrue(runCatching { b.start() }.exceptionOrNull() is TeamBond.Broken)
    }

    @Test fun dailyMeter() {
        var day = "2026-12-23"; val disk = ArrayList<Pair<String, Long>>()
        val m = DayMeter({ "2026-12-23" to 40_000_000L }, { d, n -> disk += d to n }, { day })
        assertEquals(40_000_000L, m.used())
        m.add(100_000); m.add(100_000); m.add(-5); assertTrue(disk.isEmpty())
        m.add(100_000); assertEquals("2026-12-23" to 40_300_000L, disk.last())
        m.add(1_000); m.flush(); m.flush(); assertEquals(2, disk.size); assertEquals(40_301_000L, disk.last().second)
        day = "2026-12-24"; assertEquals(0L, m.used()); assertEquals("2026-12-24" to 0L, disk.last())
        m.add(7); assertEquals(7L, m.used())
        // عدّاد من يوم قديم على القرص
        assertEquals(0L, DayMeter({ "2026-12-01" to 99L }, { _, _ -> }, { day }).used())
    }

    /** بيانات الجوال مش جاهزة؟ ولا بايت يطلع من الشبكة الافتراضية (هتتحسب «داتا» وهي واي فاي، أو العكس) */
    @Test fun relayNeverLeaksToTheDefaultNetwork() {
        val lo = InetAddress.getByName("127.0.0.1"); val binds = AtomicInteger()
        fun via() = object : Via { override fun bind(s: Socket) { binds.incrementAndGet() }; override fun bind(s: DatagramSocket) { binds.incrementAndGet() }; override fun resolve(host: String) = lo }
        var now: Via? = null
        ServerSocket(0, 5, lo).use { srv ->
            srv.soTimeout = 300; val st = LaneStats()
            TcpLink("name.invalid", srv.localPort, st) { now }.use { l ->
                l.start()
                Socket(lo, l.port).use { it.soTimeout = 3000; assertEquals(-1, it.getInputStream().read()) }
                assertTrue(runCatching { srv.accept() }.isFailure); assertEquals(0, binds.get()); assertEquals(1, st.noRoute.get())
                now = via()
                Socket(lo, l.port).use { c -> srv.accept().use { s ->
                    c.getOutputStream().write(5); assertEquals(5, s.getInputStream().read()); assertEquals(1, binds.get())
                    // الشبكة راحت: المفتوح يتقفل والوسيط نفسه يفضل
                    c.soTimeout = 3000; l.cut(); assertTrue(runCatching { c.getInputStream().read() }.getOrDefault(-1) == -1)
                } }
                Socket(lo, l.port).use { srv.accept().close() }
            }
        }
        binds.set(0); now = null
        DatagramSocket(0, lo).use { srv -> DatagramSocket(0, lo).use { c ->
            val st = LaneStats(); srv.soTimeout = 300; c.soTimeout = 3000
            UdpLink("name.invalid", srv.localPort, st) { now }.use { l ->
                l.start(); val p = DatagramPacket(ByteArray(9), 9)
                fun send(n: Int) = c.send(DatagramPacket(ByteArray(n), n, lo, l.port))
                send(3); assertTrue(runCatching { srv.receive(p) }.isFailure); assertEquals(0L, st.wire.get())
                now = via(); send(4); srv.receive(p); assertEquals(4, p.length); val from = p.port
                srv.send(DatagramPacket(ByteArray(6), 6, lo, from)); p.length = 9; c.receive(p); assertEquals(6, p.length)
                assertEquals(4L + 6 + 2 * 28, st.wire.get())
                // شبكة جديدة = سوكيت جديد مربوط بيها
                now = via(); p.length = 9; send(5); srv.receive(p); assertFalse(from == p.port); assertEquals(2, binds.get())
            }
        } }
    }

    /** طرق بيانات الجوال مابتدخلش التوزيع العادي أبداً، حتى لو كل الواي فاي وقع */
    @Test fun ordinaryRoutingNeverUsesMobileData() {
        val r = TeamBridge.routing(listOf("w00", "w01", "c00"), listOf("w01"), null)
        assertEquals("[\"w01\"]", r.getJSONArray("balancers").getJSONObject(0).getJSONArray("selector").toString())
        val rules = r.getJSONArray("rules").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertEquals(listOf("in.c00"), rules.filter { it.optString("outboundTag") == "c00" }.map { (it as JSONObject).getJSONArray("inboundTag").getString(0) })
    }
}
