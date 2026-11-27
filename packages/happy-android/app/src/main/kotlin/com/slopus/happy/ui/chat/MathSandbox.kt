package com.slopus.happy.ui.chat

import com.slopus.happy.chat.markdown.MarkdownMath
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val MAX_MATH_SVG_SIZE = 192_000

internal enum class MathBackend { Sandbox, WebView }

internal interface FormulaSession : AutoCloseable {
    val backend: MathBackend? get() = null
    suspend fun bootstrap(): Boolean
    /** Null means MathJax rejected one expression, not that the session died. */
    suspend fun svg(math: MarkdownMath): String?
}

/** Both providers execute the same bundled MathJax; switch once when the primary becomes unavailable. */
internal class FallbackFormulaSession(
    private val primary: suspend () -> FormulaSession,
    private val fallback: suspend () -> FormulaSession,
) : FormulaSession {
    private var active: FormulaSession? = null
    private var usingFallback = false
    override val backend get() = active?.backend

    override suspend fun bootstrap(): Boolean {
        val ready = mathBoundary(MathStage.Bootstrap, {}) { withTimeoutOrNull(3_000) { open(primary) } }
        return ready == true || startFallback()
    }

    private suspend fun open(factory: suspend () -> FormulaSession): Boolean {
        val session = factory()
        var keep = false
        try {
            keep = session.bootstrap()
            if (keep) active = session
            return keep
        } finally {
            if (!keep) mathBoundary(MathStage.Bootstrap, {}) { session.close() }
        }
    }

    private suspend fun startFallback(): Boolean {
        usingFallback = true
        close()
        return open(fallback)
    }

    override suspend fun svg(math: MarkdownMath): String? {
        val session = active ?: throw MathSandboxFailure(MathFailure.SandboxDied)
        return try {
            session.svg(math)
        } catch (error: MathSandboxFailure) {
            if (usingFallback || error.failure !in setOf(MathFailure.SandboxDied, MathFailure.MemoryLimit)) throw error
            if (!startFallback()) throw MathSandboxFailure(MathFailure.ProviderFailure)
            active?.svg(math)
        }
    }

    override fun close() {
        val session = active ?: return
        active = null
        mathBoundary(MathStage.Layout, {}) { session.close() }
    }
}

/** Own one worker session and retry a worker death once via the alternate provider. */
internal class MathSandbox(
    private val connect: suspend () -> FormulaSession,
    private val elapsedMillis: () -> Long,
    private val startupMillis: Long = 9_000,
    private val renderMillis: Long = 5_000,
    private val backoffMillis: Long = 30_000,
    private val alternateWorker: (suspend () -> FormulaSession)? = null,
) {
    private val lock = Mutex()
    private var session: FormulaSession? = null
    private var retryAt = 0L
    private var unsupported = false
    private var lastFailure: MathIncident? = null
    private var useAlternateWorker = false
    var backend: MathBackend? = null
        private set

    suspend fun svg(math: MarkdownMath, onStage: ((MathStage) -> Unit)?, report: (MathIncident) -> Unit): String? = lock.withLock {
        if (unsupported || (lastFailure != null && elapsedMillis() < retryAt)) {
            lastFailure?.let(report)
            return@withLock null
        }
        val first = attempt(math, onStage, report)
        if (lastFailure?.failure != MathFailure.WorkerDied || alternateWorker == null || useAlternateWorker) {
            return@withLock first
        }
        // Unbinding above gives Android a chance to retire the dead service. Keep this same
        // render alive so the currently visible formula also gets the alternate result.
        useAlternateWorker = true
        retryAt = elapsedMillis() + minOf(350, backoffMillis)
        delay(minOf(350, backoffMillis))
        attempt(math, onStage, report)
    }

    private suspend fun attempt(math: MarkdownMath, onStage: ((MathStage) -> Unit)?, report: (MathIncident) -> Unit): String? {
        var failed: MathIncident? = null
        val note: (MathIncident) -> Unit = { failed = it; report(it) }
        val output = try {
            if (session == null) {
                onStage?.invoke(MathStage.Connect)
                val factory = if (useAlternateWorker) alternateWorker ?: connect else connect
                session = mathBoundary(MathStage.Connect, note) { deadline(startupMillis, factory) }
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
            // A cancelled future does not stop already submitted JS. Close the isolate to end it.
            closeSession()
            throw e
        }
        backend = session?.backend
        lastFailure = failed
        failed?.let { incident ->
            closeSession()
            unsupported = incident.failure == MathFailure.Unsupported
            retryAt = elapsedMillis() + backoffMillis
        }
        return output?.takeIf { it.length <= MAX_MATH_SVG_SIZE } ?: run {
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