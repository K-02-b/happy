package com.slopus.happy.ui.chat

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.slopus.happy.chat.markdown.MAX_MATH_PER_LINE
import com.slopus.happy.chat.markdown.MarkdownMath
import com.slopus.happy.ui.theme.HappyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun rememberMath(formulas: List<MarkdownMath>): Map<MarkdownMath, MathTypesetter.Shape> {
    val context = LocalContext.current.applicationContext
    var measured by remember(formulas, context) { mutableStateOf(emptyMap<MarkdownMath, MathTypesetter.Shape>()) }
    if (formulas.isNotEmpty()) LaunchedEffect(formulas, context) {
        measured = withContext(Dispatchers.Default) {
            buildMap {
                for (math in formulas.distinct().take(MAX_MATH_PER_LINE)) {
                    ensureActive()
                    MathTypesetter.layout(context, math)?.let { put(math, it) }
                }
            }
        }
    }
    return measured
}

internal fun mathId(index: Int) = "happy.markdown.math.$index"

/** An inline formula lives in the paragraph's line box. Wide formulas in tight columns remain selectable source. */
internal fun inlineMath(shape: MathTypesetter.Shape, color: Color) = InlineTextContent(
    Placeholder(shape.widthEm.em, shape.heightEm.em, PlaceholderVerticalAlign.TextCenter),
) {
    Canvas(Modifier.testTag(MarkdownTags.MATH_INLINE)) {
        val scale = minOf(size.width / shape.widthEm, size.height / shape.heightEm)
        if (scale > 0f) shape.draw(drawContext.canvas.nativeCanvas, scale, color.toArgb())
    }
}

/** Display math is centered, uses the body text's scaled size, and scrolls sideways when wider than the column. */
@Composable
internal fun DisplayMath(math: MarkdownMath) {
    val shape = rememberMath(remember(math) { listOf(math) })[math]
    val color = HappyTheme.colors.text
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        if (shape == null) {
            Text(math.source, style = MarkdownSpec.text, color = color)
        } else {
            val em = with(LocalDensity.current) { MarkdownSpec.text.fontSize.toDp() }
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                Canvas(
                    Modifier.size(em * shape.widthEm, em * shape.heightEm)
                        .testTag(MarkdownTags.MATH_DISPLAY)
                        .semantics { contentDescription = math.source },
                ) { shape.draw(drawContext.canvas.nativeCanvas, minOf(size.width / shape.widthEm, size.height / shape.heightEm), color.toArgb()) }
            }
        }
    }
}