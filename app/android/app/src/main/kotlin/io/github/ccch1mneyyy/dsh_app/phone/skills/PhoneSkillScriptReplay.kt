package io.github.ccch1mneyyy.dsh_app.phone.skills

/** Reads the accepted script and delegates once. The runtime owns actions, policy checks and stopping. */
internal class PhoneSkillScriptReplay(
    private val store: PhoneSkillStore,
    private val runtime: Runtime,
) {
    fun interface Runtime {
        fun run(plan: Map<String, Any?>): RunResult
    }

    sealed interface RunResult {
        val currentScreen: String
        val steps: List<Map<String, Any?>>

        data class Done(override val currentScreen: String,
            override val steps: List<Map<String, Any?>> = emptyList()) : RunResult

        /** Internal zero-based index. A wire adapter must translate the runtime's index convention. */
        data class Stopped(val outcome: Stop, val stoppedIndex: Int, override val currentScreen: String,
            override val steps: List<Map<String, Any?>> = emptyList(),
            val candidates: List<Map<String, Any?>> = emptyList()) : RunResult
    }

    enum class Stop { EXPECT_FAILED, NOT_FOUND, AMBIGUOUS, DENIED, SENSITIVE, STOPPED, TIMEOUT }
    enum class NotStartedReason { SUSPENDED, NO_SCRIPT, INVALID_SCRIPT, MISSING_PARAMETERS, INVALID_PARAMETERS }

    sealed interface Reply {
        data class NotStarted(val reason: NotStartedReason, val missing: List<String> = emptyList(),
            val fallbackBody: String? = null) : Reply
        /** Templates retain parameter references; actual values are only passed to the runtime. */
        data class Finished(val result: RunResult, val completed: List<Map<String, Any?>>,
            val failed: Map<String, Any?>?, val remaining: List<Map<String, Any?>>,
            val needsRelearn: Boolean, val accountingUncertain: Boolean = false) : Reply
    }

    fun replay(name: String, values: Map<String, String>,
        currentApps: List<PhoneSkillScript.App> = emptyList()): Reply {
        val saved = store.get(name)
        if (saved.status.state == "suspended") return Reply.NotStarted(NotStartedReason.SUSPENDED)
        val source = saved.script ?: return Reply.NotStarted(NotStartedReason.NO_SCRIPT, fallbackBody = saved.body)
        val script = try { PhoneSkillScript.parse(source) } catch (_: IllegalArgumentException) {
            return Reply.NotStarted(NotStartedReason.INVALID_SCRIPT)
        }
        val fingerprint = saved.readFingerprint
        fun record(outcome: String, needsRelearn: Boolean) {
            store.record(name, outcome, expectedReadFingerprint = fingerprint, needsRelearn = needsRelearn)
        }
        val missing = script.parameters.map { it.name }.filter { it !in values }
        if (missing.isNotEmpty()) return Reply.NotStarted(NotStartedReason.MISSING_PARAMETERS, missing)
        val plan = try { script.bind(values) } catch (_: IllegalArgumentException) {
            return Reply.NotStarted(NotStartedReason.INVALID_PARAMETERS)
        }
        val result = try { runtime.run(plan) } catch (failure: Exception) {
            // A thrown call may already have acted. Settle uncertainty and never replay it here.
            try { record("void", false) } catch (accounting: Exception) { failure.addSuppressed(accounting) }
            throw failure
        }
        val stopped = result as? RunResult.Stopped
        val completed = if (stopped == null) script.steps.size else stopped.stoppedIndex.also {
            require(it in script.steps.indices) { "Invalid runtime stop index." }
        }
        val deviated = stopped?.outcome in setOf(Stop.EXPECT_FAILED, Stop.NOT_FOUND, Stop.AMBIGUOUS)
        val changed = script.apps.any { compiled ->
            val current = currentApps.firstOrNull { it.packageName == compiled.packageName }
            current != null && (compiled.version != null && current.version != null && compiled.version != current.version ||
                compiled.signature != null && current.signature != null && compiled.signature != current.signature)
        }
        val needsRelearn = changed && deviated
        val reply = Reply.Finished(result, script.steps.take(completed),
            if (stopped == null) null else script.steps[completed],
            if (stopped == null) emptyList() else script.steps.drop(completed + 1), needsRelearn)
        return try {
            record(if (stopped == null) "ok" else if (deviated) "miss" else "void", needsRelearn)
            reply
        } catch (_: Exception) {
            // The store may have committed before its reply failed. Preserve the physical result;
            // neither actions nor an uncertain count are repeated here.
            reply.copy(accountingUncertain = true)
        }
    }
}
