package com.pranto.rapidtap.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val bg = Color(0xFF0F1015)
    val panel = Color(0xF2171922)
    val card = Color(0xFF1B1D27)
    val stroke = Color(0x22FFFFFF)
    val accent = Color(0xFF7C8CFF)
    val good = Color(0xFF3DDC97)
    val amber = Color(0xFFFFB84D)
    val danger = Color(0xFFFF6B6B)
    val text = Color(0xFFECEEF5)
    val dim = Color(0xFF9AA0B4)
}

@Composable
fun RapidTapTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.accent,
            onPrimary = Color(0xFF0F1015),
            background = Palette.bg,
            surface = Palette.card,
            onSurface = Palette.text,
            onBackground = Palette.text,
            secondary = Palette.good,
        ),
        content = content,
    )
}
