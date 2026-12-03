package io.github.ccch1mneyyy.dsh_app.phone.benchmark

import io.github.ccch1mneyyy.dsh_app.phone.*
import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import io.github.ccch1mneyyy.dsh_app.phone.runtime.PlanOutcome
import org.junit.Assert.*
import org.junit.Test

/** Real Core confirmations and literal dispatch, using the existing device clock and driver seam. */
class PhoneTargetAdmissionBenchmarkTest {
    private fun frame(text: String, id: String) = DeviceFrame(listOf(UiWindow(1, WindowKind.APP,
        DeviceFrame.PACKAGE, null, DeviceFrame.DISPLAY, UiNode(bounds = DeviceFrame.DISPLAY, children = listOf(
            UiNode(ref = 1, className = "android.widget.Button", text = text, clickable = true,
                viewId = id, bounds = Box(20, 40, 120, 80)))))))
    private val literal = mapOf("steps" to listOf(mapOf("do" to "tap", "on" to mapOf("role" to "button"))))

    @Test fun aNewSensitiveTargetUsesItsOwnConfirmationAndCapturesAgainAfterWaiting() {
        val original = frame("Continue", "original")
        val sensitive = frame("删除", "delete")
        val final = frame("Continue later", "final")
        val scenario = BenchmarkScenario("literal-new-confirmation", original,
            listOf(DeviceTransition("tap", "final", final, readyMs = 0, eventsMs = listOf(0), dispatchMs = 0)), emptyList(),
            confirmationDelays = listOf(0, 25), confirmationDecisions = listOf(Decision.ALLOW_APP_FOR_TASK, Decision.ALLOW_ONCE))
        PhoneBenchmarkFixture(scenario, BenchmarkWaitPolicy.RUNTIME).use { fixture ->
            assertFalse(fixture.core.call("screen", mapOf("image" to false)).isError)
            fixture.clock.schedule(11, accessibility = false) { fixture.driver.afterUser(sensitive) }
            fixture.clock.schedule(20, accessibility = false) { fixture.driver.afterUser(final) }
            val output = fixture.core.call("run", literal)
            assertFalse(output.text, output.isError)
            assertEquals("final", fixture.driver.dispatchedTargets.single().viewId)
            assertEquals("final", output.nativePlanResult!!.steps.single().resolved!!.viewId)
            val measured = fixture.finish(2, output.text.length.toLong())
            assertEquals(2, measured.confirmations)
            assertEquals(1, measured.dispatches)
            assertTrue(measured.confirmationRequests.last().sentence.contains("删除"))
            assertEquals(25L, measured.userWaitMs)
        }
    }

    @Test fun aDifferentSensitiveReasonCannotBorrowTheEarlierOnceConfirmation() {
        val original = frame("删除", "delete")
        val current = frame("发送", "send")
        val scenario = BenchmarkScenario("literal-different-sensitive-reason", original,
            listOf(DeviceTransition("tap", "send", current, readyMs = 0, eventsMs = listOf(0), dispatchMs = 0)), emptyList(),
            confirmationDecisions = listOf(Decision.ALLOW_ONCE, Decision.ALLOW_ONCE))
        PhoneBenchmarkFixture(scenario, BenchmarkWaitPolicy.RUNTIME).use { fixture ->
            assertFalse(fixture.core.call("screen", mapOf("image" to false)).isError)
            fixture.clock.schedule(11, accessibility = false) { fixture.driver.afterUser(current) }
            val output = fixture.core.call("run", literal)
            assertFalse(output.text, output.isError)
            assertEquals("send", fixture.driver.dispatchedTargets.single().viewId)
            assertEquals("send", output.nativePlanResult!!.steps.single().resolved!!.viewId)
            assertEquals(true, output.nativePlanResult!!.steps.single().targetSensitive)
            val trace = fixture.core.skillTrace.snapshot(checkNotNull(fixture.tasks.activeOwner()))!!
            assertEquals(io.github.ccch1mneyyy.dsh_app.phone.skills.PhoneTaskTrace.Anchor.SEND, trace.steps.single().anchor)
            val measured = fixture.finish(2, output.text.length.toLong())
            assertEquals(2, measured.confirmations)
            assertTrue(measured.confirmationRequests.first().sentence.contains("删除"))
            assertTrue(measured.confirmationRequests.last().sentence.contains("发送"))
        }
    }

    @Test fun refusingTheActualTargetDoesNotDispatchOrClaimPartialEffects() {
        val original = frame("Continue", "original")
        val current = frame("删除", "delete")
        val scenario = BenchmarkScenario("literal-confirmation-denied", original, emptyList(), emptyList(),
            confirmationDecisions = listOf(Decision.ALLOW_APP_FOR_TASK, Decision.DENY))
        PhoneBenchmarkFixture(scenario, BenchmarkWaitPolicy.RUNTIME).use { fixture ->
            assertFalse(fixture.core.call("screen", mapOf("image" to false)).isError)
            fixture.clock.schedule(11, accessibility = false) { fixture.driver.afterUser(current) }
            val output = fixture.core.call("run", literal)
            assertTrue(output.text, output.isError)
            assertEquals(PlanOutcome.DENIED, output.nativePlanResult!!.outcome)
            assertEquals(0, fixture.driver.actions)
            assertTrue(fixture.driver.dispatchedTargets.isEmpty())
            assertFalse(output.text, output.text.contains("可能已有部分效果"))
            assertTrue(output.text, output.text.contains("删除"))
            assertEquals(2, fixture.finish(2, output.text.length.toLong()).confirmations)
        }
    }
    @Test fun aReplacementDiagnosticDoesNotPublishANewLabelAfterReadPermissionChanges() {
        val privateLabel = "PRIVATE_NEW_LABEL"
        val outputs = listOf(1L, 6L).map { changeAfterMs ->
            // The two captures are the Core target lookup and the final driver dispatch lookup.
            val scenario = BenchmarkScenario("replacement-read-revoked", frame("Continue", "original"), emptyList(), emptyList())
            PhoneBenchmarkFixture(scenario, BenchmarkWaitPolicy.RUNTIME).use { fixture ->
                var policy = PhonePolicies(autoDismissEnabled = false)
                val env = object : PhoneEnv by fixture.env { override fun policies() = policy }
                val core = PhoneCore(env, fixture.tasks, ActionLog(clock = { fixture.clock.now }), fixture.worker)
                assertFalse(core.call("screen", mapOf("image" to false)).isError)
                fixture.clock.schedule(changeAfterMs, accessibility = false) {
                    fixture.driver.afterUser(frame(privateLabel, "replacement"))
                    policy = policy.copy(denyPackages = listOf(DeviceFrame.PACKAGE))
                }
                val output = core.call("tap", mapOf("screen" to "s1", "id" to 1))
                assertTrue(output.text, output.isError)
                assertEquals(output.text, 1, fixture.driver.targetChangeRefusals)
                assertEquals(0, fixture.driver.actions)
                assertTrue(fixture.driver.dispatchedTargets.isEmpty())
                output.text
            }
        }
        assertTrue(outputs.joinToString("\n"), outputs.none { privateLabel in it })
    }

}
