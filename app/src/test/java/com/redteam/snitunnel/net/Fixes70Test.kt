package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.70: تأكيد إصلاحات تجربة الموبايل (problems.md #134، #137) */
class Fixes70Test {

    /** #137: طريق اسمه «auto» وعنوانه «auto» = اسم مش مفيد ← «خادمي» مش «auto» */
    @Test fun autoRouteNamedKhademy() {
        val p = ServerProfile(name = "auto", protocol = ProtocolType.VLESS, vServer = "auto", vPort = 443,
            vHost = "auto", vSni = "auto", vNetwork = "xhttp", vSecurity = "tls")
        assertEquals("خادمي", MyWays.autoName(p))
    }

    /** #134: 24 عنوان بطيء جاهزين للسرب حتى لو ولا عنوان وصل الحد ← كارت السرب لازم يبان */
    @Test fun swarmReadyEvenWithNoAcceptedAddress() {
        fun slow(i: Int) = WifiScore(WifiWay("cf$i", WifiHunterPlan.CF, "104.18.0.$i", 443, "Cloudflare WS"), stage = 2, mbps = 0.7)
        val st = WifiHunter.State(byAddr = true, at = 5, tried = 50, rows = emptyList(), slow = (1..24).map { slow(it) })
        // ولا عنوان وصل الحد → الفريق فاضي، بس السرب جاهز له 24
        assertTrue("teamOf يجب أن يكون <= 1", WifiHunter.teamOf(st).first.size <= 1)
        assertTrue("swarmOf يجب أن يتعدّى BASE+1", WifiHunter.swarmOf(st) > SwarmBrain.BASE + 1)
    }
}
