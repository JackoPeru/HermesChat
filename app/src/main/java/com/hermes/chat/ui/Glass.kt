package com.hermes.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
 * "Liquid glass" per gli elementi fluttuanti (top bar, composer, chip).
 * Sotto Android 13 la rifrazione (lens) non esiste e su sfondo nero il blur
 * da solo non si vede: il vetro viene definito anche manualmente con tinta +
 * gloss verticale + bordo illuminato, così resta vetro su qualsiasi device.
 */

private val GlossTop = Color.White.copy(alpha = 0.14f)
private val GlossBottom = Color.White.copy(alpha = 0.04f)
private val EdgeTop = Color.White.copy(alpha = 0.30f)

/** Banda superiore (top bar): blur del contenuto + scrim scuro.
 *  Con testo che scorre sotto, la tinta bianca diventava una banda grigia:
 *  lo scrim è quasi opaco sul titolo e sfuma dove passa il contenuto. */
fun Modifier.glassBar(backdrop: Backdrop, pal: ChatPalette): Modifier =
    drawBackdrop(
        backdrop = backdrop,
        shape = { RectangleShape },
        effects = {
            vibrancy()
            blur(26f.dp.toPx())
        },
        onDrawSurface = {
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black,
                    0.35f to Color.Black.copy(alpha = 0.72f),
                    1f to Color.Black.copy(alpha = 0.30f),
                ),
            )
            drawLine(
                pal.glassEdge.copy(alpha = 0.15f),
                start = Offset(0f, size.height - 0.5f),
                end = Offset(size.width, size.height - 0.5f),
                strokeWidth = 1f,
            )
        },
    )

/** Pill/capsula vetrata: lens dove esiste, gloss e bordo illuminato sempre. */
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
            drawRect(
                brush = Brush.verticalGradient(0f to GlossTop, 0.5f to Color.Transparent, 1f to GlossBottom),
            )
            val path = Path()
            path.addOutline(RoundedCornerShape(corner).createOutline(size, layoutDirection, this))
            drawPath(path, pal.glassEdge, style = Stroke(width = 1f))
            // Gloss lungo il bordo superiore: il tocco "Apple".
            drawPath(
                path,
                brush = Brush.verticalGradient(0f to EdgeTop, 0.35f to Color.Transparent),
                style = Stroke(width = 1.5f),
            )
        },
    )
