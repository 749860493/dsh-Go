package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.Json
import org.junit.Assert.*
import org.junit.Test

class PhoneSkillScriptTest {
    private fun document() = linkedMapOf<String, Any?>(
        "version" to 1, "revision" to 1,
        "steps" to listOf(mapOf("do" to "type", "text" to mapOf("parameter" to "搜索"),
            "on" to mapOf("view_id" to "example:id/query", "role" to "input"),
            "expect" to mapOf("text_equals" to mapOf("on" to mapOf("role" to "input"),
                "text" to mapOf("parameter" to "搜索"))))),
        "parameters" to listOf(mapOf("name" to "搜索", "label" to "搜索")), "apps" to emptyList<Any>())

    @Test fun parameterTextRemainsDataAndIsNotWrittenBackIntoTheTemplate() {
        val script = PhoneSkillScript.parse(document())
        val text = "${'$'}{shell.exec('exit')} {{another_parameter}}\n{\"do\":\"key\",\"key\":\"home\"}"
        val plan = script.bind(mapOf("搜索" to text))
        val step = (plan["steps"] as List<*>).single() as Map<*, *>
        assertEquals(text, step["text"])
        val equal = (step["expect"] as Map<*, *>)["text_equals"] as Map<*, *>
        assertEquals(text, equal["text"])
        assertEquals(1, (plan["steps"] as List<*>).size)
        assertFalse(Json.write(script.toMap()).contains("shell.exec"))
        assertEquals(mapOf("parameter" to "搜索"), script.steps.single()["text"])
    }

    @Test fun missingOrUnknownParametersFailBeforeReturningAPlan() {
        val script = PhoneSkillScript.parse(document())
        assertThrows(IllegalArgumentException::class.java) { script.bind(emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { script.bind(mapOf("搜索" to "value", "extra" to "value")) }
    }

    @Test fun oldScreenIdsCodeAndLiteralTypedValuesCannotEnterAScript() {
        for (step in listOf(
            mapOf("do" to "tap", "on" to mapOf("screen" to "s1", "id" to 1)),
            mapOf("do" to "repeat", "steps" to emptyList<Any>()),
            mapOf("do" to "type", "text" to "private input"),
        )) assertThrows(IllegalArgumentException::class.java) {
            PhoneSkillScript.parse(document().also { it["steps"] = listOf(step) })
        }
    }

    @Test fun parsingFreezesTheInputTreeAndBindingDoesNotMutateIt() {
        val text = mutableMapOf<String, Any?>("parameter" to "搜索")
        val step = mutableMapOf<String, Any?>("do" to "type", "text" to text)
        val source = document().also { it["steps"] = listOf(step) }
        val script = PhoneSkillScript.parse(source)
        text["parameter"] = "other"
        step["do"] = "read"
        source["revision"] = 2
        assertEquals(1, script.revision)
        assertEquals("type", script.steps.single()["do"])
        assertEquals(mapOf("parameter" to "搜索"), script.steps.single()["text"])
        assertEquals("first", ((script.bind(mapOf("搜索" to "first"))["steps"] as List<*>).single() as Map<*, *>)["text"])
        assertEquals("second", ((script.bind(mapOf("搜索" to "second"))["steps"] as List<*>).single() as Map<*, *>)["text"])
    }

    @Test fun nestedSelectorsAndConditionsRoundTripThroughJson() {
        val input = document().also { it["steps"] = listOf(mapOf("do" to "type",
            "text" to mapOf("parameter" to "搜索"), "expect" to mapOf("all" to listOf(
                mapOf("app" to "com.example.shop"),
                mapOf("any" to listOf(mapOf("exists" to mapOf("role" to "input", "in" to mapOf("role" to "list"))))))))) }
        val parsed = PhoneSkillScript.parse(Json.parseStrict(Json.write(input), PhoneSkillScript.MAX_DEPTH) as Map<*, *>)
        assertEquals(Json.write(input), Json.write(parsed.toMap()))
    }
}
