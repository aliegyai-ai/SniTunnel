package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.CensorMath.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.36 (#86): حسابات «محدِّد الرقيب» */
class CensorMathTest {
    private fun ttl(vararg r: Reply) = r.withIndex().associate { (i, v) -> i + 1 to v }

    @Test fun censorAtFirstStableReset() {
        val m = ttl(Reply.TIMEOUT, Reply.TIMEOUT, Reply.TIMEOUT, Reply.RESET, Reply.RESET, Reply.RESET)
        assertEquals(4, CensorMath.censorHop(m))
    }

    @Test fun singleStrayResetIgnored() {
        val m = ttl(Reply.TIMEOUT, Reply.RESET, Reply.TIMEOUT, Reply.TIMEOUT, Reply.CLOSED, Reply.CLOSED)
        assertEquals(5, CensorMath.censorHop(m))
    }

    @Test fun silentDropHasNoHop() {
        assertNull(CensorMath.censorHop(ttl(Reply.TIMEOUT, Reply.TIMEOUT, Reply.TIMEOUT)))
    }

    @Test fun serverHopIsFirstData() {
        assertEquals(3, CensorMath.serverHop(ttl(Reply.TIMEOUT, Reply.TIMEOUT, Reply.DATA, Reply.DATA)))
        assertNull(CensorMath.serverHop(ttl(Reply.TIMEOUT, Reply.RESET)))
    }

    @Test fun whereWords() {
        assertTrue(CensorMath.where(1, 12).contains("ملاصق"))
        assertTrue(CensorMath.where(4, 12).contains("داخل شبكة المشغّل"))
        assertTrue(CensorMath.where(9, 12).contains("البوابة"))
        assertTrue(CensorMath.where(12, 12).contains("الخادم"))
    }

    @Test fun clientHelloCarriesName() {
        listOf("www.example.com", "a.b", "very-long-name.sub.example.org").forEach { n ->
            val ch = CensorMath.clientHello(n)
            assertEquals(n, CensorMath.sniOf(ch))
            assertEquals(0x16, ch[0].toInt())
            assertEquals(ch.size - 5, ((ch[3].toInt() and 0xff) shl 8) or (ch[4].toInt() and 0xff))
        }
    }
}
