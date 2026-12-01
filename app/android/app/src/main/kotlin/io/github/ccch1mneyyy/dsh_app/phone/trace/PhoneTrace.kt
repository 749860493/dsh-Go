package io.github.ccch1mneyyy.dsh_app.phone.trace

import io.github.ccch1mneyyy.dsh_app.phone.Json
import io.github.ccch1mneyyy.dsh_app.phone.PhoneCaller
import io.github.ccch1mneyyy.dsh_app.phone.PhoneTasks
import io.github.ccch1mneyyy.dsh_app.phone.ToolOutput
import java.util.UUID
import java.util.WeakHashMap

/** Local counters only. The clock includes suspend; no arguments or returned text are retained. */
class PhoneTrace(
    private val clock: () -> Long,
    private val completed: (Map<String, Any?>) -> Unit,
    private val process: String = UUID.randomUUID().toString(),
) {
    private class Task(val traceId: String, var taskId: Long?, val session: String?, val run: String?, var start: Long,
                       val waits: WaitState = WaitState()) {
        val calls = mutableListOf<Map<String, Any?>>()
        var callCount = 0L
        var inFlight = 0
        var ended: Long? = null
        var stopped = false
        var stepsLeft = MAX_STEPS_PER_TASK
        var executing: Invocation? = null
    }

    private class Wait(val start: Long, val kind: String, var end: Long? = null)
    private class WaitState {
        val intervals = mutableListOf<Wait>()
        var pause: Wait? = null
        var truncated = false
    }
    private class PendingPause(val taskId: Long, val lifecycle: Long, val waits: WaitState = WaitState())
    private class Invocation(val tasks: PhoneTasks?, val caller: PhoneCaller?, val tool: String, val start: Long) {
        var task: Task? = null
        var denied = false
    }
    private val lock = Any()
    private val active = mutableMapOf<PhoneTasks, Task>()
    private val pendingPauses = WeakHashMap<PhoneTasks, PendingPause>()
    private val draining = mutableSetOf<Task>()
    private val recent = ArrayDeque<Map<String, Any?>>()
    private val invoking = ThreadLocal<Invocation>()
    private var sequence = 0L

    /** One envelope around the registry entry, including admission/lease/worker waits. */
    fun call(tasks: PhoneTasks?, caller: PhoneCaller?, tool: String, startedAt: Long, block: () -> ToolOutput): ToolOutput {
        val previous = invoking.get()
        // Replay transforms the registry output. Keep its outer response, without a second call.
        if (previous != null && previous.tasks === tasks && previous.caller == caller && previous.tool == tool) return block()
        val invocation = Invocation(tasks, caller, tool, startedAt)
        invoking.set(invocation)
        var output: ToolOutput? = null
        try {
            return block().also { output = it }
        } finally {
            val now = clock()
            val after = tasks?.snapshot()
            val steps = if (tool == "run") readSteps(output?.text) else emptyList()
            val snapshot = synchronized(lock) {
                // A refusal before begin() has no admitted native owner.
                val record = invocation.task ?: newTask(invocation).also { it.ended = now }
                if (after?.stopped == true && (record.taskId == null || after.id == record.taskId)) record.stopped = true
                if (record.calls.size < MAX_CALLS) {
                    val selected = steps.take(record.stepsLeft)
                    record.stepsLeft -= selected.size
                    record.calls += linkedMapOf(
                        "call_id" to caller?.callId,
                        "tool" to tool.takeIf { it in TOOLS }.orEmpty().ifEmpty { "unknown" },
                        "start_ms" to startedAt, "end_ms" to now,
                        "user_wait_ms" to if (record.waits.truncated) null else overlap(record.waits.intervals, startedAt, now),
                        "outcome" to when {
                            record.stopped -> "stopped"
                            invocation.denied -> "denied"
                            output == null || output!!.isError -> "error"
                            else -> "success"
                        },
                        "response_chars" to (output?.text?.length ?: 0),
                        "has_image" to (output?.image != null && output?.imageMime != null),
                        "steps" to selected,
                        "steps_truncated" to (selected.size < steps.size),
                    )
                }
                record.inFlight--
                if (record.executing === invocation) record.executing = null
                if (after?.active != true && record.ended == null) record.ended = now
                if (record.ended != null) record.ended = maxOf(record.ended!!, now)
                finish(tasks, record)
            }
            if (previous == null) invoking.remove() else invoking.set(previous)
            if (snapshot != null) completed(snapshot)
        }
    }

    /** Bind the owner returned by begin(), after any idle rollover and before driver/gate work. */
    fun bind(owner: PhoneTasks.Owner) {
        val call = invoking.get() ?: return
        val tasks = call.tasks ?: return
        val state = tasks.snapshot()
        var retired: Map<String, Any?>? = null
        synchronized(lock) {
            var current = active[tasks]
            if (current != null && current.taskId != owner.taskId) {
                current.ended = clock()
                draining += current
                retired = finish(tasks, current)
                current = null
            }
            val pending = pendingPauses.remove(tasks)?.takeIf { it.taskId == owner.taskId && it.lifecycle == owner.lifecycle }
            val record = current ?: Task("$process-${++sequence}", owner.taskId,
                call.caller?.takeIf { it.runLifecycle == 1 }?.sessionId,
                call.caller?.takeIf { it.runLifecycle == 1 }?.runId, call.start,
                pending?.waits ?: WaitState()).also { active[tasks] = it }
            if (state.id == owner.taskId && state.lifecycle == owner.lifecycle && state.paused && record.waits.pause == null) {
                // The state is known, but its opening callback has not been observed.
                record.waits.truncated = true
                observePause(record.waits, true, clock())
            }
            record.start = minOf(record.start, call.start)
            record.callCount++
            record.inFlight++
            record.executing = call
            call.task = record
        }
        if (retired != null) completed(checkNotNull(retired))
    }

    private fun newTask(call: Invocation): Task = Task("$process-${++sequence}", null,
        call.caller?.takeIf { it.runLifecycle == 1 }?.sessionId,
        call.caller?.takeIf { it.runLifecycle == 1 }?.runId, call.start).also {
            it.callCount = 1; it.inFlight = 1
        }

    /** Called by the existing task-state listener, outside the task/registry locks. */
    fun state(tasks: PhoneTasks, state: PhoneTasks.Snapshot) {
        val now = clock()
        val current = tasks.snapshot()
        val snapshot = synchronized(lock) {
            // Listener delivery is outside PhoneTasks' lock and may arrive out of order.
            if (state.id != current.id || state.lifecycle != current.lifecycle) return
            val record = active[tasks]?.takeIf { it.taskId == state.id }
            if (record == null) {
                val previous = pendingPauses[tasks]?.takeIf { it.taskId == state.id }
                // End/stop advances lifecycle, but still closes this task's observed pause.
                if (previous != null && !state.active) {
                    observePause(previous.waits, false, now)
                    return
                }
                var pending = previous?.takeIf { it.lifecycle == state.lifecycle }
                if (pending == null && (state.paused || state.paused != current.paused)) {
                    pending = PendingPause(state.id, state.lifecycle).also { pendingPauses[tasks] = it }
                }
                pending?.waits?.let {
                    if (state.paused != current.paused) it.truncated = true else observePause(it, state.paused, now)
                }
                return
            }
            if (state.paused != current.paused) {
                record.waits.truncated = true
                return
            }
            observePause(record.waits, state.paused, now)
            if (!state.active) {
                record.stopped = record.stopped || state.stopped
                record.ended = now
            }
            finish(tasks, record)
        }
        if (snapshot != null) completed(snapshot)
    }

    /** The delegated gate still owns the decision, presentation and cancellation. */
    fun <T> wait(tasks: PhoneTasks, kind: String, denied: (T) -> Boolean = { false }, block: () -> T): T {
        val start = clock()
        val (wait, invocation) = synchronized(lock) {
            val task = active[tasks]
            task?.let { addWait(it.waits, start, kind) } to task?.executing
        }
        try {
            return block().also { result -> synchronized(lock) { if (denied(result)) invocation?.denied = true } }
        } finally {
            synchronized(lock) { wait?.end = clock() }
        }
    }

    fun current(): List<Map<String, Any?>> = synchronized(lock) {
        val now = clock()
        recent.toList() + (active.values + draining).map { map(it, now, false) }
    }

    private fun addWait(waits: WaitState, now: Long, kind: String): Wait? {
        if (waits.intervals.size == MAX_WAITS) { waits.truncated = true; return null }
        return Wait(now, kind).also { waits.intervals += it }
    }

    private fun observePause(waits: WaitState, paused: Boolean, now: Long) {
        if (paused && waits.pause == null) waits.pause = addWait(waits, now, "pause")
        else if (!paused) { waits.pause?.end = now; waits.pause = null }
    }

    // lock held; returned snapshots are independent of the mutable record.
    private fun finish(tasks: PhoneTasks?, record: Task): Map<String, Any?>? {
        val end = record.ended ?: return null
        if (record.inFlight != 0) return null
        if (tasks != null && active[tasks] === record) active.remove(tasks)
        draining.remove(record)
        return map(record, end, true).also {
            recent.addLast(it)
            while (recent.size > PhoneTraceStore.MAX_TASKS) recent.removeFirst()
        }
    }

    private fun map(task: Task, now: Long, done: Boolean): Map<String, Any?> = linkedMapOf(
        "schema_version" to 1, "source" to "runtime_counter", "clock" to "android_elapsed_realtime",
        "trace_id" to task.traceId, "task_id" to task.taskId,
        "session_id" to task.session, "run_id" to task.run,
        "start_ms" to task.start, "end_ms" to if (done) now else null, "completed" to done,
        "call_count" to task.callCount, "calls_truncated" to (task.callCount > task.calls.size),
        "waits_truncated" to task.waits.truncated,
        "user_wait_ms" to if (task.waits.truncated) null else overlap(task.waits.intervals, task.start, now),
        "user_waits" to task.waits.intervals.map { linkedMapOf("start_ms" to it.start, "end_ms" to (it.end ?: now), "kind" to it.kind) },
        "calls" to task.calls.sortedWith(compareBy({ it["start_ms"] as Long }, { it["end_ms"] as Long })),
    )

    companion object {
        const val MAX_CALLS = 1000
        const val MAX_WAITS = 2000
        const val MAX_STEPS_PER_TASK = 2000
        private val TOOLS = setOf("apps", "open", "intent", "calendar_list", "notify", "clipboard", "screen", "collect",
            "tap", "type", "scroll", "key", "tap_xy", "handoff", "android_shell", "diagnostics", "replay", "run", "task")
        private val WAITED_FOR = setOf("expect", "expected", "condition", "stable", "settled", "timeout")

        /** Only numeric timings and a fixed reason vocabulary cross this boundary, never resolved/text. */
        internal fun readSteps(text: String?): List<Map<String, Any?>> {
            if (text == null) return emptyList()
            val root = try { Json.parse(text) as? Map<*, *> } catch (_: Json.JsonException) { null } ?: return emptyList()
            val steps = root["steps"] as? List<*> ?: return emptyList()
            return steps.take(MAX_STEPS_PER_TASK + 1).mapIndexedNotNull { index, value ->
                val step = value as? Map<*, *> ?: return@mapIndexedNotNull null
                val timings = linkedMapOf<String, Any?>("index" to index)
                for (key in listOf("resolve_ms", "act_ms", "wait_ms")) {
                    (step[key] as? Long)?.takeIf { it >= 0 }?.let { timings[key] = it }
                }
                (step["waited_for"] as? String)?.takeIf { it in WAITED_FOR }?.let { timings["waited_for"] = it }
                timings.takeIf { it.size > 1 }
            }
        }

        private fun overlap(waits: List<Wait>, start: Long, end: Long): Long {
            var cursor = start
            var total = 0L
            for (wait in waits.sortedBy { it.start }) {
                val a = maxOf(start, cursor, wait.start)
                val b = minOf(end, wait.end ?: end)
                if (b > a) { total += b - a; cursor = b }
            }
            return total
        }
    }
}
