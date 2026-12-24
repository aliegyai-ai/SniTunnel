package com.redteam.snitunnel.net

import org.junit.Assert.*
import org.junit.Test

/** 2.99.66 (problems.md #130): ملخّص آخر بحث في التقرير — لازم يقول ليه مفيش نتيجة */
class HuntTaleTest {
    private fun way(ip: String) = WifiWay("cf.$ip", WifiHunterPlan.CF, ip, 443, "VLESS · $ip")
    private fun score(ip: String, mbps: Double, stage: Int = 2) = WifiScore(way(ip), stage, mbps, 900.0)
    private val pacer = "منظّم الرفع: لم يلزم"

    /** بحث علي 13:51: الخط نفسه 0.04 Mbps من غير نفق، و42 طريق كلهم تحت الحد */
    private val dead = WifiHunter.State(net = "Wi-Fi · aly", phase = WifiHunterRace.Phase.DONE, status = "انتهى القياس", byAddr = true, at = 5, sec = 120, tried = 42,
        verdict = WifiHunterMath.Verdict.LINE_SLOW, line = WifiScore(WifiWay(WifiScore.LINE, WifiScore.LINE, "", 0, ""), 1, 0.04, 2100.0), sites = listOf("Cloudflare" to 0.04, "Google" to 0.02),
        all = (1..42).map { score("104.16.0.$it", it / 1000.0) }, swept = 300, reached = 42, bytes = 1_500_000)

    @Test fun deadLineIsVisible() {
        val t = WifiHunter.tale(dead, WifiHunter.Depth.DEEP, 0, 120_000, pacer); println(t)
        assertTrue("0.04 Mbps" in t); assertFalse("الخط من دون نفق: 0.0 " in t)
        assertTrue("قيس 42" in t); assertTrue("فأكثر) 0" in t); assertTrue("فُحص 300" in t); assertTrue(pacer in t); assertTrue("120 ثانية" in t)
        assertTrue(t.length < 1500)
    }

    @Test fun differentAddressesCountOnce() {
        val s = dead.copy(all = listOf(score("104.16.0.1", 3.0), score("104.16.0.1", 2.0), score("104.16.0.2", 4.0), score("104.16.0.3", 0.2)))
        assertTrue("فأكثر) 2" in WifiHunter.tale(s, WifiHunter.Depth.NORMAL, 0, 1000, pacer))
    }

    /** «بطيء جداً» غير «القياس فشل»: الاتنين كانوا بيتكتبوا 0.0 */
    @Test fun failedLineIsNotASlowLine() {
        val l = dead.line!!
        val failed = WifiHunter.tale(dead.copy(line = l.copy(mbps = 0.0), sites = listOf("Cloudflare" to 0.0)), WifiHunter.Depth.DEEP, 0, 1000, pacer)
        assertTrue(failed, "الخط من دون نفق: فشل القياس (" in failed)
        val slow = WifiHunter.tale(dead.copy(line = l.copy(mbps = 0.004), sites = listOf("Cloudflare" to 0.004)), WifiHunter.Depth.DEEP, 0, 1000, pacer)
        assertTrue(slow, "الخط من دون نفق: أقل من 0.01 Mbps" in slow)
    }

    @Test fun stoppedBeforeMeasuring() {
        val s = WifiHunter.State(net = "Wi-Fi · aly_5G", phase = WifiHunterRace.Phase.SWEEP, status = "يبحث عن عناوين", error = "تغيّرت الشبكة")
        val t = WifiHunter.tale(s, WifiHunter.Depth.NORMAL, 0, 5000, pacer)
        assertTrue("لم يكتمل: تغيّرت الشبكة" in t); assertTrue("لم يُقَس" in t); assertFalse("الأسرع" in t)
    }
}
