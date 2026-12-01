package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.Json
import io.github.ccch1mneyyy.dsh_app.phone.PhoneScreen
import io.github.ccch1mneyyy.dsh_app.phone.runtime.OpenTarget
import io.github.ccch1mneyyy.dsh_app.phone.runtime.PlanAction
import io.github.ccch1mneyyy.dsh_app.phone.runtime.PlanCondition
import org.junit.Assert.*
import org.junit.Test

class PhoneSkillScriptCompilerTest {
    private fun fixture(name: String): Map<*, *> = javaClass.getResourceAsStream("/phone/skills/$name.json")!!
        .bufferedReader().use { Json.parseStrict(it.readText(), 16) as Map<*, *> }
    private fun trace(size: Int = 3) = PhoneTaskTrace.Snapshot(PhoneTaskTrace.OwnerKey(1, 1),
        List(size) { PhoneTaskTrace.Step(PhoneTaskTrace.Action.TAP, PhoneScreen.MAIN, PhoneTaskTrace.Role.BUTTON,
            null, PhoneTaskTrace.Receipt.RETURNED_OK, postObservationAvailable = true) },
        ended = true, eligible = true, gap = null)
    private fun compile(run: Map<*, *>, source: PhoneTaskTrace.Snapshot = trace()) =
        PhoneSkillScriptCompiler.compile(source, listOf(run), listOf(PhoneSkillScript.App("com.example.shop", 1L, "installed-signature")))
    private fun ready(run: Map<*, *>): PhoneSkillScript = (compile(run) as PhoneSkillScriptCompiler.Result.Ready).script
    private fun one(step: Map<String, Any?>, resolved: Map<String, Any?>?, observed: Map<String, Any?>,
        extra: Map<String, Any?> = emptyMap()) = mapOf("outcome" to "done", "steps" to listOf(
            mapOf("outcome" to "done", "step" to step, "resolved" to resolved, "observed_after" to observed) + extra))

    @Test fun threeStepSearchCompilesOneParameterAndUsesObservedPostconditions() {
        val run = fixture("search-run")
        val before = Json.write(run)
        val script = ready(run)
        assertEquals(3, script.steps.size)
        assertEquals(listOf(PhoneSkillScript.Parameter("搜索", "搜索")), script.parameters)
        assertEquals(mapOf("parameter" to "搜索"), script.steps.last()["text"])
        assertEquals(mapOf("exists" to mapOf("text" to "综合", "role" to "tab")), script.steps.last()["expect"])
        val target = script.steps[1]["on"] as Map<*, *>
        assertEquals("com.example.shop:id/search", target["view_id"])
        assertFalse(target.containsKey("screen"))
        assertFalse(target.containsKey("id"))
        assertFalse(Json.write(script.toMap()).contains("private-query-417"))
        assertEquals(before, Json.write(run))
    }

    @Test fun localPopupBecomesOptionalWithoutGuessingFromItsLabel() {
        val run = fixture("popup-run")
        val script = ready(run)
        assertEquals(true, script.steps[1]["optional"])
        assertEquals(1, script.parameters.size)
        val unmarked = one(mapOf("do" to "tap", "on" to mapOf("screen" to "s1", "id" to 1)),
            mapOf("text" to "以后再说"), mapOf("gone" to mapOf("text" to "以后再说")))
        assertFalse(ready(unmarked).steps.single().containsKey("optional"))
    }

    @Test fun uncertaintyCoordinatesAndUserInterventionNeverCompile() {
        assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.UNKNOWN_STEP),
            compile(fixture("unknown-run")))
        for (source in listOf(trace().copy(userIntervened = true), trace().copy(confirmationUnresolved = true),
            trace().copy(steps = listOf(trace().steps.first()).map {
                it.copy(action = PhoneTaskTrace.Action.TAP_XY)
            }), trace().copy(gap = PhoneTaskTrace.Gap.UNCERTAIN_RESULT))) {
            assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.INELIGIBLE_TRACE),
                compile(fixture("search-run"), source))
        }
        assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.UNSUCCESSFUL_RUN),
            compile(mapOf("outcome" to "timeout", "steps" to emptyList<Any>())))
    }

    @Test fun requestedExpectationAndChangedFlagCannotInventAnObservedState() {
        val run = mapOf("outcome" to "done", "steps" to listOf(mapOf(
            "step" to mapOf("do" to "tap", "on" to mapOf("screen" to "s1", "id" to 1),
                "expect" to mapOf("exists" to mapOf("text" to "Result"))),
            "resolved" to mapOf("text" to "Search"), "screen_changed" to true)))
        assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.MISSING_OBSERVATION), compile(run))
    }

    @Test fun typedTextEchoAndContaminatedLabelAreNotPersisted() {
        val value = "private-query-417"
        val on = mapOf("view_id" to "com.example.shop:id/query", "role" to "input")
        val script = ready(one(mapOf("do" to "type", "text" to value), on,
            mapOf("text_equals" to mapOf("on" to on, "text" to value)), mapOf("input_label" to "Query: $value")))
        assertFalse(Json.write(script.toMap()).contains(value))
        assertEquals(1, script.parameters.size)
        val plan = script.bind(mapOf(script.parameters.single().name to "replacement"))
        assertEquals("replacement", (plan.steps.single().expect as PlanCondition.TextEquals).text)
    }

    @Test fun embeddedInputInSelectorsOrUrlsIsNotSavedAsLiteralText() {
        val value = "私有查询"
        val source = mapOf("do" to "type", "text" to value)
        for (condition in listOf(
            mapOf("exists" to mapOf("text" to "Results for $value")),
            mapOf("exists" to mapOf("desc" to "https://example.test/?q=%e7%a7%81%e6%9c%89%e6%9f%a5%e8%af%a2")),
        )) assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.PRIVATE_LITERAL),
            compile(one(source, mapOf("role" to "input"), condition, mapOf("input_label" to "Query"))))
    }

    @Test fun selectedOptionNeedsAnExplicitParameterSource() {
        val selected = "价格最低"
        val step = mapOf("do" to "tap", "on" to mapOf("screen" to "s2", "id" to 4))
        val resolved = mapOf("text" to selected, "role" to "button")
        val observation = mapOf("exists" to mapOf("text" to "排序完成", "role" to "tab"))
        val script = ready(one(step, resolved, observation,
            mapOf("selection" to mapOf("field" to "text", "label" to "排序"))))
        assertEquals(listOf(PhoneSkillScript.Parameter("排序", "排序")), script.parameters)
        assertFalse(Json.write(script.toMap()).contains(selected))
        assertEquals(mapOf("parameter" to "排序"), (script.steps.single()["on"] as Map<*, *>)["text"])
        assertTrue(ready(one(step, resolved, observation)).parameters.isEmpty())
    }

    @Test fun preRedactedRuntimeParametersAreRenamedFromTheInputLabel() {
        val source = mapOf("parameter" to "runtime_input_9")
        val on = mapOf("role" to "input", "view_id" to "example:id/query")
        val script = ready(one(mapOf("do" to "type", "text" to source), on,
            mapOf("text_equals" to mapOf("on" to on, "text" to source)), mapOf("input_label" to "Query")))
        assertEquals(listOf(PhoneSkillScript.Parameter("Query", "Query")), script.parameters)
        assertFalse(Json.write(script.toMap()).contains("runtime_input_9"))
    }

    @Test fun inputMatchingStructuralConstantsDoesNotRewriteOperationsRolesOrResourceIds() {
        for (value in listOf("type", "tap", "input", "a")) {
            val result = compile(one(mapOf("do" to "type", "text" to value),
                mapOf("role" to "input", "view_id" to "com.example.shop:id/query"),
                mapOf("exists" to mapOf("role" to "tab", "text" to "综合")), mapOf("input_label" to "Query")))
            assertTrue("Structural constants are not input provenance: $value", result is PhoneSkillScriptCompiler.Result.Ready)
            val step = (result as PhoneSkillScriptCompiler.Result.Ready).script.steps.single()
            assertEquals("type", step["do"])
            assertEquals("input", (step["on"] as Map<*, *>)["role"])
            assertEquals("com.example.shop:id/query", (step["on"] as Map<*, *>)["view_id"])
        }
    }

    @Test fun normalizedEchoCannotBePersistedOrPretendToEqualTheUnmodifiedParameter() {
        for ((typed, echoed) in listOf("  private-query-417  " to "private-query-417",
            "ＰＲＩＶＡＴＥ４１７" to "PRIVATE417")) {
            val on = mapOf("role" to "input", "view_id" to "example:id/query")
            val run = one(mapOf("do" to "type", "text" to typed), on,
                mapOf("text_equals" to mapOf("on" to on, "text" to echoed)), mapOf("input_label" to "Query"))
            assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.PRIVATE_LITERAL), compile(run))
            val labelOnly = ready(one(mapOf("do" to "type", "text" to typed), on,
                mapOf("exists" to mapOf("text" to "Done")), mapOf("input_label" to "Query $echoed")))
            assertFalse(Json.write(labelOnly.toMap()).contains(echoed))
        }
    }

    @Test fun aLaterStaticButtonWithTheSameTextCannotBecomeTheNextInput() {
        val on = mapOf("role" to "input", "view_id" to "example:id/query")
        val input = (one(mapOf("do" to "type", "text" to "Search"), on,
            mapOf("text_equals" to mapOf("on" to on, "text" to "Search")), mapOf("input_label" to "Query"))["steps"] as List<*>).single()
        val button = (one(mapOf("do" to "tap", "on" to mapOf("screen" to "s2", "id" to 2)),
            mapOf("text" to "Search", "role" to "button"), mapOf("exists" to mapOf("text" to "Done")))["steps"] as List<*>).single()
        val result = compile(mapOf("outcome" to "done", "steps" to listOf(input, button)))
        assertEquals(PhoneSkillScriptCompiler.Result.Rejected(PhoneSkillScriptCompiler.Reason.PRIVATE_LITERAL), result)
    }

    @Test fun aUrlIsAnInvocationParameterEvenWithoutATypedValue() {
        val url = "https://example.test/search?q=private-query-417"
        val script = ready(one(mapOf("do" to "open", "url" to url), null,
            mapOf("app" to "com.example.shop")))
        assertEquals(listOf(PhoneSkillScript.Parameter("url", "url")), script.parameters)
        assertEquals(mapOf("parameter" to "url"), script.steps.single()["url"])
        assertFalse(Json.write(script.toMap()).contains("private-query-417"))
        val replacement = "https://example.test/search?q=another"
        val bound = script.bind(mapOf("url" to replacement)).steps.single().action as PlanAction.Open
        assertEquals(OpenTarget.Url(replacement), bound.target)
    }
}
