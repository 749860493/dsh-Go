package io.github.ccch1mneyyy.dsh_app.phone.a11y

import io.github.ccch1mneyyy.dsh_app.phone.runtime.PlanCandidate

/** Native target identity; labels are the original masked names, before display clipping. */
object DispatchTargetMatch {
    data class Identity(
        val windowId: Int,
        val kind: ElementKind,
        val role: String,
        val viewId: String?,
        val label: String,
        val checked: Boolean?,
    )

    sealed interface Result<out T> {
        data class Found<T>(val target: T) : Result<T>
        data object Missing : Result<Nothing>
        data class Ambiguous(val count: Int, val candidates: List<PlanCandidate> = emptyList()) : Result<Nothing>
        data class Replaced(val label: String) : Result<Nothing>
    }

    /** Exact identity and position wins; only a unique unchanged identity may move. */
    fun <T> resolve(
        expected: Identity?,
        previousBounds: Box,
        candidates: List<T>,
        identity: (T) -> Identity?,
        bounds: (T) -> Box,
        exact: (T) -> Boolean,
    ): Result<T> {
        val exactMatches = candidates.filter(exact)
        if (exactMatches.size == 1) return Result.Found(exactMatches.single())
        if (exactMatches.size > 1) return Result.Ambiguous(exactMatches.size)
        // Older captures without native identity retain their exact-match behavior.
        if (expected == null) return Result.Missing
        candidates.firstOrNull { candidate ->
            val current = identity(candidate)
            current != null && current.windowId == expected.windowId &&
                bounds(candidate) == previousBounds && current.label != expected.label
        }?.let { return Result.Replaced(checkNotNull(identity(it)).label) }
        val matches = candidates.filter { identity(it) == expected }
        return when (matches.size) {
            0 -> Result.Missing
            1 -> Result.Found(matches.single())
            else -> Result.Ambiguous(matches.size)
        }
    }

    /** Each failure says what the new capture established; callers attach that capture. */
    fun refusal(result: Result<*>, label: String): String = when (result) {
        Result.Missing -> "目标「${ScreenFormat.clip(label, 30)}」已不在当前屏幕，没有执行；看新屏幕再选。" // l10n:keep
        is Result.Ambiguous -> "当前有 ${result.count} 个相同的「${ScreenFormat.clip(label, 30)}」，位置已变化，无法确定原目标，没有执行；看新屏幕再选。" // l10n:keep
        is Result.Replaced -> "原位置现在是「${ScreenFormat.clip(result.label, 30)}」，没有执行；看新屏幕再选。" // l10n:keep
        is Result.Found -> error("A matched target has no refusal")
    }
}
