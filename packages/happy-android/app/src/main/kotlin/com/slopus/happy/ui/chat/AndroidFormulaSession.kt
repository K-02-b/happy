package com.slopus.happy.ui.chat

import android.content.Context
import androidx.javascriptengine.EvaluationFailedException
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.IsolateTerminatedException
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxUnsupportedException
import com.google.common.util.concurrent.ListenableFuture
import com.slopus.happy.chat.markdown.MarkdownMath
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/** The official WebView provider's headless isolated process; no WebView, JS bridge or URL is created. */
internal class AndroidFormulaSession private constructor(
    private val context: Context,
    private val sandbox: JavaScriptSandbox,
    private val isolate: JavaScriptIsolate,
) : FormulaSession {
    override val backend get() = MathBackend.Sandbox
    override suspend fun bootstrap(): Boolean {
        val script = String(readMathBundle(context), Charsets.UTF_8)
        return call { isolate.evaluateJavaScriptAsync(script + "\n;typeof globalThis.typesetMath;").awaitSandbox() } == "function"
    }

    override suspend fun svg(math: MarkdownMath): String? = try {
        call { isolate.evaluateJavaScriptAsync(mathScript(math.latex, math.display)).awaitSandbox() }
    } catch (_: EvaluationFailedException) {
        // A parse/unsupported command error belongs to the expression. Keep the sandbox for the next one.
        null
    }

    override fun close() = sandbox.close()

    companion object {
        private const val MAX_HEAP_BYTES = 32L * 1024 * 1024

        private val binding = AtomicBoolean(false)

        suspend fun connect(context: Context): FormulaSession = call {
            if (!JavaScriptSandbox.isSupported()) throw MathSandboxFailure(MathFailure.Unsupported)
            if (!binding.compareAndSet(false, true)) throw MathSandboxFailure(MathFailure.Backoff)
            // Keep the bind's future alive on caller cancellation. Close a late result instead:
            // the provider supports only one connection per process, and close releases that slot.
            val future = try {
                JavaScriptSandbox.createConnectedInstanceAsync(context)
            } catch (e: Exception) {
                binding.set(false)
                throw e
            }
            val sandbox = future.awaitSandbox(
                onLateResult = { late ->
                    mathBoundary(MathStage.Connect, {}) { late.close() }
                    binding.set(false)
                },
                onFailure = { binding.set(false) },
            )
            binding.set(false)
            var taken = false
            try {
                if (!sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION) ||
                    !sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE) ||
                    !sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) {
                    throw MathSandboxFailure(MathFailure.Unsupported)
                }
                val parameters = IsolateStartupParameters().apply {
                    setMaxHeapSizeBytes(MAX_HEAP_BYTES)
                    setMaxEvaluationReturnSizeBytes(MAX_MATH_SVG_SIZE)
                }
                AndroidFormulaSession(context, sandbox, sandbox.createIsolate(parameters)).also { taken = true }
            } finally {
                if (!taken) mathBoundary(MathStage.Connect, {}) { sandbox.close() }
            }
        }

        private inline fun <T> call(block: () -> T): T = try {
            block()
        } catch (_: SandboxUnsupportedException) {
            throw MathSandboxFailure(MathFailure.Unsupported)
        } catch (_: MemoryLimitExceededException) {
            throw MathSandboxFailure(MathFailure.MemoryLimit)
        } catch (_: IsolateTerminatedException) {
            throw MathSandboxFailure(MathFailure.SandboxDied)
        } catch (_: EvaluationResultSizeLimitExceededException) {
            throw MathSandboxFailure(MathFailure.OutputLimit)
        }
    }
}

/** Versioned APK asset, never a URL or user-supplied bytes. Bound decompression in either engine. */
internal fun readMathBundle(context: Context): ByteArray = context.assets.open("mathjax/mathjax-es5.gz.bin").use { input ->
    GZIPInputStream(input).use { zipped ->
        val limit = 2 * 1024 * 1024
        val bytes = ByteArray(limit + 1)
        var size = 0
        while (size < bytes.size) {
            val n = zipped.read(bytes, size, bytes.size - size)
            if (n < 0) break
            size += n
        }
        check(size in 1..limit)
        bytes.copyOf(size)
    }
}

/** A fixed call and one quoted, bounded string; not interpolated as a template literal. */
internal fun mathScript(latex: String, display: Boolean): String =
    "globalThis.typesetMath(${JSONObject.quote(latex).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")},$display)"

private val directExecutor = Executor { it.run() }

private suspend fun <T : Any> ListenableFuture<T>.awaitSandbox(
    onLateResult: ((T) -> Unit)? = null,
    onFailure: () -> Unit = {},
): T =
    suspendCancellableCoroutine { continuation ->
        if (onLateResult == null) continuation.invokeOnCancellation { cancel(false) }
        addListener({
            val value = try {
                get()
            } catch (e: ExecutionException) {
                onFailure()
                continuation.resumeWith(Result.failure(e.cause ?: e))
                return@addListener
            } catch (e: Exception) {
                onFailure()
                continuation.resumeWith(Result.failure(e))
                return@addListener
            }
            continuation.resume(value) { _, late, _ -> onLateResult?.invoke(late) }
        }, directExecutor)
    }