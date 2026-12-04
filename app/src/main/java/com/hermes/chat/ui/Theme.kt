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

// Palette "da prodotto" ispirata alle chat premium: neutrali caldi, nessun
// colorismo Material. Light = bianco/off-white, Dark = grigio #212121.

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
    background = Color(0xFF212121),
    onBackground = Color(0xFFECECEC),
    surface = Color(0xFF212121),
    onSurface = Color(0xFFECECEC),
    surfaceVariant = Color(0xFF2F2F2F),
    onSurfaceVariant = Color(0xFFB4B4B4),
    surfaceContainerLow = Color(0xFF1B1B1B),
    surfaceContainer = Color(0xFF171717),
    outline = Color(0xFF3A3A3A),
    outlineVariant = Color(0xFF2E2E2E),
    error = Color(0xFFFF8A80),
)

/** Colori "di marca" fuori dalla MaterialTheme: bubble utente, sidebar, composer. */
data class ChatPalette(
    val userBubble: Color,
    val drawer: Color,
    val drawerHover: Color,
    val composerBg: Color,
    val composerBorder: Color,
    val codeBlockBg: Color,
    val divider: Color,
)

private val PaletteLight = ChatPalette(
    userBubble = Color(0xFFF4F4F4),
    drawer = Color(0xFFF9F9F9),
    drawerHover = Color(0xFFEDEDED),
    composerBg = Color(0xFFFFFFFF),
    composerBorder = Color(0xFFE3E3E3),
    codeBlockBg = Color(0xFFF7F7F7),
    divider = Color(0xFFEDEDED),
)

private val PaletteDark = ChatPalette(
    userBubble = Color(0xFF2F2F2F),
    drawer = Color(0xFF171717),
    drawerHover = Color(0xFF212121),
    composerBg = Color(0xFF303030),
    composerBorder = Color(0xFF404040),
    codeBlockBg = Color(0xFF000000).copy(alpha = 0.35f),
    divider = Color(0xFF2E2E2E),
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
