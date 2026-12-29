package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.ConfigBuilder
import org.junit.Assert.*
import org.junit.Test

/** «جلستان معاً» (problems.md #174). التشغيل الحقيقي بمحرّك Xray: DualLab */
class DualTest {
    private fun p(t: ProtocolType, id: String) = ServerProfile(id = id, name = id, protocol = t, hyServer = "198.51.100.8", hyPassword = "pw", hySni = "$id.example", hyPin = "aa",
        vServer = "198.51.100.9", vPort = 443, vUuid = "11111111-2222-3333-4444-555555555555", vNetwork = "xhttp", vSecurity = "tls", vSni = "x.example", vHost = "x.example", vFragment = true)
    private val hy = p(ProtocolType.HYSTERIA2, "hy"); private val hy2 = p(ProtocolType.HYSTERIA2, "hy2"); private val x = p(ProtocolType.VLESS, "x")
    private val awg = p(ProtocolType.entries.first { it.isAwg }, "awg"); private val ssh = p(ProtocolType.entries.first { it.isSshFamily && it.implemented }, "ssh")

    @Test fun rules() {
        assertNull(DualRules.problem(DualMode.OFF, null, null))
        for (m in listOf(DualMode.SIDE, DualMode.NESTED)) {
            assertNull(DualRules.problem(m, hy, x)); assertNull(DualRules.problem(m, hy, hy2)); assertNull(DualRules.problem(m, awg, x))
            assertNotNull(DualRules.problem(m, null, x)); assertNotNull(DualRules.problem(m, hy, null)); assertNotNull(DualRules.problem(m, hy, hy))
            assertNotNull(DualRules.problem(m, ssh, x)); assertNotNull(DualRules.problem(m, awg, awg.copy(id = "b"))); assertNotNull(DualRules.problem(m, hy, p(ProtocolType.SMART, "s")))
        }
        assertNull(DualRules.problem(DualMode.SIDE, hy, awg)); assertNotNull(DualRules.problem(DualMode.NESTED, hy, awg))
        assertEquals(DualMode.SIDE, DualMode.of("SIDE")); assertEquals(DualMode.OFF, DualMode.of("?")); assertEquals(DualMode.OFF, DualMode.of(null))
    }

    @Test fun routing() {
        fun main(n: Int) = DualBridge.routing(n, null).getJSONArray("rules").let { it.getJSONObject(it.length() - 1) }
        assertEquals("one", main(1).getString("outboundTag")); assertEquals("two", main(2).getString("outboundTag")); assertEquals("none", main(0).getString("outboundTag"))
        assertEquals("socks-in", main(1).getJSONArray("inboundTag").getString(0))
    }

    /** الجلسة 2 لازم تطلع من جوه الجلسة 1 بس: من غير كده كانت هتخرج على الشبكة مباشرة */
    @Test fun innerGoesThroughOne() {
        for (b in listOf(hy2, x)) {
            val o = DualBridge("", "/tmp", 1, DualPlan(DualMode.NESTED, ConfigBuilder.build(hy), ConfigBuilder.build(b), "a", "b"), { false }, { _, _ -> error("x") }).innerOut()
            assertEquals("two", o.getString("tag"))
            assertEquals("one", o.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        }
    }
}
