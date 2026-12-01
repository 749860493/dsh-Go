package io.github.ccch1mneyyy.dsh_app.phone

import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import io.github.ccch1mneyyy.dsh_app.phone.runtime.*
import java.time.ZoneId
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

/** Real Core, policy, owner ledger and wait protocol; only device IO uses fixtures. */
class PhoneLocalDismissTest {
    private val bounds = Box(0, 0, 400, 800)
    private fun button(text: String, y: Int = 10, viewId: String? = null,
                       focused: Boolean = false, state: String? = null) = UiNode(
        ref = y, className = "android.widget.Button", text = text, clickable = true,
        viewId = viewId, focused = focused, stateDesc = state, bounds = Box(0, y, 300, y + 40))
    private fun page() = listOf(button("Continue"), button("Ready", 80))
    private fun popup() = listOf(button("Skip", viewId = "sample.app:id/skip"))
    private fun listPage() = listOf(UiNode(ref = 5, className = "androidx.recyclerview.widget.RecyclerView",
        scrollable = true, bounds = bounds, children = listOf(button("row one"))))

    private class Clock : RuntimeWaitClock {
        val time = AtomicLong(1000)
        private var count = 0L
        private var eventAt = time.get()
        private var sequence = 0L
        private data class Event(val at: Long, val sequence: Long, val fire: () -> Unit)
        private val events = PriorityQueue(compareBy<Event> { it.at }.thenBy { it.sequence })
        fun after(ms: Long, action: () -> Unit) { events += Event(time.get() + ms, ++sequence, action) }
        override fun nowMs() = time.get()
        override fun stamp() = RuntimeWaitClock.Stamp(count, eventAt)
        override fun awaitChange(since: Long, deadlineMs: Long, cancelled: () -> Boolean) {
            if (cancelled()) throw InterruptedException()
            if (count != since) return
            val next = events.peek()
            if (next == null || next.at > deadlineMs) time.set(deadlineMs) else {
                events.remove()
                time.set(next.at)
                next.fire()
                count++
                eventAt = next.at
            }
        }
    }

    private inner class Fixture : AutoCloseable {
        val clock = Clock()
        val tasks = PhoneTasks(clock = clock::nowMs)
        val worker = SerialWorker("local-dismiss-test", clock::nowMs) { false }
        val ledger = PhoneTaskObservations(tasks)
        val prompts = mutableListOf<ConfirmRequest>()
        val actions = mutableListOf<PhoneAction>()
        val tapped = mutableListOf<String>()
        var policies = PhonePolicies()
        var answer: (ConfirmRequest) -> Decision = { Decision.ALLOW_ONCE }
        var afterTap: (String) -> Unit = { label -> driver.nodes = if (label == "Skip") page() else popup() }
        var afterCollect: () -> Unit = { driver.nodes = popup() }
        var afterLaunch: () -> Unit = { driver.nodes = popup() }
        var launches = 0
        var collections = 0
        var last: ToolOutput? = null
        val driver = Driver()

        inner class Driver : PhoneDriver {
            override val screen = PhoneScreen.MAIN
            var nodes = listOf(button("Continue"))
            var latest: RuntimeFrame? = null
            var counter = 0
            val waiting = RuntimeDriverWait()
            val waitLimits = mutableListOf<Long>()
            override fun availability() = Availability(true)
            override fun foregroundPackage() = "sample.app"
            private fun capture(id: String = "s${++counter}"): RuntimeFrame {
                val root = UiNode(bounds = bounds, children = nodes)
                val windows = listOf(UiWindow(1, WindowKind.APP, "sample.app", null, bounds, root))
                fun visits(node: UiNode): Long = 1 + node.children.sumOf(::visits)
                val count = visits(root)
                waiting.current()?.recordNodes(count)
                val formatted = ScreenFormat.format(ScreenInput(id, "Sample", "sample.app", 400, 800, false, windows))
                val snapshot = ScreenSnapshot(id, formatted.text, "Sample", "sample.app", readPackages = setOf("sample.app"))
                return RuntimeFrame(snapshot, formatted, ScreenFormat.observationKeys(windows), true,
                    hasSecretFields = secretFieldBounds(windows).isNotEmpty(), treeNodeVisits = count)
            }
            private fun publish() = capture().also { latest = it }.snapshot
            override fun runtimeBaseline() = capture("s0")
            override fun observe(detail: Boolean, image: Boolean) = publish()
            override fun runtimeFrame(screenId: String) = latest?.takeIf { it.snapshot.id == screenId }
            override fun <T> withRuntimeWait(wait: RuntimeWait, block: () -> T) = waiting.within(wait) {
                waiting.current()!!.apply { recordEvents(0); recordNodes(0) }
                block()
            }

            private fun settle(scope: RuntimeDriverWait.Scope, before: RuntimeFrame?) {
                val limit = scope.limit(1000)
                waitLimits += limit
                val since = clock.stamp().count
                var check: ConditionCheck? = null
                val waited = RuntimeWaiter(clock).await(
                    since = since, firstMs = 300, quietMs = 100, timeoutMs = limit,
                    cancelled = { Thread.currentThread().isInterrupted || scope.request.remainingMs() <= 0 },
                    read = ::capture,
                    ready = { it.complete },
                    same = { a, b -> a.observationKeys == b.observationKeys },
                    changed = { before != null && before.observationKeys != it.observationKeys },
                    expect = scope.request.condition?.let { condition -> { frame: RuntimeFrame ->
                        check = condition(frame)
                        check != ConditionCheck.Pending
                    } },
                    yieldForLocalAction = scope.request.onLocalAction,
                )
                scope.record(waited.waitMs, waited.waitedFor, (check as? ConditionCheck.Ambiguous)?.candidates.orEmpty())
                scope.recordEvents(clock.stamp().count - since)
                if (waited.yieldedForLocalAction) scope.recordLocalActionYield()
                latest = waited.value
            }

            override fun awaitRuntime(wait: RuntimeWait): RuntimeDispatch {
                fun await(): RuntimeDispatch {
                    val scope = checkNotNull(waiting.current())
                    val beforeWait = scope.waitMs
                    val beforeEvents = scope.waitEventCount ?: 0
                    val beforeNodes = scope.treeNodeVisits ?: 0
                    settle(scope, latest)
                    return RuntimeDispatch(frame = latest, waitMs = scope.waitMs - beforeWait,
                        waitedFor = scope.waitedFor, candidates = scope.candidates,
                        waitEventCount = (scope.waitEventCount ?: 0) - beforeEvents,
                        treeNodeVisits = (scope.treeNodeVisits ?: 0) - beforeNodes,
                        yieldedForLocalAction = scope.yieldedForLocalAction)
                }
                return if (waiting.current() == null) withRuntimeWait(wait, ::await).value else await()
            }

            override fun target(screenId: String, elementId: Int): TargetInfo? {
                val element = runtimeFrame(screenId)?.formatted?.element(elementId) ?: return null
                return TargetInfo(screenId, elementId, element.role, element.label, "sample.app", "Sample",
                    element.password, element.secret, element.editable, element.viewId)
            }

            override fun perform(action: PhoneAction): ActionResult {
                val label = when (action) {
                    is PhoneAction.Tap -> checkNotNull(target(action.screenId, action.elementId)).label
                    else -> error("Unexpected action $action")
                }
                val before = runtimeBaseline()
                waiting.current()?.request?.onBeforeDispatch?.invoke(before)
                actions += action
                tapped += label
                afterTap(label)
                val scope = waiting.current()
                if (scope == null) publish() else settle(scope, before)
                return ActionResult(true, "Tap done", checkNotNull(latest).snapshot)
            }

            override fun collect(screenId: String, listElementId: Int, maxPages: Int, until: String?): CollectResult {
                checkNotNull(target(screenId, listElementId))
                collections++
                val before = runtimeBaseline()
                waiting.current()?.request?.onBeforeDispatch?.invoke(before)
                afterCollect()
                val scope = waiting.current()
                if (scope == null) publish() else settle(scope, before)
                return CollectResult(listOf("row one", "row two"), 1, "end", checkNotNull(latest).snapshot,
                    readPackages = setOf("sample.app"))
            }

            override fun open(target: PhoneAppIdentity): ActionResult = error("Main open uses SystemApi")
        }

        val core = PhoneCore(object : PhoneEnv {
            override fun enabled() = true
            override fun policies() = policies
            override fun isLocked() = false
            override fun nowMs() = clock.nowMs()
            override fun driver(screen: PhoneScreen) = driver
            override fun driver(screen: PhoneScreen, owner: PhoneTasks.Owner) = ledger.bind(driver, owner)
            override fun gate() = object : UserGate {
                override fun confirm(request: ConfirmRequest): Decision { prompts += request; return answer(request) }
                override fun handoff(reason: String, timeoutMs: Long) = HandoffResult.STOP
                override fun status(text: String?) {}
            }
            override fun a11yState() = A11yState.CONNECTED
            override fun backgroundUnavailable() = "background unavailable"
            override fun notifyFix(kind: String) {}
            override fun zone() = ZoneId.of("UTC")
            override fun system() = object : SystemApi {
                override fun apps() = listOf(AppEntry("Sample", PhoneAppIdentity("sample.app", 10123)))
                override fun isInstalled(pkg: String) = true
                override fun prepareLaunch(app: AppEntry): Either<String, SystemLaunch> = Either.Right(
                    TestSystemLaunch(SystemTarget.Known(app), packageName = app.packageName))
                override fun prepareUrl(url: String): Either<String, SystemLaunch> = error("unused")
                override fun prepareIntent(spec: IntentSpec, selectedApp: AppEntry?): Either<String, SystemLaunch> = error("unused")
                override fun launch(plan: SystemLaunch, dispatch: PhoneTasks.SystemDispatch): SysResult {
                    check(dispatch.commitStart())
                    launches++
                    afterLaunch()
                    return SysResult(true, "opened", plan.target)
                }
                override fun notify(title: String, text: String) = error("unused")
                override fun clipboardSet(text: String) = error("unused")
                override fun clipboardGet() = error("unused")
            }
        }, tasks, ActionLog(), worker)

        fun run(step: Map<String, Any?>): PhonePlanResult = call(PhoneToolCatalog.RUN,
            mapOf("steps" to listOf(step))).nativePlanResult!!
        fun call(name: String, args: Map<String, Any?>) = core.call(name, args).also { last = it }
        override fun close() = worker.shutdown()
    }

    private fun exists(text: String) = mapOf("exists" to mapOf("text" to text))
    private fun tap(expect: Map<String, Any?> = exists("Ready"), timeoutMs: Long = 1000) = mapOf(
        "do" to "tap", "on" to mapOf("text" to "Continue"), "expect" to expect, "timeout_ms" to timeoutMs)

    @Test fun dismissalCompletesTheOriginalExpectationWithoutAddingAUserStep() {
        Fixture().use { f ->
            val result = f.run(tap())
            assertEquals(PlanOutcome.DONE, result.outcome)
            assertEquals(listOf("Continue", "Skip"), f.tapped)
            assertEquals(1, result.steps.size)
            val step = result.steps.single()
            assertEquals(1, step.step)
            assertEquals("tap", step.action)
            assertEquals(WaitedFor.EXPECT, step.waitedFor)
            assertEquals(PlanCondition.Exists(PlanSelector.Literal(text = "Ready")), step.satisfiedExpect)
            assertEquals(listOf(LocalActionResult("Skip", PlanOutcome.DONE, true)), step.localActions)
            assertTrue(f.last!!.text.contains("Skip"))
            assertTrue(f.last!!.text.contains("1 步"))
            assertFalse(f.last!!.text.contains("localActions"))
        }
    }

    @Test fun literalSingleTapUsesTheSameLocalWaitHandling() {
        Fixture().use { f ->
            val out = f.call(PhoneToolCatalog.TAP, mapOf("text" to "Continue"))
            assertFalse(out.text, out.isError)
            assertEquals(listOf("Continue", "Skip"), f.tapped)
            assertEquals(1, out.nativePlanResult!!.steps.size)
            assertEquals("Skip", out.nativePlanResult!!.steps.single().localActions.single().label)
            assertTrue(out.text.contains("Skip"))
        }
    }

    @Test fun anAlreadyMetExpectationDoesNotDismissAnotherVisibleControl() {
        Fixture().use { f ->
            f.afterTap = { f.driver.nodes = popup() + button("Ready", 80) }
            val result = f.run(tap())
            assertEquals(PlanOutcome.DONE, result.outcome)
            assertEquals(listOf("Continue"), f.tapped)
            assertTrue(result.steps.single().localActions.isEmpty())
            assertEquals(0L, result.steps.single().waitMs)
        }
    }

    @Test fun aDisabledSettingLeavesThePromptForTheCaller() {
        Fixture().use { f ->
            f.policies = f.policies.copy(autoDismissEnabled = false)
            val result = f.run(tap())
            assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
            assertEquals(listOf("Continue"), f.tapped)
            assertTrue(result.steps.single().localActions.isEmpty())
        }
    }

    @Test fun sensitiveOrAmbiguousDismissalCandidatesNeverDispatch() {
        val cases = listOf(
            listOf(button("Skip", viewId = "sample.app:id/payButton")),
            popup() + button("Skip", 80),
            popup() + button("Got it", 80),
        )
        for (nodes in cases) Fixture().use { f ->
            f.afterTap = { f.driver.nodes = nodes }
            val result = f.run(tap())
            assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
            assertEquals(listOf("Continue"), f.tapped)
            assertEquals(1, f.prompts.size)
            assertTrue(result.steps.single().localActions.isEmpty())
        }
    }

    @Test fun disablingDuringTheDismissalConfirmationPreventsThePhysicalTap() {
        Fixture().use { f ->
            f.answer = {
                if (f.prompts.size == 2) f.policies = f.policies.copy(autoDismissEnabled = false)
                Decision.ALLOW_ONCE
            }
            val result = f.run(tap())
            assertEquals(2, f.prompts.size)
            assertEquals(listOf("Continue"), f.tapped)
            assertNotEquals(PlanOutcome.DONE, result.outcome)
        }
    }

    @Test fun denyingTheAppDuringTheDismissalConfirmationPreventsThePhysicalTap() {
        Fixture().use { f ->
            f.answer = {
                if (f.prompts.size == 2) f.policies = f.policies.copy(denyPackages = listOf("sample.app"))
                Decision.ALLOW_ONCE
            }
            val result = f.run(tap())
            assertEquals(2, f.prompts.size)
            assertEquals(listOf("Continue"), f.tapped)
            assertEquals(PlanOutcome.DENIED, result.outcome)
            assertFalse(result.screen.orEmpty(), result.screen.orEmpty().contains("[1]"))
        }
    }

    @Test fun stoppingDuringTheDismissalConfirmationDoesNotContinue() {
        Fixture().use { f ->
            f.answer = {
                if (f.prompts.size == 2) f.tasks.stop("user stopped")
                Decision.ALLOW_ONCE
            }
            val result = f.run(tap())
            assertEquals(2, f.prompts.size)
            assertEquals(listOf("Continue"), f.tapped)
            assertEquals(PlanOutcome.STOPPED, result.outcome)
        }
    }

    @Test fun auxiliaryTapsDoNotReplaceTheOriginalChangedBaseline() {
        Fixture().use { f ->
            f.driver.nodes = page()
            val condition = mapOf("all" to listOf(mapOf("changed" to true), exists("Ready")))
            val result = f.run(tap(condition, timeoutMs = 100))
            assertEquals(listOf("Continue", "Skip"), f.tapped)
            assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
            assertNull(result.steps.single().satisfiedExpect)
            assertEquals(100L, result.steps.single().waitMs)
        }
    }

    @Test fun dismissalWaitsShareTheOriginalStepTimeout() {
        Fixture().use { f ->
            f.afterTap = { label ->
                f.driver.nodes = listOf(button("Loading"))
                if (label == "Continue") f.clock.after(40) { f.driver.nodes = popup() }
                else f.clock.after(70) { f.driver.nodes = page() }
            }
            val started = f.clock.nowMs()
            val result = f.run(tap(timeoutMs = 100))
            assertEquals(listOf("Continue", "Skip"), f.tapped)
            assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
            assertEquals(100L, result.steps.single().waitMs)
            assertEquals(100L, f.clock.nowMs() - started)
            assertFalse(result.screen.orEmpty().contains("Ready"))
        }
    }

    @Test fun theSameControlIsNotRetriedAfterFocusAndStateChanges() {
        Fixture().use { f ->
            f.afterTap = { label ->
                f.driver.nodes = if (label == "Continue") popup() else listOf(button("Skip",
                    viewId = "sample.app:id/skip", focused = true, state = "waiting"))
            }
            val result = f.run(tap(timeoutMs = 100))
            assertEquals(listOf("Continue", "Skip"), f.tapped)
            assertEquals(PlanOutcome.EXPECT_FAILED, result.outcome)
            assertEquals(1, result.steps.single().localActions.size)
            assertFalse(result.steps.single().localActions.single().closed == true)
        }
    }

    @Test fun runCollectionKeepsItsBodyWhenItsFinalPromptIsDismissed() {
        Fixture().use { f ->
            f.driver.nodes = listPage()
            val result = f.run(mapOf("do" to "collect", "on" to mapOf("role" to "列表"),
                "max_pages" to 1, "expect" to exists("Ready")))
            assertEquals(PlanOutcome.DONE, result.outcome)
            assertEquals(1, f.collections)
            assertEquals(listOf("Skip"), f.tapped)
            val step = result.steps.single()
            assertTrue(step.output.orEmpty().contains("row one"))
            assertTrue(step.output.orEmpty().contains("row two"))
            assertTrue(f.last!!.text.contains("Skip"))
            assertFalse(f.last!!.text.contains("row one"))
            assertEquals("Skip", step.localActions.single().label)
        }
    }

    @Test fun independentCollectionKeepsItsBodyAndUsesLocalDismissal() {
        Fixture().use { f ->
            f.driver.nodes = listPage()
            f.call(PhoneToolCatalog.SCREEN, mapOf("image" to false))
            val frame = checkNotNull(f.driver.latest)
            val id = frame.formatted.elements.single { it.kind == ElementKind.LIST }.id
            val out = f.call(PhoneToolCatalog.COLLECT, mapOf("screen" to frame.snapshot.id, "list" to id, "max_pages" to 1))
            assertFalse(out.text, out.isError)
            assertEquals(1, f.collections)
            assertEquals(listOf("Skip"), f.tapped)
            assertTrue(out.text.contains("row one"))
            assertTrue(out.text.contains("row two"))
            assertEquals(1, out.nativePlanResult!!.steps.size)
            assertEquals("Skip", out.nativePlanResult!!.steps.single().localActions.single().label)
        }
    }

    @Test fun independentOpenCanDismissItsLaunchPrompt() {
        Fixture().use { f ->
            val out = f.call(PhoneToolCatalog.OPEN, mapOf("app" to "sample.app"))
            assertFalse(out.text, out.isError)
            assertEquals(1, f.launches)
            assertEquals(listOf("Skip"), f.tapped)
            assertEquals("sample.app", out.openedPackage)
            assertEquals(1, out.nativePlanResult!!.steps.size)
            assertEquals("open", out.nativePlanResult!!.steps.single().action)
            assertEquals("Skip", out.nativePlanResult!!.steps.single().localActions.single().label)
            assertTrue(out.text.contains("Skip"))
        }
    }
}
