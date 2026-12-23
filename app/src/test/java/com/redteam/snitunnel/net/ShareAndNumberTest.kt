package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.CellNumber.Num
import com.redteam.snitunnel.net.CellNumber.Say
import com.redteam.snitunnel.net.TunnelShare.Iface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.62 (problems.md #123): «شارك النفق» بيسمع فين، و«رقمك في فودافون» بيحكم إزاي */
class ShareAndNumberTest {
    // ---------- شارك النفق ----------

    /** سامسونج: نقطة الاتصال swlan0 والواي فاي wlan0. وبيانات الجوال (حتى لو عنوانها خاص) والنفق عمرهم ما يدخلوا */
    @Test fun listensOnHotspotOnly() {
        val all = listOf(Iface("lo", listOf("127.0.0.1")), Iface("rmnet_data2", listOf("10.45.12.7")), Iface("v4-rmnet_data2", listOf("192.0.0.4")), Iface("tun0", listOf("10.0.0.2")),
            Iface("wlan0", listOf("192.168.1.5")), Iface("swlan0", listOf("192.168.130.1")), Iface("rndis0", listOf("192.168.42.129")), Iface("dummy0", listOf("10.9.9.9")))
        val (hot, wifi) = TunnelShare.pick(all, mapOf("wlan0" to true, "rmnet_data2" to false, "tun0" to false))
        assertEquals(listOf("192.168.130.1", "192.168.42.129"), hot); assertEquals(listOf("192.168.1.5"), wifi)
        // اسم غريب لبيانات الجوال: أندرويد بيقول إنها شبكة الهاتف متصل بيها ← مش نقطة اتصال
        assertEquals(emptyList<String>() to emptyList<String>(), TunnelShare.pick(listOf(Iface("cell9", listOf("10.1.2.3"))), mapOf("cell9" to false)))
        // الواي فاي مقفول ونقطة الاتصال على نفس الواجهة (هواتف قديمة)
        assertEquals(listOf("192.168.43.1"), TunnelShare.pick(listOf(Iface("wlan0", listOf("192.168.43.1"))), emptyMap()).first)
        // عنوان عام على واجهة مجهولة: مابنسمعش عليه
        assertTrue(TunnelShare.pick(listOf(Iface("x0", listOf("41.2.3.4", "172.32.0.1", "172.20.0.1"))), emptyMap()).first == listOf("172.20.0.1"))
    }

    @Test fun readsProgramLines() {
        var s = TunnelShare.State()
        for (l in listOf("READY", "LISTEN 192.168.43.1 ok", "STAT 2 14 1024 90210", "كلام", "")) s = TunnelShare.read(s, l)
        assertEquals(setOf("192.168.43.1"), s.addrs); assertEquals(2, s.devices); assertEquals(90210L, s.down)
        assertEquals(91234L, TunnelShare.bytes("STAT 2 14 1024 90210")); assertNull(TunnelShare.bytes("LISTEN 192.168.43.1 ok")); assertNull(TunnelShare.bytes("STAT a b c d"))
        s = TunnelShare.read(s, "LISTEN 192.168.43.1 fail"); assertTrue(s.addrs.isEmpty() && s.error.isNotEmpty())
        assertEquals("", TunnelShare.read(s, "LISTEN 192.168.43.1 ok").error)
    }

    // ---------- رقمك في فودافون ----------

    @Test fun headOfTheAddress() {
        assertEquals("10.45", CellNumber.head("10.45.12.7")); assertEquals("2a02:8780", CellNumber.head("2a02:8780:1:2::5%rmnet0"))
        for (x in listOf("192.0.0.4", "", "::1", "1.2.3")) assertNull(x, CellNumber.head(x))
    }

    /** إعادة الاتصال بتجرّب كل كام ثانية: نفس النتيجة في دقيقتين = محاولة واحدة، ونتيجة عكسها بتتعد */
    @Test fun repeatedTriesCountOnce() {
        var l = CellNumber.add(emptyList(), "10.45", false, 1_000_000)
        assertSame(l, CellNumber.add(l, "10.45", false, 1_060_000))
        l = CellNumber.add(l, "10.45", true, 1_070_000); l = CellNumber.add(l, "10.45", false, 1_130_000); l = CellNumber.add(l, "10.77", true, 1_140_000)
        assertEquals(listOf("10.77" to (1 to 0), "10.45" to (1 to 2)), l.map { it.head to (it.ok to it.fail) })
        repeat(60) { l = CellNumber.add(l, "10.$it", true, 2_000_000L + it) }
        assertEquals(40, l.size)
    }

    @Test fun verdictNeedsEvidence() {
        fun n(h: String, ok: Int, fail: Int) = Num(h, ok, fail, 0)
        assertEquals(Say.MORE, CellNumber.verdict(emptyList()).say)
        assertEquals("رقم واحد كفاية؟ لأ", Say.MORE, CellNumber.verdict(listOf(n("a", 9, 1), n("b", 0, 4))).say)
        assertEquals("3 من 5 قصاد 5 من 5 = صدفة", Say.SAME, CellNumber.verdict(listOf(n("a", 5, 0), n("b", 3, 2))).say)
        val v = CellNumber.verdict(listOf(n("a", 12, 1), n("b", 2, 11), n("c", 5, 4)))
        assertEquals(Say.MATTERS, v.say); assertEquals("a", v.best!!.head); assertEquals("b", v.worst!!.head); assertEquals(3, v.ready)
        assertEquals("فرق صغير بمحاولات كتير", Say.SAME, CellNumber.verdict(listOf(n("a", 300, 20), n("b", 240, 60))).say)
        assertEquals(0.0476, CellNumber.fisher(3, 0, 0, 4).coerceAtMost(1.0), 0.02); assertEquals(1.0, CellNumber.fisher(5, 5, 5, 5), 1e-6)
    }

    /** 10 أرقام كلها زي بعض (70% نجاح): قد إيه بنقول «يفرق» غلط؟ */
    @Test fun luckIsNotAVerdict() {
        val r = kotlin.random.Random(5)
        val wrong = (1..400).count { CellNumber.verdict((0 until 10).map { i -> val k = (0 until 12).count { r.nextDouble() < 0.7 }; Num("$i", k, 12 - k, 0) }).say == Say.MATTERS }
        println("الحكم الغلط: $wrong من 400"); assertTrue("$wrong", wrong <= 20)
    }
}
