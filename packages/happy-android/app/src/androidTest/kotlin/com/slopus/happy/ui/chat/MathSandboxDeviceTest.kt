package com.slopus.happy.ui.chat

import android.graphics.Color
import androidx.javascriptengine.JavaScriptSandbox
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.slopus.happy.chat.markdown.MarkdownBlock
import com.slopus.happy.chat.markdown.parseMarkdown
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs against the actual Android WebView provider, not Robolectric or a JVM JavaScript engine. */
@RunWith(AndroidJUnit4::class)
class MathSandboxDeviceTest {
    @Test fun bundledMathRunsInAndroidSandboxAndPaintsAllFourExamples() = runBlocking {
        assumeTrue("No system JavaScriptSandbox provider", JavaScriptSandbox.isSupported())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = MathTypesetter.forContext(context)
        val math = parseMarkdown(MathDiagnostics.sample).flatMap { block ->
            when (block) {
                is MarkdownBlock.NumberedList -> block.items.flatMap { row -> row.spans.mapNotNull { it.math } }
                is MarkdownBlock.Math -> listOf(block.formula)
                else -> emptyList()
            }
        }
        try {
            assertEquals(4, math.size)
            for (formula in math) {
                val failures = mutableListOf<MathIncident>()
                val image = renderer.render(formula, Color.GREEN, report = failures::add)
                assertNotNull("Sandbox/paint failure: $failures", image)
                val bitmap = checkNotNull(image).bitmap
                assertTrue((0 until bitmap.width).any { x -> (0 until bitmap.height).any { y -> bitmap.getPixel(x, y) == Color.GREEN } })
            }
        } finally {
            renderer.close()
        }
    }
}