package com.hermes.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

/**
 * "Liquid glass" per gli elementi fluttuanti (top bar, composer, chip).
 *
 * L'effetto "goccia d'acqua" di Apple non viene dal bordo disegnato: viene da
 * (1) rifrazione del contenuto vero sotto il vetro, concentrata sull'orlo,
 * (2) luce speculare che accarezza l'orlo SOVE dove la superficie è rivolta
 * alla sorgente (shader AGSL con angolo+falloff), (3) ombra interna che dà lo
 * spessore, (4) ombra esterna che dà il sollevamento.
 *
 * Per questo qui NON c'è più lo stroke full-perimeter uniforme: era lui a
 * "spezzare" l'immersività (contorno da adesivo, superficie piatta).
 * Su Android < 13 la rifrazione non esiste e lo specular degrada a un bordo
 * chiaro sfumato (BlurMaskFilter, mai uno spigolo duro): il vetro resta vetro.
 */

private val GlossTop = Color.White.copy(alpha = 0.08f)
private val GlossBottom = Color.White.copy(alpha = 0.02f)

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
        shadow = { null },
        onDrawSurface = {
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black,
                    0.35f to Color.Black.copy(alpha = 0.72f),
                    1f to Color.Black.copy(alpha = 0.30f),
                ),
            )
            drawLine(
                pal.glassEdge.copy(alpha = 0.10f),
                start = Offset(0f, size.height - 0.5f),
                end = Offset(size.width, size.height - 0.5f),
                strokeWidth = 1f,
            )
        },
    )

/** Pill/capsula vetrata: rifrazione reale + specular direzionale + spessore. */
fun Modifier.glassPill(backdrop: Backdrop, pal: ChatPalette, corner: Dp): Modifier =
    drawBackdrop(
        backdrop = backdrop,
        shape = { RoundedCornerShape(corner) },
        effects = {
            vibrancy()
            blur(4f.dp.toPx())
            // Banda di distorsione stretta sull'orlo + rifrazione forte: è la
            // lente d'acqua. depthEffect sposta/ingrandisce il centro come una
            // lente vera (senza di questo il vetro resta piatto).
            lens(
                refractionHeight = 16f.dp.toPx(),
                refractionAmount = 30f.dp.toPx(),
                depthEffect = true,
                chromaticAberration = true,
            )
        },
        // Luce speculare con gradiente direzionale (dall'alto), non un tratto
        // uniforme: accende l'orlo dove la curvatura guarda la luce e spegne
        // altrove. falloff alto = riflesso corto e nitido, tipico del vetro.
        highlight = {
            Highlight(
                width = 0.75f.dp,
                blurRadius = 1.25f.dp,
                alpha = 0.65f,
                style = HighlightStyle.Default(angle = 95f, falloff = 1.6f),
            )
        },
        // Ombra esterna: l'elemento galleggia sopra la chat.
        shadow = {
            Shadow(
                radius = 14f.dp,
                offset = DpOffset(0f.dp, 4f.dp),
                color = Color.Black.copy(alpha = 0.35f),
            )
        },
        // Ombra interna spostata in basso: bordo interno scuro sotto, pulito
        // sopra = spessore percepito (la "parete" della goccia).
        innerShadow = {
            InnerShadow(
                radius = 7f.dp,
                offset = DpOffset(0f.dp, 3f.dp),
                color = Color.Black.copy(alpha = 0.22f),
            )
        },
        onDrawSurface = {
            // Tinta quasi nulla: il corpo del vetro lo fa la rifrazione, non
            // una pellicola bianca opaca.
            drawRect(pal.glassTint)
            drawRect(
                brush = Brush.verticalGradient(0f to GlossTop, 0.45f to Color.Transparent, 1f to GlossBottom),
            )
        },
    )
