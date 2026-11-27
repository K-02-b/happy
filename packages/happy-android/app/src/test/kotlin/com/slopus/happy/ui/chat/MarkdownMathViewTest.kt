package com.slopus.happy.ui.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.slopus.happy.chat.markdown.MarkdownMath
import com.slopus.happy.chat.markdown.parseMarkdown
import com.slopus.happy.conversation.ConversationRow
import com.slopus.happy.ui.PHONE
import com.slopus.happy.ui.bounds
import com.slopus.happy.ui.conversation.ConversationRowActions
import com.slopus.happy.ui.conversation.ConversationRowView
import com.slopus.happy.ui.settings.MathDiagnosticsDialog
import com.slopus.happy.ui.setHappyContent
import org.junit.After
import org.junit.Assert.assertEquals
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
    @After fun resetTrial() = MathDiagnostics.tryLiveRendering(false)

    @Test fun mathInProseAndDisplayKeepsAccessibleSourceAndCode() {
        MathDiagnostics.tryLiveRendering(true)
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
        MathDiagnostics.tryLiveRendering(true)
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
            val image = MathTypesetter.render(context, formula, android.graphics.Color.GREEN)
            assertNotNull(latex, image)
            val bitmap = checkNotNull(image).bitmap
            assertTrue(bitmap.width * bitmap.height <= MathTypesetter.MAX_BITMAP_PIXELS)
            assertTrue(latex, (0 until bitmap.width).any { x -> (0 until bitmap.height).any { y -> bitmap.getPixel(x, y) == android.graphics.Color.GREEN } })
        }
        for (latex in listOf("\\includegraphics{a}", "\\input{a}", "\\newcommand{\\x}{1}", "\\begin{unknown}1\\end{unknown}", "\\frac{1")) {
            assertNull(latex, MathTypesetter.render(context, MarkdownMath(latex, latex, display = true), android.graphics.Color.BLACK))
        }
    }

    @Test fun exactFourFormulaStructureStartsSafeAndCanBeRetried() {
        MathDiagnostics.tryLiveRendering(false)
        val blocks = parseMarkdown(MathDiagnostics.sample)
        rule.setHappyContent {
            Box(Modifier.width(350.dp)) {
                ConversationRowView(
                    ConversationRow.Text("math-test", MathDiagnostics.sample, blocks),
                    userMessageBubblePalette(null, false),
                    ConversationRowActions(MessageCallbacks(), onRetryFailure = {}, loadMedia = { ByteArray(0) }),
                )
            }
        }
        rule.onNodeWithText("Inline: \$\\binom{3}{2}=3\$.", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("\\[\n\\frac{3\\times 2}{2}-1=2\n\\]").assertExists()
        rule.onNodeWithTag(MarkdownTags.MATH_DISPLAY).assertDoesNotExist()
        rule.runOnIdle { MathDiagnostics.tryLiveRendering(true) }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithTag(MarkdownTags.MATH_INLINE, useUnmergedTree = true).fetchSemanticsNodes().size == 2 &&
                rule.onAllNodesWithTag(MarkdownTags.MATH_DISPLAY).fetchSemanticsNodes().size == 2
        }
        rule.runOnIdle { MathDiagnostics.tryLiveRendering(false) }
        rule.onNodeWithText("Inline: \$\\binom{3}{2}=3\$.", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(MarkdownTags.MATH_DISPLAY).assertDoesNotExist()
    }

    @Test fun diagnosticDialogRunsWithoutEnablingChatAndOffersCopy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        rule.setHappyContent { MathDiagnosticsDialog {} }
        val copy = rule.onNodeWithTag("settings.mathDiagnostics.copy")
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("settings.mathDiagnostics.report").fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag("settings.mathDiagnostics.run").performClick()
        rule.waitUntil(10_000) { "Offline self-test: 4/4" in MathDiagnostics.summary(context) }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("settings.mathDiagnostics.report").fetchSemanticsNodes().size == 1 }
        copy.assertIsDisplayed().performClick()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        rule.waitUntil(10_000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.contains("Offline self-test: 4/4") == true }
        assertEquals(false, MathDiagnostics.enabled.value)
    }
}