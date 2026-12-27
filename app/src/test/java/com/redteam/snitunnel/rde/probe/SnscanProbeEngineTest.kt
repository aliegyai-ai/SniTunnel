package com.redteam.snitunnel.rde.probe

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnscanProbeEngineTest {

    // ---- fake runner ----
    private class FakeRunner(val responses: MutableMap<String, SnscanResult>) : SnscanRunner {
        val calls = mutableListOf<Pair<String, List<String>>>()
        override suspend fun run(command: String, args: List<String>, timeoutMs: Int): SnscanResult {
            calls.add(command to args)
            return responses[command] ?: SnscanResult(exitCode = -1, lines = emptyList(), timedOut = false)
        }
    }

    private fun ok(vararg lines: String) =
        SnscanResult(exitCode = 0, lines = lines.toList(), timedOut = false)

    // ---- dns ----

    @Test fun `dns parses answer rows`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("dns" to ok(
            """{"host":"example.com","a":["93.184.216.34"],"rcode":0}""",
            """{"host":"wikipedia.org","a":["208.80.154.224","208.80.154.225"],"rcode":0}""",
            """{"host":"timeout.example","err":"timeout"}"""
        )))
        val engine = SnscanProbeEngine(runner)
        val result = engine.dns(listOf("example.com", "wikipedia.org", "timeout.example"), Resolver.System)

        assertEquals(3, result.size)
        assertEquals(listOf(IP("93.184.216.34")), result["example.com"])
        assertEquals(2, result["wikipedia.org"]!!.size)
        assertTrue("timed-out host should map to empty", result["timeout.example"]!!.isEmpty())
    }

    @Test fun `dns passes resolver flag`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("dns" to ok()))
        SnscanProbeEngine(runner, resolverDefault = "9.9.9.9")
            .dns(listOf("x.com"), Resolver.DoH)
        val (cmd, args) = runner.calls.first()
        assertEquals("dns", cmd)
        assertEquals(listOf("--resolver", "9.9.9.9", "x.com"), args)
    }

    @Test fun `dns handles empty input`() = runBlocking {
        val runner = FakeRunner(mutableMapOf())
        val result = SnscanProbeEngine(runner).dns(emptyList(), Resolver.System)
        assertTrue(result.isEmpty())
        assertTrue("no runner invocation for empty input", runner.calls.isEmpty())
    }

    // ---- cf ----

    @Test fun `cf parses edge rows and preserves order`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("cf" to ok(
            """{"ip":"104.16.0.1","ms":42,"loss":0.0}""",
            """{"ip":"104.16.0.2","ms":87,"loss":0.1}""",
        )))
        val result = SnscanProbeEngine(runner).cf(
            targets = listOf(IP("104.16.0.1"), IP("104.16.0.2")),
            port = 443,
        )
        assertEquals(2, result.size)
        assertEquals("104.16.0.1", result[0].ip.v)
        assertEquals(42, result[0].ms)
        assertEquals(0.1, result[1].loss, 1e-9)
    }

    @Test fun `cf passes port and cidrs per target`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("cf" to ok()))
        SnscanProbeEngine(runner).cf(listOf(IP("1.2.3.4"), IP("5.6.7.8")), 8443)
        val (_, args) = runner.calls.first()
        assertEquals(listOf(
            "--port", "8443",
            "--cidr", "1.2.3.4/32",
            "--cidr", "5.6.7.8/32",
        ), args)
    }

    // ---- tls ----

    @Test fun `tls maps response codes to TlsResult variants`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("tls" to ok(
            """{"target":"1.1.1.1:443","r":"hello","ms":120}""",
            """{"target":"2.2.2.2:443","r":"alert","ms":80}""",
            """{"target":"3.3.3.3:443","r":"tls_reset","ms":200}""",
            """{"target":"4.4.4.4:443","r":"tls_timeout","ms":3000}""",
        )))
        val result = SnscanProbeEngine(runner).tls(
            targets = listOf(IP("1.1.1.1"), IP("2.2.2.2"), IP("3.3.3.3"), IP("4.4.4.4")),
            sni = "example.com",
            opts = TlsOpts(),
        )
        assertTrue(result[IP("1.1.1.1")] is TlsResult.Ok)
        assertTrue(result[IP("2.2.2.2")] is TlsResult.SniRefused)
        assertTrue(result[IP("3.3.3.3")] is TlsResult.Reset)
        assertTrue(result[IP("4.4.4.4")] is TlsResult.Timeout)
        assertEquals(200, result[IP("3.3.3.3")]!!.ms)
    }

    // ---- quic ----

    @Test fun `quic maps reach states`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("quic" to ok(
            """{"target":"1.1.1.1:443","r":"open"}""",
            """{"target":"2.2.2.2:443","r":"closed"}""",
            """{"target":"3.3.3.3:443","r":"blocked"}""",
            """{"target":"4.4.4.4:443","r":"what"}""",
        )))
        val result = SnscanProbeEngine(runner).quic(
            listOf(IP("1.1.1.1"), IP("2.2.2.2"), IP("3.3.3.3"), IP("4.4.4.4"))
        )
        assertEquals(Reach.Open, result[IP("1.1.1.1")])
        assertEquals(Reach.Closed, result[IP("2.2.2.2")])
        assertEquals(Reach.Blocked, result[IP("3.3.3.3")])
        assertEquals(Reach.Unknown, result[IP("4.4.4.4")])
    }

    // ---- speed ----

    @Test fun `speed returns zero until snscan v2 adds the command`() = runBlocking {
        val runner = FakeRunner(mutableMapOf())
        val result = SnscanProbeEngine(runner).speed(IP("1.1.1.1"), SpeedCfg())
        assertEquals(0.0, result.v, 0.0)
        assertTrue("no runner invocation", runner.calls.isEmpty())
    }

    // ---- robustness ----

    @Test fun `non-JSON stdout lines are ignored`() = runBlocking {
        val runner = FakeRunner(mutableMapOf("dns" to SnscanResult(
            exitCode = 0,
            lines = listOf(
                "progress: 1/3",
                """{"host":"x.com","a":["1.2.3.4"],"rcode":0}""",
                "warning: something",
            ),
            timedOut = false,
        )))
        // runner.run فلتر `startsWith("{")` من قبل، بس SnscanProbeEngine بتحمي نفسها كمان.
        val result = SnscanProbeEngine(runner).dns(listOf("x.com"), Resolver.System)
        assertEquals(1, result.size)
        assertEquals(listOf(IP("1.2.3.4")), result["x.com"])
    }
}
