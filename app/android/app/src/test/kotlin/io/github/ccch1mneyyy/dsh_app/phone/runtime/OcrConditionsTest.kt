package io.github.ccch1mneyyy.dsh_app.phone.runtime

import io.github.ccch1mneyyy.dsh_app.phone.ScreenSnapshot
import io.github.ccch1mneyyy.dsh_app.phone.a11y.*
import org.junit.Assert.*
import org.junit.Test

class OcrConditionsTest {
    private fun frame(text: String? = null, ocr: Boolean = false): RuntimeFrame {
        val elements = text?.let { listOf(ScreenElement(
            id = 1, windowId = 1, packageName = "sample.app", ref = if (ocr) -1 else 1,
            kind = ElementKind.ITEM, role = if (ocr) "文字区域" else "文本", label = it, fullText = it,
            bounds = Box(0, 0, 100, 20), clickable = false, longClickable = false, editable = false,
            password = false, secret = false, checkable = false, scroll = 0, horizontal = false,
            viewId = null, sensitiveWord = null, listId = null, parentId = null,
            fingerprint = "region|$it", key = it, coordinate = if (ocr) 0 to 0 else null,
            ocrText = it.takeIf { ocr },
        )) }.orEmpty()
        val formatted = FormattedScreen(text.orEmpty(), elements, elements.size, false,
            elements.map { it.key }.toSet(), 0)
        return RuntimeFrame(ScreenSnapshot("s1", formatted.text, "Sample", "sample.app"),
            formatted, elements.map { it.observationKey }, true)
    }

    @Test fun missingBoundOcrRegionIsNotEvidenceThatTheTextDisappeared() {
        val before = frame("Continue", ocr = true)
        val bound = checkNotNull(PhoneSelector.bind(PlanSelector.Id("s1", 1), "s1", before.formatted))
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(PlanCondition.Gone(bound), frame(), null))
    }

    @Test fun nativeReadWithoutOcrCannotSatisfyGoneForPreviouslyRecognizedText() {
        assertEquals(ConditionCheck.Pending, RuntimeConditions.check(
            PlanCondition.Gone(PlanSelector.Literal(text = "Continue")), frame(), frame("Continue", ocr = true)))
    }

    @Test fun disappearanceOfAnOrdinaryNativeElementKeepsItsExistingMeaning() {
        assertEquals(ConditionCheck.Met, RuntimeConditions.check(
            PlanCondition.Gone(PlanSelector.Literal(text = "Continue")), frame(), frame("Continue")))
    }
}
