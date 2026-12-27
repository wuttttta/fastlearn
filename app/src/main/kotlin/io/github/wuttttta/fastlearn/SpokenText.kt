package io.github.wuttttta.fastlearn

/** Cuts a streamed Markdown answer into sentences to read aloud. Formulas on their own line and code are only shown. */
class SentenceFeed {
    private val buffer = StringBuilder()

    fun add(piece: String): List<String> {
        buffer.append(piece)
        return take(final = false)
    }

    fun end(): List<String> = take(final = true)

    private fun take(final: Boolean): List<String> {
        val out = mutableListOf<String>()
        while (true) {
            val text = buffer.toString()
            val start = text.indexOfFirst { !it.isWhitespace() }
            if (start < 0) break
            val fence = FENCES.firstOrNull { text.startsWith(it, start) }
            if (fence != null) {
                val end = text.indexOf(fence, start + fence.length)
                if (end < 0) {
                    if (final) buffer.clear()
                    break
                }
                buffer.delete(0, end + fence.length)
                continue
            }
            val fenceAt = FENCES.map { text.indexOf(it, start) }.filter { it >= 0 }.minOrNull() ?: Int.MAX_VALUE
            val sentenceEnd = SENTENCE_END.findAll(text, start)
                .firstOrNull { it.value.contains('\n') || it.range.first - start >= SHORTEST }?.range?.last?.plus(1) ?: Int.MAX_VALUE
            val cut = minOf(fenceAt, sentenceEnd)
            if (cut == Int.MAX_VALUE) {
                // A lone "$" or "`" at the end may be the first half of a fence.
                if (final) {
                    plain(text)?.let(out::add)
                    buffer.clear()
                }
                break
            }
            plain(text.substring(0, cut))?.let(out::add)
            buffer.delete(0, cut)
        }
        return out
    }

    private companion object {
        val FENCES = listOf("$$", "```")
        val SENTENCE_END = Regex("""[.!?…]["'”’)\]*_]*\s|\n""")
        const val SHORTEST = 12

        fun plain(markdown: String): String? = markdown
            .replace(Regex("""(?m)^\s*(#{1,6}|>|[-*+]|\d+[.)])\s+"""), "")
            .replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1")
            .replace(Regex("""[*`$#|]|__|\\[()]"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .takeIf { s -> s.any(Char::isLetterOrDigit) }
    }
}

/** Holds back the first characters of an answer until it is clear whether Claude chose to stay silent. */
class SkipFilter {
    private val held = StringBuilder()
    private var decided = false
    var skipped = false
        private set

    /** Text that may be shown now. */
    fun add(piece: String): String {
        if (skipped) return ""
        if (decided) return piece
        held.append(piece)
        val start = held.trimStart()
        if (start.startsWith(MARK, ignoreCase = true)) {
            skipped = true
            return ""
        }
        if (MARK.startsWith(start, ignoreCase = true)) return ""
        decided = true
        return held.toString()
    }

    companion object {
        const val MARK = "[skip]"
    }
}

private fun words(s: String) = Regex("""[\p{L}\p{N}]+""").findAll(s.lowercase()).map { it.value }.toList()

/** True when what the microphone heard is most likely the phone reading [spoken] aloud. */
fun isEcho(heard: String, spoken: String): Boolean {
    val said = words(spoken)
    val got = words(heard)
    if (got.isEmpty()) return true
    // The same words in the same order, close together. A question that only reuses some words isn't an echo.
    return said.indices.any { from ->
        inOrder(got, said.subList(from, minOf(said.size, from + got.size + 2))) >= got.size * 0.7
    }
}

/** How many words the two have in common in the same order. */
private fun inOrder(a: List<String>, b: List<String>): Int {
    var row = IntArray(b.size + 1)
    for (word in a) {
        val next = IntArray(b.size + 1)
        for (j in b.indices) next[j + 1] = if (word == b[j]) row[j] + 1 else maxOf(row[j + 1], next[j])
        row = next
    }
    return row[b.size]
}

/** A short command to be quiet, answered on the spot without asking Claude. */
fun isStop(heard: String): Boolean = words(heard).joinToString(" ") in STOPS

private val STOPS = setOf("stop", "stop it", "ok stop", "okay stop", "please stop", "stop please", "stop talking", "be quiet", "quiet", "enough", "basta", "ferma", "fermati", "stopp", "halt", "silencio", "para")
