package io.github.ccch1mneyyy.dsh_app.phone.runtime

import io.github.ccch1mneyyy.dsh_app.phone.ScreenSnapshot
import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import org.junit.Assert.*
import org.junit.Test

class PartialGoneConditionsTest {
    private val screen = Box(0, 0, 400, 800)
    private val area = Box(0, 0, 400, 160)
    private val target = Box(20, 20, 380, 70)
    private val loading = PlanSelector.Literal(text = "Loading")

    private sealed interface Slot {
        data class Read(val node: UiNode) : Slot
        data object Invisible : Slot
        data object Missing : Slot
        data object Unread : Slot
    }

    /** Uses the production slot tracker; empty children alone never creates a completion fact. */
    private fun captured(bounds: Box, text: String? = null, id: String? = null,
                         scrollable: Boolean = false, slots: List<Slot> = emptyList()): UiNode {
        val read = SubtreeRead(slots.size)
        for (slot in slots) when (slot) {
            is Slot.Read -> read.child(slot.node.subtreeReadComplete)
            Slot.Invisible -> read.child(true)
            Slot.Missing -> read.child(false)
            Slot.Unread -> Unit
        }
        return UiNode(className = if (text == null) "Layout" else "Text", text = text,
            desc = id.takeIf { scrollable }, viewId = id, bounds = bounds, scrollable = scrollable,
            children = slots.filterIsInstance<Slot.Read>().map { it.node }, rawChildCount = slots.size,
            subtreeReadComplete = read.complete)
    }

    private fun region(vararg slots: Slot, bounds: Box = area, id: String = "status", scrollable: Boolean = false) =
        captured(bounds, id = id, scrollable = scrollable, slots = slots.toList())

    private fun item(text: String = "Loading", bounds: Box = target) = Slot.Read(captured(bounds, text))
    private fun unreadTail() = region(item("prefix", Box(20, 200, 380, 250)), Slot.Missing,
        bounds = Box(0, 160, 400, 800), id = "tail")

    private fun frame(vararg nodes: UiNode, window: Int = 7, budget: Int = 3000,
                      id: String = "s1", complete: Boolean = false): RuntimeFrame {
        val root = captured(screen, id = "root", slots = nodes.map { Slot.Read(it) })
        val windows = listOf(UiWindow(window, WindowKind.APP, "sample.app", null, screen, root))
        val formatted = ScreenFormat.format(ScreenInput(id, "Sample", "sample.app", 400, 800,
            false, windows, charBudget = budget))
        return RuntimeFrame(ScreenSnapshot(id, formatted.text, "Sample", "sample.app"), formatted,
            ScreenFormat.observationKeys(windows), complete)
    }

    private fun gone(before: RuntimeFrame, current: RuntimeFrame, selector: PlanSelector = loading) =
        RuntimeConditions.check(PlanCondition.Gone(selector), current, before)

    @Test fun anEnumeratedOriginalRegionCanProveGoneBesideAnIncompleteSibling() {
        val before = frame(region(item()), unreadTail())
        val current = frame(region(), unreadTail())
        assertFalse(current.complete)
        assertEquals(SelectorResolution.NotFound, PhoneSelector.resolve(loading, current.formatted))
        assertEquals(ConditionCheck.Met, gone(before, current))
    }

    @Test fun aReadReplacementAtTheOriginalRegionCanProveGone() {
        assertEquals(ConditionCheck.Met, gone(frame(region(item()), unreadTail()),
            frame(region(item("Ready")), unreadTail())))
    }

    @Test fun aKnownInvisibleChildDiffersFromAMissingOrUnvisitedChildSlot() {
        val before = frame(region(item()), unreadTail())
        assertEquals(ConditionCheck.Met, gone(before, frame(region(Slot.Invisible), unreadTail())))
        for (slot in listOf(Slot.Missing, Slot.Unread))
            assertEquals(ConditionCheck.Pending, gone(before, frame(region(slot), unreadTail())))
    }

    @Test fun anEmptyShellOrRawChildCountDoesNotAssertThatItsRegionWasRead() {
        val before = frame(region(item()), unreadTail())
        for (raw in listOf(0, 1)) {
            val shell = UiNode(className = "Layout", viewId = "status", bounds = area, rawChildCount = raw)
            assertEquals(ConditionCheck.Pending, gone(before, frame(shell, unreadTail())))
        }
    }

    @Test fun aCapturedButOmittedTargetIsNotGone() {
        val before = frame(region(item()), unreadTail())
        val current = frame(region(item()), unreadTail(), budget = 80)
        assertTrue(current.formatted.hidden > 0)
        assertEquals(SelectorResolution.NotFound, PhoneSelector.resolve(loading, current.formatted))
        assertEquals(ConditionCheck.Pending, gone(before, current))
    }

    @Test fun OutputOmissionOutsideTheReadOriginalRegionDoesNotBlockGone() {
        val before = frame(region(item()), unreadTail())
        val other = captured(Box(0, 200, 400, 800), id = "other", slots = listOf(
            item("unrelated long text ".repeat(30), Box(20, 200, 380, 250))))
        val current = frame(region(), other, budget = 80)
        assertTrue(current.formatted.hidden > 0)
        assertEquals(ConditionCheck.Met, gone(before, current))
    }

    @Test fun allPreviouslyMatchedRegionsNeedEvidence() {
        val second = Box(0, 160, 400, 300)
        val secondTarget = Box(20, 180, 380, 230)
        val before = frame(region(item()), region(item(bounds = secondTarget), bounds = second, id = "second"), unreadTail())
        val incomplete = frame(region(), region(Slot.Missing, bounds = second, id = "second"), unreadTail())
        assertEquals(ConditionCheck.Pending, gone(before, incomplete))
        val read = frame(region(), region(bounds = second, id = "second"), unreadTail())
        assertEquals(ConditionCheck.Met, gone(before, read))
    }

    @Test fun unknownOriginWindowOrDuplicateContainerCannotEstablishAbsence() {
        val before = frame(region(item()), unreadTail())
        assertEquals(ConditionCheck.Pending, gone(before, frame(region(), unreadTail(), window = 8)))
        assertEquals(ConditionCheck.Pending, gone(before, frame(region(), region(), unreadTail())))
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(PlanCondition.Gone(loading),
            frame(region(), unreadTail()), null))
    }

    @Test fun aScopedOrdinalCanUseItsCompletelyReadScope() {
        val first = item(bounds = Box(20, 20, 380, 70))
        val second = item(bounds = Box(20, 80, 380, 130))
        val before = frame(region(first, second, scrollable = true), unreadTail())
        val current = frame(region(first, scrollable = true), unreadTail())
        val selector = loading.copy(index = 1, within = PlanSelector.Literal(viewId = "status"))
        assertTrue(PhoneSelector.resolve(selector, before.formatted) is SelectorResolution.Found)
        assertEquals(ConditionCheck.Met, gone(before, current, selector))
        // An unscoped ordinal has no proven coverage of every possible matching window.
        assertEquals(ConditionCheck.Pending, gone(before, current, loading.copy(index = 1)))
    }

    @Test fun anIncompleteScopeCannotProveAnOrdinalIsGoneByRenumberingItsPrefix() {
        val before = frame(region(item(), item(bounds = Box(20, 80, 380, 130)), scrollable = true), unreadTail())
        val current = frame(region(item(bounds = Box(20, 80, 380, 130)), Slot.Unread, scrollable = true), unreadTail())
        assertEquals(ConditionCheck.Pending, gone(before, current,
            loading.copy(index = 1, within = PlanSelector.Literal(viewId = "status"))))
    }

    @Test fun aGoneScopeNeedsItsOwnReadRegionInsteadOfOnlyATargetRectangle() {
        val before = frame(region(item(), scrollable = true), unreadTail())
        val selector = loading.copy(within = PlanSelector.Literal(viewId = "status", role = "list"))
        assertEquals(ConditionCheck.Met, gone(before, frame(region(), unreadTail()), selector))
        assertEquals(ConditionCheck.Pending, gone(before, frame(region(Slot.Missing), unreadTail()), selector))
    }

    @Test fun aNumberedReferenceKeepsItsRegionWithoutAnExtraObservation() {
        val reference = frame(region(item()), unreadTail(), id = "s8")
        val current = frame(region(), unreadTail(), id = "s9")
        var reads = 0; var waits = 0; var time = 0L
        val host = object : RuntimeHost {
            override fun nowMs() = time
            override fun check(): RuntimeStop? = null
            override fun reference(screenId: String) = reference.takeIf { screenId == "s8" }
            override fun observe(): RuntimeDispatch { reads++; time++; return RuntimeDispatch(frame = current) }
            override fun dispatch(action: PlanAction, frame: RuntimeFrame?, target: ScreenElement?, wait: RuntimeWait): RuntimeDispatch =
                error("no input requested")
            override fun await(frame: RuntimeFrame, wait: RuntimeWait): RuntimeDispatch {
                waits++; time += 10
                return RuntimeDispatch(frame = current, waitMs = 10,
                    waitedFor = if (wait.condition!!(current) == ConditionCheck.Met) WaitedFor.EXPECT else WaitedFor.TIMEOUT)
            }
        }
        val result = PhoneInterpreter(host).run(PhonePlan(listOf(PlanStep(
            PlanAction.Wait(PlanCondition.Gone(PlanSelector.Id("s8", 1))), timeoutMs = 10))), { 1000 - time })
        assertEquals(PlanOutcome.DONE, result.outcome)
        assertEquals(1, reads)
        assertEquals(0, waits)
        assertEquals(1L, time)
    }
}
