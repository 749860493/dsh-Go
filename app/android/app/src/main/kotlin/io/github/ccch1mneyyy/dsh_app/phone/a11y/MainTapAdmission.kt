package io.github.ccch1mneyyy.dsh_app.phone.a11y

import io.github.ccch1mneyyy.dsh_app.phone.runtime.RuntimeFrame

/** Admission shared by the node, ancestor and coordinate exits of a numbered tap. */
internal class MainTapAdmission<N : Any>(
    private val localDismiss: Boolean,
    private val target: ScreenElement,
    private val nativeTarget: N,
    private val originalSources: Set<String>,
    private val withCapture: ((RuntimeFrame, N?) -> Boolean) -> Boolean,
    private val allowed: (Set<String>) -> Boolean,
) {
    fun permits(dispatchNode: N?): Boolean = allowed(originalSources)
}
