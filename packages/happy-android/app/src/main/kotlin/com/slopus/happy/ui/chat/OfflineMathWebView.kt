package com.slopus.happy.ui.chat

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.graphics.Color
import com.slopus.happy.chat.markdown.MarkdownMath
import com.slopus.happy.ui.components.themedWebView
import com.slopus.happy.ui.theme.isNight
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONTokener

/** Only created by the private math worker, after it sets a separate WebView data directory. */
internal class OfflineMathWebView(private val context: Context) : FormulaSession {
    override val backend get() = MathBackend.WebView
    private var view: WebView? = null // Worker main looper only.
    private var pending: CompletableDeferred<String?>? = null

    override suspend fun bootstrap(): Boolean {
        if (Build.VERSION.SDK_INT < 28 || !hasSeparateDirectory || WebView.getCurrentWebViewPackage() == null) {
            throw MathSandboxFailure(MathFailure.Unsupported)
        }
        val script = String(readMathBundle(context), Charsets.UTF_8)
        return withContext(Dispatchers.Main.immediate) {
            val page = CompletableDeferred<String?>()
            pending = page
            val web = themedWebView(context, Color.Transparent, dark = context.isNight)
            view = web
            val pageData = Base64.encodeToString(PAGE.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val pageUrl = "data:text/html;base64,$pageData"
            web.settings.apply {
                javaScriptEnabled = true
                blockNetworkLoads = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (request.isForMainFrame && request.url.toString() == pageUrl) null else
                        WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

                override fun onPageFinished(view: WebView, url: String) {
                    if (this@OfflineMathWebView.view === view && url == pageUrl) page.complete("loaded")
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    pending?.completeExceptionally(MathSandboxFailure(MathFailure.SandboxDied))
                    destroy(view)
                    return true
                }
            }
            web.loadUrl(pageUrl)
            page.await()
            web.clearHistory()
            val marker = evaluate("document.querySelector('meta[name=happy-math]') ? 'happy-math' : 'wrong-page'")
            marker == "happy-math" && evaluate("$script\n;typeof globalThis.typesetMath") == "function"
        }
    }

    override suspend fun svg(math: MarkdownMath): String? = withContext(Dispatchers.Main.immediate) {
        val value = evaluate(webMathScript(math)) ?: throw MathSandboxFailure(MathFailure.ProviderFailure)
        when {
            value == "bad" -> null
            value == "large" -> throw MathSandboxFailure(MathFailure.OutputLimit)
            value.startsWith("ok:") -> value.removePrefix("ok:").takeIf { it.length <= MAX_MATH_SVG_SIZE }
            else -> throw MathSandboxFailure(MathFailure.ProviderFailure)
        }
    }

    private suspend fun evaluate(script: String): String? {
        val web = view ?: throw MathSandboxFailure(MathFailure.ProviderFailure)
        val result = CompletableDeferred<String?>()
            pending = result
        try {
            web.evaluateJavascript(script) { json ->
                if (json == null) {
                    result.complete(null)
                } else if (json.length > 2 * MAX_MATH_SVG_SIZE + 16) {
                    result.completeExceptionally(MathSandboxFailure(MathFailure.OutputLimit))
                } else {
                    result.complete(mathBoundary(MathStage.Layout, {}) { JSONTokener(json).nextValue() as? String })
                }
            }
            return result.await()
        } finally {
            pending = null
        }
    }

    override fun close() {
        if (Looper.myLooper() == Looper.getMainLooper()) closeView()
        else Handler(Looper.getMainLooper()).post { closeView() }
    }

    private fun closeView() {
        pending?.cancel()
        view?.let(::destroy)
    }

    private fun destroy(web: WebView) {
        if (view !== web) return
        view = null
        mathBoundary(MathStage.Layout, {}) { web.destroy() }
    }

    companion object {
        @Volatile var hasSeparateDirectory = false
        // Opaque origin, no page script or resources. Only the bounded application calls evaluateJavascript.
        const val PAGE = """<!doctype html><meta charset="utf-8"><meta name="happy-math"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action 'none'">"""
    }
}

internal fun webMathScript(math: MarkdownMath): String = """
    (() => {
        if (typeof globalThis.typesetMath !== 'function') return 'not-ready';
        try {
            const svg = ${mathScript(math.latex, math.display)};
            return typeof svg === 'string' && svg.length <= $MAX_MATH_SVG_SIZE ? 'ok:' + svg : 'large';
        } catch (_) { return 'bad'; }
    })()
""".trimIndent()