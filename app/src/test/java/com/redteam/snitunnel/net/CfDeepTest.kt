package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.CfDeep.Good
import com.redteam.snitunnel.net.CfDeep.Memory
import com.redteam.snitunnel.net.CfPicker.Addr
import com.redteam.snitunnel.net.CfPicker.Block
import com.redteam.snitunnel.net.CfPicker.End
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/** 2.99.52: اختيار عناوين Cloudflare (CfPicker) وذاكرتها والحكم (CfDeep) — من غير شبكة. العناوين من المدى التجريبي */
class CfDeepTest {
    private fun ip(s: String) = AddressPool.v4(s)!!
    private val lab = Block(ip("198.18.0.0"), 15)
    private fun picker(seed: Long = 1) = CfPicker(listOf(lab), Random(seed))
    private fun CfPicker.take(n: Int, need: Int = 99, end: (Addr) -> End) = List(n) { next(need)!!.also { a -> report(a, end(a)) } }

    @Test fun knownFirstRestedNever() {
        val p = picker()
        p.rest(listOf(ip("198.18.5.5")))
        p.first(listOf("198.18.5.5", "198.18.6.6", "198.18.7.7").map { Addr(ip(it), 443) })
        assertEquals(listOf("198.18.6.6:443", "198.18.7.7:443"), p.take(2) { End.DEAD }.map { "$it" })
        val seen = p.take(3000) { End.DEAD }
        assertEquals("مفيش عنوان بيتكرر", seen.size, seen.toSet().size)
        assertTrue(seen.all { it.ip in lab && it.ip != ip("198.18.5.5") })
    }

    /** بلوك واحد مفتوح ونعرف منه عنوان: لازم نلاقي جيرانه أسرع بكتير من العشوائي، ومن غير ما ناخد أكتر من 2 منه قبل ما نبص بره */
    @Test fun digsAroundSuccessThenSpreads() {
        val open = setOf(ip("198.18.40.0"), ip("198.18.41.0"), ip("198.18.42.0"))
        var tries = 0
        repeat(20) { s ->
            val p = picker(s.toLong()); p.first(listOf(Addr(ip("198.18.40.9"), 443)))
            val got = ArrayList<Long>()
            while (got.size < 4) {
                val a = p.next(4 - got.size)!!; tries++
                val ok = a.port == 443 && (a.ip and 0xFFFFFF00) in open
                p.report(a, if (ok) End.GOOD else End.DEAD); if (ok) got += a.ip and 0xFFFFFF00
            }
            assertTrue("من بلوكين على الأقل: $got", got.toSet().size >= 2)
        }
        assertTrue("العشوائي محتاج حوالي 510 محاولة للعالم ده، وإحنا ${tries / 20}", tries / 20 < 150)
    }

    @Test fun digsNoMoreThanNeeded() {
        val p = picker(); p.first(listOf(Addr(ip("198.18.40.9"), 443)))
        p.report(p.next()!!, End.GOOD)
        val flying = List(60) { p.next(2)!! }
        assertTrue(flying.count { it.ip in Block(ip("198.18.0.0"), 16) && it.ip and 0xFFFFFF00 == ip("198.18.40.0") } <= 3)
    }

    /** بلوك نجح قبل كده (من الذاكرة) والردود لسه مارجعتش: مايخدش كل المحاولات — لو اتقفل، الاحتياطي كله بيقع معاه */
    @Test fun rememberedBlockDoesNotTakeAll() {
        val home = ip("198.18.40.0"); var alone = 0
        repeat(40) { s ->
            val p = picker(s.toLong()); p.learn(home, 6.0, 0.0, 6.0, 0.0)
            val fly = ArrayDeque(List(16) { p.next(3)!! })
            assertTrue("من نفس الـ /24: ${fly.count { it.ip and 0xFFFFFF00 == home }}", fly.count { it.ip and 0xFFFFFF00 == home } <= 4)
            val got = ArrayList<Long>(); val world = Random(s.toLong())
            while (got.size < 3) {
                val a = fly.removeFirst(); val n = a.ip and 0xFFFFFF00
                val ok = a.port == 443 && (n == home || world.nextInt(10) == 0)
                p.report(a, if (ok) End.GOOD else End.DEAD); if (ok) got += n
                fly += p.next(3 - got.size)!!
            }
            if (got.toSet().size == 1) alone++
        }
        println("احتياطي كله من بلوك واحد: $alone من 40"); assertTrue(alone <= 4)
    }

    /** 443 مقفول في كل حتة ومنفذ واحد بديل مفتوح: يتلاقى من غير ما نلف على كل المنافذ لكل عنوان */
    @Test fun findsTheOpenPort() {
        val tries = (1L..20).map { s ->
            val p = picker(s); var n = 0; var got = 0
            while (got < 3) { val a = p.next()!!; n++; val ok = a.port == 2087; p.report(a, if (ok) End.GOOD else End.DEAD); if (ok) got++ }
            n
        }.sorted()
        assertTrue("$tries", tries[10] < 200)
        // المنفذ مفتوح على عُشر العناوين بس، و443 ميت خالص: قبل حد الـ 400 في معظم المرات
        val rare = (1L..40).map { s ->
            val p = picker(s); val r = Random(s * 31); var n = 0
            while (true) { val a = p.next()!!; n++; val ok = a.port == 2087 && r.nextInt(10) == 0; p.report(a, if (ok) End.GOOD else End.DEAD); if (ok) break }
            n
        }
        assertTrue("$rare", rare.count { it > 400 } <= 4)
        // ولو 443 نفسه شغّال مابنضيّعش على المنافذ
        assertTrue(picker().take(100) { if (it.port == 443) End.GOOD else End.DEAD }.count { it.port != 443 } < 10)
    }

    /** من غير TLS: الأساسي 80 والبدايل من مجموعته، ومنفذ TLS مابيتجرّبش حتى لو جه في الاقتراحات */
    @Test fun plainUsesPlainPorts() {
        val p = CfPicker(listOf(lab), Random(1), tls = false); p.first(listOf(Addr(ip("198.18.6.6"), 443), Addr(ip("198.18.6.7"), 8080)))
        val got = p.take(300) { End.DEAD }.map { it.port }
        assertEquals(8080, got[0]); assertEquals(80, got[1])
        assertTrue("${got.toSet()}", got.all { it in setOf(80, 8080, 8880, 2052, 2082, 2086, 2095) } && got.toSet().size > 3)
    }

    @Test fun askFollowsTheMethod() {
        val p = ServerProfile(protocol = ProtocolType.VLESS, vHost = "a.example", vSni = "", vPath = "/p", vNetwork = "ws", vSecurity = "tls")
        assertEquals(CfDeep.Ask("a.example", "/p", "a.example", "ws", true), CfDeep.Ask.of(p))
        assertEquals(false, CfDeep.Ask.of(p.copy(vSecurity = "none"))!!.tls)
        assertEquals("http", CfDeep.Ask.of(p.copy(vNetwork = "xhttp"))!!.kind)
        for (x in listOf(p.copy(vNetwork = "xhttp", vAlpn = "h3"), p.copy(vSecurity = "reality"), p.copy(vHost = ""), p.copy(protocol = ProtocolType.HYSTERIA2))) assertNull(CfDeep.Ask.of(x))
    }

    @Test fun ending() {
        assertEquals(End.GOOD, CfDeep.endOf("ok", ""))
        assertEquals(End.DEAD, CfDeep.endOf("tcp", "timeout"))
        assertEquals(End.EDGE, CfDeep.endOf("http", "522"))
        listOf("tls" to "timeout", "tls" to "cert", "http" to "403", "http" to "timeout", "hold" to "silent").forEach { (s, r) -> assertEquals("$s $r", End.CUT, CfDeep.endOf(s, r)) }
    }

    private fun good(ip: String, at: Long, port: Int = 443) = Good(ip, port, 300, 95, "LAB", at)

    @Test fun memorySurvivesAndForgets() {
        val h = 3600_000L; val now = 1_000 * h
        val m = Memory(); val p = picker()
        p.first(listOf("198.18.1.1", "198.18.2.2", "198.18.3.3").map { Addr(ip(it), 443) })
        m.good += listOf(good("198.18.1.1", now - 2 * h), good("198.18.9.9", now - 25 * h))
        val known = m.ready(now)
        assertEquals("أقدم من يوم مابيرجعش", listOf("198.18.1.1"), known.map { it.ip })
        p.take(3) { if (it.ip == ip("198.18.2.2")) End.GOOD else End.DEAD }
        m.learn(p, listOf(good("198.18.2.2", now)), known, now)
        val b = Memory.of(m.json())
        assertEquals("اللي كان شغّال ووقع بيرتاح", listOf("198.18.2.2"), b.ready(now).map { it.ip })
        assertTrue(b.rest.getValue("198.18.1.1") in now + 2 * h..now + 3 * h)
        assertNull("اللي عمره ما نجح مش محتاج راحة", b.rest["198.18.3.3"])
        b.close("198.18.2.2", now)
        assertEquals(emptyList<Good>(), b.ready(now + h)); assertEquals("بعد الراحة بيرجعوا للتجربة", 2, b.ready(now + 3 * h).size)
        assertEquals(1.0, b.nets.getValue(ip("198.18.2.0"))[2], .001)
        // اللي في الذاكرة بيتجرّب الأول، واللي بيرتاح مابيتجرّبش
        val q = picker(); Memory.of(m.json()).prime(q, now + h, emptyList(), listOf("198.18.8.8:2053", "كلام"))
        assertEquals(listOf("198.18.2.2:443", "198.18.8.8:2053"), q.take(2) { End.DEAD }.map { "$it" })
        assertEquals(0, Memory.of("مش جيسون").good.size)
    }

    @Test fun sparesFromDifferentBlocks() =
        assertEquals(listOf("198.18.1.1", "198.18.2.1", "198.18.1.2"), CfDeep.spread(listOf("198.18.1.1", "198.18.1.2", "198.18.2.1").map { good(it, 0) }).map { it.ip })

    /** محرك مزيّف (سكربت shell): بيرد على كل عنوان بنفس السطور — الحكم والوقوف والبايتات */
    private fun run(want: Int, tries: Int, vararg says: String): CfDeep.Found = runBlocking {
        val f = File.createTempFile("engine", ".sh").apply { deleteOnExit() }
        f.writeText("while read a; do\n" + says.joinToString("") { "echo '$it' | sed \"s/@/\$a/\"\n" } + "done\n")
        CfDeep.search({ _, _ -> ProcessBuilder("sh", f.path).start() }, CfDeep.Ask("a.example"), CfDeep.Limits(want, false, 100_000, 15_000, tries), picker())
    }

    @Test fun verdicts() {
        run(2, 30, """{"t":"@","s":"pass","tcp":90,"tls":100,"http":110,"b":3000}""", """{"t":"@","s":"ok","tcp":90,"tls":100,"http":110,"rtt":95,"colo":"LAB","b":4000}""").let {
            assertEquals(CfDeep.State.OPEN, it.state); assertEquals(300, it.good[0].ms); assertEquals("LAB", it.good[0].colo)
            assertTrue("${it.good.size} ${it.bytes}", it.good.size == 2 && it.bytes in 8000..12000)
        }
        run(1, 30, """{"t":"@","s":"tcp","r":"timeout","b":60}""").let { assertEquals(CfDeep.State.CLOSED, it.state); assertTrue(it.tried in 30..200) }
        assertEquals(CfDeep.State.NAME, run(1, 30, """{"t":"@","s":"tls","r":"timeout","b":700}""").state)
        assertEquals(CfDeep.State.ORIGIN, run(1, 30, """{"t":"@","s":"http","r":"522","b":4000}""").state)
        assertFalse(run(1, 30, """{"t":"@","s":"http","r":"403","b":4000}""").state == CfDeep.State.OPEN)
    }
}
