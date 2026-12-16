package com.f20pro_mp.player.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.material.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.PI

/**
 * Texto vertical (writing-mode: vertical-rl del diseño): glifos girados 90° en
 * sentido horario, leyendo de arriba abajo. El Box debe traer tamaño propio.
 */
@Composable
fun VerticalText(
    text: String,
    columnHeight: Dp,
    columnWidth: Dp,
    style: TextStyle = TextStyle.Default,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    Box(modifier.width(columnWidth).height(columnHeight), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .width(columnHeight)
                .rotate(90f),
        )
    }
}

/** Placeholder de carátula: degradado atardecer del diseño (cielo → sol → montañas). */
@Composable
fun PlaceholderCover(modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF2B1055),
                    0.55f to Color(0xFF7B2D64),
                    1f to Color(0xFFF7764A),
                )
            )
    ) {
        // sol
        Box(
            Modifier
                .align(Alignment.Center)
                .width(90.dp)
                .height(90.dp)
                .background(
                    Brush.verticalGradient(listOf(Color(0xFFFFD76F), Color(0xFFFF5E78))),
                    shape = androidx.compose.foundation.shape.CircleShape
                )
        )
    }
}

/** Portada con fallback a placeholder degradado. */
@Composable
fun CoverArt(
    albumArtUri: Any?,
    modifier: Modifier = Modifier,
    radius: Dp = 0.dp,
    blur: Float = 0f,
) {
    val ctx = LocalContext.current
    val shape = if (radius > 0.dp) androidx.compose.foundation.shape.RoundedCornerShape(topEnd = radius, bottomEnd = radius)
    else androidx.compose.foundation.shape.RoundedCornerShape(0.dp)
    Box(modifier) {
        PlaceholderCover(Modifier.fillMaxSize())
        if (albumArtUri != null) {
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(albumArtUri).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (radius > 0.dp) Modifier.clip(shape) else Modifier)
                    .then(if (blur > 0f) Modifier.blur(blur.dp) else Modifier),
            )
        }
    }
}

/**
 * Anillo de batería continuo (diseño #62): relleno de acento proporcional al
 * nivel real sobre track transparente, tipo donut (hueco central que deja ver
 * la carátula). Aunque esté enchufado el aro marca el nivel real y sube poco a
 * poco conforme se carga; el punto central late de forma muy suavizada mientras
 * carga (por debajo del 100 %) y queda fijo en cuanto la batería llega al 100 %.
 */
@Composable
fun BatteryRing(level: Int, charging: Boolean, dimen: Dp = 28.dp, modifier: Modifier = Modifier) {
    val c = LocalColors.current
    val px = with(LocalDensity.current) { dimen.toPx() }
    // Punto central pulsante: fundido de 0→100 % (punto totalmente oculto en el
    // mínimo) con easing en ambas direcciones (ida y vuelta), para que el
    // parpadeo sea suave, no intermitente a saltos.
    val pulse = rememberInfiniteTransition(label = "bateria-pulso")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bateria-punto-alpha",
    )
    // Late solo mientras carga y aún no está llena; al 100 % el punto es fijo.
    val pulsing = charging && level < 100
    Canvas(modifier.size(dimen)) {
        val w = px
        val stroke = w * 0.22f
        val radius = (w - stroke) / 2f
        val cx = w / 2f
        val cy = w / 2f
        // El aro siempre refleja el nivel real, aunque esté cargando: sube
        // progresivamente conforme la batería se carga (el broadcast
        // BATTERY_CHANGED refresca `level` en vivo, sin sondear).
        val frac = level.coerceIn(0, 100) / 100f
        drawArc(
            color = c.accent,
            startAngle = -90f,
            sweepAngle = 360f * frac,
            useCenter = false,
            topLeft = Offset(cx - radius, cy - radius),
            size = Size(radius * 2, radius * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        if (charging) {
            drawCircle(
                color = c.accent.copy(alpha = if (pulsing) pulseAlpha else 1f),
                radius = radius * 0.35f,
                center = Offset(cx, cy),
            )
        }
    }
}

/** Punto de acento reutilizable (iconos de ajustes). */
@Composable
fun IconBadge(icon: @Composable () -> Unit, bg: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(30.dp)
            .height(30.dp)
            .background(bg, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) { icon() }
}