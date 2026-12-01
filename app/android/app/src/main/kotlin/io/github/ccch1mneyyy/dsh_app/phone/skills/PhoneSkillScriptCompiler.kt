package io.github.ccch1mneyyy.dsh_app.phone.skills

import java.net.URLEncoder

/** Consumes successful local results, not the model's requested postconditions.
 * Until the runtime result wire is settled, fixtures supply step/resolved/observed_after,
 * input_label, selection(field/label) and local_popup. Raw values live only in this call. */
internal object PhoneSkillScriptCompiler {
    enum class Reason { INELIGIBLE_TRACE, UNSUCCESSFUL_RUN, UNKNOWN_STEP, MISSING_OBSERVATION, PRIVATE_LITERAL, INVALID_INPUT }
    sealed interface Result {
        data class Ready(val script: PhoneSkillScript) : Result
        data class Rejected(val reason: Reason) : Result
    }
    private class CannotCompile(val reason: Reason) : RuntimeException()
    private data class Source(val index: Int, val value: Any, val label: String, val field: String?)
    private data class Binding(val source: Source, val parameter: PhoneSkillScript.Parameter)

    fun compile(trace: PhoneTaskTrace.Snapshot, runs: List<Map<*, *>>,
        apps: List<PhoneSkillScript.App> = emptyList()): Result {
        if (!trace.canDraft || trace.confirmationUnresolved) return Result.Rejected(Reason.INELIGIBLE_TRACE)
        return try {
            Result.Ready(build(runs, apps))
        } catch (failure: CannotCompile) {
            Result.Rejected(failure.reason)
        } catch (_: IllegalArgumentException) {
            Result.Rejected(Reason.INVALID_INPUT)
        }
    }

    private fun build(runs: List<Map<*, *>>, apps: List<PhoneSkillScript.App>): PhoneSkillScript {
        require(runs.isNotEmpty())
        val rows = runs.flatMap { run ->
            if (run["outcome"] != "done") reject(Reason.UNSUCCESSFUL_RUN)
            (run["steps"] as? List<*> ?: throw IllegalArgumentException()).map(::obj)
        }
        val sources = mutableListOf<Source>()
        val steps = rows.mapIndexed { index, row ->
            if (row["outcome"] != null && row["outcome"] != "done") reject(Reason.UNKNOWN_STEP)
            val step = obj(row["step"]).toMutableMap()
            if (step["do"] == "tap_xy") reject(Reason.INELIGIBLE_TRACE)
            val resolved = row["resolved"]?.let(::obj)
            if ("on" in step || step["do"] == "tap") {
                require(resolved != null)
                step["on"] = resolved
            } else if (resolved != null && step["do"] in setOf("type", "scroll", "collect")) {
                step["on"] = resolved
            }
            // A requested expect or a screen-changed flag does not establish an observed condition.
            step["expect"] = row["observed_after"]?.let(::obj) ?: reject(Reason.MISSING_OBSERVATION)
            if (row["local_popup"] == true) step["optional"] = true
            if (step["do"] == "type") {
                val label = row["input_label"] as? String ?: resolved?.get("text") as? String
                    ?: resolved?.get("desc") as? String ?: "input_${index + 1}"
                sources += Source(index, sourceValue(step["text"]), label, null)
            }
            row["selection"]?.let {
                val selected = obj(it)
                val field = selected["field"] as? String
                require(step["do"] == "tap" && field in setOf("text", "desc") && resolved != null)
                sources += Source(index, sourceValue(resolved[field]),
                    selected["label"] as? String ?: "option_${index + 1}", field)
            }
            step
        }
        val rawValues = sources.mapNotNull { it.value as? String }.filter(String::isNotEmpty)
        val names = linkedSetOf<String>()
        val bindings = sources.map { source ->
            val label = source.label.takeUnless { label -> rawValues.any(label::contains) }
                ?.takeIf(String::isNotBlank) ?: "input_${source.index + 1}"
            val base = label.filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "input_${source.index + 1}" }
            var name = base
            var suffix = 2
            while (!names.add(name)) name = "${base}_${suffix++}"
            Binding(source, PhoneSkillScript.Parameter(name, label))
        }
        fun reference(binding: Binding) = mapOf("parameter" to binding.parameter.name)
        fun substitute(value: Any?, index: Int): Any? = when (value) {
            is Map<*, *> -> {
                if (value.keys == setOf("parameter")) {
                    val matching = bindings.filter { it.source.value == value }
                    val binding = matching.singleOrNull() ?: matching.singleOrNull { it.source.index == index }
                        ?: throw IllegalArgumentException()
                    reference(binding)
                } else value.entries.associate { it.key as String to substitute(it.value, index) }
            }
            is List<*> -> value.map { substitute(it, index) }
            is String -> {
                val matching = bindings.filter { it.source.value == value }
                if (matching.isNotEmpty()) {
                    val binding = matching.singleOrNull() ?: matching.singleOrNull { it.source.index == index }
                        ?: throw IllegalArgumentException()
                    reference(binding)
                } else {
                    // Embedded or URL-encoded input cannot be interpolated by the data-only format.
                    if (rawValues.any { raw -> value.contains(raw) ||
                            URLEncoder.encode(raw, Charsets.UTF_8.name()).let { encoded ->
                                encoded != raw && (value.contains(encoded, ignoreCase = true) ||
                                    value.contains(encoded.replace("+", "%20"), ignoreCase = true))
                            } }) reject(Reason.PRIVATE_LITERAL)
                    value
                }
            }
            else -> value
        }
        val compiled = steps.mapIndexed { index, step ->
            // Substitute before inserting our generated references; names themselves are not input values.
            @Suppress("UNCHECKED_CAST")
            val result = (substitute(step, index) as Map<String, Any?>).toMutableMap()
            for (binding in bindings.filter { it.source.index == index }) {
                if (binding.source.field == null) result["text"] = reference(binding)
                else result["on"] = obj(result["on"]).toMutableMap().also {
                    it[binding.source.field] = reference(binding)
                }
            }
            result
        }
        return PhoneSkillScript.parse(mapOf("version" to 1, "revision" to 1, "steps" to compiled,
            "parameters" to bindings.map { mapOf("name" to it.parameter.name, "label" to it.parameter.label) },
            "apps" to apps.map { it.toMap() }))
    }

    private fun sourceValue(value: Any?): Any {
        if (value is String) return value
        val ref = obj(value)
        require(ref.keys == setOf("parameter") && ref["parameter"] is String)
        return ref
    }
    private fun obj(value: Any?): Map<String, Any?> {
        require(value is Map<*, *> && value.keys.all { it is String })
        return value.entries.associate { it.key as String to it.value }
    }
    private fun reject(reason: Reason): Nothing = throw CannotCompile(reason)
}
