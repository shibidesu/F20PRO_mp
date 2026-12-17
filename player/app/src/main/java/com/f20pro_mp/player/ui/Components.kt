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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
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

/** El sector del icono (misma geometría que ic_launcher.xml) como path. */
private fun sectorPath(sizePx: Float): Path {
    val s = sizePx / 108f
    return Path().apply {
        moveTo(8f * s, 72f * s)
        lineTo(8f * s, 32f * s)
        quadraticBezierTo(8f * s, 8f * s, 32f * s, 8f * s)
        lineTo(72f * s, 8f * s)
        close()
    }
}

/**
 * Placeholder de carátula: «Noche del icono» intensificada. Base #0D0E13 + capa
 * diagonal magenta→verde→ámbar + radiales de los colores del icono (60/55/50 %, radio
 * 130 %, caída al 78 %) + scrim oscuro; el sector del icono se funde con el fondo
 * mediante un halo difuminado en modo screen y un relleno radial que se desvanece
 * hacia el borde (#E23BBE → #C2189C → alpha 12 %).
 */
@Composable
fun PlaceholderCover(modifier: Modifier = Modifier) {
    Box(modifier) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(Color(0xFF0D0E13))
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color(0x61C2189C), Color(0x4D178A50), Color(0x52D9A400)),
                            start = Offset.Zero,
                            end = Offset(size.width, size.height),
                        )
                    )
                    val r = size.maxDimension * 1.3f
                    drawRect(
                        Brush.radialGradient(
                            0f to Color(0x99C2189C), 0.78f to Color(0x00C2189C),
                            center = Offset(size.width * 0.18f, size.height * 0.14f),
                            radius = r,
                        )
                    )
                    drawRect(
                        Brush.radialGradient(
                            0f to Color(0x8C178A50), 0.78f to Color(0x00178A50),
                            center = Offset(size.width * 0.82f, size.height * 0.86f),
                            radius = r,
                        )
                    )
                    drawRect(
                        Brush.radialGradient(
                            0f to Color(0x80D9A400), 0.78f to Color(0x00D9A400),
                            center = Offset(size.width * 0.86f, size.height * 0.10f),
                            radius = size.maxDimension * 1.1f,
                        )
                    )
                }
        )
        // Scrim oscuro para legibilidad del texto
        Box(Modifier.fillMaxSize().background(Color(0x400B0B10)))
        // Halo del sector: difuminado y en modo screen para fundirse con el fondo
        Box(
            Modifier
                .align(Alignment.Center)
                .size(90.dp)
                .blur(16.dp)
                .alpha(0.8f)
                .drawBehind {
                    drawPath(
                        sectorPath(size.minDimension),
                        Color(0xFFC2189C),
                        style = Stroke(14.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
        )
        // Sector: relleno radial que se desvanece hacia el borde + glow sutil
        Box(
            Modifier
                .align(Alignment.Center)
                .size(90.dp)
                .drawBehind {
                    val path = sectorPath(size.minDimension)
                    val brush = Brush.radialGradient(
                        listOf(Color(0xFFE23BBE), Color(0xFFC2189C), Color(0x1FC2189C)),
                        center = Offset(size.width * 0.45f, size.height * 0.40f),
                        radius = size.minDimension * 0.8f,
                    )
                    drawPath(path, Color(0x33C2189C), style = Stroke(20.dp.toPx(), join = StrokeJoin.Round))
                    drawPath(path, brush)
                    drawPath(path, brush, style = Stroke(10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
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