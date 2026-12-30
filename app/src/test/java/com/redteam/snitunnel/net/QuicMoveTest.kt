package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import org.junit.Assert.*
import org.junit.Test

/** «نقل الجلسة» (problems.md #175). الشبكة نفسها: native/keeper/quicmove/quicmove_test.go */
class QuicMoveTest {
    private fun s(e: String, ok: Boolean, bytes: Long = 0, name: String = "") = QuicMove.Step(e, ok, 1, bytes, 0, name, "")
    private fun v(vararg l: QuicMove.Step) = QuicMove.verdict(l.toList(), "k", "w")

    @Test fun parse() {
        val x = QuicMove.parse("""{"e":"down","ok":true,"ms":680,"bytes":5242880,"in":4485}""")!!
        assertTrue(x.ok); assertEquals(5242880L, x.bytes); assertEquals(4485L, x.inPackets)
        assertNull(QuicMove.parse("""{"e":"end"}""")); assertNull(QuicMove.parse("2026/12/30 log")); assertNull(QuicMove.parse(""))
    }
    @Test fun verdicts() {
        assertEquals(QuicMove.Tone.UNSURE, v().tone); assertEquals(QuicMove.Tone.UNSURE, v(s("open", false), s("direct", true, name = "k")).tone)
        val up = arrayOf(s("open", true), s("probe", true))
        assertEquals(QuicMove.Tone.GOOD, v(*up, s("down", true), s("up", true), s("hold", true)).tone)
        assertEquals(QuicMove.Tone.BAD, v(*up, s("down", false, 40_000)).tone); assertEquals(QuicMove.Tone.BAD, v(*up, s("down", true), s("up", true), s("hold", false)).tone)
        // «الشبكة رفضت» محتاجة دليل إن المنفذ نفسه شغّال
        assertEquals(QuicMove.Tone.BAD, v(s("open", true), s("probe", false), s("direct", true, name = "k")).tone)
        assertEquals(QuicMove.Tone.UNSURE, v(s("open", true), s("probe", false), s("direct", false, name = "k"), s("direct", false, name = "w")).tone)
        assertTrue(v(s("open", true), s("probe", false), s("direct", true, name = "k"), s("direct", true, name = "w")).more.contains("باسم الجلسة 2"))
    }
    @Test fun names() {
        assertEquals("a.b", QuicMove.nameOf(ServerProfile(protocol = ProtocolType.HYSTERIA2, hySni = " a.b "))); assertEquals("h.c", QuicMove.nameOf(ServerProfile(protocol = ProtocolType.VLESS, vSni = "", vHost = "h.c")))
        assertEquals("", QuicMove.nameOf(null)); assertEquals("", QuicMove.nameOf(ServerProfile(protocol = ProtocolType.HYSTERIA2, hySni = "a,b -x")))
        assertFalse(QuicMove.validCode("snmove1.x")); assertTrue(QuicMove.validCode(" snmove1." + "a".repeat(60) + "\n"))
    }
}
