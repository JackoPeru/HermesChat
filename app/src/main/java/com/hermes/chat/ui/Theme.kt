package com.hermes.chat.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

// Tema "nero assoluto": sfondo #000000, nessun grigio come base. Le superfici
// (glass) sono tinte traslucide definite in Glass.kt; qui stanno solo i colori
// di testo/icone e i fallback non-vetrosi (drawer, dialoghi).

private val InkLight = lightColorScheme(
    primary = Color(0xFF1F6F5C),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0D0D0D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0D0D0D),
    surfaceVariant = Color(0xFFF4F4F4),
    onSurfaceVariant = Color(0xFF5D5D5D),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF7F7F7),
    outline = Color(0xFFE3E3E3),
    outlineVariant = Color(0xFFEDEDED),
    error = Color(0xFFB3261E),
)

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

private val PaletteLight = ChatPalette(
    userBubble = Color(0xFFF4F4F4),
    drawer = Color(0xFFF9F9F9),
    drawerHover = Color(0xFFEDEDED),
    composerFallback = Color(0xFFFFFFFF),
    codeBlockBg = Color(0xFFF7F7F7),
    divider = Color(0xFFEDEDED),
    glassTint = Color(0xFF1C1C1E).copy(alpha = 0.05f),
    glassEdge = Color(0xFF000000).copy(alpha = 0.10f),
)

private val PaletteDark = ChatPalette(
    userBubble = Color(0xFF1C1C1E),
    drawer = Color(0xFF050505),
    drawerHover = Color(0xFF141416),
    composerFallback = Color(0xFF0A0A0A),
    codeBlockBg = Color(0xFF0A0A0A),
    divider = Color(0xFF1A1A1C),
    glassTint = Color(0xFFFFFFFF).copy(alpha = 0.06f),
    glassEdge = Color(0xFFFFFFFF).copy(alpha = 0.16f),
)

private val ChatTypography = Typography().let { base ->
    base.copy(
        bodyLarge = TextStyle(
            fontSize = 16.sp,
            lineHeight = 26.sp,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Proportional,
                trim = LineHeightStyle.Trim.None,
            ),
        ),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
        titleMedium = base.titleMedium.copy(fontSize = 16.sp),
        titleSmall = base.titleSmall.copy(fontSize = 15.sp),
    )
}

@Composable
fun rememberHermesTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) InkDark else InkLight,
        typography = ChatTypography,
        content = content,
    )
}

@Composable
fun chatPalette(): ChatPalette = if (isSystemInDarkTheme()) PaletteDark else PaletteLight
