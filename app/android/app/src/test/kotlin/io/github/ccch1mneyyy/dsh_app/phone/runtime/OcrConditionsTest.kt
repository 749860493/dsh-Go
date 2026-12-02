package io.github.ccch1mneyyy.dsh_app.phone.runtime

import io.github.ccch1mneyyy.dsh_app.phone.ScreenSnapshot
import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import org.junit.Assert.*
import org.junit.Test

class OcrConditionsTest {
    private fun frame(text: String? = null, ocr: Boolean = false, id: String = "s1", elementId: Int = 1): RuntimeFrame {
        val elements = text?.let { listOf(ScreenElement(
            id = elementId, windowId = 1, packageName = "sample.app", ref = if (ocr) -1 else 1,
            kind = ElementKind.ITEM, role = if (ocr) "文字区域" else "文本", label = it, fullText = it,
            bounds = Box(0, 0, 100, 20), clickable = false, longClickable = false, editable = false,
            password = false, secret = false, checkable = false, scroll = 0, horizontal = false,
            viewId = null, sensitiveWord = null, listId = null, parentId = null,
            fingerprint = "region|$it", key = it, coordinate = if (ocr) 0 to 0 else null,
            ocrText = it.takeIf { ocr },
        )) }.orEmpty()
        val formatted = FormattedScreen(text.orEmpty(), elements, elements.size, false,
            elements.map { it.key }.toSet(), 0)
        return RuntimeFrame(ScreenSnapshot(id, formatted.text, "Sample", "sample.app"),
            formatted, elements.map { it.observationKey }, true)
    }

    @Test fun missingBoundOcrRegionIsNotEvidenceThatTheTextDisappeared() {
        val before = frame("Continue", ocr = true)
        val bound = checkNotNull(PhoneSelector.bind(PlanSelector.Id("s1", 1), "s1", before.formatted))
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(PlanCondition.Gone(bound), frame(), null))
    }

    @Test fun nativeReadWithoutOcrCannotSatisfyGoneForPreviouslyRecognizedText() {
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(
            PlanCondition.Gone(PlanSelector.Literal(text = "Continue")), frame(), frame("Continue", ocr = true)))
    }

    @Test fun disappearanceOfAnOrdinaryNativeElementKeepsItsExistingMeaning() {
        assertEquals(ConditionCheck.Met, RuntimeConditions.check(
            PlanCondition.Gone(PlanSelector.Literal(text = "Continue")), frame(), frame("Continue")))
    }

    @Test fun unrelatedVisualTextDoesNotRemoveNativeDisappearanceEvidence() {
        assertEquals(ConditionCheck.Met, RuntimeConditions.check(
            PlanCondition.Gone(PlanSelector.Literal(text = "Native control")),
            frame("Visual text", ocr = true), frame("Native control")))
    }

    @Test fun nestedConditionsKeepOcrSourceSeparateFromTheFreshChangedBaseline() {
        val gone = PlanCondition.Gone(PlanSelector.Literal(text = "Continue"))
        val condition = PlanCondition.AllOf(listOf(PlanCondition.Changed,
            PlanCondition.AnyOf(listOf(gone, PlanCondition.App("another.app")))))
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(condition,
            frame("after"), frame("before"), listOf(frame("Continue", ocr = true))))
    }

    @Test fun waitingFreshReadDoesNotLoseThePreviousOcrSource() {
        val observations = java.util.ArrayDeque(listOf(frame("Continue", ocr = true), frame(id = "s2")))
        var time = 0L
        var condition: ConditionCheck? = null
        val host = object : RuntimeHost {
            override fun nowMs() = time
            override fun check(): RuntimeStop? = null
            override fun observe() = RuntimeDispatch(frame = observations.removeFirst())
            override fun reference(screenId: String): RuntimeFrame? = null
            override fun dispatch(action: PlanAction, frame: RuntimeFrame?, target: ScreenElement?, wait: RuntimeWait): RuntimeDispatch =
                error("read/wait must not dispatch input")
            override fun await(frame: RuntimeFrame, wait: RuntimeWait): RuntimeDispatch {
                condition = wait.condition!!.invoke(frame)
                time += 10
                return RuntimeDispatch(frame = frame, waitMs = 10,
                    waitedFor = if (condition == ConditionCheck.Pending) WaitedFor.TIMEOUT else WaitedFor.EXPECT)
            }
        }
        val result = PhoneInterpreter(host).run(PhonePlan(listOf(PlanStep(PlanAction.Read),
            PlanStep(PlanAction.Wait(PlanCondition.Gone(PlanSelector.Literal(text = "Continue"))), timeoutMs = 10))), { 1000 - time })
        assertEquals(ConditionCheck.Pending, condition)
        assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
        assertEquals(2, result.stoppedAt)
        assertTrue(observations.isEmpty())
    }

    @Test fun recognizedTextStillSupportsPositiveConditionsWithoutCompleteCoverage() {
        val current = frame("Continue", ocr = true).copy(complete = false)
        val selector = PlanSelector.Literal(text = "Continue", role = "文字区域")
        assertEquals(ConditionCheck.Met, RuntimeConditions.check(PlanCondition.Exists(selector), current, null))
        assertEquals(ConditionCheck.Met, RuntimeConditions.check(PlanCondition.TextEquals(selector, "Continue"), current, null))
    }

    private class NativeWaitHost(val publicFrame: RuntimeFrame) : RuntimeHost {
        var reads = 0
        var waits = 0
        private var time = 0L
        override fun nowMs() = time
        override fun check(): RuntimeStop? = null
        override fun observe(): RuntimeDispatch {
            reads++
            return RuntimeDispatch(frame = publicFrame, waitEventCount = 0, treeNodeVisits = 1)
        }
        override fun reference(screenId: String): RuntimeFrame? = null
        override fun dispatch(action: PlanAction, frame: RuntimeFrame?, target: ScreenElement?, wait: RuntimeWait): RuntimeDispatch =
            error("read/wait must not dispatch input")
        override fun await(frame: RuntimeFrame, wait: RuntimeWait): RuntimeDispatch {
            waits++
            time += 10
            // Private native waits do not recognize text from screenshots.
            val native = frame.copy(formatted = FormattedScreen("", emptyList(), 0, true, emptySet(), 0))
            return RuntimeDispatch(frame = native, waitMs = 10, waitedFor = WaitedFor.TIMEOUT,
                waitEventCount = 0, treeNodeVisits = 1)
        }
    }

    @Test fun readChecksItsFreshPublicOcrBeforeStartingANativeOnlyWait() {
        val host = NativeWaitHost(frame("Continue", ocr = true).copy(complete = false))
        val result = PhoneInterpreter(host).run(PhonePlan(listOf(PlanStep(PlanAction.Read,
            expect = PlanCondition.Exists(PlanSelector.Literal(text = "Continue")), timeoutMs = 10))), { 1000 })
        assertEquals(PlanOutcome.DONE, result.outcome)
        assertEquals(1, host.reads)
        assertEquals(0, host.waits)
        assertEquals(0L, result.steps.single().waitMs)
        assertEquals(WaitedFor.EXPECT, result.steps.single().waitedFor)
        assertEquals(1L, result.steps.single().treeNodeVisits)
    }

    @Test fun waitChecksNestedPositiveConditionsOnItsFreshPublicOcr() {
        val selector = PlanSelector.Literal(text = "Continue", role = "文字区域")
        val condition = PlanCondition.AllOf(listOf(PlanCondition.App("sample.app"),
            PlanCondition.AnyOf(listOf(PlanCondition.TextEquals(selector, "Continue"),
                PlanCondition.App("absent.app")))))
        val host = NativeWaitHost(frame("Continue", ocr = true).copy(complete = false))
        val result = PhoneInterpreter(host).run(PhonePlan(listOf(
            PlanStep(PlanAction.Wait(condition), timeoutMs = 10))), { 1000 })
        assertEquals(PlanOutcome.DONE, result.outcome)
        assertEquals(1, host.reads)
        assertEquals(0, host.waits)
        assertEquals(WaitedFor.EXPECT, result.steps.single().waitedFor)
    }

    @Test fun freshPublicReadDoesNotSatisfyChangedAgainstItself() {
        val host = NativeWaitHost(frame("Continue", ocr = true))
        val result = PhoneInterpreter(host).run(PhonePlan(listOf(
            PlanStep(PlanAction.Wait(PlanCondition.Changed), timeoutMs = 10))), { 1000 })
        assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
        assertEquals(1, host.reads)
        assertEquals(1, host.waits)
    }

    @Test fun ambiguousFreshOcrStopsBeforeNativePollingCanEraseItsCandidates() {
        val first = frame("Continue", ocr = true)
        val second = frame("Continue", ocr = true, elementId = 2).formatted.elements.single()
        val ambiguous = first.copy(formatted = FormattedScreen(first.formatted.text,
            first.formatted.elements + second, 2, false, first.formatted.keys, 0))
        val host = NativeWaitHost(ambiguous)
        val result = PhoneInterpreter(host).run(PhonePlan(listOf(PlanStep(PlanAction.Wait(
            PlanCondition.TextEquals(PlanSelector.Literal(text = "Continue"), "Continue")), timeoutMs = 10))), { 1000 })
        assertEquals(PlanOutcome.AMBIGUOUS, result.outcome)
        assertEquals(2, result.candidates.size)
        assertEquals(1, host.reads)
        assertEquals(0, host.waits)
    }
}
