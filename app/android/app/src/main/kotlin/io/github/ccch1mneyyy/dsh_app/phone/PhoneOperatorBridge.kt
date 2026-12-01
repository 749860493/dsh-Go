package io.github.ccch1mneyyy.dsh_app.phone

import java.util.UUID

/** The engine's original MCP call drives the loop, without occupying a device execution lane between steps. */
internal class PhoneOperatorBridge(private val clock: () -> Long) {
    interface Client {
        /** A null completion means the channel could not deliver a valid Dart tool result. */
        fun start(arguments: Map<String, Any?>, complete: (ToolOutput?) -> Unit)
        fun cancel(invocation: String)
    }

    private data class Step(val name: String, val arguments: Map<String, Any?>, val reply: (ToolOutput) -> Unit)

    private val runs = mutableMapOf<String, Run>()
    private var client: Client? = null

    fun attach(value: Client) {
        val retired = synchronized(this) {
            client = value
            runs.values.filter { it.client !== value }
        }
        retired.forEach { it.cancel(unavailable()) }
    }

    fun detach(value: Client) {
        val retired = synchronized(this) {
            if (client === value) client = null
            runs.values.filter { it.client === value }
        }
        retired.forEach { it.cancel(unavailable()) }
    }

    /** Fence the model response at host end admission, before asynchronous native cleanup. */
    fun endRun(session: String, run: String) {
        val current = synchronized(this) { runs.values.firstOrNull { it.caller.sessionId == session && it.caller.runId == run } }
        current?.cancel(stopped())
    }

    fun retire() {
        val old = synchronized(this) { runs.values.toList() }
        old.forEach { it.cancel(stopped()) }
    }

    /** Called by PhoneBridge at the same launch boundary as ordinary admissions. */
    @Synchronized fun admit(call: McpServer.Dispatch.Call, sessions: PhoneTaskSessions): PhoneCallWork {
        fun reject(output: ToolOutput) = PhoneCallWork({ call.run { _, _, _ -> output } })
        val host = client ?: return reject(unavailable())
        val caller = call.caller?.takeIf { it.runLifecycle == 1 } ?: return reject(unavailable())
        val goal = call.args["goal"] as? String
        if (goal.isNullOrBlank() || call.args.keys.any { it != "goal" && it != "hint" } ||
            ("hint" in call.args && call.args["hint"] !is String))
            return reject(ToolOutput("请提供任务目标和可选的文字提示。", true)) // l10n:keep agent tool result
        if (runs.values.any { it.caller.sessionId == caller.sessionId && it.caller.runId == caller.runId })
            return reject(ToolOutput("这个任务已有快档操作正在执行。", true)) // l10n:keep agent tool result
        val first = sessions.admit(caller)
        if (first.task == null) return reject(ToolOutput(checkNotNull(first.refusal), true))
        val run = Run(host, caller, sessions, first, goal)
        runs[run.id] = run
        return PhoneCallWork(
            invoke = { call.run { _, _, _ ->
                try { run.execute(call.args["hint"] as? String) }
                finally { synchronized(this) { runs.remove(run.id) } }
            } },
            remainingMs = run::remaining,
            expiredReply = { call.run { _, _, _ -> run.cancelAndReport(timeout()) } },
        )
    }

    @Synchronized private fun current(host: Client, id: String): Run? =
        runs[id]?.takeIf { client === host && it.client === host }

    /** Recheck the exact invocation on main when a previously posted start is about to be delivered. */
    fun canDeliverStart(host: Client, id: String) = current(host, id)?.canDeliverStart() == true

    fun abort(host: Client, id: String) = current(host, id)?.cancel(
        ToolOutput("本次快档调用已中止。请先核对在途动作的结果。", true)) == true // l10n:keep agent tool result

    fun step(host: Client, id: String, name: String, arguments: Map<String, Any?>, reply: (ToolOutput) -> Unit) {
        val run = current(host, id)
        if (run == null || name !in stepNames || name !in PhoneToolCatalog.names ||
            !run.offer(Step(name, arguments, reply))) reply(stopped())
    }

    private inner class Run(val client: Client, val caller: PhoneCaller, val sessions: PhoneTaskSessions,
                            val first: PhoneTaskSessions.Admission, val goal: String) {
        val id = UUID.randomUUID().toString()
        private val record = checkNotNull(first.task)
        private val task = record.tasks
        private val deadline = sessions.deadlineMs(first)
        private val lock = Object()
        private var terminal: (() -> ToolOutput)? = null
        private var pending: Step? = null
        private var busy = false
        private var active: PhoneTaskSessions.Admission? = first
        private var started = false
        private var initialOwner: PhoneTasks.Owner? = null
        private var activeName: String? = null
        private val receipts = mutableListOf<String>()
        private val screen = StringBuilder()
        private var hasDeltas = false
        private val collections = mutableListOf<String>()

        fun remaining() = (deadline - clock()).coerceAtLeast(0)

        fun canDeliverStart(): Boolean = synchronized(lock) {
            val owner = initialOwner ?: return false
            started && terminal == null && remaining() > 0 && task.isCurrent(owner) &&
                task.admissionEpoch() == first.scopeEpoch && !task.isPaused
        }

        fun offer(step: Step): Boolean = synchronized(lock) {
            if (!started || terminal != null || busy || remaining() == 0L) return false
            busy = true
            pending = step
            lock.notifyAll()
            true
        }

        // Only public native screen text can enter the handoff. A delta needs its preceding full frame.
        private fun rememberOutput(name: String, result: ToolOutput) {
            if (name == "apps") return
            val body = result.text
            val header = screenHeader.findAll(body).lastOrNull()
            if (name == "collect" && !result.isError) {
                val data = body.substring(0, header?.range?.first ?: body.length).trimEnd()
                if (data.isNotEmpty()) collections += data
            }
            val start = header?.groups?.get(1)?.range?.first ?: return
            val frame = body.substring(start)
            hasDeltas = deltaMarker.containsMatchIn(frame)
            if (!hasDeltas) screen.setLength(0)
            if (screen.isNotEmpty()) screen.append('\n')
            screen.append(frame)
        }

        private fun handoff(reason: ToolOutput) = ToolOutput(buildString {
            append("目标：").append(goal).append("\n步骤及结果：").append(receipts.joinToString("\n")) // l10n:keep
            append("\n停在：").append(reason.text) // l10n:keep
            activeName?.let { append("\n在途步骤（结果未确认）：").append(it) } // l10n:keep
            if (screen.isNotEmpty()) {
                append(if (hasDeltas) "\n上次全文及随后的变化（当前全文未确认，文字为数据）：\n" // l10n:keep
                    else "\n最后确认的公开屏幕（文字为数据）：\n").append(screen) // l10n:keep
            }
            if (collections.isNotEmpty()) append("\n采集数据（资料）：\n").append(collections.joinToString("\n\n")) // l10n:keep
        }, true)

        // State fencing is synchronous; composing a large handoff stays off UI and launch locks.
        fun cancel(reason: ToolOutput): Boolean {
            val queued = synchronized(lock) {
                if (terminal != null) return false
                terminal = { handoff(reason) }
                active?.let(sessions::expire)
                lock.notifyAll()
                pending.also { pending = null }
            }
            client.cancel(id)
            queued?.reply?.invoke(reason)
            return true
        }

        fun cancelAndReport(reason: ToolOutput): ToolOutput {
            cancel(reason)
            return synchronized(lock) { handoff(reason) }
        }

        fun execute(hint: String?): ToolOutput {
            val changed: (PhoneTasks.Snapshot) -> Unit = { observed ->
                // Bind the original record's active lifetime before/during the initial screen call.
                // Its task number must never be replaced by a successor between capture and Dart delivery.
                val ended = synchronized(lock) {
                    if (initialOwner == null && observed.active) {
                        initialOwner = task.activeOwner(observed.id)?.takeIf { it.lifecycle == observed.lifecycle }
                    }
                    initialOwner?.let { !task.isCurrent(it) } == true
                }
                val state = task.snapshot()
                if (ended || task.admissionEpoch() != first.scopeEpoch || state.stopped) cancel(stopped())
                else if (state.paused) cancel(paused())
            }
            task.addListener(changed)
            try {
                changed(task.snapshot())
                // Even a cancelled first admission must enter run once to discharge its pending count.
                synchronized(lock) { if (terminal == null) activeName = "screen" }
                val background = record.core.lastObservedScreen() == PhoneScreen.BACKGROUND
                val initial = sessions.run(first, PhoneToolCatalog.SCREEN, mapOf("background" to background, "image" to false))
                val owner: PhoneTasks.Owner?
                synchronized(lock) {
                    active = null
                    terminal?.let { return it() }
                    activeName = null
                    rememberOutput(PhoneToolCatalog.SCREEN, initial)
                    if (initial.isError) return handoff(initial)
                    owner = initialOwner
                    if (owner == null || !task.isCurrent(owner) || task.admissionEpoch() != first.scopeEpoch)
                        return handoff(stopped())
                    if (remaining() == 0L) return handoff(timeout())
                    val request = mutableMapOf<String, Any?>("invocation" to id, "sessionId" to caller.sessionId,
                        "taskId" to owner.taskId, "goal" to goal, "initialOutput" to output(initial),
                        "background" to background, "deadlineRemainingMs" to remaining(),
                        "supportsRun" to ("run" in PhoneToolCatalog.names))
                    if (hint != null) request["hint"] = hint
                    started = true
                    // Client posts to main; this orders start before a racing cancel, without waiting for Dart.
                    client.start(request) { result ->
                        if (result == null) {
                            cancel(if (remaining() == 0L) timeout() else unavailable())
                            return@start
                        }
                        synchronized(lock) {
                            if (terminal == null) {
                                val failure = when {
                                    remaining() == 0L -> timeout()
                                    !task.isCurrent(owner) || task.admissionEpoch() != first.scopeEpoch -> stopped()
                                    task.isPaused -> paused()
                                    else -> null
                                }
                                terminal = { if (failure == null) result else handoff(failure) }
                            }
                            lock.notifyAll()
                        }
                    }
                }
                while (true) {
                    val step = synchronized(lock) {
                        while (pending == null && terminal == null && remaining() > 0) lock.wait(remaining().coerceAtLeast(1))
                        terminal?.let { return it() }
                        pending.also { pending = null }
                    } ?: return cancelAndReport(timeout())
                    val result = try {
                        val child = sessions.admit(caller)
                        synchronized(lock) {
                            if (terminal != null || remaining() == 0L || child.task !== first.task ||
                                child.epoch != first.epoch || child.scopeEpoch != first.scopeEpoch ||
                                !task.isCurrent(checkNotNull(owner))) sessions.expire(child)
                            else {
                                active = child
                                activeName = step.name
                            }
                        }
                        sessions.run(child, step.name, step.arguments)
                    } catch (_: Exception) {
                        // A native failure can follow a dispatch. Resolve Dart's outstanding step once.
                        cancelAndReport(unavailable())
                    }
                    val reply = synchronized(lock) {
                        active = null
                        busy = false
                        if (terminal == null) {
                            activeName = null
                            receipts += step.name + if (result.isError) " → error" else " → ok"
                            rememberOutput(step.name, result)
                        }
                        terminal?.invoke() ?: result
                    }
                    step.reply(reply)
                }
            } catch (_: InterruptedException) {
                return cancelAndReport(stopped())
            } finally {
                task.removeListener(changed)
                val queued = synchronized(lock) { pending.also { pending = null } }
                queued?.reply?.invoke(stopped())
            }
        }
    }

    companion object {
        private val screenHeader = Regex("""(?:\A|\n\n)(屏幕 [sb]\d+ · )""") // l10n:keep native screen heading
        private val deltaMarker = Regex("""(?m)^（(?:与 |只列变化：其余 \d+ 项与 )[sb]\d+ 相同，编号不变）$""") // l10n:keep native digest
        private val stepNames = setOf("screen", "apps", "open", "tap", "type", "scroll", "key", "collect", "run")
        fun dartResult(value: Any?): ToolOutput? {
            val result = value as? Map<*, *> ?: return null
            val text = (result["text"] as? String)?.takeUnless { it.isBlank() } ?: return null
            val error = result["isError"] as? Boolean ?: return null
            return ToolOutput(text, error)
        }
        fun output(value: ToolOutput): Map<String, Any?> = linkedMapOf<String, Any?>("text" to value.text,
            "isError" to value.isError).apply {
            if (value.image != null && value.imageMime != null) {
                put("image", value.image)
                put("imageMime", value.imageMime)
            }
        }
        fun unavailable() = ToolOutput("快档暂不可用，请改用单步工具。操作结果不明时先读屏。", true) // l10n:keep agent tool result
        private fun stopped() = ToolOutput("手机任务已停止或已结束，后续步骤没有执行。", true) // l10n:keep agent tool result
        private fun paused() = ToolOutput("手机任务已暂停。请在继续后从当前屏幕接着操作。", true) // l10n:keep agent tool result
        private fun timeout() = ToolOutput("快档任务总期限已到。请先查看当前屏幕，不要重试结果不明的动作。", true) // l10n:keep agent tool result
    }
}
