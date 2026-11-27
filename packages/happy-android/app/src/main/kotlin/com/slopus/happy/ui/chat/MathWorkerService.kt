package com.slopus.happy.ui.chat

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.webkit.WebView
import com.slopus.happy.chat.markdown.MAX_MATH_SOURCE
import com.slopus.happy.chat.markdown.MarkdownMath
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val BOOT = 1
private const val RENDER = 2
private const val REPLY = 3
private const val LATEX = "latex"
private const val DISPLAY = "display"
private const val SVG = "svg"
private const val FAILURE = "failure"
private const val BACKEND = "backend"
private const val FORCE_WEB_VIEW = "force_web_view"

/** Keep provider callbacks as well as V8 off the chat process. This bound service is not exported. */
class MathWorkerService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    private val lock = Mutex()
    private var engine: FormulaSession? = null
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        val target = message.replyTo ?: return@Handler true
        val id = message.arg1
        val request = message.what
        val latex = if (request == RENDER) message.data.getString(LATEX) else null
        val display = request == RENDER && message.data.getBoolean(DISPLAY)
        val forceWebView = request == BOOT && message.data.getBoolean(FORCE_WEB_VIEW)
        if (request != BOOT && (request != RENDER || latex == null || latex.length !in 1..MAX_MATH_SOURCE)) return@Handler true
        scope.launch {
            val response = lock.withLock {
                var failure: MathFailure? = null
                val report: (MathIncident) -> Unit = { failure = it.failure }
                val output = if (request == BOOT) {
                    mathBoundary(MathStage.Bootstrap, report) {
                        engine?.let { previous ->
                            if (!forceWebView || previous.backend == MathBackend.WebView) return@mathBoundary "ready"
                            engine = null
                            previous.close()
                        }
                        val opened = if (forceWebView) OfflineMathWebView(applicationContext) else FallbackFormulaSession(
                            primary = { AndroidFormulaSession.connect(applicationContext) },
                            fallback = { OfflineMathWebView(applicationContext) },
                        )
                        var ready = false
                        try {
                            ready = opened.bootstrap()
                            if (ready) engine = opened
                            if (!ready) error("Invalid math bundle")
                            "ready"
                        } finally {
                            if (!ready) mathBoundary(MathStage.Bootstrap, {}) { opened.close() }
                        }
                    }
                } else mathBoundary(MathStage.Layout, report) {
                    val ready = engine ?: throw MathSandboxFailure(MathFailure.SandboxDied)
                    ready.svg(MarkdownMath("", checkNotNull(latex), display))?.also {
                        if (it.length > MAX_MATH_SVG_SIZE) throw MathSandboxFailure(MathFailure.OutputLimit)
                    }
                }
                Bundle().apply {
                    output?.let { putString(SVG, it) }
                    failure?.let { putString(FAILURE, it.name) }
                    engine?.backend?.let { putString(BACKEND, it.name) }
                }
            }
            try {
                target.send(Message.obtain(null, REPLY, id, 0).apply { data = response })
            } catch (_: RemoteException) {
                // The requester closed or died. Android will unbind the worker.
            }
        }
        true
    })

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 28 && !OfflineMathWebView.hasSeparateDirectory) {
            OfflineMathWebView.hasSeparateDirectory = mathBoundary(MathStage.Bootstrap, {}) {
                WebView.setDataDirectorySuffix("happy_math_worker")
                true
            } == true
        }
    }

    override fun onBind(intent: Intent): IBinder = endpoint.binder
    override fun onDestroy() {
        scope.cancel()
        // Never block the service main thread waiting for the provider or its callback.
        CoroutineScope(Dispatchers.Default).launch {
            lock.withLock {
                mathBoundary(MathStage.Layout, {}) { engine?.close() }
                engine = null
            }
        }
        super.onDestroy()
    }

}

/** One request is in flight. Android reports a dead worker as a recoverable sandbox failure. */
internal class MathWorkerSession private constructor(private val context: Context, private val forceWebView: Boolean) : FormulaSession, ServiceConnection {
    override var backend: MathBackend? = null
        private set
    private val bound = AtomicBoolean(false)
    private val disconnected = AtomicBoolean(false)
    private val connection = CompletableDeferred<Messenger>()
    private var sequence = 0
    private data class Request(val id: Int, val response: CompletableDeferred<Bundle>)
    @Volatile private var current: Request? = null
    private val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
        current?.takeIf { message.what == REPLY && message.arg1 == it.id }?.response?.complete(message.data)
        true
    })

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        connection.complete(Messenger(service))
    }
    override fun onServiceDisconnected(name: ComponentName) = gone()
    override fun onBindingDied(name: ComponentName) = gone()
    override fun onNullBinding(name: ComponentName) = gone()

    private fun gone() {
        disconnected.set(true)
        connection.completeExceptionally(MathSandboxFailure(MathFailure.WorkerDied))
        current?.response?.completeExceptionally(MathSandboxFailure(MathFailure.WorkerDied))
    }

    override suspend fun bootstrap(): Boolean = request(BOOT, Bundle().apply { putBoolean(FORCE_WEB_VIEW, forceWebView) }) == "ready"
    override suspend fun svg(math: MarkdownMath): String? = request(RENDER, Bundle().apply {
        putString(LATEX, math.latex)
        putBoolean(DISPLAY, math.display)
    })

    private suspend fun request(kind: Int, arguments: Bundle = Bundle()): String? {
        val target = connection.await()
        val request = Request(++sequence, CompletableDeferred())
        current = request
        try {
            if (disconnected.get()) throw MathSandboxFailure(MathFailure.WorkerDied)
            try {
                target.send(Message.obtain(null, kind, request.id, 0).apply { data = arguments; replyTo = reply })
            } catch (_: RemoteException) {
                throw MathSandboxFailure(MathFailure.WorkerDied)
            }
            val response = request.response.await()
            backend = MathBackend.entries.firstOrNull { it.name == response.getString(BACKEND) }
            response.getString(FAILURE)?.let { value ->
                throw MathSandboxFailure(MathFailure.entries.firstOrNull { it.name == value } ?: MathFailure.Exception)
            }
            return response.getString(SVG)?.takeIf { it.length <= MAX_MATH_SVG_SIZE }
        } finally {
            current = null
        }
    }

    override fun close() {
        gone()
        if (bound.compareAndSet(true, false)) context.unbindService(this)
    }

    companion object {
        suspend fun connect(context: Context, forceWebView: Boolean = false): FormulaSession {
            val worker = MathWorkerSession(context, forceWebView)
            if (!context.bindService(Intent(context, MathWorkerService::class.java), worker, Context.BIND_AUTO_CREATE)) {
                throw MathSandboxFailure(MathFailure.Unsupported)
            }
            worker.bound.set(true)
            // Transfer resource ownership with prompt cancellation; no disconnected binding is retained.
            return suspendCancellableCoroutine { continuation ->
                worker.connection.invokeOnCompletion { error ->
                    if (error == null) continuation.resume(worker) { _, late, _ ->
                        mathBoundary(MathStage.Connect, {}) { late.close() }
                    } else {
                        mathBoundary(MathStage.Connect, {}) { worker.close() }
                        continuation.resumeWithException(error)
                    }
                }
                continuation.invokeOnCancellation { mathBoundary(MathStage.Connect, {}) { worker.close() } }
            }
        }
    }
}