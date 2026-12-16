package com.f20pro_mp.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** Paleta tomada del diseño (design/music-player). */
data class F20proMpColors(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val text: Color,
    val textDim: Color,
    val accent: Color,
    val ok: Color,
    val blurDim: Float, // opacidad del velo sobre la portada difuminada
    val isDark: Boolean,
)

val DarkColors = F20proMpColors(
    bg = Color(0xFF0B0B10),
    surface = Color(0xFF17171F),
    surface2 = Color(0xFF20202B),
    text = Color(0xFFFFFFFF),
    textDim = Color(0x9EFFFFFF), // ~62%
    accent = Color(0xFF8B78FF),
    ok = Color(0xFF3FB97F),
    blurDim = 0.55f,
    isDark = true,
)

val LightColors = F20proMpColors(
    bg = Color(0xFFF5F3F8),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFE9E6F0),
    text = Color(0xFF17151F),
    textDim = Color(0x9917151F), // ~60%
    accent = Color(0xFF8B78FF),
    ok = Color(0xFF3FB97F),
    blurDim = 0.92f,
    isDark = false,
)

val LocalColors = staticCompositionLocalOf { DarkColors }

/** Colores efectvos según tema + acento elegido. */
fun f20proMpColors(dark: Boolean, accentHex: Long): F20proMpColors {
    val base = if (dark) DarkColors else LightColors
    return base.copy(accent = Color(accentHex))
}

/**
 * Escala la densidad sólo dentro de su subtree: permite ampliar texto/espaciados
 * de una pantalla (biblioteca, ajustes) sin tocar las demás (reproductor).
 * El diseño es 320px = pantalla física (512dp), así que ~1.5x acerca las
 * pantallas a la proporción del mockup.
 */
@Composable
fun ScaledUi(scale: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current.density
    CompositionLocalProvider(LocalDensity provides Density(density * scale)) { content() }
}

// Tokens de diseño (diseño 640x480 -> adaptado a pantalla cuadrada 512dp)
object Dimens {
    val coverRadius = 18.dp
    /** Diseño: barra de progreso gruesa de 14px (#30). */
    val progressHeight = 14.dp
    val ctrlSize = 44.dp
    val railWidth = 38.dp
    val rowHeight = 50.dp
    val thumbSize = 40.dp
}