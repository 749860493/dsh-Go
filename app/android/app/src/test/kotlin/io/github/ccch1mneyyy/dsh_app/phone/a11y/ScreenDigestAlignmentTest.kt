package io.github.ccch1mneyyy.dsh_app.phone.a11y

import org.junit.Assert.*
import org.junit.Test

class ScreenDigestAlignmentTest {
    private val frame = Box(0, 0, 400, 1400)
    private fun label(i: Int) = "条目 $i：用于核对目标的固定详细说明，文字内容保持不变"
    private fun node(i: Int, text: String = label(i), top: Int = 100 + i * 80, enabled: Boolean = true) =
        UiNode(className = "android.widget.Button", text = text, clickable = true, enabled = enabled,
            bounds = Box(0, top, 400, top + 40))
    private fun nodes() = (1..12).map { node(it) }
    private fun screen(nodes: List<UiNode>, id: String, pkg: String = "example.app", windowId: Int = 1, budget: Int = 3000, previousKeys: Set<String>? = null): FormattedScreen =
        ScreenFormat.format(ScreenInput(id, "示例", pkg, 400, 1400, false,
            listOf(UiWindow(windowId, WindowKind.APP, pkg, null, frame, UiNode(bounds = frame, children = nodes))), charBudget = budget, previousKeys = previousKeys))
    private fun digest(before: FormattedScreen, after: FormattedScreen) = ScreenDigest.text("s7", before, "s8", after, observationChanged = true)

    /** Expand the published mapping, then check it against the real current element table. */
    private fun assertCompleteMapping(before: FormattedScreen, after: FormattedScreen, text: String) {
        val mapping = linkedMapOf<Int, Int>()
        val ranges = Regex("""\[(\d+)(?:–(\d+))?]→\[(\d+)(?:–(\d+))?]""")
        for (match in ranges.findAll(text)) {
            val oldStart = match.groupValues[1].toInt()
            val oldEnd = match.groupValues[2].toIntOrNull() ?: oldStart
            val newStart = match.groupValues[3].toInt()
            val newEnd = match.groupValues[4].toIntOrNull() ?: newStart
            assertEquals(text, oldEnd - oldStart, newEnd - newStart)
            for (offset in 0..oldEnd - oldStart) {
                val oldId = oldStart + offset
                val newId = newStart + offset
                assertNull(text, mapping.put(newId, oldId))
                assertEquals(text, before.element(oldId)!!.observationKey, after.element(newId)!!.observationKey)
                assertEquals(text, before.element(oldId)!!.key, after.element(newId)!!.key)
            }
        }
        assertTrue(text, mapping.isNotEmpty())
        val printed = text.lines().flatMap { line ->
            val first = Regex("""^\s*(?:列表\s+|[+⚠]*)\[(\d+)]""").find(line)?.groupValues?.get(1)?.toIntOrNull()
            listOfNotNull(first) + Regex(""" {3}[+⚠]*\[(\d+)]""").findAll(line).map { it.groupValues[1].toInt() }.toList()
        }.toSet()
        assertEquals(text, after.elements.map { it.id }.toSet(), mapping.keys + printed)
        assertTrue(text, text.contains("请用 s8 的新编号"))
        assertFalse(text, text.contains("编号不变"))
        assertTrue(text, text.length < after.text.length)
    }

    @Test fun insertionKeepsCurrentIdsAndExplicitlyRemapsEveryUnchangedElement() {
        val before = screen(nodes(), "s7")
        for (gap in 0..12) {
            val added = node(99, "新增目标：当前屏幕中的独立按钮", top = 140 + gap * 80)
            val after = screen(nodes() + added, "s8", previousKeys = before.keys)
            val text = digest(before, after)
            assertTrue(text, text.contains("+[${gap + 1}] 按钮 新增目标"))
            assertFalse(text, text.contains(label(1)))
            assertCompleteMapping(before, after, text)
        }
    }

    @Test fun removalInvalidatesTheOldIdAndRemapsSurvivingElements() {
        val before = screen(nodes(), "s7")
        for (removed in 1..12) {
            val after = screen((1..12).filter { it != removed }.map { node(it) }, "s8")
            val text = digest(before, after)
            assertTrue(text, text.contains("本屏消失的旧编号：[$removed]"))
            assertFalse(text, text.contains(label(removed)))
            assertCompleteMapping(before, after, text)
        }
    }

    @Test fun sameKeyWithChangedStateIsPrintedInsteadOfReused() {
        val before = screen(nodes(), "s7")
        val after = screen((1..12).map { node(it, enabled = it != 6) } + node(99, "新增目标", top = 140), "s8")
        val text = digest(before, after)
        assertEquals(before.element(6)!!.key, after.element(7)!!.key)
        assertNotEquals(before.element(6)!!.observationKey, after.element(7)!!.observationKey)
        assertTrue(text, text.contains("[7] 按钮 ${label(6)} · 不可用"))
        assertCompleteMapping(before, after, text)
    }

    @Test fun clippedKeyCannotHideDifferentFullContent() {
        val prefix = "固定内容".repeat(20)
        val before = screen(nodes().drop(1) + node(1, prefix + "甲"), "s7")
        val after = screen(nodes().drop(1) + node(1, prefix + "乙") + node(99, "新增目标", top = 140), "s8")
        assertEquals(before.element(1)!!.key, after.element(2)!!.key)
        val text = digest(before, after)
        assertTrue(text, text.contains("[2] 按钮 ${after.element(2)!!.label}"))
        assertCompleteMapping(before, after, text)
    }

    @Test fun movedGeometryIsNotReusedJustBecauseTheKeyMatches() {
        val before = screen(nodes(), "s7")
        val after = screen((1..12).map { node(it, top = 120 + it * 80) } + node(99, "新增目标", top = 140), "s8")
        assertEquals(after.text, digest(before, after))
    }

    @Test fun duplicateKeysOnEitherSideRequireTheFullScreen() {
        val ordinary = nodes()
        val duplicate = ordinary.drop(1) + node(1, label(2))
        val added = node(99, "新增目标", top = 140)
        for ((oldNodes, newNodes) in listOf(duplicate to ordinary + added, ordinary to duplicate + added)) {
            val before = screen(oldNodes, "s7")
            val after = screen(newNodes, "s8")
            assertEquals(after.text, digest(before, after))
        }
    }

    @Test fun changedContextAndUnavailableComparisonStillSendTheFullScreen() {
        val before = screen(nodes(), "s7")
        val newNodes = nodes() + node(99, "新增目标", top = 140)
        for (after in listOf(screen(newNodes, "s8", pkg = "another.app"), screen(newNodes, "s8", windowId = 2))) {
            assertEquals(after.text, digest(before, after))
        }
        val after = screen(newNodes, "s8")
        assertEquals(after.text, ScreenDigest.text("s7", before, "s8", after, canReuse = false, observationChanged = true))
    }

    @Test fun severalWindowsDoNotUseSingleWindowAlignment() {
        fun format(extra: List<UiNode>, id: String) = ScreenFormat.format(ScreenInput(id, "示例", "example.app", 400, 1400, false,
            listOf(UiWindow(2, WindowKind.APP, "example.app", "弹层", frame, UiNode(bounds = frame, children = extra)),
                UiWindow(1, WindowKind.APP, "example.app", null, frame, UiNode(bounds = frame, children = nodes())))))
        val before = format(listOf(node(98, "原弹层目标", top = 40)), "s7")
        val after = format(listOf(node(98, "原弹层目标", top = 40), node(99, "新增目标", top = 100)), "s8")
        assertEquals(after.text, digest(before, after))
    }

    @Test fun bracketedTextCannotStandInForAnUnprintedCurrentElement() {
        val labelled = nodes().drop(1) + node(1, "标签内的 [1] 和 [99999999999999999999] 不是元素编号")
        val before = screen(labelled, "s7")
        val after = screen(labelled + node(99, "新增目标", top = 140), "s8")
        assertCompleteMapping(before, after, digest(before, after))
    }

    @Test fun hiddenBudgetIsNotMistakenForElementsAppearingOrDisappearing() {
        val all = nodes()
        for ((oldBudget, newBudget) in listOf(250 to 3000, 3000 to 250)) {
            val before = screen(all, "s7", budget = oldBudget)
            val after = screen(all + node(99, "新增目标", top = 140), "s8", budget = newBudget)
            assertNotEquals(before.elements.size, after.elements.size)
            assertTrue(before.hidden > 0 || after.hidden > 0)
            assertEquals(after.text, digest(before, after))
        }
    }

    @Test fun secretFieldsKeepTheFullScreenAndExistingMasking() {
        for ((password, hint) in listOf(true to "Password", false to "验证码")) {
            val secret = UiNode(className = "android.widget.EditText", hint = hint, text = "never-expose-secret",
                editable = true, password = password, bounds = Box(0, 20, 400, 60))
            val before = screen(nodes() + secret, "s7")
            val after = screen(nodes() + secret + node(99, "新增目标", top = 140), "s8")
            assertEquals(after.text, digest(before, after))
            assertFalse(after.text.contains("never-expose-secret"))
        }
    }

    @Test fun newListChildIncludesItsCurrentListHeader() {
        fun list(children: List<UiNode>) = UiNode(className = "android.widget.ScrollView", desc = "候选清单", bounds = frame,
            scrollable = true, scroll = Scroll.FORWARD, children = children)
        val before = screen(listOf(list(nodes())), "s7")
        val after = screen(listOf(list(nodes() + node(99, "新增目标", top = 500))), "s8")
        val text = digest(before, after)
        assertTrue(text, text.contains("列表 [1] 候选清单 · 可下滑"))
        assertTrue(text, text.contains("新增目标"))
        assertCompleteMapping(before, after, text)
    }

    @Test fun changedParentCannotReuseAChildWithTheSameFingerprint() {
        val child = node(99, "子控件目标", top = 130)
        fun parent(name: String, children: List<UiNode>) = UiNode(className = "android.widget.Button", text = name,
            clickable = true, bounds = Box(0, 80, 400, 170), children = children)
        val before = screen(listOf(parent("父行甲", listOf(child)), parent("父行乙", emptyList())) + nodes(), "s7")
        val after = screen(listOf(parent("父行甲", emptyList()), parent("父行乙", listOf(child))) + nodes() + node(98, "新增目标", top = 1100), "s8")
        val oldChild = before.elements.single { it.label == "子控件目标" }
        val newChild = after.elements.single { it.label == "子控件目标" }
        assertEquals(oldChild.observationKey, newChild.observationKey)
        assertNotEquals(before.element(oldChild.parentId!!)!!.key, after.element(newChild.parentId!!)!!.key)
        val text = digest(before, after)
        assertTrue(text, text.contains("[${newChild.id}] 按钮 子控件目标"))
        assertTrue(text, text.contains("[${newChild.parentId}] 按钮 父行乙"))
        assertCompleteMapping(before, after, text)
    }

    @Test fun mergedNewRowsKeepEveryCurrentNumberAndWarning() {
        val left = UiNode(className = "android.widget.Button", text = "左侧", clickable = true, bounds = Box(0, 80, 150, 120))
        val right = UiNode(className = "android.widget.Button", text = "发送", clickable = true, bounds = Box(220, 80, 400, 120))
        val before = screen(nodes() + left, "s7")
        val after = screen(nodes() + left + right, "s8")
        val text = digest(before, after)
        assertTrue(text, text.contains("[1] 按钮 左侧   ⚠[2] 按钮 发送"))
        assertCompleteMapping(before, after, text)
    }
}
