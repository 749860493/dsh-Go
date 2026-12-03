package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.PhoneAction
import io.github.ccch1mneyyy.dsh_app.phone.PhoneAppIdentity
import io.github.ccch1mneyyy.dsh_app.phone.ScreenSnapshot
import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import io.github.ccch1mneyyy.dsh_app.phone.background.*
import io.github.ccch1mneyyy.dsh_app.phone.runtime.*
import org.junit.Assert.*
import org.junit.Test

class PhoneSkillPostconditionsTest {
    private val pkg = "example.observed"
    private val bounds = Box(0, 0, 500, 2000)
    private val field = PlanSelector.Literal(viewId = "$pkg:id/query", role = "input")
    private val count = PlanSelector.Literal(viewId = "$pkg:id/count")
    private fun text(label: String) = UiNode(text = label, bounds = Box(20, 40, 400, 100))
    private fun count(label: String, top: Int = 40) = UiNode(text = label, viewId = count.viewId,
        bounds = Box(20, top, 400, top + 60))
    private fun input(value: String) = UiNode(className = "android.widget.EditText", text = value,
        hint = "Query", editable = true, focused = true, viewId = field.viewId,
        bounds = Box(20, 140, 400, 200))
    private fun frame(id: String, vararg nodes: UiNode, complete: Boolean = true,
                      charBudget: Int = 3000): RuntimeFrame {
        val windows = listOf(UiWindow(1, WindowKind.APP, pkg, null, bounds,
            UiNode(bounds = bounds, children = nodes.toList())))
        val formatted = ScreenFormat.format(ScreenInput(id, "Observed", pkg, 500, 2000, false, windows,
            charBudget = charBudget))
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

    @Test fun aNewUniqueNativeIdCanDescribeAResultWhoseLabelChangesWithTheInput() {
        val before = frame("s1", text("Start"))
        val after = frame("s2", count("12 results"))
        val replay = frame("s3", count("3 results"))
        val expected = PlanCondition.Exists(count)
        for (next in listOf(null, count)) {
            val facts = PhoneSkillPostconditions.observe(PlanAction.Tap(PlanSelector.Literal(text = "Start")),
                null, next, before, after)
            assertEquals(expected, facts.first())
            assertEquals(ConditionCheck.Pending, RuntimeConditions.check(expected, before, null))
            assertEquals(ConditionCheck.Met, RuntimeConditions.check(expected, after, before))
            assertEquals(ConditionCheck.Met, RuntimeConditions.check(expected, replay, before))
            assertEquals(PlanCondition.Changed, facts.last())
        }
    }

    @Test fun anExistingResultIdKeepsTheObservedLabelChange() {
        val before = frame("s1", count("12 results"))
        val after = frame("s2", count("3 results"))
        for (next in listOf(null, count)) {
            val facts = PhoneSkillPostconditions.observe(PlanAction.Tap(PlanSelector.Literal(text = "Start")),
                null, next, before, after)
            assertFalse(PlanCondition.Exists(count) in facts)
            val changedLabel = facts.first() as PlanCondition.Exists
            assertEquals("3 results", (changedLabel.selector as PlanSelector.Literal).text)
            assertEquals(ConditionCheck.Pending, RuntimeConditions.check(changedLabel, before, null))
            assertEquals(ConditionCheck.Met, RuntimeConditions.check(changedLabel, after, before))
        }
    }

    @Test fun repeatedResultIdsKeepTheirLabelsAndOrdinals() {
        val before = frame("s1", text("Start"))
        val after = frame("s2", count("12 results"), count("12 results", 140))
        assertTrue(PhoneSelector.resolve(count, after.formatted) is SelectorResolution.Ambiguous)
        for (next in listOf(null, count.copy(index = 0))) {
            val facts = PhoneSkillPostconditions.observe(PlanAction.Tap(PlanSelector.Literal(text = "Start")),
                null, next, before, after)
            assertFalse(PlanCondition.Exists(count) in facts)
            val results = facts.filterIsInstance<PlanCondition.Exists>().map { it.selector as PlanSelector.Literal }
            assertEquals(listOf(0, 1), results.map { it.index })
            assertTrue(results.all { it.text == "12 results" && it.viewId == count.viewId })
        }
    }

    @Test fun incompleteOrHiddenObservationsCannotProveANewUniqueId() {
        val before = frame("s1", text("Start"))
        val after = frame("s2", count("12 results"))
        val partialBefore = before.copy(complete = false)
        val hiddenBefore = frame("s1", text("Start"), *Array(20) { text("Detail $it " + "x".repeat(40)) },
            charBudget = 300)
        val partialAfter = after.copy(complete = false)
        val hiddenAfter = frame("s2", count("12 results"), *Array(20) { text("Detail $it " + "x".repeat(40)) },
            charBudget = 300)
        assertTrue(hiddenBefore.formatted.hidden > 0)
        assertTrue(hiddenAfter.formatted.hidden > 0)
        assertTrue(PhoneSelector.resolve(count, hiddenAfter.formatted) is SelectorResolution.Found)
        for ((baseline, current) in listOf(null to after, partialBefore to after, hiddenBefore to after,
            before to partialAfter, before to hiddenAfter)) {
            for (next in listOf(null, count)) {
                val facts = PhoneSkillPostconditions.observe(PlanAction.Tap(PlanSelector.Literal(text = "Start")),
                    null, next, baseline, current)
                assertFalse(PlanCondition.Exists(count) in facts)
                if (baseline === before) assertTrue(facts.any { it is PlanCondition.Exists })
            }
        }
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

    @Test fun backgroundAttachmentMetadataCannotInventAChangeOfAnUnchangedTree() {
        val identity = PhoneAppIdentity(pkg, 10123)
        fun background(portrait: Boolean?, label: String = "Result") = BackgroundRuntime.frame(
            ScreenSnapshot("b0", "", "Observed", pkg, readPackages = setOf(pkg)),
            (0 until 5).map { index -> BackgroundRuntime.Fact(
                Element(index + 1, "文本", if (index == 0) label else "Detail $index", Region.MIDDLE,
                    packageName = pkg, viewId = "$pkg:id/item$index", bounds = ElementBounds(0, index * 100, 400, index * 100 + 80)),
                false, false, false) }, true, 0, portrait, null)
        val payload = mapOf<String, Any?>(Proto.DISPATCH_OBSERVATION_VERSION to 1,
            Proto.TARGET_IDENTITY_VERSION to 1, Proto.PKG to pkg, Proto.TARGET_UID to identity.uid,
            Proto.TREE_COMPLETE to true, Proto.POOR to false, Proto.ELEMENT_OVERFLOW to 0, Proto.COUNT to 5,
            Proto.DISPATCH_HAS_SECRETS to false, Proto.DISPATCH_READ_PACKAGES to arrayOf(pkg),
            Proto.A_ROLE to Array(5) { "文本" }, Proto.A_LABEL to Array(5) { if (it == 0) "Result" else "Detail $it" },
            Proto.A_STATES to Array(5) { "" }, Proto.A_VIEW_ID to Array(5) { "$pkg:id/item$it" },
            Proto.A_INPUT_LABEL to arrayOfNulls<String>(5), Proto.A_FLAGS to IntArray(5),
            Proto.A_REGION to IntArray(5) { 1 }, Proto.A_INDENT to IntArray(5), Proto.A_BOUNDS to IntArray(20))
        for (portrait in listOf(true, false)) {
            for (metadata in listOf(payload, payload + (Proto.PORTRAIT to portrait))) {
                var before: RuntimeFrame? = null
                BackgroundDispatchObservation.accept(RuntimeWait({ 1000 }, onDispatchObservation = { before = it }),
                    identity, true, { metadata }, { value, key -> value[key] },
                    { background(it[Proto.PORTRAIT] as? Boolean) })
                assertNotNull(before)
                val after = background(portrait)
                val action = PlanAction.Tap(PlanSelector.Literal(viewId = "$pkg:id/item0"))
                assertTrue(PhoneSkillPostconditions.observe(action, null, null, before, after).isEmpty())
                val changedLabel = PhoneSkillPostconditions.observe(action, null, null, before,
                    background(portrait, "Updated"))
                assertTrue(changedLabel.first() is PlanCondition.Exists)
            }
        }
        assertTrue(PlanCondition.Changed in PhoneSkillPostconditions.observe(PlanAction.Key(PhoneAction.GlobalKey.BACK),
            null, null, background(true), background(false)))
    }
}
