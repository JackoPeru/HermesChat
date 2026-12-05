package com.hermes.chat.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

// Tema "nero assoluto": sfondo #000000, nessun grigio come base. Le superfici
// (glass) sono tinte traslucide definite in Glass.kt; qui stanno solo i colori
// di testo/icone e i fallback non-vetrosi (drawer, dialoghi).

private val InkDark = darkColorScheme(
    primary = Color(0xFF79B8A7),
    onPrimary = Color(0xFF0C241D),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF2F2F2),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF1C1C1E),
    onSurfaceVariant = Color(0xFFA8A8AD),
    surfaceContainerLow = Color(0xFF060606),
    surfaceContainer = Color(0xFF0A0A0A),
    surfaceContainerHigh = Color(0xFF121212),
    outline = Color(0xFF3A3A3C),
    outlineVariant = Color(0xFF242426),
    error = Color(0xFFFF8A80),
)

/** Colori "di marca" fuori dalla MaterialTheme: bubble utente, drawer, solidi. */
data class ChatPalette(
    val userBubble: Color,
    val drawer: Color,
    val drawerHover: Color,
    val composerFallback: Color,
    val codeBlockBg: Color,
    val divider: Color,
    val glassTint: Color,
    val glassEdge: Color,
)

private val PaletteDark = ChatPalette(
    userBubble = Color(0xFF1C1C1E),
    drawer = Color(0xFF050505),
    drawerHover = Color(0xFF141416),
    composerFallback = Color(0xFF0A0A0A),
    codeBlockBg = Color(0xFF0A0A0A),
    divider = Color(0xFF1A1A1C),
    glassTint = Color(0xFFFFFFFF).copy(alpha = 0.07f),
    glassEdge = Color(0xFFFFFFFF).copy(alpha = 0.28f),
)

private val ChatTypographyBase = Typography()

private fun scaled(base: Typography, f: Float): Typography {
    fun s(sp: androidx.compose.ui.unit.TextUnit): androidx.compose.ui.unit.TextUnit = sp * f
    return base.copy(
        bodyLarge = TextStyle(
            fontSize = s(16.sp),
            lineHeight = s(26.sp),
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Proportional,
                trim = LineHeightStyle.Trim.None,
            ),
        ),
        bodyMedium = base.bodyMedium.copy(fontSize = s(14.sp), lineHeight = s(21.sp)),
        bodySmall = base.bodySmall.copy(fontSize = s(13.sp), lineHeight = s(18.sp)),
        titleMedium = base.titleMedium.copy(fontSize = s(16.sp)),
        titleSmall = base.titleSmall.copy(fontSize = s(15.sp)),
    )
}

@Composable
fun rememberHermesTheme(fontScale: Float = 1.0f, content: @Composable () -> Unit) {
    // Nero assoluto sempre: il tema non segue la modalità del sistema.
    // contentColor globale: senza questo, i Text senza colore cadono sul default
    // nero di Compose (invisibili su sfondo nero).
    CompositionLocalProvider(LocalContentColor provides InkDark.onBackground) {
        MaterialTheme(
            colorScheme = InkDark,
            typography = scaled(ChatTypographyBase, fontScale),
            content = content,
        )
    }
}

@Composable
fun chatPalette(): ChatPalette = PaletteDark
