package com.slopus.happy.ui.chat

import com.slopus.happy.chat.markdown.MarkdownMath
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val MAX_MATH_SVG_SIZE = 192_000

internal interface FormulaSession : AutoCloseable {
    suspend fun bootstrap(): Boolean
    /** Null means MathJax rejected one expression, not that the session died. */
    suspend fun svg(math: MarkdownMath): String?
}

/** Own a single isolate; do not queue concurrent V8 evaluations or repeatedly restart it after death. */
internal class MathSandbox(
    private val connect: suspend () -> FormulaSession,
    private val elapsedMillis: () -> Long,
    private val startupMillis: Long = 6_000,
    private val renderMillis: Long = 1_500,
    private val backoffMillis: Long = 30_000,
) {
    private val lock = Mutex()
    private var session: FormulaSession? = null
    private var retryAt = 0L
    private var unsupported = false
    private var lastFailure: MathIncident? = null

    suspend fun svg(math: MarkdownMath, onStage: ((MathStage) -> Unit)?, report: (MathIncident) -> Unit): String? = lock.withLock {
        if (unsupported || (lastFailure != null && elapsedMillis() < retryAt)) {
            lastFailure?.let(report)
            return@withLock null
        }
        var failed: MathIncident? = null
        val note: (MathIncident) -> Unit = { failed = it; report(it) }
        val output = try {
            if (session == null) {
                onStage?.invoke(MathStage.Connect)
                session = mathBoundary(MathStage.Connect, note) { deadline(startupMillis, connect) }
                if (session != null) {
                    onStage?.invoke(MathStage.Bootstrap)
                    mathBoundary(MathStage.Bootstrap, note) {
                        if (!deadline(startupMillis) { checkNotNull(session).bootstrap() }) error("Invalid math bundle")
                        Unit
                    }
                }
            }
            if (session == null || failed != null) null else {
                onStage?.invoke(MathStage.Layout)
                mathBoundary(MathStage.Layout, note) {
                    deadline(renderMillis) { checkNotNull(session).svg(math) ?: "" }.ifEmpty { null }
                }
            }
        } catch (e: CancellationException) {
            // A cancelled future does not stop already submitted JS. Close the isolate to end it;
            // streaming chat may request a fresh evaluation before Android has unbound it.
            closeSession()
            throw e
        }
        failed?.let { incident ->
            closeSession()
            lastFailure = incident
            unsupported = incident.failure == MathFailure.Unsupported
            retryAt = elapsedMillis() + backoffMillis
        }
        output?.takeIf { it.length <= MAX_MATH_SVG_SIZE } ?: run {
            if (output != null) report(MathIncident(MathStage.Layout, MathFailure.OutputLimit))
            null
        }
    }

    private fun closeSession() {
        val current = session ?: return
        session = null
        mathBoundary(MathStage.Layout, {}) { current.close() }
    }

    suspend fun close() = lock.withLock { closeSession() }

    private suspend fun <T : Any> deadline(ms: Long, block: suspend () -> T): T =
        withTimeoutOrNull(ms) { block() } ?: throw MathSandboxFailure(MathFailure.Timeout)
}