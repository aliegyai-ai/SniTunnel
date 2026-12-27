package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §3.1, §4 of Ali's reply) — TrafficStats wrapper.
// نفس الدوال اللي Meter هيستخدمها في المرحلة 1a.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import android.net.TrafficStats

/** عقد عدّادات الحركة — قابل للاستبدال في الاختبارات. */
interface TrafficCountersApi {
    /** `TrafficStats.getMobileRxBytes()` — قد ترجع -1 (UNSUPPORTED). */
    fun mobileRx(): Long

    /** `TrafficStats.getTotalRxBytes()` — قد ترجع -1 (UNSUPPORTED). */
    fun totalRx(): Long

    /** الاتنين لازم >= 0 عشان نعتبر الـcounters متاحة. */
    fun isAvailable(): Boolean = mobileRx() >= 0 && totalRx() >= 0
}

/** القراءة الحقيقية من `android.net.TrafficStats`. ممنوع نداء شبكي هنا. */
object TrafficCounters : TrafficCountersApi {
    override fun mobileRx(): Long = TrafficStats.getMobileRxBytes()
    override fun totalRx(): Long = TrafficStats.getTotalRxBytes()
}
