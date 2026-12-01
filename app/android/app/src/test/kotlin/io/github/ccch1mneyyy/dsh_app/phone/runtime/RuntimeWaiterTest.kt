package io.github.ccch1mneyyy.dsh_app.phone.runtime

import io.github.ccch1mneyyy.dsh_app.phone.a11y.Box
import io.github.ccch1mneyyy.dsh_app.phone.a11y.ScreenObservation
import io.github.ccch1mneyyy.dsh_app.phone.a11y.ScreenVerdict
import io.github.ccch1mneyyy.dsh_app.phone.a11y.UiWindow
import io.github.ccch1mneyyy.dsh_app.phone.a11y.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeWaiterTest {
    private data class Event(val at: Long, val content: String)
    private class Clock(events: List<Event>, var content: String = "old") : RuntimeWaitClock {
        private val events = ArrayDeque(events)
        var now = 0L
        var reads = 0
        var stopAt: Long? = null
        private var revision = 0L
        private var lastAt = 0L
        override fun nowMs() = now
        override fun stamp() = RuntimeWaitClock.Stamp(revision, lastAt)
        override fun awaitChange(since: Long, deadlineMs: Long, cancelled: () -> Boolean) {
            if (revision != since) return
            val event = events.firstOrNull()
            val at = minOf(deadlineMs, event?.at ?: Long.MAX_VALUE, stopAt ?: Long.MAX_VALUE)
            check(at >= now) { "wait cannot go backwards: $at < $now" }
            now = at
            if (event != null && event.at == at) {
                content = events.removeFirst().content
                lastAt = at
                revision++
            }
        }
        fun read(): String { reads++; return content }
    }

    private fun wait(clock: Clock, expect: ((String) -> Boolean)? = null, unfinishedMs: Long = 0) =
        RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 3_000,
            cancelled = { clock.stopAt?.let { clock.now >= it } == true }, read = clock::read,
            ready = { it.isNotEmpty() }, same = { a, b -> a == b }, changed = { it != "old" },
            expect = expect, unfinishedMs = unfinishedMs)

    @Test fun changedPageFinishesAfterTwoEqualObservations() {
        val clock = Clock(listOf(Event(20, "new")))
        val result = wait(clock)
        assertEquals(120L, result.waitMs)
        assertEquals(WaitedFor.STABLE, result.waitedFor)
        assertEquals("new", result.value)
        assertEquals(3, clock.reads)
        assertEquals(320L, legacyWait(listOf(20)))
    }

    @Test fun noEventAndNoResponseKeepsTheOriginalAllowance() {
        val clock = Clock(emptyList())
        assertEquals(legacyWait(emptyList()), wait(clock).waitMs)
        assertEquals(1_500L, clock.now)
        assertEquals(2, clock.reads)
    }

    @Test fun aFirstKeyWithoutAPreActionObservationKeepsTheOriginalAllowance() {
        val clock = Clock(emptyList(), "current screen")
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 3_000,
            cancelled = { false }, read = clock::read, ready = { true }, same = { a, b -> a == b },
            changed = { false }) // No pre-action observation is not evidence of a changed screen.
        assertEquals(legacyWait(emptyList()), result.waitMs)
        assertEquals(1_500L, result.waitMs)
        assertEquals(2, clock.reads)
    }

    @Test fun synchronousChangeWithoutAnEventDoesNotWaitForAnEventThatWillNeverCome() {
        val clock = Clock(emptyList(), "new")
        assertEquals(100L, wait(clock).waitMs)
        assertEquals(2, clock.reads)
        assertEquals(1_500L, legacyWait(emptyList()))
    }

    @Test fun duplicateContentEventsDoNotResetAChangedObservation() {
        val events = (20L..3_000L step 20).map { Event(it, "new") }
        val clock = Clock(events)
        assertEquals(120L, wait(clock).waitMs)
        assertEquals(3_000L, legacyWait(events.map { it.at }))
        assertEquals(7, clock.reads)
    }

    @Test fun duplicateEventsWithoutAVisibleResponseDoNotFinishEarlierThanBefore() {
        val events = (20L..3_000L step 20).map { Event(it, "old") }
        val clock = Clock(events)
        val result = wait(clock)
        assertEquals(legacyWait(events.map { it.at }), result.waitMs)
        assertEquals(WaitedFor.TIMEOUT, result.waitedFor)
        assertEquals("old", result.value)
    }

    @Test fun changingContentRestartsTheTwoSampleConfirmation() {
        val clock = Clock(listOf(Event(20, "first"), Event(90, "second"), Event(170, "final")))
        assertEquals(270L, wait(clock).waitMs)
        assertEquals("final", clock.content)
    }

    @Test fun anEmptyStartupTreeDoesNotCountAsStable() {
        val events = listOf(Event(20, ""), Event(250, "loaded"))
        val clock = Clock(events, "")
        val result = wait(clock, unfinishedMs = 1_600)
        assertEquals(350L, result.waitMs)
        assertEquals("loaded", result.value)
        assertEquals(WaitedFor.STABLE, result.waitedFor)
        assertEquals(550L, legacyWait(events.map { it.at }))
    }

    @Test fun aTreeThatStaysEmptyRetainsTheOldRetryBudgetWithoutPeriodicReads() {
        val clock = Clock(emptyList(), "")
        val result = wait(clock, unfinishedMs = 1_600)
        assertEquals(3_100L, result.waitMs)
        assertEquals(legacyWait(emptyList()) + 4 * 400L, result.waitMs)
        assertEquals(WaitedFor.TIMEOUT, result.waitedFor)
        assertEquals(3, clock.reads)
    }

    @Test fun anUnusableReadWithoutRetryAllowanceDoesNotSpinAtTheFirstDeadline() {
        val clock = Clock(emptyList(), "")
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 3_000,
            cancelled = { false }, read = { clock.now += 5; clock.read() }, ready = { false },
            same = { a, b -> a == b }, changed = { true })
        assertEquals(WaitedFor.TIMEOUT, result.waitedFor)
        assertEquals(1_505L, result.waitMs)
        assertEquals(2, clock.reads)
    }

    @Test fun collectionWaitsForItemsRatherThanALoadingMessage() {
        val clock = Clock(listOf(Event(20, "loading"), Event(500, "loaded")))
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 2_000, quietMs = 1_150, timeoutMs = 3_800,
            cancelled = { false }, read = clock::read, ready = { true }, same = { a, b -> a == b },
            changed = { it == "loaded" })
        assertEquals(600L, result.waitMs)
        assertEquals("loaded", result.value)
        assertEquals(4, clock.reads)
    }

    @Test fun anUnreadableStateCanSettleWithoutPretendingItVerifiesAnAction() {
        val bounds = Box(0, 0, 400, 800)
        val before = ScreenObservation("example.app", listOf(UiWindow(1, WindowKind.APP,
            "example.app", null, bounds, null)), bounds, false, false, false, listOf("button"))
        // A hidden root has no readable window or package, but that metadata can still stop changing.
        val hidden = ScreenObservation(null, emptyList(), bounds, null, true, false, emptyList())
        val clock = Clock(listOf(Event(20, "hidden")))
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 3_000,
            cancelled = { false }, read = { if (clock.read() == "hidden") hidden else before },
            ready = { true }, same = { a, b -> a.sameState(b) }, changed = { !it.sameState(before) })
        assertEquals(120L, result.waitMs)
        assertEquals(3, clock.reads)
        assertFalse(result.value.comparableTo(before))
        assertFalse(result.value.reusableCoordinates(before))
        assertEquals(ScreenVerdict.UNVERIFIABLE, ScreenVerdict.note(result.value.comparableTo(before),
            result.value.changedFrom(before), null, false))
    }

    @Test fun anAlreadyUnreadableStateIsNotEvidenceOfAResponse() {
        val before = ScreenObservation(null, emptyList(), Box(0, 0, 400, 800), null,
            true, false, emptyList())
        val clock = Clock(emptyList())
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 3_000,
            cancelled = { false }, read = { clock.read(); before }, ready = { true },
            same = { a, b -> a.sameState(b) }, changed = { !it.sameState(before) })
        assertEquals(1_500L, result.waitMs)
        assertEquals(2, clock.reads)
        assertFalse(result.value.comparableTo(before))
    }

    @Test fun aConditionFinishesOnTheMatchingEvent() {
        val clock = Clock(listOf(Event(350, "done")))
        val result = wait(clock, expect = { it == "done" })
        assertEquals(350L, result.waitMs)
        assertEquals(WaitedFor.EXPECT, result.waitedFor)
        assertEquals(2, clock.reads)
    }

    @Test fun aConditionAlreadySatisfiedDoesNotWait() {
        val clock = Clock(emptyList(), "done")
        assertEquals(0L, wait(clock, expect = { it == "done" }).waitMs)
        assertEquals(1, clock.reads)
    }

    @Test fun aMissingConditionOnlyReadsInitiallyAndAtItsDeadline() {
        val clock = Clock(emptyList())
        val result = wait(clock, expect = { it == "done" })
        assertEquals(3_000L, result.waitMs)
        assertEquals(WaitedFor.TIMEOUT, result.waitedFor)
        assertEquals(2, clock.reads)
    }

    @Test fun aLateEventDuringReadIsNotLost() {
        val clock = Clock(listOf(Event(20, "done")))
        var first = true
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 3_000,
            cancelled = { false }, read = {
                val old = clock.read()
                if (first) { first = false; clock.awaitChange(0, 20) { false } }
                old
            }, ready = { true }, same = { a, b -> a == b }, changed = { true }, expect = { it == "done" })
        assertEquals(20L, result.waitMs)
        assertEquals(2, clock.reads)
    }

    @Test fun cancellationStopsBeforeAnotherRead() {
        val clock = Clock(emptyList()).apply { stopAt = 80 }
        try {
            wait(clock, expect = { false })
            throw AssertionError("expected cancellation")
        } catch (_: InterruptedException) {
            assertEquals(80L, clock.now)
            assertEquals(1, clock.reads)
        }
    }

    @Test fun readsConsumeTheSameDeadline() {
        val clock = Clock(emptyList())
        val result = RuntimeWaiter(clock).await(since = 0, firstMs = 1_500, quietMs = 300, timeoutMs = 100,
            cancelled = { false }, read = { clock.now += 101; "done" }, ready = { true },
            same = { a, b -> a == b }, changed = { true }, expect = { it == "done" })
        assertEquals(WaitedFor.TIMEOUT, result.waitedFor)
        assertTrue(result.waitMs >= 100)
    }

    /** The original first-event/quiet-gap policy, driven by the same event timeline. */
    private fun legacyWait(events: List<Long>): Long {
        var last = 0L
        var at = 0
        while (at == 0) {
            val next = events.getOrNull(at)
            if (next == null || next > 1_500) return 1_500
            last = next
            at++
        }
        while (true) {
            val end = minOf(last + 300, 3_000)
            val next = events.getOrNull(at)
            if (next == null || next >= end) return end
            last = next
            at++
        }
    }
}
