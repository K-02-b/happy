package com.slopus.happy.chat.markdown

import androidx.compose.runtime.Immutable

/** Keep the delimited source for copying, accessibility and unsupported formulas. */
@Immutable
data class MarkdownMath(val source: String, val latex: String, val display: Boolean)

// Shared bounds for delimiter scanning and the typesetter. Overlong input stays as source.
internal const val MAX_MATH_SOURCE = 1024
internal const val MAX_MATH_PER_LINE = 32
private const val MAX_MATH_LINES = 32

internal object MathDelimiters {
    private data class Delimiter(val open: String, val close: String, val display: Boolean = false)
    private val dollar = Delimiter("$", "$")
    private val dollars = Delimiter("$$", "$$", display = true)
    private val parens = Delimiter("\\(", "\\)")
    private val brackets = Delimiter("\\[", "\\]", display = true)

    private fun opener(text: String, at: Int) = when {
        text.startsWith("$$", at) -> dollars
        text.startsWith("$", at) -> dollar
        text.startsWith("\\(", at) -> parens
        text.startsWith("\\[", at) -> brackets
        else -> null
    }

    private fun close(text: String, start: Int, delimiter: Delimiter): Int? {
        val body = start + delimiter.open.length
        // Dollar openers and closers hug their content; a closer can't start a price.
        if (delimiter == dollar && text.getOrNull(body)?.isWhitespace() != false) return null
        var i = body
        while (i < text.length && i - body <= MAX_MATH_SOURCE) {
            if (text.startsWith(delimiter.close, i)) {
                if (delimiter == dollar && (text.getOrNull(i + 1) == '$' || i == body ||
                        text[i - 1].isWhitespace() || text.getOrNull(i + 1)?.isDigit() == true)) return null
                if (delimiter == dollars && text.getOrNull(i + 2) == '$') return null
                return i
            }
            if (text[i] == '`') return null
            i += if (text[i] == '\\') 2 else 1
        }
        return null
    }

    private fun formula(text: String, start: Int, close: Int, delimiter: Delimiter): MarkdownMath? {
        val latex = text.substring(start + delimiter.open.length, close).trim()
        if (latex.isEmpty()) return null
        return MarkdownMath(text.substring(start, close + delimiter.close.length), latex, delimiter.display)
    }

    /** A display formula starting at the first non-space; its closing delimiter ends the last line. */
    fun display(lines: List<String>, start: Int, first: String): Pair<MarkdownMath, Int>? {
        val delimiter = opener(first, 0)?.takeIf { it.display } ?: return null
        if (first.startsWith("$$$") || first.length > MAX_MATH_SOURCE + 4) return null
        val text = StringBuilder(lines[start].trimStart())
        for (i in start until minOf(lines.size, start + MAX_MATH_LINES)) {
            if (i != start) {
                val line = lines[i]
                if (text.length + line.length >= MAX_MATH_SOURCE + 4) return null
                val trimmed = line.trimStart()
                if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) return null
                text.append('\n').append(line.removeSuffix("\r"))
            }
            val candidate = text.toString().trimEnd()
            val end = close(candidate, 0, delimiter) ?: continue
            if (end + delimiter.close.length != candidate.length) return null
            return formula(candidate, 0, end, delimiter)?.let { it to (i + 1) }
        }
        return null
    }

    /** A line with its code and link targets opaque. Ranges use the original UTF-16 offsets. */
    data class Inline(val start: Int, val end: Int, val math: MarkdownMath? = null)

    fun inline(text: String, protectedEnd: (Int) -> Int?): List<Inline> {
        if ('$' !in text && '\\' !in text) return emptyList()
        val result = ArrayList<Inline>()
        var i = 0
        while (i < text.length && result.size < MAX_MATH_PER_LINE) {
            if (text[i] == '`') {
                val end = codeEnd(text, i)
                i = end
                continue
            }
            protectedEnd(i)?.let { end -> i = end; continue }
            if (text.startsWith("\\$", i)) {
                result += Inline(i, i + 2)
                i += 2
                continue
            }
            val delimiter = opener(text, i)
            if (delimiter != null) {
                val run = if (text[i] == '$') dollarEnd(text, i) else i + delimiter.open.length
                val close = if (run == i + delimiter.open.length) close(text, i, delimiter) else null
                if (close != null) {
                    val math = formula(text, i, close, delimiter)
                    if (math != null) {
                        result += Inline(i, close + delimiter.close.length, math)
                        i = close + delimiter.close.length
                        continue
                    }
                }
                i = run
            } else {
                i += if (text[i] == '\\') 2 else 1
            }
        }
        return result
    }

    private fun dollarEnd(text: String, start: Int): Int {
        var i = start + 1
        while (text.getOrNull(i) == '$') i++
        return i
    }

    private fun codeEnd(text: String, start: Int): Int {
        fun run(at: Int): Int {
            var end = at + 1
            while (text.getOrNull(end) == '`') end++
            return end
        }
        val openEnd = run(start)
        var next = text.indexOf('`', openEnd)
        while (next >= 0) {
            val end = run(next)
            if (end - next == openEnd - start) return end
            next = text.indexOf('`', end)
        }
        return text.length
    }
}