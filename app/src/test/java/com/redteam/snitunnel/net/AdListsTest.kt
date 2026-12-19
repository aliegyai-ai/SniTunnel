package com.redteam.snitunnel.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.18: حاجب الإعلانات (problems.md #67) — أي نطاق بيحجب حاجة أساسية بيفشّل البناء */
class AdListsTest {
    @Test fun noConflictWithProtectedDomains() {
        assertEquals("نطاقات بتحجب حاجة محمية", emptyList<String>(), AdLists.conflicts())
    }

    @Test fun youtubeVideoNeverBlocked() {
        val all = AdLists.domains(AdLists.Mode.ALL)
        listOf("rr3---sn-hpa7zn7s.googlevideo.com", "www.youtube.com", "i.ytimg.com", "graph.facebook.com", "api.whatsapp.net",
            "play.googleapis.com", "fonts.gstatic.com", "www.google.com").forEach { d ->
            assertTrue("$d محجوب", all.none { AdLists.matches(d, it) })
        }
    }

    @Test fun adDomainsBlocked() {
        val ads = AdLists.domains(AdLists.Mode.ADS)
        listOf("googleads.g.doubleclick.net", "securepubads.g.doubleclick.net", "pagead2.googlesyndication.com", "d.applovin.com").forEach { d ->
            assertTrue("$d مش محجوب", ads.any { AdLists.matches(d, it) })
        }
    }

    @Test fun trackingOnlyInAllMode() {
        assertTrue(AdLists.domains(AdLists.Mode.ADS).none { AdLists.matches("region1.analytics.google-analytics.com", it) })
        assertTrue(AdLists.domains(AdLists.Mode.ALL).any { AdLists.matches("region1.analytics.google-analytics.com", it) })
        assertTrue(AdLists.domains(AdLists.Mode.OFF).isEmpty())
    }

    @Test fun tiktokTrackerBlockedButAppNot() {
        // 2.99.19: متتبّع TikTok وTealium في «الإعلانات والتتبع» بس — والتطبيق نفسه شغّال
        val all = AdLists.domains(AdLists.Mode.ALL)
        assertTrue(all.any { AdLists.matches("analytics.tiktok.com", it) })
        assertTrue(all.any { AdLists.matches("tags.tiqcdn.com", it) })
        listOf("www.tiktok.com", "m.tiktok.com", "www.tiktokv.com", "api16-normal-c-useast1a.tiktokv.com", "v16-webapp.tiktok.com").forEach { d ->
            assertTrue("$d محجوب", all.none { AdLists.matches(d, it) })
        }
        assertTrue(AdLists.domains(AdLists.Mode.ADS).none { AdLists.matches("analytics.tiktok.com", it) })
    }

    @Test fun matchesIsSuffixAware() {
        assertTrue(AdLists.matches("a.doubleclick.net", "doubleclick.net"))
        assertTrue(!AdLists.matches("notdoubleclick.net", "doubleclick.net"))
    }

    @Test fun noDuplicatesAndValidFormat() {
        val all = AdLists.ADS + AdLists.TRACKING
        assertEquals(all.size, all.toSet().size)
        all.forEach { assertTrue(it, it.matches(Regex("[a-z0-9.-]+\\.[a-z]{2,}"))) }
    }

    @Test fun parsesXrayLogLine() {
        val l = "2026/12/19 02:52:50.425095 from tcp:127.0.0.1:49722 accepted tcp:googleads.g.doubleclick.net:443 [socks-in -> ads-block]"
        assertEquals("googleads.g.doubleclick.net", AdLists.domainFromLog(l))
        assertEquals("doubleclick.net", AdLists.ruleFor("googleads.g.doubleclick.net"))
        assertNull(AdLists.domainFromLog("xray started"))
    }

    @Test fun defaultModeIsAds() {
        assertEquals(AdLists.Mode.ADS, AdLists.mode(null))
        assertEquals(AdLists.Mode.OFF, AdLists.mode("off"))
    }
}
