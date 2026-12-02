package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.PhoneAction
import io.github.ccch1mneyyy.dsh_app.phone.PhoneScreen
import io.github.ccch1mneyyy.dsh_app.phone.PhoneTasks
import io.github.ccch1mneyyy.dsh_app.phone.runtime.*
import org.junit.Assert.*
import org.junit.Test

/** Typed receipt fixtures for the compiler/retention boundary; Core execution is in PhoneSkillCoreTest. */
class PhoneSkillTerminalRepairTest {
    private val pkg = "example.app"
    private val target = PlanSelector.Literal(viewId = "example:id/next")
    private fun step() = mapOf("do" to "tap", "on" to mapOf("view_id" to "example:id/next"),
        "expect" to mapOf("app" to pkg))
    private fun script(steps: List<Map<String, Any?>> = listOf(step()), revision: Int = 1) = PhoneSkillScript.parse(mapOf(
        "version" to 1, "revision" to revision, "parameters" to emptyList<Any>(), "apps" to emptyList<Any>(), "steps" to steps))

    @Test fun aPrefixRequiresActualPostconditionsEquivalentToTheStoredPlan() {
        val original = script(listOf(step(), step()))
        val plan = original.bind(emptyMap())
        val miss = PhonePlanResult(PlanOutcome.NOT_FOUND, 2, steps = listOf(
            PlanStepResult(1, "tap", target, packageAfter = pkg, satisfiedExpect = PlanCondition.App(pkg)),
            PlanStepResult(2, "tap")))
        val prefix = checkNotNull(PhoneSkillScriptCompiler.prepareRepairPrefix(original, plan, miss))
        assertEquals(plan.steps.take(1), prefix.single().record.script!!.bind(emptyMap()).steps)
        assertEquals(PlanOutcome.NOT_FOUND, miss.outcome)
        assertEquals(2, miss.steps.size)
        assertNull(PhoneSkillScriptCompiler.prepareRepairPrefix(original, plan,
            miss.copy(steps = listOf(miss.steps.first().copy(satisfiedExpect = null), miss.steps.last()))))
        val noPostcondition = script(listOf(step() - "expect", step()))
        assertNull(PhoneSkillScriptCompiler.prepareRepairPrefix(noPostcondition, noPostcondition.bind(emptyMap()), miss))
        val overflow = script(revision = Int.MAX_VALUE)
        assertNull(PhoneSkillScriptCompiler.prepareRepairPrefix(overflow, overflow.bind(emptyMap()),
            PhonePlanResult(PlanOutcome.NOT_FOUND, 1, steps = listOf(PlanStepResult(1, "tap")))))
    }

    @Test fun recoveryRejectsNewInputsAnotherScreenAnotherAppAndAnUnsuccessfulRun() {
        for (boundary in listOf("ordinary", "input", "screen", "app", "failed")) {
            val scope = Scope()
            val actions = List(3) { index -> if (boundary == "input" && index == 0)
                PlanAction.Type("private task input", target) else PlanAction.Tap(target) }
            scope.recovery(actions, screen = if (boundary == "screen") PhoneScreen.BACKGROUND else PhoneScreen.MAIN,
                app = if (boundary == "app") "another.app" else pkg,
                outcome = if (boundary == "failed") PlanOutcome.EXPECT_FAILED else PlanOutcome.DONE)
            val drained = scope.drain()
            assertTrue(drained.trace.canLearn)
            assertTrue(drained.planCoverageComplete)
            if (boundary == "ordinary") {
                val repair = checkNotNull(drained.repair)
                assertEquals(2, checkNotNull(PhoneSkillScriptCompiler.compileRepair(
                    drained.trace, repair.original, repair.plans, emptyList())).revision)
            } else assertNull(boundary, drained.repair)
        }
    }

    @Test fun originalAndRecoveryReceiptsCannotEachSpendTheWholeStepAllowance() {
        for (count in listOf(29, 30)) {
            val scope = Scope()
            scope.recovery(List(count) { PlanAction.Tap(target) })
            val drained = scope.drain()
            assertTrue(drained.trace.canLearn)
            assertTrue(drained.planCoverageComplete)
            // Original template (1), ordinary receipts (1 + count), repair receipts (count).
            if (count == 29) assertNotNull(drained.repair) else assertNull(drained.repair)
        }
    }

    @Test fun accountingConfirmationIsReadAfterDrainAndRetirementNeverConfirmsIt() {
        val scope = Scope(confirm = false)
        scope.recovery(List(3) { PlanAction.Tap(target) })
        val repair = checkNotNull(scope.drain().repair)
        assertFalse(repair.use.accountingConfirmed)
        scope.runs.confirmScriptAccounting(scope.use, true)
        assertTrue(repair.use.accountingConfirmed)
        val retired = Scope(confirm = false)
        retired.recovery(List(3) { PlanAction.Tap(target) })
        val old = checkNotNull(retired.drain().repair)
        retired.runs.retire()
        retired.runs.confirmScriptAccounting(retired.use, true)
        assertFalse(old.use.accountingConfirmed)
    }

    private inner class Scope(confirm: Boolean = true) {
        private val trace = PhoneTaskTrace()
        val runs = PhoneSkillRuns(trace)
        private val owner = PhoneTasks.Owner(7, 1, true)
        private val key = PhoneSkillRuns.Key("chat", "repair")
        private val epoch = runs.start(owner, key.session, key.run)!!
        private val original = script()
        val use = runs.beginScript(owner, PhoneSkillReadStamp("phone-navigation", "approved"))!!
        init {
            val plan = original.bind(emptyMap())
            val miss = PhonePlanResult(PlanOutcome.NOT_FOUND, 1, steps = listOf(PlanStepResult(1, "tap")))
            runs.finishScript(use)
            runs.prepareRepair(use, original, listOf(pkg), plan, miss)
            runs.recordPlan(owner, plan, miss, 0, 0)
            runs.confirmScriptAccounting(use, confirm)
        }
        fun recovery(actions: List<PlanAction>, screen: PhoneScreen = PhoneScreen.MAIN, app: String = pkg,
                     outcome: PlanOutcome = PlanOutcome.DONE) {
            val start = trace.snapshot(owner)!!.steps.size
            val plan = PhonePlan(actions.map { PlanStep(it, PlanCondition.App(app)) }, screen)
            val results = actions.mapIndexed { index, action ->
                val id = if (screen == PhoneScreen.MAIN) "s1" else "b1"
                val dispatch = when (action) {
                    is PlanAction.Type -> PhoneAction.Type(id, 1, action.text, action.submit)
                    is PlanAction.Tap -> PhoneAction.Tap(id, 1, action.long)
                    else -> error("Unsupported fixture action")
                }
                trace.finish(trace.beginAction(owner, dispatch, null, app), true, false, true)
                PlanStepResult(index + 1, action.name, target, packageAfter = app,
                    satisfiedExpect = PlanCondition.App(app))
            }
            runs.recordPlan(owner, plan, PhonePlanResult(outcome,
                if (outcome == PlanOutcome.DONE) null else actions.size, steps = results), start, start + actions.size)
        }
        fun drain(): PhoneSkillRuns.Drained {
            check(runs.complete(owner, epoch, "completed"))
            return checkNotNull(runs.awaitFinish(key, epoch))
        }
    }
}
