package com.hermes.chat.ui

import android.annotation.SuppressLint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.RuntimeShaderCache
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.effect
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.PI

/**
 * "Liquid glass" per gli elementi fluttuanti (top bar, composer, chip).
 *
 * L'effetto "goccia d'acqua" di Apple non viene dal bordo disegnato: viene da
 * (1) rifrazione del contenuto vero sotto il vetro, concentrata sull'orlo,
 * (2) luce speculare che accarezza l'orlo solo dove la superficie è rivolta
 * alla sorgente (shader AGSL con angolo+falloff), (3) ombra interna che dà lo
 * spessore, (4) ombra esterna che dà il sollevamento.
 *
 * Per questo qui NON c'è più lo stroke full-perimeter uniforme: era lui a
 * "spezzare" l'immersività (contorno da adesivo, superficie piatta).
 * Nota device (OP7 = Android 12): la libreria attiva lens e specular AGSL solo
 * da Android 13, ma RuntimeShader/createRuntimeShaderEffect esistono già da
 * API 31 — lensCompat e SpecularStyle usano gli stessi shader della libreria
 * con il gate corretto. Su Android 12 la rifrazione ora c'è; sotto API 31 il
 * specular degrada a bordo chiaro sfumato (BlurMaskFilter), mai spigolo duro.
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
        // Cfr. glassPill: su API < 33 lente approssimata col transform canvas.
        onDrawBackdrop = { db ->
            if (realLensActive) {
                db()
            } else if (!size.isUnspecified && size.width > 0f && size.height > 0f) {
                val s = 1.03f
                val cx = size.width / 2f
                val cy = size.height / 2f
                with(drawContext.canvas) {
                    save()
                    translate(cx, cy)
                    scale(s, s)
                    translate(-cx, -cy)
                    db()
                    restore()
                }
            } else {
                db()
            }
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
            lensCompat(refractionHeight = 16f.dp, refractionAmount = 30f.dp)
        },
        // Luce speculare con gradiente direzionale (dall'alto), non un tratto
        // uniforme: accende l'orlo dove la curvatura guarda la luce e spegne
        // altrove. falloff alto = riflesso corto e nitido, tipico del vetro.
        highlight = {
            Highlight(
                width = 0.75f.dp,
                blurRadius = 1.25f.dp,
                alpha = 0.65f,
                style = SpecularStyle(angleDeg = 95f, falloff = 1.6f),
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
        // Su API < 33 la rifrazione AGSL non esiste (RuntimeShader solo da 33):
        // si disegna il backdrop stesso leggermente ingrandito attorno al centro
        // del vetro. È l'approssimazione di una lente con i soli mezzi che
        // Android 12 concede, e dà il "conteneto più grande sotto il vetro" che
        // una pellicola piatta non dà.
        onDrawBackdrop = { db ->
            if (realLensActive) {
                db()
            } else if (!size.isUnspecified && size.width > 0f && size.height > 0f) {
                val s = 1f + (24f.dp.toPx() / size.maxDimension).coerceIn(0.03f, 0.07f)
                val cx = size.width / 2f
                val cy = size.height / 2f
                with(drawContext.canvas) {
                    save()
                    translate(cx, cy)
                    scale(s, s)
                    translate(-cx, -cy)
                    db()
                    restore()
                }
            } else {
                db()
            }
        },
    )

/**
 * lens: API 33+ usa la rifrazione AGSL vera della libreria. Su Android 12
 * (API 31-32) NON è possibile: il costruttore di RuntimeShader è pubblico solo
 * da 33 (verificato su immagine API 32: NoSuchMethodError). Lì si simula la
 * lente ingrandendo leggermente il contenuto del backdrop verso i bordi — gli
 * unici RenderEffect disponibili su 31 sono blur/offset/scale/chain.
 */
@Volatile
private var realLensActive = false

private fun BackdropEffectScope.lensCompat(refractionHeight: Dp, refractionAmount: Dp) {
    if (refractionHeight <= 0f.dp || refractionAmount <= 0f.dp) return
    if (Build.VERSION.SDK_INT >= 33) {
        try {
            lens(refractionHeight.toPx(), refractionAmount.toPx(), depthEffect = true, chromaticAberration = true)
            realLensActive = true
        } catch (e: UnsupportedOperationException) {
            // Shape non riconosciuta dalla libreria (gerarchia Compose cambiata):
            // degrada alla lente canvas sotto, nessun crash.
            realLensActive = false
        }
        return
    }
    // API < 33: la lente è approssimata nell'onDrawBackdrop del glassPill
    // (transform canvas, disponibile su tutte le API), non qui.
}

@Immutable
private class SpecularStyle(
    private val angleDeg: Float,
    private val falloff: Float,
    override val color: Color = Color.White.copy(alpha = 0.5f),
) : HighlightStyle {

    override val blendMode: BlendMode = BlendMode.Plus

    // Il node della libreria chiama createShader solo da API 31; la cache è
    // annotata @RequiresApi(33) ma vale da 31 (vedi obtainRuntimeShaderCompat).
    @SuppressLint("NewApi")
    override fun DrawScope.createShader(shape: Shape, runtimeShaderCache: RuntimeShaderCache): RuntimeShader? {
        // Costruttore RuntimeShader pubblico solo da API 33: sotto, la libreria
        // degrada il highlight a tratto sfumato (BlurMaskFilter).
        if (Build.VERSION.SDK_INT < 33) return null
        val radii = cornerRadiiPx(shape, size, layoutDirection, this) ?: return null
        return runtimeShaderCache.obtainRuntimeShader("HermesChatSpecular", SpecularHighlightAGSL).apply {
            setFloatUniform("size", size.width, size.height)
            setFloatUniform("cornerRadii", radii)
            setColorUniform("color", color.copy(alpha = 1f).toArgb())
            setFloatUniform("angle", angleDeg * (PI.toFloat() / 180f))
            setFloatUniform("falloff", falloff)
        }
    }
}

/** Raggi effective per angolo, in px: stessa logica di Lens.kt della libreria. */
private fun cornerRadiiPx(
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
): FloatArray? {
    if (size.isUnspecified) return null
    // Via outline: robusta su tutte le versioni Compose (la gerarchia
    // RoundedCornerShape/AbsoluteRoundedCornerShape è cambiata tra release).
    val round = (shape.createOutline(size, layoutDirection, density) as? Outline.Rounded)?.roundRect ?: return null
    val maxR = size.minDimension / 2f
    return floatArrayOf(
        round.topLeftCornerRadius.x.coerceIn(0f, maxR),
        round.topRightCornerRadius.x.coerceIn(0f, maxR),
        round.bottomRightCornerRadius.x.coerceIn(0f, maxR),
        round.bottomLeftCornerRadius.x.coerceIn(0f, maxR),
    )
}
