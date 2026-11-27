package com.slopus.happy.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.slopus.happy.chat.markdown.MAX_MATH_PER_LINE
import com.slopus.happy.chat.markdown.MarkdownMath
import com.slopus.happy.ui.theme.HappyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Injectable on the JVM, where the system's isolated WebView service does not exist. */
internal val LocalMathTypesetter = staticCompositionLocalOf<MathTypesetter?> { null }

@Composable
internal fun rememberMath(formulas: List<MarkdownMath>, color: Color): Map<MarkdownMath, MathTypesetter.Image> {
    if (formulas.isEmpty()) return emptyMap()
    val context = LocalContext.current.applicationContext
    if (MathDiagnostics.dev) {
        val mode by MathDiagnostics.mode.collectAsState()
        if (mode == MathDiagnostics.Live.Pending) LaunchedEffect(context) {
            withContext(Dispatchers.IO) { MathDiagnostics.loadLiveRendering(context) }
        }
        if (mode != MathDiagnostics.Live.On) return emptyMap()
    }
    val typesetter = LocalMathTypesetter.current
    var measured by remember(formulas, context, color, typesetter) { mutableStateOf(emptyMap<MarkdownMath, MathTypesetter.Image>()) }
    LaunchedEffect(formulas, context, color, typesetter) {
        // Let rapid streaming edits settle before allocating a provider session for this paragraph.
        delay(100)
        measured = withContext(Dispatchers.Default) {
            buildMap {
                for (math in formulas.distinct().take(MAX_MATH_PER_LINE)) {
                    ensureActive()
                    val renderer = typesetter ?: MathTypesetter.shared(context)
                    renderer.render(math, color.toArgb(), onStage = MathDiagnostics::working) { MathDiagnostics.record(context, it) }
                        ?.let { put(math, it); MathDiagnostics.rendered(it.backend) } ?: MathDiagnostics.sourceIfPending()
                }
            }
        }
    }
    return measured
}

internal fun mathId(index: Int) = "happy.markdown.math.$index"

/** An inline formula lives in the paragraph's line box. Wide formulas in tight columns remain selectable source. */
internal fun inlineMath(image: MathTypesetter.Image) = InlineTextContent(
    Placeholder(image.widthEm.em, image.heightEm.em, PlaceholderVerticalAlign.TextCenter),
) {
    Image(remember(image) { image.bitmap.asImageBitmap() }, null, Modifier.testTag(MarkdownTags.MATH_INLINE), contentScale = ContentScale.FillBounds)
}

/** Display math is centered, uses the body text's scaled size, and scrolls sideways when wider than the column. */
@Composable
internal fun DisplayMath(math: MarkdownMath) {
    val color = HappyTheme.colors.text
    val image = rememberMath(remember(math) { listOf(math) }, color)[math]
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        if (image == null) {
            Text(math.source, style = MarkdownSpec.text, color = color)
        } else {
            val em = with(LocalDensity.current) { MarkdownSpec.text.fontSize.toDp() }
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                Image(
                    remember(image) { image.bitmap.asImageBitmap() }, math.source,
                    Modifier.size(em * image.widthEm, em * image.heightEm).testTag(MarkdownTags.MATH_DISPLAY),
                    contentScale = ContentScale.FillBounds,
                )
            }
        }
    }
}