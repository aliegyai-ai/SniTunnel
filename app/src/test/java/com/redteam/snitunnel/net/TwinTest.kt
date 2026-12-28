package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.InvestigatorRules.Path
import com.redteam.snitunnel.net.InvestigatorRules.Verdict
import com.redteam.snitunnel.net.InvestigatorRules.Way
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.51 (problems.md #101) — على الجدول الحقيقي اللي جوه التطبيق */
class TwinTest {
    private val table = Twin.parse(File("src/main/assets/twin.tsv").readText())
    private val own = "yt3.ggpht.com"
    private fun v(vararg sets: String) = Verdict("ok", sets.map { it.split(',').toSet() }, own)
    private fun tls(name: String = own, port: Int = 443, frag: String? = null) = Way(Path.DIRECT_TLS, port, name, frag = frag)
    private val ways = mapOf(
        "r.same" to tls(), "r.same.alt" to tls(port = 5228), "r.yt" to tls("i.ytimg.com"), "r.other" to tls("www.google.com"),
        "r.other+tiny2" to tls("www.google.com", frag = "tiny2"), "r.other+tiny" to tls("www.google.com", frag = "tiny"),
        "r.other+slow" to tls("www.google.com", frag = "slow"), "r.other+std" to tls("www.google.com", frag = ""),
        "r.same+tiny2" to tls(frag = "tiny2"), "hy" to Way(Path.HYSTERIA, 443), "hy.obfs" to Way(Path.HYSTERIA, 443, obfs = true),
        "awg" to Way(Path.AWG, 51443), "awg.small" to Way(Path.AWG, 51443, mtu = 900), "awg.tiny" to Way(Path.AWG, 51443, mtu = 576),
        "awg.cut" to Way(Path.AWG, 51443, cut = 1), "awg.cut.small" to Way(Path.AWG, 51443, cut = 1, mtu = 900))

    @Test fun keysMatchTheTable() {
        for ((k, w) in ways) { assertEquals(k, Twin.methodOf(w, v("none"))); assertTrue(k, k in table) }
        // اللي مش في التوأم: Cloudflare، منافذ بتتنقّل، SSH-TLS، تقنيات تانية
        for (w in listOf(Way(Path.OTHER), Way(Path.HYSTERIA, 0), tls().copy(reality = false), tls().copy(trick = true), tls(""), Way(Path.AWG, 51443, cut = 3), Way(Path.AWG, 51443, cut = 1, mtu = 576)))
            assertNull(Twin.methodOf(w, v("none")))
    }

    @Test fun everyRuleOfTheInvestigatorIsInTheTable() {
        for (r in listOf("none", "tcp_up", "tcp_down", "sni_reset", "sni_drop", "sni_other", "tls_only", "tcp_443", "udp_up", "udp_down", "udp_first",
            "udp_first_ok", "quic_only", "no_quic", "udp_big", "udp_443", "tcp_up,udp_up")) assertNotNull(r, Twin.belief(table, v(r)))
        for (x in listOf(null, Verdict("unknown", emptyList(), own), v("new_rule"), v("sni_drop").copy(name = "example.com"))) assertNull(Twin.belief(table, x))
    }

    /** كلام المحقّق المؤكد والجدول مايتعارضوش، ماعدا جهاز حجب بيقرا أول حزمة بس */
    @Test fun agreesWithTheInvestigator() {
        for (w in table.worlds.filter { ".L1" !in it.id }) for (r in w.rules) for ((k, way) in ways) {
            val said = InvestigatorRules.blocked(setOf(r), way, v(r)) ?: continue
            if (k == "r.yt" && w.id.startsWith("family")) continue   // المحقّق جرّب اسم واحد من يوتيوب — مايعرفش إن الباقي ممنوع
            if (r == "udp_443" && k == "hy.obfs") continue
            assertEquals("${w.id} · $k", said, table.p(w, k) < 0.5)
        }
    }

    @Test fun learnsTheShapeFromRealTries() {
        val b = Twin.belief(table, v("sni_other"))!!
        val split = ways.getValue("r.other+tiny2")
        assertEquals(1, b.rank(split))
        b.see("r.other", false); b.see("r.other+tiny2", true)
        assertEquals(0, b.rank(ways.getValue("r.other+tiny")))
        val c = Twin.belief(table, v("sni_other"))!!
        c.see("r.other+tiny2", false); c.see("r.other+tiny", false)
        assertEquals(2, c.rank(ways.getValue("r.other+slow")))
        assertTrue(c.trusted)
    }

    @Test fun shapeOutsideTheTableFallsBack() {
        val b = Twin.belief(table, v("udp_up"))!!
        assertEquals(0, b.rank(ways.getValue("r.same")))
        for (m in listOf("r.same", "r.yt", "r.other")) b.see(m, false)
        b.see("hy", true)
        assertFalse(b.trusted); assertNull(b.chance(ways.getValue("r.same")))
        for (w in ways.values) assertEquals(InvestigatorRules.rank(b.verdict, w), b.rank(w))
        assertTrue(b.text().contains("ترتيب المحقّق"))
    }

    @Test fun repeatsAndClosedSparePortsAreNotEvidence() {
        val b = Twin.belief(table, v("none"))!!
        repeat(20) { b.see("r.same.alt", false); b.see("hy.alt", false) }
        assertTrue(b.trusted)
        repeat(20) { b.see("hy", true) }
        b.see("r.same", true)
        assertTrue(b.trusted)
    }

    /** كل شكل في الجدول: محاولات فاشلة قبل آخر طريقة شغّالة — مع التوأم مش أكتر من المحقّق لوحده */
    @Test fun wastesNoMoreTriesThanTheInvestigatorAlone() {
        val rnd = Random(7)
        fun waste(w: Twin.World, rule: String, twin: Boolean): Int {
            val verdict = v(rule); val b = Twin.belief(table, verdict)!!
            val works = ways.keys.associateWith { rnd.nextDouble() < (table.p(w, it) * (table.runs + 1) - 0.5) / table.runs }
            val left = ways.keys.shuffled(rnd).toMutableList(); val seq = ArrayList<Boolean>()
            while (left.isNotEmpty()) {
                left.sortBy { InvestigatorRules.rank(verdict, ways.getValue(it)) * 3 + if (twin) b.rank(ways.getValue(it)) else 0 }
                val m = left.removeAt(0); seq += works.getValue(m); b.see(m, works.getValue(m))
            }
            return seq.take(seq.lastIndexOf(true).coerceAtLeast(0)).count { !it }
        }
        var alone = 0; var with = 0; var n = 0
        for (w in table.worlds) for (r in w.rules) repeat(200) { alone += waste(w, r, false); with += waste(w, r, true); n++ }
        println("محاولات ضايعة: المحقّق %.2f · مع التوأم %.2f".format(alone.toDouble() / n, with.toDouble() / n))
        assertTrue("$with / $alone", with < alone)
    }

    /** اللي المحقّق قال عليه «أول حزمة بس» أو «حزم كبيرة ممنوعة» وTCP مقفول: الترزي هو الطريق المباشر الوحيد (problems.md #102) */
    @Test fun theTailorOpensWhatNothingElseDoes() {
        for ((rules, opens) in mapOf("tcp_up,udp_first_ok" to "awg.cut", "tcp_up,udp_big" to "awg.small")) {
            val b = Twin.belief(table, v(rules))!!
            assertEquals(rules, 0, b.rank(ways.getValue(opens)))
            for ((k, w) in ways) if (!k.startsWith("awg.")) assertEquals("$rules · $k", 2, b.rank(w))
        }
    }

    @Test fun textIsReadable() {
        val t = Twin.belief(table, v("udp_first"))!!.text()
        assertTrue(t, t.contains("يُتوقَّع أن يعمل: \u2068Reality\u2069") && t.contains("يُتوقَّع أن يُحجب: \u2068Hysteria2\u2069"))
        val s = Twin.belief(table, v("sni_other"))!!
        assertTrue(s.text(), s.text().contains("غير مؤكد: \u2068Reality باسم حر\u2069"))
        s.see("r.other+tiny2", false); s.see("r.other+tiny", false)
        assertTrue(s.text(), s.text().contains("يُتوقَّع أن يُحجب: \u2068Reality باسم حر\u2069"))
    }
}
