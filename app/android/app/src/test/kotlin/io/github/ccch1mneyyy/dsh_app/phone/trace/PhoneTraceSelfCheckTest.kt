package io.github.ccch1mneyyy.dsh_app.phone.trace

import io.github.ccch1mneyyy.dsh_app.phone.*
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class PhoneTraceSelfCheckTest {
    /** Real worker, session reservation, trace and serialized store; only device and clock are fake. */
    private class Fixture : AutoCloseable {
        val time = AtomicLong(100)
        val reads = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replied = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val client = Any()
        var handle = ""
        @Volatile var current = true
        @Volatile var live = true
        @Volatile var available = true
        @Volatile var commitOk = true
        var updateMemoryBeforeFailedCommit = false
        @Volatile var encoded: String? = null
        var deferWrites = false
        var schedulingMs = 0L
        var readAction: (Int) -> Unit = {}
        private val deferred = mutableListOf<() -> Unit>()
        private val ids = AtomicLong()
        private val caller = Executors.newSingleThreadExecutor()
        private val io = Executors.newSingleThreadExecutor()
        val worker = SerialWorker("trace-self-check-test", time::get) { it.count == 0L }
        private val store = PhoneTraceStore({ encoded }, { value ->
            if (commitOk || updateMemoryBeforeFailedCommit) encoded = value
            commitOk
        })
        private val driver = object : PhoneDriver {
            override val screen = PhoneScreen.MAIN
            override fun availability() = Availability(available)
            override fun foregroundPackage() = "fixture.app"
            override fun observe(detail: Boolean, image: Boolean): ScreenSnapshot {
                assertFalse(detail); assertFalse(image)
                readAction(reads.incrementAndGet())
                return ScreenSnapshot("s1", "private synthetic screen", "Fixture", "fixture.app")
            }
            override fun target(screenId: String, elementId: Int): TargetInfo? = error("unused")
            override fun perform(action: PhoneAction): ActionResult = error("a read must not act")
            override fun open(target: PhoneAppIdentity): ActionResult = error("a read must not open")
            override fun collect(screenId: String, listElementId: Int, maxPages: Int, until: String?): CollectResult = error("unused")
        }
        private fun core(tasks: PhoneTasks): PhoneCore {
            val env = object : PhoneEnv {
                override fun enabled() = true
                override fun isLocked() = false
                override fun policies() = PhonePolicies()
                override fun gate(): UserGate = error("a local read has no model gate")
                override fun driver(screen: PhoneScreen): PhoneDriver = driver
                override fun a11yState() = A11yState.CONNECTED
                override fun backgroundUnavailable() = "unused"
                override fun zone(): ZoneId = ZoneId.of("UTC")
                override fun notifyFix(kind: String) {}
                override fun system(): SystemApi = error("unused")
            }
            return PhoneCore(env, tasks, ActionLog(), worker)
        }
        private val legacy = PhoneTasks(time::get, idSource = ids::incrementAndGet)
        val sessions = PhoneTaskSessions(time::get, ids::incrementAndGet, { tasks, _ -> core(tasks) }, legacy, core(legacy))
        val check: PhoneTraceSelfCheck = PhoneTraceSelfCheck(sessions, worker, time::get,
            execute = { body -> caller.execute {
                time.addAndGet(schedulingMs)
                try { body() } finally { replied.countDown() }
            } },
            persist = { record, written ->
                val write = { written(store.append(record)) }
                if (deferWrites) synchronized(deferred) { deferred += write } else io.execute(write)
            },
            readSaved = { PhoneTraceStore({ encoded }, { false }).all() },
            changed = { if (!checkActive()) finished.countDown() })
        private fun checkActive() = check.needsReceiver
        fun start(): Map<String, Any?> = check.start(client, { live }, driver, { current }).also {
            handle = it["run_handle"] as? String ?: handle
        }
        fun await(latch: CountDownLatch) = assertTrue("fixture event did not arrive", latch.await(3, TimeUnit.SECONDS))
        fun report(): Map<String, Any?> = io.submit<Map<String, Any?>> { checkNotNull(check.read(handle)) }.get(3, TimeUnit.SECONDS)
        @Suppress("UNCHECKED_CAST") fun rows(report: Map<String, Any?>) = report["reads"] as List<Map<String, Any?>>
        fun flushWrites() { synchronized(deferred) { deferred.toList().also { deferred.clear() } }.forEach { io.execute(it) } }
        fun blockIgnoringInterrupt() {
            entered.countDown()
            while (release.count != 0L) try { release.await() } catch (_: InterruptedException) { /* platform call */ }
        }
        override fun close() { release.countDown(); caller.shutdownNow(); worker.shutdown(); io.shutdownNow() }
    }

    @Test fun threeActualReadsRoundTripWithZeroAndSchedulingRemainder() = Fixture().use { f ->
        val before = f.sessions.all()
        f.schedulingMs = 7
        f.readAction = { n -> f.time.addAndGet(listOf(0L, 2L, 3L)[n - 1]) }
        assertEquals(true, f.start()["accepted"])
        f.await(f.finished)
        val report = f.report()
        assertEquals(3, f.reads.get())
        assertEquals(listOf(0L, 2L, 3L), f.rows(report).map { it["duration_ms"] })
        assertEquals(12L, report["elapsed_ms"])
        assertEquals(5L, report["sum_ms"])
        assertEquals(7L, report["remainder_ms"])
        assertEquals(true, report["timing_consistent"])
        assertEquals(false, report["all_positive"])
        assertFalse(f.encoded!!.contains("private synthetic screen"))
        assertEquals(3, PhoneTraceStore({ f.encoded }, { false }).all().size)
        assertEquals(before, f.sessions.all())
        System.getProperty("phone.trace.selfcheck.output")?.let { java.io.File(it).writeText(Json.write(report)) }
        Unit
    }

    @Test fun millisecondZeroIsMeasuredRatherThanInvented() = Fixture().use { f ->
        f.start(); f.await(f.finished)
        val report = f.report()
        assertEquals(0L, report["elapsed_ms"])
        assertEquals(listOf(0L, 0L, 0L), f.rows(report).map { it["duration_ms"] })
        assertEquals(true, report["timing_consistent"])
        assertEquals(false, report["all_positive"])
    }

    @Test fun positiveIntervalsAreReportedOnlyWhenActuallyObserved() = Fixture().use { f ->
        f.readAction = { f.time.addAndGet(3) }
        f.start(); f.await(f.finished)
        assertEquals(true, f.report()["all_positive"])
        assertEquals(9L, f.report()["sum_ms"])
        assertEquals(0L, f.report()["remainder_ms"])
    }

    @Test fun queuedWritesCannotBeMistakenForAReadbackFailureOrPass() = Fixture().use { f ->
        f.deferWrites = true
        f.start(); f.await(f.replied)
        val pending = f.report()
        assertEquals("persisting", pending["state"])
        assertEquals(true, pending["active"])
        assertNull(pending["reason"])
        assertNull(pending["sum_ms"])
        f.flushWrites(); f.await(f.finished)
        assertEquals(true, f.report()["timing_consistent"])
    }

    @Test fun cancelledPendingPersistenceCannotBecomeAPassingRun() = Fixture().use { f ->
        f.deferWrites = true
        f.start(); f.await(f.replied)
        assertTrue(f.check.cancel(f.client, f.handle))
        f.flushWrites(); f.await(f.finished)
        val report = f.report()
        assertEquals("cancelled", report["state"])
        assertEquals(3, report["completed_reads"])
        assertTrue(f.rows(report).all { it["persisted"] == true })
        assertNull(report["timing_consistent"])
    }

    @Test fun failedPersistenceAndMissingReadbackRemainUnknown() = Fixture().use { f ->
        f.commitOk = false
        f.updateMemoryBeforeFailedCommit = true // SharedPreferences may update memory before disk commit fails.
        f.start(); f.await(f.finished)
        val failed = f.report()
        assertEquals("invalid", failed["reason"])
        assertEquals(3, failed["completed_reads"])
        assertTrue(f.rows(failed).all { it["duration_ms"] == null })
        assertNull(failed["timing_consistent"])
        assertNull(failed["sum_ms"])
        assertNotNull(f.encoded)
    }

    @Test fun readerMustDeserializeTheSavedValueAgain() = Fixture().use { f ->
        f.start(); f.await(f.finished)
        assertEquals(true, f.report()["timing_consistent"])
        f.encoded = null // The writer still has its successful in-memory cache.
        assertNull(f.report()["timing_consistent"])
        f.encoded = "invalid JSON"
        assertEquals("invalid", f.report()["reason"])
    }

    @Test fun replacedDriverEndsAtTheObservedPrefix() = Fixture().use { f ->
        f.readAction = { f.time.addAndGet(2); f.current = false }
        f.start(); f.await(f.finished)
        val report = f.report()
        assertEquals(1, f.reads.get())
        assertEquals("cancelled", report["state"])
        assertEquals(listOf(2L, null, null), f.rows(report).map { it["duration_ms"] })
        assertNull(report["sum_ms"])
        assertNull(report["timing_consistent"])
    }

    @Test fun stoppingTheSecondReadPreventsTheThirdRead() = Fixture().use { f ->
        f.readAction = { n -> f.time.addAndGet(n.toLong()); if (n == 2) f.check.stop(f.client) }
        f.start(); f.await(f.finished)
        val report = f.report()
        assertEquals(2, f.reads.get())
        assertEquals("cancelled", report["state"])
        assertEquals(listOf(1L, 2L, null), f.rows(report).map { it["duration_ms"] })
        assertNull(report["timing_consistent"])
    }

    @Test fun unavailableDriverDoesNotReadOrCompleteTheArithmetic() = Fixture().use { f ->
        f.available = false
        f.start(); f.await(f.finished)
        val report = f.report()
        assertEquals("unavailable", report["state"])
        assertEquals(0, f.reads.get())
        assertNull(report["sum_ms"])
    }

    @Test fun failedReadKeepsOnlyFixedStatusAndItsAttemptInterval() = Fixture().use { f ->
        f.readAction = { throw IllegalStateException("private driver failure") }
        f.start(); f.await(f.finished)
        val report = f.report()
        assertEquals("failed", report["state"])
        assertEquals(0, report["completed_reads"])
        assertEquals(listOf(0L, null, null), f.rows(report).map { it["duration_ms"] })
        assertFalse(Json.write(report).contains("private driver failure"))
        assertNull(report["sum_ms"])
    }

    @Test fun lateCancelledBodyKeepsLeaseAndCannotStartAnotherRead() = Fixture().use { f ->
        f.readAction = { f.blockIgnoringInterrupt() }
        f.start(); f.await(f.entered)
        assertFalse(f.check.cancel(Any(), f.handle))
        assertTrue(f.check.cancel(f.client, f.handle))
        f.time.set(15_101)
        f.await(f.replied)
        val draining = f.report()
        assertEquals("draining", draining["state"])
        assertEquals("cancelled", draining["reason"])
        assertNull(draining["end_ms"])
        assertNull(f.sessions.tryReserveSelfCheck())
        assertEquals(false, f.start()["accepted"])
        f.time.set(15_151)
        f.release.countDown(); f.await(f.finished)
        assertEquals(15_151L, f.report()["end_ms"])
        assertEquals("cancelled", f.report()["state"])
        val records = PhoneTraceStore({ f.encoded }, { false }).all()
        assertEquals(1, records.size)
        assertEquals(1, f.reads.get())
        val next = checkNotNull(f.sessions.tryReserveSelfCheck())
        assertTrue(f.sessions.releaseSelfCheck(next))
    }

    @Test fun readThatConsumesInterruptStillCannotContinueAfterBudget() = Fixture().use { f ->
        f.readAction = { f.time.addAndGet(8_001); Thread.interrupted() }
        f.start(); f.await(f.finished)
        val report = f.report()
        assertEquals(1, f.reads.get())
        assertEquals("timed_out", report["state"])
        assertEquals("timeout", report["reason"])
        assertNull(report["sum_ms"])
    }

    @Test fun busyAndUnavailableStartsDoNoDeviceWork() = Fixture().use { f ->
        val lease = checkNotNull(f.sessions.tryReserveSelfCheck())
        assertEquals("busy", f.start()["reason"])
        f.sessions.releaseSelfCheck(lease)
        f.current = false
        assertEquals("unavailable", f.start()["reason"])
        assertEquals(0, f.reads.get())
    }
}
