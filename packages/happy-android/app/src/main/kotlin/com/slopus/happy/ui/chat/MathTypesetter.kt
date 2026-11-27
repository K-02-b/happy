package com.slopus.happy.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.slopus.happy.chat.markdown.MAX_MATH_SOURCE
import com.slopus.happy.chat.markdown.MarkdownMath
import java.util.Locale
import kotlin.math.ceil
import org.mozilla.javascript.Context as JsContext
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable

/** Math only: no I/O, user-defined macros, dynamic content or externally named resources. */
internal object MathTypesetter {
    private const val SVG_UNITS_PER_EM = 1000f
    private const val MAX_SVG_SIZE = 192_000
    private const val CACHE_BYTES = 4 * 1024 * 1024
    internal const val MAX_BITMAP_PIXELS = 256 * 1024
    private class Runtime : ContextFactory() {
        private var remaining = 0

        override fun makeContext(): JsContext = super.makeContext().apply {
            languageVersion = JsContext.VERSION_ES6
            setInterpretedMode(true)
            setClassShutter { false }
            instructionObserverThreshold = 10_000
        }

        override fun observeInstructionCount(cx: JsContext, instructions: Int) {
            remaining -= instructions
            if (remaining < 0) throw MathBudgetExceeded()
        }

        fun <T> run(budget: Int, script: (JsContext) -> T): T {
            remaining = budget
            return call { script(it) }
        }
    }
    private data class Engine(val runtime: Runtime, val scope: Scriptable, val render: Function)
    // Do not reference Rhino until guarded initialization. A partially initialized engine is never reused.
    private var engine: Engine? = null
    private var initFailure: MathIncident? = null
    private data class Key(val latex: String, val display: Boolean, val ink: Int)
    private val cache = object : LruCache<Key, Image>(CACHE_BYTES) {
        override fun sizeOf(key: Key, value: Image) = value.bitmap.allocationByteCount
    }
    private val refused = object : LinkedHashMap<Key, MathIncident?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, MathIncident?>?) = size > 32
    }

    internal data class Image(val bitmap: Bitmap, val widthEm: Float, val heightEm: Float)

    @Synchronized
    fun render(context: Context, math: MarkdownMath, ink: Int, onStage: ((MathStage) -> Unit)? = null, report: (MathIncident) -> Unit = {}): Image? {
        val key = Key(math.latex, math.display, ink)
        if (onStage == null) cache.get(key)?.let { return it }
        if (onStage == null && refused.containsKey(key)) {
            refused[key]?.let(report)
            return null
        }
        if (!allowed(math.latex)) return null
        initFailure?.let { report(it); return null }
        var incident: MathIncident? = null
        fun note(value: MathIncident) { incident = value; report(value) }
        val image = renderMath(
            initialize = {
                engine ?: Runtime().let { runtime ->
                    runtime.run(35_000_000) { cx ->
                        val scope = cx.initSafeStandardObjects()
                        // A terminal .gz suffix is stripped and inflated by aapt.
                        context.assets.open("mathjax/mathjax-es5.gz.bin").use { compressed ->
                            java.util.zip.GZIPInputStream(compressed).reader(Charsets.UTF_8).use { source ->
                                cx.evaluateReader(scope, source, "mathjax", 1, null)
                            }
                        }
                        Engine(runtime, scope, scope.get("typesetMath", scope) as Function).also { engine = it }
                    }
                }
            },
            layout = { ready ->
                ready.runtime.run(8_000_000) { cx ->
                    JsContext.toString(ready.render.call(cx, ready.scope, ready.scope, arrayOf<Any>(math.latex, math.display)))
                }.takeIf { it.length <= MAX_SVG_SIZE }
            },
            parseSvg = SVG::getFromString,
            paint = { svg -> paint(svg, ink) },
            report = ::note,
            onStage = onStage,
        )
        if (image != null) cache.put(key, image) else {
            if (incident?.stage == MathStage.Init) initFailure = incident
            if (incident?.stage == MathStage.Layout && incident?.failure == MathFailure.Budget) engine = null
            refused[key] = incident
        }
        return image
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
        return Image(bitmap, widthEm, heightEm)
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