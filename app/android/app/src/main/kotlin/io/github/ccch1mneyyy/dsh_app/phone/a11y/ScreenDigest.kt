package io.github.ccch1mneyyy.dsh_app.phone.a11y

/**
 * The screen an action hands back: what the previous one already showed is not repeated.
 *
 * Element ids are handed out in reading order, so when the new screen has the same elements in
 * the same order their ids are the previous screen's ids. Then unchanged lines can be left out —
 * the model still holds the previous screen (or an earlier result in the same turn). When the
 * count differs, a unique-key match may reuse exactly equal observations, with an explicit
 * old-to-current id mapping. Ambiguous matches, large changes or a longer digest send the full
 * screen; no current id has to be guessed from a previous reading order.
 */
internal object ScreenDigest {
    // l10n:keep agent screen format
    private const val NOTE = "提示："
    // l10n:keep agent screen format
    private val ZONES = setOf("顶部", "中部", "底部")
    // l10n:keep agent screen format matcher
    private val ELEMENT_LINE = Regex("""^\s*(?:列表\s+|[+⚠]*)\[(\d+)\]""")
    private val ELEMENT_ID = Regex("""(?:^|\s)[+⚠]*\[(\d+)\]""")

    fun text(previousId: String?, previous: FormattedScreen?, currentId: String, current: FormattedScreen, canReuse: Boolean = true, observationChanged: Boolean = false): String {
        val full = current.text
        if (previous == null || previousId == null || !canReuse || previous.elements.isEmpty() || current.elements.isEmpty()) return full
        if (previous.elements.size != current.elements.size) return aligned(previousId, previous, currentId, current) ?: full
        if (previous.elements.map { it.packageName to it.windowId } != current.elements.map { it.packageName to it.windowId }) return full
        val before = previous.elements.map { it.observationKey }
        val now = current.elements.map { it.observationKey }
        val changed = now.indices.filter { before[it] != now[it] }
        // The text budget may have hidden the only changed element.
        if (changed.isEmpty() && observationChanged) return full
        // l10n:keep agent screen format
        if (changed.isEmpty()) return "${headAndNotes(current)}\n（与 $previousId 相同，编号不变）"
        if (changed.size * 3 > now.size) return full
        val keep = changed.map { it + 1 }.toSet()
        val out = changedLines(current, keep)
        // l10n:keep agent screen format
        out.append("（只列变化：其余 ${now.size - changed.size} 项与 $previousId 相同，编号不变）")
        return out.toString()
    }

    private fun aligned(previousId: String, previous: FormattedScreen, currentId: String, current: FormattedScreen): String? {
        // A budget omission is not an element removal. Only align one element-window context,
        // without secret fields; canReuse already guards full capture/window/IME changes.
        if (previous.hidden != 0 || current.hidden != 0) return null
        val context = previous.elements.first().let { it.packageName to it.windowId }
        if ((previous.elements + current.elements).any { (it.packageName to it.windowId) != context || it.password || it.secret }) return null
        val oldByKey = previous.elements.associateBy { it.key }
        val newByKey = current.elements.associateBy { it.key }
        if (oldByKey.size != previous.elements.size || newByKey.size != current.elements.size) return null

        fun relatedKey(screen: FormattedScreen, id: Int?) = id?.let { screen.element(it)!!.key }
        val reuse = current.elements.mapNotNull { now ->
            val old = oldByKey[now.key] ?: return@mapNotNull null
            if (old.observationKey == now.observationKey &&
                relatedKey(previous, old.listId) == relatedKey(current, now.listId) &&
                relatedKey(previous, old.parentId) == relatedKey(current, now.parentId)) old.id to now.id else null
        }
        val removed = previous.elements.filter { it.key !in newByKey }
        val changedCount = current.elements.size - reuse.size
        if ((changedCount + removed.size) * 3 > maxOf(previous.elements.size, current.elements.size)) return null

        val reusedIds = reuse.map { it.second }.toSet()
        val keep = mutableSetOf<Int>()
        fun include(id: Int?) {
            if (id == null || !keep.add(id)) return
            val element = current.element(id)!!
            include(element.listId)
            include(element.parentId)
        }
        current.elements.filter { it.id !in reusedIds }.forEach { include(it.id) }
        val out = changedLines(current, keep)
        // l10n:keep agent screen format
        out.append("（沿用 $previousId 内容，旧→新编号（逐项）：${mapping(reuse)}")
        // l10n:keep agent screen format
        if (removed.isNotEmpty()) out.append("；本屏消失的旧编号：${removed.joinToString("、") { "[${it.id}]" }}")
        // l10n:keep agent screen format
        out.append("。请用 $currentId 的新编号）")
        return out.toString().takeIf { it.length < current.text.length }
    }

    /** Consecutive old/new runs are pairwise mappings, not interchangeable target ranges. */
    private fun mapping(pairs: List<Pair<Int, Int>>): String {
        fun range(first: Int, last: Int) = if (first == last) "[$first]" else "[$first–$last]"
        val runs = mutableListOf<String>()
        var start = 0
        for (i in 1..pairs.size) {
            if (i < pairs.size && pairs[i].first == pairs[i - 1].first + 1 && pairs[i].second == pairs[i - 1].second + 1) continue
            runs += "${range(pairs[start].first, pairs[i - 1].first)}→${range(pairs[start].second, pairs[i - 1].second)}"
            start = i
        }
        return runs.joinToString("、")
    }

    private fun changedLines(current: FormattedScreen, keep: Set<Int>): StringBuilder {
        val out = StringBuilder()
        for ((index, line) in current.text.split('\n').withIndex()) {
            val id = ELEMENT_LINE.find(line)?.groupValues?.get(1)?.toIntOrNull()
            when {
                index == 0 || line.startsWith(NOTE) -> out.append(line).append('\n')
                id != null -> if (ELEMENT_ID.findAll(line).any { it.groupValues[1].toIntOrNull() in keep }) out.append(line).append('\n')
                // l10n:keep agent screen format
                line.trim() in ZONES -> out.append(line).append('\n')
            }
        }
        return out
    }

    /** Header line(s) and notes only: no element lines, no zone headings. */
    private fun headAndNotes(screen: FormattedScreen): String =
        screen.text.split('\n').filterIndexed { index, line -> index == 0 || line.startsWith(NOTE) }.joinToString("\n")
}
