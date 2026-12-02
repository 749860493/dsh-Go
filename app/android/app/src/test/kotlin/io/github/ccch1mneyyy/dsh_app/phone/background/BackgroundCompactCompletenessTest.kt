package io.github.ccch1mneyyy.dsh_app.phone.background

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class BackgroundCompactCompletenessTest(
    private val complete: Boolean?,
    private val nativeOverflow: Int?,
    private val expected: String,
) {
    @Test fun compactOutputSeparatesScanEvidenceFromKnownSerializationOmissions() {
        val elements = listOf(
            Element(1, "按钮", "保留A", Region.MIDDLE),
            Element(2, "文本", "保留B", Region.MIDDLE),
        )
        // Omitted argument models absent metadata without a test-only sentinel.
        val text = if (nativeOverflow == null) {
            BackgroundTree.render("b1", "Demo", true, false, elements,
                background = true, poorTree = false, detailed = false, treeComplete = complete)
        } else {
            BackgroundTree.render("b1", "Demo", true, false, elements,
                background = true, poorTree = false, overflow = nativeOverflow,
                detailed = false, treeComplete = complete)
        }
        assertTrue(text, text.endsWith(expected))
        assertTrue(text.contains("[1] 按钮 保留A"))
        assertTrue(text.contains("[2] 文本 保留B"))
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "scan={0}, nativeOverflow={1}")
        fun cases(): List<Array<Any?>> = listOf(
            arrayOf<Any?>(true, null, "（树扫描完整；已读元素省略数未知）"),
            arrayOf<Any?>(true, 0, "（树扫描完整；已读元素全列出）"),
            arrayOf<Any?>(true, 3, "（树扫描完整；另有 3 项已读元素未列出）"),
            arrayOf<Any?>(false, null, "（树扫描未完整；已读元素省略数未知）"),
            arrayOf<Any?>(false, 0, "（树扫描未完整；已读元素全列出）"),
            arrayOf<Any?>(false, 3, "（树扫描未完整；另有 3 项已读元素未列出）"),
            arrayOf<Any?>(null, null, "（树扫描未知；已读元素省略数未知）"),
            arrayOf<Any?>(null, 0, "（树扫描未知；已读元素全列出）"),
            arrayOf<Any?>(null, 3, "（树扫描未知；另有 3 项已读元素未列出）"),
        )
    }
}
