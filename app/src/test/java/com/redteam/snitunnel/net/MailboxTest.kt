package com.redteam.snitunnel.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MailboxTest {
    /** النتيجة اللي بتوصل في نفس لحظة انتهاء المهلة ماينفعش تضيع — كانت بتعلّق السباق للأبد (problems.md #103) */
    @Test fun nothingIsLostAtTheDeadline() = runBlocking(Dispatchers.Default) {
        val n = 4000; val box = Mailbox<Int>(); val got = HashSet<Int>()
        repeat(8) { w -> launch { for (i in 0 until n / 8) { delay(1); box.put(w * n + i) } } }
        val t0 = System.nanoTime()
        while (got.size < n && System.nanoTime() - t0 < 30_000_000_000) box.take(1)?.let { got += it }
        assertEquals(n, got.size)
    }

    @Test fun emptyBoxTimesOut() = runBlocking { assertNull(Mailbox<Int>().take(5)) }
}
