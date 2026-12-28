package io.github.wuttttta.fastlearn

/** The one stretch of lines that differs: lines [from] until [to] of the original became [with]. */
private class Edit(val from: Int, val to: Int, val with: List<String>) {
    val onlyAdds get() = from == to

    companion object {
        fun of(before: List<String>, after: List<String>): Edit {
            val most = minOf(before.size, after.size)
            var start = 0
            while (start < most && before[start] == after[start]) start++
            var end = 0
            while (end < most - start && before[before.size - 1 - end] == after[after.size - 1 - end]) end++
            return Edit(start, before.size - end, after.subList(start, after.size - end))
        }
    }
}

private fun linesOf(text: String) = if (text.isEmpty()) emptyList() else text.split("\n")

/**
 * Puts together what the phone ([mine]) and the website ([theirs]) made of the same [base] text.
 * Where both changed the same lines, the website's come first and the phone's follow, so nothing is lost.
 */
fun merge(base: String, mine: String, theirs: String): String {
    if (mine == base || mine == theirs) return theirs
    if (theirs == base) return mine
    val old = linesOf(base)
    val m = Edit.of(old, linesOf(mine))
    val t = Edit.of(old, linesOf(theirs))
    fun both(first: Edit, second: Edit) = old.subList(0, first.from) + first.with +
        old.subList(first.to, second.from) + second.with + old.subList(second.to, old.size)
    fun starts(long: List<String>, short: List<String>) = long.size >= short.size && long.subList(0, short.size) == short
    val lines = when {
        m.onlyAdds && t.onlyAdds && m.from == t.from -> {
            // One may hold the other already: the website had saved it, but its answer got lost.
            val added = when {
                starts(m.with, t.with) -> m.with
                starts(t.with, m.with) -> t.with
                t.with.last().isNotBlank() && m.with.first().isNotBlank() -> t.with + "" + m.with
                else -> t.with + m.with
            }
            old.subList(0, m.from) + added + old.subList(m.from, old.size)
        }
        m.to <= t.from -> both(m, t)
        t.to <= m.from -> both(t, m)
        else -> {
            val after = t.from + t.with.size
            val site = linesOf(theirs)
            site.subList(0, after) + m.with.filter { it.isNotBlank() && it !in t.with } + site.subList(after, site.size)
        }
    }
    return lines.joinToString("\n")
}

/** Something Claude was asked to do to the notes page. */
sealed interface Write {
    data class Add(val text: String) : Write
    data class Change(val old: String, val new: String) : Write
}

/** Adds a paragraph, by the same rule as the website. */
fun withParagraph(text: String, more: String) = if (text.isBlank()) more else "$text\n\n$more"

/** Null when it can't be done: the words to change have to be there exactly once. */
fun carryOut(write: Write, text: String): String? = when (write) {
    is Write.Add -> withParagraph(text, write.text)
    is Write.Change -> {
        val at = text.indexOf(write.old)
        if (at < 0 || text.indexOf(write.old, at + 1) >= 0) {
            null
        } else {
            val changed = text.replaceRange(at, at + write.old.length, write.new)
            if (write.new.isEmpty()) changed.replace(Regex("\n{3,}"), "\n\n").trim('\n') else changed
        }
    }
}

/** Takes what Claude writes for the notes page out of its answer, so that it is neither shown nor read aloud. */
class WriteFilter {
    private val held = StringBuilder()
    private val found = mutableListOf<Write>()

    /** Text that may be shown now. */
    fun add(piece: String): String {
        held.append(piece)
        return take(final = false)
    }

    fun end(): String = take(final = true)

    /** What was completed since the last call. */
    fun writes(): List<Write> = found.toList().also { found.clear() }

    private fun take(final: Boolean): String {
        val out = StringBuilder()
        while (held.isNotEmpty()) {
            val at = held.indexOf("<")
            if (at != 0) {
                val until = if (at < 0) held.length else at
                out.append(held, 0, until)
                held.delete(0, until)
                continue
            }
            val tag = TAGS.firstOrNull { held.startsWith("<$it>") }
            if (tag != null) {
                val end = held.indexOf("</$tag>")
                if (end < 0) {
                    if (final) held.clear() // broken off in the middle: better not written at all
                    break
                }
                read(tag, held.substring(tag.length + 2, end))
                held.delete(0, end + tag.length + 3)
                continue
            }
            if (!final && TAGS.any { "<$it>".startsWith(held.toString()) }) break
            out.append('<')
            held.deleteCharAt(0)
        }
        return out.toString()
    }

    private fun read(tag: String, inside: String) {
        if (tag == NOTE) {
            inside.trim().takeIf { it.isNotEmpty() }?.let { found.add(Write.Add(it)) }
            return
        }
        val old = between(inside, "old")?.trim().orEmpty()
        val new = between(inside, "new") ?: return
        if (old.isNotEmpty()) found.add(Write.Change(old, new.trim()))
    }

    private fun between(text: String, tag: String): String? {
        val start = text.indexOf("<$tag>")
        val end = text.lastIndexOf("</$tag>")
        return if (start < 0 || end < start) null else text.substring(start + tag.length + 2, end)
    }

    private companion object {
        const val NOTE = "note"
        val TAGS = listOf(NOTE, "change")
    }
}
