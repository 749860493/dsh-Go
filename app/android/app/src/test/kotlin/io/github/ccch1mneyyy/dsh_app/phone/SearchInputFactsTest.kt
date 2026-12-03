package io.github.ccch1mneyyy.dsh_app.phone

import org.junit.Assert.*
import org.junit.Test

class SearchInputFactsTest {
    @Test fun nativeHintDescriptionIdClassAndImeEachIdentifySearch() {
        assertTrue(SafetyRules.isSearchInput("搜索地点", null, null))
        assertTrue(SafetyRules.isSearchInput(null, "Search nearby", null))
        assertTrue(SafetyRules.isSearchInput(null, null, "app:id/search_field"))
        assertTrue(SafetyRules.isSearchInput(null, null, null, "android.widget.SearchView"))
        assertTrue(SafetyRules.isSearchInput(null, null, null, imeSearch = true))
        assertFalse(SafetyRules.isSearchInput("消息", "评论", "com.search.chat:id/message", "android.widget.EditText"))
        assertFalse(SafetyRules.isSearchInput(null, null, null))
    }

    @Test fun nativeSearchFactSkipsSubmitButNotSecretPolicy() {
        val tasks = PhoneTasks().apply { begin(); approve("example.app") }
        val gate = SafetyGate({ PhonePolicies() }, tasks, { null })
        val target = TargetInfo("s1", 1, "输入框", "", "example.app", null,
            false, false, true, isSearchField = true)
        assertSame(SafetyGate.Verdict.Allow, gate.checkWrite(WriteKind.TYPE, target, target.packageName,
            null, typed = "coffee", submit = true))
        assertTrue(gate.checkWrite(WriteKind.TYPE, target.copy(isPassword = true), target.packageName,
            null, typed = "secret", submit = true) is SafetyGate.Verdict.Refuse)
        assertTrue(gate.checkWrite(WriteKind.TYPE, target.copy(isSearchField = false), target.packageName,
            null, typed = "search for coffee", submit = true) is SafetyGate.Verdict.Confirm)
    }

    @Test fun searchWordsAndResourceTokensDoNotMatchResearchComments() {
        for (id in listOf("search_field", "searchField", "etSearch", "SEARCH_INPUT")) {
            assertTrue(id, SafetyRules.isSearchInput(null, null, "example.app:id/$id"))
        }
        assertTrue(SafetyRules.isSearchInput("Search", null, null))
        for (id in listOf("research_comment", "researchComment", "researcher")) {
            assertFalse(id, SafetyRules.isSearchInput("Comment", "Research notes", "example.app:id/$id",
                "android.widget.EditText", imeSearch = false))
        }
        assertFalse(SafetyRules.isSearchInput(null, null, "com.search.app:id/comment"))
    }
}
