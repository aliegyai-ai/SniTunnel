package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.WayPrune.Cand
import com.redteam.snitunnel.net.WayPrune.Why
import com.redteam.snitunnel.profile.ServerProfile
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.99.91 (#171): تنضيف «طرقي» — مين يتشال ومين لأ */
class WayPruneTest {
    private val day = 86_400_000L
    private val now = 100 * day
    private fun c(id: String, made: Boolean = true, keep: Boolean = false, supported: Boolean = true, ok: Int = 0, fail: Int = 0, lastOk: Long = 0, seen: Long = now) =
        Cand(id, made, keep, supported, ok, fail, lastOk, seen)

    @Test fun neverWorkedAndFailedOrOld() {
        val got = WayPrune.pick(listOf(
            c("fail3", fail = 3), c("fail2", fail = 2), c("new", seen = now - 6 * day), c("week", seen = now - 7 * day),
            c("worked", ok = 1, fail = 9, lastOk = now - day)), now)
        assertEquals(mapOf("fail3" to Why.NEVER, "week" to Why.NEVER), got)
    }

    @Test fun workedBeforeGoesAfterAMonth() {
        val got = WayPrune.pick(listOf(c("29", ok = 4, lastOk = now - 29 * day), c("30", ok = 4, lastOk = now - 30 * day)), now)
        assertEquals(mapOf("30" to Why.STALE), got)
    }

    @Test fun neverTouchesServerUserActiveOrPinned() {
        val got = WayPrune.pick(listOf(
            c("server", made = false, fail = 50, seen = 0), c("user", made = false, fail = 9),
            c("active", keep = true, fail = 9), c("pinnedOld", keep = true, ok = 1, lastOk = 0)), now)
        assertEquals(emptyMap<String, Why>(), got)
    }

    @Test fun unsupportedGoesFromAnySourceButNotWhenActive() {
        val got = WayPrune.pick(listOf(c("dnstt", made = false, supported = false), c("tor", supported = false, ok = 5, lastOk = now),
            c("torActive", supported = false, keep = true)), now)
        assertEquals(mapOf("dnstt" to Why.UNSUPPORTED, "tor" to Why.UNSUPPORTED), got)
    }

    @Test fun staleTriedUsesTheNewestOfConnectAndCheck() {
        fun e(sig: String, last: Long, live: Long = 0) = TriedMethods.Entry(sig, "", ServerProfile(), "wifi", "واي فاي", 0, last, 1, liveAt = live)
        val got = WayPrune.staleTried(listOf(e("old", now - 40 * day), e("checked", now - 40 * day, now - day), e("recent", now - 2 * day)), now)
        assertEquals(listOf("old"), got)
    }
}
