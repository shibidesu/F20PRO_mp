package com.f20pro_mp.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import com.f20pro_mp.player.data.LocalStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Estado del overlay de brillo: gemelo de [VolumeOverlayState].
 *
 * El botón de brillo del submenú de controles (mantener pulsado) entra en
 * «modo brillo» ([show] con el nivel actual): mientras el overlay está
 * visible, la Activity enruta la rueda (VOLUME_UP/DOWN y F7/F8/DPAD) al
 * brillo de la ventana en vez de al volumen ni al cambio de pantalla, y
 * cada giro rearma el auto-oculto. Al expirar [HIDE_AFTER_MS] de inactividad
 * el overlay se oculta y la rueda vuelve a su comportamiento habitual.
 */
object BrightnessOverlayState {

    /**
     * ms de inactividad antes de ocultar el overlay: los mismos 1,6 s del
     * volumen. Cada giro de la rueda rearma el ciclo, como en el volumen.
     */
    const val HIDE_AFTER_MS = 1_600L

    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Nivel de brillo (0..1) a representar en el donut. */
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()

    /** Se incrementa en cada [show]: rearma el temporizador de auto-oculto. */
    private val _reveal = MutableStateFlow(0)
    val reveal: StateFlow<Int> = _reveal.asStateFlow()

    /** Muestra el overlay con el nivel dado (0..1) y rearma el auto-oculto. */
    fun show(level: Float) {
        _level.value = level.coerceIn(0f, 1f)
        _visible.value = true
        _reveal.value += 1
    }

    fun hide() {
        _visible.value = false
    }
}

/**
 * Overlay de brillo: la misma rueda ([LevelDonut]) y el mismo fondo oscuro
 * (negro 45 %) que el overlay de volumen, con la etiqueta «BRILLO». El
 * temporizador de auto-oculto vive aquí, como en el de volumen: es el único
 * propietario, y la Activity sólo consulta [BrightnessOverlayState.visible]
 * para decidir si la rueda ajusta brillo o volumen.
 */
@Composable
fun BrightnessOverlay(accent: Color) {
    val t = LocalStrings.current
    val visible by BrightnessOverlayState.visible.collectAsState()
    val level by BrightnessOverlayState.level.collectAsState()
    val reveal by BrightnessOverlayState.reveal.collectAsState()

    // Auto-oculto a los 1,6 s del último giro (cada giro rearma el ciclo).
    LaunchedEffect(reveal) {
        if (visible) {
            delay(BrightnessOverlayState.HIDE_AFTER_MS)
            BrightnessOverlayState.hide()
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(280)),
        exit = fadeOut(tween(280)),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                // El overlay traga los toques: no tiene acción (igual que el volumen).
                .pointerInput(Unit) { detectTapGestures { } },
            contentAlignment = Alignment.Center,
        ) {
            LevelDonut(level = level, visible = visible, accent = accent, label = t.brightness)
        }
    }
}