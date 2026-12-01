package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.Json
import java.util.Collections

/** A data-only plan template. Only explicit parameter objects are substituted at invocation. */
internal class PhoneSkillScript private constructor(
    private val document: Map<String, Any?>,
    val revision: Int,
    val parameters: List<Parameter>,
    val steps: List<Map<String, Any?>>,
    val apps: List<App>,
) {
    data class Parameter(val name: String, val label: String)
    data class App(val packageName: String, val version: Long? = null, val signature: String? = null) {
        fun toMap(): Map<String, Any?> = buildMap {
            put("package", packageName)
            version?.let { put("version", it) }
            signature?.let { put("signature", it) }
        }
    }

    fun toMap(): Map<String, Any?> = document

    fun bind(values: Map<String, String>): Map<String, Any?> {
        require(values.keys == parameters.map { it.name }.toSet()) { "Script parameters do not match." }
        fun fill(value: Any?): Any? = when (value) {
            is Map<*, *> -> if (value.keys == setOf("parameter")) values.getValue(value["parameter"] as String)
                else value.entries.associate { it.key as String to fill(it.value) }
            is List<*> -> value.map(::fill)
            else -> value
        }
        return mapOf("steps" to fill(steps))
    }

    companion object {
        const val MAX_DEPTH = 16
        const val MAX_BYTES = PhoneTaskTrace.MAX_BYTES

        /** File/result boundary; the returned tree cannot be changed by a caller retaining its input. */
        fun parse(raw: Map<*, *>): PhoneSkillScript {
            val document = objectValue(freeze(raw, 0))
            keys(document, setOf("version", "revision", "steps", "parameters", "apps"))
            require(integer(document["version"]) == 1L) { "Unsupported script version." }
            val revision = integer(document["revision"])
            require(revision in 1..Int.MAX_VALUE.toLong()) { "Invalid script revision." }
            val parameters = list(document["parameters"]).map {
                val p = objectValue(it)
                keys(p, setOf("name", "label"))
                Parameter(string(p["name"]), string(p["label"]))
            }
            val names = parameters.map { it.name }.toSet()
            require(names.size == parameters.size && names.none { it.isBlank() || it.any(Char::isISOControl) }) {
                "Invalid script parameter names."
            }
            val used = linkedSetOf<String>()
            fun text(value: Any?, parameterOnly: Boolean = false) {
                if (value is String && !parameterOnly) return
                val ref = objectValue(value)
                keys(ref, setOf("parameter"))
                val name = string(ref["parameter"])
                require(name in names) { "Unknown script parameter." }
                used += name
            }
            fun selector(value: Any?) {
                val on = objectValue(value)
                keys(on, emptySet(), setOf("text", "desc", "view_id", "role", "in", "index"))
                require(on.keys.any { it in setOf("text", "desc", "view_id", "role") }) { "Empty script selector." }
                for (key in listOf("text", "desc", "view_id")) if (key in on) text(on[key])
                if ("role" in on) string(on["role"])
                if ("index" in on) require(integer(on["index"]) >= 0) { "Invalid selector index." }
                if ("in" in on) selector(on["in"])
            }
            fun condition(value: Any?) {
                val c = objectValue(value)
                require(c.size == 1) { "Invalid script condition." }
                when (val key = c.keys.single()) {
                    "exists", "gone" -> selector(c[key])
                    "app" -> require(PhoneTaskTrace.safePackage(string(c[key])) != null) { "Invalid condition app." }
                    "changed" -> require(c[key] == true) { "Invalid changed condition." }
                    "text_equals" -> {
                        val equal = objectValue(c[key])
                        keys(equal, setOf("on", "text"))
                        selector(equal["on"])
                        text(equal["text"])
                    }
                    "any", "all" -> list(c[key]).also {
                        require(it.isNotEmpty()) { "Empty script condition." }
                        it.forEach(::condition)
                    }
                    else -> throw IllegalArgumentException("Unsupported script condition.")
                }
            }
            val steps = list(document["steps"]).map(::objectValue)
            require(steps.size in 1..PhoneTaskTrace.MAX_STEPS) { "Invalid script step count." }
            for (step in steps) {
                val operation = string(step["do"])
                val fields = when (operation) {
                    "open" -> setOf("app", "url")
                    "tap" -> setOf("on", "long")
                    "type" -> setOf("on", "text", "submit")
                    "scroll" -> setOf("on", "dir")
                    "key" -> setOf("key")
                    "wait" -> setOf("until")
                    "collect" -> setOf("on", "max_pages")
                    "read" -> emptySet()
                    else -> throw IllegalArgumentException("Unsupported script action.")
                }
                keys(step, setOf("do"), fields + setOf("expect", "optional", "timeout_ms"))
                if ("on" in step) selector(step["on"])
                if ("expect" in step) condition(step["expect"])
                for (key in listOf("optional", "long", "submit")) {
                    if (key in step) require(step[key] is Boolean) { "Invalid script flag." }
                }
                if ("timeout_ms" in step) require(integer(step["timeout_ms"]) > 0) { "Invalid script timeout." }
                when (operation) {
                    "open" -> {
                        require(("app" in step) != ("url" in step)) { "Choose one script open target." }
                        if ("app" in step) require(PhoneTaskTrace.safePackage(string(step["app"])) != null) { "Invalid script app." }
                        else text(step["url"])
                    }
                    "tap" -> require("on" in step) { "Missing script target." }
                    "type" -> text(step["text"], parameterOnly = true)
                    "scroll" -> require(step["dir"] in setOf("up", "down", "left", "right")) { "Invalid scroll direction." }
                    "key" -> require(step["key"] in setOf("back", "home", "recents", "notifications")) { "Invalid script key." }
                    "wait" -> condition(step["until"])
                    "collect" -> if ("max_pages" in step) require(integer(step["max_pages"]) > 0) { "Invalid page count." }
                }
            }
            require(used == names) { "Unused script parameter." }
            val apps = list(document["apps"]).map {
                val app = objectValue(it)
                keys(app, setOf("package"), setOf("version", "signature"))
                val pkg = string(app["package"])
                require(PhoneTaskTrace.safePackage(pkg) != null) { "Invalid script app metadata." }
                val version = if ("version" in app) integer(app["version"]).also {
                    require(it >= 0) { "Invalid app version." }
                } else null
                App(pkg, version, if ("signature" in app) string(app["signature"]) else null)
            }
            require(apps.map { it.packageName }.distinct().size == apps.size) { "Duplicate script app metadata." }
            require(Json.write(document).toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Script is too large." }
            return PhoneSkillScript(document, revision.toInt(), immutable(parameters), immutable(steps), immutable(apps))
        }

        private fun freeze(value: Any?, depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "Script is nested too deeply." }
            return when (value) {
                is Map<*, *> -> Collections.unmodifiableMap(value.entries.associate {
                    string(it.key) to freeze(it.value, depth + 1)
                })
                is List<*> -> immutable(value.map { freeze(it, depth + 1) })
                is String, is Boolean, is Int, is Long, null -> value
                else -> throw IllegalArgumentException("Invalid script value.")
            }
        }
        @Suppress("UNCHECKED_CAST")
        private fun objectValue(value: Any?): Map<String, Any?> =
            value as? Map<String, Any?> ?: throw IllegalArgumentException("Expected a script object.")
        private fun string(value: Any?): String = value as? String ?: throw IllegalArgumentException("Expected script text.")
        private fun list(value: Any?): List<*> = value as? List<*> ?: throw IllegalArgumentException("Expected a script list.")
        private fun integer(value: Any?): Long = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException("Expected a script integer.")
        }
        private fun keys(value: Map<String, Any?>, required: Set<String>, optional: Set<String> = emptySet()) {
            require(value.keys.containsAll(required) && value.keys.all { it in required || it in optional }) { "Invalid script fields." }
        }
        private fun <T> immutable(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))
    }
}
