package com.slopus.happy.ui.chat

import java.util.ServiceConfigurationError
import kotlin.coroutines.cancellation.CancellationException

internal enum class MathStage { Init, Connect, Bootstrap, Layout, Svg, Paint }
internal enum class MathFailure { Exception, Linkage, Service, Stack, Unsupported, WorkerDied, SandboxDied, ProviderFailure, MemoryLimit, Timeout, OutputLimit, Backoff }
internal data class MathIncident(val stage: MathStage, val failure: MathFailure, val frame: MathFrame? = null)
internal class MathSandboxFailure(val failure: MathFailure) : RuntimeException()

/** Only app-selected names can reach a diagnostic; never exception messages, arbitrary frames or input. */
internal enum class MathFrame(val className: String, val method: String) {
    SandboxConnect("androidx.javascriptengine.JavaScriptSandbox", "createConnectedInstanceAsync"),
    SandboxCreate("androidx.javascriptengine.JavaScriptSandbox", "createIsolate"),
    SandboxEvaluate("androidx.javascriptengine.JavaScriptIsolate", "evaluateJavaScriptAsync"),
    SvgParse("com.caverock.androidsvg.SVG", "getFromString"),
    SvgPaint("com.caverock.androidsvg.SVG", "renderToCanvas"),
}

internal inline fun <T : Any> mathBoundary(stage: MathStage, report: (MathIncident) -> Unit, work: () -> T?): T? {
    try {
        return work()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(mathIncident(stage, (e as? MathSandboxFailure)?.failure ?: MathFailure.Exception, e))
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

/** Return null all the way to the composable if either local drawing stage fails. */
internal fun <Svg : Any, Image : Any> paintMath(
    xml: String,
    parseSvg: (String) -> Svg,
    paint: (Svg) -> Image?,
    report: (MathIncident) -> Unit,
    onStage: ((MathStage) -> Unit)? = null,
): Image? {
    onStage?.invoke(MathStage.Svg)
    val svg = mathBoundary(MathStage.Svg, report) { parseSvg(xml) } ?: return null
    onStage?.invoke(MathStage.Paint)
    return mathBoundary(MathStage.Paint, report) { paint(svg) }
}