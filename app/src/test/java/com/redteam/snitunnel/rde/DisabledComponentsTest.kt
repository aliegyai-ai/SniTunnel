package com.redteam.snitunnel.rde

import com.redteam.snitunnel.rde.brain.NetId
import com.redteam.snitunnel.rde.brain.NotYetWiredHuntBrain
import com.redteam.snitunnel.rde.dispatcher.FlowHint
import com.redteam.snitunnel.rde.dispatcher.NotYetWiredMultipathDispatcher
import com.redteam.snitunnel.rde.plan.Budget
import com.redteam.snitunnel.rde.plan.Mode
import com.redteam.snitunnel.rde.runner.*
import com.redteam.snitunnel.rde.updates.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DisabledComponentsTest {
    @Test fun `experimental features stay opt in`() {
        val path = "src/main/assets/config/features.json"
        val config = listOf(File(path), File("app", path)).first { it.isFile }
        val settings = JSONObject(config.readText())
        val flags = setOf(
            "meter.enabled", "billing_manual.enabled", "probe_engine.enabled", "snscan.v2.enabled",
            "hunt_brain.v2.enabled", "address_store.v2.enabled", "hunt_runner.unified.enabled",
            "masque.enabled", "ech.enabled", "transport_profile_lab.enabled", "rendezvous.enabled",
            "rendezvous.doh3_txt", "rendezvous.nostr", "rendezvous.wt_dht", "rendezvous.gh_gist",
            "multipath.enabled", "profile_updates.enabled"
        )
        for (flag in flags) assertEquals(flag, false, settings.get(flag))
    }

    @Test fun `disabled assessment provides no network details`() {
        val brain = NotYetWiredHuntBrain()
        val result = brain.insight(NetId("test-network"))
        assertTrue(result.isNotBlank())
        assertEquals(result, brain.insight(NetId("other-network")))
        assertFalse(result.contains("test-network"))
    }

    @Test fun `disabled dispatcher never assigns a flow`() = runBlocking {
        val dispatcher = NotYetWiredMultipathDispatcher()
        for (sensitive in listOf(false, true)) {
            assertNull(dispatcher.assign(FlowHint(sensitive, null, null)))
        }
        assertTrue(dispatcher.paths().isEmpty())
    }

    @Test fun `unavailable runner always reports failure and stop is idempotent`() {
        val runner = NotYetWiredHuntRunner()
        assertSame(State.Idle, runner.state())
        for (kind in NetKind.values()) {
            for (mode in Mode.values()) {
                runner.start(RunnerCtx(NetId("test-network"), kind), "test-account", mode, Budget())
                val state = runner.state()
                assertTrue(state is State.Failed)
                assertFalse(state.toString().contains("test-account"))
                assertFalse(state.toString().contains("test-network"))
                runner.stop()
                runner.stop()
                assertSame(State.Idle, runner.state())
            }
        }
    }

    @Test fun `disabled channel never reports success or changes state`() = runBlocking {
        val channel = NotYetWiredProfileUpdates()
        val input = ProfileBundle(1L, 0L, Long.MAX_VALUE, emptyList(), "", null)
        assertTrue(channel.check() is UpdateCheck.CheckFailed)
        assertSame(ApplyResult.Disabled, channel.apply(input))
        assertSame(ApplyResult.Disabled, channel.apply(input.copy(version = Long.MAX_VALUE)))
        assertEquals(0L, channel.currentVersion())
        assertEquals(0L, channel.lastCheckAt())
    }
}
