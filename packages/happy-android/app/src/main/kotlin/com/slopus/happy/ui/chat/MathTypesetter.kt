package com.slopus.happy.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.util.LruCache
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.slopus.happy.chat.markdown.MAX_MATH_SOURCE
import com.slopus.happy.chat.markdown.MarkdownMath
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Math only: no I/O, user-defined macros, dynamic content or externally named resources. */
internal class MathTypesetter(private val sandbox: MathSandbox) {
    companion object {
        private const val SVG_UNITS_PER_EM = 1000f
        private const val CACHE_BYTES = 4 * 1024 * 1024
        internal const val MAX_BITMAP_PIXELS = 256 * 1024
        private var instance: MathTypesetter? = null
        @Synchronized fun shared(context: Context) = instance ?: forContext(context.applicationContext).also { instance = it }
        fun forContext(context: Context): MathTypesetter = MathTypesetter(MathSandbox(
            connect = { MathWorkerSession.connect(context.applicationContext) },
            elapsedMillis = SystemClock::elapsedRealtime,
            alternateWorker = { MathWorkerSession.connect(context.applicationContext, forceWebView = true) },
        ))
    }
    private val renderLock = Mutex()
    private val idleScope = CoroutineScope(Dispatchers.Default)
    private var idle: Job? = null
    private data class Key(val latex: String, val display: Boolean, val ink: Int)
    private val cache = object : LruCache<Key, Image>(CACHE_BYTES) {
        override fun sizeOf(key: Key, value: Image) = value.bitmap.allocationByteCount
    }
    internal data class Image(val bitmap: Bitmap, val widthEm: Float, val heightEm: Float, val backend: MathBackend?)
    private val invalid = LruCache<Key, Boolean>(64)

    suspend fun close() = renderLock.withLock {
        idle?.cancel()
        idle = null
        sandbox.close()
    }

    suspend fun render(math: MarkdownMath, ink: Int, onStage: ((MathStage) -> Unit)? = null, fresh: Boolean = false, report: (MathIncident) -> Unit = {}): Image? = renderLock.withLock {
        val key = Key(math.latex, math.display, ink)
        if (!fresh) {
            cache.get(key)?.let { return@withLock it }
            if (invalid.get(key) == true) return@withLock null
        }
        if (!allowed(math.latex)) return@withLock null
        var failed = false
        idle?.cancel()
        val xml = try {
            sandbox.svg(math, onStage) { failed = true; report(it) }
        } finally {
            idle = idleScope.launch {
                delay(45_000)
                renderLock.withLock { sandbox.close() }
            }
        }
        if (xml == null) {
            if (!failed) invalid.put(key, true)
            return@withLock null
        }
        val image = paintMath(
            xml,
            parseSvg = { SVG.getFromString(it) },
            paint = { svg -> paint(svg, ink) },
            report = report,
            onStage = onStage,
        )
        if (image != null) cache.put(key, image)
        image
    }

    private fun paint(svg: SVG, color: Int): Image? {
        val widthEm = svg.documentViewBox.width() / SVG_UNITS_PER_EM
        val heightEm = svg.documentViewBox.height() / SVG_UNITS_PER_EM
        if (widthEm !in 0.01f..256f || heightEm !in 0.01f..32f) return null
        val scale = minOf(64f, 1024f / widthEm, 512f / heightEm)
        val width = ceil(widthEm * scale).toInt()
        val height = ceil(heightEm * scale).toInt()
        if (width * height > MAX_BITMAP_PIXELS) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val ink = String.format(Locale.ROOT, "#%06x", color and 0xffffff)
        svg.renderToCanvas(Canvas(bitmap), RenderOptions.create()
            .viewPort(0f, 0f, widthEm * scale, heightEm * scale)
            .css("svg { color: $ink; fill: $ink; }"))
        return Image(bitmap, widthEm, heightEm, sandbox.backend)
    }

    private val words = Regex("""[a-zA-Z]+""")
    private val environment = Regex("""\s*\{([a-zA-Z]+)}""")
    private val environments = setOf("matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix", "smallmatrix", "aligned", "gathered", "cases", "array")
    private val commands = """
        frac dfrac tfrac binom dbinom tbinom sqrt over underbrace overbrace stackrel overset underset
        begin end hline left right middle big Big bigg Bigg bigl bigr Bigl Bigr biggl biggr Biggl Biggr
        mathrm mathit mathbf mathsf mathtt mathbb mathcal mathscr mathfrak boldsymbol text operatorname
        displaystyle textstyle scriptstyle limits nolimits quad qquad thinspace enspace
        alpha beta gamma delta epsilon varepsilon zeta eta theta vartheta iota kappa varkappa lambda mu nu xi
        pi varpi rho varrho sigma varsigma tau upsilon phi varphi chi psi omega Gamma Delta Theta Lambda Xi Pi Sigma Upsilon Phi Psi Omega
        sin cos tan cot sec csc arcsin arccos arctan sinh cosh tanh log ln exp lim limsup liminf min max inf sup det dim gcd ker Pr mod bmod pmod
        sum prod coprod int iint iiint oint infty partial nabla ell hbar imath jmath Re Im aleph emptyset varnothing
        pm mp times cdot div ast star circ bullet oplus ominus otimes oslash odot cap cup bigcap bigcup setminus wr
        le leq ge geq ne neq lt gt equiv approx sim simeq cong propto ll gg prec succ preceq succeq subset subseteq supset supseteq sqsubseteq sqsupseteq in ni notin not parallel perp mid nmid
        land lor neg wedge vee forall exists nexists implies iff therefore because
        to gets rightarrow leftarrow leftrightarrow Rightarrow Leftarrow Leftrightarrow longrightarrow longleftarrow longleftrightarrow
        Longrightarrow Longleftarrow Longleftrightarrow mapsto hookrightarrow hookleftarrow uparrow downarrow updownarrow Uparrow Downarrow Updownarrow
        ldots cdots vdots ddots dots colon angle triangle lbrace rbrace langle rangle lfloor rfloor lceil rceil vert Vert lvert rvert lVert rVert backslash
        hat widehat bar overline underline tilde widetilde vec overrightarrow dot ddot breve check acute grave mathring
    """.trim().split(Regex("\\s+")).toSet()

    internal fun allowed(latex: String): Boolean {
        if (latex.length !in 1..MAX_MATH_SOURCE) return false
        var braces = 0
        var rows = 0
        var cells = 0
        var commandCount = 0
        var at = 0
        val stack = ArrayList<String>()
        while (at < latex.length) {
            when (val char = latex[at++]) {
                '{' -> if (++braces > 24) return false
                '}' -> if (--braces < 0) return false
                '&' -> if (++cells > 64) return false
                '$', '%', '#', '`' -> return false
                '\\' -> {
                    if (++commandCount > 128) return false
                    val next = latex.getOrNull(at) ?: return false
                    if (next !in 'a'..'z' && next !in 'A'..'Z') {
                        if (next !in "\\{}| ,;:!_$%&#" || (next == '\\' && ++rows > 16)) return false
                        at++
                        continue
                    }
                    val match = words.matchAt(latex, at) ?: return false
                    val command = match.value
                    if (command !in commands) return false
                    at = match.range.last + 1
                    if (command == "begin" || command == "end") {
                        val env = environment.matchAt(latex, at) ?: return false
                        val name = env.groupValues[1]
                        if (command == "begin") {
                            if (name !in environments || stack.size == 4) return false
                            stack += name
                        } else if (stack.removeLastOrNull() != name) return false
                        at = env.range.last + 1
                    }
                }
                else -> if (char.isISOControl() && !char.isWhitespace()) return false
            }
        }
        return braces == 0 && stack.isEmpty()
    }
}