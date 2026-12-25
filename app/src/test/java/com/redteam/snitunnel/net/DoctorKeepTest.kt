package com.redteam.snitunnel.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.99.73 (#143): آخر نتيجة لطبيب الشبكة بتتحفظ وترجع زي ما هي */
class DoctorKeepTest {
    private val r = NetworkDoctor.Report(listOf(NetworkDoctor.Check("dns", "DNS", NetworkDoctor.State.OK, "يعمل", 40), NetworkDoctor.Check("udp", "UDP", NetworkDoctor.State.FAIL, "محجوب «443»")), listOf("سبب", "حل"), 1380)

    @Test fun roundTrip() = assertEquals(r, NetworkDoctor.unpack(NetworkDoctor.pack(r)))
    @Test fun noMtu() = assertEquals(r.copy(mtu = null), NetworkDoctor.unpack(NetworkDoctor.pack(r.copy(mtu = null))))
    @Test fun runningIsNotAResult() = assertEquals(r, NetworkDoctor.unpack(NetworkDoctor.pack(r.copy(checks = r.checks + NetworkDoctor.Check("mtu", "MTU", NetworkDoctor.State.RUNNING, "")))))
    @Test fun brokenTextIsIgnored() = assertNull(NetworkDoctor.unpack("{"))
}
