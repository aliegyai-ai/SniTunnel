package com.redteam.snitunnel.net

import org.junit.Assert.*
import org.junit.Test

/** 2.99.54 (problems.md #110): «ثبّت» — مفيش حاجة تنقله لطريقة تانية غير المستخدم */
class PinLoopTest {
    private open class Fake(override var pinned: String?, val okAt: Int = Int.MAX_VALUE) : PinLoop.Host<String> {
        override var alive = true
        var net = false; var slept = 0L; var steps = 0
        val tries = mutableListOf<Pair<String, Int>>(); val waits = mutableListOf<Long>()
        override fun takeNetChange() = net.also { net = false }
        override fun connect(id: String, attempt: Int): String { tries += id to attempt; if (tries.size >= okAt) return id; throw java.io.IOException("مهلة") }
        override fun failed(id: String, attempt: Int, e: Exception, waitMs: Long) { waits += waitMs }
        override fun sleep(ms: Long) { slept += ms; steps++; onSleep() }
        open fun onSleep() {}
    }

    @Test fun staysOnThePinnedWayUntilItConnects() {
        val h = Fake("hy", okAt = 12)
        assertEquals("hy", PinLoop.run(h))
        assertEquals((1..12).map { "hy" to it }, h.tries)
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L, 30000L, 30000L), h.waits.take(6))
        assertTrue(h.waits.all { it <= 30_000L })
        assertEquals(h.waits.sum(), h.slept)
    }

    @Test fun backToAutomaticStopsTheLoop() {
        val h = object : Fake("hy") { override fun onSleep() { if (tries.size == 2) pinned = null } }
        assertNull(PinLoop.run(h))
        assertEquals(2, h.tries.size)
        assertEquals("مايكمّلش الانتظار", 2000L + 250L, h.slept)
    }

    @Test fun pinningAnotherWayWhileTryingMovesToIt() {
        val h = object : Fake("hy", okAt = 4) { override fun onSleep() { if (tries.size == 3) pinned = "awg" } }
        assertEquals("awg", PinLoop.run(h))
        assertEquals(listOf("hy" to 1, "hy" to 2, "hy" to 3, "awg" to 1), h.tries)
    }

    @Test fun networkChangeRetriesAtOnceOnTheSameWay() {
        val h = object : Fake("hy", okAt = 7) { override fun onSleep() { if (tries.size == 5) net = true } }
        assertEquals("hy", PinLoop.run(h))
        assertEquals(listOf(1, 2, 3, 4, 5, 1, 2), h.tries.map { it.second })
        assertTrue(h.tries.all { it.first == "hy" })
        assertEquals("250 بدل 30000", 30_000L + 250L + 2000L, h.slept)
    }

    @Test fun disconnectOrNewerConnectionStopsIt() {
        val h = object : Fake("hy") { override fun onSleep() { if (tries.size == 2) alive = false } }
        assertThrows(InterruptedException::class.java) { PinLoop.run(h) }
        assertEquals(2, h.tries.size)
        // المستخدم فصل والمحاولة لسه شغّالة ← مفيش محاولة تانية ولا رسالة فشل
        val g = object : Fake("hy") { override fun connect(id: String, attempt: Int): String { alive = false; return super.connect(id, attempt) } }
        assertThrows(InterruptedException::class.java) { PinLoop.run(g) }
        assertEquals(1, g.tries.size); assertTrue(g.waits.isEmpty())
    }

    @Test fun automaticFromTheStartIsNotTouched() {
        val h = Fake(null)
        assertNull(PinLoop.run(h)); assertTrue(h.tries.isEmpty())
    }

    @Test fun noNetworkIsWaitedForWithoutCountingAFailure() {
        var up = false; var asked = 0
        val h = object : Fake("hy", okAt = 1) { override fun awaitNet() { asked++; up = true }
            override fun connect(id: String, attempt: Int): String { assertTrue(up); return super.connect(id, attempt) } }
        assertEquals("hy", PinLoop.run(h)); assertEquals(1, asked); assertEquals(listOf("hy" to 1), h.tries); assertTrue(h.waits.isEmpty())
        // وهو مستني: ثبّت غيرها ← مانحاولش على القديمة، ورجّعها «تلقائي» أو وقف ← ولا محاولة
        val g = object : Fake("hy", okAt = 1) { override fun awaitNet() { pinned = "awg" } }
        assertEquals("awg", PinLoop.run(g)); assertEquals(listOf("awg" to 1), g.tries)
        val a = object : Fake("hy") { override fun awaitNet() { pinned = null } }
        assertNull(PinLoop.run(a)); assertTrue(a.tries.isEmpty())
        val x = object : Fake("hy") { override fun awaitNet() { alive = false } }
        assertThrows(InterruptedException::class.java) { PinLoop.run(x) }; assertTrue(x.tries.isEmpty())
    }
}
