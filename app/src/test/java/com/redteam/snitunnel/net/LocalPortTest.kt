package com.redteam.snitunnel.net

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** 2.99.66 (problems.md #129): منفذ واحد = محرّك واحد. العمليات هنا `sleep` حقيقية */
class LocalPortTest {
    private val made = ArrayList<Process>()
    private val port = Race.freePorts(1)[0]
    private fun engine(): Process = ProcessBuilder("sleep", "60").start().also { synchronized(made) { made += it } }
    @After fun end() = made.forEach { it.destroyForcibly() }

    @Test fun newEngineClosesTheOldOne() {
        val old = LocalPort.launch(port, { false }) { engine() }
        assertTrue(old.isAlive)
        val new = LocalPort.launch(port, { false }) { engine() }
        assertFalse("القديم لازم يتقفل", old.isAlive); assertTrue(new.isAlive)
        // منفذ تاني (اختبار شغّال جنبه) مايتلمسش
        LocalPort.launch(Race.freePorts(1)[0], { false }) { engine() }
        assertTrue(new.isAlive)
    }

    @Test fun cancelledAttemptNeverTouchesTheNewOne() {
        val new = LocalPort.launch(port, { false }) { engine() }
        assertTrue(runCatching { LocalPort.launch(port, { true }) { engine() } }.exceptionOrNull() is InterruptedException)
        assertTrue("محاولة ملغية قفلت اللي بعدها", new.isAlive); assertEquals(1, made.size)
    }

    @Test fun cancelWhileWaitingForThePort() {
        val over = AtomicBoolean(); val got = arrayOfNulls<Throwable>(1); val began = CountDownLatch(1)
        val busy = ServerSocket(port, 5, InetAddress.getByName("127.0.0.1"))
        val t = thread { got[0] = runCatching { LocalPort.launch(port, { began.countDown(); over.get() }) { engine() } }.exceptionOrNull() }
        assertTrue(began.await(2, TimeUnit.SECONDS)); Thread.sleep(300); over.set(true); busy.close(); t.join(4000)
        assertTrue("${got[0]}", got[0] is InterruptedException); assertTrue(made.isEmpty())
    }

    @Test fun someoneElseHoldsThePort() {
        ServerSocket(port, 5, InetAddress.getByName("127.0.0.1")).use {
            val e = runCatching { LocalPort.launch(port, { false }) { engine() } }.exceptionOrNull()
            assertTrue(e is IOException && "$port" in e.message!!); assertTrue(made.isEmpty())
        }
        assertTrue(LocalPort.launch(port, { false }) { engine() }.isAlive)
    }

    @Test fun manyThreadsOneEngineAlive() {
        (1..8).map { thread { LocalPort.launch(port, { false }) { engine() } } }.forEach { it.join(10_000) }
        assertEquals(8, made.size); assertEquals(1, made.count { it.isAlive })
    }
}
