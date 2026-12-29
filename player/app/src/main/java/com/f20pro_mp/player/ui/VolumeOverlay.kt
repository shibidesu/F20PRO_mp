package com.f20pro_mp.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.f20pro_mp.player.data.LocalStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.exp

/**
 * Estado del overlay de volumen (diseño music-player/player-volumen.html).
 *
 * La Activity (MainActivity) intercepta las teclas físicas de volumen en la
 * pantalla de reproducción, ajusta STREAM_MUSIC SIN la barra del sistema
 * (flags = 0, sin FLAG_SHOW_UI) y llama a [show] con el nivel resultante.
 * El overlay se oculta solo [HIDE_AFTER_MS] ms después del último cambio;
 * cada cambio nuevo rearma el temporizador.
 */
object VolumeOverlayState {

    /** ms de inactividad antes de ocultar el overlay (diseño: 1,6 s). */
    const val HIDE_AFTER_MS = 1_600L

    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Nivel de volumen (0..1) a representar en el donut. */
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
 * Overlay de volumen: donut de 240° con el tercio inferior cortado y sin punto
 * central, aro de acento (sin halo, versión simplificada) y pista blanca al 22 %,
 * sobre el mismo fondo oscuro (negro 45 %) que el menú de aleatorio/repetir.
 * Bajo el donut, la etiqueta «VOLUMEN» centrada a la altura de los extremos
 * del arco.
 *
 * El arco persigue el nivel con suavizado exponencial (τ = 160 ms, igual que
 * el prototipo): aunque la rueda se gire muy rápido, la progresión sigue siendo
 * continua y fluida. Al aparecer, el arco arranca ya en el nivel actual (sin
 * animar desde 0) y el conjunto entra con fundido + escala 0,94 → 1 (280 ms).
 */
@Composable
fun VolumeOverlay(accent: Color) {
    val t = LocalStrings.current
    val visible by VolumeOverlayState.visible.collectAsState()
    val level by VolumeOverlayState.level.collectAsState()
    val reveal by VolumeOverlayState.reveal.collectAsState()

    // Auto-oculto a los 1,6 s del último cambio (cada cambio rearma el ciclo).
    LaunchedEffect(reveal) {
        if (visible) {
            delay(VolumeOverlayState.HIDE_AFTER_MS)
            VolumeOverlayState.hide()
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
                // El overlay traga los toques: no tiene acción (igual que el diseño).
                .pointerInput(Unit) { detectTapGestures { } },
            contentAlignment = Alignment.Center,
        ) {
            LevelDonut(level = level, visible = visible, accent = accent, label = t.volume)
        }
    }
}

/**
 * Rueda (donut) compartida por el overlay de volumen y el de brillo: misma
 * geometría, suavizado y entrada para que ambos submenús sean indistinguibles
 * salvo la etiqueta. Sólo cambia [label] y el nivel que el llamante le pasa.
 */
@Composable
internal fun LevelDonut(level: Float, visible: Boolean, accent: Color, label: String) {
    // Diseño: donut de 190 px en un lienzo de 320 px (radio del trazo 82/200,
    // grosor 15/200, arco de 240° con el tercio inferior cortado).
    val size = 190.dp
    val density = LocalDensity.current

    // Suavizado exponencial (τ = 160 ms): el arco persigue al objetivo cada
    // frame con current += (target − current)·(1 − e^(−dt/τ)). Si la rueda se
    // gira rápido, el objetivo salta pero el arco sigue la progresión suave.
    val anim = remember { Animatable(level) }
    LaunchedEffect(level) {
        val tauMs = 160f
        var current = anim.value
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dtMs = ((now - last) / 1_000_000f).coerceAtMost(50f)
            last = now
            val next = current + (level - current) * (1f - exp(-dtMs / tauMs))
            if (abs(level - next) < 0.001f) {
                anim.snapTo(level)
                break
            }
            current = next
            anim.snapTo(next)
        }
    }
    // Al (re)aparecer, el arco arranca directamente en el nivel actual.
    LaunchedEffect(visible) { if (visible) anim.snapTo(level) }

    // Escala de entrada 0,94 → 1 (280 ms, como el prototipo).
    val scale = remember { Animatable(0.94f) }
    LaunchedEffect(visible) {
        scale.animateTo(if (visible) 1f else 0.94f, tween(280))
    }

    val shadowY = with(density) { 1.dp.toPx() }
    val shadowBlur = with(density) { 6.dp.toPx() }

    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier
                .matchParentSize()
                .graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        ) {
            val w = size.toPx()
            val stroke = w * 0.075f      // grosor del trazo (15/200 del diseño)
            val box = w * 0.82f          // caja del arco: radio central 0.41·w
            val topLeft = Offset((w - box) / 2f, (w - box) / 2f)
            val arcSize = Size(box, box)
            // 240° de arco: arranca a las 8 (150° en el sistema de ángulos de
            // Compose, 0° = 3 en punto, sentido horario) y recorre en sentido
            // horario pasando por las 12 hasta terminar en las 4 (30°). El
            // tercio inferior (30° → 150° pasando por abajo) queda cortado.
            val startAngle = 150f
            val sweepTotal = 240f
            // Pista: aro completo de 240°, blanco 22 % (como el diseño).
            drawArc(
                color = Color.White.copy(alpha = 0.22f),
                startAngle = startAngle, sweepAngle = sweepTotal, useCenter = false,
                topLeft = topLeft, size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            val frac = level.coerceIn(0f, 1f)
            if (frac > 0.004f) {
                // Arco de valor con el color de acento (sigue al acento dinámico).
                // Sin halo exterior: versión simplificada del diseño.
                drawArc(
                    color = accent,
                    startAngle = startAngle, sweepAngle = sweepTotal * frac, useCenter = false,
                    topLeft = topLeft, size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        // Etiqueta (VOLUMEN / BRILLO): centrada de modo que el centro del texto quede a
        // la altura de los extremos del arco (y = 70,5 % del donut: 141/200).
        Text(
            label,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.14.em,
            style = TextStyle(
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.5f),
                    offset = Offset(0f, shadowY),
                    blurRadius = shadowBlur,
                ),
            ),
            modifier = Modifier.offset(y = size * 0.205f),
        )
    }
}