package com.hermes.chat.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Tema scuro "da postazione" come le altre app di Matteo: fondo quasi nero,
// accento blu-leggero, niente dynamic color (coerenza con l'app desktop).
private val HermesDark = darkColorScheme(
    primary = Color(0xFF6C9EFF),
    onPrimary = Color(0xFF08121F),
    background = Color(0xFF0B0B12),
    onBackground = Color(0xFFE8EAF0),
    surface = Color(0xFF12121B),
    onSurface = Color(0xFFE8EAF0),
    surfaceVariant = Color(0xFF1C1C28),
    onSurfaceVariant = Color(0xFFA9AEBD),
    error = Color(0xFFFF7A85),
    onError = Color(0xFF2B0B0E),
)

@Composable
fun rememberHermesTheme(content: @Composable () -> Unit) {
    // L'app è volutamente solo-dark: è un client chat notturno.
    MaterialTheme(
        colorScheme = HermesDark,
        typography = Typography(),
        content = content,
    )
}
