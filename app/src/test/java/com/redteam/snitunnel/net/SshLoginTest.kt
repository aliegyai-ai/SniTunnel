package com.redteam.snitunnel.net

import com.redteam.snitunnel.TunnelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** 2.99.55 (#111): المفتاح بيتعرض على الخادم المربوط بس، والجلسة التانية بكلمة المرور لما المفتاح يترفض وبس */
class SshLoginTest {
    private val m = SshLogin.Mine("root", PanelKey.fromSeed(ByteArray(32) { 7 }), "192.0.2.10", "SHA256:mine")
    private fun cfg(ip: String = "", host: String = "", fp: String = "SHA256:other") = TunnelConfig(serverIp = ip, port = 443,
        username = "tunnel", password = "x", sniList = emptyList(), hostKeyFingerprint = fp, plHost = host)

    @Test fun keyOnlyForThePairedServer() {
        assertNotNull(SshLogin.keyFor(cfg(fp = "SHA256:mine", host = "example.com"), m))
        assertNotNull(SshLogin.keyFor(cfg(host = "192.0.2.10"), m))
        assertNotNull(SshLogin.keyFor(cfg(ip = "192.0.2.10"), m))
        assertNull(SshLogin.keyFor(cfg(ip = "192.0.2.99", host = "example.com"), m))
        assertNull(SshLogin.keyFor(cfg(host = "192.0.2.10"), null))
    }

    @Test fun blankPairingNeverMatchesABlankConfig() {
        val blank = SshLogin.Mine("root", m.key, "", "")
        assertNull(SshLogin.keyFor(cfg(fp = ""), blank))
    }

    @Test fun secondSessionOnlyWhenTheKeyWasRefused() {
        val seen = mutableListOf<Boolean>()
        assertEquals("ok", SshLogin.withFallback { k -> seen += k; if (k) throw IOException("wrapped", SshLogin.KeyRefused()); "ok" })
        assertEquals(listOf(true, false), seen)

        seen.clear()
        try { SshLogin.withFallback { k -> seen += k; throw IOException("reset") }; fail() } catch (e: IOException) { assertEquals("reset", e.message) }
        assertEquals(listOf(true), seen)
    }
}
