package com.redteam.snitunnel.profile

import com.redteam.snitunnel.net.ComboLife
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.99.52 — أشكال حزم AmneziaWG (problems.md #102) */
class AwgShapesTest {
    private val base = ServerProfile(name = "t", protocol = ProtocolType.AMNEZIAWG, awgEndpoint = "203.0.113.10:51443", awgPrivateKey = "k", awgPublicKey = "p",
        awgJc = "4", awgI1Mode = AwgPresets.YOUTUBE, awgExtra = "I2 = <r 32>\nHeaderJunk = 1")

    @Test fun shapeSurvivesTheConfFile() {
        for ((p, _) in AwgShapes.variants(base)) {
            val conf = AwgConf.build(p); val q = AwgConf.parse(conf)
            assertEquals(p.awgCut to p.awgMtu, q.awgCut to q.awgMtu)
            assertEquals(p.awgI1Mode, q.awgI1Mode)
        }
        // العادي مفيهوش أي حاجة جديدة، والشكل تعليق فأي تطبيق تاني بيتجاهله
        assertFalse(AwgConf.build(base).contains('#'))
        assertTrue(AwgConf.build(AwgShapes.with(base, 1)).startsWith("#shape cut=1\n[Interface]"))
        assertEquals(5, AwgConf.parse("# x\n#shape rate=20 cut=5\n" + AwgConf.build(base)).awgCut)
    }

    @Test fun everyShapeIsAWayOfItsOwn() {
        val v = AwgShapes.variants(base)
        assertEquals(listOf("", "منفذ لكل حزمة", "حزم صغيرة", "منفذ لكل حزمة + حزم صغيرة", "حزم صغيرة جداً"), v.map { it.second })
        assertEquals(v.size, v.map { ComboLife.sig(it.first) }.toSet().size)
        assertEquals(v.size, v.map { ComboLife.label(it.first) }.toSet().size)
        assertEquals(1, v.map { ComboLife.routeSig(it.first) }.toSet().size)
        assertEquals("الطرق المحفوظة من قبل ماتتعدّش جديدة", "awg|203.0.113.10:51443|youtube|", ComboLife.sig(base))
        // طريقة متفصّلة من قبل: هي الأول، وبعدها العادي
        assertEquals(listOf("منفذ لكل حزمة + حزم صغيرة", "", "منفذ لكل حزمة"), AwgShapes.variants(AwgShapes.with(base, 1, 900)).take(3).map { it.second })
    }

    @Test fun droppingTheDecoys() {
        val p = AwgShapes.with(base, 3, i1 = false)
        assertEquals(AwgPresets.NONE, p.awgI1Mode); assertEquals("HeaderJunk = 1", p.awgExtra)
        assertEquals("منفذ كل 3 حزم", AwgShapes.label(p))
    }
}
