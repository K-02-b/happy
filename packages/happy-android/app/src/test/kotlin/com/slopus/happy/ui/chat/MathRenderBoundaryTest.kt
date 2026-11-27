package com.slopus.happy.ui.chat

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class MathRenderBoundaryTest {
    @Test fun failureAtEachStageReturnsSourceFallbackAndOnlyOneIncident() {
        val cases = listOf(
            Triple(MathStage.Svg, IllegalStateException("input must not leak"), MathFailure.Exception),
            Triple(MathStage.Paint, NoSuchMethodError("input must not leak"), MathFailure.Linkage),
            Triple(MathStage.Paint, StackOverflowError(), MathFailure.Stack),
        )
        val stages = listOf(MathStage.Svg, MathStage.Paint)
        for ((failureStage, error, category) in cases) {
            fun stage(current: MathStage) { if (current == failureStage) throw error }
            val incidents = mutableListOf<MathIncident>()
            val visited = mutableListOf<MathStage>()
            val result = paintMath(
                xml = "svg",
                parseSvg = { stage(MathStage.Svg); Any() },
                paint = { stage(MathStage.Paint); Any() },
                report = { incidents += it },
                onStage = { visited += it },
            )
            assertNull(result)
            assertEquals(listOf(MathIncident(failureStage, category)), incidents)
            assertEquals(stages.take(stages.indexOf(failureStage) + 1), visited)
        }
    }

    @Test fun cancellationAndFatalVmErrorsEscapeEveryBoundary() {
        val cancel = CancellationException("cancel")
        val fatal = OutOfMemoryError("test sentinel")
        for (stage in MathStage.entries) {
            val report: (MathIncident) -> Unit = { error("Unexpected report") }
            assertSame(cancel, assertThrows(CancellationException::class.java) { mathBoundary<Any>(stage, report) { throw cancel } })
            assertSame(fatal, assertThrows(OutOfMemoryError::class.java) { mathBoundary<Any>(stage, report) { throw fatal } })
        }
    }

    @Test fun diagnosticKeepsOnlyAllowlistedStageCategoryAndFrame() {
        val e = NoSuchMethodError("private input and URL").apply {
            stackTrace = arrayOf(
                StackTraceElement("sensitive.function", "private", "private", 7),
                StackTraceElement("androidx.javascriptengine.JavaScriptIsolate", "evaluateJavaScriptAsync", "ignored", 5),
            )
        }
        assertEquals(MathIncident(MathStage.Connect, MathFailure.Linkage, MathFrame.SandboxEvaluate), mathIncident(MathStage.Connect, MathFailure.Linkage, e))
        assertNull(MathDiagnostics.safeFailure("Init/Linkage/private input and URL"))
        assertNull(MathDiagnostics.safeFailure("Init\nBuild/Linkage"))
        assertEquals("Connect/Linkage/SandboxEvaluate", MathDiagnostics.safeFailure("Connect/Linkage/SandboxEvaluate"))
    }
}