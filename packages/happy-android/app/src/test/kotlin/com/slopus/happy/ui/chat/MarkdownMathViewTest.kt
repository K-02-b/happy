package com.slopus.happy.ui.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import kotlinx.coroutines.runBlocking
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
    private fun setLive(enabled: Boolean) = runBlocking {
        MathDiagnostics.setLiveRendering(ApplicationProvider.getApplicationContext(), enabled)
    }
    @After fun resetTrial() = MathDiagnostics.resetLiveRenderingForTest()

    // AndroidX's service runs only on Android. Test downstream Compose/AndroidSVG with known geometry.
    private val typesetter = MathTypesetter(MathSandbox(connect = {
        object : FormulaSession {
            override suspend fun bootstrap() = true
            override suspend fun svg(math: MarkdownMath) = if (math.latex == "\\frac{1}") null else {
                val w = if (math.latex.length > 64) 30_000 else 1_600
                """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w 2200"><path d="M0 0H$w V1700H0Z"/></svg>"""
            }
            override fun close() = Unit
        }
    }, elapsedMillis = { 0L }))

    private fun show(dark: Boolean = false, renderer: MathTypesetter = typesetter, content: @Composable () -> Unit) =
        rule.setHappyContent(dark) { CompositionLocalProvider(LocalMathTypesetter provides renderer, content = content) }

    @Test fun mathInProseAndDisplayKeepsAccessibleSourceAndCode() {
        setLive(true)
        val display = "\\[\\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}\\]"
        val blocks = parseMarkdown("Before \\(\\frac{1}{2}\\) after.\n$display\n`\$x\$`")
        show(dark = true) { Box(Modifier.width(300.dp)) { MarkdownView(blocks) } }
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
        setLive(true)
        val malformed = "\\[\\frac{1}\\]"
        val wide = "\\(" + "a+".repeat(32) + "a\\)"
        show { Box(Modifier.width(150.dp)) { MarkdownView(parseMarkdown("$malformed\n$wide")) } }
        rule.onNodeWithText(malformed).assertExists()
        rule.onNodeWithText(wide).assertExists()
        rule.onNodeWithTag(MarkdownTags.MATH_INLINE, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun workerPaintUsesThemeInkAndRejectsNonMath() = runBlocking {
        for (latex in listOf(
            "\\frac{x^2}{1+x}", "\\sum_{i=1}^n i", "\\begin{aligned}x &= 2 \\\\ y &= 3\\end{aligned}",
            "\\begin{bmatrix}1 & 2 \\\\ 3 & 4\\end{bmatrix}", "\\begin{cases}x & x>0 \\\\ 0 & x\\leq 0\\end{cases}",
        )) {
            val formula = MarkdownMath(latex, latex, display = true)
            val image = typesetter.render(formula, android.graphics.Color.GREEN)
            assertNotNull(latex, image)
            val bitmap = checkNotNull(image).bitmap
            assertTrue(bitmap.width * bitmap.height <= MathTypesetter.MAX_BITMAP_PIXELS)
            assertTrue(latex, (0 until bitmap.width).any { x -> (0 until bitmap.height).any { y -> bitmap.getPixel(x, y) == android.graphics.Color.GREEN } })
        }
        for (latex in listOf("\\includegraphics{a}", "\\input{a}", "\\newcommand{\\x}{1}", "\\begin{unknown}1\\end{unknown}", "\\frac{1")) {
            assertNull(latex, typesetter.render(MarkdownMath(latex, latex, display = true), android.graphics.Color.BLACK))
        }
    }

    @Test fun commonLuoguDollarDelimitersPaintInNumberedChatProse() {
        setLive(true)
        val source = """
            1. 行内数学：${'$'}x \cdot \sin(y)${'$'}。
            2. 求和与分式：

            ${'$'}${'$'}
            H_n = \sum_{i = 1}^{n} \frac{1}{i}
            ${'$'}${'$'}

            ${'$'}${'$'}\begin{pmatrix} 1 & 8 & 4 \\ 7 & 9 & 2 \end{pmatrix}${'$'}${'$'}
        """.trimIndent()
        show { Box(Modifier.width(350.dp)) { MarkdownView(parseMarkdown(source)) } }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithTag(MarkdownTags.MATH_INLINE, useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                rule.onAllNodesWithTag(MarkdownTags.MATH_DISPLAY).fetchSemanticsNodes().size == 2
        }
    }

    @Test fun exactFourFormulaStructureStartsSafeAndCanBeRetried() {
        setLive(false)
        val blocks = parseMarkdown(MathDiagnostics.sample)
        show {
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
        rule.runOnIdle { setLive(true) }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithTag(MarkdownTags.MATH_INLINE, useUnmergedTree = true).fetchSemanticsNodes().size == 2 &&
                rule.onAllNodesWithTag(MarkdownTags.MATH_DISPLAY).fetchSemanticsNodes().size == 2
        }
        rule.runOnIdle { setLive(false) }
        rule.onNodeWithText("Inline: \$\\binom{3}{2}=3\$.", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(MarkdownTags.MATH_DISPLAY).assertDoesNotExist()
    }

    @Test fun diagnosticDialogRunsWithoutEnablingChatAndOffersCopy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        setLive(false)
        show { MathDiagnosticsDialog {} }
        val copy = rule.onNodeWithTag("settings.mathDiagnostics.copy")
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("settings.mathDiagnostics.report").fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag("settings.mathDiagnostics.run").performClick()
        rule.waitUntil(10_000) { "Offline self-test: 4/4" in MathDiagnostics.summary(context) }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("settings.mathDiagnostics.report").fetchSemanticsNodes().size == 1 }
        copy.assertIsDisplayed().performClick()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        rule.waitUntil(10_000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.contains("Offline self-test: 4/4") == true }
        assertEquals(MathDiagnostics.Live.Off, MathDiagnostics.mode.value)
    }

    @Test fun sandboxDeathLeavesPlainSourceInCompose() {
        setLive(true)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dead = MathTypesetter(MathSandbox(connect = { throw MathSandboxFailure(MathFailure.WorkerDied) }, elapsedMillis = { 0L }))
        val source = "\\[x^2\\]"
        show(renderer = dead) { MarkdownView(parseMarkdown(source)) }
        rule.waitUntil(10_000) { "Connect/WorkerDied" in MathDiagnostics.summary(context) }
        rule.onNodeWithText(source).assertExists()
        rule.onNodeWithTag(MarkdownTags.MATH_DISPLAY).assertDoesNotExist()
    }

    @Test fun firstStartRendersAndManualOptOutSurvivesReload() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MathDiagnostics.resetLiveRenderingForTest()
        MathDiagnostics.loadLiveRendering(context)
        assertEquals(MathDiagnostics.Live.On, MathDiagnostics.mode.value)
        MathDiagnostics.setLiveRendering(context, false)
        MathDiagnostics.resetLiveRenderingForTest()
        MathDiagnostics.loadLiveRendering(context)
        assertEquals(MathDiagnostics.Live.Off, MathDiagnostics.mode.value)
        assertEquals(MathDiagnostics.Live.Recovery, MathDiagnostics.chooseLive(true, recover = true))
    }

    @Test fun previousBuildRecoveryDoesNotDisableMathInThisBuild() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = context.getSharedPreferences("math_render_preference", Context.MODE_PRIVATE)
        settings.edit().putBoolean("recovery", true).putBoolean("recovery_0", true).putLong("run_at_0", 1L).commit()
        MathDiagnostics.resetLiveRenderingForTest()
        MathDiagnostics.loadLiveRendering(context)
        assertEquals(MathDiagnostics.Live.On, MathDiagnostics.mode.value)
    }
}