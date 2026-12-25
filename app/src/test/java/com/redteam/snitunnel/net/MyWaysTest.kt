package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.AwgPresets
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.60 صفحة «طرقي» و«قِس الفرق» (problems.md #121) */
class MyWaysTest {
    private val H = 3_600_000L
    private val now = 1_000 * H
    private val WIFI = "wifi:home"; private val CELL = "cell:Vodafone"

    private fun hy(sni: String, port: Int = 443, hop: String = "", name: String = "x") = ServerProfile(name = name, protocol = ProtocolType.HYSTERIA2, hyServer = "srv.example", hyPort = port, hyHop = hop, hySni = sni)
    private fun cf(ip: String) = ServerProfile(protocol = ProtocolType.VLESS, vServer = ip, vPort = 443, vHost = "a.example", vSni = "a.example", vNetwork = "ws", vSecurity = "tls")
    private fun saw(p: ServerProfile, net: String, rank: Int = 2, ok: Long = 0, dead: Long = 0, part: Long = 0, mbps: Double = 0.0, id: String? = null, wifiId: String? = null, base: String = "") =
        WaySeen(p, net, "", "مكان $rank", rank, okAt = ok, deadAt = dead, mbps = mbps, partAt = part, profileId = id, wifiId = wifiId, baseName = base)
    private fun merge(vararg s: WaySeen, at: String = WIFI, names: Map<String, String> = emptyMap(), live: Map<String, Double> = emptyMap()) = MyWays.merge(s.toList(), at, WIFI, CELL, names, live, now)

    @Test fun sameWayFromThreePlacesIsOneRow() {
        val l = merge(saw(hy("i.ytimg.com"), WIFI, 0, ok = now - H, mbps = 11.8, wifiId = "h|1"), saw(hy("i.ytimg.com", name = "مجرَّبة"), WIFI, 2, ok = now - 2 * H),
            saw(hy("i.ytimg.com", name = "(copy)"), "", 5, id = "p1"), saw(hy("i.ytimg.com", name = "(copy) (copy)"), "", 5, id = "p2"))
        assertEquals(1, l.size)
        val w = l[0]
        assertEquals(WayShelf.WIFI, w.shelf); assertEquals(WayState.OK, w.state); assertEquals(11.8, w.mbps, 0.0)
        assertEquals("مكان 0", w.from); assertEquals(listOf("p1", "p2"), w.profileIds)
        assertEquals("يوتيوب", w.name); assertEquals("Hysteria2", w.kind); assertEquals("i.ytimg.com:443", w.addr); assertEquals(WayFamily.HY, w.family)
    }

    @Test fun worksOnBothNetworksShowsOnBothShelves() {
        val l = merge(saw(hy("www.google.com"), WIFI, ok = now - H, mbps = 9.0), saw(hy("www.google.com"), CELL, ok = now - 10 * H))
        assertEquals(setOf(WayShelf.WIFI, WayShelf.CELL), l.map { it.shelf }.toSet())
        assertTrue(l.all { it.both })
        assertEquals(WayState.OK, l.first { it.shelf == WayShelf.WIFI }.state); assertEquals(WayState.PAST, l.first { it.shelf == WayShelf.CELL }.state)
    }

    @Test fun deadHereAliveThereIsNotStopped() {
        val l = merge(saw(hy("www.google.com"), WIFI, dead = now - H), saw(hy("www.google.com"), CELL, ok = now - H))
        assertEquals(listOf(WayShelf.CELL), l.map { it.shelf }); assertFalse(l[0].both)
    }

    @Test fun deadEverywhereIsStoppedOnce() {
        val l = merge(saw(hy("www.google.com"), WIFI, ok = now - 9 * H, dead = now - H), saw(hy("www.google.com"), CELL, dead = now - 2 * H))
        assertEquals(1, l.size); assertEquals(WayShelf.OFF, l[0].shelf); assertEquals(WayState.OFF, l[0].state); assertEquals(now - H, l[0].deadAt)
    }

    @Test fun successAfterFailureWins() = assertEquals(WayState.OK, merge(saw(hy("x.com"), WIFI, ok = now - H, dead = now - 2 * H))[0].state)

    @Test fun differentPortsAreDifferentWays() = assertEquals(2, merge(saw(hy("x.com"), WIFI, ok = now), saw(hy("x.com", hop = "20000-50000"), WIFI, ok = now)).size)

    @Test fun neverTriedGoesToCurrentShelf() {
        assertEquals(WayShelf.CELL to WayState.NEW, merge(saw(cf("104.16.1.1"), "", 4, id = "a"), at = CELL)[0].let { it.shelf to it.state })
        assertEquals(WayShelf.WIFI to WayState.NEW, merge(saw(cf("104.16.1.1"), "", 4, id = "a"))[0].let { it.shelf to it.state })
    }

    @Test fun partialIsNotSuccess() {
        assertEquals(WayState.PART, merge(saw(hy("x.com"), CELL, part = now - H))[0].state)
        assertEquals(WayState.OFF, merge(saw(hy("x.com"), CELL, part = now - 3 * H, dead = now - H))[0].state)
    }

    @Test fun liveFirstThenFastest() {
        val a = hy("a.com"); val b = hy("b.com"); val c = hy("c.com")
        val l = merge(saw(a, WIFI, ok = now, mbps = 20.0), saw(b, WIFI, ok = now, mbps = 7.0), saw(c, WIFI, ok = now, mbps = 30.0), live = mapOf(MyWays.key(b) to 6.5))
        assertEquals(listOf("b.com:443", "c.com:443", "a.com:443"), l.map { it.addr }); assertEquals(WayState.ON, l[0].state); assertEquals(6.5, l[0].mbps, 0.0)
    }

    @Test fun ownNameThenUserName() {
        val p = hy("i.ytimg.com")
        assertEquals("طريقي", merge(saw(p, "", 3, base = "طريقي"))[0].name)
        val w = merge(saw(p, "", 3, base = "طريقي"), names = mapOf(MyWays.key(p) to "السريع"))[0]
        assertEquals("السريع", w.name); assertEquals("طريقي", w.autoName); assertEquals("السريع · Hysteria2", w.title)
    }

    @Test fun otherWifiShowsOnlyWhenNothingOfThisOne() {
        val l = merge(saw(hy("x.com"), "wifi:cafe", ok = now, mbps = 50.0), saw(hy("x.com"), WIFI, dead = now - H))
        assertEquals(WayShelf.OFF, l.single().shelf)
        val m = merge(saw(hy("y.com"), "wifi:cafe", ok = now, mbps = 50.0)).single()
        assertEquals(WayShelf.WIFI, m.shelf); assertFalse(m.here); assertEquals(WayState.PAST, m.state)
    }

    @Test fun familiesAndKinds() {
        assertEquals(WayFamily.CF, WayFamily.of(cf("104.16.1.1"))); assertEquals("WS", MyWays.kind(cf("104.16.1.1"))); assertEquals("Cloudflare", MyWays.autoName(cf("104.16.1.1")))
        assertEquals("XHTTP", MyWays.kind(cf("104.16.1.1").copy(vNetwork = "xhttp"))); assertEquals("HTTP/3", MyWays.kind(cf("104.16.1.1").copy(vNetwork = "xhttp", vAlpn = "h3")))
        val re = cf("srv.example").copy(vSecurity = "reality", vSni = "www.google.com")
        assertEquals(WayFamily.DIRECT, WayFamily.of(re)); assertEquals("Reality", MyWays.kind(re)); assertEquals("جوجل", MyWays.autoName(re)); assertEquals("www.google.com:443", MyWays.addr(re))
        val awg = ServerProfile(protocol = ProtocolType.AMNEZIAWG, awgEndpoint = "srv.example:51820", awgI1Mode = AwgPresets.SNI, awgI1Sni = "www.whatsapp.com")
        assertEquals(WayFamily.AWG, WayFamily.of(awg)); assertEquals("واتساب", MyWays.autoName(awg)); assertEquals("www.whatsapp.com:51820", MyWays.addr(awg))
        assertEquals("خادمي", MyWays.autoName(hy("srv.example"))); assertEquals("خادمي", MyWays.autoName(hy("")))
    }

    @Test fun siteNames() {
        assertEquals("مكالمات جوجل", WayNames.of("meet.google.com")); assertEquals("جوجل", WayNames.of("www.google.com."))
        assertEquals("Example", WayNames.of("cdn.shop.example.com.eg").replaceFirstChar { it.uppercase() }); assertEquals("", WayNames.of("1.2.3.4")); assertEquals("", WayNames.of(""))
        assertFalse(WayNames.of("notgoogle.com") == "جوجل")
    }

    @Test fun gainWords() {
        fun g(a: Double, b: Double) = TeamGain(a, b, 4, "يوتيوب", 0)
        assertEquals(TeamGain.Say.FASTER, g(8.0, 24.0).say); assertTrue(g(8.0, 24.0).text().contains("3.0")); assertTrue(g(10.0, 13.0).text().contains("30%") || g(10.0, 13.0).text().contains("29%"))
        assertEquals(TeamGain.Say.SAME, g(10.0, 11.0).say); assertEquals(TeamGain.Say.SLOWER, g(10.0, 5.0).say); assertEquals(TeamGain.Say.FAIL, g(0.0, 5.0).say)
        assertEquals(6.0, TeamGain.mean(listOf(6.0, 0.0)), 0.0); assertEquals(0.0, TeamGain.mean(listOf(0.0, 0.0)), 0.0); assertEquals(7.0, TeamGain.mean(listOf(6.0, 8.0)), 0.0)
    }

    /** 2.99.73 (#143): «Cloudflare 1، 2، 3…» — الرقم ثابت للطريق، واللي اتمسح رقمه بيترجع لغيره */
    @Test fun cloudflareNumbersStayWithTheirWay() {
        val a = MyWays.number(listOf("x", "y", "z"), emptyMap(), true)
        assertEquals(mapOf("x" to 1, "y" to 2, "z" to 3), a)
        assertEquals(a, MyWays.number(listOf("z", "x", "y"), a, true))
        val b = MyWays.number(listOf("z", "w", "x"), a, true)
        assertEquals(mapOf("x" to 1, "z" to 3, "w" to 2), b)
        assertEquals(mapOf("x" to 1, "z" to 3, "w" to 2, "q" to 4), MyWays.number(listOf("q"), b, false))
    }
}
