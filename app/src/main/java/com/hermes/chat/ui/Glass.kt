package com.hermes.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy

/**
 * "Liquid glass" (stile Apple) per gli elementi fluttuanti: top bar, composer,
 * chip. Il contenuto sotto viene campionato dal backdrop (layerBackdrop), il
 * vetro refratta/ sfuma ciò che passa sotto e disegna tinta + bordo illuminato.
 */

/** Banda vetrata piena (top bar): vibrancy + blur, hairline inferiore. */
fun Modifier.glassBar(backdrop: Backdrop, pal: ChatPalette): Modifier =
    drawBackdrop(
        backdrop = backdrop,
        shape = { RectangleShape },
        effects = {
            vibrancy()
            blur(16f.dp.toPx())
        },
        onDrawSurface = {
            drawRect(pal.glassTint)
            drawLine(
                pal.glassEdge.copy(alpha = 0.5f),
                start = Offset(0f, size.height - 0.5f),
                end = Offset(size.width, size.height - 0.5f),
                strokeWidth = 1f,
            )
        },
    )

/** Pill/capsula vetrata con lente ai bordi (composer, chip). */
fun Modifier.glassPill(backdrop: Backdrop, pal: ChatPalette, corner: Dp): Modifier =
    drawBackdrop(
        backdrop = backdrop,
        shape = { RoundedCornerShape(corner) },
        effects = {
            vibrancy()
            blur(6f.dp.toPx())
            lens(12f.dp.toPx(), 24f.dp.toPx(), chromaticAberration = true)
        },
        onDrawSurface = {
            drawRect(pal.glassTint)
            val path = Path()
            path.addOutline(RoundedCornerShape(corner).createOutline(size, layoutDirection, this))
            drawPath(path, pal.glassEdge, style = Stroke(width = 1f))
        },
    )
