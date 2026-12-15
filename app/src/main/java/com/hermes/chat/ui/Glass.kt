package com.hermes.chat.ui

import android.annotation.SuppressLint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
    )

/**
 * lens con il gate giusto: API 33+ usa la libreria; API 31-32 costruisce lo
 * stesso shader AGSL a mano (RuntimeShader c'è da 31, è solo la libreria a
 * essere conservativa). Sotto API 31: niente rifrazione, resta il degrado soft.
 */
private fun BackdropEffectScope.lensCompat(refractionHeight: Dp, refractionAmount: Dp) {
    if (refractionHeight <= 0f.dp || refractionAmount <= 0f.dp) return
    if (Build.VERSION.SDK_INT >= 33) {
        lens(refractionHeight.toPx(), refractionAmount.toPx(), depthEffect = true, chromaticAberration = true)
        return
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val radii = cornerRadiiPx(shape, size, layoutDirection, this) ?: return
    val heightPx = refractionHeight.toPx()
    val amountPx = refractionAmount.toPx()
    if (padding > 0f) padding = (padding - heightPx).coerceAtLeast(0f)
    val shader = obtainRuntimeShaderCompat("RefractionDispersion", RefractionDispersionAGSL).apply {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("offset", -padding, -padding)
        setFloatUniform("cornerRadii", radii)
        setFloatUniform("refractionHeight", heightPx)
        setFloatUniform("refractionAmount", -amountPx)
        setFloatUniform("depthEffect", 1f)
        setFloatUniform("chromaticAberration", 1f)
    }
    effect(android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content"))
}

// obtainRuntimeShader della libreria è annotato @RequiresApi(33), ma la sua
// implementazione è un semplice RuntimeShader(String), che esiste da API 31.
@SuppressLint("NewApi")
private fun BackdropEffectScope.obtainRuntimeShaderCompat(key: String, agsl: String): RuntimeShader =
    obtainRuntimeShader(key, agsl)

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
    val s = shape
    if (s !is AbsoluteRoundedCornerShape) return null
    val maxRadius = size.minDimension / 2f
    fun CornerSize.px(): Float = with(density) { toPx(size, this).coerceAtMost(maxRadius) }
    val isLtr = layoutDirection == LayoutDirection.Ltr
    val tl = if (isLtr) s.topStart.px() else s.topEnd.px()
    val tr = if (isLtr) s.topEnd.px() else s.topStart.px()
    val br = if (isLtr) s.bottomEnd.px() else s.bottomStart.px()
    val bl = if (isLtr) s.bottomStart.px() else s.bottomEnd.px()
    return floatArrayOf(tl, tr, br, bl)
}
