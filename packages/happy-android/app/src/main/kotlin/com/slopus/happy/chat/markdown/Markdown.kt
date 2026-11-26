package com.slopus.happy.chat.markdown

import androidx.compose.runtime.Immutable
import com.slopus.happy.agent.HappyLink
import com.slopus.happy.agent.HappyUrls

// happy-app's components/markdown parser (parseMarkdown.ts,
// parseMarkdownBlock.ts, parseMarkdownSpans.ts): a line-oriented subset of
// markdown, the one the chat renders. Pure Kotlin; rows parse off the main
// thread and hand the blocks to Compose.

enum class SpanStyle { Italic, Bold, Semibold, Code }

/** [button]: a link whose title is exactly `button` (API.md, "Buttons"); only a Happy link is ever shown as one. */
@Immutable
data class MarkdownSpan(
    val styles: Set<SpanStyle>, val text: String, val url: String? = null, val button: Boolean = false,
    val math: MarkdownMath? = null,
)

@Immutable
sealed interface MarkdownBlock {
    data class Text(val content: List<MarkdownSpan>) : MarkdownBlock
    data class Header(val level: Int, val content: List<MarkdownSpan>) : MarkdownBlock
    data class ListItem(val depth: Int, val spans: List<MarkdownSpan>)
    data class BulletList(val items: List<ListItem>) : MarkdownBlock
    data class NumberedItem(val number: Int, val depth: Int, val spans: List<MarkdownSpan>)
    data class NumberedList(val items: List<NumberedItem>) : MarkdownBlock
    data class CodeBlock(val language: String?, val content: String) : MarkdownBlock
    data class Mermaid(val content: String) : MarkdownBlock
    data class Math(val formula: MarkdownMath) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    /** `<options>` the agent offers; tapping one sends it as the next message. */
    data class Options(val items: List<String>) : MarkdownBlock
    data class Table(val headers: List<List<MarkdownSpan>>, val rows: List<List<List<MarkdownSpan>>>) : MarkdownBlock
    data class Image(val alt: String, val url: String) : MarkdownBlock
    /** The well-formed Happy links titled `button` in the block before, lifted out of it, in order: one button each. */
    data class Buttons(val links: List<MarkdownSpan>) : MarkdownBlock
}

private val LINK_DESTINATION = """\(((?:[^()]|\([^()]*\))+)\)"""
private val SPAN_PATTERN = Regex("""(\*\*(.*?)(?:\*\*|$))|(\*(.*?)(?:\*|$))|(\[([^\]]*)\](?:$LINK_DESTINATION)?)|(`(.*?)(?:`|$))""")
private val MATH_LINK_DESTINATION = Regex(LINK_DESTINATION)
private val URL_PATTERN = Regex("""https?://[^\s<]+""")
private val TRAILING_PUNCTUATION = Regex("""[),.;:!?]$""")
private val TABLE_SEPARATOR = Regex("""^[|\s\-:=]*$""")
private val OPTION = Regex("""<option>(.*?)</option>""")
private val IMAGE = Regex("""^!\[([^\]]*)\]\(([^)]+)\)$""")
private val NUMBERED = Regex("""^(\d+)\.\s+""")
private val BULLET = Regex("""^([-*+])\s+""")
private val HTTP_URL = Regex("^https?://", RegexOption.IGNORE_CASE)
/** A link's destination, bare or in `<>`, then an optional title in `"`, `'` or parentheses. */
private val LINK_TARGET = Regex("""(?:<([^<>\n]*)>|(\S+))(?:\s+(?:"([^"]*)"|'([^']*)'|\(([^()]*)\)))?""")
/** A settings link's host, internal or in an instance link, well-formed or not. */
private val SETTINGS_HOST = Regex("^happy://(?:[a-z][a-z0-9]{23}/)?settings(?:[/?#]|$)")

fun isHttpMarkdownLink(url: String): Boolean = HTTP_URL.containsMatchIn(url.trim())

fun parseMarkdown(markdown: String): List<MarkdownBlock> = parseMarkdownBlocks(markdown)

/**
 * [markdown] parsed as a whole document (a file, an artifact): its opening
 * YAML frontmatter is a `yaml` code block ([MarkdownFrontmatter]). A
 * conversation's messages are not read this way: one that opens with a rule
 * is not a document, and would change shape as it streams once a second
 * rule arrived.
 */
fun parseMarkdownDocument(markdown: String): List<MarkdownBlock> = parseMarkdownBlocks(markdown, frontmatter = true)

/**
 * YAML frontmatter: a document whose very first line is exactly `---`,
 * closed by a later line that is exactly `---` or `...`. Read by CommonMark
 * it is a rule and a setext heading holding every line of the YAML; the
 * renderers show it as a `yaml` code block instead. Only the start of a
 * document opens one, and one that never closes is not one. iOS's
 * `MarkdownFrontmatter` is the same rules.
 */
object MarkdownFrontmatter {
    /** The index of the line closing the frontmatter [lines] (a document split on '\n') open with, null when they open with none. */
    fun closingLine(lines: List<String>): Int? {
        if (lines.isEmpty() || bare(lines[0].removePrefix("\uFEFF")) != "---") return null
        for (index in 1 until lines.size) {
            val line = bare(lines[index])
            if (line == "---" || line == "...") return index
        }
        return null
    }

    /** The YAML between the opening line and the one at [close]. */
    fun content(lines: List<String>, close: Int): String = lines.subList(1, close).joinToString("\n", transform = ::bare)

    /**
     * The document's frontmatter, fences included and as written, and what
     * follows it; null when it has none. For the passes that rewrite a
     * document's Markdown before it is parsed, which leave YAML alone.
     */
    fun split(markdown: String): Pair<String, String>? {
        val lines = markdown.split('\n')
        val close = closingLine(lines) ?: return null
        return lines.subList(0, close + 1).joinToString("\n") to lines.subList(close + 1, lines.size).joinToString("\n")
    }

    /** A line without the '\r' a CRLF file leaves at its end. */
    private fun bare(line: String): String = line.removeSuffix("\r")
}

/**
 * [markdown] parsed for one connection: a settings link to a page [hasPage]
 * says it hasn't is its label as inert text, inline or asking to be a
 * button (API.md, "Settings links"). Null [hasPage] leaves every link.
 */
fun parseMarkdown(markdown: String, hasPage: ((String) -> Boolean)?): List<MarkdownBlock> =
    parseMarkdownBlocks(markdown).let { blocks -> if (hasPage == null) blocks else settleSettingsLinks(blocks, hasPage) }

/** [blocks] with every settings link to a page [hasPage] hasn't made its words; a block with none is the same object. */
fun settleSettingsLinks(blocks: List<MarkdownBlock>, hasPage: (String) -> Boolean): List<MarkdownBlock> {
    fun inert(span: MarkdownSpan): Boolean {
        val url = span.url ?: return false
        if (!SETTINGS_HOST.containsMatchIn(url)) return false
        val parsed = HappyUrls.parse(url) ?: return false
        // An instance link's page is that installation's to have; it opens there.
        return parsed.instanceId == null && (parsed.link as? HappyLink.Settings)?.page?.let(hasPage) == false
    }
    fun settle(spans: List<MarkdownSpan>): List<MarkdownSpan> =
        if (spans.none(::inert)) spans else spans.map { if (inert(it)) it.copy(url = null, button = false) else it }
    var changed = false
    val out = ArrayList<MarkdownBlock>(blocks.size)
    for (block in blocks) {
        val settled: MarkdownBlock = when (block) {
            is MarkdownBlock.Text -> settle(block.content).let { if (it === block.content) block else MarkdownBlock.Text(it) }
            is MarkdownBlock.Header -> settle(block.content).let { if (it === block.content) block else MarkdownBlock.Header(block.level, it) }
            is MarkdownBlock.BulletList ->
                if (block.items.none { item -> item.spans.any(::inert) }) block else MarkdownBlock.BulletList(block.items.map { it.copy(spans = settle(it.spans)) })
            is MarkdownBlock.NumberedList ->
                if (block.items.none { item -> item.spans.any(::inert) }) block else MarkdownBlock.NumberedList(block.items.map { it.copy(spans = settle(it.spans)) })
            is MarkdownBlock.Table ->
                if ((block.headers + block.rows.flatten()).none { cell -> cell.any(::inert) }) block
                else MarkdownBlock.Table(block.headers.map(::settle), block.rows.map { row -> row.map(::settle) })
            // A button that opens nothing is its words, in its place among the others.
            is MarkdownBlock.Buttons -> {
                if (block.links.none(::inert)) block
                else {
                    changed = true
                    val live = ArrayList<MarkdownSpan>()
                    for (link in block.links) {
                        if (!inert(link)) { live += link; continue }
                        if (live.isNotEmpty()) out += MarkdownBlock.Buttons(live.toList()).also { live.clear() }
                        out += MarkdownBlock.Text(listOf(MarkdownSpan(link.styles, link.text)))
                    }
                    if (live.isEmpty()) continue
                    MarkdownBlock.Buttons(live)
                }
            }
            else -> block
        }
        if (settled !== block) changed = true
        out += settled
    }
    return if (changed) out else blocks
}

private fun MutableList<MarkdownSpan>.pushTextWithAutoLinks(text: String, styles: Set<SpanStyle>) {
    var lastIndex = 0
    for (match in URL_PATTERN.findAll(text)) {
        val plain = text.substring(lastIndex, match.range.first)
        if (plain.isNotEmpty()) add(MarkdownSpan(styles, plain))
        var url = match.value
        var trailing = ""
        while (TRAILING_PUNCTUATION.containsMatchIn(url)) {
            trailing = url.last() + trailing
            url = url.dropLast(1)
        }
        if (url.isNotEmpty()) add(MarkdownSpan(styles, url, url))
        if (trailing.isNotEmpty()) add(MarkdownSpan(styles, trailing))
        lastIndex = match.range.last + 1
    }
    if (lastIndex < text.length) add(MarkdownSpan(styles, text.substring(lastIndex)))
}

fun parseMarkdownSpans(markdown: String, header: Boolean): List<MarkdownSpan> = ArrayList<MarkdownSpan>().also { it.addSpans(markdown, header, emptySet()) }

/**
 * [markdown]'s spans, each with [styles] over its own. Bold and italic are
 * read again inside, so a link or code in them is one, in their style
 * (`**[X](url)**` is one bold link).
 */
private fun MutableList<MarkdownSpan>.addSpans(markdown: String, header: Boolean, styles: Set<SpanStyle>) {
    val tokens = mathTokens(markdown)
    // Keep offsets aligned with the original line but hide TeX punctuation
    // from Markdown. Emphasis can still wrap an entire formula.
    val masked = if (tokens.isEmpty()) markdown else StringBuilder(markdown).apply {
        for (token in tokens) for (i in token.start until token.end) setCharAt(i, 'x')
    }.toString()
    fun plain(start: Int, end: Int, style: Set<SpanStyle>, url: String? = null, autoLinks: Boolean = true) {
        fun text(value: String) {
            if (value.isEmpty()) return
            if (autoLinks && url == null) pushTextWithAutoLinks(value, style)
            else add(MarkdownSpan(style, value, url))
        }
        var at = start
        for (token in tokens) {
            if (token.start < start || token.end > end) continue
            text(markdown.substring(at, token.start))
            val math = token.math
            add(MarkdownSpan(style, math?.source ?: "$", url, math = math))
            at = token.end
        }
        text(markdown.substring(at, end))
    }
    fun parse(part: String, offset: Int, style: Set<SpanStyle>) {
        var lastIndex = 0
        for (match in SPAN_PATTERN.findAll(part)) {
            if (match.value.isEmpty()) continue
            plain(offset + lastIndex, offset + match.range.first, style)
            val g = match.groups
            fun original(group: MatchGroup): String = markdown.substring(offset + group.range.first, offset + group.range.last + 1)
            when {
                g[1] != null -> g[2]?.let { parse(it.value, offset + it.range.first, if (header) style else style + SpanStyle.Bold) }
                g[3] != null -> g[4]?.let { parse(it.value, offset + it.range.first, if (header) style else style + SpanStyle.Italic) }
                g[5] != null -> {
                    val target = g[7]?.let(::original)
                    val label = g[6]!!
                    if (target != null) {
                        val linked = link(original(label), target, style)
                        val start = offset + label.range.first
                        val end = offset + label.range.last + 1
                        if (!linked.button && tokens.any { it.start >= start && it.end <= end }) plain(start, end, style, linked.url, autoLinks = false)
                        else add(linked)
                    } else plain(offset + match.range.first, offset + match.range.last + 1, style)
                }
                g[8] != null -> add(MarkdownSpan(style + SpanStyle.Code, g[9]?.let(::original).orEmpty()))
            }
            lastIndex = match.range.last + 1
        }
        plain(offset + lastIndex, offset + part.length, style)
    }
    parse(masked, 0, styles)
}

internal fun mathTokens(text: String): List<MathDelimiters.Inline> = MathDelimiters.inline(text) { at ->
    when (text[at]) {
        ']' -> MATH_LINK_DESTINATION.matchAt(text, at + 1)?.let { it.range.last + 1 }
        'h' -> if (text.startsWith("https://", at) || text.startsWith("http://", at))
            URL_PATTERN.matchAt(text, at)?.let { it.range.last + 1 } else null
        else -> null
    }
}

/**
 * `[text](target)` as a span in [styles]. A Happy link titled `button` is
 * one; a settings link that is malformed or has a blank label, and a
 * malformed Happy link asking to be a button, are their label as inert text
 * (API.md, "Buttons", "Settings links").
 */
private fun link(text: String, target: String, styles: Set<SpanStyle> = emptySet()): MarkdownSpan {
    val parts = LINK_TARGET.matchEntire(target.trim())
    val url = parts?.let { it.groups[1]?.value ?: it.groups[2]?.value } ?: target
    val title = parts?.let { it.groups[3] ?: it.groups[4] ?: it.groups[5] }?.value
    val link = HappyUrls.parse(url)?.link
    val button = title == "button" && HappyUrls.owns(url)
    val inert = (button && link == null) || (SETTINGS_HOST.containsMatchIn(url) && (link == null || text.isBlank()))
    if (inert) return MarkdownSpan(styles, text)
    // A link with no words of its own (`[](url)` that nothing named) shows its address.
    return MarkdownSpan(styles, text.ifEmpty { url }, url, button = button)
}

/**
 * [blocks] with [block] added, its buttons lifted out after it
 * ([MarkdownBlock.Buttons]); a block that was nothing but buttons leaves
 * only them.
 */
private fun MutableList<MarkdownBlock>.addLifting(block: MarkdownBlock) {
    val buttons = ArrayList<MarkdownSpan>()
    fun keep(spans: List<MarkdownSpan>): List<MarkdownSpan> {
        if (spans.none { it.button }) return spans
        val kept = ArrayList<MarkdownSpan>()
        var lifted = false
        for (span in spans) {
            if (span.button) {
                buttons += span
                lifted = true
                continue
            }
            // The words either side of a lifted button meet with one space between them.
            val joined = if (lifted && (kept.isEmpty() || kept.last().text.lastOrNull()?.isWhitespace() == true)) span.copy(text = span.text.trimStart()) else span
            if (joined.text.isNotEmpty()) kept += joined
            lifted = lifted && joined.text.isEmpty()
        }
        kept.firstOrNull()?.let { kept[0] = it.copy(text = it.text.trimStart()) }
        kept.lastOrNull()?.let { kept[kept.lastIndex] = it.copy(text = it.text.trimEnd()) }
        return kept.filter { it.text.isNotEmpty() }
    }
    val kept: MarkdownBlock? = when (block) {
        is MarkdownBlock.Text -> keep(block.content).takeIf { spans -> spans.any { it.text.isNotBlank() } }?.let { MarkdownBlock.Text(it) }
        is MarkdownBlock.Header -> keep(block.content).takeIf { spans -> spans.any { it.text.isNotBlank() } }?.let { MarkdownBlock.Header(block.level, it) }
        is MarkdownBlock.BulletList -> MarkdownBlock.BulletList(block.items.map { it.copy(spans = keep(it.spans)) })
        is MarkdownBlock.NumberedList -> MarkdownBlock.NumberedList(block.items.map { it.copy(spans = keep(it.spans)) })
        else -> block
    }
    if (buttons.isEmpty()) {
        add(block)
        return
    }
    kept?.let(::add)
    add(MarkdownBlock.Buttons(buttons))
}

/** Splits a pipe row into cells, dropping only the empty cells the outer pipes make. */
private fun splitTableRow(line: String): List<String> {
    val row = line.trim()
    val math = mathTokens(row).filter { it.math != null }
    var cells = if (math.isEmpty()) row.split('|').map { it.trim() } else buildList {
        var start = 0
        var formula = 0
        for (i in row.indices) {
            while (formula < math.size && math[formula].end <= i) formula++
            if (row[i] == '|' && (formula == math.size || i < math[formula].start)) {
                add(row.substring(start, i).trim())
                start = i + 1
            }
        }
        add(row.substring(start).trim())
    }
    if (cells.isNotEmpty() && cells.first() == "") cells = cells.drop(1)
    if (cells.isNotEmpty() && cells.last() == "") cells = cells.dropLast(1)
    return cells
}

private fun parseTable(lines: List<String>, startIndex: Int): Pair<MarkdownBlock.Table?, Int> {
    var index = startIndex
    val tableLines = ArrayList<String>()
    // Blank lines between rows are skipped: models often put them there.
    while (index < lines.size) {
        if ('|' in lines[index]) {
            tableLines.add(lines[index])
            index++
        } else if (lines[index].isBlank()) {
            index++
        } else {
            break
        }
    }
    if (tableLines.size < 2) return null to startIndex
    val separator = tableLines[1].trim()
    if (!TABLE_SEPARATOR.matches(separator) || '-' !in separator) return null to startIndex
    val headers = splitTableRow(tableLines[0]).map { parseMarkdownSpans(it, false) }
    if (headers.isEmpty()) return null to startIndex
    val rows = tableLines.drop(2).map { row -> splitTableRow(row).map { parseMarkdownSpans(it, false) } }.filter { it.isNotEmpty() }
    return MarkdownBlock.Table(headers, rows) to index
}

private fun String.indent(): Int = length - trimStart().length

fun parseMarkdownBlocks(markdown: String, frontmatter: Boolean = false): List<MarkdownBlock> {
    val blocks = ArrayList<MarkdownBlock>()
    val lines = markdown.split('\n')
    var index = 0
    if (frontmatter) {
        MarkdownFrontmatter.closingLine(lines)?.let { close ->
            val yaml = MarkdownFrontmatter.content(lines, close)
            // Frontmatter that says nothing draws nothing.
            if (yaml.isNotBlank()) blocks.add(MarkdownBlock.CodeBlock("yaml", yaml))
            index = close + 1
        }
    }
    outer@ while (index < lines.size) {
        val line = lines[index]
        index++

        for (level in 1..6) {
            if (line.startsWith("#".repeat(level) + " ")) {
                blocks.addLifting(MarkdownBlock.Header(level, parseMarkdownSpans(line.substring(level + 1).trim(), true)))
                continue@outer
            }
        }

        val trimmed = line.trim()

        val marker = trimmed.firstOrNull()
        if ((marker == '`' || marker == '~') && trimmed.take(3) == marker.toString().repeat(3)) {
            val fence = trimmed.takeWhile { it == marker }
            val language = trimmed.drop(fence.length).trim().ifEmpty { null }
            val content = ArrayList<String>()
            while (index < lines.size) {
                val next = lines[index++]
                val end = next.trim()
                if (end.length >= fence.length && end.all { it == marker }) break
                content.add(next)
            }
            val text = content.joinToString("\n")
            blocks.add(if (language == "mermaid") MarkdownBlock.Mermaid(text) else MarkdownBlock.CodeBlock(language, text))
            continue
        }

        MathDelimiters.display(lines, index - 1, trimmed)?.let { (formula, next) ->
            blocks.add(MarkdownBlock.Math(formula))
            index = next
            continue@outer
        }

        if (trimmed == "---") {
            blocks.add(MarkdownBlock.HorizontalRule)
            continue
        }

        if (trimmed.startsWith("<options>")) {
            val items = ArrayList<String>()
            while (index < lines.size) {
                val next = lines[index]
                index++
                if (next.trim() == "</options>") break
                OPTION.find(next)?.let { items.add(it.groupValues[1]) }
            }
            if (items.isNotEmpty()) blocks.add(MarkdownBlock.Options(items))
            continue
        }

        IMAGE.find(trimmed)?.let { match ->
            blocks.add(MarkdownBlock.Image(match.groupValues[1], match.groupValues[2].trim()))
            continue@outer
        }

        NUMBERED.find(trimmed)?.let { first ->
            data class Line(val number: Int, val indent: Int, val content: String)
            val all = arrayListOf(Line(first.groupValues[1].toIntOrNull() ?: 0, line.indent(), trimmed.substring(first.value.length)))
            while (index < lines.size) {
                val raw = lines[index]
                val nextTrimmed = raw.trim()
                val next = NUMBERED.find(nextTrimmed) ?: break
                all.add(Line(next.groupValues[1].toIntOrNull() ?: 0, raw.indent(), nextTrimmed.substring(next.value.length)))
                index++
            }
            val base = all.minOf { it.indent }
            blocks.addLifting(MarkdownBlock.NumberedList(all.map { MarkdownBlock.NumberedItem(it.number, Math.floorDiv(it.indent - base, 2), parseMarkdownSpans(it.content, false)) }))
            continue@outer
        }

        // Depth counts from the list's least indented item, never its first: a list can
        // open on a nested item (sub-bullets under a numbered line, which the numbered
        // list doesn't take) and go back out, and a negative depth is no depth at all.
        BULLET.find(trimmed)?.let { first ->
            val all = arrayListOf(line.indent() to trimmed.substring(first.value.length))
            while (index < lines.size) {
                val raw = lines[index]
                val nextTrimmed = raw.trim()
                val next = BULLET.find(nextTrimmed) ?: break
                all.add(raw.indent() to nextTrimmed.substring(next.value.length))
                index++
            }
            val base = all.minOf { it.first }
            blocks.addLifting(MarkdownBlock.BulletList(all.map { (indent, content) -> MarkdownBlock.ListItem(Math.floorDiv(indent - base, 2), parseMarkdownSpans(content, false)) }))
            continue@outer
        }

        if ('|' in trimmed) {
            val (table, next) = parseTable(lines, index - 1)
            if (table != null) {
                blocks.add(table)
                index = next
                continue@outer
            }
        }

        if (trimmed.isNotEmpty()) blocks.addLifting(MarkdownBlock.Text(parseMarkdownSpans(trimmed, false)))
    }
    return blocks
}
