package com.redteam.snitunnel.rde.fixtures

// RDE Phase 0.2 — Golden Classification Tests
// بتفريز الـ mapping من مدخل raw → bucket. أي تغيير في المصنّف بدون تحديث
// الـfixtures هيكسر الاختبارات دي = tripwire.
//
// الاختبارات بتشتغل في وضعين:
//   (أ) السلوك الحالي (pre-fix) → expected_wrong_output موجود → تفريز (SUCCESS)
//   (ب) بعد المرحلة 1c → expected_correct_output هو المرجع، expected_wrong_output
//       بيتشال من الـfixture، والـtest asserts على expected_correct_output.
//
// النهارده كل الـfixtures حالتها pending_reproduction: الـtests بتفريز الشكل
// المكتوب في الملف، مش بتشغّل كود المصنّف الفعلي (اللي بيحتاج Android runtime
// و TrafficStats + NetworkCallback). الـclassifier binding هيدخل في المرحلة 1b
// لما ProbeEngine يبقى موجود كـinterface منفصل.

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureClassificationTest {

    // ================================================================
    // problem #30 — UDP_BLOCKED misclassification مع active transports
    // ================================================================

    @Test
    fun `problem_30 fixture loads and has required sections`() {
        val f = FixtureParser.loadFromRepoRoot("problem_30.raw")
        assertEquals(30, f.header.problem)
        assertEquals("2.75.1 (pre-fix)", f.header.appVersion)
        assertEquals("602-02 (Vodafone EG mobile data)", f.header.network)
        assertNotNull(f.optSection("input.net_doctor"))
        assertNotNull(f.optSection("input.working_transports"))
        assertNotNull(f.optSection("input.hunter_state"))
        assertNotNull(f.optSection("expected_wrong_output"))
        assertNotNull(f.optSection("expected_correct_output"))
    }

    @Test
    fun `problem_30 input shows net doctor saw no UDP but Hysteria2 is running`() {
        val f = FixtureParser.loadFromRepoRoot("problem_30.raw")
        val doc = f.section("input.net_doctor")
        assertFalse("net doctor saw UDP53", doc.bool("udp53_responds"))
        assertFalse("net doctor saw ICMP", doc.bool("icmp_responds"))
        assertEquals(13, doc.int("cf_edges_tried"))
        assertEquals(0, doc.int("cf_edges_responded"))

        val tx = f.section("input.working_transports")
        assertTrue("Hysteria2 should be active", tx.bool("hysteria2_active"))
        assertTrue("AmneziaWG should be active", tx.bool("amnezia_wg_active"))
    }

    @Test
    fun `problem_30 current classifier produces UDP_BLOCKED verdict`() {
        val f = FixtureParser.loadFromRepoRoot("problem_30.raw")
        val wrong = f.section("expected_wrong_output")
        assertEquals("UDP_BLOCKED", wrong.str("net_doctor_verdict"))
        assertEquals("retry_all_rings", wrong.str("hunter_decision"))
        assertTrue(wrong.bool("cf_retry_on_next_round"))
        assertFalse(wrong.bool("cfspeedtest_cache_remembered"))
        assertFalse("Reality was ineligible pre-fix", wrong.bool("reality_eligible"))
        assertFalse("SSH-TLS was ineligible pre-fix", wrong.bool("ssh_tls_eligible"))
    }

    @Test
    fun `problem_30 correct classifier target is UDP_OPEN_WITH_ACTIVE_TRANSPORT`() {
        val f = FixtureParser.loadFromRepoRoot("problem_30.raw")
        val correct = f.section("expected_correct_output")
        assertEquals("UDP_OPEN_WITH_ACTIVE_TRANSPORT", correct.str("net_doctor_verdict"))
        assertEquals("skip_cloudflare_for_window", correct.str("hunter_decision"))
        assertEquals(30, correct.int("cf_blocked_window_minutes"))
        assertEquals(1, correct.int("cfspeedtest_not_found_remember_hours"))
        assertTrue(correct.bool("reality_eligible"))
        assertTrue(correct.bool("ssh_tls_eligible"))
    }

    @Test
    fun `problem_30 wrong and correct outputs disagree on verdict`() {
        val f = FixtureParser.loadFromRepoRoot("problem_30.raw")
        val wrong = f.section("expected_wrong_output").str("net_doctor_verdict")
        val correct = f.section("expected_correct_output").str("net_doctor_verdict")
        assertFalse(
            "fixture is pointless if wrong==correct",
            wrong == correct
        )
    }

    // ================================================================
    // problem #69 — zero-byte block + <1MB block + duration granularity
    // ================================================================

    @Test
    fun `problem_69 fixture loads and has three scenarios`() {
        val f = FixtureParser.loadFromRepoRoot("problem_69.raw")
        assertEquals(69, f.header.problem)
        assertEquals("2.99.18 (pre-fix)", f.header.appVersion)
        // Scenario A: zero bytes
        assertNotNull(f.optSection("scenario_a.input"))
        assertNotNull(f.optSection("scenario_a.expected_wrong_output"))
        assertNotNull(f.optSection("scenario_a.expected_correct_output"))
        // Scenario B: <1MB
        assertNotNull(f.optSection("scenario_b.input"))
        assertNotNull(f.optSection("scenario_b.expected_wrong_output"))
        assertNotNull(f.optSection("scenario_b.expected_correct_output"))
        // Scenario C: duration granularity
        assertNotNull(f.optSection("scenario_c.input"))
        assertNotNull(f.optSection("scenario_c.expected_wrong_output"))
        assertNotNull(f.optSection("scenario_c.expected_correct_output"))
    }

    @Test
    fun `problem_69 scenario A zero bytes should become pre_use_blocked_counter`() {
        val f = FixtureParser.loadFromRepoRoot("problem_69.raw")
        val input = f.section("scenario_a.input")
        assertEquals(0L, input.long("bytes_consumed"))

        val wrong = f.section("scenario_a.expected_wrong_output")
        assertEquals("block_event", wrong.str("record_type"))
        assertTrue("v1 lets zero-byte blocks skew weights",
            wrong.bool("affects_hypothesis_weights"))

        val correct = f.section("scenario_a.expected_correct_output")
        assertEquals("pre_use_blocked_counter", correct.str("record_type"))
        assertFalse("v2 keeps zero-byte blocks out of weights",
            correct.bool("affects_hypothesis_weights"))
        assertFalse("block duration not measurable when start unknown",
            correct.bool("block_duration_measured"))
    }

    @Test
    fun `problem_69 scenario B sub-1MB should become low_consumption_block`() {
        val f = FixtureParser.loadFromRepoRoot("problem_69.raw")
        val input = f.section("scenario_b.input")
        assertTrue("bytes under 1MB", input.long("bytes_consumed") < 1_000_000L)

        val wrong = f.section("scenario_b.expected_wrong_output")
        assertEquals("block_event", wrong.str("record_type"))
        assertTrue("v1 attributes to size", wrong.bool("treated_as_size_driven_block"))

        val correct = f.section("scenario_b.expected_correct_output")
        assertEquals("low_consumption_block", correct.str("record_type"))
        // v2 requires context fields
        assertEquals("required", correct.str("context_tunnel_duration_s"))
        assertEquals("required", correct.str("context_connections_last_10min"))
    }

    @Test
    fun `problem_69 scenario C duration accuracy tightens from 60 to 10 minutes`() {
        val f = FixtureParser.loadFromRepoRoot("problem_69.raw")
        val wrong = f.section("scenario_c.expected_wrong_output")
        val correct = f.section("scenario_c.expected_correct_output")
        assertEquals(60, wrong.int("accuracy_window_minutes"))
        assertEquals(10, correct.int("accuracy_window_minutes"))
    }

    // ================================================================
    // Meta — both fixtures are still pending reproduction
    // ================================================================

    @Test
    fun `both fixtures flagged as pending reproduction for Phase 1c`() {
        val f30 = FixtureParser.loadFromRepoRoot("problem_30.raw")
        val f69 = FixtureParser.loadFromRepoRoot("problem_69.raw")
        assertTrue(
            "problem_30.raw must be marked pending_reproduction until captured on device",
            f30.header.isPendingReproduction
        )
        assertTrue(
            "problem_69.raw must be marked pending_reproduction until captured on device",
            f69.header.isPendingReproduction
        )
    }
}
