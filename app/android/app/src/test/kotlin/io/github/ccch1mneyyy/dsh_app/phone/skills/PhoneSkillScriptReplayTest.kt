package io.github.ccch1mneyyy.dsh_app.phone.skills

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneSkillScriptReplayTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root get() = File(tmp.root, "rootfs")
    private val privateDir get() = File(tmp.root, "native")
    private val home get() = File(root, "root/.dsh")
    private var now = 1000L
    private var names = 0
    private val from = PhoneSkillOrigin("replay-test", 1)
    private val document = PhoneSkillDocument("phone-search", "Search", "Search products", "When searching",
        listOf("example.shop"), PhoneSkillDocument.englishHeadings.mapValues { "Search products." }, true)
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
    private val values = mapOf("query" to "PRIVATE_SEARCH")

    private fun store(): PhoneSkillStore {
        home.mkdirs()
        return PhoneSkillStore(root, privateDir, { it }, { it }) { now++ }
    }

    private fun install(store: PhoneSkillStore, value: Map<String, Any?>? = script().toMap()): PhoneSkillSaved {
        val doc = document.copy(name = "phone-search-" + ('a' + names++))
        return store.accept(store.putDraft(doc, from, script = value).id)
    }

    private fun record(name: String) = File(privateDir, "records/$name.json")
    private fun status(name: String) = store().get(name).status
    private fun blockStateMirror(name: String): File {
        val mirror = File(home, "skills/$name/.state.json")
        assertTrue(mirror.delete())
        assertTrue(mirror.mkdir())
        File(mirror, "obstacle").writeText("Prevent atomic publication.")
        return mirror
    }

    private class FakeRuntime(var result: PhoneSkillScriptReplay.RunResult) : PhoneSkillScriptReplay.Runtime {
        var calls = 0
        var reads = 0
        var clockMs = 0L
        var plan: Map<String, Any?>? = null
        var afterActions: () -> Unit = {}
        override fun run(plan: Map<String, Any?>): PhoneSkillScriptReplay.RunResult {
            calls++
            this.plan = plan
            // Test-owned schedule: one observation after each visited step, no wall clock.
            val stop = result as? PhoneSkillScriptReplay.RunResult.Stopped
            val visited = stop?.let { it.stoppedIndex + 1 } ?: (plan.getValue("steps") as List<*>).size
            repeat(visited) { reads++; clockMs += 10L }
            afterActions()
            return result
        }
    }

    @Test fun completePlanIsBoundDispatchedOnceAndPromotedOnDisk() {
        val s = store()
        val script = script()
        val saved = install(s, script.toMap())
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("Results"))
        val result = PhoneSkillScriptReplay(s, runtime)
            .replay(saved.document.name, values, listOf(original)) as PhoneSkillScriptReplay.Reply.Finished

        assertEquals(1, runtime.calls)
        assertEquals(3, runtime.reads)
        assertEquals(30L, runtime.clockMs)
        val steps = runtime.plan!!.getValue("steps") as List<*>
        assertEquals("PRIVATE_SEARCH", (steps[2] as Map<*, *>)["text"])
        assertEquals(script.steps, result.completed)
        assertNull(result.failed)
        assertTrue(result.remaining.isEmpty())
        assertFalse(result.completed.toString().contains("PRIVATE_SEARCH"))
        assertFalse(record(saved.document.name).readText().contains("PRIVATE_SEARCH"))
        val persisted = status(saved.document.name)
        assertEquals("active", persisted.state)
        assertEquals(1L, persisted.uses)
        assertEquals(listOf("ok"), persisted.recent)
        assertTrue(persisted.proven)
        assertFalse(result.accountingUncertain)
    }

    @Test fun secondStepDeviationHandsBackVerifiedPrefixFailureRemainderAndScreen() {
        val s = store()
        val script = script()
        val saved = install(s, script.toMap())
        val stepResults = listOf(mapOf("resolved" to mapOf("app" to "example.shop"), "act_ms" to 1),
            mapOf("resolved" to search, "act_ms" to 0, "waited_for" to "timeout"))
        val candidates = listOf(mapOf("text" to "Search", "index" to 0), mapOf("text" to "Search", "index" to 1))
        val stopped = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.AMBIGUOUS, 1,
            "Two Search inputs", stepResults, candidates)
        val runtime = FakeRuntime(stopped)
        val result = PhoneSkillScriptReplay(s, runtime).replay(saved.document.name, values, listOf(original)) as
            PhoneSkillScriptReplay.Reply.Finished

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
        assertEquals(listOf("miss"), status(saved.document.name).recent)
    }

    @Test fun missingParametersAndSuspensionNeverStartOrScore() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("unused"))
        val replay = PhoneSkillScriptReplay(s, runtime)
        val before = record(name).readText()
        val missing = replay.replay(name, emptyMap()) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.MISSING_PARAMETERS, missing.reason)
        assertEquals(listOf("query"), missing.missing)
        assertEquals(before, record(name).readText())
        s.setEnabled(name, false)
        val suspended = record(name).readText()
        val disabled = replay.replay(name, values) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.SUSPENDED, disabled.reason)
        assertEquals(suspended, record(name).readText())
        assertEquals(0, runtime.calls)
        assertEquals(0, runtime.reads)
        assertEquals(0L, runtime.clockMs)
    }

    @Test fun unexpectedParametersAreRejectedWithoutDispatchOrScoring() {
        val s = store()
        val saved = install(s)
        val before = record(saved.document.name).readText()
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("unused"))
        val result = PhoneSkillScriptReplay(s, runtime)
            .replay(saved.document.name, values + ("extra" to "PRIVATE_EXTRA")) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.INVALID_PARAMETERS, result.reason)
        assertEquals(0, runtime.calls)
        assertFalse(result.toString().contains("PRIVATE_EXTRA"))
        assertEquals(before, record(saved.document.name).readText())
    }

    @Test fun changedVersionOrSignatureDoesNotBlockAndDeviationPersistsRelearning() {
        val s = store()
        for (current in listOf(updated, reinstalled)) {
            val saved = install(s)
            val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("Results"))
            val replay = PhoneSkillScriptReplay(s, runtime)
            val done = replay.replay(saved.document.name, values, listOf(current)) as PhoneSkillScriptReplay.Reply.Finished
            assertFalse(done.needsRelearn)
            assertFalse(status(saved.document.name).needsRelearn)
            runtime.result = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.NOT_FOUND, 1, "Changed layout")
            val stopped = replay.replay(saved.document.name, values, listOf(current)) as PhoneSkillScriptReplay.Reply.Finished
            assertTrue(stopped.needsRelearn)
            val persisted = status(saved.document.name)
            assertTrue(persisted.needsRelearn)
            assertEquals(listOf("ok", "miss"), persisted.recent)
            assertEquals(2L, persisted.uses)
            assertEquals(2, runtime.calls)
        }
    }

    @Test fun cancellationDenialAndSensitivePagesReturnWithoutRetryOrFailureScore() {
        val s = store()
        for (stop in listOf(PhoneSkillScriptReplay.Stop.STOPPED, PhoneSkillScriptReplay.Stop.DENIED,
            PhoneSkillScriptReplay.Stop.SENSITIVE, PhoneSkillScriptReplay.Stop.TIMEOUT)) {
            val saved = install(s)
            val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Stopped(stop, 1, "Hand back"))
            val result = PhoneSkillScriptReplay(s, runtime).replay(saved.document.name, values, listOf(updated)) as
                PhoneSkillScriptReplay.Reply.Finished
            assertEquals(1, runtime.calls)
            assertFalse(result.needsRelearn)
            assertEquals(1, result.completed.size)
            assertEquals(1, result.remaining.size)
            val persisted = status(saved.document.name)
            assertEquals(listOf("void"), persisted.recent)
            assertTrue(persisted.scored.isEmpty())
            assertFalse(persisted.needsRelearn)
        }
    }

    @Test fun skippedOptionalStepKeepsRuntimeEvidence() {
        val s = store()
        val saved = install(s, script(optional = true).toMap())
        val skipped = mapOf<String, Any?>("resolved" to mapOf("text" to "Later"), "skipped" to true,
            "act_ms" to 0, "wait_ms" to 0)
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("Results", listOf(skipped)))
        val result = PhoneSkillScriptReplay(s, runtime).replay(saved.document.name, values) as PhoneSkillScriptReplay.Reply.Finished
        assertEquals(1, runtime.calls)
        assertEquals(4, result.completed.size)
        assertEquals(listOf(skipped), result.result.steps)
        assertEquals(listOf("ok"), status(saved.document.name).recent)
    }

    @Test fun interruptedAccountingKeepsTheStoppedScreenAndDoesNotDoubleCountAfterRecovery() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val stopped = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.EXPECT_FAILED, 1, "Actual page")
        val runtime = FakeRuntime(stopped)
        lateinit var blocked: File
        runtime.afterActions = { blocked = blockStateMirror(name) }
        val reply = PhoneSkillScriptReplay(s, runtime).replay(name, values) as PhoneSkillScriptReplay.Reply.Finished
        assertSame(stopped, reply.result)
        assertTrue(reply.accountingUncertain)
        assertEquals(1, runtime.calls)
        assertEquals(1, reply.completed.size)
        assertEquals(1, reply.remaining.size)
        assertTrue(File(privateDir, "records/$name.pending").isFile)
        assertTrue(blocked.deleteRecursively())
        val recovered = status(name)
        assertEquals(1L, recovered.uses)
        assertEquals(listOf("miss"), recovered.recent)
        assertEquals(recovered, status(name))
        assertEquals(1, runtime.calls)
    }

    @Test fun runtimeExceptionRecordsUncertaintyOnceAndPropagatesWithoutRetry() {
        val s = store()
        val saved = install(s)
        var calls = 0
        val failure = IllegalStateException("Runtime failed after dispatch")
        val replay = PhoneSkillScriptReplay(s, PhoneSkillScriptReplay.Runtime { calls++; throw failure })
        try {
            replay.replay(saved.document.name, values)
            fail("Expected runtime failure")
        } catch (actual: IllegalStateException) { assertSame(failure, actual) }
        assertEquals(1, calls)
        val persisted = status(saved.document.name)
        assertEquals(1L, persisted.uses)
        assertEquals(listOf("void"), persisted.recent)
        assertTrue(persisted.scored.isEmpty())
    }

    @Test fun twoMissesSuspendFurtherReplayWhileVoidDoesNotAddAFailure() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.NOT_FOUND, 1, "Missing"))
        val replay = PhoneSkillScriptReplay(s, runtime)
        replay.replay(name, values)
        for (stop in listOf(PhoneSkillScriptReplay.Stop.DENIED, PhoneSkillScriptReplay.Stop.TIMEOUT)) {
            runtime.result = PhoneSkillScriptReplay.RunResult.Stopped(stop, 1, "No verdict")
            replay.replay(name, values)
        }
        assertEquals(listOf("miss"), status(name).scored)
        assertEquals("trial", status(name).state)
        runtime.result = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.EXPECT_FAILED, 1, "Deviation")
        replay.replay(name, values)
        val suspended = status(name)
        assertEquals("suspended", suspended.state)
        assertEquals("misses", suspended.suspensionReason)
        assertEquals(listOf("miss", "miss"), suspended.scored)
        assertEquals(4L, suspended.uses)
        val before = record(name).readText()
        val blocked = replay.replay(name, values) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.SUSPENDED, blocked.reason)
        assertEquals(4, runtime.calls)
        assertEquals(before, record(name).readText())
    }

    @Test fun aNewScriptDuringExecutionCannotReceiveTheOldResultOrRelearnFlag() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val stopped = PhoneSkillScriptReplay.RunResult.Stopped(PhoneSkillScriptReplay.Stop.NOT_FOUND, 1, "Original run screen")
        val runtime = FakeRuntime(stopped)
        runtime.afterActions = {
            s.accept(s.putDraft(saved.document, from, saved.targetSnapshot(), script = script().toMap() + ("revision" to 2)).id)
        }
        val reply = PhoneSkillScriptReplay(s, runtime).replay(name, values, listOf(updated)) as PhoneSkillScriptReplay.Reply.Finished
        assertSame(stopped, reply.result)
        assertTrue(reply.needsRelearn)
        assertTrue(reply.accountingUncertain)
        assertEquals(1, runtime.calls)
        val replacement = store().get(name)
        assertEquals(2L, replacement.script!!["revision"])
        assertNotEquals(saved.readFingerprint, replacement.readFingerprint)
        assertEquals(0L, replacement.status.uses)
        assertTrue(replacement.status.recent.isEmpty())
        assertFalse(replacement.status.needsRelearn)
    }

    @Test fun editedInstructionsDuringExecutionDoNotReceiveTheOldResult() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val done = PhoneSkillScriptReplay.RunResult.Done("Actual completed page")
        val runtime = FakeRuntime(done)
        runtime.afterActions = { s.save(name, sections = saved.document.sections + ("steps" to "Follow the revised instructions.")) }
        val replay = PhoneSkillScriptReplay(s, runtime)
        val reply = replay.replay(name, values) as PhoneSkillScriptReplay.Reply.Finished
        assertSame(done, reply.result)
        assertTrue(reply.accountingUncertain)
        val edited = store().get(name)
        assertNull(edited.script)
        assertNotEquals(saved.readFingerprint, edited.readFingerprint)
        assertEquals(0L, edited.status.uses)
        assertTrue(edited.status.recent.isEmpty())
        val fallback = replay.replay(name, values) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.NO_SCRIPT, fallback.reason)
        assertEquals(edited.body, fallback.fallbackBody)
        assertEquals(1, runtime.calls)
    }

    @Test fun disablingDuringExecutionKeepsTheExistingSuspension() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val done = PhoneSkillScriptReplay.RunResult.Done("Completed before handoff")
        val runtime = FakeRuntime(done)
        runtime.afterActions = { s.setEnabled(name, false) }
        val replay = PhoneSkillScriptReplay(s, runtime)
        val reply = replay.replay(name, values) as PhoneSkillScriptReplay.Reply.Finished
        assertSame(done, reply.result)
        assertFalse(reply.accountingUncertain)
        val disabled = status(name)
        assertEquals("suspended", disabled.state)
        assertEquals("manual", disabled.suspensionReason)
        assertEquals(0L, disabled.uses)
        val next = replay.replay(name, values) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.SUSPENDED, next.reason)
        assertEquals(1, runtime.calls)
    }

    @Test fun legacySkillsReturnInstructionsWithoutRunningAndSuspensionTakesPrecedence() {
        val s = store()
        val saved = install(s, null)
        val name = saved.document.name
        val before = record(name).readText()
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("unused"))
        val replay = PhoneSkillScriptReplay(s, runtime)
        val fallback = replay.replay(name, emptyMap()) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.NO_SCRIPT, fallback.reason)
        assertEquals(saved.body, fallback.fallbackBody)
        assertEquals(before, record(name).readText())
        s.setEnabled(name, false)
        val disabled = replay.replay(name, emptyMap()) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.SUSPENDED, disabled.reason)
        assertNull(disabled.fallbackBody)
        assertEquals(0, runtime.calls)
        assertEquals(0L, status(name).uses)
    }

    @Test fun invalidStoredScriptsAreRejectedAtTheBoundaryWithoutRunningOrScoring() {
        val s = store()
        val saved = install(s, script().toMap() + ("version" to 2))
        val before = record(saved.document.name).readText()
        val runtime = FakeRuntime(PhoneSkillScriptReplay.RunResult.Done("unused"))
        val result = PhoneSkillScriptReplay(s, runtime).replay(saved.document.name, values) as PhoneSkillScriptReplay.Reply.NotStarted
        assertEquals(PhoneSkillScriptReplay.NotStartedReason.INVALID_SCRIPT, result.reason)
        assertNull(result.fallbackBody)
        assertEquals(0, runtime.calls)
        assertEquals(before, record(saved.document.name).readText())
    }

    @Test fun runtimeFailureKeepsItsIdentityWhenAccountingAlsoFails() {
        val s = store()
        val saved = install(s)
        val name = saved.document.name
        val failure = IOException("Dispatched action has an unknown result")
        var calls = 0
        lateinit var blocked: File
        val replay = PhoneSkillScriptReplay(s, PhoneSkillScriptReplay.Runtime {
            calls++
            blocked = blockStateMirror(name)
            throw failure
        })
        try {
            replay.replay(name, values)
            fail("Expected the original runtime failure")
        } catch (actual: IOException) {
            assertSame(failure, actual)
            assertEquals(1, actual.suppressed.size)
        }
        assertEquals(1, calls)
        assertTrue(blocked.deleteRecursively())
        val recovered = status(name)
        assertEquals(1L, recovered.uses)
        assertEquals(listOf("void"), recovered.recent)
        assertTrue(recovered.scored.isEmpty())
    }
}
