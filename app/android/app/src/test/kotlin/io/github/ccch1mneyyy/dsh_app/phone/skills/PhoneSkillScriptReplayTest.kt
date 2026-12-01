package io.github.ccch1mneyyy.dsh_app.phone.skills

import org.junit.Assert.*
import org.junit.Test

class PhoneSkillScriptReplayTest {
    private val parameter = mapOf("parameter" to "query")
    private val search = mapOf("text" to "Search", "role" to "input")
    private fun script(optional: Boolean = false) = PhoneSkillScript.parse(mapOf(
        "version" to 1, "revision" to 1,
        "parameters" to listOf(mapOf("name" to "query", "label" to "Search")),
        "apps" to listOf(mapOf("package" to "example.shop", "version" to 7, "signature" to "original")),
        "steps" to listOf(
            mapOf("do" to "open", "app" to "example.shop", "expect" to mapOf("app" to "example.shop")),
            mapOf("do" to "tap", "on" to search, "expect" to mapOf("exists" to search)),
            mapOf("do" to "type", "on" to search, "text" to parameter,
                "expect" to mapOf("text_equals" to mapOf("on" to search, "text" to parameter))),
        ) + if (optional) listOf(mapOf("do" to "tap", "on" to mapOf("text" to "Later"), "optional" to true,
            "expect" to mapOf("gone" to mapOf("text" to "Later")))) else emptyList(),
    ))
    private val original = PhoneSkillScript.App("example.shop", 7, "original")
    private val updated = PhoneSkillScript.App("example.shop", 8, "original")
    private val reinstalled = PhoneSkillScript.App("example.shop", 7, "replacement")

    private class FakeRuntime(var result: PhoneSkillScriptReplay.RunResult) : PhoneSkillScriptReplay.Runtime {
        var calls = 0
        var reads = 0
        var clockMs = 0L
        var plan: Map<String, Any?>? = null
        override fun run(plan: Map<String, Any?>): PhoneSkillScriptReplay.RunResult {
            calls++
            this.plan = plan
            // Test-owned schedule: one observation after each visited step, no wall clock.
            val stop = result as? PhoneSkillScriptReplay.RunResult.Stopped
            val visited = stop?.let { it.stoppedIndex + 1 } ?: (plan.getValue("steps") as List<*>).size
            repeat(visited) { reads++; clockMs += 10L }
            return result
        }
    }

    @Test fun completePlanIsBoundAndDispatchedOnce() {
        val script = script()
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("Results"))
        val records = mutableListOf<Pair<String, Boolean>>()
        val replay = PhoneSkillScriptReplay(runtime) { outcome, relearn -> records += outcome to relearn }
        val result = replay.replay(script, mapOf("query" to "PRIVATE_SEARCH"), true, listOf(original)) as
            PhoneSkillScriptReplay.Reply.Finished

        assertEquals(1, runtime.calls)
        assertEquals(3, runtime.reads)
        assertEquals(30L, runtime.clockMs)
        val steps = runtime.plan!!.getValue("steps") as List<*>
        assertEquals("PRIVATE_SEARCH", (steps[2] as Map<*, *>)["text"])
        assertEquals(listOf("ok" to false), records)
        assertEquals(script.steps, result.completed)
        assertNull(result.failed)
        assertTrue(result.remaining.isEmpty())
        assertFalse(result.completed.toString().contains("PRIVATE_SEARCH"))
    }

    @Test fun secondStepDeviationHandsBackVerifiedPrefixFailureRemainderAndScreen() {
        val script = script()
        val stepResults = listOf(mapOf("resolved" to mapOf("app" to "example.shop"), "act_ms" to 1),
            mapOf("resolved" to search, "act_ms" to 0, "waited_for" to "timeout"))
        val candidates = listOf(mapOf("text" to "Search", "index" to 0), mapOf("text" to "Search", "index" to 1))
        val stopped = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.AMBIGUOUS, 1,
            "Two Search inputs", stepResults, candidates)
        val runtime = FakeRuntime(stopped)
        val records = mutableListOf<Pair<String, Boolean>>()
        val result = PhoneSkillScriptReplay(runtime) { outcome, relearn -> records += outcome to relearn }
            .replay(script, mapOf("query" to "PRIVATE_SEARCH"), true, listOf(original)) as PhoneSkillScriptReplay.Reply.Finished

        assertEquals(1, runtime.calls)
        assertEquals(2, runtime.reads)
        assertEquals(20L, runtime.clockMs)
        assertEquals(listOf(script.steps[0]), result.completed)
        assertEquals(script.steps[1], result.failed)
        assertEquals(listOf(script.steps[2]), result.remaining)
        assertSame(stopped, result.result)
        assertEquals("Two Search inputs", result.result.currentScreen)
        assertEquals(stepResults, result.result.steps)
        assertEquals(candidates, (result.result as PhoneSkillScriptReplay.RunResult.Stopped).candidates)
        assertEquals(listOf("miss" to false), records)
    }

    @Test fun missingParametersAndSuspensionNeverStartOrScore() {
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("unused"))
        val replay = PhoneSkillScriptReplay(runtime) { _, _ -> fail("No invocation to score") }
        val missing = replay.replay(script(), emptyMap(), true) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.MISSING_PARAMETERS, missing.reason)
        assertEquals(listOf("query"), missing.missing)
        val disabled = replay.replay(script(), mapOf("query" to "anything"), false) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.SUSPENDED, disabled.reason)
        assertEquals(0, runtime.calls)
        assertEquals(0, runtime.reads)
        assertEquals(0L, runtime.clockMs)
    }

    @Test fun unexpectedParametersAreRejectedWithoutDispatchOrScoring() {
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("unused"))
        val result = PhoneSkillScriptReplay(runtime) { _, _ -> fail("No invocation to score") }
            .replay(script(), mapOf("query" to "value", "extra" to "PRIVATE_EXTRA"), true) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.INVALID_PARAMETERS, result.reason)
        assertEquals(0, runtime.calls)
        assertFalse(result.toString().contains("PRIVATE_EXTRA"))
    }

    @Test fun changedVersionOrSignatureDoesNotBlockAndOnlyDeviationRequiresRelearning() {
        for (current in listOf(updated, reinstalled)) {
            val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("Results"))
            val records = mutableListOf<Pair<String, Boolean>>()
            val replay = PhoneSkillScriptReplay(runtime) { outcome, relearn -> records += outcome to relearn }
            val done = replay.replay(script(), mapOf("query" to "value"), true, listOf(current)) as PhoneSkillScriptReplay.Reply.Finished
            assertFalse(done.needsRelearn)
            runtime.result = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.NOT_FOUND, 1, "Changed layout")
            val stopped = replay.replay(script(), mapOf("query" to "value"), true, listOf(current)) as PhoneSkillScriptReplay.Reply.Finished
            assertTrue(stopped.needsRelearn)
            assertEquals(listOf("ok" to false, "miss" to true), records)
            assertEquals(2, runtime.calls)
        }
    }

    @Test fun cancellationDenialAndSensitivePagesReturnWithoutRetryOrRelearning() {
        for (stop in listOf(PhoneSkillScriptReplay.Stop.STOPPED, PhoneSkillScriptReplay.Stop.DENIED,
            PhoneSkillScriptReplay.Stop.SENSITIVE, PhoneSkillScriptReplay.Stop.TIMEOUT)) {
            val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Stopped(stop, 1, "Hand back"))
            val records = mutableListOf<Pair<String, Boolean>>()
            val result = PhoneSkillScriptReplay(runtime) { outcome, relearn -> records += outcome to relearn }
                .replay(script(), mapOf("query" to "value"), true, listOf(updated)) as PhoneSkillScriptReplay.Reply.Finished
            assertEquals(1, runtime.calls)
            assertEquals(listOf("void" to false), records)
            assertFalse(result.needsRelearn)
            assertEquals(1, result.completed.size)
            assertEquals(1, result.remaining.size)
        }
    }

    @Test fun skippedOptionalStepKeepsRuntimeEvidence() {
        val skipped = mapOf<String, Any?>("resolved" to mapOf("text" to "Later"), "skipped" to true,
            "act_ms" to 0, "wait_ms" to 0)
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("Results", listOf(skipped)))
        val result = PhoneSkillScriptReplay(runtime) { _, _ -> }
            .replay(script(optional = true), mapOf("query" to "value"), true) as PhoneSkillScriptReplay.Reply.Finished
        assertEquals(1, runtime.calls)
        assertEquals(4, result.completed.size)
        assertEquals(listOf(skipped), result.result.steps)
    }

    @Test fun uncertainAccountingKeepsTheStoppedScreenAndNeverRepeatsTheRuntime() {
        val stopped = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.EXPECT_FAILED, 1, "Actual page")
        val runtime = FakeRuntime(stopped)
        var records = 0
        val reply = PhoneSkillScriptReplay(runtime) { _, _ -> records++; throw java.io.IOException("Write interrupted") }
            .replay(script(), mapOf("query" to "value"), true) as PhoneSkillScriptReplay.Reply.Finished
        assertSame(stopped, reply.result)
        assertTrue(reply.accountingUncertain)
        assertEquals(1, runtime.calls)
        assertEquals(1, records)
        assertEquals(1, reply.completed.size)
        assertEquals(1, reply.remaining.size)
    }

    @Test fun runtimeExceptionRecordsUncertaintyOnceAndPropagatesWithoutRetry() {
        var calls = 0
        val failure = IllegalStateException("Runtime failed after dispatch")
        val records = mutableListOf<Pair<String, Boolean>>()
        val replay = PhoneSkillScriptReplay(PhoneSkillScriptReplay.Runtime { calls++; throw failure }) {
            outcome, relearn -> records += outcome to relearn
        }
        try {
            replay.replay(script(), mapOf("query" to "value"), true)
            fail("Expected runtime failure")
        } catch (actual: IllegalStateException) { assertSame(failure, actual) }
        assertEquals(1, calls)
        assertEquals(listOf("void" to false), records)
    }
}
