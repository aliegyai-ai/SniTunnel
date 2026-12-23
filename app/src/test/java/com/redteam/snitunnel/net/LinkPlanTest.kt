package com.redteam.snitunnel.net

import com.redteam.snitunnel.VpnStatus.*
import com.redteam.snitunnel.net.LinkPlan.Do
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.52: الاتصال على أول طريقة ردّت من زر الاتصال */
class LinkPlanTest {
    @Test fun connectsToTheFirstAndStays() {
        val p = LinkPlan()
        assertEquals(Do.CONNECT, p.offer("a", DISCONNECTED)); assertEquals("a", p.mine)
        assertEquals(Do.NONE, p.offer("b", CONNECTING))
        assertEquals(Do.NONE, p.watch(CONNECTING, 1000)); assertEquals(Do.NONE, p.watch(CONNECTED, 3000)); assertEquals("a", p.mine)
        // إعادة اتصال قصيرة = شغل الخدمة نفسها
        assertEquals(Do.NONE, p.watch(CONNECTING, 4000)); assertEquals(Do.NONE, p.watch(CONNECTING, 20_000)); assertEquals(Do.NONE, p.watch(CONNECTED, 21_000))
        assertEquals(Do.NONE, p.watch(CONNECTING, 40_000)); assertEquals("a", p.mine)
    }

    @Test fun movesWhenTheFirstDies() {
        val p = LinkPlan(); p.offer("a", DISCONNECTED); p.offer("b", CONNECTED); p.watch(CONNECTED, 1000)
        assertEquals(Do.NONE, p.watch(CONNECTING, 2000))
        assertEquals(Do.DISCONNECT, p.watch(CONNECTING, 23_000)); assertEquals("b", p.mine)
        assertEquals(Do.NONE, p.watch(CONNECTING, 23_500))
        assertEquals(Do.CONNECT, p.watch(DISCONNECTED, 24_000))   // احنا اللي قفلنا، مش المستخدم
        assertEquals(Do.NONE, p.watch(DISCONNECTED, 25_000)); assertEquals(Do.NONE, p.watch(CONNECTED, 27_000)); assertTrue(!p.off)
    }

    @Test fun anErrorMovesFast_andTheLastOneWaitsForTheNextFind() {
        val p = LinkPlan(); p.offer("a", DISCONNECTED); p.watch(ERROR, 1000)
        assertEquals(Do.NONE, p.watch(ERROR, 4000)); assertEquals(null, p.mine)
        assertEquals(Do.CONNECT, p.offer("b", ERROR)); assertEquals("b", p.mine)
    }

    @Test fun failedVerificationNeverCutsALiveConnection() {
        val p = LinkPlan(); p.offer("a", DISCONNECTED); p.watch(CONNECTED, 1); p.offer("b", CONNECTED); p.offer("c", CONNECTED)
        p.drop("a"); p.drop("b"); assertEquals(Do.NONE, p.watch(CONNECTED, 2000)); assertEquals("a", p.mine)
        p.watch(ERROR, 3000); assertEquals(Do.CONNECT, p.watch(ERROR, 6000)); assertEquals("c", p.mine)   // مش «b» اللي فشلت
    }

    @Test fun respectsTheUser() {
        val p = LinkPlan(); p.offer("a", DISCONNECTED); p.watch(CONNECTED, 1000)
        assertEquals(Do.NONE, p.watch(DISCONNECTED, 2000)); assertTrue(p.off)
        assertEquals(Do.NONE, p.offer("b", DISCONNECTED)); assertEquals(Do.NONE, p.watch(DISCONNECTED, 60_000))
    }
}
