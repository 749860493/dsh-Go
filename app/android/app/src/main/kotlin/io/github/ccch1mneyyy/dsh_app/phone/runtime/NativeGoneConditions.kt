package io.github.ccch1mneyyy.dsh_app.phone.runtime

import io.github.ccch1mneyyy.dsh_app.phone.a11y.NativeReadObservation

/** Local absence uses the real selector and its original regions, not an invented object id. */
internal object NativeGoneConditions {
    data class Origin(val selector: PlanSelector.Literal, val targets: NativeReadObservation.Targets,
                      val scope: Origin?)

    fun capture(selector: PlanSelector, frame: RuntimeFrame): Origin? {
        if (frame.snapshot.hidden) return null
        val native = frame.formatted.nativeRead ?: return null
        val literal = selector as? PlanSelector.Literal ?: return null
        val effective = literal.bound ?: literal
        val ids = when (val found = PhoneSelector.resolve(literal, frame.formatted)) {
            is SelectorResolution.Found -> listOf(found.element.id)
            is SelectorResolution.Ambiguous -> if (found.scope) return null else found.candidates.map { it.id }
            SelectorResolution.NotFound -> return null
        }
        val targets = native.targets(ids) ?: return null
        val scope = effective.within?.let { capture(it, frame) ?: return null }
        return Origin(literal, targets, scope)
    }

    fun gone(origin: Origin, current: RuntimeFrame): Boolean {
        val native = current.formatted.nativeRead ?: return false
        if (PhoneSelector.resolve(origin.selector, current.formatted) != SelectorResolution.NotFound) return false
        val effective = origin.selector.bound ?: origin.selector
        val scope = origin.scope
        if (scope != null) {
            when (val found = PhoneSelector.resolve(scope.selector, current.formatted)) {
                SelectorResolution.NotFound -> return gone(scope, current)
                is SelectorResolution.Ambiguous -> return false
                is SelectorResolution.Found -> {
                    if (!native.sameRegion(found.element.id, scope.targets)) return false
                    // An ordinal depends on every match inside its scope, not on a shifted prefix.
                    if (effective.index != null && !native.closed(found.element.id)) return false
                }
            }
        } else if (effective.index != null) return false // No complete coverage of other possible windows.
        return native.covers(origin.targets)
    }

    /** Invocation-local region facts only. A partial prefix cannot erase another known region. */
    class Evidence {
        val origins = mutableMapOf<PlanSelector, List<Origin>>()

        fun remember(selector: PlanSelector, frame: RuntimeFrame, replaceComplete: Boolean = true) {
            val origin = capture(selector, frame)
            val complete = replaceComplete && frame.complete && frame.formatted.hidden == 0 && !frame.snapshot.hidden
            if (origin != null) {
                origins[selector] = if (complete) listOf(origin) else (origins[selector].orEmpty() + origin).distinct()
            } else if (complete && PhoneSelector.resolve(selector, frame.formatted) == SelectorResolution.NotFound) {
                origins[selector] = emptyList()
            }
        }
    }
}
