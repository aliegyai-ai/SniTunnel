package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.InvestigatorRules.Path
import com.redteam.snitunnel.net.InvestigatorRules.Verdict
import com.redteam.snitunnel.net.InvestigatorRules.Way
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.50 (problems.md #100) */
class InvestigatorRulesTest {
    private val yt = "yt3.ggpht.com"
    private fun v(vararg rules: String) = Verdict("ok", listOf(rules.toSet()), yt)
    private val hy = Way(Path.HYSTERIA, 443)
    private val awg = Way(Path.AWG, 51443)
    private val reality = Way(Path.DIRECT_TLS, 443, yt)
    private val cf = Way(Path.OTHER)

    @Test fun udpFirstPacketOnlyStartsWithTcp() {
        val r = v("udp_first")
        assertEquals(listOf(reality, cf, hy, awg), listOf(cf, hy, awg, reality).sortedBy { InvestigatorRules.rank(r, it) })
        assertTrue(InvestigatorRules.line(r).contains("أول حزمة فقط"))
        assertTrue(InvestigatorRules.line(r).contains("Reality"))
        assertFalse(InvestigatorRules.line(r).contains("Hysteria2"))
    }

    @Test fun unknownOrWaitingChangesNothing() {
        for (x in listOf(null, Verdict("unknown", emptyList(), yt), Verdict("wait", listOf(setOf("udp_up")), yt)))
            for (w in listOf(hy, awg, reality, cf)) assertEquals(1, InvestigatorRules.rank(x, w))
    }

    @Test fun twoPossibleExplanationsMustAgree() {
        // udp_first وudp_first_ok بيتفقوا إن Hysteria2 مش هيعدّي؛ no_quic وudp_443 مش متفقين على AWG
        assertEquals(2, InvestigatorRules.rank(Verdict("ok", listOf(setOf("udp_first"), setOf("udp_first_ok")), yt), hy))
        assertEquals(1, InvestigatorRules.rank(Verdict("ok", listOf(setOf("no_quic"), setOf("none")), yt), hy))
    }

    @Test fun nameFilterPrefersOtherNames() {
        val r = v("sni_drop")
        assertEquals(2, InvestigatorRules.rank(r, reality))
        assertEquals(0, InvestigatorRules.rank(r, Way(Path.DIRECT_TLS, 443, "www.google.com")))
        assertEquals(1, InvestigatorRules.rank(r, Way(Path.DIRECT_TLS, 443, yt, trick = true)))
        assertTrue(InvestigatorRules.nameFilter(r)); assertFalse(InvestigatorRules.nameFilter(v("udp_up")))
    }

    @Test fun closedPortKeepsTheOtherPort() {
        assertEquals(2, InvestigatorRules.rank(v("tcp_443"), reality))
        assertEquals(0, InvestigatorRules.rank(v("tcp_443"), Way(Path.DIRECT_TLS, 8443, yt)))
        assertEquals(2, InvestigatorRules.rank(v("udp_443"), hy))
        assertEquals(0, InvestigatorRules.rank(v("udp_443"), awg))
        assertEquals(1, InvestigatorRules.rank(v("udp_443"), Way(Path.HYSTERIA, 0)))   // بيتنقّل بين منافذ
    }

    @Test fun obfuscationMattersForQuicRules() {
        val obfs = Way(Path.HYSTERIA, 443, obfs = true)
        assertEquals(2, InvestigatorRules.rank(v("no_quic"), hy)); assertEquals(0, InvestigatorRules.rank(v("no_quic"), obfs))
        assertEquals(0, InvestigatorRules.rank(v("quic_only"), hy)); assertEquals(2, InvestigatorRules.rank(v("quic_only"), obfs))
    }

    @Test fun wholeServerBlockedStartsWithCloudflare() {
        val s = InvestigatorRules.line(v("tcp_up", "udp_up"))
        assertTrue(s.contains("محجوب بالكامل")); assertTrue(s.contains("Cloudflare"))
    }

    @Test fun noBlockingStartsWithTheFastest() {
        val r = v("none")
        assertEquals(0, InvestigatorRules.rank(r, hy)); assertEquals(1, InvestigatorRules.rank(r, cf))
        assertTrue(InvestigatorRules.line(r).contains("Hysteria2"))
    }

    @Test fun detailsReadTheFacts() {
        val d = InvestigatorRules.details(v("udp_first"), "T1:++++- U2:+-+----------- U2:+----------- T2:+++-+ T3:-?---")
        assertTrue(d, d.contains("TLS باسم \u2068$yt\u2069: ✓"))
        assertTrue(d, d.contains("قُطع الاتصال بعد إرسال الاسم"))
        assertTrue(d, d.contains("وصل 1 من 6 وعاد 0"))
        assertTrue(d, d.contains("ليست TLS: ✗ لم تصل إلى الخادم"))
    }
}
