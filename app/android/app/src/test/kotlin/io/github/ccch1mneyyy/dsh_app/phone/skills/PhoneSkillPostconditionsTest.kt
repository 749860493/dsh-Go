package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.PhoneAction
import io.github.ccch1mneyyy.dsh_app.phone.ScreenSnapshot
import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import io.github.ccch1mneyyy.dsh_app.phone.runtime.*
import org.junit.Assert.*
import org.junit.Test

class PhoneSkillPostconditionsTest {
    private val pkg = "example.observed"
    private val bounds = Box(0, 0, 500, 2000)
    private val field = PlanSelector.Literal(viewId = "$pkg:id/query", role = "input")
    private fun text(label: String) = UiNode(text = label, bounds = Box(20, 40, 400, 100))
    private fun input(value: String) = UiNode(className = "android.widget.EditText", text = value,
        hint = "Query", editable = true, focused = true, viewId = field.viewId,
        bounds = Box(20, 140, 400, 200))
    private fun frame(id: String, vararg nodes: UiNode, complete: Boolean = true): RuntimeFrame {
        val windows = listOf(UiWindow(1, WindowKind.APP, pkg, null, bounds,
            UiNode(bounds = bounds, children = nodes.toList())))
        val formatted = ScreenFormat.format(ScreenInput(id, "Observed", pkg, 500, 2000, false, windows))
        return RuntimeFrame(ScreenSnapshot(id, formatted.text, "Observed", pkg), formatted,
            ScreenFormat.observationKeys(windows), complete)
    }

    @Test fun scrollingLearnsTheObservedPageInsteadOfTheUnchangedPackage() {
        val before = frame("s1", text("List page 1"))
        val after = frame("s2", text("List page 2"))
        val facts = PhoneSkillPostconditions.observe(PlanAction.Scroll(PhoneAction.Direction.DOWN),
            null, null, before, after)
        val concrete = facts.first()
        assertTrue(concrete is PlanCondition.Exists)
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(concrete, before, null))
        assertEquals(ConditionCheck.Met, RuntimeConditions.check(concrete, after, before))
        assertEquals(PlanCondition.Changed, facts.last())
    }

    @Test fun inputEqualityUsesTheObservedValueAndDoesNotTreatSubmissionEchoAsAResult() {
        val before = frame("s1", input(""))
        val after = frame("s2", input("new value"))
        val action = PlanAction.Type("new value", field)
        assertEquals(PlanCondition.TextEquals(field, "new value"),
            PhoneSkillPostconditions.observe(action, field, null, before, after).first())
        assertFalse(PhoneSkillPostconditions.observe(action.copy(text = "not observed"), field,
            null, before, after).any { it is PlanCondition.TextEquals })
        assertFalse(PhoneSkillPostconditions.observe(action.copy(submit = true), field,
            null, before, after).any { it is PlanCondition.TextEquals })
    }

    @Test fun nextTargetMustExistInThisStepsReturnFrameAndNotOnlyInALaterRequest() {
        val before = frame("s1", text("Start"))
        val after = frame("s2", text("Ready"))
        val future = PlanSelector.Literal(text = "Future page")
        val facts = PhoneSkillPostconditions.observe(PlanAction.Tap(PlanSelector.Literal(text = "Start")),
            null, future, before, after)
        assertFalse(facts.any { it == PlanCondition.Exists(future) })
        assertTrue(facts.all { RuntimeConditions.check(it, after, before) == ConditionCheck.Met })
    }

    @Test fun anAlreadyVisibleNextTargetCannotStandInForAnActionChangingThePage() {
        val before = frame("s1", text("Next"))
        val after = frame("s2", text("Next"))
        val target = PlanSelector.Literal(text = "Next")
        val facts = PhoneSkillPostconditions.observe(PlanAction.Tap(target), target, target, before, after)
        assertTrue(facts.isEmpty())
    }

    @Test fun missingOrIncompleteBaselineCannotInventAppearanceOrChange() {
        val before = frame("s1", text("Start"), complete = false)
        val after = frame("s2", text("Ready"))
        val action = PlanAction.Tap(PlanSelector.Literal(text = "Start"))
        for (baseline in listOf(null, before))
            assertTrue(PhoneSkillPostconditions.observe(action, null, null, baseline, after).isEmpty())
        assertTrue(PhoneSkillPostconditions.observe(action, null, null, after, null).isEmpty())
    }

    @Test fun preparationClearsRawCandidatesFromBothSuccessfulAndRejectedReceipts() {
        val plan = PhonePlanParser.parse(mapOf("steps" to listOf(mapOf("do" to "read"))))
        val facts = listOf(PlanCondition.Exists(PlanSelector.Literal(text = "Observed result")))
        for (outcome in listOf(PlanOutcome.DONE, PlanOutcome.STOPPED)) {
            val result = PhonePlanResult(outcome, steps = listOf(PlanStepResult(1, "read", packageAfter = pkg,
                observedPostconditions = facts)))
            val prepared = PhoneSkillScriptCompiler.prepareRun(plan, result)
            assertTrue(prepared.record.result.steps.single().observedPostconditions.isEmpty())
            assertFalse(result.toJson().toString().contains("Observed result"))
        }
    }

    @Test fun protectedOrSecretPostframesCannotSupplyLearnedConditions() {
        val before = frame("s1", text("Start"))
        val after = frame("s2", text("Observed result"))
        for (blocked in listOf(after.copy(snapshot = after.snapshot.copy(secure = true)),
            after.copy(hasSecretFields = true))) {
            assertTrue(PhoneSkillPostconditions.observe(PlanAction.Tap(PlanSelector.Literal(text = "Start")),
                null, null, before, blocked).isEmpty())
        }
    }
}
