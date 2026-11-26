package com.slopus.happy.chat.markdown

import com.slopus.happy.artifacts.ArtifactMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMathTest {
    private val dollar = '$'

    @Test fun desktopDelimitersAndSource() {
        val spans = parseMarkdownSpans("Before ${dollar}x^2$dollar and \\(\\frac{1}{2}\\) after.", false)
        assertEquals(listOf("x^2", "\\frac{1}{2}"), spans.mapNotNull { it.math?.latex })
        assertEquals(listOf("${dollar}x^2$dollar", "\\(\\frac{1}{2}\\)"), spans.mapNotNull { it.math?.source })
        assertTrue(spans.mapNotNull { it.math }.none { it.display })
        val blocks = parseMarkdown("\$\$x^2\$\$\n\\[\n  \\begin{aligned}x &= 1 \\\\ y &= 2\\end{aligned}\n\\]")
        assertEquals(listOf("x^2", "\\begin{aligned}x &= 1 \\\\ y &= 2\\end{aligned}"), blocks.map { (it as MarkdownBlock.Math).formula.latex })
        assertTrue(blocks.all { (it as MarkdownBlock.Math).formula.display })
    }

    @Test fun leavesPricesEscapesAndUnfinishedSourceReadable() {
        val input = "Costs ${dollar}5 and ${dollar}10; \\${dollar}12; waiting for ${dollar}x^2"
        val spans = parseMarkdownSpans(input, false)
        assertTrue(spans.all { it.math == null })
        assertEquals(input.replace("\\$", "$"), spans.joinToString("") { it.text })
        assertEquals("x", parseMarkdownSpans("${dollar}5 and ${dollar}x$dollar", false).single { it.math != null }.math?.latex)
        assertNull(parseMarkdownSpans("${dollar}5${dollar}10", false).single().math)
        assertTrue(parseMarkdown("\\[\nunfinished\n```\n\$\$x\$\$\n```").last() is MarkdownBlock.CodeBlock)
        assertFalse(parseMarkdown("$$\nnext paragraph").any { it is MarkdownBlock.Math })
    }

    @Test fun leavesCodeAndLinkDestinationsOpaque() {
        val text = "`${dollar}x$dollar` and ``${dollar}y$dollar`` and [link](https://example.com/${dollar}path$dollar)"
        val spans = parseMarkdownSpans(text, false)
        assertTrue(spans.none { it.math != null })
        assertEquals("https://example.com/${dollar}path$dollar", spans.single { it.url != null }.url)
        val blocks = parseMarkdown("````txt\n```\n\$\$x\$\$\n````\n~~~\n\\[x\\]\n~~~")
        assertEquals(listOf("```\n\$\$x\$\$", "\\[x\\]"), blocks.map { (it as MarkdownBlock.CodeBlock).content })
    }

    @Test fun mathIsOpaqueToMarkdownButRetainsItsSurroundingStyle() {
        val spans = parseMarkdownSpans("**${dollar}x*y_{[i]}$dollar** and [see \\(x\\)](https://example.com)", false)
        assertEquals(setOf(SpanStyle.Bold), spans.first().styles)
        assertEquals("x*y_{[i]}", spans.first().math?.latex)
        assertEquals("https://example.com", spans.last().url)
        assertEquals("x", spans.last().math?.latex)
        val table = parseMarkdown("| Expression | Result |\n| --- | --- |\n| ${dollar}|x|$dollar | \\(1\\) |").single() as MarkdownBlock.Table
        assertEquals(listOf("|x|", "1"), table.rows.single().map { it.single().math?.latex })
    }

    @Test fun artifactPreparationPreservesFormulaBoundariesAndExistingPictures() {
        val source = "Introduction\n\\[\n\\begin{pmatrix}1 & 0 \\\\ 0 & 1\\end{pmatrix}\n\\]\nCaption ![plot](plot.png)"
        val prepared = ArtifactMarkdown.prepare(source)
        val blocks = parseMarkdownDocument(prepared)
        assertEquals("\\begin{pmatrix}1 & 0 \\\\ 0 & 1\\end{pmatrix}", (blocks[1] as MarkdownBlock.Math).formula.latex)
        assertEquals(listOf("plot.png"), ArtifactMarkdown.pictures(prepared))
        val inline = "A \\(\\text{![example](example.png)}\\) then ![plot](plot.png)"
        assertEquals(listOf("plot.png"), ArtifactMarkdown.pictures(ArtifactMarkdown.prepare(inline)))
    }

    @Test fun capsWorkRatherThanHidingSource() {
        val large = dollar + "x".repeat(MAX_MATH_SOURCE + 1) + dollar
        assertEquals(large, parseMarkdownSpans(large, false).single().text)
        val many = List(MAX_MATH_PER_LINE + 2) { "${dollar}x$dollar" }.joinToString(" ")
        val spans = parseMarkdownSpans(many, false)
        assertEquals(MAX_MATH_PER_LINE, spans.count { it.math != null })
        assertEquals(many, spans.joinToString("") { it.text })
    }
}