package io.github.ccch1mneyyy.dsh_app.phone.a11y

import io.github.ccch1mneyyy.dsh_app.phone.SafetyRules
import io.github.ccch1mneyyy.dsh_app.phone.VisualBounds
import org.junit.Assert.*
import org.junit.Test

class MainCoordinateBudgetFactsTest {
    private val screen = Box(0, 0, 400, 800)
    private val targetBounds = Box(20, 480, 180, 520)

    private fun windows(vararg targets: UiNode): List<UiWindow> {
        val fillers = (0 until 80).map { index ->
            UiNode(className = "android.widget.Button", text = "item$index " + "ordinary content ".repeat(5),
                clickable = true, bounds = Box(200, 100 + index * 4, 380, 104 + index * 4))
        }
        val children = fillers + targets
        return listOf(UiWindow(1, WindowKind.APP, "example.app", null, screen,
            UiNode(className = "android.widget.FrameLayout", bounds = screen, children = children)))
    }

    private fun formatted(windows: List<UiWindow>): FormattedScreen = ScreenFormat.format(
        ScreenInput("s1", "Example", "example.app", 400, 800, false, windows))

    @Test fun budgetHiddenActionsKeepLabelsDescriptionsAndIconIds() {
        val targets = listOf(
            UiNode(className = "android.widget.Button", text = "确认支付 ¥23.50", clickable = true, bounds = targetBounds),
            UiNode(className = "android.widget.Button", text = "继续", desc = "删除", clickable = true, bounds = targetBounds),
            UiNode(className = "android.widget.ImageButton", viewId = "example:id/iv_delete", clickable = true, bounds = targetBounds))
        for (target in targets) {
            val windows = windows(target)
            val shown = formatted(windows)
            assertTrue(shown.hidden > 0)
            assertFalse(shown.elements.any { it.bounds == targetBounds })
            val risk = mainCoordinateSafetyTarget("s1", ScreenFormat.index(windows).map { it.element }, 50, 500)!!
            assertNotNull(SafetyRules.sensitiveWord(risk.label, risk.viewId))
            assertEquals("example.app", risk.packageName)
        }
    }

    @Test fun hiddenSecretKeepsItsMaskedFactsBeforeOverlappingAction() {
        val windows = windows(
            UiNode(className = "android.widget.Button", text = "支付", clickable = true, bounds = targetBounds),
            UiNode(className = "android.widget.EditText", hint = "验证码", text = "123456",
                editable = true, bounds = targetBounds))
        val shown = formatted(windows)
        assertFalse(shown.elements.any { it.bounds == targetBounds })
        val risk = mainCoordinateSafetyTarget("s1", ScreenFormat.index(windows).map { it.element }, 50, 500)!!
        assertTrue(SafetyRules.isSecretTarget(risk))
        assertFalse(risk.label.contains("123456"))
        assertNull(mainCoordinateSafetyTarget("s1", ScreenFormat.index(windows).map { it.element }, 190, 500))
    }

    @Test fun hiddenOrdinaryTargetStaysOrdinaryAndSameImageOcrCanAddRisk() {
        val windows = windows(UiNode(className = "android.widget.Button", text = "继续",
            clickable = true, bounds = targetBounds))
        val shown = formatted(windows)
        val elements = ScreenFormat.index(windows).map { it.element }
        assertFalse(shown.elements.any { it.bounds == targetBounds })
        assertNull(mainCoordinateSafetyTarget("s1", elements, 50, 500))
        val ocr = LocalOcrVisual.format(LocalOcrResult.Recognized(listOf(
            LocalOcrResult.Line("发送", 20, 480, 180, 520))), 400, 800,
            VisualBounds(0, 0, 400, 800), ImageGeometry(0, 0, 1f, 1f, 400, 800))
            .numbered(shown.elements.size + 1, 1, "example.app").appendTo(shown)
        val risk = mainCoordinateSafetyTarget("s1", elements, 50, 500, ocr)!!
        assertEquals("发送", SafetyRules.sensitiveWord(risk.label, risk.viewId))
    }
}
