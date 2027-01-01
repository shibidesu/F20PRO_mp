package com.f20pro_mp.player.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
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
fun f20proMpColors(dark: Boolean, accent: Color): F20proMpColors {
    val base = if (dark) DarkColors else LightColors
    return base.copy(accent = accent)
}

/** Duración de la transición de acento (cambio de pista en «Dinámico» o de acento en Ajustes). */
private const val ACCENT_TRANSITION_NS = 600_000_000L

/**
 * Acento que transita en vez de saltar: al cambiar [target] parte desde el
 * color que se está mostrando en ese momento y se acerca a él de forma
 * continua (un frame por iteración), interpolando en Oklab para que los
 * colores intermedios queden entre los dos extremos (ver [lerpColorOklab]).
 * Así el degradado superior y la barra de progreso —y todo
 * lo demás que usa `c.accent`— se deslizan hacia el color de la nueva
 * portada en vez de cambiar de golpe. Si cambia de nuevo a mitad de la
 * transición, la siguiente arranca desde el color intermedio actual y
 * persigue el nuevo objetivo sin un salto.
 */
@Composable
fun rememberSmoothAccent(target: Color): Color {
    var displayed by remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        val start = displayed
        if (start == target) return@LaunchedEffect
        val startTime = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val t = ((now - startTime).toFloat() / ACCENT_TRANSITION_NS.toFloat()).coerceIn(0f, 1f)
            displayed = lerpColorOklab(start, target, FastOutSlowInEasing.transform(t))
            if (t >= 1f) break
        }
    }
    return displayed
}

/**
 * Interpola [from] -> [to] en Oklab, un espacio perceptualmente uniforme:
 * el punto medio se ve «entre» ambos colores (azul -> rojo pasa por morado,
 * teal -> rojo por un gris-marrón) en vez de inventar un tercer color.
 *
 * La versión anterior interpolaba en HSL por el camino más corto de matiz,
 * y eso era la causa del verde de en medio: con matices casi opuestos (~180°
 * de diferencia, p. ej. teal 180° -> rojo 0° o azul 220° -> naranja 40°) el
 * matiz giraba por la zona verde/amarilla (hue 90°-120°) con saturación alta,
 * aunque ninguno de los dos extremos era verde. En Oklab no hay «matiz
 * circular» que girar: cada componente se acerca de forma monótona al
 * destino, así que ningún canal se dispara por encima de ambos extremos.
 * El precio es que los intermedios de pares muy alejados se ven algo más
 * apagados (grisáceos), que es lo que se espera de una transición real.
 */
internal fun lerpColorOklab(from: Color, to: Color, fraction: Float): Color {
    if (fraction <= 0f) return from
    if (fraction >= 1f) return to
    val a = from.convert(ColorSpaces.Oklab)
    val b = to.convert(ColorSpaces.Oklab)
    return Color(
        a.red + (b.red - a.red) * fraction,
        a.green + (b.green - a.green) * fraction,
        a.blue + (b.blue - a.blue) * fraction,
        a.alpha + (b.alpha - a.alpha) * fraction,
        ColorSpaces.Oklab,
    ).convert(ColorSpaces.Srgb)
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
    // 15 dp: a la densidad efectiva del reproductor (0.625 × playerScale 1.5 = 0.9375 px/dp)
    // 14 dp redondeaba a 13 px físicos; 15 dp da 14.06 → 14 px, los del diseño.
    val progressHeight = 15.dp
    val ctrlSize = 44.dp
    val railWidth = 38.dp
    val rowHeight = 50.dp
    val thumbSize = 40.dp
}