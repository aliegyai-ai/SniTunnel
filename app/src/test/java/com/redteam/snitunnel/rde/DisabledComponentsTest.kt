package com.redteam.snitunnel.rde

import com.redteam.snitunnel.rde.brain.NetId
import com.redteam.snitunnel.rde.brain.NotYetWiredHuntBrain
import com.redteam.snitunnel.rde.plan.Budget
import com.redteam.snitunnel.rde.plan.Mode
import com.redteam.snitunnel.rde.runner.*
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
            "probe_engine.enabled", "snscan.v2.enabled",
            "hunt_brain.v2.enabled", "address_store.v2.enabled", "hunt_runner.unified.enabled"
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
}
