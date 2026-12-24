package com.redteam.snitunnel.net

import org.junit.Assert.*
import org.junit.Test

/** 2.99.65 (#128): كلام إشعار البحث في الخلفية */
class HuntNoticeTest {
    private val deep = WifiHunter.State(running = true, depth = WifiHunter.Depth.DEEP, byAddr = true, phase = WifiHunterRace.Phase.MORE)
    private val goal = WifiHunter.Depth.DEEP.goal

    @Test fun progressInOneGlance() {
        val t = HuntNotice.wifi(deep.copy(fresh = 12, tried = 30, done = 12, of = goal))
        assertEquals("العناوين التي وُجدت: 12 من $goal", t.title)
        assertEquals("جُرّب 30", t.body); assertTrue(t.bar in 1..99); assertEquals("أوقف البحث", t.stop)
    }

    /** الزرار بيقول نفس اللي في الصفحة: فيه نتيجة تتحفظ؟ والحفظ شغّال؟ من غير زرار */
    @Test fun stopSaysWhatItWillDo() {
        assertEquals("", HuntNotice.wifi(deep.copy(quitting = true, tried = 3)).stop)
        assertEquals("جارٍ حفظ ما وُجد…", HuntNotice.wifi(deep.copy(quitting = true)).body)
    }

    @Test fun beforeAnythingIsTried() = assertEquals("جارٍ التجهيز…", HuntNotice.wifi(deep).body)

    /** الزرار الكبير: بحث قصير من غير هدف ولا شريط */
    @Test fun shortSearchHasNoBar() = assertEquals(-1, HuntNotice.wifi(WifiHunter.State(running = true)).bar)

    @Test fun cellShowsRingThenWaiting() {
        val s = ConnectionHunter.State(running = true, ring = "المواقع", tried = 7)
        assertEquals("المواقع · جُرّب 7", HuntNotice.cell(s, 1000).body)
        assertEquals("الجولة التالية بعد 15 دقيقة", HuntNotice.cell(s.copy(waitUntil = 1000 + 14 * 60_000 + 1), 1000).body)
        assertEquals("طرق جديدة وُجدت: 2", HuntNotice.cell(s.copy(found = listOf("أ", "ب")), 1000).title)
    }

    /** وقّفه بإيده؟ مفيش إشعار. خلص من غير جديد؟ بيتقال كده، ومايتقالش إن القديم نتيجة */
    @Test fun resultOnlyWhenItEnded() {
        assertNull(HuntNotice.wifiDone(deep.copy(running = false)))
        assertEquals("لا إنترنت", HuntNotice.wifiDone(deep.copy(running = false, error = "لا إنترنت"))!!.body)
        assertTrue(HuntNotice.wifiDone(deep.copy(running = false, at = 5, verdict = WifiHunterMath.Verdict.DIRECT))!!.body.startsWith("لم يُعثر على عناوين جديدة"))
        assertNull(HuntNotice.cellDone(ConnectionHunter.State(status = ConnectionHunter.STOPPED), false))
        assertNull(HuntNotice.cellDone(ConnectionHunter.State(status = "تم الاتصال"), true))
        assertEquals("انتهت", HuntNotice.cellDone(ConnectionHunter.State(status = "انتهت"), false)!!.body)
    }
}
