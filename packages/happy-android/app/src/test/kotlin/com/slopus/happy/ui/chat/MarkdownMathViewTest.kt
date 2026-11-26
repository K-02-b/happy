package com.slopus.happy.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.slopus.happy.chat.markdown.MarkdownMath
import com.slopus.happy.chat.markdown.parseMarkdown
import com.slopus.happy.ui.PHONE
import com.slopus.happy.ui.bounds
import com.slopus.happy.ui.setHappyContent
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = PHONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownMathViewTest {
    @get:Rule val rule = createComposeRule()

    @Test fun mathInProseAndDisplayKeepsAccessibleSourceAndCode() {
        val display = "\\[\\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}\\]"
        val blocks = parseMarkdown("Before \\(\\frac{1}{2}\\) after.\n$display\n`\$x\$`")
        rule.setHappyContent(dark = true) { Box(Modifier.width(300.dp)) { MarkdownView(blocks) } }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithTag(MarkdownTags.MATH_INLINE, useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodesWithTag(MarkdownTags.MATH_DISPLAY).fetchSemanticsNodes().size == 1
        }
        rule.onNodeWithContentDescription(display).assertIsDisplayed()
        rule.onNodeWithText("Before \\(\\frac{1}{2}\\) after.").assertExists()
        rule.onNodeWithText("\$x\$").assertExists()
        val bounds = rule.onNodeWithTag(MarkdownTags.MATH_DISPLAY).bounds
        assertTrue(bounds.bottom - bounds.top > 16.dp)
    }

    @Test fun invalidFormulaAndOversizedInlineKeepSource() {
        val malformed = "\\[\\frac{1}\\]"
        val wide = "\\(" + "a+".repeat(32) + "a\\)"
        rule.setHappyContent { Box(Modifier.width(150.dp)) { MarkdownView(parseMarkdown("$malformed\n$wide")) } }
        rule.onNodeWithText(malformed).assertExists()
        rule.onNodeWithText(wide).assertExists()
        rule.onNodeWithTag(MarkdownTags.MATH_INLINE, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun rendererPaintsMathematicsWithThemeInkAndRejectsNonMath() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (latex in listOf(
            "\\frac{x^2}{1+x}", "\\sum_{i=1}^n i", "\\begin{aligned}x &= 2 \\\\ y &= 3\\end{aligned}",
            "\\begin{bmatrix}1 & 2 \\\\ 3 & 4\\end{bmatrix}", "\\begin{cases}x & x>0 \\\\ 0 & x\\leq 0\\end{cases}",
        )) {
            val formula = MarkdownMath(latex, latex, display = true)
            val shape = MathTypesetter.layout(context, formula)
            assertNotNull(latex, shape)
            val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            checkNotNull(shape).draw(Canvas(bitmap), 32f, android.graphics.Color.GREEN)
            assertTrue(latex, (0 until bitmap.width).any { x -> (0 until bitmap.height).any { y -> bitmap.getPixel(x, y) == android.graphics.Color.GREEN } })
        }
        for (latex in listOf("\\includegraphics{a}", "\\input{a}", "\\newcommand{\\x}{1}", "\\begin{unknown}1\\end{unknown}", "\\frac{1")) {
            assertNull(latex, MathTypesetter.layout(context, MarkdownMath(latex, latex, display = true)))
        }
    }
}