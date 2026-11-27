package com.slopus.happy.ui.chat

import java.util.ServiceConfigurationError
import kotlin.coroutines.cancellation.CancellationException

internal enum class MathStage { Init, Layout, Svg, Paint }
internal enum class MathFailure { Exception, Linkage, Service, Stack, Budget }
internal data class MathIncident(val stage: MathStage, val failure: MathFailure, val frame: MathFrame? = null)
internal class MathBudgetExceeded : RuntimeException()

/** Only app-selected names can reach a diagnostic; never exception messages, arbitrary frames or input. */
internal enum class MathFrame(val className: String, val method: String) {
    RhinoInit("org.mozilla.javascript.Context", "initSafeStandardObjects"),
    RhinoEvaluate("org.mozilla.javascript.Context", "evaluateReader"),
    RhinoInterpreter("org.mozilla.javascript.Interpreter", "interpretLoop"),
    RhinoService("org.mozilla.javascript.ScriptRuntime", "loadOneServiceImplementation"),
    RhinoSlots("org.mozilla.javascript.SlotMapOwner\$ThreadedAccess", "getSlotMapHandle"),
    SvgParse("com.caverock.androidsvg.SVG", "getFromString"),
    SvgPaint("com.caverock.androidsvg.SVG", "renderToCanvas"),
}

internal inline fun <T : Any> mathBoundary(stage: MathStage, report: (MathIncident) -> Unit, work: () -> T?): T? {
    try {
        return work()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(mathIncident(stage, if (e is MathBudgetExceeded) MathFailure.Budget else MathFailure.Exception, e))
    } catch (e: LinkageError) {
        report(mathIncident(stage, MathFailure.Linkage, e))
    } catch (e: ServiceConfigurationError) {
        report(mathIncident(stage, MathFailure.Service, e))
    } catch (e: StackOverflowError) {
        // A recursive library failure is recoverable once it has unwound. Other VM errors still propagate.
        report(MathIncident(stage, MathFailure.Stack))
    }
    return null
}

internal fun mathIncident(stage: MathStage, failure: MathFailure, error: Throwable): MathIncident {
    val frame = error.stackTrace.take(16).firstNotNullOfOrNull { element ->
        MathFrame.entries.firstOrNull { it.className == element.className && it.method == element.methodName }
    }
    return MathIncident(stage, failure, frame)
}

/** Return null all the way to the composable if any renderer stage fails. */
internal fun <Engine : Any, Svg : Any, Image : Any> renderMath(
    initialize: () -> Engine,
    layout: (Engine) -> String?,
    parseSvg: (String) -> Svg,
    paint: (Svg) -> Image?,
    report: (MathIncident) -> Unit,
    onStage: ((MathStage) -> Unit)? = null,
): Image? {
    onStage?.invoke(MathStage.Init)
    val ready = mathBoundary(MathStage.Init, report, initialize) ?: return null
    onStage?.invoke(MathStage.Layout)
    val xml = mathBoundary(MathStage.Layout, report) { layout(ready) } ?: return null
    onStage?.invoke(MathStage.Svg)
    val svg = mathBoundary(MathStage.Svg, report) { parseSvg(xml) } ?: return null
    onStage?.invoke(MathStage.Paint)
    return mathBoundary(MathStage.Paint, report) { paint(svg) }
}